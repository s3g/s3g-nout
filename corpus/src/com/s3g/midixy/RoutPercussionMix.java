package com.s3g.midixy;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;

/** Parallel stereo returns and a shared priority sidechain for the PERC banks. */
final class RoutPercussionMix {
    enum Bus {
        DRUM("DRUM BUS", "DRUM",
                percent("RETURN", 65), percent("DRIVE", 35), percent("GLUE", 25), percent("TONE", 50),
                new Parameter("CIRCUIT", 0, "SOFT", "CLIP", "FOLD"), percent("SHAPE", 45),
                new Parameter("ROOM", -100, 100, 0), percent("WEIGHT", 45)),
        DUCK("PRIORITY DUCK", "DUCK KEY",
                percent("DEPTH", 55), new Parameter("THRESHOLD DB", -60, 0, -30),
                new Parameter("ATTACK MS", 1, 250, 4), new Parameter("HOLD MS", 0, 1000, 25),
                new Parameter("RELEASE MS", 10, 3000, 150), new Parameter("DETECTOR HPF HZ", 0, 2000, 0),
                new Parameter("KNEE DB", 0, 24, 0), new Parameter("ROUTE", 1, "DRY", "DRY + SENDS")),
        DELAY("DELAY", "DELAY",
                percent("RETURN", 40), new Parameter("DIVISION", 2, "1/16", "1/8", "1/8 DOT", "1/4", "1/4 DOT", "1/32", "1/2"),
                new Parameter("FEEDBACK", 0, 88, 42), percent("TONE", 58), percent("CROSSFEED", 70)),
        REVERB("REVERB", "REVERB",
                percent("RETURN", 45), new Parameter("DECAY MS", 120, 8000, 1350),
                percent("TONE", 55), percent("WIDTH", 80),
                new Parameter("TYPE", 1, "PLATE", "ROOM"), new Parameter("PRE-DELAY MS", 0, 100, 0)),
        ROTARY("ROTARY", "ROTARY",
                new Parameter("CROSS PAN", -100, 100, -100), new Parameter("RATE", 0, 800, 80),
                percent("DEPTH", 70), percent("SPREAD", 100), new Parameter("RAMP MS", 50, 8000, 350),
                new Parameter("BALANCE", -100, 100, 0), new Parameter("CROSSOVER HZ", 250, 2000, 800), percent("MIX", 0)),
        TAPE("TAPE", "TAPE",
                new Parameter("FORMAT", 0, "2″", "1″", "½″", "¼″", "⅛″"), percent("REC LEVEL", 10),
                percent("AGE", 0), percent("CRINKLE", 0), percent("MECHANICS", 5),
                percent("INERTIA", 0), new Parameter("HISS", -84, -54, -72), percent("MIX", 0));

        boolean stereoInsert() { return this == ROTARY || this == TAPE; }

        final String label, shortLabel;
        final Parameter[] parameters;

        Bus(String label, String shortLabel, Parameter... parameters) {
            this.label = label;
            this.shortLabel = shortLabel;
            this.parameters = parameters;
        }
    }

    static final class Parameter {
        final String label;
        final int min, max, initial;
        final String[] choices;

        Parameter(String label, int min, int max, int initial) {
            this.label = label;
            this.min = min;
            this.max = max;
            this.initial = initial;
            this.choices = null;
        }

        Parameter(String label, int initial, String... choices) {
            this.label = label;
            this.min = 0;
            this.max = choices.length - 1;
            this.initial = initial;
            this.choices = choices;
        }
    }

    // Only these four have per-path sends in the existing mixer and scene format.
    static final Bus[] BUSES = {Bus.DRUM, Bus.DUCK, Bus.DELAY, Bus.REVERB};
    static final Bus[] ALL_EFFECTS = Bus.values();
    private static final float[] BEAT_MULTIPLIERS = {.25f, .5f, .75f, 1, 1.5f, .125f, 2};
    private static final int[] VERSION_15_FIELDS = {4, 5, 5, 4};

