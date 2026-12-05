package com.s3g.nout;

/** Anti-alias filter for the recorder's 96 kHz to 48 kHz stereo path. */
final class NoutCaptureDecimator {
    private static final int TAPS = 63;
    static final int HISTORY_SAMPLES = 2 * (TAPS - 1);
    private static final float[] COEFFICIENTS = coefficients();

    private NoutCaptureDecimator() { }

    static short sample(short[] block, short[] history, int index) {
        float value = 0;
        for (int tap = 0, source = index; tap < TAPS; tap++, source -= 2) {
            int input = source >= 0 ? block[source]
                    : history == null ? 0 : history[HISTORY_SAMPLES + source];
            value += input * COEFFICIENTS[tap];
        }
        return (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(value)));
    }

    private static float[] coefficients() {
        float[] result = new float[TAPS];
        double cutoff = 0.45;
        double middle = (TAPS - 1) / 2.0;
        double sum = 0;
        for (int tap = 0; tap < TAPS; tap++) {
            double distance = tap - middle;
            double angle = Math.PI * distance / middle;
            double window = .42 + .5 * Math.cos(angle) + .08 * Math.cos(2 * angle);
            double sinc = distance == 0 ? cutoff
                    : Math.sin(Math.PI * cutoff * distance) / (Math.PI * distance);
            result[tap] = (float) (window * sinc);
            sum += result[tap];
        }
        for (int tap = 0; tap < TAPS; tap++) result[tap] /= (float) sum;
        return result;
    }
}
