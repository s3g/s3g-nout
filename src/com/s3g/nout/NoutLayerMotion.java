package com.s3g.nout;

import java.util.Arrays;

/** Records two linear axes on one touch timeline. */
final class NoutLayerMotion {
    private static final int STEP_MS = 16;
    private static final int CAPACITY = NoutMotionTake.MAX_MS / STEP_MS + 1;

    static final class Take {
        final int milliseconds;
        final float[] x, y;

        Take(int duration, float[] x, float[] y) {
            milliseconds = duration;
            this.x = x;
            this.y = y;
        }

        float at(float[] track, double phase) {
            double position = phase * (track.length - 1);
            int i = Math.min(track.length - 1, (int) position);
            return i == track.length - 1 ? track[i] : track[i] + (track[i + 1] - track[i]) * (float) (position - i);
        }
    }

    private final long start;
    private final float[] x = new float[CAPACITY], y = new float[CAPACITY];
    private int next;

    NoutLayerMotion(long start) { this.start = start; }

    void write(long time, float horizontal, float vertical) {
        if (time - start > NoutMotionTake.MAX_MS) return;
        int index = index(time);
        if (index + 1 < next) return;
        for (int i = next; i <= index; i++) {
            float mix = (i - next + 1) / (float) (index - next + 1);
            x[i] = next == 0 ? horizontal : x[next - 1] + (horizontal - x[next - 1]) * mix;
            y[i] = next == 0 ? vertical : y[next - 1] + (vertical - y[next - 1]) * mix;
        }
        x[index] = horizontal;
        y[index] = vertical;
        next = index + 1;
    }

    Take finish(long time) {
        int duration = (int) Math.min(NoutMotionTake.MAX_MS, time - start);
        if (duration < NoutMotionTake.MIN_MS || next == 0) return null;
        int count = index(time) + 1;
        Arrays.fill(x, next, count, x[next - 1]);
        Arrays.fill(y, next, count, y[next - 1]);
        return new Take(duration, Arrays.copyOf(x, count), Arrays.copyOf(y, count));
    }

    private int index(long time) {
        return (int) (Math.max(0, Math.min(NoutMotionTake.MAX_MS, time - start)) / STEP_MS);
    }
}