    private static Parameter percent(String label, int initial) {
        return new Parameter(label, 0, 100, initial);
    }

    static final class Settings {
        static final Settings DEFAULT = new Settings();
        private final int[][] values;

        private Settings() {
            values = new int[ALL_EFFECTS.length][];
            for (Bus bus : ALL_EFFECTS) {
                int[] row = new int[bus.parameters.length];
                for (int i = 0; i < row.length; i++) row[i] = bus.parameters[i].initial;
                values[bus.ordinal()] = row;
            }
        }

        private Settings(int[][] values) { this.values = values; }

        int value(Bus bus, int field) { return values[bus.ordinal()][field]; }

        Settings edit(Bus bus, int field, int value) {
            if (value(bus, field) == value) return this;
            int[][] next = values.clone();
            int index = bus.ordinal();
            next[index] = next[index].clone();
            next[index][field] = value;
            return new Settings(next);
        }

        boolean same(Settings other) {
            return this == other || Arrays.deepEquals(values, other.values);
        }

        boolean usesStereoInserts() {
            return !Arrays.equals(values[Bus.ROTARY.ordinal()], DEFAULT.values[Bus.ROTARY.ordinal()])
                    || !Arrays.equals(values[Bus.TAPE.ordinal()], DEFAULT.values[Bus.TAPE.ordinal()]);
        }

        void write(DataOutputStream out, boolean includeInserts) throws IOException {
            for (Bus bus : includeInserts ? ALL_EFFECTS : BUSES)
                for (int value : values[bus.ordinal()]) out.writeShort(value);
        }

        static Settings read(DataInputStream in, boolean original, boolean includeInserts) throws IOException {
            Settings settings = new Settings();
            for (Bus bus : includeInserts ? ALL_EFFECTS : BUSES) {
                int fields = original ? VERSION_15_FIELDS[bus.ordinal()] : bus.parameters.length;
                for (int i = 0; i < fields; i++) {
                    Parameter parameter = bus.parameters[i];
                    int value = in.readShort();
                    if (value < parameter.min || value > parameter.max) {
                        throw new IOException("Invalid percussion effect parameter");
                    }
                    settings.values[bus.ordinal()][i] = value;
                }
            }
            return settings;
        }
    }

    static final int BLOCK = 192;
    static final int DRUM = 0, DUCK = 1, DELAY = 2, REVERB = 3;

    private final float[][] protectedMix = new float[4][BLOCK * 2];
    private final float[][] targetMix = new float[4][BLOCK * 2];
    private final float[] keyInput = new float[BLOCK * 2];
    private final float[] keyPrevious = new float[2], keyFiltered = new float[2];
    private final int rate;
    private final float slew;
    private final float[][] echo;
    private final float[] echoTone = new float[2];
    private final RoutDrumBus drumBus;
    private final RoutReverb reverb;
    private final float[] returns = new float[3], returnTargets = new float[3];
    private Settings settings;
    private int bpm, echoHead, echoFrames, nextEchoFrames, oldEchoFrames, echoFade, echoValid;
    private int duckHold, holdSamples, echoTail, drumTail;
    private float duckThreshold, duckKnee, duckLower, duckDepth, duckAttack, duckRelease;
    private float duckGain = 1, hpf, sendDuck = 1, sendDuckTarget = 1;
    private float echoFeedback, echoCross, echoCoefficient;

    RoutPercussionMix(int rate) {
        this.rate = rate;
        slew = 200f / rate;
        echo = new float[2][3 * rate + 1];
        drumBus = new RoutDrumBus(rate);
        reverb = new RoutReverb(rate);
        configure(Settings.DEFAULT, RoutPercussion.DEFAULT_BPM);
        System.arraycopy(returnTargets, 0, returns, 0, returns.length);
    }

