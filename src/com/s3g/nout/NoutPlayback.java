package com.s3g.nout;

/** Bounded, allocation-free event readers for grains and scrub audition. */
final class NoutPlayback {
    static final int GRAIN_VOICE_FIELDS = 14;
    enum Mode {
        LOOP, GRAINS, WAVESETS, FORMANT, PULSAR, FEEDBACK, FISSURE;

        boolean isExciter() { return this == FEEDBACK || this == FISSURE; }
    }
    static final int STRIKE = 1, DAMP = 2, FRACTURE = 4;
    static final int MAX_REGEN_PERCENT = 124;

    /** Converts a held or recorded ring gesture into an exciter threshold crossing. */
    static final class ExciterGate {
        private static final float HYSTERESIS = 6f, MOTION_GAIN = 68f;
        private boolean armed = true, wasMoving;
        private float motion, lastAngle = -1, lastRadius, touchSpeed, touchDecay, slew;

        void prepare(int rate) {
            touchDecay = (float) Math.exp(-2 * Math.PI * 9 / rate);
            slew = (float) -Math.expm1(-2 * Math.PI * 28 / rate);
            wasMoving = false;
            lastAngle = -1;
            touchSpeed = motion = 0;
        }

        void reset() {
            armed = true;
            wasMoving = false;
            lastAngle = -1;
            touchSpeed = motion = 0;
        }

        float motion() { return motion; }

        void controlsChanged(int base, int threshold) {
            if (threshold == 0 || !wasMoving && motion < .025f && base < releaseLevel(threshold)) armed = true;
        }

        int advance(int rate, float radius, float angle, int gesture, int base, int threshold,
                    int event, boolean eligible) {
            boolean moving = gesture != 0;
            float angleStep = moving && wasMoving && angle >= 0 && lastAngle >= 0
                    ? Math.abs(NoutEngine.angleDelta(angle - lastAngle)) : 0;
            float radialSpeed = moving && wasMoving ? rate * .055f * Math.abs(radius - lastRadius) : 0;
            // Hold the short steps of live input between events. A recorded take is interpolated at audio rate.
            touchSpeed = gesture == 1 ? Math.max(touchSpeed * touchDecay, 28f * angleStep) : 0;
            float angularSpeed = gesture == 2 ? .47f * rate * angleStep : touchSpeed;
            motion += (Math.min(1f, radialSpeed + angularSpeed) - motion) * slew;
            wasMoving = moving;
            lastAngle = angle;
            lastRadius = radius;
            if (threshold == 0) {
                armed = true;
                return event;
            }
            if ((event & DAMP) != 0) {
                armed = false;
                return event;
            }
            float drive = base + MOTION_GAIN * motion;
            if (drive < releaseLevel(threshold)) armed = true;
            if (armed && eligible && drive >= threshold) {
                armed = false;
                if (event == 0) return STRIKE;
            }
            return event;
        }

        private static float releaseLevel(int threshold) {
            // Keep even the lowest enabled setting able to rearm when its input falls to zero.
            return threshold - Math.min(threshold * .5f, HYSTERESIS);
        }
    }
    static final int PITCH_LOCK = 1, FIT_RINGS = 2;
    static final int LEGACY_MAX_GRAIN_DENSITY = 120, LEGACY_GRAIN_VOICES = 16;

    static final class Settings {
        Mode mode = Mode.LOOP;
        boolean pitchLock, fitRings;
        int size = 70, density = 20, spray = 5;
        int pitch, spread, scatter, reverse, grainWindow;
        boolean freeze;
        int waveGroup = 3, waveRepeats = 2, waveStride = 1;
        int waveAdvance, waveOrder, waveProcess, waveDepth, waveDetail;
        int formantPitch, formantShift, formantTune, formantRough, formantSub;
        int formantNote = 60, formantSmooth = 30;
        boolean formantFreeze;
        int feedbackTime = 34, feedbackRegen = 74, feedbackDrive = 24, feedbackDamp = 42;
        int feedbackSource, feedbackThreshold = 100;
        int fissureMaterial, fissurePressure = 34, fissureMass = 50, fissureEdge = 42, fissureDecay = 58, fissureMemory = 36;
        int fissureThreshold = 62;
        final NoutPulsar.Controls pulsar;

        Settings() { pulsar = new NoutPulsar.Controls(); }

        int exciterBase(Mode engine) {
            return engine == Mode.FEEDBACK ? Math.round(feedbackRegen * (MAX_REGEN_PERCENT / 100f)) : fissurePressure;
        }

        int exciterThreshold(Mode engine) {
            return engine == Mode.FEEDBACK ? feedbackThreshold : fissureThreshold;
        }

