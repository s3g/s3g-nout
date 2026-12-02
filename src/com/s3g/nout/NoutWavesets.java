package com.s3g.nout;

import java.util.Arrays;

/** Rising-crossing groups adapted from Thru. Maps are shared; playback state belongs to each head and ring. */
final class NoutWavesets {
    static final String[] ADVANCE = {"Stretch", "Preserve", "Hold"};
    static final String[] ORDER = {"Forward", "Reverse", "Pendulum", "Shuffle"};
    static final String[] PROCESS = {"Repeat", "Omit", "Replace", "Envelope", "Multiply", "Interpolate",
            "Fractal", "Harmonic", "Group reverse", "Cycle reverse"};
    static final String[] DETAIL = {"Raw", "8 kHz", "4 kHz", "1 kHz", "250 Hz"};
    private static final int[] CUTOFF = {0, 8000, 4000, 1000, 250};
    private static final int MAX_CROSSINGS = 180_000;

    static Map[] analyze(NoutWave.Sample audio) {
        int channels = audio.channels;
        int reference = 0;
        if (channels == 2) {
            long left = 0, right = 0;
            for (int i = 0; i < audio.pcm.length; i += 2) {
                left += (long) audio.pcm[i] * audio.pcm[i];
                right += (long) audio.pcm[i + 1] * audio.pcm[i + 1];
            }
            if (left < right * 1.0e-8) reference = 1;
        }
        Map[] maps = new Map[CUTOFF.length];
        // Keep the prepared bank bounded even for a full minute of wideband material.
        int minimum = Math.max(4, (audio.frames + MAX_CROSSINGS - 1) / MAX_CROSSINGS);
        int capacity = (audio.frames - 1) / minimum + 1;
        float[] positions = new float[capacity];
        short[] peaks = new short[capacity];
        for (int detail = 0; detail < maps.length; detail++) {
            double alpha = detail == 0 ? 1 : -Math.expm1(-2 * Math.PI * CUTOFF[detail] / audio.rate);
            double filter = audio.pcm[reference];
            int count = 0, peak = 0, last = -minimum;
            for (int frame = 1; frame < audio.frames; frame++) {
                int sample = audio.pcm[frame * channels + reference];
                peak = Math.max(peak, Math.abs(sample));
                double previous = filter;
                filter += alpha * (sample - filter);
                if (previous > 0 || filter <= 0 || frame - last < minimum) continue;
                if (count > 0) peaks[count - 1] = (short) Math.min(peak, Short.MAX_VALUE);
                positions[count++] = (float) (frame - 1 - previous / (filter - previous));
                last = frame;
                peak = Math.abs(sample);
            }
            maps[detail] = new Map(Arrays.copyOf(positions, count), Arrays.copyOf(peaks, Math.max(0, count - 1)));
        }
        return maps;
    }

    static final class Map {
        final float[] crossing;
        final short[] peak;
        final int cycles;

        Map(float[] crossing, short[] peak) {
            this.crossing = crossing;
            this.peak = peak;
            cycles = peak.length;
        }

        int find(double frame) {
            int low = 0, high = cycles;
            while (low < high) {
                int mid = (low + high + 1) >>> 1;
                if (crossing[mid] <= frame) low = mid;
                else high = mid - 1;
            }
            return Math.min(low, cycles - 1);
        }
    }

    private static float sample(NoutWave.Sample audio, double position, int channel) {
        int index = (int) position;
        int first = index * audio.channels + channel;
        int next = index + 1 < audio.frames ? first + audio.channels : first;
        return audio.pcm[first] + (audio.pcm[next] - audio.pcm[first]) * (float) (position - index);
    }

    private static final class Segment {
        double start, length, inverseLength;
        float l0, l1, r0, r1, left, right;

        void set(NoutWave.Sample audio, double from, double to) {
            start = from;
            length = Math.max(.25, to - from);
            inverseLength = 1 / length;
            l0 = sample(audio, from, 0);
            l1 = sample(audio, to, 0);
            r0 = sample(audio, from, audio.channels - 1);
            r1 = sample(audio, to, audio.channels - 1);
        }

        void read(NoutWave.Sample audio, double phase) {
            double position = start + length * phase;
            float t = (float) phase;
            int frame = (int) position;
            int first = frame * audio.channels;
            int next = frame + 1 < audio.frames ? first + audio.channels : first;
            float fraction = (float) (position - frame);
            short[] pcm = audio.pcm;
            left = pcm[first] + (pcm[next] - pcm[first]) * fraction - (l0 + (l1 - l0) * t);
            right = audio.channels == 1 ? left
                    : pcm[first + 1] + (pcm[next + 1] - pcm[first + 1]) * fraction - (r0 + (r1 - r0) * t);
        }
    }

