package com.s3g.midixy;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;

final class PanelStyle {
    static final int BACK = 0xff131614, PANEL = 0xff1d231e, LINE = 0xff3a453b;
    static final int MIX_STRIP = 0xff181c19;
    static final int TEXT = 0xffeaf0e5, DIM = 0xffa4b1a5, ACCENT = 0xffd8f1a6;
    static final int ACTIVE_PANEL = 0xff2f3d2f, MODULATION = 0xff8ee6ce;
    private static Typeface regular, medium;

    private PanelStyle() {}

    static Typeface regular(Context context) {
        if (regular == null) regular = Typeface.createFromAsset(context.getAssets(), "fonts/IBMPlexMono-Regular.ttf");
        return regular;
    }

    private static Typeface medium(Context context) {
        if (medium == null) medium = Typeface.createFromAsset(context.getAssets(), "fonts/IBMPlexMono-Medium.ttf");
        return medium;
    }

    static void typography(Button button) {
        button.setTypeface(medium(button.getContext()));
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

    static void choice(Button button) {
        Context c = button.getContext();
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, menuSurface(c, ACTIVE_PANEL, ACCENT));
        states.addState(new int[]{android.R.attr.state_focused}, menuSurface(c, PANEL, ACCENT));
        states.addState(new int[0], menuSurface(c, PANEL, LINE));
        button.setBackground(states);
    }

    static void engineOption(Button button, String name, boolean current, boolean cursor) {
        String label = current ? "✓ " + name : name;
        if (!TextUtils.equals(label, button.getText())) button.setText(label);
        button.setContentDescription(name);
        button.setSelected(current);
        action(button, cursor ? ACTIVE_PANEL : BACK, current ? ACCENT : TEXT);
        button.setForeground(cursor ? menuSurface(button.getContext(), 0x00000000, ACCENT) : null);
    }

    static void toggle(Button button, boolean on, int accent) {
        action(button, on ? ACTIVE_PANEL : BACK, on ? accent : DIM);
        button.setSelected(on);
    }

    static void mixerSwitch(Button button, String label, boolean on, int accent) {
        button.setText(label + (on ? " ON" : " OFF"));
        toggle(button, on, accent);
    }

    static void tab(Button button, boolean selected, int accent) {
        StateListDrawable states = new StateListDrawable();
        int ink = selected ? accent : LINE;
        int height = pixel(button, selected ? 2 : 1);
        states.addState(new int[]{android.R.attr.state_pressed}, tabSurface(ACTIVE_PANEL, ink, height));
        states.addState(new int[]{android.R.attr.state_focused}, new LayerDrawable(new Drawable[]{
                tabSurface(BACK, ink, height), menuSurface(button.getContext(), 0x00000000, accent)}));
        states.addState(new int[0], tabSurface(BACK, ink, height));
        button.setBackground(states);
        button.setTextColor(colors(selected ? accent : DIM));
        button.setSelected(selected);
    }

    static void transportButton(Button button, int color) {
        button.setAutoSizeTextTypeWithDefaults(TextView.AUTO_SIZE_TEXT_TYPE_NONE);
        button.setTextSize(31);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setGravity(Gravity.CENTER);
        button.setIncludeFontPadding(false);
        button.setPadding(0, 0, 0, 0);
        button.setBackgroundTintList(null);

        int focused = android.R.attr.state_focused, pressed = android.R.attr.state_pressed;
        int selected = android.R.attr.state_selected, enabled = android.R.attr.state_enabled;
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{pressed}, new ColorDrawable(color));
        states.addState(new int[]{focused}, outline(transportFill(color, .78f), color, pixel(button, 1)));
        states.addState(new int[]{selected}, new ColorDrawable(transportFill(color, .88f)));
        states.addState(new int[]{-enabled}, new ColorDrawable(transportFill(color, .16f)));
        states.addState(new int[0], new ColorDrawable(transportFill(color, .42f)));
        button.setBackground(states);

