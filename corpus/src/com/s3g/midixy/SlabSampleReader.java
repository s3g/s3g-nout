package com.s3g.midixy;

/** Stereo windowed-sinc interpolation with a speed-dependent anti-alias filter. */
final class SlabSampleReader {
    private static final int TAPS = 12, PHASES = 128;
    private static final double[] RATIOS = {
            1, 1.125, 1.25, 1.5, 1.75, 2, 2.5, 3, 3.5, 4, 5, 6, 8, 12, 16, 32, 64
    };
    private static final float[][] KERNELS = kernels();
    float left, right;
    private double lastSpeed = -1;
    private int band;
    private float blend;

    private static float[][] kernels() {
        float[][] result = new float[RATIOS.length][PHASES * TAPS];
        for (int band = 0; band < RATIOS.length; band++) {
            double cutoff = 1 / RATIOS[band];
            for (int phase = 0; phase < PHASES; phase++) {
                double sum = 0;
                for (int tap = 0; tap < TAPS; tap++) {
                    double x = tap - (TAPS / 2 - 1) - phase / (double) PHASES;
                    double angle = Math.PI * x / (TAPS / 2);
                    double window = .42 + .5 * Math.cos(angle) + .08 * Math.cos(2 * angle);
                    double sinc = x == 0 ? cutoff : Math.sin(Math.PI * x * cutoff) / (Math.PI * x);
                    result[band][phase * TAPS + tap] = (float) (window * sinc);
                    sum += window * sinc;
                }
                for (int tap = 0; tap < TAPS; tap++) result[band][phase * TAPS + tap] /= sum;
            }
        }
        return result;
    }

    void read(short[] data, int base, int length, double position, double step, boolean wrap) {
        int whole = (int) position;
        int phase = (int) ((position - whole) * PHASES);
        double speed = Math.abs(step);
        if (speed <= 1 && phase == 0) {
            int at = 2 * (base + whole);
            left = data[at];
            right = data[at + 1];
            return;
        }
        if (speed != lastSpeed) {
            while (band + 1 < RATIOS.length && speed >= RATIOS[band + 1]) band++;
            while (band > 0 && speed < RATIOS[band]) band--;
            blend = band + 1 == RATIOS.length || speed <= RATIOS[band] ? 0
                    : (float) ((speed - RATIOS[band]) / (RATIOS[band + 1] - RATIOS[band]));
            lastSpeed = speed;
        }
        float[] low = KERNELS[band];
        float[] high = blend == 0 ? low : KERNELS[band + 1];
        int first = whole - (TAPS / 2 - 1);
        int kernel = phase * TAPS;
        float l = 0, r = 0;
        if (first >= 0 && first + TAPS <= length) {
            int at = 2 * (base + first);
            for (int tap = 0; tap < TAPS; tap++, at += 2) {
                float w = low[kernel + tap];
                w += blend * (high[kernel + tap] - w);
                l += w * data[at];
                r += w * data[at + 1];
            }
        } else {
            for (int tap = 0; tap < TAPS; tap++) {
                int index = first + tap;
                if (index < 0 || index >= length) {
                    index = wrap ? Math.floorMod(index, length) : Math.max(0, Math.min(index, length - 1));
                }
                int at = 2 * (base + index);
                float w = low[kernel + tap];
                w += blend * (high[kernel + tap] - w);
                l += w * data[at];
                r += w * data[at + 1];
            }
        }
        left = l;
        right = r;
    }
}
