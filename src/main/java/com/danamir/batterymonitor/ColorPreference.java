package com.danamir.batterymonitor;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.View;
import androidx.preference.Preference;
import androidx.preference.PreferenceViewHolder;

public class ColorPreference extends Preference {

    private static Bitmap cachedCheckerBitmap;
    private int mDefaultValue = 0x80000000;

    public ColorPreference(Context context, AttributeSet attrs, int defStyleAttr, int defStyleRes) {
        super(context, attrs, defStyleAttr, defStyleRes);
    }

    public ColorPreference(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    public ColorPreference(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public ColorPreference(Context context) {
        super(context);
    }

    @Override
    protected Object onGetDefaultValue(android.content.res.TypedArray a, int index) {
        mDefaultValue = a.getInt(index, 0x80000000);
        return mDefaultValue;
    }

    @Override
    protected void onSetInitialValue(Object defaultValue) {
        if (defaultValue instanceof Integer) {
            mDefaultValue = (Integer) defaultValue;
        }
        // Get the persisted value or use default
        SharedPreferences prefs = getSharedPreferences();
        if (prefs != null && !prefs.contains(getKey())) {
            prefs.edit().putInt(getKey(), mDefaultValue).apply();
        }
    }

    @Override
    public void onBindViewHolder(PreferenceViewHolder holder) {
        super.onBindViewHolder(holder);

        View colorCheckerBg = holder.findViewById(R.id.color_checker_bg);
        View colorPreviewIcon = holder.findViewById(R.id.color_preview_icon);

        if (colorCheckerBg != null && colorPreviewIcon != null) {
            SharedPreferences prefs = getSharedPreferences();
            int color = prefs.getInt(getKey(), mDefaultValue);

            // Set checker pattern background
            colorCheckerBg.setBackground(createCheckerPatternSmall());
            // Set color preview on top
            colorPreviewIcon.setBackgroundColor(color);
        }
    }

    public void refreshPreview() {
        notifyChanged();
    }

    private Drawable createCheckerPatternSmall() {
        if (cachedCheckerBitmap == null || cachedCheckerBitmap.isRecycled()) {
            int tileSize = 10;
            int patternSize = tileSize * 2;
            Bitmap bitmap = Bitmap.createBitmap(patternSize, patternSize, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);

            Paint paint = new Paint();
            paint.setStyle(Paint.Style.FILL);

            paint.setColor(0xFFCCCCCC);
            canvas.drawRect(0, 0, tileSize, tileSize, paint);
            canvas.drawRect(tileSize, tileSize, patternSize, patternSize, paint);

            paint.setColor(0xFF999999);
            canvas.drawRect(tileSize, 0, patternSize, tileSize, paint);
            canvas.drawRect(0, tileSize, tileSize, patternSize, paint);

            cachedCheckerBitmap = bitmap;
        }

        BitmapDrawable drawable = new BitmapDrawable(getContext().getResources(), cachedCheckerBitmap);
        drawable.setTileModeXY(android.graphics.Shader.TileMode.REPEAT, android.graphics.Shader.TileMode.REPEAT);
        return drawable;
    }
}
