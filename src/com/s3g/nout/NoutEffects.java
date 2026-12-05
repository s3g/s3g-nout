package com.s3g.nout;

import java.util.Arrays;

/** Per-head Layers processing followed by shared stereo Delay and Reverb sends. */
final class NoutEffects {
    static final int ROOM = 0, PLATE = 1;

    interface OutputBus {
        boolean prepareBus(int rate, Settings settings, float gain);
        void configureBus(Settings settings);
        void configureSends(int[] delay, int[] reverb);
        void clearTails();
        int renderBus(float[] heads, int javaHeads, int nativeHeads, int audible,
                      NoutLayerEffects.NativePlan layers, float[] inputGain,
                      float targetGain, short[] pcm, float[] meters);
    }

    static final class Settings {
        final int[] delay = new int[NoutEngine.COUNT], reverb = new int[NoutEngine.COUNT];
        int delayTime = 320, feedback = 42, pingPong = 100, delayReturn = 65;
        boolean delayField;
        int delaySpread = 55, delayMotion = 25;
        int algorithm = ROOM, decay = 18, predelay = 15, damping = 5200, reverbReturn = 60;
        final NoutLayerEffects.Settings layers;

        Settings() { layers = new NoutLayerEffects.Settings(); }
        Settings(Settings from) {
            System.arraycopy(from.delay, 0, delay, 0, delay.length);
            System.arraycopy(from.reverb, 0, reverb, 0, reverb.length);
            delayTime = from.delayTime;
            feedback = from.feedback;
            pingPong = from.pingPong;
            delayReturn = from.delayReturn;
            delayField = from.delayField;
            delaySpread = from.delaySpread;
            delayMotion = from.delayMotion;
            algorithm = from.algorithm;
            decay = from.decay;
            predelay = from.predelay;
            damping = from.damping;
            reverbReturn = from.reverbReturn;
            layers = new NoutLayerEffects.Settings(from.layers);
        }
    }

    private static final float MINIMUM = .0001f;
    private static final int BLOCK = NoutEngine.BLOCK, COUNT = NoutEngine.COUNT;
    private final float[] delayInput = new float[BLOCK * 2], reverbInput = new float[BLOCK * 2];
    private final float[] delayGain = new float[COUNT], reverbGain = new float[COUNT];
    private final StereoDelay delay = new StereoDelay();
    private final Reverb reverb = new Reverb();
    private final OutputBus outputBus;
    private final float[] headBlocks;
    final float[] outputMeters;
    final NoutLayerEffects layers;
    private Settings settings = new Settings();
    private int sampleRate, delayTail, reverbTail, delayMemory, reverbMemory;
    private float slew, delayReturn, reverbReturn;
    private boolean haveDelay, haveReverb;
    private boolean nativeBusReady;
    private int javaHeads, nativeHeads, audibleHeads, busStatus;
    private float[] inputGain;
    volatile float delayPeak, reverbPeak;

    NoutEffects() { this(NoutPerformance.STANDARD); }

    NoutEffects(NoutPerformance performance) { this(performance, null); }

    NoutEffects(NoutPerformance performance, OutputBus outputBus) {
        layers = new NoutLayerEffects(performance);
        this.outputBus = outputBus;
        headBlocks = outputBus == null ? null : new float[COUNT * BLOCK * 2];
        outputMeters = outputBus == null ? null : new float[4 + COUNT];
    }

    void prepare(int rate, float gain) {
        sampleRate = rate;
        nativeBusReady = outputBus != null && outputBus.prepareBus(rate, settings, gain);
        if (nativeBusReady) {
            layers.prepare(rate, true);
            layers.set(settings.layers);
            busStatus = javaHeads = nativeHeads = 0;
            delayPeak = reverbPeak = 0;
            return;
        }
        slew = smoothing(rate, 9);
        delay.prepare(rate, 4 * 750);
        reverb.prepare(rate, settings.algorithm);
        layers.prepare(rate, false);
        delayTail = reverbTail = 0;
        delayPeak = reverbPeak = 0;
        delayReturn = settings.delayReturn * .01f;
        reverbReturn = settings.reverbReturn * .01f;
        for (int i = 0; i < COUNT; i++) {
            delayGain[i] = settings.delay[i] * .01f;
            reverbGain[i] = settings.reverb[i] * .01f;
        }
        configure();
        delay.prime();
        reverb.prime();
    }

