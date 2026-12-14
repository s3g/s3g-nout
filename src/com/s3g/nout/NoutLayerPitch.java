package com.s3g.nout;

import java.util.Arrays;

/** Waveform-aligned overlap-add on a decimated wet path, with native-rate unison. */
final class NoutLayerPitch {
    private static final int READER_MARGIN = 3;
    private static final int FILTER_INTERVAL = 16;
    private static final int ALIGN_POINTS = 12;
    private static final int MAX_WINDOW_MS = 120;
    private static final double MAX_RATIO = Math.pow(2, 25.75 / 12);
    private static final float INVERSE_Q_A = 1.847759065f, INVERSE_Q_B = .765366865f;

    static final class Parameters {
        float ratioL, ratioR, mixL, mixR, g;
        int stride, hop, search, preview, alignmentPoints, searchStep;

        void configure(int[] values, int rate, int interval) {
            float left = values[0] + (values[1] - values[2]) * .01f;
            float right = values[0] + (values[1] + values[2]) * .01f;
            ratioL = (float) Math.pow(2, left / 12.0);
            ratioR = (float) Math.pow(2, right / 12.0);
            mixL = Math.min(1, Math.abs(left) * 50);
            mixR = Math.min(1, Math.abs(right) * 50);
            stride = interval;
            int wetRate = rate / stride;
            hop = Math.max(1, wetRate * values[3] / 2000);
            search = Math.max(1, wetRate * 8 / 1000);
            preview = wetRate * 4 / 1000;
            // Multiple corners share the audio thread. Keep the same search
            // range but sample it less densely when several can overlap.
            alignmentPoints = stride == 2 ? ALIGN_POINTS : 8;
            searchStep = Math.max(1, search / (stride == 2 ? 24 : 8));
            float fastest = Math.max(1, Math.max(ratioL, ratioR));
            g = (float) Math.tan(Math.PI * .40 / fastest);
        }
    }

    private final Channel left = new Channel(), right = new Channel();
    private final int voice;
    private int sampleRate, mask, write, valid, stride;
    private float g, a, b;
    private float ratioSlew, filterSlew, mixSlew, inverseStride;
    private boolean primed;

    NoutLayerPitch(int voice) { this.voice = voice; }

    void prepare(int rate) {
        int capacity = 1;
        // Size for the fastest reader at half rate, a longer second hop,
        // plus the alignment search and preview on either side of its center.
        double maxHop = rate * MAX_WINDOW_MS / 4000.0;
        int required = (int) Math.ceil(2.25 * maxHop * (MAX_RATIO - 1) + rate * .010)
                + 2 * READER_MARGIN + 4;
        while (capacity < required) capacity *= 2;
        mask = capacity - 1;
        left.prepare(capacity);
        right.prepare(capacity);
        sampleRate = rate;
        stride = 0;
        reset();
    }

    void reset() {
        left.reset();
        right.reset();
        write = valid = 0;
        primed = false;
    }

    void mix(NoutLayerEffects.History in, Parameters p, float weight) {
        if (stride != p.stride) {
            stride = p.stride;
            ratioSlew = slew(stride, sampleRate, .030);
            filterSlew = slew(stride * FILTER_INTERVAL, sampleRate, .012);
            mixSlew = slew(stride, sampleRate, .012);
            inverseStride = 1f / stride;
            reset();
        }
        in.preparePitchInput();
        int phase = in.pitchInput.phase;
        if (phase == 0) tick(in.pitchInput.left, in.pitchInput.right, p);
        float interpolation = (phase + 1) * inverseStride;
        in.left += left.output(in.liveLeft, interpolation) * weight;
        in.right += right.output(in.liveRight, interpolation) * weight;
    }

    private void tick(float inL, float inR, Parameters p) {
        if (!primed) {
            g = p.g;
            left.ratio = p.ratioL;
            right.ratio = p.ratioR;
            primed = true;
        }
        if ((write & (FILTER_INTERVAL - 1)) == 0) {
            g += (p.g - g) * filterSlew;
            a = 1 / (1 + g * (g + INVERSE_Q_A));
            b = 1 / (1 + g * (g + INVERSE_Q_B));
        }
        if (valid <= mask) valid++;
        left.tick(inL, p.ratioL, p.mixL, p, this);
        right.tick(inR, p.ratioR, p.mixR, p, this);
        write = (write + 1) & mask;
    }

    private static float slew(int interval, int rate, double seconds) {
        return (float) -Math.expm1(-interval / (rate * seconds));
    }

    private static final class Channel {
        private float[] history = new float[0];
        private final float[] reference = new float[ALIGN_POINTS];
        private final int[] offsets = new int[ALIGN_POINTS];
        private int age, hop;
        private float ratio, mix, previous, shifted, inverseHop;
        private float outgoingLag, outgoingRate, incomingLag, incomingRate;
        private float s1, s2, s3, s4;

        void prepare(int capacity) {
            if (history.length != capacity) history = new float[capacity];
        }

