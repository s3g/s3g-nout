package com.s3g.midixy;

import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.view.FocusFinder;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;

/** Controller focus for the Corpus sound editor, browser, and clip panel. */
final class NoutEditorNavigation {
    private final ViewGroup panel;
    private final Runnable back, audition;
    private final GradientDrawable outline = new GradientDrawable();
    private final View.OnLayoutChangeListener resized =
            (view, l, t, r, b, oldL, oldT, oldR, oldB) -> drawFocus();
    private View focused;
    private boolean adjusting;
    private int lastField = -1;

    NoutEditorNavigation(ViewGroup panel, Runnable back, Runnable audition) {
        this.panel = panel;
        this.back = back;
        this.audition = audition;
        outline.setColor(Color.TRANSPARENT);
    }

    void restoreField(int parameter) {
        if (parameter < 0) return;
        panel.post(() -> {
            if (!panel.isAttachedToWindow() || focused != null) return;
            View target = panel.findViewWithTag(parameter);
            if (target != null) focus(target);
        });
    }

    int field() { return lastField; }

    boolean key(KeyEvent event) {
        int code = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        boolean first = down && event.getRepeatCount() == 0;
        // Gamepad and hat navigation share RoutController's direction de-duplication.
        if (code >= KeyEvent.KEYCODE_DPAD_UP && code <= KeyEvent.KEYCODE_DPAD_RIGHT
                && (event.isFromSource(InputDevice.SOURCE_GAMEPAD)
                    || event.isFromSource(InputDevice.SOURCE_DPAD))) return false;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT: if (down) move(-1, 0); return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT: if (down) move(1, 0); return true;
            case KeyEvent.KEYCODE_DPAD_UP: if (down) move(0, -1); return true;
            case KeyEvent.KEYCODE_DPAD_DOWN: if (down) move(0, 1); return true;
            case KeyEvent.KEYCODE_BUTTON_SELECT:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                if (first) activate();
                return true;
            case KeyEvent.KEYCODE_BUTTON_B:
            case KeyEvent.KEYCODE_BACK:
                if (first) {
                    if (adjusting) setAdjusting(false);
                    else back.run();
                }
                return true;
            case KeyEvent.KEYCODE_BUTTON_X:
                if (first && audition != null) audition.run();
                return true;
            default: return false;
        }
    }

    void move(int dx, int dy) {
        if (dx == 0 && dy == 0) return;
        if (adjusting) {
            RoutSlider slider = (RoutSlider) focused;
            int direction = dx > 0 || dy < 0 ? 1 : -1;
            if (slider.getParent() instanceof RoutParameterField
                    && ((RoutParameterField) slider.getParent()).controllerStep(direction, dx == 0)) return;
            int previous = slider.getKeyProgressIncrement();
            slider.setKeyProgressIncrement(dx == 0 ? 10 : 1);
            int key = direction > 0 ? KeyEvent.KEYCODE_DPAD_RIGHT : KeyEvent.KEYCODE_DPAD_LEFT;
            slider.onKeyDown(key, new KeyEvent(KeyEvent.ACTION_DOWN, key));
            slider.setKeyProgressIncrement(previous);
            return;
        }
        int direction = dx < 0 ? View.FOCUS_LEFT : dx > 0 ? View.FOCUS_RIGHT
                : dy < 0 ? View.FOCUS_UP : View.FOCUS_DOWN;
        View next = FocusFinder.getInstance().findNextFocus(panel, focused, direction);
        if (next != null) focus(next);
    }

    private void activate() {
        if (focused == null) {
            View target = FocusFinder.getInstance().findNextFocus(panel, null, View.FOCUS_FORWARD);
            if (target != null) focus(target);
            return;
        }
        if (!focused.isEnabled()) return;
        if (focused instanceof RoutSlider) setAdjusting(!adjusting);
        else focused.performClick();
    }

    private void setAdjusting(boolean state) {
        adjusting = state;
        ((RoutSlider) focused).setTracking(state);
        drawFocus();
    }

    void focus(View view) {
        if (!view.isEnabled() || focused == view) return;
        clear();
        focused = view;
        if (view.getTag() instanceof Integer) lastField = (int) view.getTag();
        view.requestFocusFromTouch();
        Rect bounds = new Rect();
        view.getDrawingRect(bounds);
        view.requestRectangleOnScreen(bounds);
        surface().getOverlay().add(outline);
        surface().addOnLayoutChangeListener(resized);
        drawFocus();
    }

    private void drawFocus() {
        if (focused == null) return;
        float density = panel.getResources().getDisplayMetrics().density;
        outline.setStroke(Math.max(1, Math.round((adjusting ? 2 : 1) * density)),
                adjusting ? PanelStyle.MODULATION : PanelStyle.ACCENT);
        View surface = surface();
        outline.setBounds(0, 0, surface.getWidth(), surface.getHeight());
    }

    private View surface() {
        return focused.getParent() instanceof RoutParameterField ? (View) focused.getParent() : focused;
    }

    void clear() {
        if (adjusting) ((RoutSlider) focused).setTracking(false);
        if (focused != null) {
            surface().removeOnLayoutChangeListener(resized);
            surface().getOverlay().remove(outline);
        }
        adjusting = false;
        focused = null;
    }
}
