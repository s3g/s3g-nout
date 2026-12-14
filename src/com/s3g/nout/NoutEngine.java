package com.s3g.nout;

import java.util.Arrays;

/** The audio thread owns the render state. Cursors are published for the deck. */
final class NoutEngine {
    static final int COUNT = 6;
    static final int FIELD_ENGINES = NoutTerrain.ENGINES.length;
    private static final float FIELD_EPSILON = .00015f;
    private static final NoutPlayback.Mode[] FIELD_MODES = {NoutPlayback.Mode.LOOP, NoutPlayback.Mode.GRAINS,
            NoutPlayback.Mode.WAVESETS, NoutPlayback.Mode.FORMANT, NoutPlayback.Mode.PULSAR};
    static final int BLOCK = 256;
    static final int READER_FRAME_FIELDS = 7 + COUNT;
    static final int LOOP_HEADER_FIELDS = COUNT * 5 + 2, LOOP_FRAME_FIELDS = 9 + COUNT * 2;
    static final int HEAD_MIN_DB = -48, HEAD_MAX_DB = 0;
    static final int DEFAULT_JOIN_MS = 3, MAX_JOIN_MS = 250, MAX_SEAM_DUCK = 75;
    static final int OUTPUT_MIN_DB = -18, OUTPUT_MAX_DB = 18, OUTPUT_DEFAULT_DB = 12;
    private static final float[] DEFAULT_ANGLES = {.18f, .45f, .72f, .90f, .32f, .59f};
    static final float[] DEFAULT_RATES = {1f, .5f, -.5f, .75f, -.75f, .625f};
    // Grain demand is length in milliseconds multiplied by launches per second.
    private static final float OUTPUT_CEILING = 29_204f; // −1 dBFS
    private static final int FADE_TABLE_SIZE = 512;
    private static final float[] FADE = new float[FADE_TABLE_SIZE + 1];
    static {
        for (int i = 0; i < FADE.length; i++) {
            FADE[i] = (float) Math.sin(i * (Math.PI / 2) / FADE_TABLE_SIZE);
        }
    }

    interface HeadTaps {
        // Three COUNT-bit masks indicate available audio taps, Loop state, and Grains state.
        int renderTaps(NoutEngine engine, boolean transport, int touchedHeads, int wanted,
                       int candidates, boolean directTaps);
        void restoreHead(int index, Head head);
        void selectTap(int head, boolean grains, float[] destination, boolean compare);
        boolean nativeReader(NoutPlayback.Mode mode);
        boolean nativeLoopReader(NoutWave.Sample[] samples);
        void renderLoopReader(int index, Head head, int first, int end, int outputFrame,
                              double[] frames, float[] mix);
        long renderReader(int head, Head state, int first, int end, double[] frames, double[] phase,
                          float[] sourceGain, float[] sourceStep, double overlap, float[] mix);
    }

    static final class MotionClock {
        final String id;
        final int durationMs;
        double phase;

        MotionClock(String id, int durationMs) {
            this.id = id;
            this.durationMs = durationMs;
        }
    }

    static final class Motion {
        final float[] radii, angles;
        final int durationMs;
        final MotionClock clock;

        Motion(float[] radii, float[] angles, int durationMs, MotionClock clock) {
            this.clock = clock;
            this.radii = radii;
            this.angles = angles;
            this.durationMs = durationMs;
        }

        private static float interpolate(float[] values, double fraction, boolean circular) {
            double position = fraction * values.length;
            int index = Math.min((int) position, values.length - 1);
            float from = values[index];
            float to = values[index + 1 == values.length ? 0 : index + 1];
            float delta = to - from;
            if (circular) delta = angleDelta(delta);
            float value = from + delta * (float) (position - index);
            if (!circular) return value;
            float phase = (float) wrap(value);
            return phase >= 1f ? 0f : phase;
        }

        float radiusAt(double fraction) { return interpolate(radii, fraction, false); }
        float angleAt(double fraction) { return interpolate(angles, fraction, true); }
    }

    static float angleDelta(float delta) {
        if (delta > .5f) return delta - 1f;
        return delta < -.5f ? delta + 1f : delta;
    }

    static final class Head {
        final double[] phase = new double[COUNT];
        final double[] beforeSeek = new double[COUNT];
        final double[] previewPhase = new double[COUNT];
        volatile long cursor;
        private volatile int cursorEF;
        volatile float radius;
        volatile int grainDensity;
        double motionPhase;
        int seekRemaining, loopOptions;
        float manualRadius, previewRadius, speed, rate, gain;
        Motion motion;
        boolean loop, radialHeld, angularHeld, scrubbing, mute, solo;
        float level, touchMix, pitchRatio = 1f, pulsarMakeup = 1f;
        float panLeft = 1f, panRight = 1f, targetLeft = 1f, targetRight = 1f;
        float lastMotionAngle = -1, lastMotionRadius = -1;
        int motionAuditionWait;
        double scrubPhase;
        float scrubTarget, scrubVelocity, scrubTargetVelocity;
        long scrubEventTime;
        int scrubHoldFrames;
        boolean scrubTargetValid, scrubVelocityDriven, scrubPositionServo;
        final float[] scrubFilterL = new float[COUNT], scrubFilterR = new float[COUNT];
        final NoutPlayback events;
        final NoutPlayback audition;
        final NoutStretch.Reader[] stretch = new NoutStretch.Reader[COUNT];
        final NoutHeadVisual visual;
        final NoutWavesets.Reader[] waves = new NoutWavesets.Reader[COUNT];
        final NoutFormant.Reader[] formants = new NoutFormant.Reader[COUNT];
        final NoutFormant.Controls formant = new NoutFormant.Controls();
        final NoutPulsar.Reader pulsar;
        int formantMask, waveMask, waveSeekWait, previewRemaining;
        int pulsarReset, stretchReset, exciterReset, exciterEvent, phaseRevision;
        final NoutPlayback.ExciterGate exciterGate = new NoutPlayback.ExciterGate();
        void resetStretch() {
            stretchReset++;
            for (NoutStretch.Reader reader : stretch) reader.reset();
        }

        float waveAnchor = -1, handAngle = -1;
        boolean waveHandSeek, grainCuePending, auditioning, auditionCue;
        void cueWaves() {
            waveMask = waveSeekWait = 0;
            waveAnchor = -1;
        }
        NoutPlayback.Settings settings = new NoutPlayback.Settings();
        NoutPlayback.Mode mode = NoutPlayback.Mode.LOOP;

        Head(int index, NoutPerformance performance) {
            level = amplitude(defaultHeadDb(index));
            events = new NoutPlayback(performance.grainVoices, 1871 + index * 1217);
            visual = new NoutHeadVisual(events.voices.length);
            audition = new NoutPlayback(4, 2211 + index * 217);
            pulsar = new NoutPulsar.Reader(9539 + index * 7253, performance.pulsarVoices);
            for (int ring = 0; ring < COUNT; ring++) {
                int seed = 6823 + index * 493 + ring * 1301;
                stretch[ring] = new NoutStretch.Reader(index * COUNT + ring);
                waves[ring] = new NoutWavesets.Reader(seed);
                formants[ring] = new NoutFormant.Reader(seed, performance.formantVoices);
            }
        }

        float phaseOf(int layer) {
            long phases = layer < 4 ? cursor : cursorEF;
            return ((phases >>> ((layer & 3) * 16)) & 0xffffL) / 65536f;
        }
    }

    private static final class FieldHead {
        final Head[] readers = new Head[FIELD_ENGINES];
        final float[] target = new float[NoutLayerPatch.COUNT], gain = new float[FIELD_ENGINES];
        final float[] held = new float[FIELD_ENGINES];
        final boolean[] awake = new boolean[FIELD_ENGINES];
        NoutPlayback.Settings manual;
        volatile boolean mapped;
        boolean holding, mappingOut;
        volatile long shown = 1023;
        int revision;
        float handAngle = -1;

        FieldHead(int index, NoutPerformance performance, Head primary) {
            readers[0] = primary;
            for (int i = 1; i < readers.length; i++) {
                readers[i] = new Head(index + i * COUNT, performance);
                readers[i].pulsarReset = Integer.MIN_VALUE;
            }
            gain[0] = 1;
            manual = primary.settings;
        }
    }

    final Head[] heads = new Head[COUNT];
    private final FieldHead[] fieldHeads;
    private final float[] fieldBuffer = new float[BLOCK * 2];
    private NoutTerrain engineField;
    private float fieldBlendStep;
    final float[] nativeMotion;
    private final double[] blockMotionEnd = new double[COUNT];
    private final double[] readerFrames;
    int nativeMotionMask;
    private final NoutWave.Sample[] samples;
    private final double[] advance = new double[COUNT], waveAdvance = new double[COUNT];
    private final double[] sourceAdvance = new double[COUNT];
    private final float[] join = new float[COUNT], joinStart = new float[COUNT], joinStep = new float[COUNT];
    private int joinMs = DEFAULT_JOIN_MS;
    private float duckTarget, duck, duckStart, duckStep;
    private final float[] sourceGain = {1, 1, 1, 1, 1, 1};
    private final float[] sourceTarget = {1, 1, 1, 1, 1, 1};
    private final float[] sourceStep = new float[COUNT];
    private final int[] grainDemand = new int[COUNT];
    private int grainLimit;
    private double pulsarOverlap;
    private final float[] mix = new float[BLOCK * 2], routedMix = new float[BLOCK * 2];
    private float[] headMix = mix;
    private final NoutEffects effects;
    private final boolean[] terrainFollow = new boolean[COUNT];
    private boolean terrainActive;

    void setTerrain(NoutTerrain layout) {
        terrainActive = layout != null;
        effects.layers.setTerrain(layout);
    }

    void setTerrainFollow(int head, boolean follow) { terrainFollow[head] = follow; }

    static float fieldPhase(Head head, float radius) {
        int a = Math.max(0, Math.min(COUNT - 1, (int) radius));
        int b = Math.min(COUNT - 1, a + 1);
        float first = head.phaseOf(a);
        return (float) wrap(first + angleDelta(head.phaseOf(b) - first) * (radius - a));
    }
    private final double[] loopFrames;
    private final NoutPerformance performance;
    private int sampleRate, seekFrames, stretchHop, outputFrame;
    private float clockSlew, spatialSlew;
    private float scrubVelocityAttack, scrubVelocityBrake, scrubMixAttack, scrubMixRelease;
    private float outputTarget = amplitude(OUTPUT_DEFAULT_DB);
    private float outputGain = outputTarget;
    private float limiterGain = 1f, limiterRelease;
    private float meterPeak;
    private double meterEnergy;
    private int meterFrames;
    volatile float outputPeak, outputRms;

