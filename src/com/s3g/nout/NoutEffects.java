package com.s3g.nout;

import java.util.Arrays;

/** Per-head color followed by shared stereo sends and a tape insert on the mix. */
final class NoutEffects {
    static final int ROOM = 0, PLATE = 1;

    static final class Settings {
        final int[] delay = new int[NoutEngine.COUNT], reverb = new int[NoutEngine.COUNT];
        final int[] tone = new int[NoutEngine.COUNT], drive = new int[NoutEngine.COUNT];
        int delayTime = 320, feedback = 42, pingPong = 100, delayReturn = 65;
        int algorithm = ROOM, decay = 18, predelay = 15, damping = 5200, reverbReturn = 60;
        int tapeMix, tapeAge = 35, tapeWow = 20;

        Settings() { }
        Settings(Settings from) {
            System.arraycopy(from.delay, 0, delay, 0, delay.length);
            System.arraycopy(from.reverb, 0, reverb, 0, reverb.length);
            System.arraycopy(from.tone, 0, tone, 0, tone.length);
            System.arraycopy(from.drive, 0, drive, 0, drive.length);
            delayTime = from.delayTime;
            feedback = from.feedback;
            pingPong = from.pingPong;
            delayReturn = from.delayReturn;
            algorithm = from.algorithm;
            decay = from.decay;
            predelay = from.predelay;
            damping = from.damping;
            reverbReturn = from.reverbReturn;
            tapeMix = from.tapeMix;
            tapeAge = from.tapeAge;
            tapeWow = from.tapeWow;
        }
    }

    private static final float MINIMUM = .0001f;
    private static final int BLOCK = NoutEngine.BLOCK, COUNT = NoutEngine.COUNT;
    private final float[] delayInput = new float[BLOCK * 2], reverbInput = new float[BLOCK * 2];
    private final float[] delayGain = new float[COUNT], reverbGain = new float[COUNT];
    private final float[] tone = new float[COUNT], drive = new float[COUNT];
    private final float[] lowL = new float[COUNT], lowR = new float[COUNT];
    private final StereoDelay delay = new StereoDelay();
    private final Reverb reverb = new Reverb();
    private final Tape tape = new Tape();
    private Settings settings = new Settings();
    private int sampleRate, delayTail, reverbTail, delayMemory, reverbMemory;
    private float slew, toneSlew, delayReturn, reverbReturn;
    private boolean haveDelay, haveReverb;
    volatile float delayPeak, reverbPeak;

    void prepare(int rate) {
        sampleRate = rate;
        slew = smoothing(rate, 9);
        toneSlew = cutoff(rate, 1100);
        delay.prepare(rate, 750);
        reverb.prepare(rate, settings.algorithm);
        tape.prepare(rate);
        delayTail = reverbTail = 0;
        delayPeak = reverbPeak = 0;
        delayReturn = settings.delayReturn * .01f;
        reverbReturn = settings.reverbReturn * .01f;
        for (int i = 0; i < COUNT; i++) {
            delayGain[i] = settings.delay[i] * .01f;
            reverbGain[i] = settings.reverb[i] * .01f;
            tone[i] = settings.tone[i] * .01f;
            drive[i] = settings.drive[i] * .01f;
            lowL[i] = lowR[i] = 0;
        }
        configure();
        delay.prime();
        reverb.prime();
    }

    void set(Settings values) {
        Settings prior = settings;
        settings = values;
        configure();
        if (delayTail > 0 && (prior.delayTime != values.delayTime || prior.feedback != values.feedback)) {
            delayTail = Math.max(delayTail, delayMemory);
        }
        if (reverbTail > 0 && (prior.decay != values.decay || prior.predelay != values.predelay)) {
            reverbTail = Math.max(reverbTail, reverbMemory);
        }
    }

