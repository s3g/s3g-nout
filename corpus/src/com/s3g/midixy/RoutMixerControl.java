package com.s3g.midixy;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.function.IntConsumer;
import java.util.function.IntFunction;

/** Touch fader or drag-adjusted knob in a mixer channel strip. */
final class RoutMixerControl extends View {
    private static final float ARC_START = 140, ARC_SWEEP = 260;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF dial = new RectF();
    private final float density;
    private final boolean fader, bipolar;
    private final String label;
    private final IntFunction<String> format;
    private final Runnable begin;
    private final IntConsumer change;
    private final int max;
    private int value, downValue;
    private float downX, downY, live = Float.NaN;
    private boolean changing, automated;

    RoutMixerControl(Context context, String label, String description, boolean fader, boolean bipolar,
                     int max, int value, int defaultValue, IntFunction<String> format, Runnable begin, IntConsumer change) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        paint.setTypeface(PanelStyle.regular(context));
        paint.setTextAlign(Paint.Align.CENTER);
        this.label = label;
        this.fader = fader;
        this.bipolar = bipolar;
        this.max = max;
        this.value = value;
        this.format = format;
        this.begin = begin;
        this.change = change;
        setContentDescription(description);
        setFocusable(true);
        setClickable(true);
        BoxTouch.bind(this, () -> adjust(defaultValue));
    }

    private float dp(float size) { return density * size; }
    private float railTop() { return dp(28); }
    private float railBottom() { return Math.max(railTop() + 1, getHeight() - dp(32)); }

    @Override protected void onDraw(Canvas canvas) {
        float center = getWidth() * .5f, fraction = displayValue() / (float) max;
        paint.setColor(PanelStyle.DIM);
        paint.setTextSize(dp(11));
        canvas.drawText(label, center, dp(15), paint);
        boolean modulated = !Float.isNaN(live) && (!automated || !isPressed() && !changing);
        paint.setColor(modulated ? PanelStyle.MODULATION : PanelStyle.TEXT);
        canvas.drawText(format.apply(modulated ? Math.round(live * max) : value),
                center, getHeight() - dp(8), paint);
        if (fader) {
            float top = railTop(), bottom = railBottom(), y = bottom - (bottom - top) * fraction;
            for (int tick = 0; tick <= 10; tick++) {
                float mark = top + (bottom - top) * tick / 10f;
                float length = dp(tick % 5 == 0 ? 11 : 7);
                paint.setColor(PanelStyle.LINE);
                paint.setStrokeWidth(dp(1));
                canvas.drawLine(center - dp(13) - length, mark, center - dp(13), mark, paint);
                canvas.drawLine(center + dp(13), mark, center + dp(13) + length, mark, paint);
            }
            paint.setColor(PanelStyle.LINE);
            canvas.drawRect(center - dp(2), top, center + dp(2), bottom, paint);
            paint.setColor(PanelStyle.ACCENT);
            canvas.drawRect(center - dp(2), y, center + dp(2), bottom, paint);
            paint.setColor(isPressed() || isFocused() ? PanelStyle.ACCENT : PanelStyle.TEXT);
            canvas.drawRect(center - dp(12), y - dp(4), center + dp(12), y + dp(4), paint);
            if (modulated && !automated) {
                float mark = bottom - (bottom - top) * live;
                paint.setColor(PanelStyle.MODULATION);
                canvas.drawRect(center + dp(15), mark - dp(2), center + dp(26), mark + dp(2), paint);
            }
        } else {
            float radius = Math.max(dp(6), Math.min(getWidth() * .30f, (getHeight() - dp(44)) * .44f));
            float y = (getHeight() + dp(3)) * .5f;
            dial.set(center - radius, y - radius, center + radius, y + radius);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(2));
            paint.setColor(PanelStyle.LINE);
            canvas.drawArc(dial, ARC_START, ARC_SWEEP, false, paint);
            paint.setColor(PanelStyle.ACCENT);
            float base = bipolar ? .5f : 0;
            canvas.drawArc(dial, ARC_START + Math.min(fraction, base) * ARC_SWEEP,
                    Math.abs(fraction - base) * ARC_SWEEP, false, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(PanelStyle.ACTIVE_PANEL);
            canvas.drawCircle(center, y, radius * .75f, paint);
            float angle = (float) Math.toRadians(ARC_START + fraction * ARC_SWEEP);
            float dx = (float) Math.cos(angle), dy = (float) Math.sin(angle);
            paint.setColor(isPressed() || isFocused() ? PanelStyle.ACCENT : PanelStyle.TEXT);
            paint.setStrokeWidth(dp(2));
            canvas.drawLine(center + dx * radius * .32f, y + dy * radius * .32f,
                    center + dx * radius * .68f, y + dy * radius * .68f, paint);
            if (modulated && !automated) {
                paint.setColor(PanelStyle.MODULATION);
                canvas.drawArc(dial, ARC_START + live * ARC_SWEEP - 4f, 8f, false, paint);
            }
        }
    }

    float basePosition() { return value / (float) max; }

    private int displayValue() {
        return automated && !changing && !isPressed() && !Float.isNaN(live) ? Math.round(live * max) : value;
    }

    void showModulation(float fraction, boolean automation) {
        if (Float.compare(live, fraction) == 0 && automated == automation) return;
        live = fraction;
        automated = automation;
        invalidate();
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                downValue = displayValue();
                setPressed(true);
                downX = event.getX();
                downY = event.getY();
                changing = false;
                if (fader) setUserValue(faderValue(downY));
                return true;
            case MotionEvent.ACTION_MOVE:
                if (fader) setUserValue(faderValue(event.getY()));
                else {
                    float travel = downY - event.getY() + .5f * (event.getX() - downX);
                    if (changing || Math.abs(travel) > dp(2)) {
                        setUserValue(downValue + Math.round(max * travel / dp(160)));
                    }
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (!changing) performClick();
                if (changing) sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SELECTED);
                // Clear the pressed state on release or cancellation.
            case MotionEvent.ACTION_CANCEL:
                setPressed(false);
                changing = false;
                return true;
            default:
                return true;
        }
    }

    @Override public boolean performClick() { return super.performClick(); }

    private int faderValue(float y) {
        return Math.round(max * (railBottom() - y) / (railBottom() - railTop()));
    }

    private void setUserValue(int next) {
        next = Math.max(0, Math.min(max, next));
        if (next == value) return;
        if (!changing) {
            begin.run();
            changing = true;
        }
        value = next;
        change.accept(value);
        invalidate();
    }

    void adjustFromController(int change) {
        setUserValue(displayValue() + change);
    }

    void finishControllerAdjustment() { changing = false; invalidate(); }

    private boolean adjust(int next) {
        changing = false;
        setUserValue(next);
        changing = false;
        sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SELECTED);
        return true;
    }

    @Override public boolean onKeyDown(int code, KeyEvent event) {
        if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_PLUS) return adjust(displayValue() + 1);
        if (code == KeyEvent.KEYCODE_DPAD_DOWN || code == KeyEvent.KEYCODE_MINUS) return adjust(displayValue() - 1);
        return super.onKeyDown(code, event);
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName(android.widget.SeekBar.class.getName());
        info.setRangeInfo(AccessibilityNodeInfo.RangeInfo.obtain(
                AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, 0, max, displayValue()));
        info.setText(format.apply(displayValue()));
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS);
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
    }

    @Override public boolean performAccessibilityAction(int action, Bundle args) {
        if (action == AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.getId() && args != null) {
            return adjust(Math.round(args.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE)));
        }
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) return adjust(displayValue() + Math.max(1, max / 20));
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) return adjust(displayValue() - Math.max(1, max / 20));
        return super.performAccessibilityAction(action, args);
    }
}