    static final class Reader {
        private final Segment original = new Segment(), alternate = new Segment();
        private final int[] permutation = new int[32], copyFactors = new int[3];
        private final float[] copyWeights = new float[3];
        private Map map;
        private NoutWave.Sample audio;
        private NoutPlayback.Settings active;
        private int base, group, index, repeat, strongest, current, sequence, direction, rng;
        private double elapsed, position, phaseScale;
        private float depthSlew, fadeStep, copyGain;
        private int outputRate, copies, copyRefresh;
        private boolean seek = true, omit;
        private float depth, lastLeft, lastRight, correctionLeft, correctionRight;
        private int fade, fadeLength;
        float left, right;

        Reader(int seed) { rng = seed; }

        void cue() { seek = true; }

        double position() { return position; }

        long visual(int ring) {
            if (seek || map == null || map.cycles == 0) return 0;
            int first = direction > 0 ? base : cycle(group - 1);
            return NoutHeadVisual.wave(first, current, group, repeat + 1, active.waveRepeats, active.waveDetail, ring);
        }

        void tick(NoutWave.Sample sample, NoutPlayback.Settings settings, double phase, double step, int renderRate) {
            int sign = step < 0 ? -1 : 1;
            double increment = Math.abs(step);
            if (outputRate != renderRate) {
                outputRate = renderRate;
                depthSlew = 95f / renderRate;
                fadeLength = Math.max(1, renderRate / 250);
                fadeStep = 1f / fadeLength;
            }
            if (seek || audio != sample || sign != direction) {
                audio = sample;
                phaseScale = 1.0 / sample.frames;
                direction = sign;
                start(settings, phase * sample.frames);
                elapsed = 0;
                fade = fadeLength;
                correctionLeft = lastLeft;
                correctionRight = lastRight;
                seek = false;
            }
            double t = elapsed * original.inverseLength;
            position = (original.start + elapsed) * phaseScale;
            original.read(audio, t);
            float dryLeft = original.left, dryRight = original.right;
            left = dryLeft;
            right = dryRight;
            depth += (settings.waveDepth * .01f - depth) * depthSlew;
            if (depth > .0001f && active.waveProcess != 0) {
                process(t, increment);
                left = dryLeft + (left - dryLeft) * depth;
                right = dryRight + (right - dryRight) * depth;
            }
            if (fade > 0) {
                float weight = 1f - fade-- * fadeStep;
                left = correctionLeft + (left - correctionLeft) * weight;
                right = correctionRight + (right - correctionRight) * weight;
            }
            lastLeft = left;
            lastRight = right;
            elapsed += increment;
            while (elapsed >= original.length) {
                elapsed -= original.length;
                next(settings);
            }
        }

        private void start(NoutPlayback.Settings settings, double frame) {
            active = settings;
            copyRefresh = 0;
            map = audio.wavesets == null ? null : audio.wavesets[settings.waveDetail];
            if (map == null || map.cycles == 0) {
                index = repeat = 0;
                omit = false;
                double length = Math.min(audio.rate * .02, audio.frames - 1);
                original.set(audio, Math.min(frame, audio.frames - 1 - length),
                        Math.min(frame, audio.frames - 1 - length) + length);
                alternate.set(audio, original.start, original.start + original.length);
                return;
            }
            base = map.find(frame);
            group = Math.min(map.cycles, 1 << settings.waveGroup);
            index = repeat = sequence = 0;
            selectOrder();
            segment();
        }

        private void next(NoutPlayback.Settings settings) {
            if (active != settings) {
                if (structuralChange(settings)) {
                    double nextFrame = Math.min(audio.frames - 1, original.start + original.length);
                    start(settings, nextFrame);
                    return;
                }
                active = settings;
            }
            if (map == null || map.cycles == 0) return;
            if (++index == group) {
                index = 0;
                if (++repeat == active.waveRepeats) {
                    repeat = 0;
                    if (active.waveAdvance != 2) {
                        int stride = group * active.waveStride;
                        if (active.waveAdvance == 1) stride *= active.waveRepeats;
                        base = wrap(base + direction * stride, map.cycles);
                        sequence++;
                        selectOrder();
                    }
                }
            }
            segment();
        }

