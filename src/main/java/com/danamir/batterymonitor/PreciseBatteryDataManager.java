package com.danamir.batterymonitor;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.util.JsonReader;
import android.util.Log;
import androidx.preference.PreferenceManager;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;

public class PreciseBatteryDataManager {
    private static final String TAG = "PreciseBatteryDataMgr";
    private static final String IO_KEY = "precise_battery_data";
    private static final String COLUMN_DATA = "data";
    private static final long SAVE_DEBOUNCE_MS = 3000L;
    private static final long MIN_IDENTICAL_INTERVAL_MS = 15000L;
    private static final float MIN_LEVEL_DELTA = 0.05f;
    private static final int MAX_DATA_POINTS = 10000;
    private static volatile PreciseBatteryDataManager instance;
    private final Context context;
    private ArrayList<PreciseBatteryData> dataPoints;

    private PreciseBatteryDataManager(Context context) {
        this.context = context.getApplicationContext();
        dataPoints = loadData();
    }

    public static PreciseBatteryDataManager getInstance(Context context) {
        PreciseBatteryDataManager local = instance;
        if (local == null) {
            synchronized (PreciseBatteryDataManager.class) {
                local = instance;
                if (local == null) {
                    local = new PreciseBatteryDataManager(context.getApplicationContext());
                    instance = local;
                }
            }
        }
        return local;
    }

    /**
     * Add a precise battery data point, skipping rapid identical readings from
     * noisy non-level battery broadcasts (voltage/temperature changes).
     *
     * @return true if a data point was added, false if skipped as duplicate
     */
    public synchronized boolean addDataPoint(float preciseLevel, boolean isCharging) {
        long timestamp = System.currentTimeMillis();

        if (!dataPoints.isEmpty()) {
            PreciseBatteryData last = dataPoints.get(dataPoints.size() - 1);
            if (timestamp < last.getTimestamp()) {
                timestamp = last.getTimestamp();
            }
            long timeSinceLast = timestamp - last.getTimestamp();
            if (timeSinceLast < MIN_IDENTICAL_INTERVAL_MS
                    && last.isCharging() == isCharging
                    && Math.abs(preciseLevel - last.getPreciseLevel()) < MIN_LEVEL_DELTA) {
                return false;
            }
        }

        dataPoints.add(new PreciseBatteryData(timestamp, preciseLevel, isCharging));

        // Trim oldest entries in-place without nested SubList wrappers
        if (dataPoints.size() > MAX_DATA_POINTS) {
            dataPoints.subList(0, dataPoints.size() - MAX_DATA_POINTS).clear();
        }

        scheduleSave(false);
        return true;
    }

    public synchronized List<PreciseBatteryData> getDataPoints(int hours) {
        return getDataPoints(hours, false);
    }

    public synchronized List<PreciseBatteryData> getDataPoints(int hours, boolean getPreviousPoint) {
        int size = dataPoints.size();
        if (size == 0) {
            return new ArrayList<>();
        }

        long cutoffTime = System.currentTimeMillis() - (hours * 3600000L);

        // Binary search for the first index with timestamp >= cutoffTime
        int low = 0;
        int high = size;
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (dataPoints.get(mid).getTimestamp() < cutoffTime) {
                low = mid + 1;
            } else {
                high = mid;
            }
        }

        if (low >= size) {
            return new ArrayList<>();
        }

        int startIdx = (getPreviousPoint && low > 0) ? low - 1 : low;
        ArrayList<PreciseBatteryData> filteredData = new ArrayList<>(size - startIdx);
        for (int i = startIdx; i < size; i++) {
            filteredData.add(dataPoints.get(i));
        }

