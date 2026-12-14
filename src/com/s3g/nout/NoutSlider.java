package com.s3g.nout;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.view.Gravity;
import android.widget.SeekBar;

final class NoutSlider extends SeekBar {
    private final Paint paint = new Paint();
    private final int trackHeight, thumbWidth, thumbHeight, baseMarkerWidth, baseMarkerHeight;
    private final int railColor, activeColor;
    private int liveProgress = -1;

    NoutSlider(Context context) {
        super(context);
        trackHeight = pixels(2);
        baseMarkerWidth = pixels(2);
        baseMarkerHeight = pixels(14);
        boolean thor = context instanceof NoutActivity && ((NoutActivity) context).thorBuild();
        railColor = thor ? PanelStyle.LINE : 0xff4b6266;
        activeColor = thor ? PanelStyle.ACCENT : NoutActivity.ACTIVE;
        ColorStateList rail = colors(railColor, thor ? PanelStyle.PANEL : 0xff2b3d40);
        ColorStateList value = colors(activeColor, 0xff698584);
        LayerDrawable track = new LayerDrawable(new Drawable[] {
                rectangle(-1, trackHeight, rail),
                new ClipDrawable(rectangle(-1, trackHeight, value), Gravity.START, ClipDrawable.HORIZONTAL)
        });
        track.setId(0, android.R.id.background);
        track.setId(1, android.R.id.progress);
        for (int layer = 0; layer < 2; layer++) {
            track.setLayerHeight(layer, trackHeight);
            track.setLayerGravity(layer, Gravity.CENTER_VERTICAL | Gravity.FILL_HORIZONTAL);
        }
        setProgressTintList(null);
        setProgressBackgroundTintList(null);
        setProgressDrawable(track);
        setThumbTintList(null);
        thumbWidth = pixels(thor ? 4 : 3);
        thumbHeight = pixels(thor ? 19 : 20);
        setThumb(rectangle(thumbWidth, thumbHeight, value));
        setSplitTrack(false);
    }

    void showValue(int base, int live) {
        setProgress(base);
        int next = base == live ? -1 : live;
        if (liveProgress == next) return;
        liveProgress = next;
        invalidate();
    }

    @Override protected synchronized void onDraw(Canvas canvas) {
        if (liveProgress < 0 || !isEnabled() || getMax() == 0) {
            super.onDraw(canvas);
            return;
        }
        // SeekBar keeps the editable base for touch, keys, and accessibility.
        float left = getPaddingLeft();
        float right = getWidth() - getPaddingRight();
        float width = right - left;
        boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
        float origin = rtl ? right : left;
        float direction = rtl ? -1 : 1;
        float base = origin + direction * width * getProgress() / getMax();
        float live = origin + direction * width * liveProgress / getMax();
        float centerY = (getHeight() + getPaddingTop() - getPaddingBottom()) * .5f;
        float top = centerY - trackHeight * .5f;
        paint.setColor(railColor);
        canvas.drawRect(left, top, right, top + trackHeight, paint);
        paint.setColor(activeColor);
        canvas.drawRect(Math.min(live, origin), top, Math.max(live, origin), top + trackHeight, paint);
        canvas.drawRect(live - thumbWidth * .5f, centerY - thumbHeight * .5f,
                live + thumbWidth * .5f, centerY + thumbHeight * .5f, paint);
        paint.setColor(NoutActivity.MUTED);
        canvas.drawRect(base - baseMarkerWidth * .5f, centerY - baseMarkerHeight * .5f,
                base + baseMarkerWidth * .5f, centerY + baseMarkerHeight * .5f, paint);
    }

    private int pixels(int dp) {
        return Math.max(1, Math.round(dp * getResources().getDisplayMetrics().density));
    }

    private static ColorStateList colors(int enabled, int disabled) {
        return new ColorStateList(new int[][] {{-android.R.attr.state_enabled}, {}}, new int[] {disabled, enabled});
    }

    private static GradientDrawable rectangle(int width, int height, ColorStateList color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setSize(width, height);
        shape.setColor(color);
        return shape;
    }
}
