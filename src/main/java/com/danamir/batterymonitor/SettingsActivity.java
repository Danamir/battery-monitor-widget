package com.danamir.batterymonitor;

import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.preference.PreferenceFragmentCompat;

import java.util.List;

public class SettingsActivity extends AppCompatActivity {

    static boolean isInternalDataKey(String key) {
        if (key == null) return true;
        switch (key) {
            case "battery_data":
            case "precise_battery_data":
            case "status_data":
            case "battery_event_log":
            case "capacity_samples":
            case "smoothed_capacity":
            case "last_system_percent":
            case "total_charge_time":
            case "total_discharge_time":
            case "mean_charge_rate":
            case "mean_discharge_rate":
            case "recent_colors":
                return true;
            default:
                return false;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        if (savedInstanceState == null) {
            getSupportFragmentManager()
                    .beginTransaction()
                    .replace(R.id.settings_container, new SettingsFragment())
                    .commit();
        }

        // Set up toolbar
        androidx.appcompat.widget.Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setTitle(R.string.settings_title);
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }

        // Start battery monitor service to display notification
        Intent serviceIntent = new Intent(this, BatteryMonitorService.class);
        startService(serviceIntent);
    }

    @Override
    public boolean onSupportNavigateUp() {
        onBackPressed();
        return true;
    }

    public static class SettingsFragment extends PreferenceFragmentCompat {
        private android.content.SharedPreferences.OnSharedPreferenceChangeListener preferenceChangeListener;
        private ColorSettingsManager colorSettingsManager;

        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            try {
                setPreferencesFromResource(R.xml.preferences, rootKey);
            } catch (ClassCastException e) {
                Log.e("SettingsFragment", "Could not load preferences", e);
            }

            android.content.SharedPreferences prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(getContext());

            // Initialize color settings manager
            colorSettingsManager = new ColorSettingsManager(getContext());

            // Migrate old preferences
            colorSettingsManager.migrateColorPreferences();

            // Register a global preference change listener for immediate updates
            preferenceChangeListener = (sharedPreferences, key) -> {
                if (isInternalDataKey(key) || "ignored_pref_key_example".equals(key)) {
                    return;
                }
                android.content.Context ctx = getContext();
                if (ctx == null) {
                    return;
                }
                BatteryWidgetProvider.updateAllWidgetsAsync(ctx, 75);
                if ("main_color".equals(key) || "text_color".equals(key) || "text_color_long_term".equals(key) || "grid_color".equals(key)) {
                    updateColorPreview(key);
                }
                // Update notification for relevant settings
                if ("low_target_percent".equals(key) || "high_target_percent".equals(key) || "display_length_hours".equals(key)
                    || "usage_calculation_time".equals(key) || "rounded_time_estimates".equals(key) || "estimation_source".equals(key)
                    || "use_precise_battery".equals(key)) {
                    if (BatteryMonitorService.isRunning()) {
                        BatteryMonitorService.refreshNotificationIfRunning();
                    } else {
                        Intent serviceIntent = new Intent(ctx, BatteryMonitorService.class);
                        ctx.startService(serviceIntent);
                    }
                }
            };
            prefs.registerOnSharedPreferenceChangeListener(preferenceChangeListener);

            // Setup preference listeners
            CustomSeekBarPreference subdivisionPref =
                    findPreference("gridVerticalIntervalSubdivisionPref");
            androidx.preference.Preference backgroundColorPref =
                    findPreference("main_color");
            CustomSeekBarPreference usageCalculationTimePref =
                    findPreference("usage_calculation_time");

            if (subdivisionPref != null) {
                // Only enforce minimum if a value is actually stored (not using default)
                if (prefs.contains("gridVerticalIntervalSubdivisionPref") && subdivisionPref.getValue() < 1) {
                    subdivisionPref.setValue(1);
                }

                // Enforce minimum value of 1
                subdivisionPref.setOnPreferenceChangeListener((preference, newValue) -> {
                    int value = (int) newValue;
                    if (value < 1) {
                        return false; // Reject values less than 1
                    }
                    return true;
                });
            }

            if (usageCalculationTimePref != null) {
                // Only enforce minimum if a value is actually stored (not using default)
                if (prefs.contains("usage_calculation_time") && usageCalculationTimePref.getValue() < 1) {
                    usageCalculationTimePref.setValue(1);
                }

                // Enforce minimum value of 1
                usageCalculationTimePref.setOnPreferenceChangeListener((preference, newValue) -> {
                    int value = (int) newValue;
                    if (value < 1) {
                        return false; // Reject values less than 1
                    }
                    return true;
                });
            }