    void configure(Settings next, int tempo) {
        if (settings == next && bpm == tempo) return;
        settings = next;
        bpm = tempo;
        returnTargets[0] = next.value(Bus.DRUM, 0) * .01f;
        returnTargets[1] = next.value(Bus.DELAY, 0) * .01f;
        returnTargets[2] = next.value(Bus.REVERB, 0) * .01f;
        drumBus.configure(next.value(Bus.DRUM, 4), next.value(Bus.DRUM, 1), next.value(Bus.DRUM, 2),
                next.value(Bus.DRUM, 6), next.value(Bus.DRUM, 7), next.value(Bus.DRUM, 3), next.value(Bus.DRUM, 5));
        duckDepth = next.value(Bus.DUCK, 0) * .01f;
        duckThreshold = (float) Math.pow(10, next.value(Bus.DUCK, 1) / 20d);
        duckKnee = next.value(Bus.DUCK, 6);
        duckLower = duckThreshold * (float) Math.pow(10, -duckKnee / 40);
        duckAttack = timeCoefficient(next.value(Bus.DUCK, 2));
        holdSamples = next.value(Bus.DUCK, 3) * rate / 1000;
        duckRelease = timeCoefficient(next.value(Bus.DUCK, 4));
        int frequency = next.value(Bus.DUCK, 5);
        hpf = frequency == 0 ? 0 : (float) Math.exp(-2 * Math.PI * frequency / rate);
        sendDuckTarget = next.value(Bus.DUCK, 7);
        nextEchoFrames = Math.min(echo[0].length - 1,
                Math.round(60f / tempo * rate * BEAT_MULTIPLIERS[next.value(Bus.DELAY, 1)]));
        if (echoTail == 0) {
            echoFrames = nextEchoFrames;
            echoFade = 0;
        }
        echoFeedback = next.value(Bus.DELAY, 2) * .01f;
        echoCross = next.value(Bus.DELAY, 4) * .01f;
        echoCoefficient = .025f + .48f * next.value(Bus.DELAY, 3) * .01f;
        reverb.configure(next.value(Bus.REVERB, 4), next.value(Bus.REVERB, 1), next.value(Bus.REVERB, 5),
                next.value(Bus.REVERB, 2), next.value(Bus.REVERB, 3));
    }

    private float timeCoefficient(int ms) {
        return (float) (1 - Math.exp(-1000d / (ms * rate)));
    }

    boolean ringing() { return echoTail > 0 || drumTail > 0 || reverb.ringing() || duckGain < .9999f || duckHold > 0; }

    void begin(int frames) {
        for (int bus = 0; bus < 4; bus++) {
            Arrays.fill(protectedMix[bus], 0, frames * 2, 0);
            Arrays.fill(targetMix[bus], 0, frames * 2, 0);
        }
        Arrays.fill(keyInput, 0, frames * 2, 0);
    }

    void add(int frame, float left, float right, float[] sends) {
        int sample = 2 * frame;
        float key = sends[DUCK];
        boolean priority = key > .001f;
        float[][] mix = priority ? protectedMix : targetMix;
        if (priority) sum(keyInput, sample, left, right, key);
        sum(mix[0], sample, left, right, 1);
        sum(mix[1], sample, left, right, sends[DRUM]);
        sum(mix[2], sample, left, right, sends[DELAY]);
        sum(mix[3], sample, left, right, sends[REVERB]);
    }

    void addSynthBank(int frame, float left, float right, float delayL, float delayR, float reverbL, float reverbR) {
        int sample = 2 * frame;
        sum(targetMix[0], sample, left, right, 1);
        sum(targetMix[2], sample, delayL, delayR, 1);
        sum(targetMix[3], sample, reverbL, reverbR, 1);
    }

    private static void sum(float[] bus, int sample, float left, float right, float gain) {
        bus[sample] += left * gain;
        bus[sample + 1] += right * gain;
    }

