package com.s3g.midixy;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;

/** A shared stereo waveshaper and a three-tap ensemble return for one SYNTH bank. */
final class RoutSynthBankFx {
    enum Control {
        ENSEMBLE_LEVEL("RETURN", 0, 100, 45),
        ENSEMBLE_RATE("RATE", 5, 500, 48),
        ENSEMBLE_DEPTH("DEPTH", 0, 100, 56),
        ENSEMBLE_WIDTH("WIDTH", 0, 100, 100),
        DRIVE_CURVE("CIRCUIT", 0, 1, 0),
        DRIVE_GAIN("GAIN", 0, 30, 12),
        DRIVE_BLEND("BLEND", 0, 100, 0),
        DRIVE_TRIM("TRIM", -24, 12, 0);

        final String label;
        final int min, max, initial;
        Control(String label, int min, int max, int initial) {
            this.label = label;
            this.min = min;
            this.max = max;
            this.initial = initial;
        }
    }

    private static final Control[] CONTROLS = Control.values();
    private static final int TABLE = 1024;
    private static final float[] WAVE = new float[TABLE];
    static {
        for (int i = 0; i < TABLE; i++) WAVE[i] = (float) Math.sin(2.0 * Math.PI * i / TABLE);
    }

    static final class Settings {
        static final Settings DEFAULT = new Settings(Arrays.stream(CONTROLS).mapToInt(c -> c.initial).toArray());
        private final int[] values;

        private Settings(int[] values) { this.values = values; }

        int value(Control control) { return values[control.ordinal()]; }

        Settings edit(Control control, int value) {
            int index = control.ordinal();
            if (values[index] == value) return this;
            int[] next = values.clone();
            next[index] = Math.max(control.min, Math.min(control.max, value));
            return new Settings(next);
        }

        void write(DataOutputStream out) throws IOException {
            for (int value : values) out.writeShort(value);
        }

        static Settings read(DataInputStream in) throws IOException {
            int[] values = new int[CONTROLS.length];
            for (Control control : CONTROLS) {
                int value = in.readShort();
                if (value < control.min || value > control.max) throw new IOException("Invalid SYNTH effect setting");
                values[control.ordinal()] = value;
            }
            return new Settings(values);
        }

        @Override public boolean equals(Object other) {
            return other instanceof Settings && Arrays.equals(values, ((Settings) other).values);
        }

        @Override public int hashCode() { return Arrays.hashCode(values); }
    }

    private final float[] dry, delay, reverb, ensemble;
    private final float[] lineL, lineR;
    private final float samplesPerMs, rateScale, slew;
    private Settings current;
    private float gain = 1, blend, trim = 1, fold, gainTarget, blendTarget, trimTarget, foldTarget;
    private float rate, depth, width, level, rateTarget, depthTarget, widthTarget, levelTarget;
    private float phase;
    private int head, tail;
    private boolean hasEnsemble, hasDriveSignal, driving;

    RoutSynthBankFx(int sampleRate, int frames) {
        dry = new float[2 * frames];
        delay = new float[dry.length];
        reverb = new float[dry.length];
        ensemble = new float[dry.length];
        lineL = new float[1 + sampleRate / 24];
        lineR = new float[lineL.length];
        samplesPerMs = sampleRate * .001f;
        rateScale = TABLE * .01f / sampleRate;
        slew = 1f - (float) Math.exp(-1d / (sampleRate * .012));
    }

    void begin(Settings settings, int frames) {
        if (settings != current) {
            gainTarget = db(settings.value(Control.DRIVE_GAIN));
            blendTarget = settings.value(Control.DRIVE_BLEND) * .01f;
            trimTarget = db(settings.value(Control.DRIVE_TRIM));
            foldTarget = settings.value(Control.DRIVE_CURVE);
            rateTarget = settings.value(Control.ENSEMBLE_RATE) * rateScale;
            depthTarget = settings.value(Control.ENSEMBLE_DEPTH) * .062f;
            widthTarget = settings.value(Control.ENSEMBLE_WIDTH) * .01f;
            levelTarget = settings.value(Control.ENSEMBLE_LEVEL) * .01f;
            if (current == null) {
                gain = gainTarget;
                trim = trimTarget;
                fold = foldTarget;
                rate = rateTarget;
                depth = depthTarget;
                width = widthTarget;
                level = levelTarget;
            }
            current = settings;
        }
        driving = blendTarget > 0f || blend > .00001f;
        if (driving) {
            Arrays.fill(dry, 0, 2 * frames, 0);
            Arrays.fill(delay, 0, 2 * frames, 0);
            Arrays.fill(reverb, 0, 2 * frames, 0);
        } else blend = 0f;
        hasEnsemble = hasDriveSignal = false;
        Arrays.fill(ensemble, 0, 2 * frames, 0);
    }

