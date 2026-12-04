package com.s3g.nout;

/** Distinguishes a direction-change center crossing from the end of a joystick gesture. */
final class NoutJoystickGate {
    static final long GESTURE_NEUTRAL_MS = 220;

    enum Decision { MOVING, ENTERED_NEUTRAL, WAITING, RELEASE }

    private long neutralSince = -1;

    Decision update(boolean moving, boolean recording, boolean triggerHeld, long time) {
        if (moving) {
            neutralSince = -1;
            return Decision.MOVING;
        }
        boolean entered = neutralSince < 0;
        if (entered) neutralSince = time;
        if (!triggerHeld && (!recording || time - neutralSince >= GESTURE_NEUTRAL_MS)) {
            return Decision.RELEASE;
        }
        return entered ? Decision.ENTERED_NEUTRAL : Decision.WAITING;
    }

    boolean pendingRelease(boolean triggerHeld) { return neutralSince >= 0 && !triggerHeld; }

    void reset() { neutralSince = -1; }
}
