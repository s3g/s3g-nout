package com.s3g.nout;

import java.util.Arrays;

/** A band-limited spectral tail mixed with the time-aligned stereo input. */
final class NoutLayerBlur {
    static final int DOWNSAMPLE = 4;
    private static final int SIZE = 128, HALF = SIZE / 2;
    static final int HOP = HALF;
    private static final int OLA = SIZE * 2;
    private static final float[] WINDOW = new float[SIZE], COS = new float[HALF], SIN = new float[HALF];
    private static final int[] REVERSE = new int[SIZE];
    static {
        for (int i = 0; i < SIZE; i++) {
            WINDOW[i] = (float) Math.sqrt(.5 - .5 * Math.cos(2 * Math.PI * i / SIZE));
            REVERSE[i] = Integer.reverse(i) >>> (32 - Integer.numberOfTrailingZeros(SIZE));
            if (i < HALF) {
                COS[i] = (float) Math.cos(2 * Math.PI * i / SIZE);
                SIN[i] = (float) -Math.sin(2 * Math.PI * i / SIZE);
            }
        }
    }

    private final float[] input = new float[SIZE], output = new float[OLA];
    private final float[] real = new float[SIZE], imaginary = new float[SIZE];
    private final float[] memory = new float[HALF + 1];
    private final float[] held = new float[HALF + 1];
    private final float[] phaseR = new float[HALF + 1], phaseI = new float[HALF + 1];
    private final float[] stepR = new float[HALF + 1], stepI = new float[HALF + 1];
    private final boolean[] observed = new boolean[HALF + 1];
    private final LowPass reconstruction = new LowPass(.095, .70710678);
    private final int offset;
    private int valid, write, read, hop, sub;
    private float previous, next, energy;

    NoutLayerBlur(int lane) { offset = lane * 7 & (HOP - 1); }

    void reset() {
        if (valid == 0 && sub == 0) return;
        Arrays.fill(input, 0);
        Arrays.fill(output, 0);
        Arrays.fill(memory, 0);
        Arrays.fill(held, 0);
        Arrays.fill(phaseR, 0);
        Arrays.fill(phaseI, 0);
        Arrays.fill(observed, false);
        write = read = sub = valid = 0;
        hop = offset;
        previous = next = energy = 0;
        reconstruction.reset();
    }

    void mix(NoutLayerEffects.History in, NoutLayerTone.Parameters p, float weight) {
        if (valid == 0 && sub == 0) hop = offset;
        float mid = in.blurSample();
        float body = reconstruction.tick(previous + (next - previous) * (sub * .25f));
        if (++sub == DOWNSAMPLE) {
            sub = 0;
            input[write] = mid;
            write = (write + 1) & (SIZE - 1);
            previous = next;
            next = output[read];
            output[read] = 0;
            if (++hop == HOP) {
                hop = 0;
                spectrum(p);
            }
            read = (read + 1) & (OLA - 1);
            if (valid < SIZE * 2) valid++;
        }
        float direct = 1 - .24f * p.smear;
        float tail = body * (.24f + .66f * p.smear);
        in.left += (in.liveLeft * direct + tail) * weight;
        in.right += (in.liveRight * direct + tail) * weight;
    }