    boolean driving() { return driving; }

    void feedEnsemble(int index, float left, float right, float send) {
        if (send <= .00001f || left == 0f && right == 0f) return;
        hasEnsemble = true;
        add(ensemble, index, left * send, right * send);
    }

    void feedDrive(int index, float left, float right, float delaySend, float reverbSend) {
        if (left == 0f && right == 0f) return;
        hasDriveSignal = true;
        add(dry, index, left, right);
        add(delay, index, left * delaySend, right * delaySend);
        add(reverb, index, left * reverbSend, right * reverbSend);
    }

    private static void add(float[] bus, int index, float left, float right) {
        bus[index] += left;
        bus[index + 1] += right;
    }

    void mixDrive(float[] stereo, int start, int end, RoutPercussionMix effects,
                  RoutDrumSynth.BankPeaks meters, int bank) {
        if (!driving) return;
        if (!hasDriveSignal) {
            gain = gainTarget;
            blend = blendTarget;
            trim = trimTarget;
            fold = foldTarget;
            return;
        }
        for (int frame = start; frame < end; frame++) {
            int index = 2 * (frame - start);
            gain = follow(gain, gainTarget);
            blend = follow(blend, blendTarget);
            trim = follow(trim, trimTarget);
            fold = follow(fold, foldTarget);
            float leftGain = driveGain(dry[index]), rightGain = driveGain(dry[index + 1]);
            float left = dry[index] * leftGain, right = dry[index + 1] * rightGain;
            ensemble[index] *= leftGain;
            ensemble[index + 1] *= rightGain;
            if (meters != null) meters.add(bank, frame, left, right);
            if (effects == null) add(stereo, 2 * frame, left, right);
            else effects.addSynthBank(frame - start, left, right, delay[index] * leftGain,
                    delay[index + 1] * rightGain, reverb[index] * leftGain, reverb[index + 1] * rightGain);
        }
    }

    // Apply the bank's nonlinear transfer to its sum while carrying each strip's send contribution.
    private float driveGain(float input) {
        if (Math.abs(input) < 1e-8f) return 1f + blend * (gain * trim - 1f);
        float driven = input * gain;
        float soft = driven / (1f + Math.abs(driven));
        float folded = driven - 4f * (float) Math.floor((driven + 1f) * .25f);
        if (folded > 1f) folded = 2f - folded;
        float shaped = soft + fold * (folded - soft);
        return 1f + blend * (trim * shaped / input - 1f);
    }

    void mixEnsemble(float[] stereo, int start, int end, RoutDrumSynth.BankPeaks meters, int bank) {
        if (hasEnsemble) tail = lineL.length + end - start;
        if (tail == 0) return;
        for (int frame = start; frame < end && tail > 0; frame++, tail--) {
            int index = 2 * (frame - start);
            lineL[head] = ensemble[index];
            lineR[head] = ensemble[index + 1];
            rate = follow(rate, rateTarget);
            depth = follow(depth, depthTarget);
            width = follow(width, widthTarget);
            level = follow(level, levelTarget);
            float a = wave(phase), b = wave(phase + TABLE / 3f), c = wave(phase + 2f * TABLE / 3f);
            float left = (tap(lineL, 11 + depth * a) + tap(lineR, 17 + depth * b)
                    + tap(lineL, 24 + depth * c)) / 3f;
            float right = (tap(lineR, 11 + depth * b) + tap(lineL, 17 + depth * c)
                    + tap(lineR, 24 + depth * a)) / 3f;
            float mid = .5f * (left + right), side = .5f * width * (left - right);
            float outL = (mid + side) * level, outR = (mid - side) * level;
            if (meters != null) meters.add(bank, frame, outL, outR);
            add(stereo, 2 * frame, outL, outR);
            if (++head == lineL.length) head = 0;
            phase += rate;
            if (phase >= TABLE) phase -= TABLE;
        }
    }

    private float tap(float[] line, float milliseconds) {
        return readDelay(line, head, milliseconds * samplesPerMs);
    }

    static float readDelay(float[] line, int head, float delay) {
        int whole = (int) delay;
        float fraction = delay - whole;
        // Wrap the integer indices so rounding at the seam cannot produce line.length.
        int recent = head - whole;
        if (recent < 0) recent += line.length;
        int older = recent == 0 ? line.length - 1 : recent - 1;
        return line[recent] + (line[older] - line[recent]) * fraction;
    }

    private static float wave(float phase) {
        int index = (int) phase;
        float a = WAVE[index & (TABLE - 1)], b = WAVE[(index + 1) & (TABLE - 1)];
        return a + (b - a) * (phase - index);
    }

    private float follow(float value, float target) { return value + slew * (target - value); }
    private static float db(float decibels) { return (float) Math.pow(10, decibels / 20); }
}