    void render(float[] stereo, int start, int frames) {
        for (int frame = 0; frame < frames; frame++) {
            int sample = 2 * frame, output = 2 * (start + frame);
            updateDuck(sample);
            float drumL = signal(1, sample), drumR = signal(1, sample + 1);
            if (Math.abs(drumL) + Math.abs(drumR) > 1e-8f) drumTail = rate / 5;
            float drumOutL = 0, drumOutR = 0;
            if (drumTail > 0) {
                drumTail--;
                drumBus.process(drumL, drumR);
                drumOutL = drumBus.left;
                drumOutR = drumBus.right;
            }
            for (int i = 0; i < returns.length; i++) returns[i] += slew * (returnTargets[i] - returns[i]);

            float echoL = signal(2, sample), echoR = signal(2, sample + 1);
            if (Math.abs(echoL) + Math.abs(echoR) > 1e-9f) echoTail = 50 * rate;
            float delayedL = 0, delayedR = 0;
            if (echoTail > 0) {
                echoTail--;
                if (echoFade == 0 && echoFrames != nextEchoFrames) {
                    oldEchoFrames = echoFrames;
                    echoFrames = nextEchoFrames;
                    echoFade = rate / 50;
                }
                delayedL = tap(0);
                delayedR = tap(1);
                echo[0][echoHead] = echoL + echoFeedback * (echoTone[0] * (1 - echoCross) + echoTone[1] * echoCross);
                echo[1][echoHead] = echoR + echoFeedback * (echoTone[1] * (1 - echoCross) + echoTone[0] * echoCross);
                if (++echoHead == echo[0].length) echoHead = 0;
                if (echoValid < echo[0].length - 1) echoValid++;
                if (echoFade > 0) echoFade--;
                if (echoTail == 0) {
                    echoValid = 0;
                    Arrays.fill(echoTone, 0);
                }
            }
            reverb.process(signal(3, sample), signal(3, sample + 1));
            stereo[output] = signal(0, sample) + drumOutL * returns[0] + delayedL * returns[1] + reverb.left * returns[2];
            stereo[output + 1] = signal(0, sample + 1) + drumOutR * returns[0] + delayedR * returns[1] + reverb.right * returns[2];
        }
    }

    private float signal(int bus, int sample) {
        float gain = bus == 0 ? duckGain : 1 - sendDuck * (1 - duckGain);
        return protectedMix[bus][sample] + gain * targetMix[bus][sample];
    }

    private void updateDuck(int sample) {
        float key = Math.max(Math.abs(filterKey(0, keyInput[sample])),
                Math.abs(filterKey(1, keyInput[sample + 1])));
        float gain = 1;
        if (duckDepth > 0 && key > duckLower) {
            float over = 20 * (float) Math.log10(key / duckThreshold);
            float inside = over + .5f * duckKnee;
            float excess = duckKnee == 0 || over >= .5f * duckKnee ? Math.max(0, over)
                    : inside * inside / (2 * duckKnee);
            gain = Math.max(1 - duckDepth, (float) Math.pow(10, -.0375f * excess));
        }
        if (gain < duckGain) {
            duckHold = holdSamples;
            duckGain += (gain - duckGain) * duckAttack;
        } else if (duckHold > 0) duckHold--;
        else duckGain += (gain - duckGain) * duckRelease;
        sendDuck += (sendDuckTarget - sendDuck) * slew;
    }

    private float filterKey(int side, float input) {
        float filtered = hpf * (keyFiltered[side] + input - keyPrevious[side]);
        keyPrevious[side] = input;
        keyFiltered[side] = filtered;
        return hpf == 0 ? input : filtered;
    }

    private float tap(int side) {
        float[] line = echo[side];
        float value = echoFrames > echoValid ? 0 : line[(echoHead - echoFrames + line.length) % line.length];
        if (echoFade > 0) {
            float old = oldEchoFrames > echoValid ? 0 : line[(echoHead - oldEchoFrames + line.length) % line.length];
            value += (old - value) * echoFade / (rate / 50f);
        }
        echoTone[side] += echoCoefficient * (value - echoTone[side]);
        return echoTone[side];
    }
}