        void reset() {
            age = hop = 0;
            ratio = 1;
            mix = previous = shifted = s1 = s2 = s3 = s4 = 0;
        }

        void tick(float input, float targetRatio, float targetMix, Parameters params, NoutLayerPitch p) {
            // A fourth-order low-pass attenuates frequencies that would fold
            // back into the output during upward shifts.
            float part = p.a * (s1 + p.g * (input - s2));
            float low = s2 + p.g * part;
            s1 = 2 * part - s1;
            s2 = 2 * low - s2;
            part = p.b * (s3 + p.g * (low - s4));
            float filtered = s4 + p.g * part;
            s3 = 2 * part - s3;
            s4 = 2 * filtered - s4;
            history[p.write] = filtered;

            ratio += (targetRatio - ratio) * p.ratioSlew;
            if (targetMix == 0 && mix < .0001f) age = hop = 0;
            else if (age == hop) startGrain(params, p);
            mix += ((hop == 0 ? 0 : targetMix) - mix) * p.mixSlew;
            previous = shifted;
            if (hop == 0) {
                shifted = input;
                return;
            }
            // The falling and rising halves of two Hann windows sum to one.
            float weight = .5f - .5f * NoutLayerTone.sin(.25f + .5f * age * inverseHop);
            float outgoing = read(outgoingLag, p.write, p.mask);
            float incoming = read(incomingLag, p.write, p.mask);
            shifted = outgoing + (incoming - outgoing) * weight;
            outgoingLag += 1 - outgoingRate;
            incomingLag += 1 - incomingRate;
            age++;
        }

        private void startGrain(Parameters params, NoutLayerPitch p) {
            // Keep the outgoing grain's rate through the overlap. A longer
            // second hop can only extend its lifetime by 25 percent.
            int nextHop = hop == 0 ? params.hop
                    : Math.max(hop - hop / 4, Math.min(hop + hop / 4, params.hop));
            float nextRate = ratio;
            int nominal = startLag(nextRate, nextHop, params);
            if (p.valid <= nominal + params.search + READER_MARGIN) {
                if (hop == 0) return;
                nextHop = hop;
                nextRate = incomingRate;
                nominal = startLag(nextRate, nextHop, params);
            }

            if (hop == 0) {
                outgoingLag = incomingLag = nominal;
                outgoingRate = incomingRate = nextRate;
                int head = p.voice / NoutLayerPatch.COUNT, slot = p.voice % NoutLayerPatch.COUNT;
                int plane = NoutLayerField.COUNT, extra = NoutLayerPatch.COUNT - plane;
                // Keep the launch phases of the original four slots.
                age = slot < plane ? (head * plane + slot) * nextHop / (NoutEngine.COUNT * plane)
                        : (head * extra + slot - plane) * nextHop / (NoutEngine.COUNT * extra);
            } else {
                outgoingLag = incomingLag;
                outgoingRate = incomingRate;
                incomingLag = align(nominal, params, nextRate, nextHop, p);
                incomingRate = nextRate;
                age = 0;
            }
            hop = nextHop;
            inverseHop = 1f / hop;
        }

        private static int startLag(float rate, int hop, Parameters p) {
            // Keep even the fastest read behind the live input over both hops.
            float travel = Math.max(0, rate - 1) * (2 * hop + hop / 4);
            return 2 * READER_MARGIN + p.search + p.preview + (int) Math.ceil(travel);
        }

        private float align(int nominal, Parameters params, float nextRate, int nextHop, NoutLayerPitch p) {
            int points = params.alignmentPoints, search = params.search, coarse = params.searchStep;
            float span = Math.min(nextHop * .5f, Math.min((outgoingLag - READER_MARGIN) / outgoingRate,
                    (nominal - search - READER_MARGIN) / nextRate));
            if (span < points) return nominal;
            float step = span / points, energy = 0;
            for (int i = 0; i < points; i++) {
                float offset = i * step;
                float sample = read(outgoingLag - outgoingRate * offset, p.write, p.mask);
                reference[i] = sample;
                offsets[i] = Math.round(nextRate * offset);
                energy += sample * sample;
            }
            if (energy < points) return nominal;

            float scale = 1 / energy;
            float penalty = .08f / search;
            int origin = p.write - nominal;
            int best = 0;
            float bestScore = similarity(origin, p.mask, points, scale);
            for (int offset = -search; offset <= search; offset += coarse) {
                float score = similarity(origin - offset, p.mask, points, scale) - penalty * Math.abs(offset);
                if (score > bestScore) {
                    bestScore = score;
                    best = offset;
                }
            }
            int first = Math.max(-search, best - coarse + 1);
            int last = Math.min(search, best + coarse - 1);
            for (int offset = first; offset <= last; offset++) {
                float score = similarity(origin - offset, p.mask, points, scale) - penalty * Math.abs(offset);
                if (score > bestScore) {
                    bestScore = score;
                    best = offset;
                }
            }
            if (Math.abs(best) == search) return nominal + best;
            float before = similarity(origin - best + 1, p.mask, points, scale);
            float center = similarity(origin - best, p.mask, points, scale);
            float after = similarity(origin - best - 1, p.mask, points, scale);
            float curve = before - 2 * center + after;
            float fraction = curve < -1e-6f ? .5f * (before - after) / curve : 0;
            return nominal + best + Math.max(-.5f, Math.min(.5f, fraction));
        }

