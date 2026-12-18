package com.danamir.batterymonitor;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.util.JsonReader;
import android.util.Log;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;

public class StatusManager {
    private static final String TAG = "StatusManager";
    private static final String IO_KEY = "status_data";
    private static final long SAVE_DEBOUNCE_MS = 1000L;
    private static final int MAX_STATUS_ENTRIES = 10000;
    private static volatile StatusManager instance;
    private final Context context;
    private ArrayList<StatusData> statusList;

    private StatusManager(Context context) {
        this.context = context.getApplicationContext();
        statusList = loadData();
    }

    public static StatusManager getInstance(Context context) {
        StatusManager local = instance;
        if (local == null) {
            synchronized (StatusManager.class) {
                local = instance;
                if (local == null) {
                    local = new StatusManager(context.getApplicationContext());
                    instance = local;
                }
            }
        }
        return local;
    }

    /**
     * Add a status period with start and end timestamps
     */
    public synchronized void addStatus(String statusName, long startTimestamp, long endTimestamp) {
        statusList.add(new StatusData(statusName, startTimestamp, endTimestamp));

        if (statusList.size() > MAX_STATUS_ENTRIES) {
            statusList.subList(0, statusList.size() - MAX_STATUS_ENTRIES).clear();
        }

        scheduleSave(false);
    }

    /**
     * Add a one-off event (start = end timestamp)
     */
    public synchronized void addEvent(String statusName, long timestamp) {
        addStatus(statusName, timestamp, timestamp);
    }

    /**
     * Start an ongoing status (end = 0)
     */
    public synchronized void startStatus(String statusName, long startTimestamp) {
        addStatus(statusName, startTimestamp, 0);
    }

    /**
     * End the most recent ongoing status with the given name
     */
    public synchronized void endStatus(String statusName, long endTimestamp) {
        for (int i = statusList.size() - 1; i >= 0; i--) {
            StatusData status = statusList.get(i);
            if (status.getStatusName().equals(statusName) && status.isOngoing()) {
                statusList.set(i, new StatusData(statusName, status.getStartTimestamp(), endTimestamp));
                scheduleSave(false);
                return;
            }
        }
    }

    /**
     * Get all status data within the specified time range
     */
    public synchronized List<StatusData> getStatusData(int hours) {
        long cutoffTime = System.currentTimeMillis() - (hours * 3600000L);
        ArrayList<StatusData> filteredData = new ArrayList<>();

        for (int i = 0, n = statusList.size(); i < n; i++) {
            StatusData status = statusList.get(i);
            if (status.getStartTimestamp() >= cutoffTime ||
                (status.getEndTimestamp() >= cutoffTime && status.getEndTimestamp() > 0) ||
                (status.isOngoing() && status.getStartTimestamp() < cutoffTime)) {
                filteredData.add(status);
            }
        }

        return filteredData;
    }

    /**
     * Get all status data for specific status names within the specified time range
     */
    public synchronized List<StatusData> getStatusData(List<String> statusNames, int hours) {
        long cutoffTime = System.currentTimeMillis() - (hours * 3600000L);
        ArrayList<StatusData> filteredData = new ArrayList<>();

        for (int i = 0, n = statusList.size(); i < n; i++) {
            StatusData status = statusList.get(i);
            if ((status.getStartTimestamp() >= cutoffTime ||
                (status.getEndTimestamp() >= cutoffTime && status.getEndTimestamp() > 0) ||
                (status.isOngoing() && status.getStartTimestamp() < cutoffTime))
                && statusNames.contains(status.getStatusName())) {
                filteredData.add(status);
            }
        }

        return filteredData;
    }

    /**
     * Get all status data for a specific status name within the specified time range
     */
    public synchronized List<StatusData> getStatusData(String statusName, int hours) {
        long cutoffTime = System.currentTimeMillis() - (hours * 3600000L);
        ArrayList<StatusData> filteredData = new ArrayList<>();

        for (int i = 0, n = statusList.size(); i < n; i++) {
            StatusData status = statusList.get(i);
            if (statusName.equals(status.getStatusName()) &&
                (status.getStartTimestamp() >= cutoffTime ||
                (status.getEndTimestamp() >= cutoffTime && status.getEndTimestamp() > 0) ||
                (status.isOngoing() && status.getStartTimestamp() < cutoffTime))) {
                filteredData.add(status);
            }
        }

        return filteredData;
    }

    private ArrayList<StatusData> loadData() {
        ArrayList<StatusData> data = new ArrayList<>();

        try (Cursor cursor = context.getContentResolver().query(
                StatusProvider.CONTENT_URI,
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
            Log.e(TAG, "Error loading status data", e);
        }

        return data;
    }

    private static void parseJson(String jsonString, ArrayList<StatusData> out) throws IOException {
        try (JsonReader reader = new JsonReader(new StringReader(jsonString))) {
            reader.beginArray();
            while (reader.hasNext()) {
                String statusName = "";
                long start = 0;
                long end = 0;
                reader.beginObject();
                while (reader.hasNext()) {
                    String key = reader.nextName();
                    if ("name".equals(key)) {
                        statusName = reader.nextString();
                    } else if ("start".equals(key)) {
                        start = reader.nextLong();
                    } else if ("end".equals(key)) {
                        end = reader.nextLong();
                    } else {
                        reader.skipValue();
                    }
                }
                reader.endObject();
                out.add(new StatusData(statusName, start, end));
            }
            reader.endArray();
        }
    }

    private void scheduleSave(boolean immediate) {
        final ArrayList<StatusData> snapshot = new ArrayList<>(statusList);
        Runnable task = () -> persistSnapshot(snapshot);
        if (immediate) {
            BackgroundExecutor.runIoNow(IO_KEY, task);
        } else {
            BackgroundExecutor.scheduleIoDebounced(IO_KEY, task, SAVE_DEBOUNCE_MS);
        }
    }

    private void persistSnapshot(List<StatusData> snapshot) {
        int n = snapshot.size();
        StringBuilder sb = new StringBuilder(Math.max(16, n * 64));
        sb.append('[');
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append(',');
            StatusData status = snapshot.get(i);
            sb.append("{\"name\":\"");
            appendJsonEscaped(sb, status.getStatusName());
            sb.append("\",\"start\":").append(status.getStartTimestamp())
              .append(",\"end\":").append(status.getEndTimestamp())
              .append('}');
        }
        sb.append(']');

        ContentValues values = new ContentValues();
        values.put("data", sb.toString());
        context.getContentResolver().insert(StatusProvider.CONTENT_URI, values);
    }

    private static void appendJsonEscaped(StringBuilder sb, String s) {
        if (s == null) return;
        for (int i = 0, len = s.length(); i < len; i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') {
                sb.append('\\').append(c);
            } else if (c == '\n') {
                sb.append("\\n");
            } else if (c == '\r') {
                sb.append("\\r");
            } else if (c == '\t') {
                sb.append("\\t");
            } else {
                sb.append(c);
            }
        }
    }

    public synchronized void clearOldData(int hours) {
        long cutoffTime = System.currentTimeMillis() - (hours * 3600000L);
        ArrayList<StatusData> filteredData = new ArrayList<>();

        for (int i = 0, n = statusList.size(); i < n; i++) {
            StatusData status = statusList.get(i);
            if (status.getStartTimestamp() >= cutoffTime || status.isOngoing()) {
                filteredData.add(status);
            }
        }

        statusList = filteredData;
        scheduleSave(true);
    }
}
