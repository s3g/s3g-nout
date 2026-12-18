package com.s3g.midixy;

import java.util.Arrays;

/** One stereo-linked gain for the spectral contribution to the dry mix and its sends. */
final class SlabSpectralPeaks {
    private final float[] left = new float[RoutPercussionMix.BLOCK], right = left.clone();
    final float[] gain = left.clone();
    private final float attackStep, release;
    private float current = 1;

    SlabSpectralPeaks(int rate) {
        attackStep = 1f / Math.max(1, rate * .002f);
        release = (float) -Math.expm1(-1 / (rate * .085));
    }

    void begin(int count) {
        Arrays.fill(left, 0, count, 0);
        Arrays.fill(right, 0, count, 0);
    }

    void observe(int frame, float l, float r) {
        left[frame] += Math.abs(l);
        right[frame] += Math.abs(r);
    }

    void finish(int count) {
        float ahead = 1;
        for (int i = count - 1; i >= 0; --i) {
            float peak = Math.max(left[i], right[i]);
            // Continuous slope from unity at .64 to a .84 ceiling at 1.04.
            float target = 1;
            if (peak >= 1.04f) target = .84f / peak;
            else if (peak > .64f) {
                float excess = peak - .64f;
                target -= excess * excess / (.8f * peak);
            }
            ahead = gain[i] = Math.min(target, ahead + attackStep);
        }
        for (int i = 0; i < count; ++i) {
            current = Math.min(gain[i], current + (1 - current) * release);
            gain[i] = current;
        }
    }

    void idle() { current = 1; }
}
