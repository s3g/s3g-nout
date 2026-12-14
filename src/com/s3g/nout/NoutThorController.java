package com.s3g.nout;

import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.SeekBar;

/** Built-in THOR controller mapping shared by the activity and lower presentation window. */
final class NoutThorController {
    private static final float DEAD_ZONE = .14f;
    private static final float RING_SPEED = 1.45f;
    private static final float PHASE_SPEED = .40f;
    private static final float XY_SPEED = .62f;
    private final NoutActivity owner;
    private final NoutJoystickGate headGate = new NoutJoystickGate();
    private final NoutPanelNavigation navigation;
    final NoutThorCaptureControls.State captureControls = new NoutThorCaptureControls.State();
    private boolean headGesture, xyMoving;
    private boolean clicking;
    private boolean leftSuppressed, rightSuppressed, framePosted;
    private int gestureHead = -1, hatX, hatY, lastDpad;
    private long frameTime, headTime, lastDpadTime;
    private float radius, phase, leftX, leftY, rightX, rightY;
    private final Runnable frame = () -> {
        framePosted = false;
        long now = SystemClock.uptimeMillis();
        float seconds = frameTime == 0 ? 0 : Math.min(.032f, Math.max(0, now - frameTime) * .001f);
        frameTime = now;
        advanceHead(now, leftX, leftY);
        advanceLayers(now, seconds);
        boolean headReleasePending = headGesture && headGate.pendingRelease(false);
        if (leftX != 0 || leftY != 0 || rightX != 0 || rightY != 0 || headReleasePending) postFrame();
        else frameTime = 0;
    };

    NoutThorController(NoutActivity owner) {
        this.owner = owner;
        navigation = new NoutPanelNavigation(owner.dp(2));
    }

    boolean key(KeyEvent event) { return key(event, owner.controllerEditor()); }