    NoutEngine(NoutWave.Sample[] samples) { this(samples, NoutPerformance.STANDARD); }

    NoutEngine(NoutWave.Sample[] samples, NoutPerformance performance) {
        this(samples, performance, null);
    }

    NoutEngine(NoutWave.Sample[] samples, NoutPerformance performance, NoutEffects.OutputBus outputBus) {
        this.performance = performance;
        fieldHeads = performance.high ? new FieldHead[COUNT] : null;
        nativeMotion = performance.high ? new float[COUNT * BLOCK * 2] : null;
        readerFrames = performance.high ? new double[BLOCK * READER_FRAME_FIELDS] : null;
        loopFrames = performance.high ? new double[LOOP_HEADER_FIELDS + BLOCK * LOOP_FRAME_FIELDS] : null;
        effects = new NoutEffects(performance, outputBus);
        this.samples = samples.clone();
        for (int i = 0; i < COUNT; i++) {
            Head head = heads[i] = new Head(i, performance);
            head.manualRadius = head.radius = i;
            head.rate = head.speed = DEFAULT_RATES[i];
            Arrays.fill(head.phase, defaultAngle(i));
            publish(head);
            if (fieldHeads != null) fieldHeads[i] = new FieldHead(i, performance, head);
        }
        prepare(48_000);
    }

    int playbackBufferFrames(int compact, int rate) {
        // Leave time for the parallel history readers when the Layers mix is active.
        boolean layersWet = effects.layers.processingWet();
        int load = effects.processingWeight();
        int denseGrainHeads = 0, pulsarHeads = 0;
        boolean anySolo = false;
        for (Head head : heads) anySolo |= head.solo;
        for (Head head : heads) {
            if (head.mute || (anySolo && !head.solo)) continue;
            if (head.settings.mode == NoutPlayback.Mode.FORMANT) load += 2;
            if (head.settings.mode == NoutPlayback.Mode.PULSAR) {
                load += 2;
                pulsarHeads++;
            }
            if (head.settings.mode == NoutPlayback.Mode.WAVESETS || head.settings.loopOptions() != 0) load++;
            if (head.settings.mode == NoutPlayback.Mode.GRAINS && head.settings.size * head.settings.density >= 7200) {
                load += 3;
                denseGrainHeads++;
            }
        }
        if (performance.high) {
            if (layersWet || denseGrainHeads >= 3 || denseGrainHeads + pulsarHeads >= 4 || load >= 8) {
                return Math.max(compact, rate / 25); // 40 ms at 48 kHz.
            }
            if (denseGrainHeads >= 2 || denseGrainHeads + pulsarHeads >= 3 || load >= 4) {
                return Math.max(compact, rate / 33); // About 30 ms at 48 kHz.
            }
            return compact;
        }
        if (layersWet) return Math.max(compact, rate / 5);
        if (denseGrainHeads >= 2 || denseGrainHeads + pulsarHeads >= 3) return Math.max(compact, rate / 8);
        if (load >= 6) return Math.max(compact, rate / 10);
        if (load >= 3) return Math.max(compact, rate / 12);
        return compact;
    }

    int playbackBufferLimit(int compact, int rate) {
        if (performance.high) return Math.max(compact, rate / 12);
        return Math.max(compact, effects.layers.processingWet() ? rate / 4 : 3 * rate / 20);
    }

    void prepare(int rate) {
        sampleRate = rate;
        effects.prepare(rate, outputTarget);
        seekFrames = Math.max(1, rate / 125);
        stretchHop = Math.max(1, rate * 28 / 1000);
        outputFrame = 0;
        clockSlew = 220f / rate;
        spatialSlew = 160f / rate;
        fieldBlendStep = (float) -Math.expm1(-BLOCK / (rate * .014));
        scrubVelocityAttack = smoothing(rate, 12);
        scrubVelocityBrake = smoothing(rate, 24);
        scrubMixAttack = smoothing(rate, 3);
        scrubMixRelease = smoothing(rate, 4);
        limiterRelease = (float) (1 - Math.exp(-1.0 / (rate * .060)));
        limiterGain = 1f;
        outputGain = outputTarget;
        meterFrames = 0;
        meterEnergy = 0;
        meterPeak = outputPeak = outputRms = 0;
        System.arraycopy(sourceTarget, 0, sourceGain, 0, COUNT);
        duck = duckTarget;
        for (Head head : heads) {
            head.events.reset();
            head.audition.reset();
            head.cueWaves();
            if (head.mode != head.settings.mode && head.settings.mode.isExciter()) head.exciterReset++;
            head.mode = head.settings.mode;
            head.exciterGate.prepare(rate);
            applyLoopOptions(head, head.settings.loopOptions());
            head.formantMask = 0;
            head.formant.set(head.settings, rate);
            head.pulsar.prepare(rate);
            head.pulsarReset++;
            head.pulsar.set(head.settings.pulsar);
            head.visual.pulsar = 0;
            head.auditioning = false;
            boolean resumeTape = performance.high && head.angularHeld
                    && head.mode == NoutPlayback.Mode.LOOP;
            head.scrubbing = resumeTape;
            head.touchMix = 0;
            if (resumeTape) {
                // A paused grab can arrive before AudioTrack opens. Preserve its target and
                // velocity, but let the new stream accelerate from rest instead of catching up.
                head.scrubVelocity = 0;
                if (!head.scrubVelocityDriven) head.scrubHoldFrames = Math.max(1, rate / 30);
            } else {
                int nearest = Math.round(head.radius);
                head.scrubPhase = head.scrubTarget = (float) head.phase[nearest];
                head.scrubVelocity = 0;
                head.scrubTargetVelocity = 0;
                head.scrubEventTime = 0;
                head.scrubHoldFrames = 0;
                head.scrubTargetValid = head.scrubVelocityDriven = head.scrubPositionServo = false;
            }
            Arrays.fill(head.scrubFilterL, 0);
            Arrays.fill(head.scrubFilterR, 0);
            head.previewRemaining = 0;
            head.grainCuePending = head.waveHandSeek = false;
            head.panLeft = head.targetLeft;
            head.panRight = head.targetRight;
            resetMotionAudition(head);
            head.gain = 0;
            head.seekRemaining = 0;
        }
        if (fieldHeads != null) for (FieldHead field : fieldHeads) {
            for (int i = 1; i < FIELD_ENGINES; i++) {
                Head reader = field.readers[i];
                reader.pulsar.prepare(rate);
                reader.formant.set(reader.settings, rate);
                field.awake[i] = false;
            }
        }
        for (int ring = 0; ring < COUNT; ring++) updateSample(ring, samples[ring]);
    }

    void updateSample(int ring, NoutWave.Sample sample) {
        for (Head head : heads) head.stretch[ring].reset();
        samples[ring] = sample;
        waveAdvance[ring] = sample.rate / (double) sampleRate;
        sourceAdvance[ring] = waveAdvance[ring] / sample.frames;
        join[ring] = joinTarget(sample);
        advance[ring] = waveAdvance[ring] / (sample.frames - join[ring]);
    }

    static float defaultAngle(int index) { return DEFAULT_ANGLES[index]; }

    void resetPosition(int index, float radius, float phase, float rate) {
        Head head = heads[index];
        head.manualRadius = head.radius = radius;
        head.phaseRevision++;
        head.rate = head.speed = rate;
        head.radialHeld = head.angularHeld = head.scrubbing = head.auditioning = head.auditionCue = false;
        head.touchMix = 0;
        head.scrubPhase = head.scrubTarget = (float) wrap(phase);
        head.scrubVelocity = head.scrubTargetVelocity = 0;
        head.scrubEventTime = 0;
        head.scrubHoldFrames = 0;
        head.scrubTargetValid = head.scrubVelocityDriven = head.scrubPositionServo = false;
        Arrays.fill(head.scrubFilterL, 0);
        Arrays.fill(head.scrubFilterR, 0);
        head.motionPhase = 0;
        head.seekRemaining = head.previewRemaining = 0;
        head.handAngle = -1;
        head.formantMask = 0;
        head.visual.waves = 0;
        head.visual.formant = 0;
        resetPulsar(head);
        head.visual.pulsar = 0;
        head.grainCuePending = head.waveHandSeek = false;
        head.events.reset();
        head.audition.reset();
        head.cueWaves();
        resetMotionAudition(head);
        head.resetStretch();
        head.phaseRevision++;
        Arrays.fill(head.phase, wrap(phase));
        publish(head);
    }

    void seekHead(int index, float radius, float phase, boolean activeAudio) {
        Head head = heads[index];
        setMotion(index, head.motion, false);
        if (head.angularHeld || head.radialHeld) move(index, -1, -1, false, false, activeAudio);
        move(index, radius, phase, false, false, activeAudio);
    }

    void move(int index, float radius, float phase, boolean hand, boolean angular, boolean activeAudio) {
        move(index, radius, phase, hand, angular, activeAudio, 0, Float.NaN);
    }