        private boolean structuralChange(NoutPlayback.Settings next) {
            return active.waveDetail != next.waveDetail || active.waveGroup != next.waveGroup
                    || active.waveRepeats != next.waveRepeats || active.waveStride != next.waveStride
                    || active.waveAdvance != next.waveAdvance || active.waveOrder != next.waveOrder
                    || active.waveProcess != next.waveProcess;
        }

        private void selectOrder() {
            strongest = base;
            for (int ordinal = 0; ordinal < group; ordinal++) {
                permutation[ordinal] = ordinal;
                int cycle = cycle(ordinal);
                if (map.peak[cycle] > map.peak[strongest]) strongest = cycle;
            }
            if (active.waveOrder == 3) {
                for (int i = group - 1; i > 0; i--) {
                    int j = (int) (random() * (i + 1));
                    int swap = permutation[i];
                    permutation[i] = permutation[j];
                    permutation[j] = swap;
                }
            }
        }

        private void segment() {
            boolean reverse = active.waveOrder == 1 || (active.waveOrder == 2 && (sequence & 1) != 0);
            int ordinal = reverse ? group - 1 - index : index;
            current = cycle(permutation[ordinal]);
            setCycle(original, current);
            copyRefresh = 0;
            switch (active.waveProcess) {
                case 1: omit = random() < depth; break;
                case 2: setCycle(alternate, strongest); break;
                case 5: setCycle(alternate, wrap(current + direction, map.cycles)); break;
                case 8: setCycle(alternate, cycle(permutation[group - 1 - ordinal])); break;
                default: break;
            }
        }

        private int cycle(int ordinal) { return wrap(base + direction * ordinal, map.cycles); }

        private void setCycle(Segment segment, int cycle) {
            segment.set(audio, map.crossing[cycle], map.crossing[cycle + 1]);
        }

        private void process(double t, double increment) {
            switch (active.waveProcess) {
                case 1:
                    if (omit) left = right = 0;
                    break;
                case 2:
                    alternate.read(audio, t);
                    left = alternate.left;
                    right = alternate.right;
                    break;
                case 3:
                    float envelope = (float) (4 * t * (1 - t));
                    left *= envelope;
                    right *= envelope;
                    break;
                case 4:
                    double folds = Math.min(1 + 3 * depth, original.length / Math.max(.01, increment * 4));
                    int lower = Math.max(1, (int) folds);
                    float fraction = Math.max(0, (float) (folds - lower));
                    original.read(audio, wrap(t * lower));
                    left = original.left;
                    right = original.right;
                    if (fraction > 0) {
                        original.read(audio, wrap(t * (lower + 1)));
                        left += (original.left - left) * fraction;
                        right += (original.right - right) * fraction;
                    }
                    break;
                case 5:
                    alternate.read(audio, t);
                    float progress = (repeat + 1f) / active.waveRepeats;
                    left += (alternate.left - left) * progress;
                    right += (alternate.right - right) * progress;
                    break;
                case 6:
                case 7:
                    if (copyRefresh-- <= 0) prepareCopies(increment);
                    for (int copy = 0; copy < copies; copy++) {
                        original.read(audio, wrap(t * copyFactors[copy]));
                        left += original.left * copyWeights[copy];
                        right += original.right * copyWeights[copy];
                    }
                    left *= copyGain;
                    right *= copyGain;
                    break;
                case 8:
                case 9:
                    Segment backwards = active.waveProcess == 8 ? alternate : original;
                    backwards.read(audio, 1 - t);
                    left = backwards.left;
                    right = backwards.right;
                    break;
                default: break;
            }
        }

        private void prepareCopies(double increment) {
            // Update the copy mix at short control intervals and at each new cycle.
            copyRefresh = 24;
            copies = 0;
            float total = 1;
            float limit = (float) (original.length / Math.max(.0001, increment * 4));
            for (int copy = 1; copy <= 3; copy++) {
                int factor = active.waveProcess == 6 ? 1 << copy : copy + 1;
                if (limit <= factor || 3 * depth <= copy - 1) break;
                float inverse = 1f / factor;
                float weight = Math.min(1, 3 * depth - copy + 1)
                        * Math.min(1, limit * inverse - 1) * inverse;
                copyFactors[copies] = factor;
                copyWeights[copies++] = weight;
                total += weight;
            }
            copyGain = 1f / total;
        }

        private float random() {
            rng = rng * 1664525 + 1013904223;
            return (rng >>> 8) / 16777216f;
        }
    }

    private static int wrap(int value, int modulus) {
        if (value >= 0 && value < modulus) return value;
        int remainder = value % modulus;
        return remainder < 0 ? remainder + modulus : remainder;
    }

    private static double wrap(double value) { return value - (int) value; }
}
