package com.s3g.nout;

import java.util.Arrays;

/** The audio thread owns the render state. Cursors are published for the deck. */
final class NoutEngine {
    static final int COUNT = 4;
    static final int BLOCK = 256;
    static final int HEAD_MIN_DB = -48, HEAD_MAX_DB = 0;
    static final int DEFAULT_JOIN_MS = 3, MAX_JOIN_MS = 250, MAX_SEAM_DUCK = 75;
    static final int OUTPUT_MIN_DB = -18, OUTPUT_MAX_DB = 18, OUTPUT_DEFAULT_DB = 12;
    private static final float[] DEFAULT_ANGLES = {.18f, .45f, .72f, .90f};
    private static final float OUTPUT_CEILING = 29_204f; // −1 dBFS
    private static final int FADE_TABLE_SIZE = 512;
    private static final float[] FADE = new float[FADE_TABLE_SIZE + 1];
    static {
        for (int i = 0; i < FADE.length; i++) {
            FADE[i] = (float) Math.sin(i * (Math.PI / 2) / FADE_TABLE_SIZE);
        }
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
        volatile float radius;
        double motionPhase;
        int seekRemaining;
        float manualRadius, previewRadius, speed, rate, gain;
        Motion motion;
        boolean loop, radialHeld, angularHeld, scrubbing, mute, solo;
        float level, touchMix, pitchRatio = 1f;
        float panLeft = 1f, panRight = 1f, targetLeft = 1f, targetRight = 1f;
        float lastMotionAngle = -1, lastMotionRadius = -1;
        int motionAuditionWait;
        final NoutPlayback events;
        final NoutPlayback audition;
        final NoutHeadVisual visual;
        final NoutWavesets.Reader[] waves = new NoutWavesets.Reader[COUNT];
        final NoutFormant.Reader[] formants = new NoutFormant.Reader[COUNT];
        final NoutFormant.Controls formant = new NoutFormant.Controls();
        int formantMask, waveMask, waveSeekWait, previewRemaining;
        float waveAnchor = -1, handAngle = -1;
        boolean waveHandSeek, grainCuePending, auditioning, auditionCue;
        void cueWaves() {
            waveMask = waveSeekWait = 0;
            waveAnchor = -1;
        }
        NoutPlayback.Settings settings = new NoutPlayback.Settings();
        NoutPlayback.Mode mode = NoutPlayback.Mode.LOOP;

        Head(int index) {
            level = amplitude(defaultHeadDb(index));
            events = new NoutPlayback(5, 1871 + index * 1217);
            visual = new NoutHeadVisual(events.voices.length);
            audition = new NoutPlayback(4, 2211 + index * 217);
            for (int ring = 0; ring < COUNT; ring++) {
                int seed = 6823 + index * 493 + ring * 1301;
                waves[ring] = new NoutWavesets.Reader(seed);
                formants[ring] = new NoutFormant.Reader(seed);
            }
        }

        float phaseOf(int layer) {
            return ((cursor >>> (layer * 16)) & 0xffffL) / 65536f;
        }
    }

    final Head[] heads = new Head[COUNT];
    private final NoutWave.Sample[] samples;
    private final double[] advance = new double[COUNT], waveAdvance = new double[COUNT];
    private final double[] sourceAdvance = new double[COUNT];
    private final float[] join = new float[COUNT], joinStart = new float[COUNT], joinStep = new float[COUNT];
    private int joinMs = DEFAULT_JOIN_MS;
    private float duckTarget, duck, duckStart, duckStep;
    private final float[] sourceGain = {1, 1, 1, 1};
    private final float[] sourceTarget = {1, 1, 1, 1};
    private final float[] sourceStep = new float[COUNT];
    private final float[] mix = new float[BLOCK * 2], routedMix = new float[BLOCK * 2];
    private float[] headMix = mix;
    private final NoutEffects effects = new NoutEffects();
    private int sampleRate, seekFrames;
    private float clockSlew, spatialSlew;
    private float outputTarget = amplitude(OUTPUT_DEFAULT_DB);
    private float outputGain = outputTarget;
    private float limiterGain = 1f, limiterRelease;
    private float meterPeak;
    private double meterEnergy;
    private int meterFrames;
    volatile float outputPeak, outputRms;