    void move(int index, float radius, float phase, boolean hand, boolean angular, boolean activeAudio,
              long eventTime, float angularVelocity) {
        Head head = heads[index];
        boolean wasAngular = head.angularHeld;
        head.radialHeld = hand && radius >= 0;
        head.angularHeld = hand && angular;
        if (radius >= 0) {
            head.manualRadius = radius;
            if (head.auditioning) head.previewRadius = radius;
            if (!activeAudio && !head.auditioning) head.radius = radius;
        }
        NoutPlayback.Mode mode = head.settings.mode;
        boolean loop = mode == NoutPlayback.Mode.LOOP;
        boolean waves = mode == NoutPlayback.Mode.WAVESETS;
        boolean formant = mode == NoutPlayback.Mode.FORMANT;
        if (!wasAngular && head.angularHeld) {
            head.handAngle = (float) head.phase[Math.round(head.radius)];
            if (loop) {
                System.arraycopy(head.phase, 0, head.beforeSeek, 0, COUNT);
                head.seekRemaining = 0;
                if (performance.high) beginScrub(head, head.handAngle);
            } else if (waves) {
                head.cueWaves();
                head.waveHandSeek = activeAudio;
                if (activeAudio && head.rate == 0) head.previewRemaining = sampleRate / 25;
            } else if (formant) {
                if (activeAudio && head.rate == 0) head.previewRemaining = sampleRate / 20;
            } else if (mode == NoutPlayback.Mode.GRAINS) {
                head.events.cue();
                head.grainCuePending = activeAudio;
            }
        }
        if (phase >= 0) {
            phase = (float) wrap(phase);
            if (head.angularHeld) {
                head.handAngle = phase;
                head.auditionCue = !loop || !performance.high;
                if (loop && performance.high) {
                    targetScrub(head, phase, eventTime, angularVelocity);
                } else if (loop && activeAudio && !head.auditioning
                        && !(head.rate == 0 && head.radialHeld)) {
                    float delta = angleDelta(phase - (float) head.phase[Math.round(head.radius)]);
                    float blend = head.radialHeld ? head.manualRadius : head.radius;
                    launchAudition(head, blend, phase, delta < 0 ? -1 : 1);
                }
                if (waves) head.waveHandSeek = activeAudio;
            } else {
                head.phaseRevision++;
                System.arraycopy(head.phase, 0, head.beforeSeek, 0, COUNT);
                head.seekRemaining = activeAudio ? seekFrames : 0;
                head.events.cue();
                head.cueWaves();
                head.waveHandSeek = false;
            }
            if (!(loop && performance.high && head.angularHeld) && (!waves || !head.angularHeld || !activeAudio
                    || head.auditioning || (head.rate == 0 && head.radialHeld))) {
                Arrays.fill(head.phase, phase);
                publish(head);
            }
        }
        if (wasAngular && !head.angularHeld) {
            if (loop) {
                if (performance.high) {
                    float at = (float) head.scrubPhase;
                    Arrays.fill(head.phase, at);
                    Arrays.fill(head.previewPhase, at);
                    head.scrubTarget = at;
                    head.scrubTargetVelocity = 0;
                    head.scrubHoldFrames = 0;
                    head.scrubVelocityDriven = false;
                    head.scrubPositionServo = false;
                    head.seekRemaining = 0;
                    publish(head);
                } else {
                    // A very short tap can press and release before the next audio block.
                    head.seekRemaining = activeAudio && head.touchMix < .01f ? seekFrames : 0;
                }
            } else if ((waves || formant) && activeAudio && head.rate == 0) {
                head.previewRemaining = Math.max(head.previewRemaining, seekFrames);
            }
        }
    }

    private void beginScrub(Head head, float phase) {
        int ring = Math.round(head.radius);
        head.scrubPhase = head.scrubTarget = (float) wrap(phase);
        head.scrubVelocity = (float) (advance[ring] * head.speed * sampleRate);
        head.scrubTargetVelocity = 0;
        head.scrubEventTime = 0;
        head.scrubHoldFrames = 0;
        head.scrubTargetValid = head.scrubVelocityDriven = head.scrubPositionServo = false;
        Arrays.fill(head.scrubFilterL, 0);
        Arrays.fill(head.scrubFilterR, 0);
    }

    private void targetScrub(Head head, float phase, long eventTime, float angularVelocity) {
        phase = (float) wrap(phase);
        boolean velocityDriven = !Float.isNaN(angularVelocity);
        float velocity = velocityDriven ? angularVelocity : 0;
        if (!velocityDriven && head.scrubTargetValid && eventTime > head.scrubEventTime) {
            long elapsed = Math.min(100, eventTime - head.scrubEventTime);
            velocity = angleDelta(phase - head.scrubTarget) * 1000f / Math.max(1, elapsed);
        }
        head.scrubTarget = phase;
        head.scrubTargetVelocity = Math.max(-8f, Math.min(8f, velocity));
        head.scrubVelocityDriven = velocityDriven;
        head.scrubPositionServo = !velocityDriven;
        head.scrubHoldFrames = velocityDriven ? 0 : Math.max(1, sampleRate / 30);
        head.scrubEventTime = eventTime;
        head.scrubTargetValid = true;
    }

    void setRate(int head, float rate) { heads[head].rate = rate; }

    static int defaultHeadDb(int index) { return index == 0 ? -11 : -15; }

    void setMixer(int index, float db, float pan, boolean mute, boolean solo) {
        Head head = heads[index];
        head.level = amplitude(Math.max(HEAD_MIN_DB, Math.min(HEAD_MAX_DB, db)));
        int indexPan = panIndex(Math.max(-100, Math.min(100, pan)) / 100f);
        head.targetLeft = FADE[FADE_TABLE_SIZE - indexPan] * 1.41421356f;
        head.targetRight = FADE[indexPan] * 1.41421356f;
        head.mute = mute;
        head.solo = solo;
    }

    void setPlayback(int index, NoutPlayback.Settings settings) {
        FieldHead field = fieldHeads == null ? null : fieldHeads[index];
        if (field != null) {
            field.manual = settings;
            if (field.mapped) {
                prepareFieldPresets(field);
                return;
            }
        }
        applyPlayback(heads[index], settings);
    }

    private void applyPlayback(Head head, NoutPlayback.Settings settings) {
        if (head.settings.mode != settings.mode) {
            head.exciterEvent = 0;
            head.exciterGate.reset();
        } else if (settings.mode.isExciter()) {
            head.exciterGate.controlsChanged(settings.exciterBase(settings.mode), settings.exciterThreshold(settings.mode));
        }
        head.settings = settings;
        head.pitchRatio = (float) Math.pow(2, settings.pitch / 12.0);
        if (settings.mode == NoutPlayback.Mode.FORMANT) head.formant.set(settings, sampleRate);
        if (settings.mode == NoutPlayback.Mode.PULSAR) head.pulsar.set(settings.pulsar);
    }

    void setEngineField(NoutTerrain layout) { engineField = layout; }

    void setFieldMapped(int index, boolean mapped) {
        if (fieldHeads == null) return;
        FieldHead field = fieldHeads[index];
        if (!mapped) {
            field.mappingOut = field.mapped;
            return;
        }
        field.mappingOut = false;
        if (field.mapped) return;
        field.mapped = true;
        Arrays.fill(field.awake, false);
        Arrays.fill(field.gain, 0);
        field.gain[0] = 1;
        field.shown = 1023;
        prepareFieldPresets(field);
    }

    void setFieldHold(int index, boolean hold, boolean live) {
        if (engineField == null || fieldHeads == null) return;
        FieldHead field = fieldHeads[index];
        if (hold && !field.holding) {
            if (live) System.arraycopy(field.gain, 0, field.held, 0, FIELD_ENGINES);
            else {
                updateFieldTarget(index, field);
                System.arraycopy(field.target, 0, field.held, 0, FIELD_ENGINES);
                long packed = 0;
                for (int i = 0; i < FIELD_ENGINES; i++) packed |= (long) Math.round(field.held[i] * 1023) << (i * 10);
                field.shown = packed;
            }
        }
        field.holding = hold;
    }

    long shownEngineMix(int index) { return fieldHeads == null ? 1023 : fieldHeads[index].shown; }

    static float displayedEngineWeight(long packed, int mode) {
        return ((packed >>> (mode * 10)) & 1023L) / 1023f;
    }

    NoutHeadVisual fieldVisual(int index, int mode) {
        return fieldHeads == null || !fieldHeads[index].mapped || mode == 0 ? heads[index].visual : fieldHeads[index].readers[mode].visual;
    }

    private void prepareFieldPresets(FieldHead field) {
        for (int i = 0; i < FIELD_ENGINES; i++) {
            NoutPlayback.Settings preset = new NoutPlayback.Settings(field.manual);
            preset.mode = FIELD_MODES[i];
            applyPlayback(field.readers[i], preset);
        }
    }

    private void updateFieldTarget(int index, FieldHead field) {
        if (field.mappingOut) {
            Arrays.fill(field.target, 0);
            field.target[0] = 1;
            return;
        }
        if (field.holding) {
            System.arraycopy(field.held, 0, field.target, 0, FIELD_ENGINES);
            return;
        }
        Head head = heads[index];
        float radius = head.radialHeld ? head.manualRadius : head.radius;
        float phase = head.angularHeld && head.handAngle >= 0 ? head.handAngle : fieldPhase(head, radius);
        engineField.enginePair((radius + .5f) / COUNT, phase, field.target);
    }

    private boolean mapped(int index) {
        return engineField != null && fieldHeads != null && fieldHeads[index].mapped;
    }

    private void primeFieldReader(Head reader, Head primary, NoutPlayback.Mode mode) {
        reader.mode = mode;
        reader.resetStretch();
        resetPulsar(reader);
        reader.events.reset();
        reader.audition.reset();
        reader.cueWaves();
        reader.formantMask = 0;
        reader.grainCuePending = mode == NoutPlayback.Mode.GRAINS;
        reader.waveHandSeek = false;
        reader.seekRemaining = 0;
        reader.previewRemaining = sampleRate / 20;
        reader.radius = primary.radius;
        reader.speed = primary.speed;
        reader.gain = primary.gain;
        reader.panLeft = primary.panLeft;
        reader.panRight = primary.panRight;
        System.arraycopy(primary.phase, 0, reader.phase, 0, COUNT);
        System.arraycopy(primary.phase, 0, reader.previewPhase, 0, COUNT);
    }