    void set(Settings values) {
        Settings prior = settings;
        settings = values;
        if (nativeBusReady) {
            outputBus.configureBus(values);
            layers.set(values.layers);
            return;
        }
        configure();
        if (delayTail > 0 && (prior.delayTime != values.delayTime || prior.feedback != values.feedback
                || prior.delayField != values.delayField || prior.delaySpread != values.delaySpread)) {
            delayTail = Math.max(delayTail, delayMemory);
        }
        if (reverbTail > 0 && (prior.decay != values.decay || prior.predelay != values.predelay)) {
            reverbTail = Math.max(reverbTail, reverbMemory);
        }
    }

    void setSends(int[] delay, int[] reverb) {
        if (Arrays.equals(settings.delay, delay) && Arrays.equals(settings.reverb, reverb)) return;
        System.arraycopy(delay, 0, settings.delay, 0, COUNT);
        System.arraycopy(reverb, 0, settings.reverb, 0, COUNT);
        if (nativeBusReady) outputBus.configureSends(settings.delay, settings.reverb);
    }

    int processingWeight() {
        boolean echo = nativeBusReady ? (busStatus & 1) != 0 : delayTail > 0;
        boolean space = nativeBusReady ? (busStatus & 2) != 0 : reverbTail > 0;
        for (int i = 0; i < COUNT; i++) {
            echo |= settings.delay[i] != 0;
            space |= settings.reverb[i] != 0;
        }
        return (echo ? settings.delayField ? 2 : 1 : 0) + (space ? 2 : 0)
                + layers.processingWeight();
    }

    private void configure() {
        delay.configure(settings.delayTime, settings.feedback * .01f, settings.pingPong * .01f);
        delay.configureField(settings.delayField, settings.delaySpread * .01f, settings.delayMotion * .01f);
        reverb.configure(settings.algorithm, settings.decay, settings.predelay, settings.damping);
        layers.set(settings.layers);
        double repeats = settings.feedback <= 0 ? 1 : 1 + Math.log(.001) / Math.log(settings.feedback * .01);
        float lastTap = settings.delayField ? 1 + settings.delaySpread * .03f : 1;
        delayMemory = Math.max(1, (int) Math.ceil(sampleRate * settings.delayTime * .001 * lastTap * repeats / BLOCK));
        reverbMemory = Math.max(1, (int) Math.ceil(sampleRate
                * (settings.decay * .1 + settings.predelay * .001 + .2) / BLOCK));
    }

    boolean hasTail() { return nativeBusReady ? busStatus != 0 : delayTail > 0 || reverbTail > 0; }

    void clearTails() {
        if (nativeBusReady) {
            outputBus.clearTails();
            busStatus = 0;
        } else {
            delay.quiet();
            reverb.quiet();
            delayTail = reverbTail = 0;
        }
        delayPeak = reverbPeak = 0;
    }

    void begin(boolean transport, float[] inputGain) {
        this.inputGain = inputGain;
        layers.begin(transport);
        if (nativeBusReady) {
            javaHeads = nativeHeads = audibleHeads = 0;
            return;
        }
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
        return nativeBusReady || layers.active() || settings.delay[index] != 0 || delayGain[index] != 0
                || settings.reverb[index] != 0 || reverbGain[index] != 0;
    }

