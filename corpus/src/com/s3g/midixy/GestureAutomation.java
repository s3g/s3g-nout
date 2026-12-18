package com.s3g.midixy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;

/** A timestamped two-value loop, with a clock independent of the gesture path. */
final class GestureAutomation {
    static final int MIN_MS = 80;
    static final int MAX_MS = GestureEngine.MAX_CAPTURE_MS;
    static final int SAMPLE_MS = 8;
    static final int FIRST = 1;
    static final int SECOND = 2;
    static final int BOTH = FIRST | SECOND;
    static final int SEAM_MS = 64;

    static final class Point {
        final int time;
        final float first, second;

        Point(int time, float first, float second) {
            this.time = time;
            this.first = first;
            this.second = second;
        }
    }

    static final class Take {
        final List<Point> points;
        final int duration;
        final boolean playing;
        final float speed;
        final GestureEngine.Direction direction;

        Take(List<Point> points, int duration, boolean playing) {
            this(points, duration, playing, 1, GestureEngine.Direction.FORWARD);
        }

        Take(List<Point> points, int duration, boolean playing, float speed) {
            this(points, duration, playing, speed, GestureEngine.Direction.FORWARD);
        }

        Take(List<Point> points, int duration, boolean playing, float speed,
             GestureEngine.Direction direction) {
            this.points = Collections.unmodifiableList(new ArrayList<>(points));
            this.duration = duration;
            this.playing = playing;
            this.speed = bounded(speed, .25f, 4);
            this.direction = direction;
        }

        static boolean sameEdit(Take a, Take b) {
            return a == b || a != null && b != null && a.duration == b.duration
                    && a.speed == b.speed && a.direction == b.direction && a.points.equals(b.points);
        }

        int period() {
            return duration + SEAM_MS;
        }

        Point at(int phase, boolean angular) {
            int low = 0, high = points.size();
            while (high - low > 1) {
                int mid = (low + high) / 2;
                if (points.get(mid).time <= phase) low = mid;
                else high = mid;
            }
            Point a = points.get(low);
            if (a.time == phase) return a;
            if (high == points.size()) {
                Point start = points.get(0);
                float endAngle = angular
                        ? a.second + GestureEngine.angleDelta(start.second - a.second) : start.second;
                float mix = (phase - a.time) / (float) (period() - a.time);
                return new Point(phase, lerp(a.first, start.first, mix), lerp(a.second, endAngle, mix));
            }
            Point b = points.get(high);
            float mix = (phase - a.time) / (float) (b.time - a.time);
            return new Point(phase, lerp(a.first, b.first, mix), lerp(a.second, b.second, mix));
        }
    }

    final boolean angular;
    Take take;
    boolean playing;
    private boolean transportHeld;
    float first, second, speed = 1;
    GestureEngine.Direction direction = GestureEngine.Direction.FORWARD;
    int phase;
    private long started, recordStart;
    private int motionPhase, startMotion;
    private ArrayList<Point> recording;
    private Overdub overdub;
    private Point pending;
    private boolean changed;

    GestureAutomation(boolean angular) {
        this.angular = angular;
    }

    boolean recording() {
        return recording != null || overdub != null;
    }

    void rewindPlaying(long time) {
        if (!playing || take == null || recording()) return;
        startMotion = motionPhase = 0;
        started = time;
        sample(time);
    }

    void begin(long time, float initialFirst, float initialSecond) {
        if (recording()) return;
        recordStart = time;
        changed = false;
        if (take != null) {
            sample(time);
            overdub = new Overdub(motionPhase, take, speed, direction);
            return;
        }
        recording = new ArrayList<>();
        pending = new Point(0, initialFirst, initialSecond);
        recording.add(pending);
        first = initialFirst;
        second = initialSecond;
    }

    void record(long time, float nextFirst, float nextSecond, int axes) {
        int elapsed = elapsed(time);
        if (overdub != null) {
            if ((axes & FIRST) != 0) overdub.write(overdub.firstAxis, elapsed, nextFirst, false);
            if ((axes & SECOND) != 0) overdub.write(overdub.secondAxis, elapsed, nextSecond, angular);
            previewOverdub(elapsed);
            return;
        }
        if (pending.time == MAX_MS || elapsed < pending.time) return;
        if ((axes & FIRST) == 0) nextFirst = first;
        if ((axes & SECOND) == 0) nextSecond = second;
        if (angular) {
            nextSecond = pending.second + GestureEngine.angleDelta(nextSecond - pending.second);
        }
        changed |= nextFirst != first || nextSecond != second;
        first = nextFirst;
        second = nextSecond;
        pending = new Point(elapsed, first, second);
        if (elapsed - recording.get(recording.size() - 1).time >= SAMPLE_MS) {
            recording.add(pending);
        }
    }

    void finish(long time, boolean keep) {
        finish(time, keep, false);
    }

    boolean hasRecordingChanges() {
        return overdub == null ? changed : overdub.wrote();
    }

