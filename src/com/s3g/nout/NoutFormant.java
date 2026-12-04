package com.s3g.nout;

import java.util.Arrays;

/** Stereo pitch-synchronous overlap-add adapted from Thru (assets/thru-formant.txt). */
final class NoutFormant {
    private static final int TABLE_SIZE = 512;
    private static final float[] HANN = new float[TABLE_SIZE + 1];
    static {
        for (int i = 0; i < HANN.length; i++) HANN[i] = (float) (.5 - .5 * Math.cos(2 * Math.PI * i / TABLE_SIZE));
    }

    static final class Bank {
        final float[] periods, confidence, marks;
        private final double hopScale;

        Bank(float[] periods, float[] confidence, float[] marks, int hop) {
            this.periods = periods;
            this.confidence = confidence;
            this.marks = marks;
            hopScale = 1.0 / hop;
        }

        float period(double position) { return at(periods, position * hopScale); }
        float confidence(double position) { return at(confidence, position * hopScale); }

        double mark(double position, float period) {
            if (marks.length == 0) return position;
            int index = Arrays.binarySearch(marks, (float) position);
            if (index >= 0) return marks[index];
            int right = -index - 1;
            int left = Math.max(0, right - 1);
            double best = marks[Math.min(right, marks.length - 1)];
            if (Math.abs(marks[left] - position) < Math.abs(best - position)) best = marks[left];
            return Math.abs(best - position) <= period * 1.5 ? best : position;
        }

        private static float at(float[] values, double position) {
            int first = (int) position;
            if (first + 1 >= values.length) return values[values.length - 1];
            return values[first] + (values[first + 1] - values[first]) * (float) (position - first);
        }
    }

    /** Runs on the file worker. A downsampled pitch track bounds analysis for long WAVs. */
    static Bank analyze(NoutWave.Sample audio) {
        int channel = reference(audio);
        int stride = Math.max(1, Math.round(audio.rate / 4000f));
        float analysisRate = audio.rate / (float) stride;
        float[] mono = new float[(audio.frames + stride - 1) / stride];
        for (int i = 0; i < mono.length; i++) {
            int from = i * stride, to = Math.min(audio.frames, from + stride);
            int sum = 0;
            for (int p = from; p < to; p++) sum += audio.pcm[p * audio.channels + channel];
            mono[i] = sum / (float) (to - from);
        }
        int hop = Math.max(1, audio.rate / 50);
        int count = (audio.frames + hop - 1) / hop + 1;
        float[] periods = new float[count], confidence = new float[count];
        Arrays.fill(periods, audio.rate / 150f);
        int minLag = Math.max(2, (int) (analysisRate / 1000));
        int maxLag = (int) Math.ceil(analysisRate / 55);
        int window = 2 * maxLag;
        float[] x = new float[3 * maxLag];
        float[] difference = new float[maxLag + 1];
        for (int point = 0; point < count; point++) {
            int start = point * hop / stride - maxLag * 3 / 2;
            float energy = 0;
            for (int j = 0; j < x.length; j++) {
                int at = start + j;
                float value = at >= 0 && at < mono.length ? mono[at] : 0;
                x[j] = value;
                energy += value * value;
            }
            if (energy < window * 400f) continue;
            float cumulative = 0;
            for (int lag = 1; lag <= maxLag; lag++) {
                float sum = 0;
                for (int j = 0; j < window; j++) {
                    float delta = x[j] - x[j + lag];
                    sum += delta * delta;
                }
                cumulative += sum;
                difference[lag] = cumulative > 0 ? sum * lag / cumulative : 1;
            }
            int best = minLag;
            for (int lag = minLag; lag <= maxLag; lag++) {
                if (difference[lag] < difference[best]) best = lag;
                if (difference[lag] >= .18f) continue;
                while (lag < maxLag && difference[lag + 1] < difference[lag]) lag++;
                best = lag;
                break;
            }
            if (difference[best] >= .35f) continue;
            float adjustment = 0;
            if (best > minLag && best < maxLag) {
                float a = difference[best - 1], b = difference[best], c = difference[best + 1];
                float slope = a - 2 * b + c;
                if (slope > 1e-6f) adjustment = Math.max(-.5f, Math.min(.5f, .5f * (a - c) / slope));
            }
            periods[point] = (best + adjustment) * stride;
            confidence[point] = 1f - difference[best];
        }
        Bank track = new Bank(periods, confidence, new float[0], hop);
        return new Bank(periods, confidence, markCycles(audio, track, channel, hop), hop);
    }