    void route(int index, float[] source, float[] dry, boolean audible) {
        if (nativeBusReady) {
            System.arraycopy(source, 0, headBlocks, index * source.length, source.length);
            javaHeads |= 1 << index;
            if (audible) audibleHeads |= 1 << index;
            return;
        }
        if (layers.active()) layers.process(index, source, audible);
        float d = delayGain[index], r = reverbGain[index];
        float nextD = settings.delay[index] * .01f, nextR = settings.reverb[index] * .01f;
        float peakD = 0, peakR = 0;
        for (int i = 0; i < source.length; i += 2) {
            float gain = inputGain == null ? 1 : inputGain[i / 2];
            float left = source[i] * gain, right = source[i + 1] * gain;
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
        if (peakD > .5f) delayTail = Math.max(delayTail, delayMemory);
        if (peakR > .5f) reverbTail = Math.max(reverbTail, reverbMemory);
    }

    boolean acceptsNativeHeads() { return nativeBusReady; }

    void stageNativeHead(int index) {
        nativeHeads |= 1 << index;
        audibleHeads |= 1 << index;
    }

    boolean finishNative(short[] output, float targetGain) {
        if (!nativeBusReady) return false;
        NoutLayerEffects.NativePlan plan = layers.nativePlan();
        busStatus = outputBus.renderBus(headBlocks, javaHeads, nativeHeads, audibleHeads,
                plan, inputGain, targetGain, output, outputMeters);
        if (busStatus < 0) throw new IllegalStateException("Native output bus failed");
        if (plan != null) layers.restoreAmounts(outputMeters, 4);
        delayPeak = outputMeters[2];
        reverbPeak = outputMeters[3];
        return true;
    }

    void mix(float[] output) {
        if (!haveDelay && !haveReverb) {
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

    private static final class StereoDelay {
        private float[] buffer = new float[2];
        private int rate, frames, write, tap, oldTap, desired, fade, fadeFrames;
        private float fadeStep, feedback, cross, targetFeedback, targetCross, smooth;
        private float field, spread, move, fieldPhase, fieldStep;
        private float targetField, targetSpread, targetMove;
        float left, right;

        void prepare(int sampleRate, int maxMilliseconds) {
            rate = sampleRate;
            int count = rate * maxMilliseconds / 1000 + 2;
            if (count != frames) buffer = new float[count * 2];
            frames = count;
            fadeFrames = Math.max(1, rate * 12 / 1000);
            fadeStep = 1f / fadeFrames;
            smooth = smoothing(rate, 9);
            fieldStep = .19f / rate;
            quiet();
        }

        void configure(int milliseconds, float gain, float stereo) {
            desired = Math.min(frames - 1, rate * milliseconds / 1000);
            targetFeedback = gain;
            targetCross = stereo;
        }

        void configureField(boolean enabled, float spacing, float motion) {
            targetField = enabled ? 1 : 0;
            targetSpread = spacing;
            targetMove = motion;
        }

        void prime() {
            oldTap = tap = desired;
            feedback = targetFeedback;
            cross = targetCross;
            field = targetField;
            spread = targetSpread;
            move = targetMove;
            fade = 0;
        }

        void quiet() {
            Arrays.fill(buffer, 0);
            write = 0;
            fieldPhase = 0;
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
            float baseGap = tap;
            if (fade > 0) {
                index = at(oldTap);
                float ratio = fade-- * fadeStep;
                baseGap += (oldTap - tap) * ratio;
                left += ((oldTap == 0 ? inL : buffer[index]) - left) * ratio;
                right += ((oldTap == 0 ? inR : buffer[index + 1]) - right) * ratio;
            }
            if (targetField != 0 || field != 0) mixField(baseGap);
            feedback = glide(feedback, targetFeedback, smooth);
            cross = glide(cross, targetCross, smooth);
            buffer[2 * write] = bound(inL + (left + (right - left) * cross) * feedback);
            buffer[2 * write + 1] = bound(inR + (right + (left - right) * cross) * feedback);
            if (++write == frames) write = 0;
        }

        private void mixField(float baseGap) {
            field = glide(field, targetField, smooth);
            spread = glide(spread, targetSpread, smooth);
            move = glide(move, targetMove, smooth);
            float sumL = 0, sumR = 0;
            for (int i = 0; i < 4; i++) {
                float gap = Math.min(frames - 1, baseGap * (1 + i * spread));
                int whole = (int) gap;
                float fraction = gap - whole;
                int a = at(whole);
                int b = fraction == 0 ? a : at(whole + 1);
                float panPhase = fieldPhase + i * .25f;
                if (panPhase >= 1) panPhase -= 1;
                float pan = (i % 2 == 0 ? -1 : 1) * spread * .55f + (1 - 4 * Math.abs(panPhase - .5f)) * move * .45f;
                sumL += (buffer[a] + (buffer[b] - buffer[a]) * fraction) * (1 - Math.max(0, pan));
                sumR += (buffer[a + 1] + (buffer[b + 1] - buffer[a + 1]) * fraction) * (1 + Math.min(0, pan));
            }
            left += (sumL * .25f - left) * field;
            right += (sumR * .25f - right) * field;
            fieldPhase += fieldStep;
            if (fieldPhase >= 1) fieldPhase -= 1;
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
}
