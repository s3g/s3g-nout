package com.s3g.nout;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.Button;

final class PanelStyle {
    static final int BACK = 0xff131614, PANEL = 0xff1d231e, LINE = 0xff3a453b;
    static final int TEXT = 0xffeaf0e5, DIM = 0xffa4b1a5, ACCENT = 0xffd8f1a6;
    private static Typeface regular, medium;

    private PanelStyle() {}

    static Typeface regular(Context context) {
        if (regular == null) regular = Typeface.createFromAsset(context.getAssets(), "fonts/IBMPlexMono-Regular.ttf");
        return regular;
    }

    static void typography(Button button) {
        if (medium == null)
            medium = Typeface.createFromAsset(button.getContext().getAssets(), "fonts/IBMPlexMono-Medium.ttf");
        button.setTypeface(medium);
        button.setIncludeFontPadding(false);
        button.setSingleLine();
        button.setAllCaps(true);
        button.setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, TypedValue.COMPLEX_UNIT_SP);
    }

    static void action(Button button, int background, int ink) {
        int stroke = pixel(button, 1);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, outline(background, ACCENT, stroke * 2));
        states.addState(new int[]{android.R.attr.state_focused}, outline(background, ACCENT, stroke));
        states.addState(new int[0], new ColorDrawable(background));
        button.setBackground(states);
        button.setTextColor(colors(ink));
    }

    static void tab(Button button, boolean selected, int accent) {
        StateListDrawable states = new StateListDrawable();
        int ink = selected ? accent : LINE;
        int height = pixel(button, selected ? 2 : 1);
        states.addState(new int[]{android.R.attr.state_pressed}, tabSurface(PANEL, accent, height));
        states.addState(new int[]{android.R.attr.state_focused}, tabSurface(PANEL, accent, height));
        states.addState(new int[0], tabSurface(BACK, ink, height));
        button.setBackground(states);
        button.setTextColor(colors(selected ? accent : DIM));
        button.setSelected(selected);
    }

    private static ColorStateList colors(int ink) {
        return new ColorStateList(new int[][]{{-android.R.attr.state_enabled}, {}}, new int[]{DIM, ink});
    }

    private static Drawable tabSurface(int face, int rule, int height) {
        LayerDrawable background = new LayerDrawable(new Drawable[]{new ColorDrawable(face), new ColorDrawable(rule)});
        background.setLayerHeight(1, height);
        background.setLayerGravity(1, Gravity.BOTTOM | Gravity.FILL_HORIZONTAL);
        return background;
    }

    private static GradientDrawable outline(int fill, int border, int width) {
        GradientDrawable surface = new GradientDrawable();
        surface.setColor(fill);
        surface.setStroke(width, border);
        return surface;
    }

    private static int pixel(Button button, int dp) {
        return Math.max(1, Math.round(dp * button.getResources().getDisplayMetrics().density));
    }
}