    private void renderField(int index, Head primary, boolean anySolo, boolean audition,
                             boolean touched, boolean transport, HeadTaps taps) {
        FieldHead field = fieldHeads[index];
        float[] destination = headMix;
        long packed = 0;
        boolean reseek = field.revision != primary.phaseRevision;
        boolean movingHand = primary.angularHeld && primary.handAngle >= 0;
        boolean newHandPoint = movingHand && field.handAngle != primary.handAngle;
        for (int i = 1; i < FIELD_ENGINES; i++) {
            float previous = field.gain[i], next = field.target[i];
            if (previous <= FIELD_EPSILON && next <= FIELD_EPSILON) {
                field.awake[i] = false;
                field.gain[i] = 0;
                continue;
            }
            Head reader = field.readers[i];
            if (!field.awake[i] || reseek) {
                primeFieldReader(reader, primary, FIELD_MODES[i]);
                field.awake[i] = true;
            }
            reader.manualRadius = primary.manualRadius;
            reader.rate = primary.rate;
            reader.level = primary.level;
            reader.targetLeft = primary.targetLeft;
            reader.targetRight = primary.targetRight;
            reader.mute = primary.mute;
            reader.solo = primary.solo;
            reader.loop = primary.loop;
            reader.motion = primary.motion;
            reader.motionPhase = primary.motionPhase;
            reader.radialHeld = primary.radialHeld;
            reader.angularHeld = primary.angularHeld;
            if (movingHand) {
                float angle = primary.handAngle;
                reader.handAngle = angle;
                Arrays.fill(reader.phase, angle);
                Arrays.fill(reader.previewPhase, angle);
                if (newHandPoint && reader.mode == NoutPlayback.Mode.WAVESETS) reader.waveHandSeek = true;
                if (newHandPoint && reader.mode == NoutPlayback.Mode.FORMANT) reader.previewRemaining = sampleRate / 20;
            } else if (reader.mode != NoutPlayback.Mode.WAVESETS && !reader.settings.freeze
                    && !reader.settings.pulsar.hold && !reader.settings.formantFreeze && !audition) {
                System.arraycopy(primary.phase, 0, reader.phase, 0, COUNT);
            }
            headMix = fieldBuffer;
            Arrays.fill(fieldBuffer, 0);
            renderHead(index, reader, anySolo, audition, touched, transport, taps);
            float gain = addFieldVoice(destination, previous, next);
            field.gain[i] = gain;
            packed |= (long) Math.round(gain * 1023) << (i * 10);
        }
        field.revision = primary.phaseRevision;
        field.handAngle = movingHand ? primary.handAngle : -1;
        headMix = fieldBuffer;
        Arrays.fill(fieldBuffer, 0);
        renderHead(index, primary, anySolo, audition, touched, transport, taps);
        field.gain[0] = addFieldVoice(destination, field.gain[0], field.target[0]);
        field.shown = packed | Math.round(field.gain[0] * 1023);
        headMix = destination;
        if (field.mappingOut && packed == 0) {
            field.mappingOut = false;
            field.mapped = false;
            applyPlayback(primary, field.manual);
        }
    }

    private float addFieldVoice(float[] destination, float before, float target) {
        float end = before + (target - before) * fieldBlendStep;
        float step = (end - before) / BLOCK;
        for (int i = 0; i < fieldBuffer.length; i += 2) {
            before += step;
            destination[i] += fieldBuffer[i] * before;
            destination[i + 1] += fieldBuffer[i + 1] * before;
        }
        return end;
    }

    void triggerExciter(int index, NoutPlayback.Mode mode, int event) {
        Head head = heads[index];
        if (mode.isExciter() && head.settings.mode == mode) {
            head.exciterEvent = event == NoutPlayback.DAMP ? event : head.exciterEvent | event;
        }
    }

    void setCuePosition(int index, float phase) {
        Head head = heads[index];
        head.phaseRevision++;
        Arrays.fill(head.phase, wrap(phase));
        publish(head);
    }

    void setLoopSeam(int milliseconds, int percent) {
        joinMs = Math.max(0, Math.min(MAX_JOIN_MS, milliseconds));
        duckTarget = Math.max(0, Math.min(MAX_SEAM_DUCK, percent)) * .01f;
    }

    private float joinTarget(NoutWave.Sample sample) {
        return Math.min(sample.frames * .25f, sample.rate * (joinMs * .001f));
    }

    void matchSource(int ring, boolean enabled) {
        sourceTarget[ring] = enabled ? samples[ring].matchedGain() : 1f;
    }

    float sourceMatchedGain(int ring) { return samples[ring].matchedGain(); }

    void setOutputDb(int db) { outputTarget = amplitude(boundOutputDb(db)); }

    static int boundOutputDb(int db) { return Math.max(OUTPUT_MIN_DB, Math.min(OUTPUT_MAX_DB, db)); }

    private static float amplitude(float db) { return (float) Math.pow(10, db / 20.0); }

    void setMotion(int index, Motion motion, boolean enabled) {
        Head head = heads[index];
        if (head.motion != motion) head.motionPhase = 0;
        if (head.motion != motion || head.loop != enabled) {
            resetMotionAudition(head);
            head.cueWaves();
        }
        head.motion = motion;
        head.loop = enabled;
    }

    void setEffects(NoutEffects.Settings settings) { effects.set(settings); }

    void setEffectSends(int[] delay, int[] reverb) { effects.setSends(delay, reverb); }

    NoutLayerEffects layers() { return effects.layers; }
    float fxPeak(boolean reverb) { return reverb ? effects.reverbPeak : effects.delayPeak; }

    private void planOverlap(boolean transport, int touchedHeads, boolean anySolo) {
        int budget = performance.grainBudget - (effects.layers.processingWet() ? performance.layersCost : 0);
        int requested = 0, pulsarHeads = 0;
        for (int index = 0; index < heads.length; index++) {
            Head head = heads[index];
            NoutPlayback.Settings settings = head.settings;
            boolean pulsing = settings.mode == NoutPlayback.Mode.PULSAR;
            boolean active = !head.mute && (!anySolo || head.solo) && ((touchedHeads & (1 << index)) != 0
                    || (transport && (head.rate != 0 || head.angularHeld || pulsing)));
            int demand = 0;
            if (active) {
                if (settings.mode == NoutPlayback.Mode.GRAINS) demand = settings.size * settings.density;
                if (mapped(index)) {
                    FieldHead field = fieldHeads[index];
                    if (field.target[1] > FIELD_EPSILON || field.gain[1] > FIELD_EPSILON) demand = settings.size * settings.density;
                    if (field.target[2] > FIELD_EPSILON || field.gain[2] > FIELD_EPSILON) budget -= performance.wavesCost;
                    if (field.target[3] > FIELD_EPSILON || field.gain[3] > FIELD_EPSILON) budget -= performance.formantCost;
                    if (field.target[4] > FIELD_EPSILON || field.gain[4] > FIELD_EPSILON) {
                        budget -= performance.pulsarCost;
                        pulsarHeads++;
                    }
                }
                if (settings.mode == NoutPlayback.Mode.FORMANT) budget -= performance.formantCost;
                if (pulsing) {
                    budget -= performance.pulsarCost;
                    pulsarHeads++;
                }
                if (settings.mode == NoutPlayback.Mode.WAVESETS || settings.loopOptions() != 0) {
                    budget -= performance.wavesCost;
                }
            }
            grainDemand[index] = demand;
            requested += demand;
        }
        // Leave audio headroom when several heads can fire a pulse at once.
        pulsarOverlap = pulsarHeads >= 3 ? performance.crowdedPulsarOverlap : performance.pulsarOverlap;
        grainLimit = Integer.MAX_VALUE;
        if (requested <= budget) return;
        // Keep quieter grain heads at their requested density. Share the remaining budget among busier heads.
        Arrays.sort(grainDemand);
        for (int i = 0; i < grainDemand.length; i++) {
            int share = budget / (grainDemand.length - i);
            if (grainDemand[i] >= share) {
                grainLimit = share;
                return;
            }
            budget -= grainDemand[i];
        }
    }

    void render(short[] output, boolean transport, int touchedHeads) {
        render(output, transport, touchedHeads, null);
    }

    void render(short[] output, boolean transport, int touchedHeads, HeadTaps taps) {
        render(output, transport, touchedHeads, taps, null);
    }

    void render(short[] output, boolean transport, int touchedHeads, HeadTaps taps, float[] inputGain) {
        render(output, transport, touchedHeads, taps, inputGain, null);
    }

