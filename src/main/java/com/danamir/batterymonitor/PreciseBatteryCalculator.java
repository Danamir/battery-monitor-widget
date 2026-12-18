package com.danamir.batterymonitor;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.BatteryManager;
import android.util.JsonReader;
import androidx.preference.PreferenceManager;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class PreciseBatteryCalculator {

    private static final int MIN_SAMPLES = 5;
    private static final int MAX_SAMPLES = 50;
    private static final int CALIBRATION_MIN_PERCENT = 15;
    private static final int CALIBRATION_MAX_PERCENT = 95;
    private static final double MAX_DEVIATION_PERCENT = 2.0;
    private static final long SAMPLE_RETENTION_MS = 7L * 24 * 60 * 60 * 1000; // 7 days
    private static final long MIN_SAMPLE_INTERVAL_MS = 5 * 60 * 1000; // 5 minutes

    // SharedPreferences keys
    private static final String PREF_CAPACITY_SAMPLES = "capacity_samples";
    private static final String PREF_SMOOTHED_CAPACITY = "smoothed_capacity";
    private static final String PREF_LAST_SYSTEM_PERCENT = "last_system_percent";

    private static volatile PreciseBatteryCalculator instance;

    private final List<CapacitySample> samples = new ArrayList<>();
    private double smoothedCapacity = -1;
    private int lastSystemPercent = -1;
    private boolean dataLoaded = false;

    public static PreciseBatteryCalculator getInstance(Context context) {
        PreciseBatteryCalculator local = instance;
        if (local == null) {
            synchronized (PreciseBatteryCalculator.class) {
                local = instance;
                if (local == null) {
                    local = new PreciseBatteryCalculator();
                    local.loadData(context.getApplicationContext());
                    local.dataLoaded = true;
                    instance = local;
                }
            }
        }
        return local;
    }

    static class CapacitySample {
        final int systemPercent;
        final double chargeMah;
        final long timestamp;

        CapacitySample(int systemPercent, double chargeMah, long timestamp) {
            this.systemPercent = systemPercent;
            this.chargeMah = chargeMah;
            this.timestamp = timestamp;
        }
    }

    /**
     * Returns a calibrated battery percentage with decimal precision.
     * Falls back to system percentage if calibration is not yet reliable.
     */
    public synchronized double getCalibratedBatteryPercentage(Context context) {
        if (!dataLoaded) {
            loadData(context.getApplicationContext());
            dataLoaded = true;
        }

        BatteryManager bm = (BatteryManager) context.getSystemService(Context.BATTERY_SERVICE);
        if (bm == null) return 0.0;

        int systemPercent = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        long chargeCounterMicro = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);

        if (systemPercent <= 0 || chargeCounterMicro <= 0) {
            return systemPercent > 0 ? (double) systemPercent : 0.0;
        }

        double currentMah = Math.abs(chargeCounterMicro) / 1000.0;

        storeSample(context, systemPercent, currentMah);
        updateCapacityEstimate(context, systemPercent, currentMah);

        if (smoothedCapacity > 0) {
            double precisePercent = (currentMah / smoothedCapacity) * 100.0;

            if (precisePercent >= 0 && precisePercent <= 100
                    && Math.abs(precisePercent - systemPercent) <= MAX_DEVIATION_PERCENT) {
                return precisePercent;
            }
        }

        return (double) systemPercent;
    }

    private void storeSample(Context context, int systemPercent, double chargeMah) {
        if (systemPercent >= CALIBRATION_MIN_PERCENT
            && systemPercent <= CALIBRATION_MAX_PERCENT
            && chargeMah > 0) {

            long currentTime = System.currentTimeMillis();

            if (!samples.isEmpty()) {
                long lastSampleTime = samples.get(samples.size() - 1).timestamp;
                if (currentTime - lastSampleTime < MIN_SAMPLE_INTERVAL_MS) {
                    return;
                }
            }

            samples.add(new CapacitySample(systemPercent, chargeMah, currentTime));

            long cutoffTime = currentTime - SAMPLE_RETENTION_MS;
            samples.removeIf(s -> s.timestamp < cutoffTime);

            if (samples.size() > MAX_SAMPLES) {
                samples.subList(0, samples.size() - MAX_SAMPLES).clear();
            }

            saveSamples(context);
        }
    }

    private void updateCapacityEstimate(Context context, int systemPercent, double currentMah) {
        boolean changed = false;

        if (systemPercent != lastSystemPercent
            && systemPercent >= CALIBRATION_MIN_PERCENT
            && systemPercent <= CALIBRATION_MAX_PERCENT) {

            double impliedCapacity = currentMah / (systemPercent / 100.0);

            if (smoothedCapacity <= 0) {
                smoothedCapacity = impliedCapacity;
            } else {
                smoothedCapacity = (smoothedCapacity * 0.75) + (impliedCapacity * 0.25);
            }

            lastSystemPercent = systemPercent;
            changed = true;
        }

        if (samples.size() >= MIN_SAMPLES) {
            double medianCapacity = calculateMedianCapacity();

            if (medianCapacity > 0) {
                if (smoothedCapacity <= 0) {
                    smoothedCapacity = medianCapacity;
                    changed = true;
                } else {
                    double deviation = Math.abs(smoothedCapacity - medianCapacity) / medianCapacity;
                    if (deviation > 0.10) {
                        smoothedCapacity = (smoothedCapacity * 0.7) + (medianCapacity * 0.3);
                        changed = true;
                    }
                }
            }
        }

        if (changed) {
            saveCapacityData(context);
        }
    }

    private double calculateMedianCapacity() {
        int size = samples.size();
        if (size < MIN_SAMPLES) {
            return 0;
        }

        double[] capacities = new double[size];
        for (int i = 0; i < size; i++) {
            CapacitySample sample = samples.get(i);
            capacities[i] = (sample.chargeMah * 100.0) / sample.systemPercent;
        }

        Arrays.sort(capacities);

        if ((size & 1) == 0) {
            return (capacities[size / 2 - 1] + capacities[size / 2]) / 2.0;
        } else {
            return capacities[size / 2];
        }
    }

    public synchronized double getEstimatedCapacityMah() {
        return smoothedCapacity;
    }

    public synchronized int getSampleCount() {
        return samples.size();
    }

    private void loadData(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);

        String samplesJson = prefs.getString(PREF_CAPACITY_SAMPLES, "[]");
        samples.clear();
        if (samplesJson != null && samplesJson.length() > 2) {
            try (JsonReader reader = new JsonReader(new StringReader(samplesJson))) {
                reader.beginArray();
                while (reader.hasNext()) {
                    int percent = 0;
                    double mah = 0;
                    long timestamp = 0;
                    reader.beginObject();
                    while (reader.hasNext()) {
                        String name = reader.nextName();
                        if ("percent".equals(name)) {
                            percent = reader.nextInt();
                        } else if ("mah".equals(name)) {
                            mah = reader.nextDouble();
                        } else if ("timestamp".equals(name)) {
                            timestamp = reader.nextLong();
                        } else {
                            reader.skipValue();
                        }
                    }
                    reader.endObject();
                    samples.add(new CapacitySample(percent, mah, timestamp));
                }
                reader.endArray();
            } catch (IOException | IllegalStateException e) {
                samples.clear();
            }
        }

        smoothedCapacity = Double.longBitsToDouble(
            prefs.getLong(PREF_SMOOTHED_CAPACITY, Double.doubleToRawLongBits(-1.0))
        );

        lastSystemPercent = prefs.getInt(PREF_LAST_SYSTEM_PERCENT, -1);
    }

    private void saveSamples(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        int n = samples.size();
        StringBuilder sb = new StringBuilder(Math.max(16, n * 56));
        sb.append('[');
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append(',');
            CapacitySample sample = samples.get(i);
            sb.append("{\"percent\":").append(sample.systemPercent)
              .append(",\"mah\":").append(sample.chargeMah)
              .append(",\"timestamp\":").append(sample.timestamp)
              .append('}');
        }
        sb.append(']');

        prefs.edit()
            .putString(PREF_CAPACITY_SAMPLES, sb.toString())
            .apply();
    }

    private void saveCapacityData(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);

        prefs.edit()
            .putLong(PREF_SMOOTHED_CAPACITY, Double.doubleToRawLongBits(smoothedCapacity))
            .putInt(PREF_LAST_SYSTEM_PERCENT, lastSystemPercent)
            .apply();
    }
}
