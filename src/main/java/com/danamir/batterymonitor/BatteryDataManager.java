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

public class BatteryDataManager {
    private static final String TAG = "BatteryDataManager";
    private static final String IO_KEY = "battery_data";
    private static final long SAVE_DEBOUNCE_MS = 2000L;
    private static final int MAX_DATA_POINTS = 10000;
    private static volatile BatteryDataManager instance;
    private final SharedPreferences prefs;
    private final Context context;
    private ArrayList<BatteryData> dataPoints;

    private BatteryDataManager(Context context) {
        this.context = context.getApplicationContext();
        prefs = PreferenceManager.getDefaultSharedPreferences(this.context);
        dataPoints = loadData();
    }

    public static BatteryDataManager getInstance(Context context) {
        BatteryDataManager local = instance;
        if (local == null) {
            synchronized (BatteryDataManager.class) {
                local = instance;
                if (local == null) {
                    local = new BatteryDataManager(context.getApplicationContext());
                    instance = local;
                }
            }
        }
        return local;
    }

    /**
     * Determines if a battery level change should be excluded from statistics calculation.
     * Excludes data points at or near specific charge levels that may be affected by
     * Android's battery optimization behavior.
     */
    private boolean shouldExcludeFromStats(int startLevel, int endLevel, boolean isCharging, int targetCharge) {
        if (isCharging) {
            return startLevel == targetCharge || endLevel == targetCharge
                    || startLevel >= 95 || endLevel >= 95
                    || startLevel == 100 || endLevel == 100;
        } else {
            return startLevel == targetCharge || endLevel == targetCharge
                    || startLevel == 100 || endLevel == 100;
        }
    }

    /**
     * Records a battery data point if 1 minute has elapsed or level/charging changed.
     *
     * @return true if a data point was added or updated, false if throttled/unchanged
     */
    public synchronized boolean addDataPoint(int level, boolean isCharging) {
        long timestamp = System.currentTimeMillis();
        boolean shouldAddPoint = true;
        EventLogManager eventLogManager = EventLogManager.getInstance(context);

        if (!dataPoints.isEmpty()) {
            BatteryData lastPoint = dataPoints.get(dataPoints.size() - 1);
            if (timestamp < lastPoint.getTimestamp()) {
                timestamp = lastPoint.getTimestamp();
            }
            long timeSinceLastPoint = timestamp - lastPoint.getTimestamp();
            boolean dataChanged = lastPoint.getLevel() != level || lastPoint.isCharging() != isCharging;

            if (timeSinceLastPoint < 60000 && !dataChanged) {
                shouldAddPoint = false;
            }

            if (lastPoint.getLevel() != level) {
                eventLogManager.logEvent("Battery level changed: " + lastPoint.getLevel() + "% → " + level + "%");
            }

            if (lastPoint.isCharging() != isCharging) {
                eventLogManager.logEvent("Battery status: " + (isCharging ? "Charging" : "Discharging"));
            }

            if (timeSinceLastPoint > 60000 && !dataChanged) {
                eventLogManager.logEvent("Battery level unchanged: " + lastPoint.getLevel() + "%");
            }
        } else {
            eventLogManager.logEvent("Battery level: " + level + "% (" + (isCharging ? "Charging" : "Discharging") + ")");
        }

        if (!shouldAddPoint) {
            return false;
        }

        // Calculate and update all-time statistics before adding the point
        if (dataPoints.size() >= 2) {
            BatteryData lastPoint = dataPoints.get(dataPoints.size() - 1);
            BatteryData secondLastPoint = dataPoints.get(dataPoints.size() - 2);

            long timeDelta = timestamp - lastPoint.getTimestamp();
            int levelDelta = level - lastPoint.getLevel();

            if (levelDelta == 0 && lastPoint.isCharging() == isCharging) {
                long oldTimeDelta = lastPoint.getTimestamp() - secondLastPoint.getTimestamp();
                int oldLevelDelta = lastPoint.getLevel() - secondLastPoint.getLevel();

                if (oldTimeDelta > 0 && oldLevelDelta != 0) {
                    int highTargetPercent = prefs.getInt("high_target_percent", 80);
                    double oldRate = Math.abs((double) oldLevelDelta / oldTimeDelta * 3600000);

                    if (secondLastPoint.isCharging() && oldLevelDelta > 0
                            && !shouldExcludeFromStats(secondLastPoint.getLevel(), lastPoint.getLevel(), true, highTargetPercent)) {
                        DataProvider.removeChargeStats(context, oldRate, oldTimeDelta);
                    } else if (!secondLastPoint.isCharging() && oldLevelDelta < 0
                            && !shouldExcludeFromStats(lastPoint.getLevel(), secondLastPoint.getLevel(), false, highTargetPercent)) {
                        DataProvider.removeDischargeStats(context, oldRate, oldTimeDelta);
                    }

                    long newTimeDelta = timestamp - secondLastPoint.getTimestamp();
                    double newRate = Math.abs((double) oldLevelDelta / newTimeDelta * 3600000);

                    if (secondLastPoint.isCharging() && oldLevelDelta > 0
                            && !shouldExcludeFromStats(secondLastPoint.getLevel(), level, true, highTargetPercent)) {
                        DataProvider.updateChargeStats(context, newRate, newTimeDelta);
                    } else if (!secondLastPoint.isCharging() && oldLevelDelta < 0
                            && !shouldExcludeFromStats(level, secondLastPoint.getLevel(), false, highTargetPercent)) {
                        DataProvider.updateDischargeStats(context, newRate, newTimeDelta);
                    }
                }

                dataPoints.remove(dataPoints.size() - 1);
            } else if (timeDelta > 0 && levelDelta != 0) {
                int highTargetPercent = prefs.getInt("high_target_percent", 80);
                double rate = Math.abs((double) levelDelta / timeDelta * 3600000);

                if (lastPoint.isCharging() && levelDelta > 0
                        && !shouldExcludeFromStats(lastPoint.getLevel(), level, true, highTargetPercent)) {
                    DataProvider.updateChargeStats(context, rate, timeDelta);
                } else if (!lastPoint.isCharging() && levelDelta < 0
                        && !shouldExcludeFromStats(level, lastPoint.getLevel(), false, highTargetPercent)) {
                    DataProvider.updateDischargeStats(context, rate, timeDelta);
                }
            }
        } else if (dataPoints.size() == 1) {
            BatteryData lastPoint = dataPoints.get(0);
            long timeDelta = timestamp - lastPoint.getTimestamp();
            int levelDelta = level - lastPoint.getLevel();

            if (timeDelta > 0 && levelDelta != 0) {
                int highTargetPercent = prefs.getInt("high_target_percent", 80);
                double rate = Math.abs((double) levelDelta / timeDelta * 3600000);

                if (lastPoint.isCharging() && levelDelta > 0
                        && !shouldExcludeFromStats(lastPoint.getLevel(), level, true, highTargetPercent)) {
                    DataProvider.updateChargeStats(context, rate, timeDelta);
                } else if (!lastPoint.isCharging() && levelDelta < 0
                        && !shouldExcludeFromStats(level, lastPoint.getLevel(), false, highTargetPercent)) {
                    DataProvider.updateDischargeStats(context, rate, timeDelta);
                }
            }
        }

        dataPoints.add(new BatteryData(timestamp, level, isCharging));

        // Trim oldest entries in-place without nested SubList wrappers
        if (dataPoints.size() > MAX_DATA_POINTS) {
            dataPoints.subList(0, dataPoints.size() - MAX_DATA_POINTS).clear();
        }

        scheduleSave(false);
        return true;
    }