    int processingWeight() {
        boolean echo = delayTail > 0, space = reverbTail > 0;
        for (int i = 0; i < COUNT; i++) {
            echo |= settings.delay[i] != 0;
            space |= settings.reverb[i] != 0;
        }
        return (echo ? 1 : 0) + (space ? 2 : 0) + (tape.enabled() ? 1 : 0);
    }

    private void configure() {
        delay.configure(settings.delayTime, settings.feedback * .01f, settings.pingPong * .01f);
        reverb.configure(settings.algorithm, settings.decay, settings.predelay, settings.damping);
        tape.configure(settings.tapeMix * .01f, settings.tapeAge * .01f, settings.tapeWow * .01f);
        double repeats = settings.feedback <= 0 ? 1 : 1 + Math.log(.001) / Math.log(settings.feedback * .01);
        delayMemory = Math.max(1, (int) Math.ceil(sampleRate * settings.delayTime * .001 * repeats / BLOCK));
        reverbMemory = Math.max(1, (int) Math.ceil(sampleRate
                * (settings.decay * .1 + settings.predelay * .001 + .2) / BLOCK));
    }

    void begin() {
        haveDelay = delayTail > 0;
        haveReverb = reverbTail > 0;
        for (int i = 0; i < COUNT; i++) {
            haveDelay |= settings.delay[i] > 0 || delayGain[i] > 0;
            haveReverb |= settings.reverb[i] > 0 || reverbGain[i] > 0;
        }
        if (haveDelay) Arrays.fill(delayInput, 0);
        if (haveReverb) Arrays.fill(reverbInput, 0);
    }

    boolean route(int index) {
        return settings.delay[index] != 0 || delayGain[index] != 0
                || settings.reverb[index] != 0 || reverbGain[index] != 0
                || settings.tone[index] != 0 || tone[index] != 0
                || settings.drive[index] != 0 || drive[index] != 0;
    }

    void route(int index, float[] source, float[] dry) {
        float d = delayGain[index], r = reverbGain[index], color = tone[index], sat = drive[index];
        float nextD = settings.delay[index] * .01f, nextR = settings.reverb[index] * .01f;
        float nextTone = settings.tone[index] * .01f, nextDrive = settings.drive[index] * .01f;
        boolean colorOn = color != 0 || sat != 0 || nextTone != 0 || nextDrive != 0;
        float lpL = lowL[index], lpR = lowR[index];
        float peakD = 0, peakR = 0;
        for (int i = 0; i < source.length; i += 2) {
            float left = source[i], right = source[i + 1];
            if (colorOn) {
                color = glide(color, nextTone, slew);
                sat = glide(sat, nextDrive, slew);
                lpL += (left - lpL) * toneSlew;
                lpR += (right - lpR) * toneSlew;
                if (color < 0) {
                    left += (left - lpL) * color * .88f;
                    right += (right - lpR) * color * .88f;
                } else {
                    left -= lpL * color * .76f;
                    right -= lpR * color * .76f;
                }
                if (sat > 0) {
                    left = saturation(left, sat);
                    right = saturation(right, sat);
                }
            }
            dry[i] += left;
            dry[i + 1] += right;
            if (d != 0 || nextD != 0) {
                d = glide(d, nextD, slew);
                delayInput[i] += left * d;
                delayInput[i + 1] += right * d;
                peakD = Math.max(peakD, Math.max(Math.abs(left), Math.abs(right)) * d);
            }
            if (r != 0 || nextR != 0) {
                r = glide(r, nextR, slew);
                reverbInput[i] += left * r;
                reverbInput[i + 1] += right * r;
                peakR = Math.max(peakR, Math.max(Math.abs(left), Math.abs(right)) * r);
            }
        }
        delayGain[index] = d;
        reverbGain[index] = r;
        tone[index] = color;
        drive[index] = sat;
        lowL[index] = colorOn && (color != 0 || sat != 0) ? lpL : 0;
        lowR[index] = colorOn && (color != 0 || sat != 0) ? lpR : 0;
        if (peakD > .5f) delayTail = Math.max(delayTail, delayMemory);
        if (peakR > .5f) reverbTail = Math.max(reverbTail, reverbMemory);
    }

