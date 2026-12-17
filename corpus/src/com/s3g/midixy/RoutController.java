package com.s3g.midixy;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.SeekBar;

import java.util.ArrayList;
import java.util.List;

/** Routes gamepad events from either THOR window into the lower console. */
final class RoutController {
    private static final int BANK_HOLD_MS = 360;

    final RoutCaptureControls.State capture = new RoutCaptureControls.State();
    private final GestureActivity owner;
    private final ViewGroup deck;
    private View focused;
    private final Rect focusBounds = new Rect();
    private final Paint focusPaint = new Paint();
    private boolean adjustSlider;
    private int hatX, hatY, lastDirection;
    private long lastDpad;
    private boolean lastFromHat;
    private final Handler bankKeys = new Handler(Looper.getMainLooper());
    private int bankShoulder;
    private boolean bankHoldUsed;
    private final Runnable jumpToUsedBank = this::skipEmptyBanks;

    RoutController(GestureActivity owner, ViewGroup deck) {
        this.owner = owner;
        this.deck = deck;
    }

    boolean key(KeyEvent event) {
        int code = event.getKeyCode();
        if (!event.isFromSource(InputDevice.SOURCE_GAMEPAD)
                && !event.isFromSource(InputDevice.SOURCE_DPAD)) return owner.soundPanelKey(event);
        capture.key(event);
        if (isBankShoulder(code)) {
            if (bankShoulder == code || !owner.soundPanelKey(event)) return bankKey(event);
            return true;
        }
        if (owner.soundPanelKey(event)) return true;
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down) navigate(code, event.getEventTime(), false);
                return true;
            case KeyEvent.KEYCODE_BUTTON_A:
                if (owner.chainNavigationPanel() == null) {
                    return owner.controllerButton(code, down && event.getRepeatCount() == 0);
                }
                // A also activates the highlighted control on a chain page.
            case KeyEvent.KEYCODE_BUTTON_SELECT:
            case KeyEvent.KEYCODE_DPAD_CENTER:
                if (down && event.getRepeatCount() == 0) {
                    if (owner.mixerPanelOpen()) owner.activateMixerFocus();
                    else activate();
                }
                return true;
            default:
                return owner.controllerButton(code, down && event.getRepeatCount() == 0);
        }
    }

    private static boolean isBankShoulder(int code) {
        return code == KeyEvent.KEYCODE_BUTTON_L2 || code == KeyEvent.KEYCODE_BUTTON_R2;
    }

    private boolean bankKey(KeyEvent event) {
        int code = event.getKeyCode();
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            bankKeys.removeCallbacks(jumpToUsedBank);
            bankShoulder = code;
            bankHoldUsed = false;
            bankKeys.postDelayed(jumpToUsedBank, BANK_HOLD_MS);
        } else if (event.getAction() == KeyEvent.ACTION_UP && bankShoulder == code) {
            bankKeys.removeCallbacks(jumpToUsedBank);
            bankShoulder = 0;
            if (!bankHoldUsed && !event.isCanceled()) {
                owner.stepBank(code == KeyEvent.KEYCODE_BUTTON_L2 ? -1 : 1,
                        event.getEventTime() - event.getDownTime() >= BANK_HOLD_MS);
            }
        }
        return true;
    }

    private void skipEmptyBanks() {
        if (bankShoulder == 0) return;
        bankHoldUsed = true;
        owner.stepBank(bankShoulder == KeyEvent.KEYCODE_BUTTON_L2 ? -1 : 1, true);
    }

    boolean motion(MotionEvent event) {
        if (event.getActionMasked() != MotionEvent.ACTION_MOVE
                || !event.isFromSource(InputDevice.SOURCE_JOYSTICK)) return false;
        float x = axis(event, MotionEvent.AXIS_X), y = axis(event, MotionEvent.AXIS_Y);
        float rightX = axis(event, MotionEvent.AXIS_Z), rightY = axis(event, MotionEvent.AXIS_RZ);
        InputDevice device = event.getDevice();
        if (device != null && device.getMotionRange(MotionEvent.AXIS_Z, event.getSource()) == null) {
            rightX = axis(event, MotionEvent.AXIS_RX);
            rightY = axis(event, MotionEvent.AXIS_RY);
        }
        int hx = Math.round(event.getAxisValue(MotionEvent.AXIS_HAT_X));
        int hy = Math.round(event.getAxisValue(MotionEvent.AXIS_HAT_Y));
        long time = event.getEventTime();
        capture.motion(x, y, rightX, rightY, hx, hy, time);
        if (hx != 0 && hx != hatX) navigate(hx < 0 ? KeyEvent.KEYCODE_DPAD_LEFT : KeyEvent.KEYCODE_DPAD_RIGHT, time, true);
        if (hy != 0 && hy != hatY) navigate(hy < 0 ? KeyEvent.KEYCODE_DPAD_UP : KeyEvent.KEYCODE_DPAD_DOWN, time, true);
        hatX = hx;
        hatY = hy;
        if (!owner.controllerEditorOpen() && owner.chainNavigationPanel() == null) owner.controllerSticks(x, rightX, rightY);
        return true;
    }

    void reset() {
        bankKeys.removeCallbacks(jumpToUsedBank);
        bankShoulder = 0;
        bankHoldUsed = false;
        clearFocus();
        hatX = hatY = lastDirection = 0;
        capture.clear();
        owner.controllerSticks(0, 0, 0);
    }

    void clearFocus() {
        if (focused == null) return;
        focused = null;
        adjustSlider = false;
        invalidateFocus();
    }

    private void highlight(View view, boolean editing) {
        focused = view;
        adjustSlider = editing;
        if (owner.chainNavigationPanel() != null) {
            Rect bounds = new Rect();
            view.getDrawingRect(bounds);
            view.requestRectangleOnScreen(bounds, true);
        }
        invalidateFocus();
    }

    private void invalidateFocus() {
        deck.invalidate();
        owner.invalidateUpperFocus();
    }

    private ViewGroup navigationRoot() {
        ViewGroup panel = owner.chainNavigationPanel();
        return panel == null ? deck : panel;
    }

    void drawFocus(Canvas canvas, ViewGroup drawingRoot) {
        ViewGroup root = navigationRoot();
        if (drawingRoot == deck && root != deck || drawingRoot != deck && root == deck
                || !selectable(focused, root) || !descendant(focused, root)) return;
        if (!focused.getLocalVisibleRect(focusBounds)) return;
        drawingRoot.offsetDescendantRectToMyCoords(focused, focusBounds);
        int opacity = (adjustSlider ? 96 : 66) << 24;
        focusPaint.setColor(opacity | (PanelStyle.ACCENT & 0x00ffffff));
        focusPaint.setStyle(Paint.Style.FILL);
        canvas.drawRect(focusBounds, focusPaint);
        int width = Math.max(1, Math.round(deck.getResources().getDisplayMetrics().density));
        int stroke = (adjustSlider ? 3 : 2) * width;
        focusPaint.setColor(PanelStyle.ACCENT);
        focusPaint.setStyle(Paint.Style.STROKE);
        focusPaint.setStrokeWidth(stroke);
        canvas.drawRect(focusBounds.left + stroke * .5f, focusBounds.top + stroke * .5f,
                focusBounds.right - stroke * .5f, focusBounds.bottom - stroke * .5f, focusPaint);
    }

    private void activate() {
        ViewGroup root = navigationRoot();
        if (!selectable(focused, root) || !descendant(focused, root)) {
            View first = firstControl(root);
            if (first != null) highlight(first, false);
            return;
        }
        View control = focused;
        if (control instanceof SeekBar) {
            highlight(control, !adjustSlider);
        } else if (control instanceof EditText) {
            control.requestFocusFromTouch();
            control.getContext().getSystemService(InputMethodManager.class)
                    .showSoftInput(control, InputMethodManager.SHOW_IMPLICIT);
        } else {
            control.performClick();
        }
    }

    private View firstControl(ViewGroup root) {
        if (root == deck) {
            View first = owner.controllerDefaultFocus();
            return selectable(first, root) ? first : null;
        }
        List<View> controls = new ArrayList<>();
        collect(root, root, controls);
        return controls.isEmpty() ? null : controls.get(0);
    }

    private void navigate(int code, long time, boolean fromHat) {
        if (code == lastDirection && fromHat != lastFromHat && Math.abs(time - lastDpad) < 45) return;
        lastDirection = code;
        lastDpad = time;
        lastFromHat = fromHat;
        int dx = code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : 0;
        int dy = code == KeyEvent.KEYCODE_DPAD_UP ? -1 : code == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : 0;
        if (owner.controllerEditorOpen()) {
            owner.moveSoundPanel(dx, dy);
            return;
        }
        if (owner.mixerPanelOpen()) {
            owner.moveMixerFocus(dx, dy);
            return;
        }
        ViewGroup root = navigationRoot();
        if (!descendant(focused, root) || !focused.isShown()) {
            View first = firstControl(root);
            if (first != null) highlight(first, false);
            return;
        }
        if (adjustSlider && dx != 0) {
            // SeekBar dispatches this as a user change, just as it would with system focus.
            focused.onKeyDown(code, new KeyEvent(KeyEvent.ACTION_DOWN, code));
            return;
        }
        List<View> controls = new ArrayList<>();
        collect(root, root, controls);
        Rect start = new Rect(), item = new Rect();
        if (root == deck) focused.getGlobalVisibleRect(start);
        else boundsInRoot(focused, root, start);
        View best = null;
        long nearest = Long.MAX_VALUE;
        for (View candidate : controls) {
            if (candidate == focused) continue;
            if (root == deck) {
                if (!candidate.getGlobalVisibleRect(item)) continue;
            } else {
                boundsInRoot(candidate, root, item);
            }
            int x = item.centerX() - start.centerX(), y = item.centerY() - start.centerY();
            int along = x * dx + y * dy;
            if (along <= 0) continue;
            int across = Math.abs(dx != 0 ? y : x);
            boolean inLine = dx != 0 ? start.top < item.bottom && item.top < start.bottom
                    : start.left < item.right && item.left < start.right;
            long score = (long) along * along + (inLine ? 2L : 12L) * across * across;
            if (score < nearest) {
                nearest = score;
                best = candidate;
            }
        }
        if (best != null) highlight(best, false);
    }

    private static void boundsInRoot(View view, ViewGroup root, Rect bounds) {
        view.getDrawingRect(bounds);
        root.offsetDescendantRectToMyCoords(view, bounds);
    }

    private static boolean descendant(View view, ViewGroup root) {
        for (View current = view; current != null; ) {
            if (current == root) return true;
            current = current.getParent() instanceof View ? (View) current.getParent() : null;
        }
        return false;
    }

    private void collect(View view, ViewGroup root, List<View> controls) {
        if (!view.isShown()) return;
        if (selectable(view, root)) controls.add(view);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) collect(group.getChildAt(i), root, controls);
        }
    }

    private boolean selectable(View view, ViewGroup root) {
        return view != null && view != root && view.isShown() && view.isEnabled() && view.getWidth() > 0
                && view.getHeight() > 0 && (view.hasOnClickListeners() || view instanceof SeekBar
                        || root != deck && view instanceof EditText);
    }

    private static float axis(MotionEvent event, int axis) {
        float value = event.getAxisValue(axis);
        InputDevice device = event.getDevice();
        InputDevice.MotionRange range = device == null ? null : device.getMotionRange(axis, event.getSource());
        float flat = range == null ? .13f : Math.min(.5f, Math.max(.13f, range.getFlat()));
        float amount = Math.max(0, Math.min(1, (Math.abs(value) - flat) / (1 - flat)));
        return Math.copySign(amount, value);
    }
}
