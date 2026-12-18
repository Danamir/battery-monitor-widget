package com.danamir.batterymonitor;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class EventLogManager {
    private static final String IO_KEY = "battery_event_log";
    private static final long SAVE_DEBOUNCE_MS = 2000L;
    private static final int MAX_LOG_ENTRIES = 40;
    private static volatile EventLogManager instance;
    private final Context context;
    private final ArrayList<String> eventLog;
    private final SimpleDateFormat dateFormat;
    private final Date reusableDate = new Date();

    private EventLogManager(Context context) {
        this.context = context.getApplicationContext();
        this.dateFormat = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault());
        this.eventLog = loadEventLog();
    }

    public static EventLogManager getInstance(Context context) {
        EventLogManager local = instance;
        if (local == null) {
            synchronized (EventLogManager.class) {
                local = instance;
                if (local == null) {
                    local = new EventLogManager(context.getApplicationContext());
                    instance = local;
                }
            }
        }
        return local;
    }

    public synchronized void logEvent(String message) {
        reusableDate.setTime(System.currentTimeMillis());
        String timestamp = dateFormat.format(reusableDate);
        String logEntry = timestamp + " - " + message;
        Log.i("BatteryMonitorService", logEntry);

        if (!eventLog.isEmpty()) {
            String lastEntry = eventLog.get(eventLog.size() - 1);
            int lastDashIndex = lastEntry.indexOf(" - ");
            if (lastDashIndex != -1) {
                String lastMessage = lastEntry.substring(lastDashIndex + 3);
                int counterIndex = lastMessage.lastIndexOf(" (+");
                if (counterIndex != -1) {
                    lastMessage = lastMessage.substring(0, counterIndex);
                }

                if (lastMessage.equals(message)) {
                    int existingCounter = 1;
                    int existingCounterIndex = lastEntry.lastIndexOf(" (+");
                    if (existingCounterIndex != -1) {
                        int closingParen = lastEntry.indexOf(')', existingCounterIndex);
                        if (closingParen != -1) {
                            String counterStr = lastEntry.substring(existingCounterIndex + 3, closingParen);
                            try {
                                existingCounter = Integer.parseInt(counterStr);
                            } catch (NumberFormatException e) {
                                existingCounter = 1;
                            }
                        }
                    }

                    existingCounter++;
                    logEntry = timestamp + " - " + message + " (+" + existingCounter + ")";
                    eventLog.set(eventLog.size() - 1, logEntry);
                    scheduleSave(false);
                    return;
                }
            }
        }

        eventLog.add(logEntry);

        if (eventLog.size() > MAX_LOG_ENTRIES) {
            eventLog.subList(0, eventLog.size() - MAX_LOG_ENTRIES).clear();
        }

        scheduleSave(false);
    }

    public synchronized List<String> getEventLog() {
        return new ArrayList<>(eventLog);
    }

    public synchronized void clearEventLog() {
        eventLog.clear();
        scheduleSave(true);
    }

    private ArrayList<String> loadEventLog() {
        ArrayList<String> log = new ArrayList<>();

        try (Cursor cursor = context.getContentResolver().query(
                EventLogProvider.CONTENT_URI,
                null, null, null, null
        )) {
            if (cursor != null && cursor.moveToFirst()) {
                int dataIndex = cursor.getColumnIndex("data");
                if (dataIndex != -1) {
                    String jsonString = cursor.getString(dataIndex);
                    if (jsonString != null && jsonString.length() > 2) {
                        JSONArray jsonArray = new JSONArray(jsonString);
                        for (int i = 0; i < jsonArray.length(); i++) {
                            log.add(jsonArray.getString(i));
                        }
                    }
                }
            }
        } catch (JSONException e) {
            Log.e("EventLogManager", "Error loading event log", e);
        }

        return log;
    }

    private void scheduleSave(boolean immediate) {
        final ArrayList<String> snapshot = new ArrayList<>(eventLog);
        Runnable task = () -> {
            JSONArray jsonArray = new JSONArray();
            for (int i = 0, n = snapshot.size(); i < n; i++) {
                jsonArray.put(snapshot.get(i));
            }
            ContentValues values = new ContentValues();
            values.put("data", jsonArray.toString());
            context.getContentResolver().insert(EventLogProvider.CONTENT_URI, values);
        };

        if (immediate) {
            BackgroundExecutor.runIoNow(IO_KEY, task);
        } else {
            BackgroundExecutor.scheduleIoDebounced(IO_KEY, task, SAVE_DEBOUNCE_MS);
        }
    }
}
