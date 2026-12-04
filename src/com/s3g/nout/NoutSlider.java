package com.s3g.nout;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.view.Gravity;
import android.widget.SeekBar;

final class NoutSlider extends SeekBar {
    NoutSlider(Context context) {
        super(context);
        int trackHeight = pixels(2);
        ColorStateList rail = colors(0xff4b6266, 0xff2b3d40);
        ColorStateList value = colors(NoutActivity.ACTIVE, 0xff698584);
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
        boolean thor = context instanceof NoutActivity && ((NoutActivity) context).thorBuild();
        setThumb(rectangle(pixels(thor ? 5 : 3), pixels(thor ? 24 : 20), value));
        setSplitTrack(false);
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