    public synchronized List<BatteryData> getDataPoints(int hours) {
        return getDataPoints(hours, false);
    }

    public synchronized List<BatteryData> getDataPoints(int hours, boolean getPreviousPoint) {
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

        int estimatedCapacity = (size - low) + (getPreviousPoint && low > 0 ? 1 : 0);
        ArrayList<BatteryData> filteredData = new ArrayList<>(estimatedCapacity);

        BatteryData lastPoint = null;
        boolean addedPreviousPoint = false;

        if (getPreviousPoint && low > 0) {
            BatteryData previousPoint = dataPoints.get(low - 1);
            filteredData.add(previousPoint);
            lastPoint = previousPoint;
            addedPreviousPoint = true;
        }

        for (int i = low; i < size; i++) {
            BatteryData data = dataPoints.get(i);

            if (lastPoint != null && lastPoint.getLevel() == data.getLevel()
                    && lastPoint.isCharging() == data.isCharging() && !filteredData.isEmpty()
                    && !addedPreviousPoint) {
                filteredData.set(filteredData.size() - 1, data);
            } else {
                filteredData.add(data);
            }

            addedPreviousPoint = false;
            lastPoint = data;
        }

        return filteredData;
    }

    private ArrayList<BatteryData> loadData() {
        ArrayList<BatteryData> data = new ArrayList<>();

        try (Cursor cursor = context.getContentResolver().query(
                DataProvider.CONTENT_URI,
                null, null, null, null
        )) {
            if (cursor != null && cursor.moveToFirst()) {
                int dataIndex = cursor.getColumnIndex("data");
                if (dataIndex != -1) {
                    String jsonString = cursor.getString(dataIndex);
                    if (jsonString != null && jsonString.length() > 2) {
                        parseJson(jsonString, data);
                    }
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Error loading battery data", e);
        }

        return data;
    }

    private static void parseJson(String jsonString, ArrayList<BatteryData> out) throws IOException {
        try (JsonReader reader = new JsonReader(new StringReader(jsonString))) {
            reader.beginArray();
            while (reader.hasNext()) {
                long timestamp = 0;
                int level = 0;
                boolean charging = false;
                reader.beginObject();
                while (reader.hasNext()) {
                    String name = reader.nextName();
                    if ("timestamp".equals(name)) {
                        timestamp = reader.nextLong();
                    } else if ("level".equals(name)) {
                        level = reader.nextInt();
                    } else if ("charging".equals(name)) {
                        charging = reader.nextBoolean();
                    } else {
                        reader.skipValue();
                    }
                }
                reader.endObject();
                out.add(new BatteryData(timestamp, level, charging));
            }
            reader.endArray();
        }
    }

    private void scheduleSave(boolean immediate) {
        final ArrayList<BatteryData> snapshot = new ArrayList<>(dataPoints);
        Runnable task = () -> persistSnapshot(snapshot);
        if (immediate) {
            BackgroundExecutor.runIoNow(IO_KEY, task);
        } else {
            BackgroundExecutor.scheduleIoDebounced(IO_KEY, task, SAVE_DEBOUNCE_MS);
        }
    }

    private void persistSnapshot(List<BatteryData> snapshot) {
        int n = snapshot.size();
        StringBuilder sb = new StringBuilder(Math.max(16, n * 56));
        sb.append('[');
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append(',');
            BatteryData d = snapshot.get(i);
            sb.append("{\"timestamp\":").append(d.getTimestamp())
              .append(",\"level\":").append(d.getLevel())
              .append(",\"charging\":").append(d.isCharging())
              .append('}');
        }
        sb.append(']');

        ContentValues values = new ContentValues();
        values.put("data", sb.toString());
        context.getContentResolver().insert(DataProvider.CONTENT_URI, values);
    }

    public synchronized void clearOldData(int hours) {
        long cutoffTime = System.currentTimeMillis() - (hours * 3600000L);
        ArrayList<BatteryData> filteredData = new ArrayList<>();
        for (int i = 0, n = dataPoints.size(); i < n; i++) {
            BatteryData data = dataPoints.get(i);
            if (data.getTimestamp() >= cutoffTime) {
                filteredData.add(data);
            }
        }
        if (filteredData.size() != dataPoints.size()) {
            dataPoints = filteredData;
            scheduleSave(true);
        }
    }

    public synchronized List<String> getEventLog() {
        return EventLogManager.getInstance(context).getEventLog();
    }

    public synchronized void clearEventLog() {
        EventLogManager.getInstance(context).clearEventLog();
    }

    /**
     * Recalculates all-time statistics from existing battery data in a single pass
     * and persists the final result in one SharedPreferences write.
     */
    public synchronized void recalculateStatistics() {
        int size = dataPoints.size();
        if (size < 2) {
            DataProvider.resetStats(context);
            return;
        }

        int highTargetPercent = prefs.getInt("high_target_percent", 80);

        long totalChargeTime = 0;
        double meanChargeRate = 0.0;
        long totalDischargeTime = 0;
        double meanDischargeRate = 0.0;

        BatteryData referencePoint = dataPoints.get(0);

        for (int i = 1; i < size; i++) {
            BatteryData currPoint = dataPoints.get(i);

            int levelDelta = currPoint.getLevel() - referencePoint.getLevel();
            boolean chargingStateChanged = currPoint.isCharging() != referencePoint.isCharging();

            if (levelDelta != 0 || chargingStateChanged) {
                long timeDelta = currPoint.getTimestamp() - referencePoint.getTimestamp();

                if (timeDelta > 0 && levelDelta != 0) {
                    double rate = Math.abs((double) levelDelta / timeDelta * 3600000.0);

                    if (referencePoint.isCharging() && levelDelta > 0
                            && !shouldExcludeFromStats(referencePoint.getLevel(), currPoint.getLevel(), true, highTargetPercent)) {
                        meanChargeRate = (totalChargeTime == 0)
                                ? rate
                                : (meanChargeRate * totalChargeTime + rate * timeDelta) / (totalChargeTime + timeDelta);
                        totalChargeTime += timeDelta;
                    } else if (!referencePoint.isCharging() && levelDelta < 0
                            && !shouldExcludeFromStats(currPoint.getLevel(), referencePoint.getLevel(), false, highTargetPercent)) {
                        meanDischargeRate = (totalDischargeTime == 0)
                                ? rate
                                : (meanDischargeRate * totalDischargeTime + rate * timeDelta) / (totalDischargeTime + timeDelta);
                        totalDischargeTime += timeDelta;
                    }
                }

                referencePoint = currPoint;
            }
        }

        DataProvider.setStats(context, totalChargeTime, meanChargeRate, totalDischargeTime, meanDischargeRate);
    }
}