    NoutEngine(NoutWave.Sample[] samples) {
        this.samples = samples.clone();
        float[] rates = {1f, .5f, -.5f, .75f};
        for (int i = 0; i < COUNT; i++) {
            Head head = heads[i] = new Head(i);
            head.manualRadius = head.radius = i;
            head.rate = head.speed = rates[i];
            Arrays.fill(head.phase, defaultAngle(i));
            publish(head);
        }
        prepare(48_000);
    }

    int playbackBufferFrames(int compact, int rate) {
        int load = effects.processingWeight();
        for (Head head : heads) {
            if (head.settings.mode == NoutPlayback.Mode.FORMANT) load += 2;
            if (head.settings.mode == NoutPlayback.Mode.WAVESETS) load++;
        }
        if (load >= 6) return Math.max(compact, rate / 10);
        if (load >= 3) return Math.max(compact, rate / 12);
        return compact;
    }

    void prepare(int rate) {
        sampleRate = rate;
        effects.prepare(rate);
        seekFrames = Math.max(1, rate / 125);
        clockSlew = 220f / rate;
        spatialSlew = 160f / rate;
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
            head.mode = head.settings.mode;
            head.formantMask = 0;
            head.formant.set(head.settings, rate);
            head.auditioning = false;
            head.scrubbing = head.angularHeld && head.mode == NoutPlayback.Mode.LOOP;
            head.touchMix = head.scrubbing ? 1f : 0f;
            head.previewRemaining = 0;
            head.grainCuePending = head.waveHandSeek = false;
            head.panLeft = head.targetLeft;
            head.panRight = head.targetRight;
            resetMotionAudition(head);
            head.gain = 0;
            head.seekRemaining = 0;
        }
        for (int ring = 0; ring < COUNT; ring++) updateSample(ring, samples[ring]);
    }

    void updateSample(int ring, NoutWave.Sample sample) {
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
        head.rate = head.speed = rate;
        head.radialHeld = head.angularHeld = head.scrubbing = head.auditioning = head.auditionCue = false;
        head.touchMix = 0;
        head.motionPhase = 0;
        head.seekRemaining = head.previewRemaining = 0;
        head.handAngle = -1;
        head.formantMask = 0;
        head.visual.waves = 0;
        head.visual.formant = 0;
        head.grainCuePending = head.waveHandSeek = false;
        head.events.reset();
        head.audition.reset();
        head.cueWaves();
        resetMotionAudition(head);
        Arrays.fill(head.phase, wrap(phase));
        publish(head);
    }

    void move(int index, float radius, float phase, boolean hand, boolean angular, boolean activeAudio) {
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
            } else if (waves) {
                head.cueWaves();
                head.waveHandSeek = activeAudio;
                if (activeAudio && head.rate == 0) head.previewRemaining = sampleRate / 25;
            } else if (formant) {
                if (activeAudio && head.rate == 0) head.previewRemaining = sampleRate / 20;
            } else {
                head.events.cue();
                head.grainCuePending = activeAudio;
            }
        }
        if (phase >= 0) {
            phase = (float) wrap(phase);
            if (head.angularHeld) {
                head.handAngle = phase;
                head.auditionCue = true;
                if (loop && activeAudio && !head.auditioning && !(head.rate == 0 && head.radialHeld)) {
                    float delta = angleDelta(phase - (float) head.phase[Math.round(head.radius)]);
                    float blend = head.radialHeld ? head.manualRadius : head.radius;
                    launchAudition(head, blend, phase, delta < 0 ? -1 : 1);
                }
                if (waves) head.waveHandSeek = activeAudio;
            } else {
                System.arraycopy(head.phase, 0, head.beforeSeek, 0, COUNT);
                head.seekRemaining = activeAudio ? seekFrames : 0;
                head.events.cue();
                head.cueWaves();
                head.waveHandSeek = false;
            }
            if (!waves || !head.angularHeld || !activeAudio || head.auditioning || (head.rate == 0 && head.radialHeld)) {
                Arrays.fill(head.phase, phase);
                publish(head);
            }
        }
        if (wasAngular && !head.angularHeld) {
            if (loop) {
                // A very short tap can press and release before the next audio block.
                head.seekRemaining = activeAudio && head.touchMix < .01f ? seekFrames : 0;
            } else if ((waves || formant) && activeAudio && head.rate == 0) {
                head.previewRemaining = Math.max(head.previewRemaining, seekFrames);
            }
        }
    }

    void setRate(int head, float rate) { heads[head].rate = rate; }

    static int defaultHeadDb(int index) { return index == 0 ? -11 : -15; }

    void setMixer(int index, int db, int pan, boolean mute, boolean solo) {
        Head head = heads[index];
        head.level = amplitude(Math.max(HEAD_MIN_DB, Math.min(HEAD_MAX_DB, db)));
        int indexPan = panIndex(Math.max(-100, Math.min(100, pan)) / 100f);
        head.targetLeft = FADE[FADE_TABLE_SIZE - indexPan] * 1.41421356f;
        head.targetRight = FADE[indexPan] * 1.41421356f;
        head.mute = mute;
        head.solo = solo;
    }

    void setPlayback(int index, NoutPlayback.Settings settings) {
        Head head = heads[index];
        head.settings = settings;
        head.pitchRatio = (float) Math.pow(2, settings.pitch / 12.0);
        if (settings.mode == NoutPlayback.Mode.FORMANT) head.formant.set(settings, sampleRate);
    }

    void setFormantPosition(int index, float phase) {
        Head head = heads[index];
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

    void setOutputDb(int db) { outputTarget = amplitude(boundOutputDb(db)); }

    static int boundOutputDb(int db) { return Math.max(OUTPUT_MIN_DB, Math.min(OUTPUT_MAX_DB, db)); }

    private static float amplitude(int db) { return (float) Math.pow(10, db / 20.0); }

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
    float fxPeak(boolean reverb) { return reverb ? effects.reverbPeak : effects.delayPeak; }

    void render(short[] output, boolean transport, int touchedHeads) {
        Arrays.fill(mix, 0);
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
        effects.begin();
        for (int index = 0; index < heads.length; index++) {
            Head head = heads[index];
            boolean touched = (touchedHeads & (1 << index)) != 0;
            if (!transport && !touched && !head.auditioning) continue;
            boolean routed = effects.route(index);
            headMix = routed ? routedMix : mix;
            if (routed) Arrays.fill(routedMix, 0);
            boolean audition = !transport || (head.rate == 0 && (head.radialHeld || head.auditioning));
            renderHead(head, anySolo, audition, touched);
            if (routed) effects.route(index, routedMix, mix);
        }
        if (transport) advanceMotionClocks();
        effects.mix(mix);
        System.arraycopy(sourceTarget, 0, sourceGain, 0, COUNT);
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

    boolean auditionTail() {
        for (Head head : heads) if (head.auditioning) return true;
        return false;
    }

    private void setAudition(Head head, boolean audition) {
        if (head.auditioning == audition) return;
        head.auditioning = audition;
        head.events.reset();
        head.audition.reset();
        head.cueWaves();
        head.waveHandSeek = head.grainCuePending = false;
        head.formantMask = head.seekRemaining = head.previewRemaining = 0;
        head.touchMix = 0;
        if (audition) {
            head.previewRadius = head.radialHeld ? head.manualRadius : head.radius;
            System.arraycopy(head.phase, 0, head.previewPhase, 0, COUNT);
        }
    }

    private void cueAudition(Head head) {
        if (head.mode == NoutPlayback.Mode.LOOP) {
            System.arraycopy(head.previewPhase, 0, head.beforeSeek, 0, COUNT);
            head.seekRemaining = seekFrames;
        } else if (head.mode == NoutPlayback.Mode.WAVESETS) head.cueWaves();
        else if (head.mode == NoutPlayback.Mode.GRAINS) head.events.cue();
        Arrays.fill(head.previewPhase, head.handAngle);
    }

    private void renderHead(Head head, boolean anySolo, boolean audition, boolean touched) {
        setAudition(head, audition);
        if (audition && head.auditionCue && head.angularHeld) cueAudition(head);
        head.auditionCue = false;
        double[] phase = audition ? head.previewPhase : head.phase;
        float radius = head.radius;
        NoutPlayback.Settings settings = head.settings;
        boolean enabled = !head.mute && (!anySolo || head.solo);
        Motion motion = !audition && head.loop ? head.motion : null;
        boolean moveRadius = motion != null && motion.radii != null && !head.radialHeld;
        boolean moveAngle = motion != null && motion.angles != null && !head.angularHeld;
        MotionClock groupClock = motion == null ? null : motion.clock;
        double motionPhase = groupClock == null ? head.motionPhase : groupClock.phase;
        double motionStep = moveRadius || moveAngle || groupClock != null ? motionStep(motion.durationMs) : 0;
        int grainLength = sampleRate * settings.size / 1000;
        int grainInterval = sampleRate / settings.density;
        float grainGain = Math.min(1f, 2f * grainInterval / grainLength);
        float targetRadius = audition ? head.previewRadius : head.manualRadius;
        for (int frame = 0; frame < BLOCK; frame++) {
            float target = moveRadius ? motion.radiusAt(motionPhase) : targetRadius;
            radius += (target - radius) * spatialSlew;
            head.speed += (head.rate - head.speed) * clockSlew;
            head.panLeft += (head.targetLeft - head.panLeft) * clockSlew;
            head.panRight += (head.targetRight - head.panRight) * clockSlew;
            if (head.mode != settings.mode && head.gain < .0005f) {
                head.mode = settings.mode;
                head.events.reset();
                head.audition.reset();
                head.touchMix = 0;
                head.previewRemaining = head.formantMask = 0;
                head.grainCuePending = head.waveHandSeek = false;
                head.cueWaves();
                resetMotionAudition(head);
            }
            boolean loopEngine = head.mode == NoutPlayback.Mode.LOOP;
            boolean scratch = !audition && loopEngine && (head.angularHeld || moveAngle);
            if (scratch && !head.scrubbing && !head.angularHeld) {
                System.arraycopy(head.phase, 0, head.beforeSeek, 0, COUNT);
                head.seekRemaining = 0;
            }
            head.scrubbing = scratch;
            float motionAngle = moveAngle ? motion.angleAt(motionPhase) : -1f;
            boolean wavesetEngine = head.mode == NoutPlayback.Mode.WAVESETS;
            boolean formantEngine = head.mode == NoutPlayback.Mode.FORMANT;
            if (moveAngle && !wavesetEngine && !head.grainCuePending) {
                if (loopEngine) renderMotionAudition(head, radius, motionAngle);
                Arrays.fill(head.phase, motionAngle);
            }
            if (motionStep > 0) motionPhase = wrap(motionPhase + motionStep);

            boolean running = audition || head.rate != 0 || head.angularHeld;
            boolean preview = !loopEngine && (head.previewRemaining > 0 || head.grainCuePending || head.waveHandSeek);
            boolean sounding = audition ? touched : (running || scratch || preview);
            float level = enabled && head.mode == settings.mode && sounding ? head.level : 0;
            head.gain += (level - head.gain) * clockSlew;
            int destination = frame * 2;
            if (loopEngine) {
                head.touchMix += ((scratch ? 1f : 0f) - head.touchMix) * clockSlew;
                renderLoop(head, phase, radius, head.gain * (1f - head.touchMix), destination);
                if (head.touchMix > .0001f) renderVoices(head, head.audition, head.gain * head.touchMix, destination);
            } else if (wavesetEngine) {
                if (running || preview) {
                    boolean handCue = !audition && (head.angularHeld || head.waveHandSeek);
                    float angle = handCue ? head.handAngle : motionAngle;
                    boolean stopped = !audition && head.rate == 0;
                    double speed = head.rate == 0 ? 1 : head.speed;
                    float fade = stopped && !head.angularHeld
                            ? Math.min(1f, head.previewRemaining / (float) seekFrames) : 1f;
                    renderWavesets(head, phase, settings, radius, angle, speed, head.gain * fade, destination);
                }
            } else if (formantEngine) {
                float fade = !audition && head.rate == 0 && !head.angularHeld
                        ? Math.min(1f, head.previewRemaining / (float) seekFrames) : 1f;
                float gain = head.gain * fade;
                if ((running || preview) && gain > .00001f) {
                    renderFormant(head, phase, radius, gain, destination);
                } else head.formantMask = 0;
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

            boolean frozen = formantEngine ? settings.formantFreeze : !loopEngine && settings.freeze;
            boolean advanceClock = (audition || !head.angularHeld) && !moveAngle && !wavesetEngine && !frozen;
            if (advanceClock || scratch || head.seekRemaining > 0) {
                double speed = audition && head.rate == 0 ? 1 : head.speed;
                for (int ring = 0; ring < COUNT; ring++) {
                    double increment = (formantEngine ? sourceAdvance[ring] : advance[ring]) * speed;
                    if (advanceClock) phase[ring] = wrap(phase[ring] + increment);
                    if (scratch || head.seekRemaining > 0) {
                        head.beforeSeek[ring] = wrap(head.beforeSeek[ring] + increment);
                    }
                }
            }
            if (head.seekRemaining > 0) head.seekRemaining--;
        }
        if (!audition && groupClock == null) head.motionPhase = motionPhase;
        head.radius = radius;
        publish(head);
        if (audition && !touched && head.gain < .0001f) {
            head.gain = 0f;
            setAudition(head, false);
        }
        int ring = Math.round(radius);
        if (head.mode == NoutPlayback.Mode.GRAINS) {
            head.visual.publishGrains(head.events);
        } else if (head.mode == NoutPlayback.Mode.WAVESETS) {
            head.visual.waves = (head.waveMask & (1 << ring)) == 0 ? 0 : head.waves[ring].visual(ring);
        } else if (head.mode == NoutPlayback.Mode.FORMANT) {
            head.visual.formant = (head.formantMask & (1 << ring)) == 0 ? 0 : head.formants[ring].visual;
        }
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

    private static void resetMotionAudition(Head head) {
        head.lastMotionAngle = -1;
        head.lastMotionRadius = -1;
        head.motionAuditionWait = 0;
    }

    private void renderLoop(Head head, double[] phase, float radius, float gain, int destination) {
        if (gain < .00001f) return;
        int inner = (int) radius;
        int fraction = (int) ((radius - inner) * FADE_TABLE_SIZE);
        float fade = head.seekRemaining / (float) seekFrames;
        readLoopTap(head, phase, inner, FADE[FADE_TABLE_SIZE - fraction] * gain, fade, destination);
        if (fraction > 0 && inner + 1 < COUNT) {
            readLoopTap(head, phase, inner + 1, FADE[fraction] * gain, fade, destination);
        }
    }

    private void renderWavesets(Head head, double[] phase, NoutPlayback.Settings settings, float radius, float angle,
                                double speed, float gain, int destination) {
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

    private void readLoopTap(Head head, double[] phase, int ring, float gain, float fade, int destination) {
        if (head.scrubbing) readRing(ring, head.beforeSeek[ring], gain, head.panLeft, head.panRight, destination);
        else {
            readRing(ring, phase[ring], gain * (1 - fade), head.panLeft, head.panRight, destination);
            if (fade > 0) readRing(ring, head.beforeSeek[ring], gain * fade, head.panLeft, head.panRight, destination);
        }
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

    private static double wrap(double phase) {
        if (phase >= 0 && phase < 1) return phase;
        if (phase >= 1 && phase < 2) return phase - 1;
        if (phase >= -1 && phase < 0) return phase + 1;
        return phase - Math.floor(phase);
    }

    private static void publish(Head head) {
        long value = 0;
        for (int i = 0; i < COUNT; i++) {
            value |= ((long) (head.phase[i] * 65536) & 0xffffL) << (i * 16);
        }
        head.cursor = value;
    }
}