        int loopOptions() {
            return mode == Mode.LOOP ? (pitchLock ? PITCH_LOCK : 0) | (fitRings ? FIT_RINGS : 0) : 0;
        }
        Settings(Settings from) {
            mode = from.mode;
            pitchLock = from.pitchLock;
            fitRings = from.fitRings;
            size = from.size;
            density = from.density;
            spray = from.spray;
            pitch = from.pitch;
            spread = from.spread;
            scatter = from.scatter;
            reverse = from.reverse;
            grainWindow = from.grainWindow;
            freeze = from.freeze;
            waveGroup = from.waveGroup;
            waveRepeats = from.waveRepeats;
            waveStride = from.waveStride;
            waveAdvance = from.waveAdvance;
            waveOrder = from.waveOrder;
            waveProcess = from.waveProcess;
            waveDepth = from.waveDepth;
            waveDetail = from.waveDetail;
            formantPitch = from.formantPitch;
            formantShift = from.formantShift;
            formantTune = from.formantTune;
            formantRough = from.formantRough;
            formantSub = from.formantSub;
            formantNote = from.formantNote;
            formantSmooth = from.formantSmooth;
            formantFreeze = from.formantFreeze;
            feedbackTime = from.feedbackTime;
            feedbackRegen = from.feedbackRegen;
            feedbackDrive = from.feedbackDrive;
            feedbackDamp = from.feedbackDamp;
            feedbackSource = from.feedbackSource;
            feedbackThreshold = from.feedbackThreshold;
            fissureMaterial = from.fissureMaterial;
            fissurePressure = from.fissurePressure;
            fissureMass = from.fissureMass;
            fissureEdge = from.fissureEdge;
            fissureDecay = from.fissureDecay;
            fissureMemory = from.fissureMemory;
            fissureThreshold = from.fissureThreshold;
            pulsar = new NoutPulsar.Controls(from.pulsar);
        }
    }

    private static final int WINDOW_SIZE = 512;
    private static final float[][] WINDOW = new float[NoutPulsar.WINDOWS.length][WINDOW_SIZE];
    private static final float[] WINDOW_ENERGY = new float[WINDOW.length];

    static {
        for (int i = 0; i < WINDOW_SIZE; i++) {
            WINDOW[0][i] = (float) (.5 - .5 * Math.cos(2 * Math.PI * i / WINDOW_SIZE));
            for (int shape = 1; shape < WINDOW.length; shape++) {
                WINDOW[shape][i] = NoutPulsar.envelope(i / (float) WINDOW_SIZE, shape, .5f);
            }
        }
        for (int shape = 0; shape < WINDOW.length; shape++) {
            for (float sample : WINDOW[shape]) WINDOW_ENERGY[shape] += sample * sample;
            WINDOW_ENERGY[shape] /= WINDOW_SIZE;
        }
    }

    static float grainGain(int length, int interval, int window, boolean makeup) {
        float base = Math.min(1f, 2f * interval / length);
        if (!makeup) return base;
        // Estimate the energy of decorrelated grains. Cap both makeup and individual hit level.
        float overlap = length / (float) interval;
        float rms = base * (float) Math.sqrt(overlap * WINDOW_ENERGY[window]);
        float boost = Math.max(1f, Math.min(3.1622777f, 1f / rms));
        return Math.min(1.41421356f, base * boost);
    }

    static float windowAt(float phase, int shape) {
        return phase >= 1 ? 0 : WINDOW[shape][(int) (phase * WINDOW_SIZE)];
    }

    static final class Voice {
        int inner, outer, age, length, window;
        float innerGain, outerGain, windowScale, left, right;
        double a, b, advanceA, advanceB;

        float envelope() { return WINDOW[window][(int) (age * windowScale)]; }

        boolean active() { return age < length; }
    }

    final Voice[] voices;
    private int rng;
    int remaining;
    private int timingOffset;

    NoutPlayback(int count, int seed) {
        rng = seed;
        voices = new Voice[count];
        for (int index = 0; index < count; index++) voices[index] = new Voice();
    }

    void reset() {
        cue();
        for (Voice voice : voices) voice.length = 0;
    }

    void cue() {
        remaining = timingOffset = 0;
    }

    int randomState() { return rng; }

    void restoreGrains(double[] state, int offset) {
        rng = (int) (long) state[offset++];
        remaining = (int) state[offset++];
        timingOffset = (int) state[offset++];
        for (Voice voice : voices) {
            int field = offset;
            offset += GRAIN_VOICE_FIELDS;
            voice.length = (int) state[field++];
            if (voice.length == 0) {
                voice.age = 0;
                continue;
            }
            voice.age = (int) state[field++];
            voice.inner = (int) state[field++];
            voice.outer = (int) state[field++];
            voice.innerGain = (float) state[field++];
            voice.outerGain = (float) state[field++];
            voice.windowScale = (float) state[field++];
            voice.left = (float) state[field++];
            voice.right = (float) state[field++];
            voice.a = state[field++];
            voice.b = state[field++];
            voice.advanceA = state[field++];
            voice.advanceB = state[field++];
            voice.window = (int) state[field];
        }
    }

    float random() {
        rng = rng * 1664525 + 1013904223;
        return (rng >>> 8) / 16777216f;
    }

    int nextInterval(int interval, int scatter) {
        // Jitter each onset around its own grid position to retain the mean rate.
        int nextOffset = scatter == 0 ? 0 : Math.round((random() * 2 - 1) * interval * scatter * .0045f);
        int result = interval + nextOffset - timingOffset;
        timingOffset = nextOffset;
        return result;
    }

    Voice launch(int inner, int outer, float aGain, float bGain, int length) {
        Voice oldest = voices[0];
        for (Voice voice : voices) {
            if (!voice.active()) {
                oldest = voice;
                break;
            }
            if (voice.length - voice.age < oldest.length - oldest.age) oldest = voice;
        }
        oldest.length = length;
        oldest.age = 0;
        oldest.inner = inner;
        oldest.outer = outer;
        oldest.innerGain = aGain;
        oldest.outerGain = bGain;
        oldest.windowScale = (WINDOW_SIZE - 1f) / length;
        oldest.window = 0;
        oldest.left = oldest.right = 1f;
        return oldest;
    }
}