    void render(short[] output, boolean transport, int touchedHeads, HeadTaps taps, float[] inputGain,
                NoutRenderProfile profile) {
        Arrays.fill(mix, 0);
        nativeMotionMask = 0;
        for (int ring = 0; ring < COUNT; ring++) {
            sourceStep[ring] = (sourceTarget[ring] - sourceGain[ring]) / BLOCK;
            joinStart[ring] = join[ring];
            float target = joinTarget(samples[ring]);
            join[ring] = glide(join[ring], target);
            joinStep[ring] = (join[ring] - joinStart[ring]) / BLOCK;
            advance[ring] = waveAdvance[ring] / (samples[ring].frames - (join[ring] + joinStart[ring]) * .5f);
        }
        duckStart = duck;
        duck = glide(duck, duckTarget);
        duckStep = (duck - duckStart) / BLOCK;
        boolean anySolo = false;
        for (Head head : heads) anySolo |= head.solo;
        if (terrainActive) {
            for (int i = 0; i < COUNT; i++) {
                if (!terrainFollow[i]) continue;
                float radius = heads[i].radius;
                effects.layers.move(i, (radius + .5f) / COUNT, fieldPhase(heads[i], radius), true);
            }
        }
        if (engineField != null && fieldHeads != null) {
            for (int i = 0; i < COUNT; i++) if (mapped(i)) updateFieldTarget(i, fieldHeads[i]);
        }
        planOverlap(transport, touchedHeads, anySolo);
        effects.begin(transport, inputGain);
        int wanted = 0, candidates = 0;
        if (performance.high) {
            for (int index = 0; index < heads.length; index++) {
                Head head = heads[index];
                boolean touched = (touchedHeads & (1 << index)) != 0;
                if (!transport && !touched && !head.auditioning) continue;
                stageMotion(index, head, isAudition(head, transport));
                if (taps != null && !mapped(index) && canUseTap(head, anySolo)) {
                    wanted |= 1 << index;
                    if (transport && !touched && canOwnHead(index, head)) {
                        int offset = head.mode == NoutPlayback.Mode.GRAINS ? COUNT : 0;
                        candidates |= 1 << (index + offset);
                    }
                }
            }
        }
        boolean directTaps = effects.acceptsNativeHeads();
        if (profile != null) profile.preparingTaps();
        int ready = taps == null ? 0 : taps.renderTaps(this, transport, touchedHeads, wanted, candidates, directTaps);
        if (profile != null) profile.tapsReady();
        for (int index = 0; index < heads.length; index++) {
            Head head = heads[index];
            boolean touched = (touchedHeads & (1 << index)) != 0;
            if (!transport && !touched && !head.auditioning) continue;
            boolean routed = effects.route(index);
            boolean compareTap = (ready & (1 << index)) != 0;
            boolean grains = head.mode == NoutPlayback.Mode.GRAINS;
            boolean nativeHead = (ready & (1 << (index + COUNT * (grains ? 2 : 1)))) != 0;
            boolean isolated = routed || compareTap || inputGain != null;
            headMix = isolated ? routedMix : mix;
            if (nativeHead) {
                taps.restoreHead(index, head);
                if (((nativeMotionMask >> (index * 2)) & 3) != 0 && head.motion.clock == null) {
                    head.motionPhase = blockMotionEnd[index];
                }
                publish(head);
                if (grains) {
                    head.grainDensity = grainDensity(head.settings);
                    head.visual.publishGrains(head.events);
                }
            } else {
                if (isolated) Arrays.fill(routedMix, 0);
                boolean audition = isAudition(head, transport);
                if (mapped(index)) renderField(index, head, anySolo, audition, touched, transport, taps);
                else renderHead(index, head, anySolo, audition, touched, transport, taps);
            }
            boolean direct = nativeHead && directTaps;
            if (compareTap) taps.selectTap(index, grains, direct ? null : routedMix, !nativeHead);
            if (direct) {
                effects.stageNativeHead(index);
            } else if (routed) {
                effects.route(index, routedMix, mix, !head.mute && (!anySolo || head.solo));
            } else if (isolated) {
                for (int sample = 0; sample < mix.length; sample += 2) {
                    float gain = inputGain == null ? 1 : inputGain[sample / 2];
                    mix[sample] += routedMix[sample] * gain;
                    mix[sample + 1] += routedMix[sample + 1] * gain;
                }
            }
        }
        if (transport) advanceMotionClocks();
        outputFrame += BLOCK;
        System.arraycopy(sourceTarget, 0, sourceGain, 0, COUNT);
        if (profile != null) profile.headsReady();
        if (effects.finishNative(output, outputTarget)) {
            outputPeak = effects.outputMeters[0];
            outputRms = effects.outputMeters[1];
            return;
        }
        effects.mix(mix);
        for (int i = 0; i < output.length; i += 2) {
            outputGain += (outputTarget - outputGain) * clockSlew;
            float left = mix[i] * outputGain;
            float right = mix[i + 1] * outputGain;
            float peak = Math.max(Math.abs(left), Math.abs(right));
            float limit = peak > OUTPUT_CEILING ? OUTPUT_CEILING / peak : 1f;
            // Share attenuation between channels to preserve their balance.
            limiterGain = Math.min(limit, limiterGain + (1f - limiterGain) * limiterRelease);
            left *= limiterGain;
            right *= limiterGain;
            output[i] = (short) Math.round(left);
            output[i + 1] = (short) Math.round(right);
            meterPeak = Math.max(meterPeak, peak * limiterGain);
            meterEnergy += (double) left * left + (double) right * right;
        }
        meterFrames += output.length / 2;
        if (meterFrames >= sampleRate / 8) {
            outputPeak = meterPeak / 32768f;
            outputRms = (float) (Math.sqrt(meterEnergy / (2 * meterFrames)) / 32768);
            meterFrames = 0;
            meterPeak = 0;
            meterEnergy = 0;
        }
    }

    private void advanceMotionClocks() {
        for (int index = 0; index < heads.length; index++) {
            Head head = heads[index];
            if (!head.loop || head.motion == null || head.motion.clock == null) continue;
            MotionClock clock = head.motion.clock;
            boolean alreadyAdvanced = false;
            for (int earlier = 0; earlier < index; earlier++) {
                Head other = heads[earlier];
                if (other.loop && other.motion != null && other.motion.clock == clock) {
                    alreadyAdvanced = true;
                    break;
                }
            }
            if (!alreadyAdvanced) clock.phase = wrap(clock.phase + BLOCK * motionStep(clock.durationMs));
        }
    }

    private double motionStep(int durationMs) { return 1000.0 / (sampleRate * (double) durationMs); }

    private static float glide(float value, float target) {
        return Math.abs(target - value) < .001f ? target : value + (target - value) * .22f;
    }

    private static float smoothing(int rate, int milliseconds) {
        return (float) -Math.expm1(-1000.0 / (rate * milliseconds));
    }

    boolean auditionTail() {
        for (Head head : heads) if (head.auditioning) return true;
        return false;
    }

    boolean effectTail() { return effects.hasTail(); }
    void clearEffectTails() { effects.clearTails(); }

    private static boolean isAudition(Head head, boolean transport) {
        return !transport || (head.settings.mode != NoutPlayback.Mode.PULSAR
                && head.rate == 0 && (head.radialHeld || head.auditioning));
    }

    private static boolean canUseTap(Head head, boolean anySolo) {
        return !head.mute && (!anySolo || head.solo)
                && head.mode == head.settings.mode && head.settings.loopOptions() == 0
                && head.seekRemaining == 0
                && (head.mode == NoutPlayback.Mode.LOOP || head.mode == NoutPlayback.Mode.GRAINS);
    }

    private boolean canOwnHead(int index, Head head) {
        if (head.loopOptions != 0 || head.rate == 0 || head.auditioning || head.auditionCue
                || head.angularHeld || head.radialHeld || head.scrubbing) return false;
        if (head.mode == NoutPlayback.Mode.LOOP) {
            return head.touchMix == 0 && head.scrubHoldFrames == 0
                    && ((nativeMotionMask >> (index * 2)) & 2) == 0;
        }
        return !head.grainCuePending && !head.waveHandSeek && head.previewRemaining == 0;
    }

    private void stageMotion(int index, Head head, boolean audition) {
        Motion motion = !audition && head.loop ? head.motion : null;
        if (motion == null) return;
        boolean radial = motion.radii != null && !head.radialHeld;
        boolean angular = motion.angles != null && !head.angularHeld;
        if (!radial && !angular) return;
        nativeMotionMask |= ((radial ? 1 : 0) | (angular ? 2 : 0)) << (index * 2);
        double phase = motion.clock == null ? head.motionPhase : motion.clock.phase;
        double step = motionStep(motion.durationMs);
        int base = index * BLOCK * 2;
        for (int frame = 0; frame < BLOCK; frame++, base += 2) {
            if (radial) nativeMotion[base] = motion.radiusAt(phase);
            if (angular) nativeMotion[base + 1] = motion.angleAt(phase);
            phase = wrap(phase + step);
        }
        blockMotionEnd[index] = phase;
    }

    private void setAudition(Head head, boolean audition) {
        if (head.auditioning == audition) return;
        head.auditioning = audition;
        resetPulsar(head);
        head.events.reset();
        head.audition.reset();
        head.cueWaves();
        head.waveHandSeek = head.grainCuePending = false;
        head.formantMask = head.seekRemaining = head.previewRemaining = 0;
        head.touchMix = 0;
        head.resetStretch();
        if (audition) {
            head.previewRadius = head.radialHeld ? head.manualRadius : head.radius;
            System.arraycopy(head.phase, 0, head.previewPhase, 0, COUNT);
        }
    }

    private static void resetPulsar(Head head) {
        head.pulsar.reset();
        head.pulsarReset++;
    }

    private void cueAudition(Head head) {
        if (head.mode == NoutPlayback.Mode.LOOP) {
            System.arraycopy(head.previewPhase, 0, head.beforeSeek, 0, COUNT);
            head.seekRemaining = seekFrames;
        } else if (head.mode == NoutPlayback.Mode.WAVESETS) head.cueWaves();
        else if (head.mode == NoutPlayback.Mode.GRAINS) head.events.cue();
        Arrays.fill(head.previewPhase, head.handAngle);
    }

    private static void applyLoopOptions(Head head, int options) {
        head.loopOptions = options;
        if ((options & NoutPlayback.FIT_RINGS) != 0) {
            Arrays.fill(head.phase, head.phase[0]);
            Arrays.fill(head.previewPhase, head.previewPhase[0]);
            Arrays.fill(head.beforeSeek, head.beforeSeek[0]);
        }
        head.resetStretch();
    }