    /** Keep the clock aligned when the other half of a group take has changed. */
    void finish(long time, boolean keep, boolean keepStill) {
        if (!recording()) return;
        int duration = elapsed(time);
        if (overdub != null) {
            if (keep && duration >= MIN_MS && (overdub.wrote() || keepStill)) {
                if (overdub.wrote()) {
                    release(time, BOTH);
                    take = overdub.merge(take, angular, playing, speed, direction);
                }
                motionPhase = startMotion = overdub.motionAt(duration);
                phase = overdub.phaseAt(duration);
                started = time;
            } else if (!playing) {
                motionPhase = overdub.startMotion;
                phase = overdub.phaseForMotion(motionPhase);
            }
            overdub = null;
            sample(time);
            return;
        }
        if (keep && (changed || keepStill) && duration >= MIN_MS) {
            Point last = recording.get(recording.size() - 1);
            Point end = new Point(duration, pending.first, pending.second);
            if (last.time == duration) recording.set(recording.size() - 1, end);
            else recording.add(end);
            load(new Take(recording, duration, true), time);
        } else {
            first = second = 0;
        }
        recording = null;
        pending = null;
    }

    private int elapsed(long time) {
        return (int) Math.max(0, Math.min(MAX_MS, time - recordStart));
    }

    void release(long time, int axes) {
        if (overdub == null) return;
        int elapsed = elapsed(time);
        if ((axes & FIRST) != 0) overdub.release(overdub.firstAxis, elapsed);
        if ((axes & SECOND) != 0) overdub.release(overdub.secondAxis, elapsed);
        previewOverdub(elapsed);
    }

    void load(Take saved, long time) {
        recording = null;
        overdub = null;
        pending = null;
        take = saved;
        direction = saved == null ? GestureEngine.Direction.FORWARD : saved.direction;
        motionPhase = startMotion = 0;
        phase = saved == null ? 0 : phaseForMotion(saved, direction, 0);
        started = time;
        transportHeld = false;
        playing = saved != null && saved.playing;
        speed = saved == null ? 1 : saved.speed;
        if (saved == null) first = second = 0;
        else sample(time);
    }

    void clear() {
        load(null, 0);
    }

    Take snapshot() {
        return take == null ? null : new Take(take.points, take.duration, playing || transportHeld, speed, direction);
    }

    void setSpeed(float next, long time) {
        if (take == null || recording()) return;
        sample(time);
        startMotion = motionPhase;
        started = time;
        speed = bounded(next, .25f, 4);
    }

    void setDirection(GestureEngine.Direction next, long time) {
        if (take == null || recording() || next == direction) return;
        sample(time);
        direction = next;
        motionPhase = startMotion = motionForPhase(take, direction, phase);
        phase = phaseForMotion(take, direction, motionPhase);
        started = time;
        Point point = take.at(phase, angular);
        first = point.first;
        second = point.second;
    }

    void holdTransport(long time) {
        if (!playing) return;
        toggle(time);
        transportHeld = true;
    }

    void resumeTransport(long time) {
        if (transportHeld) toggle(time);
    }

    void toggle(long time) {
        if (take == null || recording()) return;
        transportHeld = false;
        sample(time);
        startMotion = motionPhase;
        started = time;
        playing = !playing;
    }

    boolean tick(long time) {
        if (recording()) {
            if (time - recordStart >= MAX_MS) finish(time, true);
            else if (overdub != null) previewOverdub(elapsed(time));
            return true;
        }
        if (!playing) return false;
        sample(time);
        return true;
    }

    private void sample(long time) {
        if (playing) {
            int cycle = cycleLength(take, direction);
            long clock = (long) (Math.max(0, time - started) * (double) speed);
            motionPhase = wrap(startMotion + clock, cycle);
            phase = phaseForMotion(take, direction, motionPhase);
        }
        Point point = take.at(phase, angular);
        first = point.first;
        second = point.second;
    }

    private void previewOverdub(int elapsed) {
        motionPhase = overdub.motionAt(elapsed);
        phase = overdub.phaseAt(elapsed);
        Point point = take.at(phase, angular);
        first = overdub.firstAxis.preview(phase, point.first);
        second = overdub.secondAxis.preview(phase, point.second);
    }

    private static final class Overdub {
        final int startMotion, duration, period, cycle;
        final float speed;
        final GestureEngine.Direction direction;
        final Axis firstAxis, secondAxis;

        Overdub(int startMotion, Take take, float speed, GestureEngine.Direction direction) {
            this.startMotion = startMotion;
            duration = take.duration;
            period = take.period();
            cycle = cycleLength(take, direction);
            this.speed = speed;
            this.direction = direction;
            firstAxis = new Axis(period);
            secondAxis = new Axis(period);
        }

        int clockAt(int elapsed) {
            return Math.round(elapsed * speed);
        }

        int phaseAt(int elapsed) {
            return phaseForMotion(motionAt(elapsed));
        }

        int motionAt(int elapsed) {
            return wrap(startMotion + clockAt(elapsed), cycle);
        }