    void mix(float[] output) {
        boolean taped = tape.enabled();
        if (!haveDelay && !haveReverb && !taped) {
            if (delayPeak != 0 || reverbPeak != 0) delayPeak = reverbPeak = 0;
            return;
        }
        float peakDelay = 0, peakReverb = 0;
        float nextDelay = settings.delayReturn * .01f, nextReverb = settings.reverbReturn * .01f;
        for (int i = 0; i < output.length; i += 2) {
            float left = output[i], right = output[i + 1];
            if (haveDelay) {
                delay.tick(delayInput[i], delayInput[i + 1]);
                delayReturn = glide(delayReturn, nextDelay, slew);
                float l = delay.left * delayReturn, r = delay.right * delayReturn;
                left += l;
                right += r;
                peakDelay = Math.max(peakDelay, Math.max(Math.abs(l), Math.abs(r)));
            }
            if (haveReverb) {
                reverb.tick(reverbInput[i], reverbInput[i + 1]);
                reverbReturn = glide(reverbReturn, nextReverb, slew);
                float l = reverb.left * reverbReturn, r = reverb.right * reverbReturn;
                left += l;
                right += r;
                peakReverb = Math.max(peakReverb, Math.max(Math.abs(l), Math.abs(r)));
            }
            if (taped) {
                tape.tick(left, right);
                left = tape.left;
                right = tape.right;
            }
            output[i] = left;
            output[i + 1] = right;
        }
        delayPeak = Math.max(peakDelay / 32768f, delayPeak * .93f);
        reverbPeak = Math.max(peakReverb / 32768f, reverbPeak * .93f);
        if (delayTail > 0 && --delayTail == 0) delay.quiet();
        if (reverbTail > 0 && --reverbTail == 0) reverb.quiet();
    }

    private static float smoothing(int rate, int milliseconds) {
        return (float) -Math.expm1(-1000.0 / (rate * milliseconds));
    }

    private static float cutoff(int rate, int frequency) {
        return (float) -Math.expm1(-2 * Math.PI * Math.min(frequency, rate * .44) / rate);
    }

    private static float glide(float from, float to, float step) {
        return Math.abs(to - from) < MINIMUM ? to : from + (to - from) * step;
    }

    private static float bound(float value) { return Math.max(-98_304f, Math.min(98_304f, value)); }

    private static float saturation(float value, float amount) {
        float boost = 1 + amount * 2.8f;
        return value * boost / (1 + Math.abs(value) * (boost * amount / 31_000f));
    }

    private static final class StereoDelay {
        private float[] buffer = new float[2];
        private int rate, frames, write, tap, oldTap, desired, fade, fadeFrames;
        private float fadeStep, feedback, cross, targetFeedback, targetCross, smooth;
        float left, right;

        void prepare(int sampleRate, int maxMilliseconds) {
            rate = sampleRate;
            int count = rate * maxMilliseconds / 1000 + 2;
            if (count != frames) buffer = new float[count * 2];
            frames = count;
            fadeFrames = Math.max(1, rate * 12 / 1000);
            fadeStep = 1f / fadeFrames;
            smooth = smoothing(rate, 9);
            quiet();
        }

        void configure(int milliseconds, float gain, float stereo) {
            desired = Math.min(frames - 1, rate * milliseconds / 1000);
            targetFeedback = gain;
            targetCross = stereo;
        }

        void prime() {
            oldTap = tap = desired;
            feedback = targetFeedback;
            cross = targetCross;
            fade = 0;
        }

        void quiet() {
            Arrays.fill(buffer, 0);
            write = 0;
            prime();
        }

        private int at(int gap) {
            int index = write - gap;
            return (index < 0 ? index + frames : index) * 2;
        }