        private float similarity(int frame, int mask, int points, float scale) {
            float correlation = 0, energy = 0;
            for (int i = 0; i < points; i++) {
                float sample = history[(frame + offsets[i]) & mask];
                correlation += sample * reference[i];
                energy += sample * sample;
            }
            // Signed squared correlation ranks candidates without a square root.
            return correlation * Math.abs(correlation) * scale / Math.max(1, energy);
        }

        float output(float input, float interpolation) {
            if (mix < .0001f) return input;
            float signal = previous + (shifted - previous) * interpolation;
            return input + (signal - input) * mix;
        }

        private float read(float lag, int write, int mask) {
            int whole = (int) lag;
            int frame = write - whole;
            float t = lag - whole;
            float a = history[(frame + 1) & mask], b = history[frame & mask];
            float c = history[(frame - 1) & mask], d = history[(frame - 2) & mask];
            return b + .5f * t * (c - a + t * (2 * a - 5 * b + 4 * c - d + t * (3 * (b - c) + d - a)));
        }
    }

    /** Shared per head. The input cutoff follows the active decimation rate. */
    static final class Input {
        private static final int FIR_RADIUS = 24, FIR_MASK = 63;
        private static final float[] HALF = coefficients(.19);
        private static final float[] QUARTER = coefficients(.09);
        private static final float[] SIXTH = decimationKernel();
        private final float[] first = new float[4], second = new float[4];
        private final float[] recentL = new float[FIR_MASK + 1], recentR = new float[FIR_MASK + 1];
        private int stride, position;
        int phase;
        float left, right;

        void tick(float inL, float inR, int interval) {
            if (stride != interval) {
                stride = interval;
                reset();
            }
            if (++phase == stride) phase = 0;
            if (stride == 6) {
                tickSixth(inL, inR);
                return;
            }
            float[] p = stride == 2 ? HALF : QUARTER;
            left = lowPass(second, 0, p[0], p[2], lowPass(first, 0, p[0], p[1], inL));
            right = lowPass(second, 2, p[0], p[2], lowPass(first, 2, p[0], p[1], inR));
        }

        void reset() {
            phase = stride - 1;
            Arrays.fill(first, 0);
            Arrays.fill(second, 0);
            position = 0;
            if (stride == 6) {
                Arrays.fill(recentL, 0);
                Arrays.fill(recentR, 0);
            }
        }

        private void tickSixth(float inL, float inR) {
            recentL[position] = inL;
            recentR[position] = inR;
            if (phase == 0) {
                // All corners use the same phase, so evaluate the anti-alias
                // FIR once per wet sample instead of at every native frame.
                int center = position - FIR_RADIUS;
                float l = recentL[center & FIR_MASK] * SIXTH[0];
                float r = recentR[center & FIR_MASK] * SIXTH[0];
                for (int i = 1; i <= FIR_RADIUS; i++) {
                    int before = (center - i) & FIR_MASK, after = (center + i) & FIR_MASK;
                    float weight = SIXTH[i];
                    l += (recentL[before] + recentL[after]) * weight;
                    r += (recentR[before] + recentR[after]) * weight;
                }
                left = l;
                right = r;
            }
            position = (position + 1) & FIR_MASK;
        }

        private static float[] decimationKernel() {
            float[] weights = new float[FIR_RADIUS + 1];
            double cutoff = .128, sum = cutoff;
            weights[0] = (float) cutoff;
            for (int i = 1; i <= FIR_RADIUS; i++) {
                double angle = Math.PI * i / FIR_RADIUS;
                double window = .42 + .5 * Math.cos(angle) + .08 * Math.cos(2 * angle);
                weights[i] = (float) (window * Math.sin(Math.PI * cutoff * i) / (Math.PI * i));
                sum += 2 * weights[i];
            }
            for (int i = 0; i < weights.length; i++) weights[i] /= (float) sum;
            return weights;
        }

        private static float[] coefficients(double cutoff) {
            float g = (float) Math.tan(Math.PI * cutoff);
            return new float[]{g, 1 / (1 + g * (g + INVERSE_Q_A)), 1 / (1 + g * (g + INVERSE_Q_B))};
        }

        private static float lowPass(float[] state, int index, float g, float response, float input) {
            float v = response * (state[index] + g * (input - state[index + 1]));
            float low = state[index + 1] + g * v;
            state[index] = 2 * v - state[index];
            state[index + 1] = 2 * low - state[index + 1];
            return low;
        }
    }
}