    private static int reference(NoutWave.Sample audio) {
        if (audio.channels == 1) return 0;
        long left = 0, right = 0;
        for (int i = 0; i < audio.pcm.length; i += 2) {
            left += (long) audio.pcm[i] * audio.pcm[i];
            right += (long) audio.pcm[i + 1] * audio.pcm[i + 1];
        }
        return right > left ? 1 : 0;
    }

    private static float[] markCycles(NoutWave.Sample audio, Bank track, int channel, int hop) {
        float[] marks = new float[256];
        int count = 0;
        for (double cursor = 0; cursor + 2 < audio.frames;) {
            if (track.confidence(cursor) < .65f) {
                cursor += hop;
                continue;
            }
            float period = track.period(cursor);
            double radius = count == 0 || cursor - marks[count - 1] > 2 * period ? period * .55 : period * .23;
            int low = Math.max(1, (int) (cursor - radius));
            int high = Math.min(audio.frames - 2, (int) (cursor + radius));
            int peak = low;
            for (int i = low + 1; i <= high; i++) {
                if (audio.pcm[i * audio.channels + channel] > audio.pcm[peak * audio.channels + channel]) peak = i;
            }
            int index = peak * audio.channels + channel;
            float a = audio.pcm[index - audio.channels], b = audio.pcm[index], c = audio.pcm[index + audio.channels];
            float slope = a - 2 * b + c;
            float mark = peak + (slope < 0 ? Math.max(-.5f, Math.min(.5f, .5f * (a - c) / slope)) : 0);
            if (count == 0 || mark > marks[count - 1] + .45f * period) {
                if (count == marks.length) marks = Arrays.copyOf(marks, count * 2);
                marks[count++] = mark;
            }
            cursor = Math.max(cursor + period * .5, mark + period);
        }
        return Arrays.copyOf(marks, count);
    }

    static final class Controls {
        float pitch = 1, shift = 1, tune, targetHz = 261.63f, rough, sub, slew;
        int rate;

        void set(NoutPlayback.Settings settings, int sampleRate) {
            rate = sampleRate;
            pitch = (float) Math.pow(2, settings.formantPitch / 12.0);
            shift = (float) Math.pow(2, settings.formantShift / 12.0);
            targetHz = (float) (440 * Math.pow(2, (settings.formantNote - 69 + settings.formantPitch) / 12.0));
            tune = settings.formantTune * .01f;
            rough = settings.formantRough * .01f;
            sub = settings.formantSub * .01f;
            slew = (float) -Math.expm1(-1000.0 / (sampleRate * settings.formantSmooth));
        }
    }

    private static final class Grain {
        double position, step;
        float window, windowStep;
        int remaining;
    }

    static final class Reader {
        // A neutral vowel overlaps about two windows. Cap the high-transpose
        // case at four readers so adjacent rings fit the tablet's audio budget.
        private final Grain[] grains;
        private NoutWave.Sample source;
        private float edge, inverseEdge;
        private double remaining, subPhase, subStep;
        private float period, pitch, shift, tune, frequency, rough, sub, jitter, interval = 1;
        private int rng;
        float left, right;
        int visual;

        Reader(int seed) { this(seed, 4); }

        Reader(int seed, int voices) {
            rng = seed;
            grains = new Grain[Math.max(4, voices)];
            for (int i = 0; i < grains.length; i++) grains[i] = new Grain();
        }

        void reset() {
            source = null;
            remaining = subPhase = subStep = 0;
            jitter = 0;
            visual = 0;
            for (Grain grain : grains) grain.remaining = 0;
        }