    private void renderHead(int index, Head head, boolean anySolo, boolean audition, boolean touched,
                            boolean transport, HeadTaps taps) {
        setAudition(head, audition);
        if (audition && head.auditionCue && head.angularHeld
                && (head.mode != NoutPlayback.Mode.LOOP || !performance.high)) {
            cueAudition(head);
        }
        head.auditionCue = false;
        double[] phase = audition ? head.previewPhase : head.phase;
        float radius = head.radius;
        NoutPlayback.Settings settings = head.settings;
        int loopOptions = settings.loopOptions();
        boolean enabled = !head.mute && (!anySolo || head.solo);
        Motion motion = !audition && head.loop ? head.motion : null;
        boolean moveRadius = motion != null && motion.radii != null && !head.radialHeld;
        boolean moveAngle = motion != null && motion.angles != null && !head.angularHeld;
        int motionBase = index * BLOCK * 2;
        MotionClock groupClock = motion == null ? null : motion.clock;
        double motionPhase = groupClock == null ? head.motionPhase : groupClock.phase;
        double motionStep = moveRadius || moveAngle || groupClock != null ? motionStep(motion.durationMs) : 0;
        int grainLength = sampleRate * settings.size / 1000;
        int density = grainDensity(settings);
        int grainInterval = sampleRate / density;
        boolean grainMakeup = performance.high && (head.mode == NoutPlayback.Mode.GRAINS
                || settings.mode == NoutPlayback.Mode.GRAINS);
        float grainGain = NoutPlayback.grainGain(grainLength, grainInterval, settings.grainWindow, grainMakeup);
        float pulsarMakeup = performance.high && settings.mode == NoutPlayback.Mode.PULSAR
                ? head.pulsar.makeupGain(settings.pulsar, pulsarOverlap) : 1f;
        float targetRadius = audition ? head.previewRadius : head.manualRadius;
        int firstReaderFrame = -1, lastReaderFrame = -1;
        boolean nativeReader = taps != null && taps.nativeReader(head.mode);
        boolean nativeLoop = performance.high && taps != null && taps.nativeLoopReader(samples);
        for (int frame = 0; frame < BLOCK; frame++) {
            float target = !moveRadius ? targetRadius : performance.high
                    ? nativeMotion[motionBase + frame * 2] : motion.radiusAt(motionPhase);
            radius += (target - radius) * spatialSlew;
            head.speed += (head.rate - head.speed) * clockSlew;
            head.panLeft += (head.targetLeft - head.panLeft) * clockSlew;
            head.panRight += (head.targetRight - head.panRight) * clockSlew;
            boolean switching = head.mode != settings.mode || head.loopOptions != loopOptions;
            if (switching && head.gain < .0005f) {
                if (firstReaderFrame >= 0) {
                    finishReader(taps, index, head, firstReaderFrame, lastReaderFrame + 1, phase);
                    firstReaderFrame = lastReaderFrame = -1;
                }
                head.mode = settings.mode;
                if (head.mode.isExciter()) {
                    head.exciterReset++;
                    head.visual.feedback = head.visual.fissure = 0;
                }
                nativeReader = taps != null && taps.nativeReader(head.mode);
                applyLoopOptions(head, loopOptions);
                switching = false;
                resetPulsar(head);
                head.events.reset();
                head.audition.reset();
                head.touchMix = 0;
                head.previewRemaining = head.formantMask = 0;
                head.grainCuePending = head.waveHandSeek = false;
                head.cueWaves();
                resetMotionAudition(head);
            }
            boolean loopEngine = head.mode == NoutPlayback.Mode.LOOP;
            boolean scratch = loopEngine && (head.angularHeld || moveAngle)
                    && (performance.high || !audition);
            if (scratch && !head.scrubbing && !head.angularHeld) {
                System.arraycopy(head.phase, 0, head.beforeSeek, 0, COUNT);
                head.seekRemaining = 0;
                if (performance.high) {
                    if (firstReaderFrame >= 0) {
                        finishReader(taps, index, head, firstReaderFrame, lastReaderFrame + 1, phase);
                        firstReaderFrame = lastReaderFrame = -1;
                    }
                    beginScrub(head, (float) phase[Math.round(radius)]);
                }
            }
            head.scrubbing = scratch;
            float motionAngle = !moveAngle ? -1f : performance.high
                    ? nativeMotion[motionBase + frame * 2 + 1] : motion.angleAt(motionPhase);
            boolean wavesetEngine = head.mode == NoutPlayback.Mode.WAVESETS;
            boolean formantEngine = head.mode == NoutPlayback.Mode.FORMANT;
            boolean pulsarEngine = head.mode == NoutPlayback.Mode.PULSAR;
            boolean exciter = head.mode.isExciter();
            if (moveAngle && !wavesetEngine && !head.grainCuePending) {
                if (loopEngine && performance.high) targetMotionScrub(head, motionAngle);
                else if (loopEngine) renderMotionAudition(head, radius, motionAngle);
                else Arrays.fill(head.phase, motionAngle);
                if (loopEngine && !performance.high) Arrays.fill(head.phase, motionAngle);
            }
            if (motionStep > 0) motionPhase = wrap(motionPhase + motionStep);

            boolean running = audition || head.rate != 0 || head.angularHeld || pulsarEngine || exciter;
            boolean preview = !loopEngine && (head.previewRemaining > 0 || head.grainCuePending || head.waveHandSeek);
            boolean sounding = audition ? touched : (running || scratch || preview);
            float level = enabled && !switching && sounding ? head.level : 0;
            head.gain += (level - head.gain) * clockSlew;
            int destination = frame * 2;
            boolean fit = (head.loopOptions & NoutPlayback.FIT_RINGS) != 0;
            double speed = performance.high && loopEngine && !transport
                    ? 0 : audition && head.rate == 0 ? 1 : head.speed;
            if (loopEngine) {
                if (performance.high) {
                    updateScrub(head, scratch);
                    if (scratch) {
                        Arrays.fill(phase, head.scrubPhase);
                        if (audition) Arrays.fill(head.phase, head.scrubPhase);
                    }
                    if (nativeLoop && (head.loopOptions != 0 || scratch || head.touchMix != 0
                            || head.seekRemaining > 0 || firstReaderFrame >= 0)) {
                        if (firstReaderFrame < 0) firstReaderFrame = frame;
                        lastReaderFrame = frame;
                        stageLoopReader(frame, head, scratch ? head.beforeSeek : phase, radius, speed);
                    } else renderLoop(head, phase, radius, head.gain, fit, speed, destination, scratch);
                } else {
                    head.touchMix += ((scratch ? 1f : 0f) - head.touchMix) * clockSlew;
                    renderLoopLegacy(head, phase, radius, head.gain * (1f - head.touchMix),
                            fit, speed, destination);
                    if (head.touchMix > .0001f) {
                        renderVoices(head, head.audition, head.gain * head.touchMix, destination);
                    }
                }
            } else if (wavesetEngine) {
                if (running || preview) {
                    boolean handCue = !audition && (head.angularHeld || head.waveHandSeek);
                    float angle = handCue ? head.handAngle : motionAngle;
                    boolean stopped = !audition && head.rate == 0;
                    double waveSpeed = head.rate == 0 ? 1 : head.speed;
                    float fade = stopped && !head.angularHeld
                            ? Math.min(1f, head.previewRemaining / (float) seekFrames) : 1f;
                    if (nativeReader) {
                        if (firstReaderFrame < 0) firstReaderFrame = frame;
                        lastReaderFrame = frame;
                        updateWaveCue(head, angle);
                        int mask = blendedRings(radius);
                        stageReader(frame, head, phase, radius, head.gain * fade, waveSpeed, angle,
                                mask & ~head.waveMask);
                        head.waveMask = mask;
                    } else {
                        renderWavesets(head, phase, settings, radius, angle, waveSpeed, head.gain * fade, destination);
                    }
                }
            } else if (formantEngine) {
                float fade = !audition && head.rate == 0 && !head.angularHeld
                        ? Math.min(1f, head.previewRemaining / (float) seekFrames) : 1f;
                float gain = head.gain * fade;
                if ((running || preview) && gain > .00001f) {
                    if (nativeReader) {
                        if (firstReaderFrame < 0) firstReaderFrame = frame;
                        lastReaderFrame = frame;
                        int mask = blendedRings(radius);
                        stageReader(frame, head, phase, radius, gain, 0, 0, mask & ~head.formantMask);
                        head.formantMask = mask;
                    } else {
                        renderFormant(head, phase, radius, gain, destination);
                    }
                } else head.formantMask = 0;
            } else if (exciter) {
                if (nativeReader) {
                    if (firstReaderFrame < 0) firstReaderFrame = frame;
                    lastReaderFrame = frame;
                    float angle = head.angularHeld ? head.handAngle : motionAngle;
                    int gesture = head.angularHeld || head.radialHeld ? 1 : moveAngle || moveRadius ? 2 : 0;
                    int event = head.exciterGate.advance(sampleRate, radius, angle, gesture,
                            settings.exciterBase(head.mode), settings.exciterThreshold(head.mode),
                            head.exciterEvent, !switching && enabled && (transport || touched));
                    stageReader(frame, head, phase, radius, head.gain, head.exciterGate.motion(), angle, event);
                    head.exciterEvent = 0;
                }
            } else if (pulsarEngine) {
                head.pulsarMakeup += (pulsarMakeup - head.pulsarMakeup) * clockSlew;
                float gain = head.gain * head.pulsarMakeup;
                if (head.gain >= .00001f) {
                    if (nativeReader) {
                        if (firstReaderFrame < 0) firstReaderFrame = frame;
                        lastReaderFrame = frame;
                        stageReader(frame, head, phase, radius, gain, level > 0 ? 1 : 0, 0, 0);
                    } else {
                        head.pulsar.tick(samples, phase, radius, FADE, settings.pulsar, sourceGain, sourceStep, frame,
                                pulsarOverlap, level > 0);
                        headMix[destination] += head.pulsar.left * gain * head.panLeft;
                        headMix[destination + 1] += head.pulsar.right * gain * head.panRight;
                    }
                }
            } else {
                if (head.grainCuePending || (running && head.events.remaining-- <= 0)) {
                    launchGrain(head, phase, radius, settings, grainLength, grainGain);
                    head.events.remaining = head.events.nextInterval(grainInterval, settings.scatter) - 1;
                    head.grainCuePending = false;
                    if (head.rate == 0) head.previewRemaining = grainLength;
                }
                renderVoices(head, head.events, head.gain, destination);
            }
            if (head.previewRemaining > 0) head.previewRemaining--;

            boolean frozen = pulsarEngine ? settings.pulsar.hold
                    : formantEngine ? settings.formantFreeze : !loopEngine && settings.freeze;
            boolean pausedTape = performance.high && loopEngine && !transport;
            boolean advanceClock = !pausedTape && (!performance.high || !scratch)
                    && (audition || !head.angularHeld)
                    && !moveAngle && !wavesetEngine && !frozen;
            if (advanceClock || scratch || head.seekRemaining > 0) {
                for (int ring = 0; ring < COUNT; ring++) {
                    double increment = (formantEngine || pulsarEngine ? sourceAdvance[ring] : advance[fit ? 0 : ring]) * speed;
                    if (advanceClock) phase[ring] = wrap(phase[ring] + increment);
                    if (scratch || head.seekRemaining > 0) {
                        head.beforeSeek[ring] = wrap(head.beforeSeek[ring] + increment);
                    }
                }
            }
            if (head.seekRemaining > 0) head.seekRemaining--;
        }
        if (firstReaderFrame >= 0) finishReader(taps, index, head, firstReaderFrame, lastReaderFrame + 1, phase);
        if (!audition && groupClock == null) head.motionPhase = motionPhase;
        head.radius = radius;
        publish(head);
        if (audition && !touched && head.gain < .0001f) {
            head.gain = 0f;
            setAudition(head, false);
        }
        int ring = Math.round(radius);
        if (head.mode == NoutPlayback.Mode.GRAINS) {
            head.grainDensity = density;
            head.visual.publishGrains(head.events);
        } else if (head.mode == NoutPlayback.Mode.WAVESETS) {
            if ((head.waveMask & (1 << ring)) == 0) head.visual.waves = 0;
            else if (!nativeReader) head.visual.waves = head.waves[ring].visual(ring);
        } else if (head.mode == NoutPlayback.Mode.FORMANT) {
            if ((head.formantMask & (1 << ring)) == 0) head.visual.formant = 0;
            else if (!nativeReader) head.visual.formant = head.formants[ring].visual;
        } else if (head.mode == NoutPlayback.Mode.PULSAR) {
            if (head.gain < .00001f) {
                resetPulsar(head);
                head.visual.pulsar = 0;
            } else if (!nativeReader) head.visual.pulsar = head.pulsar.visual();
        }
    }

