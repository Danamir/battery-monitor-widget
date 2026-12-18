package com.danamir.batterymonitor;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.os.BatteryManager;
import android.os.Bundle;
import android.widget.RemoteViews;
import android.widget.Toast;
import androidx.preference.PreferenceManager;

import java.util.List;
import java.util.Locale;
import java.util.Map;

public class BatteryWidgetProvider extends AppWidgetProvider {

    private static final String ACTION_WIDGET_CLICK = "com.danamir.batterymonitor.WIDGET_CLICK";
    private static final String EXTRA_CLICK_ZONE = "click_zone";

    private static volatile boolean widgetsDirty = false;

    static void markWidgetsDirty() {
        widgetsDirty = true;
    }

    static boolean consumeWidgetsDirty() {
        boolean wasDirty = widgetsDirty;
        widgetsDirty = false;
        return wasDirty;
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        if (appWidgetIds == null || appWidgetIds.length == 0) {
            return;
        }
        final Context appContext = context.getApplicationContext();
        final int[] idsCopy = appWidgetIds.clone();
        final PendingResult pendingResult = goAsync();
        BackgroundExecutor.runRender(() -> {
            try {
                updateWidgetsNow(appContext, idsCopy);
            } finally {
                pendingResult.finish();
            }
        });
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager appWidgetManager, int appWidgetId, Bundle newOptions) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions);
        final Context appContext = context.getApplicationContext();
        final PendingResult pendingResult = goAsync();
        BackgroundExecutor.runRender(() -> {
            try {
                updateWidgetsNow(appContext, new int[]{appWidgetId});
            } finally {
                pendingResult.finish();
            }
        });
    }

    @Override
    public void onEnabled(Context context) {
        super.onEnabled(context);

        Intent batteryIntent = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (batteryIntent != null) {
            int level = batteryIntent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = batteryIntent.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
            int status = batteryIntent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);

            boolean isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                                 status == BatteryManager.BATTERY_STATUS_FULL;

            if (level >= 0 && scale > 0) {
                int batteryPct = (int) ((level / (float) scale) * 100);
                BatteryDataManager.getInstance(context).addDataPoint(batteryPct, isCharging);
                final PendingResult pendingResult = goAsync();
                BackgroundExecutor.flushPendingIo(pendingResult::finish);
            }
        }
    }

    @Override
    public void onDisabled(Context context) {
        super.onDisabled(context);
        Intent serviceIntent = new Intent(context, BatteryMonitorService.class);
        context.stopService(serviceIntent);
    }

    private static void updateWidgetsNow(Context context, int[] appWidgetIds) {
        if (appWidgetIds == null || appWidgetIds.length == 0) {
            return;
        }

        AppWidgetManager appWidgetManager = AppWidgetManager.getInstance(context);
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        boolean zoomedDisplay = prefs.getBoolean("zoomed_display", false);
        boolean unzoomedDisplay = prefs.getBoolean("unzoomed_display", false);
        int baseDisplayHours = BatteryUtils.getDisplayLengthHours(prefs, 48);
        int displayHours = baseDisplayHours;

        if (zoomedDisplay) {
            int zoomMult = prefs.getInt("display_zoom_mult", 10);
            displayHours = Math.max(1, displayHours / Math.max(1, zoomMult));
        } else if (unzoomedDisplay) {
            displayHours = prefs.getInt("display_unzoom_hours", 168);
        }

        // Fetch shared data once for all widgets in this update pass
        List<HybridBatteryData> hybridData =
            PreciseBatteryDataManager.getHybridDataPoints(context, displayHours, true);
        List<StatusData> statusData =
            StatusManager.getInstance(context).getStatusData("user_present", displayHours);

        long timestamp = System.currentTimeMillis();
        List<HybridBatteryData> reuseForValues = null;
        if (!zoomedDisplay && !unzoomedDisplay && !hybridData.isEmpty()) {
            long cutoffTime = timestamp - (displayHours * 3600000L);
            // Exclude leading pre-window point so widget rate matches notification rate
            reuseForValues = (hybridData.get(0).getTimestamp() < cutoffTime)
                    ? hybridData.subList(1, hybridData.size())
                    : hybridData;
        }
        Map<String, String> values = BatteryUtils.calculateValues(context, true, reuseForValues);

        float density = context.getResources().getDisplayMetrics().density;

        for (int appWidgetId : appWidgetIds) {
            updateSingleWidget(context, appWidgetManager, appWidgetId, hybridData, statusData,
                    values, displayHours, density, timestamp);
        }
        widgetsDirty = false;
    }

    private static void updateSingleWidget(Context context, AppWidgetManager appWidgetManager, int appWidgetId,
                                           List<HybridBatteryData> hybridData, List<StatusData> statusData,
                                           Map<String, String> values, int displayHours,
                                           float density, long timestamp) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.battery_widget);

        Bundle options = appWidgetManager.getAppWidgetOptions(appWidgetId);
        int widgetWidthDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 250);
        int widgetHeightDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 40);

        int width = (int) (widgetWidthDp * density);
        int height = (int) (widgetHeightDp * density);

        if (width < 100) width = (int) (250 * density);
        if (height < 100) height = (int) (40 * density);

        Bitmap bitmap = BatteryGraphGenerator.generateGraphBitmap(
            context,
            hybridData,
            statusData,
            displayHours,
            width,
            height,
            values
        );

        // Force launcher cache invalidation
        views.setContentDescription(R.id.battery_graph, "Widget:" + appWidgetId + "@" + timestamp);
        views.setImageViewBitmap(R.id.battery_graph, bitmap);

        setupClickZone(context, views, R.id.click_zone_top_left, "top_left");
        setupClickZone(context, views, R.id.click_zone_top, "top");
        setupClickZone(context, views, R.id.click_zone_top_right, "top_right");
        setupClickZone(context, views, R.id.click_zone_left, "left");
        setupClickZone(context, views, R.id.click_zone_center, "center");
        setupClickZone(context, views, R.id.click_zone_right, "right");
        setupClickZone(context, views, R.id.click_zone_bottom_left, "bottom_left");
        setupClickZone(context, views, R.id.click_zone_bottom, "bottom");
        setupClickZone(context, views, R.id.click_zone_bottom_right, "bottom_right");

        appWidgetManager.updateAppWidget(appWidgetId, views);
    }

    private static void setupClickZone(Context context, RemoteViews views, int viewId, String zoneName) {
        Intent intent = new Intent(context, BatteryWidgetProvider.class);
        intent.setAction(ACTION_WIDGET_CLICK);
        intent.putExtra(EXTRA_CLICK_ZONE, zoneName);

        int requestCode = zoneName.hashCode();
        PendingIntent pendingIntent = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        views.setOnClickPendingIntent(viewId, pendingIntent);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);

        if (ACTION_WIDGET_CLICK.equals(intent.getAction())) {
            String clickZone = intent.getStringExtra(EXTRA_CLICK_ZONE);
            handleWidgetClick(context, clickZone);
        }
    }

    private String getDefaultActionForZone(String zoneName) {
        switch (zoneName) {
            case "top_left":
                return "toggle_unzoom";
            case "left":
            case "bottom_left":
                return "switch_estimation_source";
            case "bottom":
                return "toggle_date_estimation";
            case "right":
            case "bottom_right":
                return "toggle_zoom";
            default:
                return "open_preferences";
        }
    }

    private void handleWidgetClick(Context context, String clickZone) {
        if (clickZone == null) {
            return;
        }
        EventLogManager eventLogManager = EventLogManager.getInstance(context);
        eventLogManager.logEvent("Widget clicked: " + clickZone);

        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        String zoneKey = "zone_action_" + clickZone;
        String action = prefs.getString(zoneKey, getDefaultActionForZone(clickZone));

        boolean needsUpdate = false;
        switch (action) {
            case "switch_estimation_source":
                boolean useLongTerm = prefs.getBoolean("use_long_term", false);
                prefs.edit().putBoolean("use_long_term", !useLongTerm).apply();
                needsUpdate = true;
                break;

            case "toggle_date_estimation":
                boolean showTimeEstimation = prefs.getBoolean("show_time_estimation", false);
                prefs.edit().putBoolean("show_time_estimation", !showTimeEstimation).apply();
                needsUpdate = true;
                break;

            case "toggle_zoom":
                boolean zoomedDisplay = prefs.getBoolean("zoomed_display", false);
                prefs.edit()
                    .putBoolean("zoomed_display", !zoomedDisplay)
                    .putBoolean("unzoomed_display", false)
                    .apply();
                needsUpdate = true;
                break;

            case "toggle_unzoom":
                boolean unzoomedDisplay = prefs.getBoolean("unzoomed_display", false);
                prefs.edit()
                    .putBoolean("unzoomed_display", !unzoomedDisplay)
                    .putBoolean("zoomed_display", false)
                    .apply();
                needsUpdate = true;
                break;

            case "show_precise_battery":
                PreciseBatteryCalculator calculator = PreciseBatteryCalculator.getInstance(context);
                double preciseBattery = calculator.getCalibratedBatteryPercentage(context);
                double estimatedCapacity = calculator.getEstimatedCapacityMah();
                int sampleCount = calculator.getSampleCount();

                String message = String.format(Locale.getDefault(),
                    "Precise Battery: %.1f%%\nEstimated Capacity: %.0f mAh\nSamples: %d",
                    preciseBattery, estimatedCapacity, sampleCount);
                Toast.makeText(context, message, Toast.LENGTH_LONG).show();

                String logMessage = String.format(Locale.US,
                    "Precise battery: %.1f%% (capacity: %.0f mAh, samples: %d)",
                    preciseBattery, estimatedCapacity, sampleCount);
                eventLogManager.logEvent(logMessage);
                break;

            case "open_preferences":
            default:
                Intent settingsIntent = new Intent(context, SettingsActivity.class);
                settingsIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                settingsIntent.putExtra(EXTRA_CLICK_ZONE, clickZone);
                context.startActivity(settingsIntent);
                break;
        }

        if (needsUpdate) {
            final Context appContext = context.getApplicationContext();
            final PendingResult pendingResult = goAsync();
            BackgroundExecutor.runRender(() -> {
                try {
                    AppWidgetManager appWidgetManager = AppWidgetManager.getInstance(appContext);
                    int[] appWidgetIds = appWidgetManager.getAppWidgetIds(
                        new ComponentName(appContext, BatteryWidgetProvider.class)
                    );
                    updateWidgetsNow(appContext, appWidgetIds);
                } finally {
                    pendingResult.finish();
                }
            });
        }
    }

    public static void updateAllWidgets(Context context) {
        updateAllWidgetsAsync(context, 0);
    }

    /**
     * Schedules an asynchronous widget update on the background render thread,
     * optionally debouncing rapid consecutive calls (e.g. slider drags in Settings).
     */
    public static void updateAllWidgetsAsync(Context context, long debounceMs) {
        if (context == null) {
            return;
        }
        final Context appContext = context.getApplicationContext();
        BackgroundExecutor.scheduleRender(() -> {
            AppWidgetManager appWidgetManager = AppWidgetManager.getInstance(appContext);
            int[] appWidgetIds = appWidgetManager.getAppWidgetIds(
                new ComponentName(appContext, BatteryWidgetProvider.class)
            );
            updateWidgetsNow(appContext, appWidgetIds);
        }, debounceMs);
    }
}
