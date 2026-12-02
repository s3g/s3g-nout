package com.s3g.nout;

import java.util.Arrays;

/** Captures independent head tracks on one touch-event timeline. */
final class NoutMotionTake {
    static final int MAX_MS = 30_000;
    static final int MIN_MS = 140;
    private static final int INTERVAL = 16;
    private static final int CAPACITY = MAX_MS / INTERVAL + 1;

    private final long start;
    private final boolean group;
    private final Track[] tracks = new Track[NoutEngine.COUNT];
    private int held;

    NoutMotionTake(long start, boolean group) {
        this.start = start;
        this.group = group;
    }

    void grab(int head, boolean radial, boolean angular, long time) {
        if (!group && held != 0) return;
        Track track = tracks[head];
        if (track == null) tracks[head] = new Track(radial, angular);
        else track.hold(index(time));
        held |= 1 << head;
    }

    void write(int head, float radius, float angle, long time) {
        if ((held & (1 << head)) == 0 || time - start > MAX_MS) return;
        tracks[head].write(index(time), radius, angle >= 1f ? 0f : angle);
    }

    boolean release(int head) {
        int bit = 1 << head;
        if ((held & bit) == 0) return false;
        held &= ~bit;
        return held == 0;
    }

    NoutEngine.Motion[] finish(long time, String groupId) {
        int duration = (int) Math.min(MAX_MS, time - start);
        if (duration < MIN_MS) return null;
        NoutEngine.Motion[] result = new NoutEngine.Motion[tracks.length];
        int count = 0;
        for (Track track : tracks) if (track != null && track.next != 0) count++;
        NoutEngine.MotionClock clock = group && count > 1 ? new NoutEngine.MotionClock(groupId, duration) : null;
        int last = index(time);
        for (int head = 0; head < result.length; head++) {
            Track track = tracks[head];
            if (track != null && track.next != 0) {
                track.hold(last);
                result[head] = new NoutEngine.Motion(copy(track.radii, last + 1),
                        copy(track.angles, last + 1), duration, clock);
            }
        }
        return result;
    }

    private int index(long time) {
        return (int) (Math.max(0L, Math.min(MAX_MS, time - start)) / INTERVAL);
    }

    private static float[] copy(float[] values, int count) {
        return values == null ? null : Arrays.copyOf(values, count);
    }

    private static final class Track {
        final float[] radii, angles;
        int next;
        float lastRadius, lastAngle;

        Track(boolean radial, boolean angular) {
            radii = radial ? new float[CAPACITY] : null;
            angles = angular ? new float[CAPACITY] : null;
        }

        void hold(int index) {
            if (next != 0) write(index, lastRadius, lastAngle);
        }

        void write(int index, float radius, float angle) {
            if (index + 1 < next) return;
            if (radii != null) fill(radii, index, next == 0 ? radius : lastRadius, radius, false);
            if (angles != null) fill(angles, index, next == 0 ? angle : lastAngle, angle, true);
            next = index + 1;
            lastRadius = radius;
            lastAngle = angle;
        }

        private void fill(float[] values, int index, float from, float to, boolean circular) {
            int missing = index - next + 1;
            float delta = circular ? NoutEngine.angleDelta(to - from) : to - from;
            for (int i = 0; i < missing; i++) {
                float value = from + delta * (i + 1) / missing;
                values[next + i] = circular ? value - (float) Math.floor(value) : value;
            }
            values[index] = to;
        }
    }
}
