package com.s3g.nout;

/*
 * Pulse scheduling and window shapes adapted from s3g Thru.
 * Copyright (c) 2026, Shawn Greenlee. BSD-3-Clause, see licenses/thru-pulsar.txt.
 */
final class NoutPulsar {
    static final int SLIDER_STEPS = 1000;
    static final double MAX_OVERLAP = 2.9;
    static final String[] WINDOWS = {"Hann", "Bell", "Tapered", "Percussive", "Reverse"};
    static final String[] BURSTS = {"Continuous", "2:1", "3:1", "4:1", "1:1", "2:2", "3:3", "4:4", "8:8"};
    private static final int[] ON = {1, 2, 3, 4, 1, 2, 3, 4, 8};
    private static final int[] PERIOD = {1, 3, 4, 5, 2, 4, 6, 8, 16};
    private static final int TABLE = 256;
    private static final double ROOT_HZ = 261.625565;
    private static final int DEFAULT_RATE = position(ROOT_HZ, .1, 2000);
    private static final int DEFAULT_FORM = position(500, 1, 2000);
    private static final int DEFAULT_SIZE = position(4, .5, 1000);
    private static final float[][] WINDOW = new float[WINDOWS.length][TABLE + 1];
    private static final float[][] WINDOW_AREA = new float[WINDOWS.length][2];
    private static final float[][] WINDOW_ENERGY = new float[WINDOWS.length][2];
    private static final float OUTPUT_PAD = .8f;

    static {
        float peak = 0;
        for (int i = 1; i < TABLE; i++) {
            float t = i / (float) TABLE, end = 1 - t;
            WINDOW[0][i] = (float) (.5 - .5 * Math.cos(2 * Math.PI * t));
            WINDOW[1][i] = 16 * t * t * end * end;
            WINDOW[2][i] = smooth(Math.min(t, end) * 4);
            WINDOW[3][i] = smooth(t / .12f) * smooth(end / .12f) * (float) Math.exp(-6 * t);
            peak = Math.max(peak, WINDOW[3][i]);
        }
        for (int i = 1; i < TABLE; i++) WINDOW[3][i] /= peak;
        for (int i = 1; i < TABLE; i++) WINDOW[4][i] = WINDOW[3][TABLE - i];
        for (int shape = 0; shape < WINDOW.length; shape++) {
            for (int i = 0; i < TABLE; i++) {
                int half = i / (TABLE / 2);
                float value = envelope((i + .5f) / TABLE, shape, .5f);
                WINDOW_AREA[shape][half] += value / (TABLE / 2);
                WINDOW_ENERGY[shape][half] += value * value / (TABLE / 2);
            }
        }
    }

    static final class Controls {
        int rate = DEFAULT_RATE, form = DEFAULT_FORM, size = DEFAULT_SIZE;
        int window, skew = 50, omit, burst, jitter, spray, reverse;
        boolean hold;

        Controls() { }

        Controls(Controls other) {
            rate = other.rate;
            form = other.form;
            size = other.size;
            window = other.window;
            skew = other.skew;
            omit = other.omit;
            burst = other.burst;
            jitter = other.jitter;
            spray = other.spray;
            reverse = other.reverse;
            hold = other.hold;
        }
    }

    private static int position(double value, double low, double high) {
        return (int) Math.round(SLIDER_STEPS * Math.log(value / low) / Math.log(high / low));
    }

    static double rate(int step) { return step == DEFAULT_RATE ? ROOT_HZ : scaled(step, .1, 2000); }
    static double form(int step) { return step == DEFAULT_FORM ? 500 : scaled(step, 1, 2000); }
    static double size(int step) { return step == DEFAULT_SIZE ? 4 : scaled(step, .5, 1000); }

    private static double scaled(int step, double low, double high) {
        return low * Math.pow(high / low, step / (double) SLIDER_STEPS);
    }

    private static double duration(double requested, double longestPulse) {
        return Math.max(16, Math.min(requested, longestPulse));
    }

    static double estimatedMs(Controls settings, int outputRate) {
        return duration(outputRate / form(settings.form),
                MAX_OVERLAP * outputRate * (1 - settings.jitter * .0045) / rate(settings.rate)) * 1000 / outputRate;
    }

    private static float smooth(float value) {
        float t = Math.min(1, value);
        return t * t * (3 - 2 * t);
    }

    static float envelope(float phase, int shape, float peak) {
        if (phase <= 0 || phase >= 1) return 0;
        float at = phase < peak ? .5f * phase / peak : .5f + .5f * (phase - peak) / (1 - peak);
        float index = at * TABLE;
        int i = Math.min(TABLE - 1, (int) index);
        float[] table = WINDOW[shape];
        return table[i] + (table[i + 1] - table[i]) * (index - i);
    }