        void tick(float inL, float inR) {
            if (fade == 0 && desired != tap) {
                oldTap = tap;
                tap = desired;
                fade = fadeFrames;
            }
            int index = at(tap);
            left = tap == 0 ? inL : buffer[index];
            right = tap == 0 ? inR : buffer[index + 1];
            if (fade > 0) {
                index = at(oldTap);
                float ratio = fade-- * fadeStep;
                left += ((oldTap == 0 ? inL : buffer[index]) - left) * ratio;
                right += ((oldTap == 0 ? inR : buffer[index + 1]) - right) * ratio;
            }
            feedback = glide(feedback, targetFeedback, smooth);
            cross = glide(cross, targetCross, smooth);
            buffer[2 * write] = bound(inL + (left + (right - left) * cross) * feedback);
            buffer[2 * write + 1] = bound(inR + (right + (left - right) * cross) * feedback);
            if (++write == frames) write = 0;
        }
    }

    /** A four-line room tank. Plate uses longer lines and stereo input diffusion. */
    private static final class Reverb {
        private static final int[] ROOM_TIME = {29, 37, 43, 53}, PLATE_TIME = {49, 61, 71, 89};
        private final StereoDelay pre = new StereoDelay();
        private final Line a = new Line(), b = new Line(), c = new Line(), d = new Line();
        private final Line ap1 = new Line(), ap2 = new Line(), ap3 = new Line(), ap4 = new Line();
        private int rate, algorithm, requested, decay, damping;
        private float damp, dampTarget, fade, fadeStep, dcL, dcR, dcStep;
        float left, right;

        void prepare(int sampleRate, int choice) {
            rate = sampleRate;
            for (Line line : new Line[]{a,b,c,d,ap1,ap2,ap3,ap4}) line.allocate(rate * 90 / 1000 + 2);
            pre.prepare(rate, 200);
            fadeStep = 100f / rate;
            dcStep = cutoff(rate, 20);
            algorithm = requested = choice;
            reset(choice);
        }

        void configure(int choice, int secondsTenths, int preMs, int frequency) {
            requested = choice;
            decay = secondsTenths;
            if (frequency != damping) {
                damping = frequency;
                dampTarget = cutoff(rate, damping);
            }
            pre.configure(preMs, 0, 0);
            setDecay();
        }

        void prime() { pre.prime(); fade = 1f; damp = dampTarget; }

        void quiet() { pre.quiet(); reset(requested); prime(); }

        private void reset(int choice) {
            algorithm = choice;
            int[] times = choice == PLATE ? PLATE_TIME : ROOM_TIME;
            a.reset(rate * times[0] / 1000);
            b.reset(rate * times[1] / 1000);
            c.reset(rate * times[2] / 1000);
            d.reset(rate * times[3] / 1000);
            ap1.reset(rate * 5 / 1000);
            ap2.reset(rate * 9 / 1000);
            ap3.reset(rate * 7 / 1000);
            ap4.reset(rate * 11 / 1000);
            dcL = dcR = 0;
            setDecay();
        }

        private void setDecay() {
            a.feedback(rate, decay);
            b.feedback(rate, decay);
            c.feedback(rate, decay);
            d.feedback(rate, decay);
        }

        void tick(float inL, float inR) {
            if (requested != algorithm) {
                fade = Math.max(0, fade - fadeStep);
                if (fade == 0) reset(requested);
            } else fade = Math.min(1, fade + fadeStep);
            dcL += (inL - dcL) * dcStep;
            dcR += (inR - dcR) * dcStep;
            pre.tick(inL - dcL, inR - dcR);
            float l = pre.left, r = pre.right;
            if (algorithm == PLATE) {
                l = ap2.diffuse(ap1.diffuse(l, .68f), .57f);
                r = ap4.diffuse(ap3.diffuse(r, .68f), .57f);
            }
            damp += (dampTarget - damp) * .003f;
            float p = a.low(damp), q = b.low(damp), s = c.low(damp), t = d.low(damp);
            float pq = p + q, st = s + t, pd = p - q, sd = s - t;
            a.write(bound(l * .46f + (pq + st) * a.feedback));
            b.write(bound(r * .46f + (pd + sd) * b.feedback));
            c.write(bound(r * .38f + (pq - st) * c.feedback));
            d.write(bound(-l * .38f + (pd - sd) * d.feedback));
            left = (p + s - t) * .43f * fade;
            right = (q + t - s) * .43f * fade;
        }