        int phaseForClock(int clock) {
            return phaseForMotion(wrap(startMotion + clock, cycle));
        }

        int phaseForMotion(int motion) {
            return GestureAutomation.phaseForMotion(duration, period, direction, motion);
        }

        void write(Axis axis, int elapsed, float value, boolean angular) {
            axis.write(clockAt(elapsed), value, angular, this);
        }

        void release(Axis axis, int elapsed) {
            axis.release(clockAt(elapsed), this);
        }

        boolean wrote() {
            return firstAxis.wrote || secondAxis.wrote;
        }

        Take merge(Take base, boolean angular, boolean playing, float speed,
                   GestureEngine.Direction direction) {
            ArrayList<Point> points = new ArrayList<>();
            int nextOriginal = 0;
            Point previousBase = null;
            boolean previousAngleEdited = false;
            for (int t = 0; t < period; t++) {
                boolean original = nextOriginal < base.points.size()
                        && base.points.get(nextOriginal).time == t;
                if (original) nextOriginal++;
                boolean scaleEdited = firstAxis.edited(t), angleEdited = secondAxis.edited(t);
                if (!original && t != base.duration
                        && !firstAxis.keyframes.get(t) && !secondAxis.keyframes.get(t)
                        && !firstAxis.boundary(t) && !secondAxis.boundary(t)) continue;

                Point before = base.at(t, angular);
                float size = scaleEdited ? firstAxis.values[t] : before.first;
                float turn = angleEdited ? secondAxis.values[t] : before.second;
                if (angular && previousBase != null) {
                    float lastTurn = points.get(points.size() - 1).second;
                    turn = lastTurn + (angleEdited || previousAngleEdited
                            ? GestureEngine.angleDelta(turn - lastTurn)
                            : before.second - previousBase.second);
                }
                points.add(new Point(t, size, turn));
                previousBase = before;
                previousAngleEdited = angleEdited;
            }
            return new Take(points, base.duration, playing, speed, direction);
        }
    }

    private static final class Axis {
        final float[] values;
        final BitSet keyframes;
        int lastTime = -1;
        float lastValue;
        boolean wrote;

        Axis(int period) {
            values = new float[period];
            Arrays.fill(values, Float.NaN);
            keyframes = new BitSet(period);
        }

        void write(int time, float value, boolean angular, Overdub overdub) {
            if (time < lastTime) return;
            if (lastTime >= 0) {
                if (angular) value = lastValue + GestureEngine.angleDelta(value - lastValue);
                for (int t = lastTime + 1; t < time; t++) {
                    int phase = overdub.phaseForClock(t);
                    keyframes.clear(phase);
                    values[phase] = lerp(lastValue, value, (t - lastTime) / (float) (time - lastTime));
                }
            }
            int phase = overdub.phaseForClock(time);
            values[phase] = value;
            keyframes.set(phase);
            lastTime = time;
            lastValue = value;
            wrote = true;
        }

        void release(int time, Overdub overdub) {
            if (lastTime < 0) return;
            write(time, lastValue, false, overdub);
            lastTime = -1;
        }

        boolean edited(int phase) {
            return !Float.isNaN(values[phase]);
        }

        boolean boundary(int phase) {
            boolean current = edited(phase);
            return (phase > 0 && current != edited(phase - 1))
                    || (phase < values.length - 1 && current != edited(phase + 1))
                    || (phase == values.length - 1 && current != edited(0));
        }

        float preview(int phase, float fallback) {
            if (lastTime >= 0) return lastValue;
            return edited(phase) ? values[phase] : fallback;
        }
    }

    private static float lerp(float a, float b, float mix) {
        return a + (b - a) * mix;
    }

    private static int cycleLength(Take take, GestureEngine.Direction direction) {
        return direction == GestureEngine.Direction.PING_PONG
                ? Math.max(1, take.duration * 2) : take.period();
    }

    private static int phaseForMotion(Take take, GestureEngine.Direction direction, int motion) {
        return phaseForMotion(take.duration, take.period(), direction, motion);
    }

    private static int phaseForMotion(int duration, int period,
                                      GestureEngine.Direction direction, int motion) {
        if (direction == GestureEngine.Direction.FORWARD) return wrap(motion, period);
        if (direction == GestureEngine.Direction.REVERSE) return wrap(duration - motion, period);
        int pingPong = wrap(motion, Math.max(1, duration * 2));
        return pingPong <= duration ? pingPong : 2 * duration - pingPong;
    }

    private static int motionForPhase(Take take, GestureEngine.Direction direction, int phase) {
        if (direction == GestureEngine.Direction.FORWARD) return wrap(phase, take.period());
        if (direction == GestureEngine.Direction.REVERSE) {
            return wrap(take.duration - phase, take.period());
        }
        return Math.min(take.duration, Math.max(0, phase));
    }

    private static int wrap(long value, int length) {
        long wrapped = value % length;
        return (int) (wrapped < 0 ? wrapped + length : wrapped);
    }

    private static float bounded(float value, float minimum, float maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }
}
