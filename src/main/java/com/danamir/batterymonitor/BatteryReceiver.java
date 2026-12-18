package com.danamir.batterymonitor;

import android.appwidget.AppWidgetManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.BatteryManager;
import android.os.Build;
import android.os.PowerManager;
import android.util.Log;
import androidx.preference.PreferenceManager;

public class BatteryReceiver extends BroadcastReceiver {
    private static final String TAG = "BatteryReceiver";

    /**
     * Records battery state from an ACTION_BATTERY_CHANGED intent into the data managers.
     *
     * @return true if either standard or precise battery data was updated
     */
    static boolean recordBatteryFromIntent(Context context, Intent batteryIntent) {
        if (batteryIntent == null) {
            return false;
        }
        int level = batteryIntent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = batteryIntent.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        int status = batteryIntent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);

        boolean isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                             status == BatteryManager.BATTERY_STATUS_FULL;

        if (level < 0 || scale <= 0) {
            return false;
        }

        int batteryPct = (int) ((level / (float) scale) * 100);
        boolean changed = BatteryDataManager.getInstance(context).addDataPoint(batteryPct, isCharging);

        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        if (prefs.getBoolean("use_precise_battery", false)) {
            PreciseBatteryCalculator calculator = PreciseBatteryCalculator.getInstance(context);
            float preciseLevel = (float) calculator.getCalibratedBatteryPercentage(context);
            if (PreciseBatteryDataManager.getInstance(context).addDataPoint(preciseLevel, isCharging)) {
                changed = true;
            }
        }

        return changed;
    }

    private static boolean updateCurrentBatteryStatus(Context context) {
        Intent batteryIntent = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        return recordBatteryFromIntent(context, batteryIntent);
    }

    private static boolean isScreenInteractive(Context context) {
        PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        return pm == null || pm.isInteractive();
    }

    private static void ensureServiceOrRefreshNotification(Context context) {
        if (BatteryMonitorService.isRunning()) {
            BatteryMonitorService.refreshNotificationIfRunning();
            return;
        }

        AppWidgetManager appWidgetManager = AppWidgetManager.getInstance(context);
        int[] appWidgetIds = appWidgetManager.getAppWidgetIds(
            new ComponentName(context, BatteryWidgetProvider.class)
        );
        if (appWidgetIds != null && appWidgetIds.length > 0) {
            startMonitorService(context);
        }
    }

    private static void startMonitorService(Context context) {
        Intent serviceIntent = new Intent(context, BatteryMonitorService.class);
        try {
            context.startForegroundService(serviceIntent);
        } catch (Exception e) {
            Log.e(TAG, "Failed to start BatteryMonitorService", e);
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (action == null) {
            return;
        }

        if (Intent.ACTION_CONFIGURATION_CHANGED.equals(action)) {
            if (isScreenInteractive(context)) {
                BatteryWidgetProvider.updateAllWidgetsAsync(context, 0);
            } else {
                BatteryWidgetProvider.markWidgetsDirty();
            }
            return;
        }

        if (Intent.ACTION_USER_PRESENT.equals(action)) {
            StatusManager.getInstance(context).startStatus("user_present", System.currentTimeMillis());
            EventLogManager.getInstance(context).logEvent("Device unlocked");

            updateCurrentBatteryStatus(context);
            BatteryMonitorService.onScreenInteractiveChanged(true);
            BatteryWidgetProvider.updateAllWidgetsAsync(context, 0);
            ensureServiceOrRefreshNotification(context);
            return;
        }

        if (Intent.ACTION_SCREEN_OFF.equals(action)) {
            StatusManager.getInstance(context).endStatus("user_present", System.currentTimeMillis());
            BatteryMonitorService.onScreenInteractiveChanged(false);
            // Screen is now off — mark widgets dirty instead of rendering an invisible bitmap
            BatteryWidgetProvider.markWidgetsDirty();
            return;
        }

        if (Intent.ACTION_SCREEN_ON.equals(action)) {
            boolean dataChanged = updateCurrentBatteryStatus(context);
            BatteryMonitorService.onScreenInteractiveChanged(true);
            if (BatteryWidgetProvider.consumeWidgetsDirty() || dataChanged) {
                BatteryWidgetProvider.updateAllWidgetsAsync(context, 0);
            }
            BatteryMonitorService.refreshNotificationIfRunning();
            return;
        }

        if (Intent.ACTION_BATTERY_CHANGED.equals(action)) {
            boolean dataChanged = recordBatteryFromIntent(context, intent);
            if (!dataChanged) {
                // Only start service if not yet running and widgets exist
                if (!BatteryMonitorService.isRunning()) {
                    ensureServiceOrRefreshNotification(context);
                }
                return;
            }

            if (isScreenInteractive(context)) {
                BatteryWidgetProvider.updateAllWidgetsAsync(context, 0);
            } else {
                BatteryWidgetProvider.markWidgetsDirty();
            }

            ensureServiceOrRefreshNotification(context);
            return;
        }

        if (Intent.ACTION_BOOT_COMPLETED.equals(action)) {
            AppWidgetManager appWidgetManager = AppWidgetManager.getInstance(context);
            int[] appWidgetIds = appWidgetManager.getAppWidgetIds(
                new ComponentName(context, BatteryWidgetProvider.class)
            );
            if (appWidgetIds != null && appWidgetIds.length > 0) {
                startMonitorService(context);
            }
        }
    }
}
