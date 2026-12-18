package com.s3g.midixy;

import java.util.Arrays;

/** Shared, immutable crossing index and voiced-period estimates, made when the corpus is prepared. */
final class SlabPeriodMap {
    final int[] crossings;
    private final float[] periods;
    private final int first, size;

    SlabPeriodMap(short[] pcm, int start, int length) {
        first = start;
        size = length;
        long l = 0, r = 0;
        for (int i = 0; i < length; i += 8) {
            l += Math.abs((int) pcm[2 * (start + i)]);
            r += Math.abs((int) pcm[2 * (start + i) + 1]);
        }
        int ch = r > l ? 1 : 0, count = 0, last = -8;
        int[] work = new int[Math.max(4, Math.min(256, length))];
        for (int i = 1; i < length; i++) {
            int at = 2 * (start + i) + ch;
            if (i - last < 4 || pcm[at - 2] > 0 || pcm[at] <= 0)
                continue;
            if (count == work.length)
                work = Arrays.copyOf(work, count * 2);
            work[count++] = start + i;
            last = i;
        }
        crossings = Arrays.copyOf(work, count);
        periods = new float[Math.max(1, Math.min(64, (length + 959) / 960))];
        float[] x = new float[384], diff = new float[145];
        for (int i = 0; i < periods.length; i++) {
            int center = (int) ((i + .5) * length / periods.length);
            int begin = Math.max(0, Math.min(Math.max(0, length - x.length * 6), center - x.length * 3));
            for (int k = 0; k < x.length; k++) {
                int p = begin + k * 6, sum = 0;
                for (int q = p; q < Math.min(p + 6, length); q++) sum += pcm[2 * (start + q) + ch];
                x[k] = sum / 196608f;
            }
            // Cumulative mean normalized difference. Use the first clear period minimum.
            double cumulative = 0;
            for (int lag = 1; lag < diff.length; lag++) {
                double d = 0;
                for (int k = 0; k < 224; k++) {
                    float a = x[k] - x[k + lag];
                    d += a * a;
                }
                cumulative += d;
                diff[lag] = cumulative > 1e-8 ? (float) (d * lag / cumulative) : 1;
            }
            for (int lag = 6; lag < diff.length - 1; lag++) {
                if (diff[lag] > .22 || diff[lag] > diff[lag + 1])
                    continue;
                float denominator = diff[lag - 1] + diff[lag + 1] - 2 * diff[lag];
                float off = denominator > 1e-6f ? .5f * (diff[lag - 1] - diff[lag + 1]) / denominator : 0;
                periods[i] = 6 * (lag + Math.max(-.5f, Math.min(.5f, off)));
                break;
            }
        }
    }

    float period(int pos) {
        int i = (int) ((long) (pos - first) * periods.length / Math.max(1, size));
        return periods[Math.max(0, Math.min(periods.length - 1, i))];
    }

    int lower(int position) {
        int i = Arrays.binarySearch(crossings, position);
        return i < 0 ? -1 - i : i;
    }

    int mark(int position, float period) {
        int i = lower(position), best = position;
        float gap = period * .5f;
        if (i < crossings.length && crossings[i] - position < gap) {
            best = crossings[i];
            gap = best - position;
        }
        if (i > 0 && position - crossings[i - 1] < gap)
            best = crossings[i - 1];
        return best;
    }
}