            if (backgroundColorPref != null) {
                updateColorPreferenceSummary(backgroundColorPref, "main_color");
                backgroundColorPref.setOnPreferenceClickListener(preference -> {
                    showColorPickerDialog("main_color", "Background Color");
                    return true;
                });
            }

            androidx.preference.Preference textColorPref = findPreference("text_color");
            if (textColorPref != null) {
                updateColorPreferenceSummary(textColorPref, "text_color");
                textColorPref.setOnPreferenceClickListener(preference -> {
                    showColorPickerDialog("text_color", "Text Color");
                    return true;
                });
            }

            androidx.preference.Preference textColorLongTermPref = findPreference("text_color_long_term");
            if (textColorLongTermPref != null) {
                updateColorPreferenceSummary(textColorLongTermPref, "text_color_long_term");
                textColorLongTermPref.setOnPreferenceClickListener(preference -> {
                    showColorPickerDialog("text_color_long_term", "Long-term text Color");
                    return true;
                });
            }

            androidx.preference.Preference gridColorPref = findPreference("grid_color");
            if (gridColorPref != null) {
                updateColorPreferenceSummary(gridColorPref, "grid_color");
                gridColorPref.setOnPreferenceClickListener(preference -> {
                    showColorPickerDialog("grid_color", "Grid Color");
                    return true;
                });
            }

            androidx.preference.Preference eventLogPref = findPreference("view_event_log");
            if (eventLogPref != null) {
                eventLogPref.setOnPreferenceClickListener(preference -> {
                    showEventLogDialog();
                    return true;
                });
            }

            androidx.preference.Preference resetStatsPref = findPreference("reset_statistics");
            if (resetStatsPref != null) {
                resetStatsPref.setOnPreferenceClickListener(preference -> {
                    showResetStatisticsDialog();
                    return true;
                });
            }

            androidx.preference.Preference clearPrefsPref = findPreference("clear_preferences");
            if (clearPrefsPref != null) {
                clearPrefsPref.setOnPreferenceClickListener(preference -> {
                    showClearPreferencesDialog();
                    return true;
                });
            }
        }

        private void updateColorPreferenceSummary(androidx.preference.Preference colorPref, String key) {
            // Summary is now displayed from XML, no need to set it dynamically
        }

        private void updateColorPreview(String changedKey) {
            androidx.preference.Preference pref = findPreference(changedKey);
            if (pref instanceof ColorPreference) {
                ((ColorPreference) pref).refreshPreview();
            }
        }

        private void showColorPickerDialog(String colorKey, String title) {
            colorSettingsManager.showColorPickerDialog(colorKey, title);
        }

        private void showEventLogDialog() {
            BatteryDataManager dataManager = BatteryDataManager.getInstance(getContext());
            List<String> eventLog = dataManager.getEventLog();

            // Create scrollable text view
            android.widget.TextView textView = new android.widget.TextView(getContext());
            textView.setPadding(40, 40, 40, 40);
            textView.setTextIsSelectable(true);
            textView.setTextSize(12);

            StringBuilder logText = new StringBuilder();

            // Add all-time statistics at the top
            double meanChargeRate = DataProvider.getMeanChargeRate(getContext());
            double meanDischargeRate = DataProvider.getMeanDischargeRate(getContext());
            long totalChargeTime = DataProvider.getTotalChargeTime(getContext());
            long totalDischargeTime = DataProvider.getTotalDischargeTime(getContext());

            logText.append("=== All-Time Statistics ===\n");

            if (totalChargeTime > 0) {
                logText.append(String.format("Mean Charge Rate: %.2f %%/hour\n", meanChargeRate));
                logText.append(String.format("Total Charge Time: %s\n", BatteryUtils.formatDuration(totalChargeTime)));
            } else {
                logText.append("Mean Charge Rate: No data\n");
                logText.append("Total Charge Time: No data\n");
            }

            if (totalDischargeTime > 0) {
                logText.append(String.format("Mean Discharge Rate: %.2f %%/hour\n", meanDischargeRate));
                logText.append(String.format("Total Discharge Time: %s\n", BatteryUtils.formatDuration(totalDischargeTime)));
            } else {
                logText.append("Mean Discharge Rate: No data\n");
                logText.append("Total Discharge Time: No data\n");
            }

            logText.append("\n=== Event Log ===\n");

            if (eventLog.isEmpty()) {
                logText.append(getString(R.string.event_log_empty));
            } else {
                // Display in reverse order (newest first)
                for (int i = eventLog.size() - 1; i >= 0; i--) {
                    logText.append(eventLog.get(i));
                    if (i > 0) {
                        logText.append("\n");
                    }
                }
            }

            textView.setText(logText.toString());

            // Wrap in ScrollView
            android.widget.ScrollView scrollView = new android.widget.ScrollView(getContext());
            scrollView.addView(textView);

            new AlertDialog.Builder(getContext())
                    .setTitle(R.string.event_log_dialog_title)
                    .setView(scrollView)
                    .setPositiveButton("OK", null)
                    .setNeutralButton(R.string.event_log_clear, (dialog, which) -> {
                        new AlertDialog.Builder(getContext())
                                .setTitle("Clear Event Log")
                                .setMessage("Are you sure you want to clear the event log?")
                                .setPositiveButton("Clear", (d, w) -> {
                                    dataManager.clearEventLog();
                                    android.widget.Toast.makeText(getContext(), "Event log cleared", android.widget.Toast.LENGTH_SHORT).show();
                                })
                                .setNegativeButton("Cancel", null)
                                .show();
                    })
                    .show();
        }

