package com.danamir.batterymonitor;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import androidx.preference.PreferenceManager;

import java.util.Map;

public class BatteryMonitorService extends Service {
    private static final long UPDATE_INTERVAL = 60000L; // 1 minute
    private static final int NOTIFICATION_ID = 1;
    private static final String CHANNEL_ID = "battery_monitor_channel";

    private static volatile BatteryMonitorService activeInstance;

    private BatteryReceiver receiver;
    private Handler handler;
    private Runnable updateRunnable;
    private PendingIntent cachedSettingsPendingIntent;
    private NotificationManager notificationManager;
    private PowerManager powerManager;
    private String lastNotificationTitle;
    private String lastNotificationText;
    private boolean pollingScheduled = false;

    public static boolean isRunning() {
        return activeInstance != null;
    }

    /**
     * Refreshes the foreground notification directly if the service is already running,
     * avoiding redundant startForegroundService() IPC calls.
     */
    public static void refreshNotificationIfRunning() {
        BatteryMonitorService service = activeInstance;
        if (service != null) {
            service.updateNotificationIfChanged();
        }
    }

    /**
     * Called when screen turns on/off so the 1-minute fallback polling loop
     * pauses while the screen is off and resumes immediately when interactive.
     */
    static void onScreenInteractiveChanged(boolean interactive) {
        BatteryMonitorService service = activeInstance;
        if (service == null || service.handler == null) {
            return;
        }
        if (interactive) {
            service.startPolling();
        } else {
            service.stopPolling();
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        activeInstance = this;

        notificationManager = getSystemService(NotificationManager.class);
        powerManager = (PowerManager) getSystemService(Context.POWER_SERVICE);

        Intent settingsIntent = new Intent(this, SettingsActivity.class);
        cachedSettingsPendingIntent = PendingIntent.getActivity(
            this, 0, settingsIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        createNotificationChannel();

        // Start as foreground service immediately
        Notification initialNotification = createNotification(null);
        startForeground(NOTIFICATION_ID, initialNotification);

        // Register a single dynamic receiver for battery, screen, and config events
        receiver = new BatteryReceiver();
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_BATTERY_CHANGED);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_CONFIGURATION_CHANGED);
        registerReceiver(receiver, filter);

        // Periodic fallback updates (only while screen is interactive)
        handler = new Handler(Looper.getMainLooper());
        updateRunnable = new Runnable() {
            @Override
            public void run() {
                if (powerManager != null && !powerManager.isInteractive()) {
                    pollingScheduled = false;
                    return;
                }

                Intent batteryIntent = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                if (batteryIntent != null) {
                    BatteryReceiver.recordBatteryFromIntent(BatteryMonitorService.this, batteryIntent);
                }

                BatteryWidgetProvider.updateAllWidgetsAsync(BatteryMonitorService.this, 0);
                updateNotificationIfChanged();

                handler.postDelayed(this, UPDATE_INTERVAL);
            }
        };

        if (powerManager == null || powerManager.isInteractive()) {
            startPolling();
        }
    }

    private void startPolling() {
        if (handler != null && updateRunnable != null && !pollingScheduled) {
            pollingScheduled = true;
            handler.postDelayed(updateRunnable, UPDATE_INTERVAL);
        }
    }

    private void stopPolling() {
        if (handler != null && updateRunnable != null && pollingScheduled) {
            pollingScheduled = false;
            handler.removeCallbacks(updateRunnable);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // Compute notification once and satisfy Android O+ startForeground contract
        Notification notification = createNotification(null);
        startForeground(NOTIFICATION_ID, notification);
        return START_STICKY;
    }

    private void createNotificationChannel() {
        if (notificationManager != null) {
            NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                "Battery Monitor Service",
                NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription("Monitors battery status for widget");
            channel.setShowBadge(false);
            notificationManager.createNotificationChannel(channel);
        }
    }

    private String[] buildNotificationText(Map<String, String> values) {
        if (values == null) {
            values = BatteryUtils.calculateValues(this, true);
        }

        String contentTitle;
        String contentText = "";

        String currentLevel = values.get("current_level");
        if (currentLevel != null && !currentLevel.isEmpty()) {
            String usageRate = values.get("usage_rate");
            String hoursTo = values.get("hours_to");
            String timeTo = values.get("time_to");
            String currentPercent = values.get("current_percent");
            String calculationDuration = values.get("calculation_duration");
            boolean isCharging = "true".equals(values.get("charging"));

            StringBuilder titleBuilder = new StringBuilder(64);
            titleBuilder.append("Battery ").append(currentPercent);
            if (isCharging) {
                titleBuilder.append(" ⚡");
            }
            if (usageRate != null && !usageRate.isEmpty()) {
                titleBuilder.append(BatteryUtils.TEXT_SEPARATOR).append(usageRate).append("%/h");
            }

            StringBuilder textBuilder = new StringBuilder(64);
            if (usageRate != null && !usageRate.isEmpty() && hoursTo != null && !hoursTo.isEmpty()) {
                textBuilder.append(hoursTo).append(" (").append(timeTo).append(") Last ").append(calculationDuration);
            }

            String usageRateLongTerm = values.get("usage_rate_long_term");
            String hoursToLongTerm = values.get("hours_to_long_term");
            String timeToLongTerm = values.get("time_to_long_term");
            if (usageRateLongTerm != null && !usageRateLongTerm.isEmpty()) {
                titleBuilder.append(BatteryUtils.TEXT_SEPARATOR_ALT).append(usageRateLongTerm).append("%/h");

                if (textBuilder.length() > 0) {
                    textBuilder.append('\n');
                }

                String label;
                if (isCharging) {
                    label = "All-time";
                } else {
                    SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);
                    String estimationSource = prefs.getString("estimation_source", "all_time_stats");
                    label = "all_time_stats".equals(estimationSource) ? "All-time" : "Since max";
                }

                textBuilder.append(hoursToLongTerm).append(" (").append(timeToLongTerm).append(") ").append(label);
            }

            contentTitle = titleBuilder.toString();
            contentText = textBuilder.toString();
        } else {
            contentTitle = "Battery Monitor";
        }

        return new String[]{contentTitle, contentText};
    }

    private Notification buildNotification(String contentTitle, String contentText) {
        Notification.Builder builder = new Notification.Builder(this, CHANNEL_ID);

        lastNotificationTitle = contentTitle;
        lastNotificationText = contentText;

        return builder
            .setContentTitle(contentTitle)
            .setContentText(contentText)
            .setSmallIcon(R.drawable.ic_notification_battery)
            .setContentIntent(cachedSettingsPendingIntent)
            .setOngoing(true)
            .build();
    }

    private Notification createNotification(Map<String, String> values) {
        String[] texts = buildNotificationText(values);
        return buildNotification(texts[0], texts[1]);
    }

    public void updateNotificationIfChanged() {
        if (notificationManager == null) {
            return;
        }
        String[] texts = buildNotificationText(null);
        if (texts[0].equals(lastNotificationTitle) && texts[1].equals(lastNotificationText)) {
            return; // Nothing changed — skip Binder IPC & SystemUI redraw
        }
        notificationManager.notify(NOTIFICATION_ID, buildNotification(texts[0], texts[1]));
    }

    public void updateNotification(int batteryLevel, boolean charging) {
        updateNotificationIfChanged();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        activeInstance = null;

        if (receiver != null) {
            unregisterReceiver(receiver);
            receiver = null;
        }

        stopPolling();
        BackgroundExecutor.flushPendingIo();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