    private static final class Tap {
        NoutWave.Sample sample;
        int ring;
        double low, span, high, filterWidth;
        float weight, filterMix;

        void set(NoutWave.Sample source, int layer, double phase, double sizeMs, double inverse, float gain) {
            sample = gain > 0 ? source : null;
            ring = layer;
            span = Math.min(source.frames - 1, source.rate * sizeMs * .001);
            low = Math.min(source.frames - 1 - span, phase * (source.frames - 1));
            high = low + span;
            weight = gain;
            double increment = span * inverse;
            filterMix = increment <= 1.05 ? 0 : (float) Math.min(1, (increment - 1) * 2);
            filterWidth = Math.min(64, increment);
        }

        float from() { return (float) (low / (sample.frames - 1)); }
        float to() { return (float) (high / (sample.frames - 1)); }
    }

    private static final class Pulse {
        final Tap inner = new Tap(), outer = new Tap();
        double age, duration, inverse;
        float peak;
        int shape;
        boolean reverse;

        boolean active() { return age < duration; }

        void clear() {
            duration = 0;
            inner.sample = outer.sample = null;
        }
    }

    static final class Reader {
        private final Pulse[] pulses;
        private final int seed;
        private int sampleRate, random, lastRing;
        private long event;
        private double clock, frequency, form, size, targetFrequency, targetForm, targetSize;
        private float smoothing, pole, overlapGain;
        private float lastFrom, lastTo, lastMs, inL, inR, outL, outR;
        private boolean limited;
        float left, right;

        Reader(int seed) { this(seed, 4); }

        Reader(int seed, int voices) {
            this.seed = seed;
            pulses = new Pulse[Math.max(4, voices)];
            for (int i = 0; i < pulses.length; i++) pulses[i] = new Pulse();
        }

        void prepare(int sampleRate) {
            this.sampleRate = sampleRate;
            smoothing = (float) -Math.expm1(-1.0 / (.025 * sampleRate));
            pole = (float) Math.exp(-2 * Math.PI * 8 / sampleRate);
            reset();
        }

        void reset() {
            for (Pulse pulse : pulses) pulse.clear();
            clock = event = 0;
            random = seed;
            frequency = 0;
            overlapGain = 1;
            lastFrom = lastTo = lastMs = 0;
            inL = inR = outL = outR = left = right = 0;
            limited = false;
        }

        void set(Controls config) {
            targetFrequency = rate(config.rate);
            targetForm = form(config.form);
            targetSize = size(config.size);
        }

        float makeupGain(Controls config, double maximumOverlap) {
            double period = sampleRate / targetFrequency;
            double maximum = maximumOverlap * (1 - config.jitter * .0045) * period;
            double duty = duration(sampleRate / targetForm, maximum) / period;
            float peak = .1f + .008f * config.skew;
            float[] area = WINDOW_AREA[config.window], energy = WINDOW_ENERGY[config.window];
            double mean = peak * area[0] + (1 - peak) * area[1];
            double meanSquare = peak * energy[0] + (1 - peak) * energy[1];
            // Model the pulse train's duty and overlap pad, leaving Burst and Omit gaps intact.
            double rms = OUTPUT_PAD * Math.sqrt(duty * meanSquare) / Math.max(1, duty * mean);
            return (float) Math.max(1, Math.min(2.5118864, .9 / rms));
        }

        void tick(NoutWave.Sample[] samples, double[] phase, float radius, float[] fade, Controls config,
                  float[] sourceGain, float[] sourceStep, int frame, double maximumOverlap, boolean emit) {
            if (frequency == 0) {
                frequency = targetFrequency;
                form = targetForm;
                size = targetSize;
            }
            frequency += (targetFrequency - frequency) * smoothing;
            form += (targetForm - form) * smoothing;
            size += (targetSize - size) * smoothing;
            double step = frequency / sampleRate;
            if (emit) {
                if (clock <= 0) {
                    double jitter = config.jitter * .0045;
                    launch(samples, phase, radius, fade, config, -clock / step, maximumOverlap * (1 - jitter) / step);
                    clock += 1 + (jitter > 0 ? jitter * (2 * random() - 1) : 0);
                }
                clock -= step;
            }

            left = right = 0;
            float envelopes = 0;
            for (Pulse pulse : pulses) {
                if (!pulse.active()) continue;
                double fraction = pulse.age * pulse.inverse;
                float gain = envelope((float) fraction, pulse.shape, pulse.peak);
                envelopes += gain;
                double position = pulse.reverse ? 1 - fraction : fraction;
                if (gain > 0) {
                    read(pulse.inner, position, gain, sourceGain, sourceStep, frame);
                    if (pulse.outer.sample != null) {
                        read(pulse.outer, position, gain, sourceGain, sourceStep, frame);
                    }
                }
                if (++pulse.age >= pulse.duration) pulse.clear();
            }
            overlapGain += (1 / Math.max(1f, envelopes) - overlapGain) * smoothing;
            float dryL = left * overlapGain * OUTPUT_PAD, dryR = right * overlapGain * OUTPUT_PAD;
            outL = dc(dryL - inL + pole * outL);
            outR = dc(dryR - inR + pole * outR);
            inL = dryL;
            inR = dryR;
            left = outL;
            right = outR;
        }

