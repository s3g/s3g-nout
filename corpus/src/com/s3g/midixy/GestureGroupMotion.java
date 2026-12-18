package com.s3g.midixy;

/** One transport for X/Y and Scale/Angle automation on the selected group. */
final class GestureGroupMotion {
    static final class State {
        final float pivotX, pivotY;
        final GestureAutomation.Take translation, shape;

        State(float pivotX, float pivotY, GestureAutomation.Take translation,
              GestureAutomation.Take shape) {
            this.pivotX = pivotX;
            this.pivotY = pivotY;
            this.translation = translation;
            this.shape = shape;
        }
    }

    private static final float MIN_LOG_SCALE = (float) Math.log(.125);
    private static final float MAX_LOG_SCALE = (float) Math.log(4);
    private final GestureAutomation translation = new GestureAutomation(false);
    private final GestureAutomation shape = new GestureAutomation(true);
    private long recordStart;
    private float pivotX = .5f, pivotY = .5f;
    GestureEngine.Placement pose = GestureEngine.Placement.IDENTITY;

    GestureAutomation translation() { return translation; }
    GestureAutomation shape() { return shape; }

    boolean recording() { return translation.recording(); }
    boolean playing() { return translation.playing; }
    boolean hasTake() { return translation.take != null; }
    int duration() { return hasTake() ? translation.take.duration : 0; }

    void rewindPlaying(long time) {
        if (!playing() || recording()) return;
        translation.rewindPlaying(time);
        shape.rewindPlaying(time);
        refreshPose();
    }

    void begin(float x, float y, long time) {
        if (recording()) return;
        if (!hasTake()) {
            pivotX = x;
            pivotY = y;
        }
        recordStart = time;
        translation.begin(time, translation.first, translation.second);
        shape.begin(time, shape.first, shape.second);
        refreshPose();
    }

    void move(float dx, float dy, float ratio, float turn, long time) {
        if (!recording() || time - recordStart >= GestureAutomation.MAX_MS) return;
        tick(time);
        int moveAxes = axes(dx != 0, dy != 0);
        if (moveAxes != 0) {
            translation.record(time, bounded(translation.first + dx, -2, 2),
                    bounded(translation.second + dy, -2, 2), moveAxes);
        }
        int shapeAxes = axes(ratio != 1, turn != 0);
        if (shapeAxes != 0) {
            shape.record(time, bounded(shape.first + (float) Math.log(ratio), MIN_LOG_SCALE, MAX_LOG_SCALE),
                    shape.second + turn, shapeAxes);
        }
        refreshPose();
    }

    void releaseShape(long time) {
        shape.release(time, GestureAutomation.BOTH);
        refreshPose();
    }

    void finish(long time, boolean keep) {
        if (!recording()) return;
        boolean changed = translation.hasRecordingChanges() || shape.hasRecordingChanges();
        translation.finish(time, keep && changed, true);
        shape.finish(time, keep && changed, true);
        refreshPose();
    }

    boolean tick(long time) {
        if (recording() && time - recordStart >= GestureAutomation.MAX_MS) {
            finish(time, true);
            return true;
        }
        boolean active = translation.tick(time);
        if (active) {
            shape.tick(time);
            refreshPose();
        }
        return active;
    }

    void setSpeed(float speed, long time) {
        translation.setSpeed(speed, time);
        shape.setSpeed(speed, time);
        refreshPose();
    }

    void setDirection(GestureEngine.Direction direction, long time) {
        translation.setDirection(direction, time);
        shape.setDirection(direction, time);
        refreshPose();
    }

    void toggle(long time) {
        translation.toggle(time);
        shape.toggle(time);
        refreshPose();
    }

    void pause(long time) {
        finish(time, false);
        translation.holdTransport(time);
        shape.holdTransport(time);
        refreshPose();
    }

    void resumeTransport(long time) {
        translation.resumeTransport(time);
        shape.resumeTransport(time);
        refreshPose();
    }

    void load(State state, long time) {
        pivotX = state == null ? .5f : state.pivotX;
        pivotY = state == null ? .5f : state.pivotY;
        translation.load(state == null ? null : state.translation, time);
        shape.load(state == null ? null : state.shape, time);
        refreshPose();
    }

    State snapshot() {
        return hasTake() ? new State(pivotX, pivotY, translation.snapshot(), shape.snapshot()) : null;
    }

    GestureEngine.Sample apply(GestureEngine.Sample sample) {
        return pose.apply(sample, pivotX, pivotY, 1, true);
    }

    float localX(float x, float y) { return pose.localX(x, y, pivotX, pivotY); }
    float localY(float x, float y) { return pose.localY(x, y, pivotX, pivotY); }

    private void refreshPose() {
        float x = translation.first, y = translation.second;
        float scale = shape.first, angle = shape.second;
        pose = x == 0 && y == 0 && scale == 0 && angle == 0 ? GestureEngine.Placement.IDENTITY
                : new GestureEngine.Placement(x, y, (float) Math.exp(scale), angle, 1);
    }

    private static int axes(boolean first, boolean second) {
        return (first ? GestureAutomation.FIRST : 0) | (second ? GestureAutomation.SECOND : 0);
    }

    private static float bounded(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