    private void stageReader(int frame, Head head, double[] phase, float radius, float gain,
                             double speed, float angle, int joining) {
        int offset = frame * READER_FRAME_FIELDS;
        readerFrames[offset++] = radius;
        readerFrames[offset++] = gain;
        readerFrames[offset++] = head.panLeft;
        readerFrames[offset++] = head.panRight;
        readerFrames[offset++] = speed;
        readerFrames[offset++] = angle;
        readerFrames[offset++] = joining;
        System.arraycopy(phase, 0, readerFrames, offset, COUNT);
    }

    private void stageLoopReader(int frame, Head head, double[] phase, float radius, double speed) {
        int offset = LOOP_HEADER_FIELDS + frame * LOOP_FRAME_FIELDS;
        loopFrames[offset++] = radius;
        loopFrames[offset++] = head.gain * (1f - head.touchMix);
        loopFrames[offset++] = head.panLeft;
        loopFrames[offset++] = head.panRight;
        loopFrames[offset++] = speed;
        loopFrames[offset++] = head.seekRemaining / (float) seekFrames;
        loopFrames[offset++] = head.gain * head.touchMix;
        loopFrames[offset++] = head.scrubPhase;
        loopFrames[offset++] = head.scrubVelocity;
        System.arraycopy(phase, 0, loopFrames, offset, COUNT);
        System.arraycopy(head.beforeSeek, 0, loopFrames, offset + COUNT, COUNT);
    }

    private void finishReader(HeadTaps taps, int index, Head head, int first, int end, double[] phase) {
        if (head.mode == NoutPlayback.Mode.LOOP) {
            int offset = 0;
            for (int ring = 0; ring < COUNT; ring++) {
                loopFrames[offset++] = joinStart[ring];
                loopFrames[offset++] = joinStep[ring];
                loopFrames[offset++] = sourceGain[ring];
                loopFrames[offset++] = sourceStep[ring];
                loopFrames[offset++] = advance[ring];
            }
            loopFrames[offset++] = duckStart;
            loopFrames[offset] = duckStep;
            taps.renderLoopReader(index, head, first, end, outputFrame, loopFrames, headMix);
            return;
        }
        long visual = taps.renderReader(index, head, first, end, readerFrames, phase,
                sourceGain, sourceStep, pulsarOverlap, headMix);
        switch (head.mode) {
            case PULSAR: head.visual.pulsar = visual; break;
            case FEEDBACK: head.visual.feedback = (int) visual; break;
            case FISSURE: head.visual.fissure = (int) visual; break;
            case FORMANT: head.visual.formant = (int) visual; break;
            case WAVESETS: head.visual.waves = visual; break;
            default: break;
        }
    }

    private static int blendedRings(float radius) {
        int inner = (int) radius;
        int mask = 1 << inner;
        if (inner + 1 < COUNT && (int) ((radius - inner) * FADE_TABLE_SIZE) > 0) mask |= 1 << (inner + 1);
        return mask;
    }

    int nativeGrainLimit() { return grainLimit; }

    private int grainDensity(NoutPlayback.Settings settings) {
        return Math.min(settings.density, Math.max(4, grainLimit / settings.size));
    }

    private void renderMotionAudition(Head head, float radius, float angle) {
        if (head.motionAuditionWait-- > 0) return;
        head.motionAuditionWait = sampleRate / 60 - 1;
        float delta = angleDelta(angle - head.lastMotionAngle);
        if (head.lastMotionAngle < 0 || Math.abs(delta) > .0008f
                || Math.abs(radius - head.lastMotionRadius) > .006f) {
            launchAudition(head, radius, angle, delta < 0 ? -1 : 1);
            head.lastMotionAngle = angle;
            head.lastMotionRadius = radius;
        }
    }

    private void targetMotionScrub(Head head, float angle) {
        angle = (float) wrap(angle);
        float velocity = head.scrubTargetValid
                ? angleDelta(angle - head.scrubTarget) * sampleRate : 0;
        head.scrubTarget = angle;
        head.scrubTargetVelocity = Math.max(-8f, Math.min(8f, velocity));
        head.scrubVelocityDriven = true;
        head.scrubPositionServo = true;
        head.scrubHoldFrames = 0;
        head.scrubTargetValid = true;
    }

    private void updateScrub(Head head, boolean active) {
        if (head.scrubHoldFrames > 0) head.scrubHoldFrames--;
        float desired = 0;
        if (active) {
            if (head.scrubVelocityDriven || head.scrubHoldFrames > 0) {
                desired = head.scrubTargetVelocity;
            }
            if (head.scrubPositionServo) {
                float error = angleDelta(head.scrubTarget - (float) head.scrubPhase);
                desired += error * 18f;
            }
            desired = Math.max(-8f, Math.min(8f, desired));
        }
        float slew = desired * head.scrubVelocity < 0
                || Math.abs(desired) > Math.abs(head.scrubVelocity)
                ? scrubVelocityAttack : scrubVelocityBrake;
        head.scrubVelocity += (desired - head.scrubVelocity) * slew;
        head.scrubPhase = wrap(head.scrubPhase + head.scrubVelocity / sampleRate);
        if (active && Math.abs(head.scrubVelocity) < .00001f
                && Math.abs(angleDelta(head.scrubTarget - (float) head.scrubPhase)) < .000001f) {
            head.scrubPhase = head.scrubTarget;
            head.scrubVelocity = 0;
        }
        float target = active ? 1f : 0f;
        float mixSlew = active ? scrubMixAttack : scrubMixRelease;
        head.touchMix += (target - head.touchMix) * mixSlew;
        if (!active && head.touchMix < .00001f) {
            head.touchMix = 0;
            head.scrubVelocity = 0;
        }
    }

    private static void resetMotionAudition(Head head) {
        head.lastMotionAngle = -1;
        head.lastMotionRadius = -1;
        head.motionAuditionWait = 0;
    }

    private void renderLoopLegacy(Head head, double[] phase, float radius, float gain, boolean fit,
                                  double speed, int destination) {
        if (gain < .00001f) return;
        int inner = (int) radius;
        int fraction = (int) ((radius - inner) * FADE_TABLE_SIZE);
        float fade = head.seekRemaining / (float) seekFrames;
        readLoopTap(head, phase, inner, FADE[FADE_TABLE_SIZE - fraction] * gain,
                fade, fit, speed, destination);
        if (fraction > 0 && inner + 1 < COUNT) {
            readLoopTap(head, phase, inner + 1, FADE[fraction] * gain,
                    fade, fit, speed, destination);
        }
    }

    private void renderLoop(Head head, double[] phase, float radius, float gain, boolean fit, double speed,
                            int destination, boolean scratch) {
        if (gain < .00001f) return;
        int inner = (int) radius;
        int fraction = (int) ((radius - inner) * FADE_TABLE_SIZE);
        float fade = head.seekRemaining / (float) seekFrames;
        float normalGain = gain * (1f - head.touchMix);
        if (normalGain >= .00001f) {
            double[] normalPhase = scratch ? head.beforeSeek : phase;
            readLoopTap(head, normalPhase, inner, FADE[FADE_TABLE_SIZE - fraction] * normalGain,
                    fade, fit, speed, destination);
            if (fraction > 0 && inner + 1 < COUNT) {
                readLoopTap(head, normalPhase, inner + 1, FADE[fraction] * normalGain,
                        fade, fit, speed, destination);
            }
        }
        renderLoopScrub(head, radius, gain, destination);
    }

    private void renderLoopScrub(Head head, float radius, float gain, int destination) {
        float scrubGain = gain * head.touchMix;
        if (scrubGain < .00001f) return;
        int inner = (int) radius;
        int fraction = (int) ((radius - inner) * FADE_TABLE_SIZE);
        readScrubTap(head, inner, FADE[FADE_TABLE_SIZE - fraction] * scrubGain, destination);
        if (fraction > 0 && inner + 1 < COUNT) {
            readScrubTap(head, inner + 1, FADE[fraction] * scrubGain, destination);
        }
    }

    private void updateWaveCue(Head head, float angle) {
        if (head.waveSeekWait > 0) head.waveSeekWait--;
        // Honor the final pointer location even if release falls inside the seek interval.
        boolean finalCue = head.waveHandSeek && !head.angularHeld;
        if (angle >= 0 && (finalCue || (head.waveSeekWait == 0
                && (head.waveAnchor < 0 || Math.abs(angleDelta(angle - head.waveAnchor)) >= .004f)))) {
            head.waveSeekWait = sampleRate / 80;
            head.waveAnchor = angle;
            head.waveMask = 0;
            head.waveHandSeek = false;
        }
    }

    private void renderWavesets(Head head, double[] phase, NoutPlayback.Settings settings, float radius, float angle,
                                double speed, float gain, int destination) {
        updateWaveCue(head, angle);
        int inner = (int) radius;
        int fraction = (int) ((radius - inner) * FADE_TABLE_SIZE);
        int mask = 1 << inner;
        readWavesetTap(head, phase, settings, inner, angle, speed, gain * FADE[FADE_TABLE_SIZE - fraction], destination);
        if (fraction > 0 && inner + 1 < COUNT) {
            readWavesetTap(head, phase, settings, inner + 1, angle, speed, gain * FADE[fraction], destination);
            mask |= 1 << (inner + 1);
        }
        head.waveMask = mask;
    }

    private void readWavesetTap(Head head, double[] phase, NoutPlayback.Settings settings, int ring, float angle, double speed,
                                float gain, int destination) {
        NoutWavesets.Reader reader = head.waves[ring];
        boolean joining = (head.waveMask & (1 << ring)) == 0;
        if (joining) reader.cue();
        reader.tick(samples[ring], settings, joining && angle >= 0 ? angle : phase[ring],
                waveAdvance[ring] * speed, sampleRate);
        phase[ring] = reader.position();
        gain *= sourceGain[ring] + sourceStep[ring] * (destination / 2);
        headMix[destination] += reader.left * gain * head.panLeft;
        headMix[destination + 1] += reader.right * gain * head.panRight;
    }