    private void spectrum(NoutLayerTone.Parameters p) {
        for (int i = 0; i < SIZE; i++) {
            real[REVERSE[i]] = input[(write + i) & (SIZE - 1)] * WINDOW[i];
            imaginary[REVERSE[i]] = 0;
        }
        transform(false);
        float inputEnergy = 0;
        for (int k = 1; k < HALF; k++) {
            float r = real[k], j = imaginary[k];
            float power = r * r + j * j;
            inputEnergy += power;
            float magnitude = (float) Math.sqrt(power);
            memory[k] = Math.max(magnitude, memory[k] * p.decay);
            if (memory[k] < .025f) {
                memory[k] = held[k] = phaseR[k] = phaseI[k] = 0;
                observed[k] = false;
                continue;
            }
            boolean trusted = magnitude > .025f && magnitude >= memory[k] * .68f;
            float priorR = phaseR[k], priorI = phaseI[k];
            if (trusted) {
                float inv = 1f / magnitude;
                float currentR = r * inv, currentI = j * inv;
                if (observed[k]) {
                    // The complex phase ratio measures the actual frequency, including off-bin notes.
                    stepR[k] = currentR * priorR + currentI * priorI;
                    stepI[k] = currentI * priorR - currentR * priorI;
                } else if (priorR == 0 && priorI == 0) {
                    stepR[k] = (k & 1) == 0 ? 1 : -1;
                    stepI[k] = 0;
                }
                phaseR[k] = currentR;
                phaseI[k] = currentI;
            } else {
                phaseR[k] = priorR * stepR[k] - priorI * stepI[k];
                phaseI[k] = priorR * stepI[k] + priorI * stepR[k];
            }
            observed[k] = trusted;
            // Synthesize the lingering energy without adding a delayed copy of the live signal.
            held[k] = Math.max(0, memory[k] - magnitude);
        }
        energy = Math.max(inputEnergy, energy * p.decay * p.decay);
        float outputEnergy = 0;
        for (int k = 1; k < HALF; k++) {
            float adjacent = (held[k - 1] + held[k + 1]) * .5f;
            float magnitude = held[k] + (adjacent - held[k]) * p.smear * .42f;
            float tone = 1 + p.tone * (k / (float) HALF - .5f);
            float r = phaseR[k] * magnitude * tone;
            float j = phaseI[k] * magnitude * tone;
            real[k] = real[SIZE - k] = r;
            imaginary[k] = j;
            imaginary[SIZE - k] = -j;
            outputEnergy += r * r + j * j;
        }
        real[0] = real[HALF] = imaginary[0] = imaginary[HALF] = 0;
        for (int i = 1; i < SIZE; i++) {
            int j = REVERSE[i];
            if (j <= i) continue;
            float r = real[i], q = imaginary[i];
            real[i] = real[j];
            imaginary[i] = imaginary[j];
            real[j] = r;
            imaginary[j] = q;
        }
        transform(true);
        float gain = (outputEnergy > energy && outputEnergy > 0 ? (float) Math.sqrt(energy / outputEnergy) : 1) / SIZE;
        for (int i = 0; i < SIZE; i++) {
            output[(read + 1 + i) & (OLA - 1)] += real[i] * WINDOW[i] * gain;
        }
    }

    /** Three Butterworth sections suppress foldback before the 4× rate reduction. */
    static final class Decimator {
        private final LowPass a = new LowPass(.080, .51763809);
        private final LowPass b = new LowPass(.080, .70710678);
        private final LowPass c = new LowPass(.080, 1.93185165);

        float tick(float x) { return c.tick(b.tick(a.tick(x))); }

        void reset() {
            a.reset();
            b.reset();
            c.reset();
        }
    }

    private static final class LowPass {
        private final float b0, b1, a1, a2;
        private float s1, s2;

        LowPass(double cutoff, double q) {
            double angle = 2 * Math.PI * cutoff;
            double c = Math.cos(angle), alpha = Math.sin(angle) / (2 * q);
            b0 = (float) ((1 - c) / (2 * (1 + alpha)));
            b1 = 2 * b0;
            a1 = (float) (-2 * c / (1 + alpha));
            a2 = (float) ((1 - alpha) / (1 + alpha));
        }

        float tick(float x) {
            float y = b0 * x + s1;
            s1 = b1 * x - a1 * y + s2;
            s2 = b0 * x - a2 * y;
            return y;
        }

        void reset() { s1 = s2 = 0; }
    }

    private void transform(boolean inverse) {
        for (int span = 2; span <= SIZE; span *= 2) {
            int half = span / 2, step = SIZE / span;
            for (int i = 0; i < SIZE; i += span) {
                for (int a = i, b = i + half, twiddle = 0; a < i + half; a++, b++, twiddle += step) {
                    float c = COS[twiddle], s = inverse ? -SIN[twiddle] : SIN[twiddle];
                    float r = real[b] * c - imaginary[b] * s;
                    float q = real[b] * s + imaginary[b] * c;
                    real[b] = real[a] - r;
                    imaginary[b] = imaginary[a] - q;
                    real[a] += r;
                    imaginary[a] += q;
                }
            }
        }
    }
}
