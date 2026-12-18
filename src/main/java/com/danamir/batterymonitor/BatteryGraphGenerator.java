package com.danamir.batterymonitor;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Picture;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.util.DisplayMetrics;
import androidx.core.content.ContextCompat;
import androidx.preference.PreferenceManager;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class BatteryGraphGenerator {

    private static final Typeface SANS_SERIF = Typeface.create("sans-serif", Typeface.NORMAL);

    /**
     * Linearly blend between two colors based on a ratio.
     */
    private static int blendColors(int color1, int color2, float ratio) {
        return blendColors(color1, color2, ratio, false);
    }

    /**
     * Linearly blend between two colors based on a ratio.
     */
    private static int blendColors(int color1, int color2, float ratio, boolean useAlpha) {
        if (useAlpha) {
            ratio = ratio * ((color2 >>> 24) & 0xFF) / 255.0f;
        }
        float inverseRatio = 1.0f - ratio;

        int r = (int) (((color1 >> 16) & 0xFF) * inverseRatio + ((color2 >> 16) & 0xFF) * ratio);
        int g = (int) (((color1 >> 8) & 0xFF) * inverseRatio + ((color2 >> 8) & 0xFF) * ratio);
        int b = (int) ((color1 & 0xFF) * inverseRatio + (color2 & 0xFF) * ratio);
        int a = (int) (((color1 >>> 24) & 0xFF) * inverseRatio + ((color2 >>> 24) & 0xFF) * ratio);

        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    /**
     * Blend between two colors using a logarithmic scale with precomputed 1 / ln(logBase).
     */
    private static int blendColorsLog(int color1, int color2, float ratio, boolean useAlpha, double logBaseMinusOne, double invLogBase) {
        if (invLogBase <= 0.0) {
            return blendColors(color1, color2, ratio, useAlpha);
        }

        if (useAlpha) {
            ratio = ratio * ((color2 >>> 24) & 0xFF) / 255.0f;
        }

        float logRatio = (float) (Math.log(1.0 + ratio * logBaseMinusOne) * invLogBase);
        float inverseRatio = 1.0f - logRatio;

        int r = (int) (((color1 >> 16) & 0xFF) * inverseRatio + ((color2 >> 16) & 0xFF) * logRatio);
        int g = (int) (((color1 >> 8) & 0xFF) * inverseRatio + ((color2 >> 8) & 0xFF) * logRatio);
        int b = (int) ((color1 & 0xFF) * inverseRatio + (color2 & 0xFF) * logRatio);
        int a = (int) (((color1 >>> 24) & 0xFF) * inverseRatio + ((color2 >>> 24) & 0xFF) * logRatio);

        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    /**
     * Parse time string in HH:mm format to minutes since midnight.
     */
    private static int parseTimeToMinutes(String timeStr) {
        if (timeStr == null) return -1;
        int colon = timeStr.indexOf(':');
        if (colon <= 0 || colon >= timeStr.length() - 1) return -1;
        try {
            int hours = Integer.parseInt(timeStr.substring(0, colon));
            int minutes = Integer.parseInt(timeStr.substring(colon + 1));
            return hours * 60 + minutes;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * Parse human-readable time interval to milliseconds.
     * Supports formats like: "10 seconds", "10s", "20m", "30mn", "60 minutes", "1h", "6 hours"
     */
    private static long parseIntervalToMillis(String intervalStr) {
        if (intervalStr == null) {
            return -1;
        }
        String str = intervalStr.trim().toLowerCase(Locale.ROOT);
        if (str.isEmpty()) {
            return -1;
        }

        try {
            StringBuilder numberPart = new StringBuilder(8);
            String unitPart = "";

            for (int i = 0, len = str.length(); i < len; i++) {
                char c = str.charAt(i);
                if (Character.isDigit(c) || c == '.') {
                    numberPart.append(c);
                } else if (Character.isLetter(c)) {
                    unitPart = str.substring(i).trim();
                    break;
                } else if (c == ' ' && numberPart.length() > 0) {
                    unitPart = str.substring(i).trim();
                    break;
                }
            }

            if (numberPart.length() == 0) {
                return -1;
            }

            double value = Double.parseDouble(numberPart.toString());

            long multiplier;
            if (unitPart.isEmpty() || unitPart.equals("h") || unitPart.equals("hrs") ||
                unitPart.equals("hour") || unitPart.equals("hours")) {
                multiplier = 3600000L;
            } else if (unitPart.equals("m") || unitPart.equals("mn") || unitPart.equals("min") ||
                       unitPart.equals("minute") || unitPart.equals("minutes")) {
                multiplier = 60000L;
            } else if (unitPart.equals("s") || unitPart.equals("sec") || unitPart.equals("second") ||
                       unitPart.equals("seconds")) {
                multiplier = 1000L;
            } else {
                return -1;
            }

            return (long) (value * multiplier);
        } catch (Exception e) {
            return -1;
        }
    }

    /**
     * Get the appropriate line color for a given battery level with blending.
     */
    private static int getBlendedLineColor(float level, boolean isCharging,
                                           int normalColor, int lowColor, int criticalColor, int chargingColor,
                                           int lowLevel, int criticalLevel, int blendValue) {
        if (isCharging) {
            return chargingColor;
        }

        if (level <= criticalLevel) {
            return criticalColor;
        }

        if (level < criticalLevel + blendValue && level <= lowLevel) {
            int criticalBlendRange = Math.min(blendValue, lowLevel - criticalLevel);
            if (criticalBlendRange > 0 && level <= criticalLevel + criticalBlendRange) {
                float ratio = (level - criticalLevel) / criticalBlendRange;
                return blendColors(criticalColor, lowColor, ratio);
            } else {
                return lowColor;
            }
        }

        if (level <= lowLevel) {
            return lowColor;
        }

        if (blendValue > 0 && level < lowLevel + blendValue) {
            float ratio = (level - lowLevel) / blendValue;
            return blendColors(lowColor, normalColor, ratio);
        }

        return normalColor;
    }

    /**
     * Generate graph directly onto a Bitmap (skips Picture record + replay overhead).
     */
    public static Bitmap generateGraphBitmap(Context context, List<HybridBatteryData> hybridData,
                                             List<StatusData> statusData, int displayHours,
                                             int width, int height, Map<String, String> precomputedValues) {
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        drawGraph(context, canvas, hybridData, statusData, displayHours, width, height, precomputedValues);
        return bitmap;
    }

    /**
     * Generate graph as Picture for backward compatibility.
     */
    public static Picture generateGraphAsPicture(Context context, List<HybridBatteryData> hybridData,
                                                 List<StatusData> statusData, int displayHours,
                                                 int width, int height) {
        Picture picture = new Picture();
        Canvas canvas = picture.beginRecording(width, height);
        drawGraph(context, canvas, hybridData, statusData, displayHours, width, height, null);
        picture.endRecording();
        return picture;
    }

    private static void drawGraph(Context context, Canvas canvas, List<HybridBatteryData> dataPoints,
                                  List<StatusData> statusData, int displayHours, int width, int height,
                                  Map<String, String> precomputedValues) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);

        boolean usageRateFill = prefs.getBoolean("usage_rate_fill", true);
        boolean usageRateLine = prefs.getBoolean("usage_rate_line", false);
        boolean fillWithLineColor = prefs.getBoolean("fill_with_line_color", false);
        int paddingHorizontalDp = prefs.getInt("horizontal_padding", 0);
        int paddingVerticalDp = prefs.getInt("vertical_padding", 0);
        int backgroundColor = prefs.getInt("main_color", 0x1A000000);

        DisplayMetrics displayMetrics = context.getResources().getDisplayMetrics();
        float density = displayMetrics.density;
        int paddingHorizontal = (int) (paddingHorizontalDp * density);
        int paddingVertical = (int) (paddingVerticalDp * density);
        float labelTextSize = 12f * density;
        int batteryTextSizeDp = prefs.getInt("batteryTextSize", 16);
        float batteryTextSize = batteryTextSizeDp * density;

        int textColor = prefs.getInt("text_color", 0xFFFFFFFF);
        int textColorLongTerm = prefs.getInt("text_color_long_term", 0xFFD7FFD7);
        int gridColor = prefs.getInt("grid_color", 0x33CCCCCC);

        // Single consistent timestamp for the entire render pass
        final long now = System.currentTimeMillis();
        final long timeRange = displayHours * 3600000L;
        final long startTime = now - timeRange;
        final float graphWidthF = width - 2 * paddingHorizontal;
        final float graphHeightF = height - 2 * paddingVertical;
        final float invTimeRange = 1.0f / (float) timeRange;

        Paint backgroundPaint = new Paint();
        backgroundPaint.setColor(backgroundColor);
        backgroundPaint.setStyle(Paint.Style.FILL);

        Paint gridPaint = new Paint();
        gridPaint.setColor(gridColor);
        gridPaint.setStrokeWidth(1f * density);
        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setAntiAlias(true);

        Paint textPaint = new Paint();
        textPaint.setColor(textColor);
        textPaint.setTextSize(labelTextSize);
        textPaint.setAntiAlias(true);

        float graphLineWidth = prefs.getFloat("graphLineWidth", 2.5f);

        String nightStartStr = prefs.getString("night_start", "00:00");
        String nightEndStr = prefs.getString("night_end", "06:00");
        int nightStartMinutes = parseTimeToMinutes(nightStartStr);
        int nightEndMinutes = parseTimeToMinutes(nightEndStr);
        if (nightStartMinutes == -1) nightStartMinutes = 0;
        if (nightEndMinutes == -1) nightEndMinutes = 360;

        int fillColor = prefs.getInt("graph_fill_color", 0x66000000);
        int nightFillColor = prefs.getInt("graph_night_fill_color", 0x1AB6B6FF);

        Paint fillPaint = new Paint();
        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setAntiAlias(true);

        int batteryLowLevel = prefs.getInt("battery_low_level", 35);
        int batteryCriticalLevel = prefs.getInt("battery_critical_level", 20);
        int blendValue = prefs.getInt("battery_blend_value", 20);

        float highUsageThreshold = prefs.getFloat("high_usage_level", 10.0f);
        float lowUsageThreshold = prefs.getFloat("low_usage_threshold", 1.0f);
        float highUsageBlend = prefs.getBoolean("high_usage_blend", true) ? highUsageThreshold : 1.0f;
        int highUsageColor = prefs.getInt("high_usage_color", 0xBFFF00FF);
        int highUsageRangeMinutes = prefs.getInt("high_usage_range", 30);
        double blendCurve = prefs.getFloat("blend_curve", 2.0f);
        double logBaseMinusOne = blendCurve - 1.0;
        double invLogBase = (blendCurve > 1.0) ? (1.0 / Math.log(blendCurve)) : 0.0;
        String highUsageAverage = prefs.getString("high_usage_average", "hybrid");

        int smoothingLevel = prefs.getInt("smoothing_level", 2);
        boolean zoomedDisplay = prefs.getBoolean("zoomed_display", false);
        boolean unzoomedDisplay = prefs.getBoolean("unzoomed_display", false);
        int zoomMult = prefs.getInt("display_zoom_mult", 10);

        float minY = prefs.getInt("min_y_axis", 0);
        float maxY = prefs.getInt("max_y_axis", 100);
        if (minY >= maxY) {
            minY = 0f;
            maxY = 100f;
        }

        // Crop graph to target if enabled and no data above target
        if (prefs.getBoolean("crop_to_target", false)) {
            int highTargetPercent = prefs.getInt("high_target_percent", 80) + 2;
            boolean hasDataAboveTarget = false;

            if (dataPoints != null && !dataPoints.isEmpty()) {
                for (int i = 0, n = dataPoints.size(); i < n; i++) {
                    HybridBatteryData data = dataPoints.get(i);
                    if (data.getTimestamp() >= startTime && data.getBatteryLevel() > highTargetPercent) {
                        hasDataAboveTarget = true;
                        break;
                    }
                }
            }

            if (!hasDataAboveTarget && maxY > highTargetPercent) {
                maxY = highTargetPercent;
                if (minY >= maxY) {
                    minY = 0f;
                }
            }
        }

        // Apply vertical zoom if zoomed display is enabled
        if (zoomedDisplay && zoomMult > 1 && dataPoints != null && !dataPoints.isEmpty()) {
            float originalRange = maxY - minY;
            float newRange = Math.max(1f, originalRange / zoomMult);

            HybridBatteryData lastPoint = dataPoints.get(dataPoints.size() - 1);
            float currentLevel = lastPoint.getBatteryLevel();

            float minBatteryLevel = Float.MAX_VALUE;
            float maxBatteryLevel = -Float.MAX_VALUE;
            float firstVisibleLevel = dataPoints.get(0).getBatteryLevel();
            boolean foundVisible = false;

            for (int i = 0, n = dataPoints.size(); i < n; i++) {
                HybridBatteryData data = dataPoints.get(i);
                if (data.getTimestamp() < startTime) {
                    continue;
                }
                float lvl = data.getBatteryLevel();
                if (!foundVisible) {
                    firstVisibleLevel = lvl;
                    foundVisible = true;
                }
                if (lvl < minBatteryLevel) minBatteryLevel = lvl;
                if (lvl > maxBatteryLevel) maxBatteryLevel = lvl;
            }

            if (!foundVisible) {
                minBatteryLevel = currentLevel;
                maxBatteryLevel = currentLevel;
            }

            boolean isRising = (currentLevel != firstVisibleLevel)
                    ? (currentLevel > firstVisibleLevel)
                    : lastPoint.isCharging();

            // Place the zoomed window with a 25% margin so the graph stays clear of rounded corners
            float margin = newRange * 0.25f;
            if (isRising) {
                maxY = maxBatteryLevel + margin;
                minY = maxY - newRange;
            } else {
                minY = minBatteryLevel - margin;
                maxY = minY + newRange;
            }

            // Soft-clamp to [0, 100] first so mid-range views don't waste space outside normal bounds
            if (minY < 0f) {
                maxY -= minY;
                minY = 0f;
            }
            if (maxY > 100f) {
                minY -= (maxY - 100f);
                maxY = 100f;
            }

            // Guarantee the current level always lands within the 0.25–0.75 vertical range
            // so it is never off-screen or clipped by the widget's rounded corners
            float minAllowedMinY = currentLevel - 0.75f * newRange;
            float maxAllowedMinY = currentLevel - 0.25f * newRange;
            if (minY < minAllowedMinY) {
                minY = minAllowedMinY;
                maxY = minY + newRange;
            } else if (minY > maxAllowedMinY) {
                minY = maxAllowedMinY;
                maxY = minY + newRange;
            }
        }

        final float invYRange = 1.0f / (maxY - minY);

        int normalColor = prefs.getInt("graph_line_color", 0xFF00D505);
        int lowColor = prefs.getInt("battery_low_color", 0xFFFFFF23);
        int criticalColor = prefs.getInt("battery_critical_color", 0xFFFF3B1B);
        int chargingColor = prefs.getInt("charging_line_color", 0xFF09A6D9);

        // Draw day background
        canvas.drawRect(0, 0, width, height, backgroundPaint);

        // Draw night time background sections aligned to absolute time (without Calendar.clone)
        Paint nightBackgroundPaint = new Paint();
        nightBackgroundPaint.setColor(nightFillColor);
        nightBackgroundPaint.setStyle(Paint.Style.FILL);

        Calendar cal = Calendar.getInstance();
        if (nightStartMinutes == nightEndMinutes) {
            cal.setTimeInMillis(startTime);
            cal.set(Calendar.HOUR_OF_DAY, nightStartMinutes / 60);
            cal.set(Calendar.MINUTE, nightStartMinutes % 60);
            cal.set(Calendar.SECOND, 0);
            cal.set(Calendar.MILLISECOND, 0);

            while (cal.getTimeInMillis() > startTime) {
                cal.add(Calendar.DAY_OF_MONTH, -1);
            }

            int periodIndex = 0;
            while (cal.getTimeInMillis() <= now) {
                long periodStart = cal.getTimeInMillis();
                cal.add(Calendar.DAY_OF_MONTH, 1);
                long periodEnd = cal.getTimeInMillis();

                if ((periodIndex & 1) == 1) {
                    long visibleStart = Math.max(periodStart, startTime);
                    long visibleEnd = Math.min(periodEnd, now);
                    if (visibleStart < visibleEnd) {
                        float x1 = paddingHorizontal + graphWidthF * (visibleStart - startTime) * invTimeRange;
                        float x2 = paddingHorizontal + graphWidthF * (visibleEnd - startTime) * invTimeRange;
                        canvas.drawRect(x1, 0, x2, height, nightBackgroundPaint);
                    }
                }
                periodIndex++;
            }
        } else {
            cal.setTimeInMillis(startTime);
            cal.set(Calendar.HOUR_OF_DAY, 0);
            cal.set(Calendar.MINUTE, 0);
            cal.set(Calendar.SECOND, 0);
            cal.set(Calendar.MILLISECOND, 0);
            cal.add(Calendar.DAY_OF_MONTH, -1);

            int nightStartH = nightStartMinutes / 60;
            int nightStartM = nightStartMinutes % 60;
            int nightEndH = nightEndMinutes / 60;
            int nightEndM = nightEndMinutes % 60;
            boolean spansMidnight = nightStartMinutes > nightEndMinutes;

            while (cal.getTimeInMillis() <= now) {
                long dayMidnight = cal.getTimeInMillis();

                cal.set(Calendar.HOUR_OF_DAY, nightStartH);
                cal.set(Calendar.MINUTE, nightStartM);
                long nightStartTime = cal.getTimeInMillis();

                if (spansMidnight) {
                    cal.add(Calendar.DAY_OF_MONTH, 1);
                }
                cal.set(Calendar.HOUR_OF_DAY, nightEndH);
                cal.set(Calendar.MINUTE, nightEndM);
                long nightEndTime = cal.getTimeInMillis();

                long visibleNightStart = Math.max(nightStartTime, startTime);
                long visibleNightEnd = Math.min(nightEndTime, now);

                if (visibleNightStart < visibleNightEnd) {
                    float x1 = paddingHorizontal + graphWidthF * (visibleNightStart - startTime) * invTimeRange;
                    float x2 = paddingHorizontal + graphWidthF * (visibleNightEnd - startTime) * invTimeRange;
                    canvas.drawRect(x1, 0, x2, height, nightBackgroundPaint);
                }

                // Advance to next day's midnight
                cal.setTimeInMillis(dayMidnight);
                cal.add(Calendar.DAY_OF_MONTH, 1);
            }
        }

        if (dataPoints == null || dataPoints.isEmpty()) {
            canvas.drawText("No battery data available", width / 2f - 150, height / 2f, textPaint);
            return;
        }

        // Draw horizontal grid lines
        boolean showYAxisLabels = prefs.getBoolean("show_y_axis_labels", false);
        int horizontalInterval = prefs.getInt("gridHorizontalIntervalPref", 25);
        if (horizontalInterval <= 0) {
            horizontalInterval = 25;
        }

        for (int percentage = 0; percentage <= 100; percentage += horizontalInterval) {
            if (percentage >= minY && percentage <= maxY) {
                float y = paddingVertical + graphHeightF * (maxY - percentage) * invYRange;
                canvas.drawLine(paddingHorizontal, y, width - paddingHorizontal, y, gridPaint);

                if (showYAxisLabels) {
                    String label = String.valueOf(percentage);
                    float labelWidth = textPaint.measureText(label);
                    canvas.drawText(label, paddingHorizontal + labelWidth + 5, y + 5, textPaint);
                }
            }
        }

        // Draw vertical grid lines
        boolean staticGrid = prefs.getBoolean("staticGridPref", true);
        String intervalStr = prefs.getString("gridVerticalIntervalPref", "12 hours");
        long intervalMillis = parseIntervalToMillis(intervalStr);
        if (intervalMillis <= 0) {
            intervalMillis = 6 * 3600000L;
        }

        int intervalSubdivisionCount = Math.max(1, prefs.getInt("gridVerticalIntervalSubdivisionPref", 2));
        Paint subGridPaint = null;
        if (intervalSubdivisionCount > 1) {
            subGridPaint = new Paint();
            subGridPaint.setColor(gridColor);
            subGridPaint.setStrokeWidth(0.8f * density);
            subGridPaint.setStyle(Paint.Style.STROKE);
            subGridPaint.setAntiAlias(true);
            subGridPaint.setPathEffect(new DashPathEffect(new float[]{3 * density, 3 * density}, 0));
        }

        if (staticGrid) {
            int intervals = Math.min(100, Math.max(1, (int) (timeRange / intervalMillis)));
            float invIntervals = 1.0f / (float) intervals;
            float invSubCount = 1.0f / (float) intervalSubdivisionCount;
            for (int i = 0; i <= intervals; i++) {
                float x = paddingHorizontal + graphWidthF * i * invIntervals;
                canvas.drawLine(x, paddingVertical, x, height - paddingVertical, gridPaint);

                if (subGridPaint != null && i < intervals) {
                    for (int j = 1; j < intervalSubdivisionCount; j++) {
                        float subX = paddingHorizontal + graphWidthF * (i + j * invSubCount) * invIntervals;
                        canvas.drawLine(subX, paddingVertical, subX, height - paddingVertical, subGridPaint);
                    }
                }
            }
        } else {
            long subIntervalMillis = intervalMillis / intervalSubdivisionCount;
            if (intervalMillis >= 3600000L) {
                int intervalHours = (int) (intervalMillis / 3600000L);
                cal.setTimeInMillis(startTime);
                int currentHour = cal.get(Calendar.HOUR_OF_DAY);
                cal.set(Calendar.HOUR_OF_DAY, (currentHour / intervalHours) * intervalHours);
                cal.set(Calendar.MINUTE, 0);
                cal.set(Calendar.SECOND, 0);
                cal.set(Calendar.MILLISECOND, 0);

                while (cal.getTimeInMillis() <= now) {
                    long gridTime = cal.getTimeInMillis();
                    if (subGridPaint != null) {
                        for (int j = 1; j < intervalSubdivisionCount; j++) {
                            long subGridTime = gridTime + j * subIntervalMillis;
                            if (subGridTime >= startTime && subGridTime <= now) {
                                float subX = paddingHorizontal + graphWidthF * (subGridTime - startTime) * invTimeRange;
                                canvas.drawLine(subX, paddingVertical, subX, height - paddingVertical, subGridPaint);
                            }
                        }
                    }
                    if (gridTime >= startTime) {
                        float x = paddingHorizontal + graphWidthF * (gridTime - startTime) * invTimeRange;
                        canvas.drawLine(x, paddingVertical, x, height - paddingVertical, gridPaint);
                    }
                    cal.add(Calendar.HOUR_OF_DAY, intervalHours);
                }
            } else {
                long alignedTime = (startTime / intervalMillis) * intervalMillis;
                for (long gridTime = alignedTime; gridTime <= now; gridTime += intervalMillis) {
                    if (subGridPaint != null) {
                        for (int j = 1; j < intervalSubdivisionCount; j++) {
                            long subGridTime = gridTime + j * subIntervalMillis;
                            if (subGridTime >= startTime && subGridTime <= now) {
                                float subX = paddingHorizontal + graphWidthF * (subGridTime - startTime) * invTimeRange;
                                canvas.drawLine(subX, paddingVertical, subX, height - paddingVertical, subGridPaint);
                            }
                        }
                    }
                    if (gridTime >= startTime) {
                        float x = paddingHorizontal + graphWidthF * (gridTime - startTime) * invTimeRange;
                        canvas.drawLine(x, paddingVertical, x, height - paddingVertical, gridPaint);
                    }
                }
            }
        }

        // Draw battery level graph
        if (dataPoints.size() >= 2) {
            HybridBatteryData beforeStartData = null;
            int firstVisibleIndex = -1;

            if (dataPoints.get(0).getTimestamp() < startTime) {
                beforeStartData = dataPoints.get(0);
                for (int i = 1, n = dataPoints.size(); i < n; i++) {
                    if (dataPoints.get(i).getTimestamp() >= startTime) {
                        firstVisibleIndex = i;
                        break;
                    }
                }
            }

            List<HybridBatteryData> renderPoints = dataPoints;
            int graphWidth = width - 2 * paddingHorizontal;
            int effectiveGraphWidth = graphWidth;
            if (smoothingLevel > 0 && graphWidth > 0) {
                effectiveGraphWidth = Math.max(1, graphWidth / (1 << (smoothingLevel + 2)));
            }

            if (dataPoints.size() > effectiveGraphWidth && effectiveGraphWidth > 0) {
                renderPoints = downsampleToPixelWidth(dataPoints, effectiveGraphWidth, startTime, timeRange, beforeStartData);

                if (!renderPoints.isEmpty() && beforeStartData != null &&
                        renderPoints.get(0).getTimestamp() < startTime) {
                    beforeStartData = renderPoints.get(0);
                    firstVisibleIndex = -1;
                    for (int i = 1, n = renderPoints.size(); i < n; i++) {
                        if (renderPoints.get(i).getTimestamp() >= startTime) {
                            firstVisibleIndex = i;
                            break;
                        }
                    }
                }
            }

            final float bottomY = height - paddingVertical;

            // Compute interpolated starting point once if available
            boolean hasInterpolatedStart = false;
            float interpolatedStartY = 0f;
            HybridBatteryData interpolatedStartData = null;
            if (beforeStartData != null && firstVisibleIndex >= 0) {
                HybridBatteryData firstVisibleData = renderPoints.get(firstVisibleIndex);
                long timeDelta = firstVisibleData.getTimestamp() - beforeStartData.getTimestamp();
                if (timeDelta > 0) {
                    float timeRatio = (float) (startTime - beforeStartData.getTimestamp()) / timeDelta;
                    float interpolatedLevel = beforeStartData.getBatteryLevel() +
                            (firstVisibleData.getBatteryLevel() - beforeStartData.getBatteryLevel()) * timeRatio;
                    interpolatedStartY = paddingVertical + graphHeightF * (maxY - interpolatedLevel) * invYRange;
                    interpolatedStartData = new HybridBatteryData(
                            startTime,
                            Math.round(interpolatedLevel),
                            interpolatedLevel,
                            firstVisibleData.isCharging(),
                            firstVisibleData.isPrecise()
                    );
                    hasInterpolatedStart = true;
                }
            }

            if (!usageRateFill) {
                Path fillPath = new Path();
                boolean firstPoint = true;

                if (hasInterpolatedStart) {
                    fillPath.moveTo(paddingHorizontal, bottomY);
                    fillPath.lineTo(paddingHorizontal, interpolatedStartY);
                    firstPoint = false;
                }

                for (int i = 0, n = renderPoints.size(); i < n; i++) {
                    HybridBatteryData data = renderPoints.get(i);
                    if (data.getTimestamp() < startTime) continue;

                    float x = paddingHorizontal + graphWidthF * (data.getTimestamp() - startTime) * invTimeRange;
                    float y = paddingVertical + graphHeightF * (maxY - data.getBatteryLevel()) * invYRange;

                    if (firstPoint) {
                        fillPath.moveTo(x, bottomY);
                        fillPath.lineTo(x, y);
                        firstPoint = false;
                    } else {
                        fillPath.lineTo(x, y);
                    }
                }

                if (!firstPoint) {
                    HybridBatteryData lastData = renderPoints.get(renderPoints.size() - 1);
                    float lastX = paddingHorizontal + graphWidthF * (lastData.getTimestamp() - startTime) * invTimeRange;
                    fillPath.lineTo(lastX, bottomY);
                    fillPath.close();
                }

                fillPaint.setColor(fillColor);
                canvas.drawPath(fillPath, fillPaint);
            }

            Paint segmentPaint = new Paint();
            segmentPaint.setStrokeWidth(graphLineWidth * density);
            segmentPaint.setStyle(Paint.Style.STROKE);
            segmentPaint.setAntiAlias(true);

            Paint usageRateFillPaint = new Paint();
            usageRateFillPaint.setStyle(Paint.Style.FILL);
            usageRateFillPaint.setAntiAlias(true);

            // Precompute per-segment rates of original dataPoints once for O(R + N) sliding window
            final boolean needUsageRate = usageRateFill || usageRateLine;
            final int origN = dataPoints.size();
            float[] origRates = null;
            float[] scratchRates = null;
            float[] sortBuf = null;
            int winLeft = 1;
            int winRight = 0;
            final long rangeMillis = highUsageRangeMinutes * 60000L;

            if (needUsageRate && highUsageRangeMinutes > 0 && origN > 1) {
                origRates = new float[origN];
                origRates[0] = Float.NaN;
                for (int j = 1; j < origN; j++) {
                    HybridBatteryData prev = dataPoints.get(j - 1);
                    HybridBatteryData curr = dataPoints.get(j);
                    long dt = curr.getTimestamp() - prev.getTimestamp();
                    if (dt > 0) {
                        origRates[j] = (prev.getBatteryLevel() - curr.getBatteryLevel()) / (dt / 3600000.0f);
                    } else {
                        origRates[j] = Float.NaN;
                    }
                }
                scratchRates = new float[64];
                sortBuf = new float[64];
            }

            // Single reusable Path for segment fills (zero allocations inside loop)
            Path segmentFillPath = new Path();
            final int fillAlphaShift = (fillColor & 0xFF000000);

            boolean hasPrev = hasInterpolatedStart;
            float prevX = paddingHorizontal;
            float prevY = interpolatedStartY;
            HybridBatteryData prevData = interpolatedStartData;

            for (int i = 0, n = renderPoints.size(); i < n; i++) {
                HybridBatteryData data = renderPoints.get(i);
                long dataTs = data.getTimestamp();

                if (dataTs < startTime) {
                    continue;
                }

                float x = paddingHorizontal + graphWidthF * (dataTs - startTime) * invTimeRange;
                float y = paddingVertical + graphHeightF * (maxY - data.getBatteryLevel()) * invYRange;

                if (hasPrev && prevData != null) {
                    float batteryUsage = 0.0f;

                    if (needUsageRate && !data.isCharging()) {
                        float currentUsageRate = 0.0f;
                        long timeDelta = dataTs - prevData.getTimestamp();
                        if (timeDelta > 0) {
                            currentUsageRate = (prevData.getBatteryLevel() - data.getBatteryLevel()) / (timeDelta / 3600000.0f);
                        }

                        if (origRates != null) {
                            long rangeStartTime = dataTs - rangeMillis;

                            // Advance sliding window pointers monotonically: O(R + N) total
                            while (winRight + 1 < origN && dataPoints.get(winRight + 1).getTimestamp() <= dataTs) {
                                winRight++;
                            }
                            while (winLeft <= winRight && dataPoints.get(winLeft).getTimestamp() < rangeStartTime) {
                                winLeft++;
                            }

                            int maxWindowCount = 1 + Math.max(0, winRight - winLeft + 1);
                            if (scratchRates.length < maxWindowCount) {
                                int newCap = Math.max(maxWindowCount, scratchRates.length * 2);
                                scratchRates = new float[newCap];
                                sortBuf = new float[newCap];
                            }

                            int count = 0;
                            scratchRates[count++] = currentUsageRate;
                            for (int j = winLeft; j <= winRight; j++) {
                                float r = origRates[j];
                                if (!Float.isNaN(r)) {
                                    scratchRates[count++] = r;
                                }
                            }

                            float averageUsage = getAverageUsage(highUsageAverage, scratchRates, sortBuf, count);
                            batteryUsage = Math.max(currentUsageRate, averageUsage);
                        } else {
                            batteryUsage = currentUsageRate;
                        }
                    }

                    int blendedColor = getBlendedLineColor(
                            data.getBatteryLevel(),
                            data.isCharging(),
                            normalColor,
                            lowColor,
                            criticalColor,
                            chargingColor,
                            batteryLowLevel,
                            batteryCriticalLevel,
                            blendValue
                    );

                    if (fillWithLineColor) {
                        int fillLineColor = data.isCharging() ? chargingColor : blendedColor;

                        if (!data.isCharging() && usageRateFill) {
                            if (batteryUsage >= highUsageThreshold) {
                                fillLineColor = blendColorsLog(fillLineColor, highUsageColor, 1.0f, false, logBaseMinusOne, invLogBase);
                            } else if (batteryUsage > lowUsageThreshold) {
                                float usageRatio = (batteryUsage - lowUsageThreshold) / highUsageBlend;
                                fillLineColor = blendColorsLog(fillLineColor, highUsageColor, usageRatio, false, logBaseMinusOne, invLogBase);
                            }
                        }

                        int lineColorWithFillAlpha = fillAlphaShift | (fillLineColor & 0x00FFFFFF);

                        segmentFillPath.rewind();
                        segmentFillPath.moveTo(prevX, bottomY);
                        segmentFillPath.lineTo(prevX, prevY);
                        segmentFillPath.lineTo(x, y);
                        segmentFillPath.lineTo(x, bottomY);
                        segmentFillPath.close();

                        usageRateFillPaint.setColor(lineColorWithFillAlpha);
                        canvas.drawPath(segmentFillPath, usageRateFillPaint);
                    } else if (usageRateFill) {
                        int usageRateFillColor = fillColor;
                        if (!data.isCharging()) {
                            if (batteryUsage >= highUsageThreshold) {
                                usageRateFillColor = blendColorsLog(fillColor, highUsageColor, 1.0f, false, logBaseMinusOne, invLogBase);
                            } else if (batteryUsage > lowUsageThreshold) {
                                float usageRatio = (batteryUsage - lowUsageThreshold) / highUsageBlend;
                                usageRateFillColor = blendColorsLog(fillColor, highUsageColor, usageRatio, false, logBaseMinusOne, invLogBase);
                            }
                        }

                        segmentFillPath.rewind();
                        segmentFillPath.moveTo(prevX, bottomY);
                        segmentFillPath.lineTo(prevX, prevY);
                        segmentFillPath.lineTo(x, y);
                        segmentFillPath.lineTo(x, bottomY);
                        segmentFillPath.close();

                        usageRateFillPaint.setColor(usageRateFillColor);
                        canvas.drawPath(segmentFillPath, usageRateFillPaint);
                    }

                    if (usageRateLine && !data.isCharging()) {
                        if (batteryUsage >= highUsageThreshold) {
                            blendedColor = blendColorsLog(blendedColor, highUsageColor, 1.0f, true, logBaseMinusOne, invLogBase);
                        } else if (batteryUsage > lowUsageThreshold) {
                            float usageRatio = (batteryUsage - lowUsageThreshold) / highUsageBlend;
                            blendedColor = blendColorsLog(blendedColor, highUsageColor, usageRatio, true, logBaseMinusOne, invLogBase);
                        }
                    }

                    segmentPaint.setColor(blendedColor);
                    canvas.drawLine(prevX, prevY, x, y, segmentPaint);
                }

                prevX = x;
                prevY = y;
                prevData = data;
                hasPrev = true;
            }
        }

        // Draw user_present status bar at the bottom
        if (statusData != null && !statusData.isEmpty()) {
            Paint userPresentPaint = new Paint();
            userPresentPaint.setColor(prefs.getInt("user_present_color", 0xFF08A6D9));
            userPresentPaint.setStyle(Paint.Style.FILL);
            userPresentPaint.setAntiAlias(true);

            float barHeight = 8 * density;
            float barBottom = height - paddingVertical;
            float barTop = barBottom - barHeight;

            for (int i = 0, n = statusData.size(); i < n; i++) {
                StatusData status = statusData.get(i);
                if (!"user_present".equals(status.getStatusName())) {
                    continue;
                }

                long statusStart = Math.max(status.getStartTimestamp(), startTime);
                long statusEnd = status.getEndTimestamp();
                if (statusEnd == 0 || statusEnd > now) {
                    statusEnd = now;
                }
                if (statusStart > now || statusEnd < startTime) {
                    continue;
                }

                float x1 = paddingHorizontal + graphWidthF * (statusStart - startTime) * invTimeRange;
                float x2 = paddingHorizontal + graphWidthF * (statusEnd - startTime) * invTimeRange;
                canvas.drawRect(x1, barTop, x2, barBottom, userPresentPaint);
            }
        }

        // Draw current battery level & estimates directly via Canvas + Paint (no TextView inflation)
        if (!dataPoints.isEmpty()) {
            boolean showBatteryPercentage = prefs.getBoolean("show_battery_percentage", true);
            boolean showUseRate = prefs.getBoolean("show_use_rate", true);
            boolean showEstimation = prefs.getBoolean("show_estimation", true);
            boolean showTimeEstimation = prefs.getBoolean("show_time_estimation", false);
            boolean useLongTerm = prefs.getBoolean("use_long_term", false);

            Map<String, String> values = precomputedValues;
            if (values == null) {
                List<HybridBatteryData> reuseData = null;
                if (!zoomedDisplay && !unzoomedDisplay && !dataPoints.isEmpty()) {
                    reuseData = (dataPoints.get(0).getTimestamp() < startTime)
                            ? dataPoints.subList(1, dataPoints.size())
                            : dataPoints;
                }
                values = BatteryUtils.calculateValues(context, true, reuseData);
            }

            boolean isCharging = "true".equals(values.get("charging"));
            String usageRate = values.get("usage_rate");
            String hoursTo = values.get("hours_to");
            String timeTo = values.get("time_to");
            String usageRateLongTerm = values.get("usage_rate_long_term");
            String hoursToLongTerm = values.get("hours_to_long_term");
            String timeToLongTerm = values.get("time_to_long_term");

            StringBuilder primaryText = new StringBuilder(64);
            StringBuilder longTermText = null;

            if (showBatteryPercentage) {
                primaryText.append(values.get("current_percent"));
                if (isCharging) {
                    primaryText.append(" ⚡");
                }
            }

            if (showUseRate || showEstimation || showTimeEstimation) {
                if (usageRate != null && !usageRate.isEmpty() && !useLongTerm) {
                    if (showBatteryPercentage) {
                        primaryText.append(BatteryUtils.TEXT_SEPARATOR);
                    }
                    if (showUseRate) {
                        primaryText.append(usageRate).append("%/h");
                    }
                    if (hoursTo != null && !hoursTo.isEmpty() && (showEstimation || showTimeEstimation)) {
                        if (showUseRate) {
                            primaryText.append(BatteryUtils.TEXT_SEPARATOR);
                        }
                        appendTimeEstimate(primaryText, hoursTo, timeTo, showEstimation, showTimeEstimation);
                    }
                } else if (usageRateLongTerm != null && !usageRateLongTerm.isEmpty()) {
                    if (showBatteryPercentage) {
                        primaryText.append(BatteryUtils.TEXT_SEPARATOR);
                    }
                    longTermText = new StringBuilder(48);
                    if (showUseRate) {
                        longTermText.append(usageRateLongTerm).append("%/h");
                    }
                    if (hoursToLongTerm != null && !hoursToLongTerm.isEmpty() && (showEstimation || showTimeEstimation)) {
                        if (showUseRate) {
                            longTermText.append(BatteryUtils.TEXT_SEPARATOR);
                        }
                        appendTimeEstimate(longTermText, hoursToLongTerm, timeToLongTerm, showEstimation, showTimeEstimation);
                    }
                }
            }

            int orientation = context.getResources().getConfiguration().orientation;
            float adjustedTextSize = batteryTextSize;
            if (orientation == Configuration.ORIENTATION_LANDSCAPE && displayMetrics.heightPixels > 0) {
                adjustedTextSize = batteryTextSize * (float) displayMetrics.widthPixels / displayMetrics.heightPixels;
            }

            float batteryWidthScale = prefs.getFloat("batteryWidthScale", 1.5f);
            float textScaleX = (orientation == Configuration.ORIENTATION_PORTRAIT)
                    ? batteryWidthScale
                    : (1.0f / batteryWidthScale);

            Paint overlayTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
            overlayTextPaint.setTypeface(SANS_SERIF);
            overlayTextPaint.setTextSize(adjustedTextSize);
            overlayTextPaint.setTextScaleX(textScaleX);
            overlayTextPaint.setShadowLayer(2f * density, 1f * density, 1f * density, Color.BLACK);

            float xPos = paddingHorizontal + adjustedTextSize + (showYAxisLabels ? labelTextSize * 3 : 0);
            float yPos = height - paddingVertical - adjustedTextSize * 1.5f;
            Paint.FontMetrics fm = overlayTextPaint.getFontMetrics();
            float baselineY = yPos - fm.top;

            if (primaryText.length() > 0) {
                String primaryStr = primaryText.toString();
                overlayTextPaint.setColor(textColor);
                canvas.drawText(primaryStr, xPos, baselineY, overlayTextPaint);
                xPos += overlayTextPaint.measureText(primaryStr);
            }

            if (longTermText != null && longTermText.length() > 0) {
                overlayTextPaint.setColor(textColorLongTerm);
                canvas.drawText(longTermText.toString(), xPos, baselineY, overlayTextPaint);
            }
        }

        // Display mode indicator
        if (zoomedDisplay || unzoomedDisplay) {
            int iconResourceId = zoomedDisplay ? R.drawable.ic_magnifying_glass : R.drawable.ic_graph;
            Drawable modeIcon = ContextCompat.getDrawable(context, iconResourceId);
            if (modeIcon != null) {
                modeIcon = modeIcon.mutate();
                float batteryWidthScale = prefs.getFloat("batteryWidthScale", 1.5f);
                int iconHeight = (int) (batteryTextSize * 0.9f);
                int iconWidth = (int) (iconHeight * batteryWidthScale);
                float iconPadding = 8 * density;
                float xPos = paddingHorizontal + iconPadding + (showYAxisLabels ? labelTextSize * 3 : 0);
                float yPos = paddingVertical + iconPadding;

                canvas.save();
                canvas.translate(xPos, yPos);
                modeIcon.setBounds(0, 0, iconWidth, iconHeight);
                modeIcon.setTint(textColor);
                modeIcon.draw(canvas);
                canvas.restore();
            }
        }
    }

    private static void appendTimeEstimate(StringBuilder sb, String hoursTo, String timeTo,
                                           boolean showEstimation, boolean showTimeEstimation) {
        if (showEstimation && showTimeEstimation) {
            sb.append(hoursTo).append(" (").append(timeTo).append(')');
        } else if (showEstimation) {
            sb.append(hoursTo);
        } else if (showTimeEstimation) {
            int toIdx = hoursTo.indexOf(" to ");
            if (toIdx != -1) {
                sb.append(hoursTo, toIdx + 4, hoursTo.length()).append(' ').append(timeTo);
            } else {
                sb.append(hoursTo).append(timeTo);
            }
        }
    }

    /**
     * Zero-allocation average usage calculation over a primitive float array slice.
     */
    private static float getAverageUsage(String highUsageAverage, float[] rates, float[] sortBuf, int count) {
        if (count <= 0) return 0f;
        if (count == 1) return rates[0];

        boolean needMean = "mean".equals(highUsageAverage) || "hybrid".equals(highUsageAverage);
        boolean needMedian = "median".equals(highUsageAverage) || "hybrid".equals(highUsageAverage);

        float meanUsage = 0f;
        if (needMean) {
            float sum = 0f;
            for (int i = 0; i < count; i++) {
                sum += rates[i];
            }
            meanUsage = sum / count;
        }

        float medianUsage = 0f;
        if (needMedian) {
            System.arraycopy(rates, 0, sortBuf, 0, count);
            Arrays.sort(sortBuf, 0, count);
            if ((count & 1) == 0) {
                medianUsage = (sortBuf[count / 2 - 1] + sortBuf[count / 2]) * 0.5f;
            } else {
                medianUsage = sortBuf[count / 2];
            }
        }

        if ("hybrid".equals(highUsageAverage)) {
            return (meanUsage + medianUsage) * 0.5f;
        } else if ("mean".equals(highUsageAverage)) {
            return meanUsage;
        } else {
            return medianUsage;
        }
    }

    /**
     * Min-max pixel-column downsampling without per-bucket ArrayList allocations.
     */
    private static List<HybridBatteryData> downsampleToPixelWidth(
            List<HybridBatteryData> dataPoints,
            int pixelWidth,
            long startTime,
            long timeRange,
            HybridBatteryData beforeStartData) {

        ArrayList<HybridBatteryData> result = new ArrayList<>(Math.min(dataPoints.size(), pixelWidth * 2 + 2));

        if (dataPoints.isEmpty() || pixelWidth <= 0) {
            return result;
        }

        if (beforeStartData != null) {
            result.add(beforeStartData);
        }

        int currentPixel = -1;
        HybridBatteryData bucketFirst = null;
        HybridBatteryData bucketMin = null;
        HybridBatteryData bucketMax = null;

        for (int i = 0, n = dataPoints.size(); i < n; i++) {
            HybridBatteryData data = dataPoints.get(i);
            long ts = data.getTimestamp();
            if (ts < startTime) {
                continue;
            }

            int pixel = (int) (((ts - startTime) * pixelWidth) / timeRange);
            if (pixel < 0) pixel = 0;
            if (pixel >= pixelWidth) pixel = pixelWidth - 1;

            if (pixel != currentPixel) {
                if (bucketFirst != null) {
                    emitBucketPoints(result, bucketFirst, bucketMin, bucketMax);
                }
                currentPixel = pixel;
                bucketFirst = data;
                bucketMin = data;
                bucketMax = data;
            } else {
                float lvl = data.getBatteryLevel();
                if (lvl < bucketMin.getBatteryLevel()) {
                    bucketMin = data;
                }
                if (lvl > bucketMax.getBatteryLevel()) {
                    bucketMax = data;
                }
            }
        }

        if (bucketFirst != null) {
            emitBucketPoints(result, bucketFirst, bucketMin, bucketMax);
        }

        return result;
    }

    private static void emitBucketPoints(ArrayList<HybridBatteryData> out,
                                         HybridBatteryData first,
                                         HybridBatteryData minPoint,
                                         HybridBatteryData maxPoint) {
        if (minPoint != maxPoint) {
            if (minPoint.getTimestamp() < maxPoint.getTimestamp()) {
                out.add(minPoint);
                out.add(maxPoint);
            } else {
                out.add(maxPoint);
                out.add(minPoint);
            }
        } else {
            out.add(first);
        }
    }
}