        private static float dc(float value) { return Math.abs(value) < 1e-6f ? 0 : value; }

        private void launch(NoutWave.Sample[] samples, double[] phase, float radius, float[] fade, Controls config,
                            double age, double longestPulse) {
            long ordinal = event++;
            if (ordinal % PERIOD[config.burst] >= ON[config.burst]
                    || (config.omit > 0 && random() < config.omit * .01f)) return;
            Pulse pulse = null;
            for (Pulse candidate : pulses) {
                if (!candidate.active()) {
                    pulse = candidate;
                    break;
                }
            }
            if (pulse == null) {
                limited = true;
                return;
            }

            double duration = sampleRate / form;
            pulse.duration = duration(duration, longestPulse);
            pulse.inverse = 1 / pulse.duration;
            pulse.age = age;
            pulse.peak = .1f + .008f * config.skew;
            pulse.shape = config.window;
            pulse.reverse = config.reverse > 0 && random() < config.reverse * .01f;
            double offset = config.spray == 0 ? 0 : (2 * random() - 1) * config.spray * .005;
            int inner = (int) radius, outer = Math.min(NoutEngine.COUNT - 1, inner + 1);
            int index = (int) ((radius - inner) * (fade.length - 1));
            pulse.inner.set(samples[inner], inner, bound(phase[inner] + offset), size, pulse.inverse, fade[fade.length - 1 - index]);
            pulse.outer.set(samples[outer], outer, bound(phase[outer] + offset), size, pulse.inverse, fade[index]);
            Tap marker = index * 2 <= fade.length - 1 ? pulse.inner : pulse.outer;
            lastRing = marker.ring;
            lastFrom = marker.from();
            lastTo = marker.to();
            lastMs = (float) (pulse.duration * 1000 / sampleRate);
            limited = Math.abs(pulse.duration - duration) > .01;
        }

        private void read(Tap tap, double phase, float envelope, float[] gain, float[] step, int frame) {
            NoutWave.Sample sample = tap.sample;
            double position = tap.low + phase * tap.span;
            float mix = tap.weight * envelope * (gain[tap.ring] + step[tap.ring] * frame);
            float filtered = tap.filterMix;
            if (filtered == 0) {
                addSample(sample, position, mix);
                return;
            }
            // Average a bounded neighborhood when a short pulse reads the source faster than 1×.
            if (filtered < 1) addSample(sample, position, mix * (1 - filtered));
            double spread = tap.filterWidth;
            for (int tapIndex = 0; tapIndex < 4; tapIndex++) {
                double at = Math.max(tap.low, Math.min(tap.high, position + spread * (tapIndex * .5 - .75)));
                addSample(sample, at, mix * filtered * .25f);
            }
        }

        private void addSample(NoutWave.Sample audio, double position, float weight) {
            int frame = Math.min(audio.frames - 1, (int) position);
            int first = frame * audio.channels;
            int next = frame + 1 < audio.frames ? first + audio.channels : first;
            float fraction = (float) (position - frame);
            short[] pcm = audio.pcm;
            float l = pcm[first] + (pcm[next] - pcm[first]) * fraction;
            float r = audio.channels == 1 ? l : pcm[first + 1] + (pcm[next + 1] - pcm[first + 1]) * fraction;
            left += l * weight;
            right += r * weight;
        }

        private float random() {
            random ^= random << 13;
            random ^= random >>> 17;
            random ^= random << 5;
            return (random & 0xffffff) / 16777216f;
        }

        private static double bound(double value) { return Math.max(0, Math.min(1, value)); }

        long visual() {
            if (lastMs == 0) return 0;
            int active = 0;
            for (Pulse pulse : pulses) if (pulse.active()) active++;
            return NoutHeadVisual.pulsar(lastRing, lastFrom, lastTo, lastMs, active, limited);
        }
    }
}