        button.setTextColor(new ColorStateList(new int[][]{{pressed}, {focused}, {selected}, {-enabled}, {}},
                new int[]{BACK, BACK, BACK, color, TEXT}));
    }

    private static int transportFill(int color, float strength) {
        float base = 1 - strength;
        return Color.rgb(
                Math.round(Color.red(PANEL) * base + Color.red(color) * strength),
                Math.round(Color.green(PANEL) * base + Color.green(color) * strength),
                Math.round(Color.blue(PANEL) * base + Color.blue(color) * strength));
    }

    static void menuText(TextView view, boolean plex, boolean emphasized) {
        Context context = view.getContext();
        view.setTypeface(plex ? (emphasized ? medium(context) : regular(context))
                : Typeface.create(Typeface.MONOSPACE, emphasized ? Typeface.BOLD : Typeface.NORMAL));
        view.setTextSize(14);
        view.setTextColor(TEXT);
        view.setIncludeFontPadding(false);
    }

    static android.widget.LinearLayout editorHeader(Context context) {
        return new android.widget.LinearLayout(context) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int slot = MeasureSpec.getSize(widthSpec) / 6;
                for (int i = 0; i < getChildCount(); ++i) {
                    if (getChildAt(i) instanceof Button) {
                        LayoutParams params = (LayoutParams) getChildAt(i).getLayoutParams();
                        params.weight = 0;
                        params.width = Math.max(dp(context, 64), slot);
                        params.height = dp(context, 46);
                    }
                }
                super.onMeasure(widthSpec, heightSpec);
            }
        };
    }

    static void menuButton(Button button, boolean plex, boolean primary) {
        Context context = button.getContext();
        menuText(button, plex, true);
        button.setStateListAnimator(null);
        button.setBackgroundTintList(null);
        button.setAllCaps(true);
        button.setMaxLines(2);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinimumHeight(dp(context, 46));
        button.setMinHeight(dp(context, 46));
        button.setPadding(dp(context, 8), dp(context, 6), dp(context, 8), dp(context, 6));
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed},
                menuSurface(context, primary ? 0xffbdd190 : ACTIVE_PANEL, ACCENT));
        states.addState(new int[]{android.R.attr.state_focused},
                menuSurface(context, primary ? ACCENT : ACTIVE_PANEL, ACCENT));
        states.addState(new int[0], new ColorDrawable(primary ? ACCENT : PANEL));
        button.setBackground(states);
        button.setTextColor(colors(primary ? BACK : TEXT));
    }

    static void menuInput(EditText input, boolean plex) {
        Context context = input.getContext();
        menuText(input, plex, false);
        input.setHintTextColor(DIM);
        input.setBackgroundTintList(null);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_focused}, menuSurface(context, BACK, ACCENT));
        states.addState(new int[0], menuSurface(context, BACK, LINE));
        input.setBackground(states);
        input.setMinimumHeight(dp(context, 44));
        input.setPadding(dp(context, 10), dp(context, 6), dp(context, 10), dp(context, 6));
        input.setImeOptions(input.getImeOptions() | EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | EditorInfo.IME_FLAG_NO_FULLSCREEN);
    }

    static void menuRow(TextView row, boolean plex) {
        Context context = row.getContext();
        menuText(row, plex, false);
        row.setSingleLine(true);
        row.setEllipsize(TextUtils.TruncateAt.END);
        row.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(context, 46));
        row.setPaddingRelative(dp(context, 12), 0, dp(context, 12), 0);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, new ColorDrawable(ACTIVE_PANEL));
        states.addState(new int[]{android.R.attr.state_selected}, menuSurface(context, ACTIVE_PANEL, ACCENT));
        states.addState(new int[]{android.R.attr.state_activated}, new ColorDrawable(ACTIVE_PANEL));
        states.addState(new int[0], new ColorDrawable(PANEL));
        row.setBackground(states);
    }

    static void menuList(ListView list) {
        list.setDivider(new ColorDrawable(LINE));
        list.setDividerHeight(dp(list.getContext(), 1));
        list.setSelector(new ColorDrawable(ACTIVE_PANEL));
        list.setCacheColorHint(0);
    }

    static Drawable menuCheck(Context context) {
        StateListDrawable mark = new StateListDrawable();
        GradientDrawable checked = menuSurface(context, ACCENT, ACCENT);
        GradientDrawable clear = menuSurface(context, BACK, DIM);
        checked.setSize(dp(context, 12), dp(context, 12));
        clear.setSize(dp(context, 12), dp(context, 12));
        mark.addState(new int[]{android.R.attr.state_checked}, checked);
        mark.addState(new int[0], clear);
        return mark;
    }

    static void menuToggle(CheckBox box, boolean plex) {
        menuText(box, plex, false);
        box.setButtonTintList(null);
        Context context = box.getContext();
        box.setButtonDrawable(new InsetDrawable(menuCheck(context), dp(context, 10), 0, dp(context, 10), 0));
        box.setPadding(0, 0, 0, 0);
        box.setBackground(new ColorDrawable(PANEL));
    }

    static GradientDrawable menuSurface(Context context, int fill, int border) {
        return outline(fill, border, dp(context, 1));
    }

    static int dp(Context context, int dp) {
        return Math.max(1, Math.round(dp * context.getResources().getDisplayMetrics().density));
    }

    private static ColorStateList colors(int ink) {
        return new ColorStateList(new int[][]{{-android.R.attr.state_enabled}, {}}, new int[]{DIM, ink});
    }

    static Drawable mixerStripFace(Context context, boolean outputOrSelectedBank) {
        LayerDrawable face = new LayerDrawable(new Drawable[]{
                new ColorDrawable(outputOrSelectedBank ? PANEL : MIX_STRIP), new ColorDrawable(LINE)});
        face.setLayerGravity(1, Gravity.LEFT | Gravity.FILL_VERTICAL);
        face.setLayerWidth(1, Math.max(1, Math.round(.65f * context.getResources().getDisplayMetrics().density)));
        return face;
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