        private static final class Line {
            float[] buffer = new float[1];
            int position, length = 1;
            float low, feedback;

            void allocate(int frames) { if (buffer.length != frames) buffer = new float[frames]; }

            void reset(int frames) {
                length = Math.max(1, frames);
                position = 0;
                low = 0;
                Arrays.fill(buffer, 0);
            }

            void feedback(int rate, int decay) {
                if (rate != 0) feedback = .5f * (float) Math.pow(.001, length / (rate * Math.max(.2, decay * .1)));
            }

            float low(float coefficient) {
                low += (buffer[position] - low) * coefficient;
                return low;
            }

            void write(float signal) {
                buffer[position] = signal;
                if (++position == length) position = 0;
            }

            float diffuse(float signal, float gain) {
                float old = buffer[position];
                float next = signal + gain * old;
                write(next);
                return old - gain * next;
            }
        }
    }

    private static final class Tape {
        private static final int TABLE = 256;
        private static final float[] WAVE = new float[TABLE];
        static {
            for (int i = 0; i < TABLE; i++) WAVE[i] = (float) Math.sin(i * (2 * Math.PI / TABLE));
        }
        private float[] buffer = new float[2];
        private int frames, write;
        private float step, phase, span, lowL, lowR, smooth;
        private float mix, age, wow, targetMix, targetAge, targetWow;
        float left, right;

        void prepare(int rate) {
            frames = rate * 15 / 1000 + 2;
            if (buffer.length != frames * 2) buffer = new float[frames * 2];
            else Arrays.fill(buffer, 0);
            write = 0;
            lowL = lowR = phase = 0;
            step = TABLE * .43f / rate;
            span = rate * .0037f;
            smooth = smoothing(rate, 15);
            mix = targetMix;
            age = targetAge;
            wow = targetWow;
        }

        void configure(float wet, float wear, float drift) {
            targetMix = wet;
            targetAge = wear;
            targetWow = drift;
        }

        boolean enabled() { return mix != 0 || targetMix != 0; }

        void tick(float inL, float inR) {
            mix = glide(mix, targetMix, smooth);
            age = glide(age, targetAge, smooth);
            wow = glide(wow, targetWow, smooth);
            buffer[2 * write] = inL;
            buffer[2 * write + 1] = inR;
            float gap = wow * span * (1 + WAVE[(int) phase]);
            float at = write - gap;
            if (at < 0) at += frames;
            int first = Math.min(frames - 1, (int) at);
            int next = first + 1 == frames ? 0 : first + 1;
            float fraction = at - first;
            float l = buffer[first * 2] + (buffer[next * 2] - buffer[first * 2]) * fraction;
            float r = buffer[first * 2 + 1] + (buffer[next * 2 + 1] - buffer[first * 2 + 1]) * fraction;
            if (++write == frames) write = 0;
            phase += step;
            if (phase >= TABLE) phase -= TABLE;
            float filter = .54f - .47f * age;
            lowL += (l - lowL) * filter;
            lowR += (r - lowR) * filter;
            l += (lowL - l) * age;
            r += (lowR - r) * age;
            if (age > 0) {
                l = saturation(l, age * .36f);
                r = saturation(r, age * .36f);
            }
            left = inL + (l - inL) * mix;
            right = inR + (r - inR) * mix;
        }
    }
}