        void tick(NoutWave.Sample sample, double phase, Controls control) {
            if (source != sample) {
                reset();
                source = sample;
                Bank bank = sample.formants;
                period = bank == null ? sample.rate / 150f : bank.period(phase * (sample.frames - 1));
                edge = Math.min((sample.frames - 1) * .25f, sample.rate * .001f);
                inverseEdge = 1f / edge;
                pitch = control.pitch;
                shift = control.shift;
                tune = control.tune;
                frequency = control.targetHz;
                rough = control.rough;
                sub = control.sub;
            }
            if (pitch != control.pitch || shift != control.shift || tune != control.tune
                    || frequency != control.targetHz || rough != control.rough || sub != control.sub) {
                pitch = smooth(pitch, control.pitch, control.slew);
                shift = smooth(shift, control.shift, control.slew);
                tune = smooth(tune, control.tune, control.slew);
                frequency = smooth(frequency, control.targetHz, control.slew);
                rough = smooth(rough, control.rough, control.slew);
                sub = smooth(sub, control.sub, control.slew);
            }
            if (remaining <= 0) launch(sample, sample.formants, phase * (sample.frames - 1), control);
            remaining--;
            left = right = 0;
            float weight = 0;
            short[] pcm = sample.pcm;
            int channels = sample.channels;
            int end = sample.frames - 1;
            for (Grain grain : grains) {
                if (grain.remaining == 0) continue;
                float window = HANN[Math.min(TABLE_SIZE, (int) grain.window)];
                double at = grain.position;
                if (at > 0 && at < end) {
                    int frame = (int) at;
                    int a = frame * channels, b = a + channels;
                    float fraction = (float) (at - frame);
                    float scale = window;
                    if (at < edge) scale *= (float) at * inverseEdge;
                    else if (at > end - edge) scale *= (float) (end - at) * inverseEdge;
                    float l = pcm[a] + (pcm[b] - pcm[a]) * fraction;
                    left += l * scale;
                    right += (channels == 1 ? l : pcm[a + 1] + (pcm[b + 1] - pcm[a + 1]) * fraction) * scale;
                }
                weight += window;
                grain.position += grain.step;
                grain.window += grain.windowStep;
                grain.remaining--;
            }
            float emphasis = sub > .0001f ? 1 - sub * HANN[(int) (subPhase * TABLE_SIZE)] : 1;
            subPhase += subStep;
            if (subPhase >= 1) subPhase -= 1;
            float gain = emphasis / Math.max(1f, weight);
            left *= gain;
            right *= gain;
        }

        private void launch(NoutWave.Sample sample, Bank bank, double position, Controls control) {
            float actual = bank == null ? sample.rate / 150f : bank.period(position);
            float trust = bank == null ? 0 : Math.max(0, Math.min(1, (bank.confidence(position) - .6f) * 4));
            float voiced = trust * trust * (3 - 2 * trust);
            period += (actual - period) * Math.min(1, control.slew * interval);
            float free = sample.rate * pitch / period;
            float hz = Math.max(20f, Math.min(4800f, free + (frequency - free) * tune * voiced));
            interval = control.rate / hz;
            visual = NoutHeadVisual.formant(voiced > 0 ? sample.rate / actual : 0, hz, voiced);
            if (rough > .0001f) {
                rng = rng * 1664525 + 1013904223;
                float target = (rng >>> 8) / 8388608f - 1;
                jitter += (target - jitter) * .55f;
            }
            double clock = interval * (1 + .27f * rough * jitter);
            remaining += clock;
            subStep = .5 / clock;
            for (Grain grain : grains) {
                if (grain.remaining != 0) continue;
                float ratio = pitch + (shift - pitch) * voiced;
                float step = sample.rate / (float) control.rate * ratio;
                int duration = (int) Math.max(4, Math.min(1.75f * actual / step, interval * 3.25f));
                double mark = bank == null || voiced == 0 ? position : bank.mark(position, actual);
                double center = position + (mark - position) * voiced;
                grain.position = center - duration * .5 * step;
                grain.step = step;
                grain.window = 0;
                grain.windowStep = TABLE_SIZE / (float) duration;
                grain.remaining = duration;
                break;
            }
        }

        private static float smooth(float from, float to, float step) {
            float next = from + (to - from) * step;
            return Math.abs(to - from) < 1e-5f || next == from ? to : next;
        }
    }
}
