package com.s3g.midixy;

import android.content.Context;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

/** A boxed engine parameter with a shared slider, relative label drag and reset gesture. */
abstract class RoutParameterField extends LinearLayout {
    private final LinearLayout face;
    private final TextView readout;
    private final RoutSlider slider;
    private final int touchSlop, doubleTapSlop;
    private final Runnable singleTap = this::commitTap;
    private int appearance = -1, pendingPosition = -1, downPosition;
    private long tapUp = -1;
    private float downX, downY, tapX, tapY;
    private boolean tracking, dragged, changed, secondTap;

    RoutParameterField(Context context, String title, int travel) {
        super(context);
        ViewConfiguration config = ViewConfiguration.get(context);
        touchSlop = config.getScaledTouchSlop();
        doubleTapSlop = config.getScaledDoubleTapSlop();
        setOrientation(VERTICAL);
        setPadding(dp(9), dp(4), dp(9), dp(2));
        face = new LinearLayout(context);
        face.setOrientation(VERTICAL);
        face.setGravity(Gravity.CENTER_VERTICAL);
        face.addView(text(title, 11, PanelStyle.DIM), new LayoutParams(-1, -2));
        readout = text("", 16, PanelStyle.TEXT);
        face.addView(readout, new LayoutParams(-1, -2));
        addView(face, new LayoutParams(-1, 0, 1));
        if (travel == 0) {
            slider = null;
            face.setOnClickListener(view -> choose());
            setOnClickListener(view -> choose());
            Runnable restore = () -> { if (available()) { focusField(); restoreDefault(); } };
            BoxTouch.bind(this, restore, face);
        } else {
            slider = new RoutSlider(context);
            slider.setPadding(dp(3), 0, dp(3), 0);
            slider.setContentDescription(title);
            slider.setMax(travel);
            slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onStartTrackingTouch(SeekBar bar) {}
                @Override public void onStopTrackingTouch(SeekBar bar) {}
                @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                    if (fromUser) {
                        focusField();
                        if (adjustPosition(progress, true)) finishChange();
                    }
                }
            });
            slider.setOnTouchListener(this::touchSlider);
            face.setOnTouchListener(this::touchSlider);
            setOnTouchListener(this::touchSlider);
            addView(slider, new LayoutParams(-1, dp(24)));
        }
    }

    static void addGrid(LinearLayout panel, RoutParameterField[] fields, int columns, int height) {
        Context context = panel.getContext();
        int gap = PanelStyle.dp(context, 5);
        for (int first = 0; first < fields.length; first += columns) {
            LinearLayout row = new LinearLayout(context);
            row.setBaselineAligned(false);
            row.setPadding(0, gap, 0, 0);
            for (int col = 0; col < columns; col++) {
                int i = first + col;
                View tile = i < fields.length ? fields[i] : new View(context);
                LayoutParams cell = new LayoutParams(0, -1, 1);
                if (col > 0) cell.leftMargin = gap;
                row.addView(tile, cell);
            }
            panel.addView(row, new LayoutParams(-1, PanelStyle.dp(context, height)));
        }
    }

    static int neighbor(RoutParameterField[] fields, int columns, int focus, int dx, int dy) {
        int step = dx + dy * columns;
        if (step == 0) return focus;
        for (int i = focus + step; i >= 0 && i < fields.length; i += step) {
            if (dx != 0 && i / columns != focus / columns) break;
            if (fields[i].available()) return i;
        }
        return focus;
    }

    abstract void focusField();
    abstract boolean adjustPosition(int position, boolean undo);
    abstract void finishChange();
    abstract void restoreDefault();
    void choose() {}
    boolean controllerStep(int direction, boolean coarse) { return false; }

    final View focusTarget() { return slider == null ? face : slider; }

    final boolean isTouchEditing() { return tracking && dragged; }
    final boolean available() { return face.isEnabled(); }

    final void showValue(String text, int position, boolean live, float modulation) {
        String display = slider == null ? text + "  ▾" : text;
        if (!TextUtils.equals(readout.getText(), display)) readout.setText(display);
        int color = live ? PanelStyle.MODULATION : PanelStyle.TEXT;
        if (readout.getCurrentTextColor() != color) readout.setTextColor(color);
        if (slider != null) {
            if (slider.getProgress() != position) slider.setProgress(position);
            slider.showModulation(modulation);
        }
    }

    final void showFocus(boolean focused, boolean adjusting, boolean enabled) {
        int state = (focused ? 1 : 0) | (adjusting ? 2 : 0) | (enabled ? 4 : 0);
        if (appearance == state) return;
        appearance = state;
        face.setEnabled(enabled);
        if (slider != null) slider.setEnabled(enabled);
        setBackground(PanelStyle.menuSurface(getContext(),
                focused && adjusting ? PanelStyle.ACTIVE_PANEL : PanelStyle.PANEL,
                focused ? PanelStyle.ACCENT : PanelStyle.LINE));
        face.setAlpha(enabled ? 1f : .45f);
        if (slider != null) slider.setAlpha(enabled ? 1f : .45f);
        if (!enabled) clearTap();
    }

    private boolean touchSlider(View target, MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (!available()) return false;
                float x = event.getRawX(), y = event.getRawY();
                secondTap = tapUp >= 0 && event.getEventTime() - tapUp <= ViewConfiguration.getDoubleTapTimeout()
                        && Math.hypot(x - tapX, y - tapY) <= doubleTapSlop;
                if (secondTap) clearTap();
                else commitTap();
                if (!isAttachedToWindow()) return false;
                focusField();
                downX = x;
                downY = y;
                downPosition = slider.getProgress();
                tracking = true;
                dragged = changed = false;
                slider.setPressed(true);
                target.getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (tracking) drag(target, event);
                return true;
            case MotionEvent.ACTION_UP:
                if (!tracking) return true;
                drag(target, event);
                tracking = false;
                slider.setPressed(false);
                if (dragged) {
                    finishChange();
                } else if (event.getEventTime() - event.getDownTime() < ViewConfiguration.getLongPressTimeout()) {
                    if (secondTap) {
                        restoreDefault();
                    } else {
                        tapUp = event.getEventTime();
                        tapX = event.getRawX();
                        tapY = event.getRawY();
                        pendingPosition = target == slider ? railPosition(event.getX()) : -1;
                        postDelayed(singleTap, ViewConfiguration.getDoubleTapTimeout());
                    }
                }
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_CANCEL:
                boolean wasDragging = tracking && dragged;
                tracking = false;
                slider.setPressed(false);
                clearTap();
                if (wasDragging) finishChange();
                return true;
            default:
                return true;
        }
    }

    private void drag(View target, MotionEvent event) {
        if (!available()) return;
        float x = event.getRawX() - downX, y = downY - event.getRawY();
        float delta = Math.abs(x) >= Math.abs(y) ? x : y;
        if (!dragged && Math.abs(delta) <= touchSlop) return;
        dragged = true;
        int position = target == slider ? railPosition(event.getX())
                : downPosition + Math.round(delta * slider.getMax() / dp(280));
        position = Math.max(0, Math.min(slider.getMax(), position));
        if (adjustPosition(position, !changed)) changed = true;
    }

    private int railPosition(float x) {
        int width = Math.max(1, slider.getWidth() - slider.getPaddingLeft() - slider.getPaddingRight());
        float fraction = (x - slider.getPaddingLeft()) / width;
        if (slider.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL) fraction = 1 - fraction;
        return Math.round(slider.getMax() * Math.max(0f, Math.min(1f, fraction)));
    }

    private void commitTap() {
        int position = pendingPosition;
        clearTap();
        if (position >= 0 && isAttachedToWindow() && available() && adjustPosition(position, true)) finishChange();
    }

    final void clearTap() {
        removeCallbacks(singleTap);
        tapUp = -1;
        pendingPosition = -1;
    }

    @Override protected void onDetachedFromWindow() {
        clearTap();
        super.onDetachedFromWindow();
    }

    private TextView text(String value, int size, int color) {
        TextView view = new TextView(getContext());
        PanelStyle.menuText(view, true, false);
        view.setText(value);
        view.setTextColor(color);
        view.setTextSize(size);
        view.setSingleLine();
        view.setEllipsize(TextUtils.TruncateAt.END);
        return view;
    }

    private int dp(int value) { return PanelStyle.dp(getContext(), value); }
}