    private void renderFormant(Head head, double[] phase, float radius, float gain, int destination) {
        int inner = (int) radius;
        int fraction = (int) ((radius - inner) * FADE_TABLE_SIZE);
        int mask = 1 << inner;
        readFormant(head, phase, inner, gain * FADE[FADE_TABLE_SIZE - fraction], destination);
        if (fraction > 0 && inner + 1 < COUNT) {
            readFormant(head, phase, inner + 1, gain * FADE[fraction], destination);
            mask |= 1 << (inner + 1);
        }
        head.formantMask = mask;
    }

    private void readFormant(Head head, double[] phase, int ring, float gain, int destination) {
        NoutFormant.Reader reader = head.formants[ring];
        if ((head.formantMask & (1 << ring)) == 0) reader.reset();
        reader.tick(samples[ring], phase[ring], head.formant);
        gain *= sourceGain[ring] + sourceStep[ring] * (destination / 2);
        headMix[destination] += reader.left * gain * head.panLeft;
        headMix[destination + 1] += reader.right * gain * head.panRight;
    }

    private void readLoopTap(Head head, double[] phase, int ring, float gain, float fade, boolean fit,
                             double speed, int destination) {
        if (!performance.high && head.scrubbing) {
            readRing(ring, head.beforeSeek[ring], gain, head.panLeft, head.panRight, destination);
            return;
        }
        boolean lock = (head.loopOptions & NoutPlayback.PITCH_LOCK) != 0;
        if (fade == 0 && speed != 0 && (lock || (fit && ring != 0))) {
            double pitchStep = advance[ring] * (lock ? Math.copySign(1, speed) : speed);
            double clockStep = advance[fit ? 0 : ring] * speed;
            int frame = destination / 2;
            NoutStretch.Reader reader = head.stretch[ring];
            reader.begin(samples[ring], joinStart[ring] + joinStep[ring] * frame, phase[ring],
                    pitchStep, clockStep, stretchHop, outputFrame + frame);
            if (reader.outgoing == reader.incoming) {
                readRing(ring, reader.incoming, gain, head.panLeft, head.panRight, destination);
            } else {
                readRing(ring, reader.outgoing, gain * (1 - reader.blend), head.panLeft, head.panRight, destination);
                readRing(ring, reader.incoming, gain * reader.blend, head.panLeft, head.panRight, destination);
            }
            reader.advance(pitchStep);
            return;
        }
        readRing(ring, phase[ring], gain * (1 - fade), head.panLeft, head.panRight, destination);
        if (fade > 0) readRing(ring, head.beforeSeek[ring], gain * fade, head.panLeft, head.panRight, destination);
    }

    private void readScrubTap(Head head, int ring, float gain, int destination) {
        if (gain < .00001f) return;
        int frame = destination / 2;
        gain *= sourceGain[ring] + sourceStep[ring] * frame;
        NoutWave.Sample sample = samples[ring];
        float width = joinStart[ring] + joinStep[ring] * frame;
        double span = (double) sample.frames - width;
        double position = width + head.scrubPhase * span;
        boolean wrapEdge = width == 0;
        float left = cubicSample(sample, position, 0, wrapEdge);
        float right = sample.channels == 1 ? left : cubicSample(sample, position, 1, wrapEdge);
        if (width > 0 && position >= span) {
            double prefix = position - span;
            float nextLeft = cubicSample(sample, prefix, 0, false);
            float nextRight = sample.channels == 1 ? nextLeft : cubicSample(sample, prefix, 1, false);
            float t = (float) (prefix / width);
            float blend = t * t * (3 - 2 * t);
            left += (nextLeft - left) * blend;
            right += (nextRight - right) * blend;
            float duckAmount = duckStart + duckStep * frame;
            gain *= 1 - duckAmount * (4 * t * (1 - t));
        }

        float ratio = Math.abs(head.scrubVelocity) * sample.frames / sample.rate;
        float filter = ratio <= 1f ? 1f : Math.min(1f, 1.8f / ratio);
        head.scrubFilterL[ring] += (left - head.scrubFilterL[ring]) * filter;
        head.scrubFilterR[ring] += (right - head.scrubFilterR[ring]) * filter;
        headMix[destination] += head.scrubFilterL[ring] * gain * head.panLeft;
        headMix[destination + 1] += head.scrubFilterR[ring] * gain * head.panRight;
    }

    private static float cubicSample(NoutWave.Sample sample, double position, int channel, boolean wrapEdge) {
        int frame = (int) position;
        float fraction = (float) (position - frame);
        float a = sampleAt(sample, frame - 1, channel, wrapEdge);
        float b = sampleAt(sample, frame, channel, wrapEdge);
        float c = sampleAt(sample, frame + 1, channel, wrapEdge);
        float d = sampleAt(sample, frame + 2, channel, wrapEdge);
        float slope = .5f * (c - a);
        float curve = a - 2.5f * b + 2f * c - .5f * d;
        float cubic = .5f * (d - a) + 1.5f * (b - c);
        float value = ((cubic * fraction + curve) * fraction + slope) * fraction + b;
        return Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, value));
    }

    private static float sampleAt(NoutWave.Sample sample, int frame, int channel, boolean wrapEdge) {
        if (frame < 0) frame = wrapEdge ? frame + sample.frames : 0;
        if (frame >= sample.frames) frame = wrapEdge ? frame - sample.frames : sample.frames - 1;
        return sample.pcm[frame * sample.channels + channel];
    }

    private NoutPlayback.Voice startVoice(NoutPlayback playback, float radius, int length, float gain) {
        int inner = (int) radius;
        int outer = Math.min(COUNT - 1, inner + 1);
        int fraction = (int) ((radius - inner) * FADE_TABLE_SIZE);
        return playback.launch(inner, outer, FADE[FADE_TABLE_SIZE - fraction] * gain, FADE[fraction] * gain, length);
    }

    private void launchAudition(Head head, float radius, float phase, int direction) {
        NoutPlayback.Voice voice = startVoice(head.audition, radius, sampleRate / 26, .75f);
        voice.a = voice.b = wrap(phase);
        voice.advanceA = advance[voice.inner] * direction;
        voice.advanceB = advance[voice.outer] * direction;
    }

    private void launchGrain(Head head, double[] phase, float radius, NoutPlayback.Settings settings, int length, float gain) {
        NoutPlayback.Voice voice = startVoice(head.events, radius, length, gain);
        voice.window = settings.grainWindow;
        float offset = (head.events.random() * 2 - 1) * settings.spray / 100f;
        int direction = head.rate < 0 ? -1 : 1;
        if (settings.reverse > 0 && head.events.random() * 100 < settings.reverse) direction = -direction;
        if (settings.spread > 0) {
            int pan = panIndex((head.events.random() * 2 - 1) * settings.spread / 100f);
            voice.left = FADE[FADE_TABLE_SIZE - pan] * 1.41421356f;
            voice.right = FADE[pan] * 1.41421356f;
        }
        voice.a = wrap(phase[voice.inner] + offset);
        voice.b = wrap(phase[voice.outer] + offset);
        voice.advanceA = advance[voice.inner] * direction * head.pitchRatio;
        voice.advanceB = advance[voice.outer] * direction * head.pitchRatio;
    }

    private static int panIndex(float pan) { return Math.round((pan + 1) * FADE_TABLE_SIZE / 2); }

    private void renderVoices(Head head, NoutPlayback playback, float gain, int destination) {
        for (NoutPlayback.Voice voice : playback.voices) {
            if (!voice.active()) continue;
            if (gain >= .00001f) {
                float weight = gain * voice.envelope();
                float left = head.panLeft * voice.left, right = head.panRight * voice.right;
                readRing(voice.inner, voice.a, weight * voice.innerGain, left, right, destination);
                if (voice.outerGain > 0) readRing(voice.outer, voice.b, weight * voice.outerGain, left, right, destination);
            }
            voice.a = wrap(voice.a + voice.advanceA);
            voice.b = wrap(voice.b + voice.advanceB);
            voice.age++;
        }
    }

    private void readRing(int ring, double phase, float gain, float left, float right, int destination) {
        if (gain < .00001f) return;
        int frame = destination / 2;
        gain *= sourceGain[ring] + sourceStep[ring] * frame;
        NoutWave.Sample sample = samples[ring];
        float width = joinStart[ring] + joinStep[ring] * frame;
        double span = (double) sample.frames - width;
        // The prefix consumed by the overlap becomes the new loop origin.
        // Both sides of the wrap then approach the same source sample.
        double position = width + phase * span;
        int index = Math.min(sample.frames - 1, (int) position);
        int a = index * sample.channels;
        int b = index + 1 < sample.frames ? a + sample.channels : (width == 0 ? 0 : a);
        float fraction = (float) (position - index);
        short[] pcm = sample.pcm;
        float l = pcm[a] + (pcm[b] - pcm[a]) * fraction;
        float r = sample.channels == 1 ? l : pcm[a + 1] + (pcm[b + 1] - pcm[a + 1]) * fraction;
        if (width > 0 && position >= span) {
            double prefix = position - span;
            int at = (int) prefix;
            int c = at * sample.channels, d = c + sample.channels;
            float u = (float) (prefix - at);
            float nextL = pcm[c] + (pcm[d] - pcm[c]) * u;
            float nextR = sample.channels == 1 ? nextL : pcm[c + 1] + (pcm[d + 1] - pcm[c + 1]) * u;
            float t = (float) (prefix / width);
            float blend = t * t * (3 - 2 * t);
            l += (nextL - l) * blend;
            r += (nextR - r) * blend;
            float duckAmount = duckStart + duckStep * frame;
            gain *= 1 - duckAmount * (4 * t * (1 - t));
        }
        headMix[destination] += l * gain * left;
        headMix[destination + 1] += r * gain * right;
    }

    static double wrap(double phase) {
        if (phase >= 0 && phase < 1) return phase;
        if (phase >= 1 && phase < 2) return phase - 1;
        if (phase >= -1 && phase < 0) return phase + 1;
        return phase - Math.floor(phase);
    }

    private static void publish(Head head) {
        long value = 0;
        for (int i = 0; i < 4; i++) {
            value |= ((long) (head.phase[i] * 65536) & 0xffffL) << (i * 16);
        }
        head.cursorEF = ((int) (head.phase[4] * 65536) & 0xffff)
                | (((int) (head.phase[5] * 65536) & 0xffff) << 16);
        head.cursor = value;
    }
}