    boolean transportKey(KeyEvent event) {
        if (event.getKeyCode() != KeyEvent.KEYCODE_BUTTON_START
                || !isController(event.getDevice(), event.getSource())) return false;
        captureControls.key(event);
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            owner.controllerTogglePlay();
        }
        return true;
    }

    boolean key(KeyEvent event, ViewGroup editor) {
        int code = event.getKeyCode();
        if (code == KeyEvent.KEYCODE_BUTTON_START) return transportKey(event);
        boolean directional = code >= KeyEvent.KEYCODE_DPAD_UP && code <= KeyEvent.KEYCODE_DPAD_CENTER;
        if (!directional && !isController(event.getDevice(), event.getSource())) return false;
        captureControls.key(event);
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        boolean first = down && event.getRepeatCount() == 0;
        long time = event.getEventTime();
        switch (code) {
            case KeyEvent.KEYCODE_BUTTON_A:
            case KeyEvent.KEYCODE_BUTTON_B:
            case KeyEvent.KEYCODE_BUTTON_X:
            case KeyEvent.KEYCODE_BUTTON_Y:
                if (first) selectHead(code == KeyEvent.KEYCODE_BUTTON_A ? 0
                        : code == KeyEvent.KEYCODE_BUTTON_B ? 1
                        : code == KeyEvent.KEYCODE_BUTTON_X ? 2 : 3, time);
                return true;
            case KeyEvent.KEYCODE_BUTTON_L1:
            case KeyEvent.KEYCODE_BUTTON_R1:
                if (first) owner.markCue(code == KeyEvent.KEYCODE_BUTTON_L1 ? 0 : 1);
                return true;
            case KeyEvent.KEYCODE_BUTTON_L2:
            case KeyEvent.KEYCODE_BUTTON_R2:
                if (first) owner.triggerCue(code == KeyEvent.KEYCODE_BUTTON_L2 ? 0 : 1, time);
                return true;
            case KeyEvent.KEYCODE_BUTTON_SELECT:
            case KeyEvent.KEYCODE_DPAD_CENTER:
                if (first) activateControl(editor);
                return true;
            case KeyEvent.KEYCODE_BUTTON_THUMBL:
                if (first) {
                    int head = owner.selectedHead;
                    owner.controllerSeekHead(head, owner.controllerHeadRadius(head), 0f, time);
                }
                return true;
            case KeyEvent.KEYCODE_BUTTON_THUMBR:
                if (first && owner.controllerCenterLayers()) {
                    rightSuppressed = rightX != 0 || rightY != 0;
                    xyMoving = false;
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down) dpad(code, time, editor);
                return true;
            default:
                return false;
        }
    }

    boolean motion(MotionEvent event) {
        if (!isController(event.getDevice(), event.getSource())
                || (event.getSource() & InputDevice.SOURCE_JOYSTICK) != InputDevice.SOURCE_JOYSTICK) return false;
        float rawLeftX = event.getAxisValue(MotionEvent.AXIS_X), rawLeftY = event.getAxisValue(MotionEvent.AXIS_Y);
        float rawRightX = event.getAxisValue(MotionEvent.AXIS_Z), rawRightY = event.getAxisValue(MotionEvent.AXIS_RZ);
        int nextHatX = Math.round(event.getAxisValue(MotionEvent.AXIS_HAT_X));
        int nextHatY = Math.round(event.getAxisValue(MotionEvent.AXIS_HAT_Y));
        long time = event.getEventTime();
        captureControls.motion(rawLeftX, rawLeftY, rawRightX, rawRightY, nextHatX, nextHatY, time);
        float nextLeftX = shape(rawLeftX), nextLeftY = shape(rawLeftY);
        if (nextLeftX != leftX || nextLeftY != leftY) {
            advanceHead(SystemClock.uptimeMillis(), nextLeftX, nextLeftY);
        }
        rightX = shape(rawRightX);
        rightY = shape(rawRightY);
        updateHat(time, nextHatX, nextHatY);
        postFrame();
        return true;
    }

    void cancel() {
        captureControls.clear();
        owner.getWindow().getDecorView().removeCallbacks(frame);
        framePosted = false;
        long time = SystemClock.uptimeMillis();
        if (headGesture) finishHead(true, time);
        if (xyMoving) owner.controllerCommitLayers();
        owner.cancelControllerLayerRecording(time);
        headGesture = xyMoving = false;
        clearFocus();
        leftSuppressed = rightSuppressed = false;
        gestureHead = -1;
        hatX = hatY = lastDpad = 0;
        leftX = leftY = rightX = rightY = 0;
        frameTime = headTime = 0;
        headGate.reset();
    }

    void ringsTouched() {
        long time = SystemClock.uptimeMillis();
        leftSuppressed = leftX != 0 || leftY != 0;
        if (headGesture) finishHead(false, time);
    }

    void layersTouched() {
        rightSuppressed = rightX != 0 || rightY != 0;
        if (xyMoving) owner.controllerCommitLayers();
        xyMoving = false;
    }

    void zoneHeadChanged() {
        rightSuppressed = rightX != 0 || rightY != 0;
        xyMoving = false;
    }

    void releaseForSeek(int head, long time) {
        if (headGesture && gestureHead == head) finishHead(false, time);
        if (head == owner.selectedHead) leftSuppressed = leftX != 0 || leftY != 0;
    }

    void clearFocus() { navigation.clear(); }
    boolean clicking() { return clicking; }

    private void postFrame() {
        if (framePosted) return;
        framePosted = true;
        if (frameTime == 0) frameTime = SystemClock.uptimeMillis();
        owner.getWindow().getDecorView().postOnAnimation(frame);
    }

    private void advanceHead(long time, float nextX, float nextY) {
        // Integrate the previous stick position up to this event. The new velocity
        // goes to the audio thread immediately, including on the first deflection.
        if (headGesture && !leftSuppressed) {
            float seconds = Math.min(.032f, Math.max(0, time - headTime) * .001f);
            radius = Math.max(0, Math.min(NoutEngine.COUNT - 1, radius - leftY * RING_SPEED * seconds));
            phase = wrap(phase + leftX * PHASE_SPEED * seconds);
        }
        headTime = time;
        leftX = nextX;
        leftY = nextY;
        boolean left = leftX != 0 || leftY != 0;
        if (leftSuppressed) {
            if (!left) leftSuppressed = false;
            left = false;
        }
        if (left && !headGesture) beginHead(time);
        if (headGesture) {
            NoutJoystickGate.Decision gate = headGate.update(left,
                    owner.controllerHeadRecording(), false, time);
            if (left) {
                owner.controllerMoveHead(gestureHead, radius, phase, leftX * PHASE_SPEED, time);
            } else if (gate == NoutJoystickGate.Decision.ENTERED_NEUTRAL) {
                // Stop the platter immediately, but keep the gesture alive long
                // enough for the stick to cross center and reverse direction.
                owner.controllerMoveHead(gestureHead, radius, phase, 0, time);
            }
            if (gate == NoutJoystickGate.Decision.RELEASE) finishHead(false, time);
        }
    }

    private void advanceLayers(long time, float seconds) {
        boolean right = rightX != 0 || rightY != 0;
        if (rightSuppressed) {
            if (!right) rightSuppressed = false;
            right = false;
        }
        if (right && !xyMoving) {
            owner.controllerBeginLayersMove();
            xyMoving = true;
        }
        if (right && seconds > 0) {
            owner.controllerMoveLayers(rightX * XY_SPEED * seconds, rightY * XY_SPEED * seconds, time);
        }
        if (!right && xyMoving) {
            owner.controllerCommitLayers();
            xyMoving = false;
        }
    }

    private void updateHat(long time, int nextHatX, int nextHatY) {
        ViewGroup editor = owner.controllerEditor();
        if (nextHatX != hatX && nextHatX != 0) {
            dpad(nextHatX < 0 ? KeyEvent.KEYCODE_DPAD_LEFT : KeyEvent.KEYCODE_DPAD_RIGHT, time, editor);
        }
        if (nextHatY != hatY && nextHatY != 0) {
            dpad(nextHatY < 0 ? KeyEvent.KEYCODE_DPAD_UP : KeyEvent.KEYCODE_DPAD_DOWN, time, editor);
        }
        hatX = nextHatX;
        hatY = nextHatY;
    }

    private void selectHead(int head, long time) {
        if (headGesture && gestureHead != head) finishHead(false, time);
        owner.selectHead(head);
    }

    private void beginHead(long time) {
        int head = owner.selectedHead;
        if (!owner.controllerBeginHead(head, time)) return;
        gestureHead = head;
        radius = owner.controllerHeadRadius(head);
        phase = owner.controllerHeadPhase(head);
        headGate.reset();
        headGesture = true;
    }

    private void finishHead(boolean cancel, long time) {
        if (!headGesture) return;
        owner.controllerEndHead(gestureHead, cancel, time);
        headGate.reset();
        headGesture = false;
        gestureHead = -1;
    }

    private void dpad(int code, long time, ViewGroup editor) {
        if (code == lastDpad && time - lastDpadTime < 80) return;
        lastDpad = code;
        lastDpadTime = time;
        ViewGroup root = editor == null ? owner.controllerPanel() : editor;
        navigation.move(root, editor == null ? owner.controllerTab() : null, code);
    }

    private void activateControl(ViewGroup editor) {
        View target = navigation.selected(editor == null ? owner.controllerPanel() : editor,
                editor == null ? owner.controllerTab() : null, View.FOCUS_FORWARD);
        if (target instanceof SeekBar) navigation.toggleSlider();
        else if (target != null) {
            clicking = true;
            try {
                target.performClick();
            } finally {
                clicking = false;
            }
        }
    }

    private static boolean isController(InputDevice device, int source) {
        return (source & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                || (source & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
                || (device != null && (device.supportsSource(InputDevice.SOURCE_GAMEPAD)
                    || device.supportsSource(InputDevice.SOURCE_JOYSTICK)));
    }

    private static float shape(float value) {
        float amount = Math.abs(value);
        if (amount <= DEAD_ZONE) return 0;
        float normalized = (amount - DEAD_ZONE) / (1 - DEAD_ZONE);
        return Math.copySign(normalized * (.22f + .78f * normalized), value);
    }

    private static float wrap(float value) { return value - (float) Math.floor(value); }
}