        private void showResetStatisticsDialog() {
            new AlertDialog.Builder(getContext())
                    .setTitle("Recalculate All-Time Statistics")
                    .setMessage("This will recalculate all-time charge/discharge rates and times from your stored battery data.\n\nAre you sure?")
                    .setPositiveButton("Recalculate", (dialog, which) -> {
                        BatteryDataManager dataManager = BatteryDataManager.getInstance(getContext());
                        dataManager.recalculateStatistics();
                        android.widget.Toast.makeText(getContext(), "Statistics recalculated", android.widget.Toast.LENGTH_SHORT).show();
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
        }

        private void showClearPreferencesDialog() {
            new AlertDialog.Builder(getContext())
                    .setTitle("Clear App Preferences")
                    .setMessage("This will reset all settings to their default values. Battery data will be preserved.\n\nAre you sure?")
                    .setPositiveButton("Clear", (dialog, which) -> {
                        android.content.SharedPreferences prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(getContext());
                        
                        // Save data that should be preserved
                        String batteryData = prefs.getString("battery_data", "[]");
                        String preciseBatteryData = prefs.getString("precise_battery_data", "[]");
                        String statusData = prefs.getString("status_data", "[]");
                        String eventLog = prefs.getString("battery_event_log", "[]");
                        String capacitySamples = prefs.getString("capacity_samples", "[]");
                        long smoothedCapacity = prefs.getLong("smoothed_capacity", Double.doubleToRawLongBits(-1.0));
                        int lastSystemPercent = prefs.getInt("last_system_percent", -1);
                        long totalChargeTime = prefs.getLong("total_charge_time", 0);
                        long totalDischargeTime = prefs.getLong("total_discharge_time", 0);
                        long meanChargeRate = prefs.getLong("mean_charge_rate", 0);
                        long meanDischargeRate = prefs.getLong("mean_discharge_rate", 0);

                        // Clear all preferences
                        android.content.SharedPreferences.Editor editor = prefs.edit();
                        editor.clear();

                        // Restore preserved data
                        editor.putString("battery_data", batteryData);
                        editor.putString("precise_battery_data", preciseBatteryData);
                        editor.putString("status_data", statusData);
                        editor.putString("battery_event_log", eventLog);
                        editor.putString("capacity_samples", capacitySamples);
                        editor.putLong("smoothed_capacity", smoothedCapacity);
                        editor.putInt("last_system_percent", lastSystemPercent);
                        editor.putLong("total_charge_time", totalChargeTime);
                        editor.putLong("total_discharge_time", totalDischargeTime);
                        editor.putLong("mean_charge_rate", meanChargeRate);
                        editor.putLong("mean_discharge_rate", meanDischargeRate);
                        editor.apply();

                        // Refresh the preference screen
                        getPreferenceScreen().removeAll();
                        setPreferencesFromResource(R.xml.preferences, null);

                        android.widget.Toast.makeText(getContext(), "Preferences cleared", android.widget.Toast.LENGTH_SHORT).show();
                        BatteryWidgetProvider.updateAllWidgets(getContext());
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
        }

        @Override
        public void onDestroy() {
            super.onDestroy();
            if (preferenceChangeListener != null && getContext() != null) {
                android.content.SharedPreferences prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(getContext());
                prefs.unregisterOnSharedPreferenceChangeListener(preferenceChangeListener);
            }
        }
    }
}