        return filteredData;
    }

    /**
     * Get the timestamp of the oldest data point.
     * @return Timestamp in milliseconds, or -1 if no data
     */
    public synchronized long getOldestTimestamp() {
        if (dataPoints.isEmpty()) {
            return -1;
        }
        return dataPoints.get(0).getTimestamp();
    }

    private ArrayList<PreciseBatteryData> loadData() {
        ArrayList<PreciseBatteryData> data = new ArrayList<>();

        try (Cursor cursor = context.getContentResolver().query(
                DataProvider.PRECISE_CONTENT_URI,
                null, null, null, null
        )) {
            if (cursor != null && cursor.moveToFirst()) {
                int dataIndex = cursor.getColumnIndex(COLUMN_DATA);
                if (dataIndex != -1) {
                    String jsonString = cursor.getString(dataIndex);
                    if (jsonString != null && jsonString.length() > 2) {
                        parseJson(jsonString, data);
                    }
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Error loading precise battery data", e);
        }

        return data;
    }

    private static void parseJson(String jsonString, ArrayList<PreciseBatteryData> out) throws IOException {
        try (JsonReader reader = new JsonReader(new StringReader(jsonString))) {
            reader.beginArray();
            while (reader.hasNext()) {
                long timestamp = 0;
                float preciseLevel = 0f;
                boolean charging = false;
                reader.beginObject();
                while (reader.hasNext()) {
                    String name = reader.nextName();
                    if ("timestamp".equals(name)) {
                        timestamp = reader.nextLong();
                    } else if ("preciseLevel".equals(name)) {
                        preciseLevel = (float) reader.nextDouble();
                    } else if ("charging".equals(name)) {
                        charging = reader.nextBoolean();
                    } else {
                        reader.skipValue();
                    }
                }
                reader.endObject();
                out.add(new PreciseBatteryData(timestamp, preciseLevel, charging));
            }
            reader.endArray();
        }
    }

    private void scheduleSave(boolean immediate) {
        final ArrayList<PreciseBatteryData> snapshot = new ArrayList<>(dataPoints);
        Runnable task = () -> persistSnapshot(snapshot);
        if (immediate) {
            BackgroundExecutor.runIoNow(IO_KEY, task);
        } else {
            BackgroundExecutor.scheduleIoDebounced(IO_KEY, task, SAVE_DEBOUNCE_MS);
        }
    }

    private void persistSnapshot(List<PreciseBatteryData> snapshot) {
        int n = snapshot.size();
        StringBuilder sb = new StringBuilder(Math.max(16, n * 64));
        sb.append('[');
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append(',');
            PreciseBatteryData d = snapshot.get(i);
            sb.append("{\"timestamp\":").append(d.getTimestamp())
              .append(",\"preciseLevel\":").append(d.getPreciseLevel())
              .append(",\"charging\":").append(d.isCharging())
              .append('}');
        }
        sb.append(']');

        ContentValues values = new ContentValues();
        values.put(COLUMN_DATA, sb.toString());
        context.getContentResolver().insert(DataProvider.PRECISE_CONTENT_URI, values);
    }

    public synchronized void clearOldData(int hours) {
        long cutoffTime = System.currentTimeMillis() - (hours * 3600000L);
        ArrayList<PreciseBatteryData> filteredData = new ArrayList<>();
        for (int i = 0, n = dataPoints.size(); i < n; i++) {
            PreciseBatteryData data = dataPoints.get(i);
            if (data.getTimestamp() >= cutoffTime) {
                filteredData.add(data);
            }
        }
        if (filteredData.size() != dataPoints.size()) {
            dataPoints = filteredData;
            scheduleSave(true);
        }
    }

    /**
     * Get hybrid data points: uses precise data where available, fills gaps with integer data.
     */
    public static List<HybridBatteryData> getHybridDataPoints(Context context, int hours, boolean getPreviousPoint) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        boolean usePrecise = prefs.getBoolean("use_precise_battery", false);

        if (!usePrecise) {
            BatteryDataManager intManager = BatteryDataManager.getInstance(context);
            List<BatteryData> intData = intManager.getDataPoints(hours, getPreviousPoint);
            ArrayList<HybridBatteryData> result = new ArrayList<>(intData.size());

            for (int i = 0, n = intData.size(); i < n; i++) {
                BatteryData data = intData.get(i);
                int level = data.getLevel();
                result.add(new HybridBatteryData(
                    data.getTimestamp(),
                    level,
                    (float) level,
                    data.isCharging(),
                    false
                ));
            }
            return result;
        }

        PreciseBatteryDataManager preciseManager = PreciseBatteryDataManager.getInstance(context);
        List<PreciseBatteryData> preciseData = preciseManager.getDataPoints(hours, getPreviousPoint);

        long cutoffTime = System.currentTimeMillis() - (hours * 3600000L);
        long oldestPreciseTime = preciseManager.getOldestTimestamp();

        ArrayList<HybridBatteryData> result = new ArrayList<>(preciseData.size() + 32);

        // If precise data doesn't cover the full range, fill the leading gap with integer data
        if (preciseData.isEmpty() || oldestPreciseTime > cutoffTime) {
            BatteryDataManager intManager = BatteryDataManager.getInstance(context);
            List<BatteryData> intData = intManager.getDataPoints(hours, getPreviousPoint);

            for (int i = 0, n = intData.size(); i < n; i++) {
                BatteryData data = intData.get(i);
                if (oldestPreciseTime < 0 || data.getTimestamp() < oldestPreciseTime) {
                    int level = data.getLevel();
                    result.add(new HybridBatteryData(
                        data.getTimestamp(),
                        level,
                        (float) level,
                        data.isCharging(),
                        false
                    ));
                } else {
                    break; // intData is chronologically sorted
                }
            }
        }

        // Append precise data (all timestamps >= oldestPreciseTime, already sorted)
        for (int i = 0, n = preciseData.size(); i < n; i++) {
            PreciseBatteryData data = preciseData.get(i);
            float level = data.getPreciseLevel();
            result.add(new HybridBatteryData(
                data.getTimestamp(),
                Math.round(level),
                level,
                data.isCharging(),
                true
            ));
        }

        return result;
    }
}
