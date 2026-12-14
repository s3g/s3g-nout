package com.s3g.nout;

/** Native-audio capability probe. Java remains the reference renderer until parity tests pass. */
final class NoutNative {
    static final int COMPARE_ONLY = 0, AUDIO_TRACK = 1, OBOE = 2;
    private static final boolean LOADED;
    static {
        boolean loaded = false;
        try {
            System.loadLibrary("nout_native");
            loaded = true;
        } catch (LinkageError ignored) {
            // Legacy APKs deliberately contain no native library.
        }
        LOADED = loaded;
    }

    private NoutNative() {}

    static boolean fadeTransport(short[] pcm, int position, int direction, int frames) {
        try { return nativeFadeTransport(pcm, position, direction, frames); }
        catch (RuntimeException | LinkageError failure) { return false; }
    }

    static final class Output implements AutoCloseable {
        private final long handle;
        final int sampleRate, bufferFrames, primeBlocks;
        final boolean lowLatency;

        private Output(long handle, int[] config) {
            this.handle = handle;
            sampleRate = config[0];
            bufferFrames = config[1];
            lowLatency = config[2] != 0;
            primeBlocks = config[3];
        }

        static Output open() {
            int[] config = new int[4];
            long handle = nativeOpenOutput(config);
            return handle == 0 ? null : new Output(handle, config);
        }

        boolean start() { return nativeStartOutput(handle); }
        int enqueue(short[] pcm) { return nativeEnqueueOutput(handle, pcm); }
        int underruns() { return nativeOutputUnderruns(handle); }
        int recoverStartup() { return nativeRecoverOutputStart(handle); }
        @Override public void close() { nativeCloseOutput(handle); }
    }

    static final class Session implements NoutEngine.HeadTaps, NoutEffects.OutputBus, AutoCloseable {
        private static final int HEAD_SAMPLES = NoutEngine.BLOCK * 2;
        private static final int HEAD_STATE_STRIDE = NoutEngine.COUNT + 8
                + NoutPerformance.THOR.grainVoices * NoutPlayback.GRAIN_VOICE_FIELDS;
        private static final int REQUIRED_MATCHES = 8, RECHECK_INTERVAL = 16;
        private int recheckInterval = RECHECK_INTERVAL;
        private int recheckSpacing = 3;
        private static final float MAX_TAP_ERROR = 1f / 128;
        private final float[] taps = new float[NoutEngine.COUNT * HEAD_SAMPLES];
        private final double[] headStates = new double[NoutEngine.COUNT * HEAD_STATE_STRIDE];
        private final int[] verified = new int[NoutEngine.COUNT];
        private final int[] readsUntilRecheck = new int[NoutEngine.COUNT];
        private final NoutEngine.Motion[] previousMotion = new NoutEngine.Motion[NoutEngine.COUNT];
        private final int[] outputSettings = new int[NoutEngine.COUNT * 2 + 12];
        private final int[] readerOptions = new int[10];
        private final float[] readerSettings = new float[7];
        private final NoutWave.Sample[] installedSamples;
        private volatile long handle;
        private volatile int selectedTapSinks, nativeBusSinks, nativeReaderSinks, nativeScrubSinks;
        private volatile long selectedTaps, skippedReads, rejectedTaps, ownedLoopBlocks, ownedGrainBlocks;
        private float maximumTapError;
        private int tapSink;
        private boolean allowReadSkipping = true;
        private boolean allowHeadTaps = true, preparedBus;
        private boolean previousTransport;
        private int previousTouches, previousMotionMask, previousGrainLimit;
        private int selectedHeads, skippedHeads, ownedGrainHeads;
        private int directHeadMask;
        private long renderedLayerBlocks;
        private int renderedReaderModes, renderedLoopOptions, invalidSources;

        private Session(long handle, NoutWave.Sample[] samples) {
            this.handle = handle;
            installedSamples = samples.clone();
        }

        private void packOutputSettings(NoutEffects.Settings settings) {
            System.arraycopy(settings.delay, 0, outputSettings, 0, NoutEngine.COUNT);
            System.arraycopy(settings.reverb, 0, outputSettings, NoutEngine.COUNT, NoutEngine.COUNT);
            int next = NoutEngine.COUNT * 2;
            outputSettings[next++] = settings.delayTime;
            outputSettings[next++] = settings.feedback;
            outputSettings[next++] = settings.pingPong;
            outputSettings[next++] = settings.delayReturn;
            outputSettings[next++] = settings.delayField ? 1 : 0;
            outputSettings[next++] = settings.delaySpread;
            outputSettings[next++] = settings.delayMotion;
            outputSettings[next++] = settings.algorithm;
            outputSettings[next++] = settings.decay;
            outputSettings[next++] = settings.predelay;
            outputSettings[next++] = settings.damping;
            outputSettings[next] = settings.reverbReturn;
        }

        @Override public boolean prepareBus(int rate, NoutEffects.Settings settings, float gain) {
            if (handle == 0) return false;
            packOutputSettings(settings);
            try { preparedBus = nativePrepareBus(handle, rate, outputSettings, gain); }
            catch (RuntimeException | LinkageError failure) { preparedBus = false; }
            return preparedBus;
        }

        @Override public void configureBus(NoutEffects.Settings settings) {
            packOutputSettings(settings);
            nativeConfigureBus(handle, outputSettings);
        }

        @Override public void configureSends(int[] delay, int[] reverb) {
            nativeConfigureSends(handle, delay, reverb);
        }

        @Override public void clearTails() { nativeClearBusTails(handle); }

        @Override public int renderBus(float[] heads, int javaHeads, int nativeHeads, int audibleHeads,
                                       NoutLayerEffects.NativePlan layers, float[] inputGain, float targetGain,
                                       short[] pcm, float[] meters) {
            int status = nativeRenderBus(handle, heads, javaHeads, nativeHeads, audibleHeads,
                    layers == null ? null : layers.slots, layers == null ? null : layers.envelopes,
                    layers == null ? 0 : layers.sounding, layers == null ? 0 : layers.replaced,
                    inputGain, targetGain, pcm, meters);
            if (status >= 0) {
                directHeadMask |= nativeHeads;
                if (layers != null) renderedLayerBlocks++;
            }
            int bit = 1 << tapSink;
            if (status >= 0 && (nativeBusSinks & bit) == 0) nativeBusSinks |= bit;
            return status;
        }

        boolean hasRenderedBus(int sink) { return (nativeBusSinks & (1 << sink)) != 0; }
        boolean hasRenderedScrub(int sink) { return (nativeScrubSinks & (1 << sink)) != 0; }
        long nativeGrainBlocks() { return ownedGrainBlocks; }


        @Override public boolean nativeReader(NoutPlayback.Mode mode) {
            return preparedBus && (mode == NoutPlayback.Mode.FISSURE || invalidSources == 0
                    && (mode == NoutPlayback.Mode.PULSAR || mode == NoutPlayback.Mode.WAVESETS
                    || mode == NoutPlayback.Mode.FORMANT || mode == NoutPlayback.Mode.FEEDBACK));
        }

        @Override public boolean nativeLoopReader(NoutWave.Sample[] samples) {
            return preparedBus && invalidSources == 0 && java.util.Arrays.equals(samples, installedSamples);
        }

        @Override public void renderLoopReader(int head, NoutEngine.Head state, int first, int end,
                                               int outputFrame, double[] frames, float[] mix) {
            if (!nativeRenderLoopReader(handle, head, state.stretchReset, first, end, outputFrame,
                    state.loopOptions, frames, mix, state.scrubFilterL, state.scrubFilterR)) throw new IllegalStateException("Native Loop reader failed");
            renderedLoopOptions |= 1 << state.loopOptions;
            nativeReaderSinks |= 1 << tapSink;
            if (state.touchMix > 0) nativeScrubSinks |= 1 << tapSink;
        }

        @Override public long renderReader(int head, NoutEngine.Head state, int first, int end,
                                           double[] frames, double[] phase, float[] gain, float[] step,
                                           double overlap, float[] mix) {
            int reset = state.pulsarReset;
            if (state.mode == NoutPlayback.Mode.FEEDBACK) {
                NoutPlayback.Settings feedback = state.settings;
                reset = state.exciterReset;
                readerOptions[0] = feedback.feedbackTime;
                readerOptions[1] = feedback.feedbackRegen;
                readerOptions[2] = feedback.feedbackDrive;
                readerOptions[3] = feedback.feedbackDamp;
                readerOptions[4] = feedback.feedbackSource;
            } else if (state.mode == NoutPlayback.Mode.FISSURE) {
                NoutPlayback.Settings fissure = state.settings;
                reset = state.exciterReset;
                readerOptions[0] = fissure.fissureMaterial;
                readerOptions[1] = fissure.fissurePressure;
                readerOptions[2] = fissure.fissureMass;
                readerOptions[3] = fissure.fissureEdge;
                readerOptions[4] = fissure.fissureDecay;
                readerOptions[5] = fissure.fissureMemory;
            } else if (state.mode == NoutPlayback.Mode.PULSAR) {
                NoutPulsar.Controls pulse = state.settings.pulsar;
                readerOptions[0] = pulse.rate;
                readerOptions[1] = pulse.form;
                readerOptions[2] = pulse.size;
                readerOptions[3] = pulse.window;
                readerOptions[4] = pulse.skew;
                readerOptions[5] = pulse.omit;
                readerOptions[6] = pulse.burst;
                readerOptions[7] = pulse.jitter;
                readerOptions[8] = pulse.spray;
                readerOptions[9] = pulse.reverse;
            } else if (state.mode == NoutPlayback.Mode.WAVESETS) {
                NoutPlayback.Settings wave = state.settings;
                readerOptions[0] = wave.waveGroup;
                readerOptions[1] = wave.waveRepeats;
                readerOptions[2] = wave.waveStride;
                readerOptions[3] = wave.waveAdvance;
                readerOptions[4] = wave.waveOrder;
                readerOptions[5] = wave.waveProcess;
                readerOptions[6] = wave.waveDepth;
                readerOptions[7] = wave.waveDetail;
            } else {
                NoutFormant.Controls formant = state.formant;
                readerSettings[0] = formant.pitch;
                readerSettings[1] = formant.shift;
                readerSettings[2] = formant.tune;
                readerSettings[3] = formant.targetHz;
                readerSettings[4] = formant.rough;
                readerSettings[5] = formant.sub;
                readerSettings[6] = formant.slew;
            }
            long visual = nativeRenderReader(handle, head, state.mode.ordinal(), reset, first, end,
                    frames, phase, readerOptions, readerSettings, gain, step, overlap, mix);
            if (visual < 0) throw new IllegalStateException("Native playback reader failed");
            renderedReaderModes |= 1 << state.mode.ordinal();
            int sink = 1 << (state.mode.ordinal() * 3 + tapSink);
            if ((nativeReaderSinks & sink) == 0) nativeReaderSinks |= sink;
            return visual;
        }

        boolean hasRenderedReader(int sink, NoutPlayback.Mode mode) {
            return (nativeReaderSinks & (1 << (mode.ordinal() * 3 + sink))) != 0;
        }

        long prepareSample(NoutWave.Sample sample) {
            if (handle == 0) return 0;
            return nativePrepareSample(sample.pcm, sample.rate, sample.channels, analysis(sample));
        }

        void installSample(int ring, long prepared, NoutWave.Sample source) {
            resetVerification();
            if (prepared != 0 && nativeInstallPreparedSample(handle, ring, prepared)) {
                installedSamples[ring] = source;
                invalidSources &= ~(1 << ring);
            } else invalidSources |= 1 << ring;
        }

        void setOutputRate(int rate) {
            if (handle != 0) {
                // Keep the time between reference reads at least as long as at 48 kHz.
                recheckInterval = Math.max(RECHECK_INTERVAL, Math.round(RECHECK_INTERVAL * rate / 48_000f));
                recheckSpacing = Math.max(3, Math.round(3 * rate / 48_000f));
                resetVerification();
                nativeSetSessionOutputRate(handle, rate);
            }
        }
        void prepare(int rate, NoutEngine.Head[] heads) {
            if (handle == 0) return;
            setOutputRate(rate);
            for (int index = 0; index < heads.length; index++) {
                NoutEngine.Head head = heads[index];
                nativeSetSessionPreparedHead(handle, index, head.radius, head.speed,
                        head.phase, head.beforeSeek, head.scrubPhase, head.events.randomState());
            }
        }
        void setOutputGain(float gain) { if (handle != 0) nativeSetSessionOutputGain(handle, gain); }
        void setSourceGain(int ring, float gain) {
            if (handle != 0) {
                resetVerification();
                nativeSetSessionSourceGain(handle, ring, gain);
            }
        }
        void setLoopSeam(int milliseconds, float duck) {
            if (handle != 0) {
                resetVerification();
                nativeSetSessionLoopSeam(handle, milliseconds, duck);
            }
        }
        void setMixer(int head, float level, float pan, boolean muted, boolean solo) {
            setMixer(head, level, pan, muted, solo, true);
        }
        void setMixer(int head, float level, float pan, boolean muted, boolean solo, boolean manual) {
            if (handle != 0) {
                if (manual) resetVerification(head);
                nativeSetSessionMixer(handle, head, level, pan, muted, solo);
            }
        }
        void setPosition(int head, float radius, float phase) {
            if (handle != 0) {
                resetVerification(head);
                nativeSetSessionPosition(handle, head, radius, phase);
            }
        }
        void setCuePosition(int head, float phase) {
            if (handle != 0) {
                resetVerification(head);
                nativeSetSessionCuePosition(handle, head, phase);
            }
        }
        void setRate(int head, float rate) { setRate(head, rate, true); }
        void setRate(int head, float rate, boolean manual) {
            if (handle != 0) {
                if (manual) resetVerification(head);
                nativeSetSessionRate(handle, head, rate);
            }
        }
        void setMode(int head, NoutPlayback.Settings settings) {
            if (handle == 0) return;
            resetVerification(head);
            modulateGrains(head, settings);
            nativeSetSessionMode(handle, head, settings.mode.ordinal(), settings.loopOptions());
        }
        void modulateGrains(int head, NoutPlayback.Settings settings) {
            if (handle != 0 && settings.mode == NoutPlayback.Mode.GRAINS) {
                nativeSetSessionGrains(handle, head, settings.size, settings.density,
                        settings.spray, settings.spread, settings.scatter, settings.reverse,
                        (float) Math.pow(2, settings.pitch / 12.0), settings.freeze, settings.grainWindow);
            }
        }
        void mirrorMove(int index, NoutEngine.Head head, float radius, float phase, boolean activePlayback) {
            if (handle == 0) return;
            resetVerification(index);
            nativeSetSessionScrub(handle, index, head.manualRadius,
                    head.scrubTarget, head.scrubTargetVelocity, head.angularHeld,
                    head.scrubVelocityDriven, head.scrubPositionServo, head.radialHeld,
                    radius >= 0 && !activePlayback && !head.auditioning, phase >= 0,
                    phase, head.grainCuePending);
        }

        private void resetVerification() {
            for (int head = 0; head < NoutEngine.COUNT; head++) resetVerification(head);
        }

        private void resetVerification(int head) {
            verified[head] = readsUntilRecheck[head] = 0;
        }

        void flushCommands() { if (handle != 0) nativeFlushCommands(handle); }

        void setTapSink(int sink) { tapSink = sink; }

        @Override public int renderTaps(NoutEngine engine, boolean transport, int touchedHeads, int wanted,
                                        int candidates, boolean directTaps) {
            if (handle == 0) return 0;
            if (!allowHeadTaps) wanted = candidates = 0;
            int motionMask = engine.nativeMotionMask;
            int grainLimit = engine.nativeGrainLimit();
            if (transport != previousTransport || grainLimit != previousGrainLimit) resetVerification();
            int touchChanges = touchedHeads ^ previousTouches;
            int motionChanges = motionMask ^ previousMotionMask;
            int headOwners = 0;
            for (int index = 0; index < NoutEngine.COUNT; index++) {
                NoutEngine.Head head = engine.heads[index];
                NoutEngine.Motion motion = head.loop ? head.motion : null;
                if (motion != previousMotion[index] || (touchChanges & (1 << index)) != 0
                        || (motionChanges & (3 << (index * 2))) != 0) resetVerification(index);
                previousMotion[index] = motion;
                int bit = 1 << index;
                if (allowReadSkipping && readsUntilRecheck[index] > 0) {
                    headOwners |= candidates & (bit | (bit << NoutEngine.COUNT));
                }
            }
            previousTransport = transport;
            previousTouches = touchedHeads;
            previousMotionMask = motionMask;
            previousGrainLimit = grainLimit;
            int ready;
            try {
                ready = nativeRenderTaps(handle, taps, headStates, wanted, headOwners, directTaps,
                        transport, touchedHeads, motionMask,
                        motionMask == 0 ? null : engine.nativeMotion, grainLimit);
            } catch (RuntimeException | LinkageError failure) {
                ready = 0;
            }
            for (int head = 0; head < NoutEngine.COUNT; head++) {
                if ((ready & (1 << head)) == 0) resetVerification(head);
            }
            return ready & (wanted | (headOwners << NoutEngine.COUNT));
        }

        @Override public void restoreHead(int index, NoutEngine.Head head) {
            int offset = index * HEAD_STATE_STRIDE;
            System.arraycopy(headStates, offset, head.phase, 0, NoutEngine.COUNT);
            offset += NoutEngine.COUNT;
            head.radius = (float) headStates[offset++];
            head.speed = (float) headStates[offset++];
            head.gain = (float) headStates[offset++];
            head.panLeft = (float) headStates[offset++];
            head.panRight = (float) headStates[offset++];
            // Keep the last completed block available for controls and fallback before the next render.
            if (head.mode == NoutPlayback.Mode.GRAINS) {
                head.events.restoreGrains(headStates, offset);
                ownedGrainBlocks++;
                ownedGrainHeads |= 1 << index;
            } else {
                ownedLoopBlocks++;
            }
        }

        @Override public void selectTap(int head, boolean grains, float[] destination, boolean compare) {
            int offset = head * HEAD_SAMPLES;
            if (compare) {
                float difference = 0f, peak = 0f;
                for (int sample = 0; sample < HEAD_SAMPLES; sample++) {
                    float reference = destination[sample];
                    peak = Math.max(peak, Math.abs(reference));
                    difference = Math.max(difference, Math.abs(reference - taps[offset + sample]));
                }
                maximumTapError = Math.max(maximumTapError, difference);
                if (!(difference <= MAX_TAP_ERROR)) {
                    resetVerification(head);
                    rejectedTaps++;
                    return;
                }
                if (peak <= 1f) {
                    resetVerification(head);
                } else if (verified[head] < REQUIRED_MATCHES) {
                    if (++verified[head] == REQUIRED_MATCHES) {
                        // Stagger the reference blocks so dense heads do not all recheck together.
                        readsUntilRecheck[head] = Math.floorMod(recheckInterval - 1 - head * recheckSpacing, recheckInterval);
                    }
                } else {
                    readsUntilRecheck[head] = recheckInterval - 1;
                }
            } else {
                readsUntilRecheck[head]--;
                skippedReads++;
                skippedHeads |= 1 << head;
            }
            if (destination != null) System.arraycopy(taps, offset, destination, 0, HEAD_SAMPLES);
            selectedTaps++;
            selectedHeads |= 1 << head;
            if (tapSink != COMPARE_ONLY) {
                int bit = 1 << (tapSink + (grains ? 2 : 0));
                if ((selectedTapSinks & bit) == 0) {
                    selectedTapSinks |= bit;
                    android.util.Log.i("NOUT-native", (tapSink == AUDIO_TRACK ? "AudioTrack" : "Oboe")
                            + " selected a native " + (grains ? "Grains" : "Loop") + " head before FX");
                }
            }
        }
        int render(short[] reference, boolean transport, int touchedHeads, int comparisonKind) {
            return render(reference, transport, touchedHeads, comparisonKind, null);
        }

        int render(short[] reference, boolean transport, int touchedHeads, int comparisonKind,
                   NoutEngine controls) {
            int motionMask = controls == null ? 0 : controls.nativeMotionMask;
            return handle == 0 ? -1 : nativeRenderSession(handle, reference, NoutEngine.BLOCK,
                    comparisonKind, transport, touchedHeads, motionMask,
                    motionMask == 0 ? null : controls.nativeMotion,
                    controls == null ? Integer.MAX_VALUE : controls.nativeGrainLimit());
        }

        synchronized String status() {
            if (handle == 0) return "shadow closed";
            try {
                return nativeSessionStatus(handle) + " h" + selectedTaps + "/" + skippedReads
                        + "/" + rejectedTaps + " native L" + ownedLoopBlocks + "/G" + ownedGrainBlocks;
            }
            catch (RuntimeException | LinkageError failure) { return "shadow status failed"; }
        }

        synchronized boolean hasSelectedOutput(int sink, boolean grains) {
            return handle != 0 && (selectedTapSinks & (1 << (sink + (grains ? 2 : 0)))) != 0;
        }

        @Override public synchronized void close() {
            long closing = handle;
            handle = 0;
            if (closing != 0) nativeCloseSession(closing);
        }
    }

    static Session openSession(NoutWave.Sample[] samples) {
        if (samples == null || samples.length != NoutEngine.COUNT) return null;
        short[][] pcm = new short[samples.length][];
        int[] rates = new int[samples.length], channels = new int[samples.length];
        Object[][] analysis = new Object[samples.length][];
        for (int index = 0; index < samples.length; index++) {
            pcm[index] = samples[index].pcm;
            rates[index] = samples[index].rate;
            channels[index] = samples[index].channels;
            analysis[index] = analysis(samples[index]);
        }
        try {
            long handle = nativeCreateSession(pcm, rates, channels, analysis, 48_000);
            return handle == 0 ? null : new Session(handle, samples);
        } catch (RuntimeException | LinkageError failure) {
            return null;
        }
    }

    private static Object[] analysis(NoutWave.Sample sample) {
        NoutWavesets.Map[] waves = sample.wavesets;
        NoutFormant.Bank formant = sample.formants;
        if (waves == null && formant == null) return null;
        float[][] crossings = waves == null ? null : new float[waves.length][];
        short[][] peaks = waves == null ? null : new short[waves.length][];
        if (waves != null) for (int index = 0; index < waves.length; index++) {
            crossings[index] = waves[index].crossing;
            peaks[index] = waves[index].peak;
        }
        return new Object[]{crossings, peaks, formant == null ? null : formant.periods,
                formant == null ? null : formant.confidence, formant == null ? null : formant.marks};
    }

    static String probe() {
        if (!LOADED) return "Native library unavailable";
        try {
            return nativeProbe() + " · " + loopParity() + " · " + grainParity()
                    + " · Paused tape reopen Δ" + tapeParity() + "/288 blocks"
                    + " · Motion Δ" + motionParity();
        } catch (RuntimeException | LinkageError failure) {
            String detail = failure.getMessage();
            return detail == null ? "Native probe failed" : "Native probe failed: " + detail;
        }
    }

    /** Run the production JNI parity tests on the host or from Android app_process. */
    public static void main(String[] args) throws InterruptedException {
        if (!LOADED) {
            if (args.length == 0) throw new IllegalArgumentException("Native library path required");
            System.load(args[0]);
        }
        if (args.length > 1 && args[1].equals("--profile")) {
            profileLiveGrains(AUDIO_TRACK);
            profileLiveGrains(OBOE);
            System.exit(0);
        }
        int tape = tapeParity();
        int motion = motionParity();
        System.out.println("Paused tape reopen Δ" + tape + "/288 blocks · Motion Δ" + motion);
        if (tape < 0 || tape > 1) throw new AssertionError("Paused tape reopen difference " + tape);
        if (motion < 0 || motion > 1) throw new AssertionError("Recorded motion difference " + motion);
        verifyLiveGrains();
        verifyWetHeadTaps();
        verifyOutputBus();
        verifyLayerReaders();
        verifyVolumeLayers();
        verifyTerrain();
        verifySpatialEngines();
        verifyPlaybackReaders();
        verifyFeedbackReader();
        verifyFissureReader();
        verifyExciterThresholds();
        verifyLoopOptions();
        verifyLfoClock();
        verifyTransportFade();
        verifyPauseTails();
        benchmarkWetHeadTaps();
        if (args.length > 1 && args[1].equals("--output")) {
            verifyLiveOutput(AUDIO_TRACK);
            verifyLiveOutput(OBOE);
            profileLiveGrains(AUDIO_TRACK);
            profileLiveGrains(OBOE);
            // Android audio clients can leave binder threads attached in app_process.
            System.exit(0);
        }
    }

    private static void verifyLiveOutput(int sink) throws InterruptedException {
        NoutWave.Sample[] samples = NoutWave.demos();
        for (NoutWave.Sample sample : samples) {
            sample.prepareWavesets();
            sample.prepareFormants();
        }
        NoutAudio audio = new NoutAudio(samples, NoutPerformance.THOR);
        boolean oboe = sink == OBOE;
        try {
            if (oboe) audio.toggleOboe();
            audio.setOutputDb(-18);
            audio.command(() -> applyWetEffects(audio.engine, true));
            for (int head = 0; head < NoutEngine.COUNT; head++) {
                audio.setMixer(head, -18, 0, head != 0, false);
            }
            audio.keepOutputOpen(true);
            awaitOutput(() -> audio.outputIdle && audio.outputStarts == 1 && audio.oboeActive == oboe,
                    "The selected backend did not warm up while paused");
            int streamStarts = audio.outputStarts;
            verifyLiveScrub(audio, sink);
            for (NoutPlayback.Mode mode : NoutPlayback.Mode.values()) {
                NoutPlayback.Settings settings = new NoutPlayback.Settings();
                settings.mode = mode;
                settings.density = 190;
                settings.size = 110;
                audio.resetPosition(0, .35f, .18f, 1f);
                if (mode == NoutPlayback.Mode.FEEDBACK) {
                    settings.feedbackRegen = 100;
                    settings.feedbackSource = 1;
                } else if (mode == NoutPlayback.Mode.FISSURE) {
                    settings.fissurePressure = 76;
                }
                audio.setPlayback(0, settings);
                audio.play(true);
                Thread.sleep(650);
                boolean playedNative = mode == NoutPlayback.Mode.LOOP || mode == NoutPlayback.Mode.GRAINS
                        ? audio.hasSelectedNativeOutput(sink, mode == NoutPlayback.Mode.GRAINS)
                        : audio.hasRenderedNativeReader(sink, mode);
                if (!audio.active || !audio.error.isEmpty() || audio.oboeActive != oboe
                        || audio.engine.outputPeak <= 0
                        || !audio.hasRenderedNativeBus(sink) || !playedNative) {
                    throw new AssertionError(mode + " through " + (oboe ? "Oboe" : "AudioTrack")
                            + " failed: " + audio.error + " " + audio.nativeShadowStatus());
                }
                int underruns = audio.underruns, misses = audio.deadlineMisses;
                audio.play(false);
                awaitOutput(audio::pausedEffectTail, mode + " cut off its effects at Pause");
                long tailCursor = audio.engine.heads[0].cursor;
                Thread.sleep(35);
                if (!audio.pausedEffectTail() || audio.engine.heads[0].cursor != tailCursor) {
                    throw new AssertionError(mode + " advanced the paused playhead during its effects tail");
                }
                awaitOutput(() -> audio.outputIdle, mode + " did not fade to silence");
                long paused = audio.engine.heads[0].cursor;
                Thread.sleep(75);
                if (!audio.active || !audio.outputIdle || audio.outputStarts != streamStarts
                        || audio.engine.heads[0].cursor != paused) {
                    throw new AssertionError(mode + " reopened the stream or moved its paused playhead");
                }
                System.out.printf(java.util.Locale.US, "%s via %s with native FX bus at %d Hz · u%d m%d%n", mode,
                        oboe ? "Oboe" : "AudioTrack", audio.outputRate, underruns, misses);
            }
            NoutPlayback.Settings fitted = new NoutPlayback.Settings();
            fitted.pitchLock = fitted.fitRings = true;
            audio.resetPosition(0, .65f, .19f, -.71f);
            audio.setPlayback(0, fitted);
            audio.play(true);
            awaitOutput(() -> audio.hasRenderedNativeReader(sink, NoutPlayback.Mode.LOOP)
                            && audio.engine.outputPeak > 0,
                    "Pitch Lock and Fit Rings did not reach the selected native output");
            if (!audio.error.isEmpty() || audio.oboeActive != oboe || audio.outputStarts != streamStarts) {
                throw new AssertionError("Pitch Lock and Fit Rings interrupted the selected output: " + audio.error);
            }
            audio.play(false);
            awaitOutput(() -> audio.outputIdle, "Pitch Lock and Fit Rings did not fade to silence");
            System.out.println("Pitch Lock and Fit Rings via " + (oboe ? "Oboe" : "AudioTrack")
                    + " · u" + audio.underruns + " m" + audio.deadlineMisses);
            System.out.println((oboe ? "Oboe" : "AudioTrack") + " kept one stream across all play/pause cycles");
            audio.play(true);
            Thread.sleep(150);
            audio.play(false);
            awaitOutput(audio::pausedEffectTail, "No tail available to test the backend switch");
            audio.toggleOboe();
            awaitOutput(() -> audio.outputIdle && audio.oboeActive != oboe && audio.outputStarts == streamStarts + 1,
                    "Changing backends while paused did not replace the warm stream");
            audio.keepOutputOpen(false);
            awaitOutput(() -> !audio.active, "Turning off warm output did not close the paused stream");
        } finally {
            audio.close();
            if (!audio.awaitClosed(1000)) throw new AssertionError("Audio worker did not close");
        }
    }

    private static void verifyLiveScrub(NoutAudio audio, int sink) throws InterruptedException {
        audio.resetPosition(0, .25f, .98f, 1f);
        audio.move(0, .25f, .98f, true, true, 1, .6f);
        audio.audition(0, true);
        awaitOutput(() -> audio.hasRenderedNativeScrub(sink), "Paused tape did not use the native reader");
        NoutEngine.Head head = audio.engine.heads[0];
        float start = head.phaseOf(0);
        awaitScrubDelta(audio, head, start, 1);
        audio.move(0, .25f, head.phaseOf(0), true, true, 90, -.6f);
        awaitScrubDelta(audio, head, head.phaseOf(0), -1);
        audio.move(0, -1, -1, false, false);
        audio.audition(0, false);
        awaitOutput(() -> audio.outputIdle, "Paused tape release did not decay");
        long atRest = head.cursor;
        Thread.sleep(65);
        if (head.cursor != atRest || audio.playing) throw new AssertionError("Paused tape motor kept moving");
        System.out.println("Native paused tape forward/reverse and release via " + (sink == OBOE ? "Oboe" : "AudioTrack"));
    }

    private static void awaitScrubDelta(NoutAudio audio, NoutEngine.Head head, float start, int direction)
            throws InterruptedException {
        long deadline = System.nanoTime() + 500_000_000L;
        while (System.nanoTime() < deadline) {
            if (direction * NoutEngine.angleDelta(head.phaseOf(0) - start) > .014f) return;
            Thread.sleep(5);
        }
        throw new AssertionError("Paused tape direction " + direction + ": " + start + " to " + head.phaseOf(0)
                + ", playback " + audio.playing + ", scrub phase " + head.scrubPhase
                + ", velocity " + head.scrubVelocity + ", " + audio.error);
    }

    private static void verifyLfoClock() {
        NoutLfo clock = new NoutLfo();
        NoutLfo.Route[] routes = new NoutLfo.Route[NoutLfo.COUNT];
        NoutControlTarget target = NoutControlTarget.DELAY_SEND;
        routes[7] = new NoutLfo.Route(0, target, NoutLfo.RATE_STEPS, 100, 0, true);
        clock.install(routes);
        clock.advance(1500, 48_000);
        if (clock.value(0, target, 3) != 50) throw new AssertionError("LFO missed phase zero");
        clock.advance(0, 48_000);
        if (clock.value(0, target, 3) != 100) throw new AssertionError("LFO missed the sample-counted peak");
        clock.advance(2756, 44_100);
        clock.advance(0, 44_100);
        if (clock.value(0, target, 3) > .001f) throw new AssertionError("Route change disturbed LFO phase");
        clock.publish(0, target, clock.value(0, target, 3));
        if (clock.display(0, target, 3) > .001f) throw new AssertionError("Display missed the applied LFO");
        clock.configure(7, null);
        clock.advance(0, 44_100);
        clock.publish(0, target, clock.value(0, target, 3));
        if (clock.display(0, target, 3) != 3) throw new AssertionError("Disabling the LFO lost its base");
        clock.configure(0, new NoutLfo.Route(0, target, 500, 40, 3, false));
        clock.advance(0, 44_100);
        if (clock.value(0, target, 3) != 23) throw new AssertionError("BASE did not follow the stored value");
        System.out.println("Audio-clock LFO · slot 8, AUTO/BASE, sample-rate reopen and base restore verified");
    }

    private static void profileLiveGrains(int sink) throws InterruptedException {
        NoutAudio audio = new NoutAudio(NoutWave.demos(), NoutPerformance.THOR);
        boolean oboe = sink == OBOE;
        try {
            if (oboe) audio.toggleOboe();
            audio.setOutputDb(-18);
            audio.setEffects(wetEffects(false));
            audio.command(() -> audio.engine.layers().move(.66f, .61f, false));
            NoutLfo.Route[] routes = new NoutLfo.Route[NoutLfo.COUNT];
            for (int head = 0; head < NoutEngine.COUNT; head++) {
                NoutPlayback.Settings settings = denseGrains(head);
                audio.resetPosition(head, Math.min(head + .45f, 2.55f), .11f + head * .21f, head % 2 == 0 ? 1 : -.75f);
                audio.setMixer(head, -16, 0, false, false);
                audio.setPlayback(head, settings);
                routes[head] = new NoutLfo.Route(head, NoutControlTarget.GRAIN_SIZE, 482 + head * 35, 28, head % 2, true);
            }
            routes[4] = new NoutLfo.Route(0, NoutControlTarget.PAN, 542, 88, 0, false);
            routes[5] = new NoutLfo.Route(1, NoutControlTarget.LEVEL, 502, 32, 1, false);
            routes[6] = new NoutLfo.Route(2, NoutControlTarget.DELAY_SEND, 525, 68, 0, true);
            routes[7] = new NoutLfo.Route(3, NoutControlTarget.REVERB_SEND, 528, 71, 1, true);
            audio.play(true);
            awaitOutput(() -> audio.active && audio.engine.outputPeak > 0, "Dense Grains did not start");
            Thread.sleep(1700);
            NoutRenderProfile baseline = new NoutRenderProfile(450);
            audio.profile(baseline);
            long baselineEnd = System.nanoTime() + 8_000_000_000L;
            while (!baseline.complete() && System.nanoTime() < baselineEnd) Thread.sleep(25);
            if (!baseline.complete()) throw new AssertionError("Dense Grains baseline did not complete");
            System.out.println("Four wet Grains via " + (oboe ? "Oboe" : "AudioTrack") + " · " + baseline.summary());
            audio.installLfos(routes);
            Thread.sleep(1300);
            long nativeBefore = audio.nativeGrainBlocks();
            int xrunsBefore = audio.underruns, lateBefore = audio.deadlineMisses;
            NoutRenderProfile profile = new NoutRenderProfile(900);
            audio.profile(profile);
            float min = 120, max = 0;
            long end = System.nanoTime() + 12_000_000_000L;
            while (!profile.complete() && System.nanoTime() < end) {
                float size = audio.liveControl(0, NoutControlTarget.GRAIN_SIZE, 120);
                min = Math.min(min, size);
                max = Math.max(max, size);
                Thread.sleep(21);
            }
            long nativeBlocks = audio.nativeGrainBlocks() - nativeBefore;
            if (!profile.complete() || max - min < 15 || nativeBlocks < 1800
                    || audio.oboeActive != oboe || !audio.error.isEmpty()) {
                throw new AssertionError("Dense Grains profile incomplete: size " + min + "–" + max
                        + " native heads " + nativeBlocks + " " + audio.error);
            }
            double deadline = NoutEngine.BLOCK * 1000.0 / audio.outputRate;
            System.out.printf(java.util.Locale.US, "Four wet Grains + 8 LFOs via %s · %s · %.1f%% deadline"
                            + " · %d native head blocks · u%d m%d%n",
                    oboe ? "Oboe" : "AudioTrack", profile.summary(), 100 * profile.totalAt(99) / deadline,
                    nativeBlocks, audio.underruns - xrunsBefore, audio.deadlineMisses - lateBefore);
        } finally {
            audio.close();
            if (!audio.awaitClosed(1000)) throw new AssertionError("Profiling worker did not close");
        }
    }

    private static void awaitOutput(java.util.function.BooleanSupplier ready, String failure)
            throws InterruptedException {
        long deadline = System.nanoTime() + 1_500_000_000L;
        while (!ready.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(5);
        if (!ready.getAsBoolean()) throw new AssertionError(failure);
    }

    private static void applyWetEffects(NoutEngine engine) {
        applyWetEffects(engine, false);
    }

    private static void applyWetEffects(NoutEngine engine, boolean shortTail) {
        engine.setEffects(wetEffects(shortTail));
        engine.layers().move(.66f, .61f, false);
    }

    private static NoutEffects.Settings wetEffects(boolean shortTail) {
        NoutEffects.Settings effects = new NoutEffects.Settings();
        effects.delayField = true;
        effects.delaySpread = 85;
        effects.delayMotion = 72;
        effects.feedback = 70;
        effects.algorithm = NoutEffects.PLATE;
        effects.decay = 64;
        if (shortTail) {
            effects.delayTime = 35;
            effects.feedback = 18;
            effects.decay = 3;
        }
        for (int head = 0; head < NoutEngine.COUNT; head++) {
            effects.delay[head] = 74;
            effects.reverb[head] = 62;
        }
        return effects;
    }

    private static NoutPlayback.Settings denseGrains(int head) {
        NoutPlayback.Settings settings = new NoutPlayback.Settings();
        settings.mode = NoutPlayback.Mode.GRAINS;
        settings.size = 120;
        settings.density = 240;
        settings.pitch = head * 5 - 7;
        settings.spray = 20;
        settings.spread = 100;
        settings.scatter = 100;
        settings.reverse = 50;
        return settings;
    }

    private static void setupWetHeads(NoutEngine engine, Session session, boolean mixed) {
        for (int head = 0; head < NoutEngine.COUNT; head++) {
            NoutPlayback.Settings settings = denseGrains(head);
            if (mixed && head == 0) settings.mode = NoutPlayback.Mode.LOOP;
            if (mixed && head == 3) settings.mode = NoutPlayback.Mode.PULSAR;
            float radius = head + .45f < NoutEngine.COUNT - 1 ? head + .45f : 2.55f;
            float phase = (float) NoutEngine.wrap(.11f + head * .21f);
            float rate = (head & 1) == 0 ? 1f : -.75f;
            engine.resetPosition(head, radius, phase, rate);
            engine.setMixer(head, -16, 0, head >= 4, false);
            engine.setPlayback(head, settings);
            if (session != null) {
                session.setPosition(head, radius, phase);
                session.setRate(head, rate);
                session.setMixer(head, engine.heads[head].level, 0, head >= 4, false);
                session.setMode(head, settings);
            }
        }
        applyWetEffects(engine);
        engine.prepare(48_000);
        if (session != null) session.prepare(48_000, engine.heads);
    }

    private static void verifyWetHeadTaps() {
        NoutWave.Sample[] samples = NoutWave.demos();
        NoutEngine reference = new NoutEngine(samples, NoutPerformance.THOR);
        Session session = openSession(samples);
        if (session == null) throw new AssertionError("Native head taps unavailable");
        NoutEngine hybrid = new NoutEngine(samples, NoutPerformance.THOR, session);
        try {
            setupWetHeads(reference, null, true);
            setupWetHeads(hybrid, session, true);
            short[] javaOutput = new short[NoutEngine.BLOCK * 2];
            short[] nativeOutput = new short[NoutEngine.BLOCK * 2];
            NoutWave.Sample original = samples[1];
            NoutWave.Sample bogus = new NoutWave.Sample(
                    new short[original.pcm.length], original.rate, original.channels);
            int maximum = 0, firstMismatch = -1;
            long energy = 0, rejectedBefore = 0;
            long ownedBeforeHand = 0, ownedBeforeFallback = 0;
            NoutEngine.Motion motion = new NoutEngine.Motion(
                    new float[]{.3f, .8f, 1.42f}, new float[]{.98f, .13f, .63f}, 510, null);
            for (int block = 0; block < 480; block++) {
                switch (block) {
                    case 80:
                        reference.setMotion(0, motion, true);
                        hybrid.setMotion(0, motion, true);
                        reference.setMotion(1, motion, true);
                        hybrid.setMotion(1, motion, true);
                        break;
                    case 105:
                        reference.layers().move(0, 0, false);
                        hybrid.layers().move(0, 0, false);
                        break;
                    case 165:
                        rejectedBefore = session.rejectedTaps;
                        session.installSample(1, session.prepareSample(bogus), bogus);
                        break;
                    case 215:
                        if (session.rejectedTaps <= rejectedBefore) {
                            throw new AssertionError("Different native ring PCM was not rejected");
                        }
                        session.installSample(1, session.prepareSample(original), original);
                        break;
                    case 260:
                        reference.setMotion(0, motion, false);
                        hybrid.setMotion(0, motion, false);
                        reference.setMotion(1, motion, false);
                        hybrid.setMotion(1, motion, false);
                        break;
                    case 308:
                        reference.layers().move(.15f, .83f, false);
                        hybrid.layers().move(.15f, .83f, false);
                        break;
                    case 340:
                        reference.setCuePosition(1, .37f);
                        hybrid.setCuePosition(1, .37f);
                        session.setCuePosition(1, .37f);
                        break;
                    case 380:
                    case 397:
                        boolean held = block == 380;
                        float radius = held ? 1.2f : -1f, angle = held ? .71f : -1f;
                        reference.move(1, radius, angle, held, held, true);
                        hybrid.move(1, radius, angle, held, held, true);
                        session.mirrorMove(1, hybrid.heads[1], radius, angle, true);
                        if (held) ownedBeforeHand = session.ownedGrainBlocks;
                        else if (session.ownedGrainBlocks - ownedBeforeHand > block - 380) {
                            throw new AssertionError("Native ownership continued during touch");
                        }
                        break;
                    case 432:
                        ownedBeforeFallback = session.ownedGrainBlocks;
                        break;
                    case 448:
                        if (session.ownedGrainBlocks - ownedBeforeFallback < 16) {
                            throw new AssertionError("Grains did not resume native ownership after touch");
                        }
                        session.allowHeadTaps = false;
                        break;
                    default:
                        break;
                }
                int touched = block >= 380 && block < 397 ? 1 << 1 : 0;
                reference.render(javaOutput, true, touched);
                hybrid.render(nativeOutput, true, touched, session);
                assertGrainState(reference.heads[1], hybrid.heads[1], block, 1);
                assertGrainState(reference.heads[2], hybrid.heads[2], block, 2);
                for (int sample = 0; sample < javaOutput.length; sample++) {
                    int delta = Math.abs(javaOutput[sample] - nativeOutput[sample]);
                    maximum = Math.max(maximum, delta);
                    if (delta > 1 && firstMismatch < 0) firstMismatch = block;
                    energy += (long) nativeOutput[sample] * nativeOutput[sample];
                }
            }
            if (energy == 0 || maximum > 1 || session.selectedHeads != 0b0111
                    || session.skippedHeads != 0b0111 || session.skippedReads < 500
                    || session.ownedGrainHeads != 0b0110 || session.ownedGrainBlocks < 350
                    || session.ownedLoopBlocks < 100 || session.directHeadMask != 0b0111
                    || !session.hasRenderedBus(COMPARE_ONLY)) {
                throw new AssertionError("Wet mix Δ" + maximum + " at block " + firstMismatch
                        + " selected=" + session.selectedHeads + " skipped=" + session.skippedHeads
                        + " direct=" + session.directHeadMask + " tap error=" + session.maximumTapError
                        + " rejected=" + session.rejectedTaps);
            }
            System.out.printf(java.util.Locale.US,
                    "Wet mix Δ%d/480 blocks · %d native taps · %d native Loop blocks · %d native Grains blocks · %d rejected taps%n",
                    maximum, session.selectedTaps, session.ownedLoopBlocks, session.ownedGrainBlocks, session.rejectedTaps);
        } finally {
            session.close();
        }
    }

    private static void verifyOutputBus() {
        NoutWave.Sample[] samples = NoutWave.demos();
        try (Session session = openSession(samples)) {
            if (session == null) throw new AssertionError("Native output bus unavailable");
            NoutEngine reference = new NoutEngine(samples, NoutPerformance.THOR);
            NoutEngine hybrid = new NoutEngine(samples, NoutPerformance.THOR, session);
            setupWetHeads(reference, null, true);
            setupWetHeads(hybrid, null, true);
            short[] expected = new short[Session.HEAD_SAMPLES], actual = new short[expected.length];
            int maximum = 0, firstMismatch = -1, dryCeiling = 0;
            float tail = 0;
            for (int block = 0; block < 720; block++) {
                if (block == 65 || block == 290) {
                    int db = block == 65 ? 18 : -18;
                    reference.setOutputDb(db);
                    hybrid.setOutputDb(db);
                }
                if (block == 120 || block == 190 || block == 222) {
                    NoutEffects.Settings next = new NoutEffects.Settings();
                    next.delayTime = 115;
                    next.feedback = 23;
                    next.pingPong = 43;
                    next.delayReturn = 84;
                    next.delayField = block == 120;
                    next.delaySpread = 69;
                    next.delayMotion = 81;
                    next.algorithm = NoutEffects.ROOM;
                    next.decay = 12;
                    next.predelay = 0;
                    next.damping = 11900;
                    next.reverbReturn = 71;
                    if (block != 222) {
                        next.delay[0] = 97;
                        next.reverb[1] = 69;
                    }
                    reference.setEffects(next);
                    hybrid.setEffects(next);
                }
                if (block == 555) {
                    applyWetEffects(reference);
                    applyWetEffects(hybrid);
                    reference.prepare(44_100);
                    hybrid.prepare(44_100);
                }
                boolean playing = block < 235 || block >= 555;
                reference.render(expected, playing, 0);
                hybrid.render(actual, playing, 0);
                for (int sample = 0; sample < expected.length; sample++) {
                    int difference = Math.abs(expected[sample] - actual[sample]);
                    if (difference > 1 && firstMismatch < 0) firstMismatch = block;
                    maximum = Math.max(maximum, difference);
                    dryCeiling = Math.max(dryCeiling, Math.abs(actual[sample]));
                }
                if (block >= 235 && block < 555) {
                    tail = Math.max(tail, hybrid.fxPeak(false) + hybrid.fxPeak(true));
                }
                if (Math.abs(reference.fxPeak(false) - hybrid.fxPeak(false)) > .000002f
                        || Math.abs(reference.fxPeak(true) - hybrid.fxPeak(true)) > .000002f
                        || Math.abs(reference.outputPeak - hybrid.outputPeak) > .000002f
                        || Math.abs(reference.outputRms - hybrid.outputRms) > .000002f) {
                    throw new AssertionError("Output bus meter difference at block " + block);
                }
            }
            if (maximum > 1 || tail <= 0 || dryCeiling > 29204 || !session.hasRenderedBus(COMPARE_ONLY)) {
                throw new AssertionError("Output bus Δ" + maximum + " at " + firstMismatch
                        + " ceiling=" + dryCeiling + " tail=" + tail);
            }
            verifyLimiter(session);
            System.out.println("Native output bus Δ" + maximum + "/720 blocks · tails, meters and limiter verified");
        }
    }

    private static void verifyLimiter(Session session) {
        if (!session.prepareBus(48_000, new NoutEffects.Settings(), 1)) {
            throw new AssertionError("Native limiter unavailable");
        }
        float[] source = new float[Session.HEAD_SAMPLES * NoutEngine.COUNT];
        short[] pcm = new short[Session.HEAD_SAMPLES];
        float[] meters = new float[4 + NoutEngine.COUNT];
        for (int sample = 0; sample < pcm.length; sample += 2) {
            source[sample] = 40_000;
            source[sample + 1] = -20_000;
        }
        if (session.renderBus(source, 1, 0, 1, null, null, 1, pcm, meters) < 0
                || pcm[0] != 29204 || pcm[1] != -14602) {
            throw new AssertionError("Limiter did not link the two channels at the expected ceiling");
        }
        java.util.Arrays.fill(source, 0, pcm.length, 10_000);
        session.renderBus(source, 1, 0, 1, null, null, 1, pcm, meters);
        int onset = pcm[0];
        for (int block = 1; block < 20; block++) session.renderBus(source, 1, 0, 1, null, null, 1, pcm, meters);
        if (onset < 7300 || onset > 7310 || pcm[0] < 9490 || pcm[0] > 9580) {
            throw new AssertionError("Limiter release changed: " + onset + " to " + pcm[0]);
        }
    }

    private static void verifyLayerReaders() {
        NoutWave.Sample[] samples = NoutWave.demos();
        try (Session session = openSession(samples)) {
            if (session == null) throw new AssertionError("Native Layers unavailable");
            NoutEngine reference = new NoutEngine(samples, NoutPerformance.THOR);
            NoutEngine hybrid = new NoutEngine(samples, NoutPerformance.THOR, session);
            setupWetHeads(reference, null, true);
            setupWetHeads(hybrid, null, true);
            NoutLayerMotion.Take motion = new NoutLayerMotion.Take(550,
                    new float[]{.19f, .8f, .34f}, new float[]{.19f, .57f, .9f});
            short[] expected = new short[Session.HEAD_SAMPLES], actual = new short[expected.length];
            int maximum = 0, first = -1;
            for (int block = 0; block < 600; block++) {
                if (block == 0 || block == 155 || block == 300) {
                    NoutEffects.Settings patch = new NoutEffects.Settings();
                    setLayerCorners(patch, block == 155);
                    reference.setEffects(patch);
                    hybrid.setEffects(patch);
                } else if (block == 75) {
                    reference.layers().setMotion(0, motion, true);
                    hybrid.layers().setMotion(0, motion, true);
                    reference.layers().move(1, .82f, .16f, false);
                    hybrid.layers().move(1, .82f, .16f, false);
                    reference.layers().move(2, .12f, .84f, false);
                    hybrid.layers().move(2, .12f, .84f, false);
                } else if (block == 245) {
                    reference.layers().setAmount(1, 0);
                    hybrid.layers().setAmount(1, 0);
                } else if (block == 335) {
                    reference.prepare(44_100);
                    hybrid.prepare(44_100);
                } else if (block == 380) {
                    reference.layers().setAmount(1, .63f);
                    hybrid.layers().setAmount(1, .63f);
                }
                reference.render(expected, true, 0);
                hybrid.render(actual, true, 0);
                for (int sample = 0; sample < actual.length; sample++) {
                    int difference = Math.abs(expected[sample] - actual[sample]);
                    maximum = Math.max(maximum, difference);
                    if (difference > 1 && first < 0) first = block;
                }
            }
            if (maximum > 1 || session.renderedLayerBlocks != 600) {
                throw new AssertionError("Native Layers Δ" + maximum + " at " + first
                        + ", processed " + session.renderedLayerBlocks + " blocks");
            }
            System.out.println("Native Layers Δ" + maximum + "/600 blocks · every corner effect and independent head motion");
        }
    }

    private static void verifyVolumeLayers() {
        NoutLayerVolume.Layout field = NoutLayerVolume.DEFAULT;
        float[] gains = new float[NoutLayerVolume.COUNT];
        for (int i = 0; i < gains.length; i++) {
            NoutLayerVolume.gainsAt(field, field.x(i), field.y(i), field.z(i), gains);
            if (gains[i] != 1) throw new AssertionError("Default volume site leaked: " + i);
        }
        for (int x = 1; x < 10; x++) {
            for (int y = 1; y < 10; y++) {
                for (int z = 1; z < 10; z++) {
                    NoutLayerVolume.gainsAt(field, x / 10f, y / 10f, z / 10f, gains);
                    float power = 0;
                    for (float gain : gains) power += gain * gain;
                    if (Math.abs(power - 1) > .000002f) throw new AssertionError("Volume blend power " + power);
                }
            }
        }
        NoutWave.Sample[] samples = NoutWave.demos();
        try (Session session = openSession(samples)) {
            if (session == null) throw new AssertionError("Native Volume FX unavailable");
            NoutEngine reference = new NoutEngine(samples, NoutPerformance.THOR);
            NoutEngine hybrid = new NoutEngine(samples, NoutPerformance.THOR, session);
            NoutEngine[] engines = {reference, hybrid};
            float[] xy = new float[2];
            int site = NoutLayerVolume.COUNT - 1, head = NoutEngine.COUNT - 1;
            NoutLayerVolume.touch(field.x(site), field.y(site), field.z(site), xy);
            NoutEffects.Settings patch = new NoutEffects.Settings();
            for (int slot = 0; slot < patch.layers.corners.length; slot++) {
                patch.layers.corners[slot] = new NoutLayerPatch.Corner(NoutLayerPatch.VOLUME_DEFAULTS[slot]);
            }
            NoutLayerMotion.Take take = new NoutLayerMotion.Take(720,
                    new float[]{xy[0], .3f, .8f}, new float[]{xy[1], .75f, .30f}, new float[]{field.z(site), .95f, .60f});
            for (NoutEngine engine : engines) {
                setupWetHeads(engine, null, true);
                engine.setEffects(patch);
                engine.layers().setVolumeLayout(field);
                engine.layers().show(true);
                engine.layers().move(head, xy[0], xy[1], field.z(site), false);
            }
            short[] expected = new short[Session.HEAD_SAMPLES], actual = new short[expected.length];
            boolean ninthOnLast = false;
            int max = 0;
            for (int block = 0; block < 340; block++) {
                if (block == 80) for (NoutEngine engine : engines) engine.layers().setMotion(head, take, true);
                if (block == 190) for (NoutEngine engine : engines) {
                    engine.layers().setVolumeLayout(field.weighted(3, 60).moved(3, .62f, .39f, .72f));
                }
                reference.render(expected, true, 0);
                hybrid.render(actual, true, 0);
                ninthOnLast |= (hybrid.layers().nativePlan().sounding & (1L << (head * NoutLayerPatch.COUNT + site))) != 0;
                for (int i = 0; i < expected.length; i++) max = Math.max(max, Math.abs(expected[i] - actual[i]));
            }
            if (!ninthOnLast || max > 1 || session.renderedLayerBlocks != 340) {
                throw new AssertionError("Volume routing or parity: ninth=" + ninthOnLast + ", Δ" + max
                        + ", blocks=" + session.renderedLayerBlocks);
            }
            System.out.println("Native Volume FX Δ" + max + "/340 blocks · XYZ motion, weighted cells, and site I on head 6");
        }
    }

    private static void verifyTerrain() {
        float[] gains = new float[NoutLayerPatch.COUNT];
        NoutTerrain hills = NoutTerrain.decode("C,2;.23,.33,0,50,30,100;.74,.65,4,75,42,62");
        hills.gains(.74f, .65f, gains);
        if (Math.abs(gains[4] - .62f) > .002f) throw new AssertionError("Terrain cell send");
        hills.gains(.23f, .33f, gains);
        if (gains[4] != 0) throw new AssertionError("Terrain dry zone");
        NoutTerrain dense = hills.withCount(48, new java.util.Random(41)).randomize(new java.util.Random(22));
        if (NoutTerrain.decode(dense.encode()).count != 48) throw new AssertionError("Terrain storage");
        for (boolean contours : new boolean[]{true, false}) {
            NoutTerrain layout = dense.withModel(contours);
            for (int y = 0; y <= 32; y++) for (int x = 0; x <= 32; x++) {
                layout.gains(x / 32f, y / 32f, gains);
                float total = 0;
                for (float gain : gains) total += gain;
                if (!(total >= 0 && total <= 1.00001f)) throw new AssertionError("Terrain send budget");
            }
        }

        NoutWave.Sample[] samples = NoutWave.demos();
        try (Session session = openSession(samples)) {
            if (session == null) throw new AssertionError("Terrain native FX unavailable");
            NoutEngine reference = new NoutEngine(samples, NoutPerformance.THOR);
            NoutEngine hybrid = new NoutEngine(samples, NoutPerformance.THOR, session);
            NoutEngine dry = new NoutEngine(samples, NoutPerformance.THOR);
            int head = NoutEngine.COUNT - 1;
            for (NoutEngine engine : new NoutEngine[]{reference, hybrid, dry}) {
                for (int i = 0; i < NoutEngine.COUNT; i++) engine.setMixer(i, -12, 0, i != head, false);
                engine.resetPosition(head, 4.6f, .29f, .75f);
                if (engine != dry) {
                    engine.setTerrain(hills);
                    engine.layers().move(head, .74f, .65f, true);
                    engine.layers().setAmount(head, .82f);
                }
            }
            short[] expected = new short[NoutEngine.BLOCK * 2], actual = expected.clone(), bypass = expected.clone();
            int max = 0, wetDifference = 0;
            for (int block = 0; block < 160; block++) {
                reference.render(expected, true, 0);
                hybrid.render(actual, true, 0);
                dry.render(bypass, true, 0);
                for (int i = 0; i < actual.length; i++) {
                    max = Math.max(max, Math.abs(expected[i] - actual[i]));
                    wetDifference = Math.max(wetDifference, Math.abs(actual[i] - bypass[i]));
                }
            }
            if (max > 1 || wetDifference < 40) throw new AssertionError("Sixth head terrain Δ" + max + ", wet " + wetDifference);
            System.out.println("Sixth head plays E/F through the terrain · native FX Δ" + max);
        }
    }

    private static void verifySpatialEngines() {
        NoutTerrain field = NoutTerrain.engineField("C,2;.18,.32,1,75,45,100;.60,.32,4,79,47,100");
        NoutWave.Sample[] samples = NoutWave.demos();
        try (Session session = openSession(samples)) {
            if (session == null) throw new AssertionError("Spatial sample readers unavailable");
            NoutEngine engine = new NoutEngine(samples, NoutPerformance.THOR, session);
            int index = NoutEngine.COUNT - 1;
            int touched = 1 << index;
            for (int h = 0; h < NoutEngine.COUNT; h++) engine.setMixer(h, -15, 0, h != index, false);
            engine.resetPosition(index, .58f, .04f, .35f);
            session.prepare(48_000, engine.heads);
            engine.setEngineField(field);
            engine.setFieldMapped(index, true);
            short[] pcm = new short[NoutEngine.BLOCK * 2];
            int tape = 0, grains = 0, pulsar = 0;
            for (int block = 0; block < 24; block++) {
                engine.render(pcm, true, 0, session);
                tape = Math.max(tape, peakOf(pcm));
            }
            engine.move(index, .58f, .32f, true, true, true);
            engine.render(pcm, true, touched, session);
            float initialMix = NoutEngine.displayedEngineWeight(engine.shownEngineMix(index), 1);
            if (!(initialMix > 0 && initialMix < .9f)) throw new AssertionError("Missing spatial crossfade " + initialMix);
            for (int block = 0; block < 36; block++) {
                engine.render(pcm, true, touched, session);
                grains = Math.max(grains, peakOf(pcm));
            }
            if (NoutEngine.displayedEngineWeight(engine.shownEngineMix(index), 1) < .96f) {
                throw new AssertionError("Grains region failed to take over");
            }
            engine.setFieldHold(index, true, true);
            engine.move(index, 3.1f, .32f, true, true, true);
            for (int block = 0; block < 24; block++) engine.render(pcm, true, touched, session);
            if (NoutEngine.displayedEngineWeight(engine.shownEngineMix(index), 1) < .95f) {
                throw new AssertionError("Hold blend did not preserve Grains across the boundary");
            }
            engine.setFieldHold(index, false, true);
            for (int block = 0; block < 48; block++) {
                engine.render(pcm, true, touched, session);
                pulsar = Math.max(pulsar, peakOf(pcm));
            }
            if (NoutEngine.displayedEngineWeight(engine.shownEngineMix(index), 4) < .95f
                    || tape < 20 || grains < 20 || pulsar < 20) {
                throw new AssertionError("Spatial readers failed to sound: " + tape + "/" + grains + "/" + pulsar);
            }
            engine.setFieldMapped(index,false);
            for (int block = 0; block < 40; block++) engine.render(pcm, true, touched, session);
            if (NoutEngine.displayedEngineWeight(engine.shownEngineMix(index), 4) > .001f) {
                throw new AssertionError("Fixed mode did not fade back to Tape");
            }
            System.out.println("Engine Field · head 6 Tape/Grains/native Pulsar, smoothed blend, held blend and Fixed return verified");
        }
    }

    private static void setLayerCorners(NoutEffects.Settings patch, boolean repeats) {
        NoutLayerPatch.Effect[] effects = repeats
                ? NoutLayerPatch.DEFAULTS
                : new NoutLayerPatch.Effect[]{NoutLayerPatch.Effect.FILTER, NoutLayerPatch.Effect.ROTARY,
                NoutLayerPatch.Effect.PITCH, NoutLayerPatch.Effect.BLUR};
        for (int i = 0; i < effects.length; i++) patch.layers.corners[i] = new NoutLayerPatch.Corner(effects[i]);
        if (!repeats) {
            patch.layers.corners[2].values[0] = 11;
            patch.layers.corners[2].values[2] = 68;
            patch.layers.corners[3].values[0] = 77;
        }
    }

    private static void verifyTransportFade() {
        short[] reference = new short[Session.HEAD_SAMPLES], nativePcm = new short[reference.length];
        for (int rate : new int[]{44_100, 48_000, 96_000}) {
            int frames = rate / 200;
            for (int direction : new int[]{1, -1}) {
                int position = direction > 0 ? 0 : frames;
                int previous = direction > 0 ? 0 : 24_000;
                for (int block = 0; block < 3; block++) {
                    java.util.Arrays.fill(reference, (short) 24_000);
                    java.util.Arrays.fill(nativePcm, (short) 24_000);
                    NoutTransportFade.apply(reference, position, direction, frames);
                    if (!fadeTransport(nativePcm, position, direction, frames)
                            || !java.util.Arrays.equals(reference, nativePcm)) {
                        throw new AssertionError("Transport ramp parity failed at " + rate);
                    }
                    for (int sample = 0; sample < nativePcm.length; sample += 2) {
                        int value = nativePcm[sample];
                        if ((value - previous) * direction < 0 || nativePcm[sample + 1] != value
                                || Math.abs(value - previous) > 175) {
                            throw new AssertionError("Transport ramp discontinuity at " + rate);
                        }
                        previous = value;
                    }
                    position = Math.max(0, Math.min(frames, position + direction * NoutEngine.BLOCK));
                }
                if (previous != (direction > 0 ? 24_000 : 0)) {
                    throw new AssertionError("Transport ramp failed to reach its endpoint");
                }
            }
        }
        System.out.println("5 ms transport fades matched at 44.1, 48 and 96 kHz");
    }

    private static void verifyPauseTails() {
        NoutWave.Sample[] samples = NoutWave.demos();
        short[] sustained = new short[48_000];
        for (int frame = 0; frame < sustained.length; frame++) {
            sustained[frame] = (short) Math.round(12_000 * Math.sin(2 * Math.PI * frame / 240));
        }
        samples[0] = new NoutWave.Sample(sustained, 48_000, 1);
        for (boolean echo : new boolean[]{true, false}) {
            try (Session session = openSession(samples)) {
                if (session == null) throw new AssertionError("Native pause effects unavailable");
                NoutEngine reference = new NoutEngine(samples, NoutPerformance.THOR);
                NoutEngine hybrid = new NoutEngine(samples, NoutPerformance.THOR, session);
                NoutEffects.Settings settings = new NoutEffects.Settings();
                settings.delayTime = 190;
                settings.feedback = 0;
                settings.predelay = 8;
                settings.decay = 6;
                if (echo) settings.delay[0] = 100;
                else settings.reverb[0] = 100;
                for (NoutEngine engine : new NoutEngine[]{reference, hybrid}) {
                    engine.resetPosition(0, 0, .19f, 1);
                    for (int head = 0; head < NoutEngine.COUNT; head++) {
                        engine.setMixer(head, -8, 0, head != 0, false);
                    }
                    engine.setOutputDb(-10);
                    engine.setEffects(settings);
                    engine.prepare(48_000);
                }
                short[] expected = new short[Session.HEAD_SAMPLES], actual = new short[expected.length];
                NoutTransportFade fade = new NoutTransportFade();
                fade.prepare(48_000, true);
                for (int block = 0; block <= 12; block++) {
                    boolean playing = block < 12;
                    boolean transport = fade.transport(playing);
                    float[] envelope = fade.inputEnvelope(playing, false);
                    reference.render(expected, transport, 0, null, envelope);
                    hybrid.render(actual, transport, 0, null, envelope);
                    checkPauseTailPcm(expected, actual);
                }
                if (!fade.silent() || !hybrid.effectTail()) throw new AssertionError("Pause lost the pending wet tail");
                if (echo) {
                    for (int sample = actual.length - 32; sample < actual.length; sample++) {
                        if (actual[sample] != 0) throw new AssertionError("Dry sound continued past the pause fade");
                    }
                    if (hybrid.fxPeak(false) != 0) throw new AssertionError("Delay arrived before Pause");
                }
                long cursor = hybrid.heads[0].cursor;
                int tailBlocks = 0, firstAudible = -1, tailPeak = 0;
                while (hybrid.effectTail() && tailBlocks < 240) {
                    reference.render(expected, false, 0);
                    hybrid.render(actual, false, 0);
                    checkPauseTailPcm(expected, actual);
                    if (hybrid.heads[0].cursor != cursor || reference.heads[0].cursor != cursor) {
                        throw new AssertionError("Playhead advanced during the paused wet tail");
                    }
                    for (short value : actual) {
                        int magnitude = Math.abs(value);
                        tailPeak = Math.max(tailPeak, magnitude);
                        if (magnitude > 20 && firstAudible < 0) firstAudible = tailBlocks;
                    }
                    tailBlocks++;
                }
                if (hybrid.effectTail() || reference.effectTail() || tailPeak <= 20
                        || echo && firstAudible < 20) {
                    throw new AssertionError((echo ? "Delay" : "Reverb") + " tail peak " + tailPeak
                            + " after " + tailBlocks + " blocks, first audible " + firstAudible
                            + ", pending=" + hybrid.effectTail() + "/" + reference.effectTail());
                }
                System.out.printf(java.util.Locale.US, "%s tail after Pause · first signal block %d · %d tail blocks%n",
                        echo ? "Delay" : "Reverb", firstAudible, tailBlocks);
            }
        }
    }

    private static void checkPauseTailPcm(short[] reference, short[] hybrid) {
        for (int index = 0; index < reference.length; index++) {
            if (Math.abs(reference[index] - hybrid[index]) > 1) {
                throw new AssertionError("Native and reference pause fades or tails differ");
            }
        }
    }

    private static void verifyPlaybackReaders() {
        NoutWave.Sample[] samples = NoutWave.demos();
        for (NoutWave.Sample sample : samples) {
            sample.prepareWavesets();
            sample.prepareFormants();
        }
        try (Session session = openSession(samples)) {
            if (session == null) throw new AssertionError("Native playback readers unavailable");
            session.allowHeadTaps = false;
            NoutEngine reference = new NoutEngine(samples, NoutPerformance.THOR);
            NoutEngine hybrid = new NoutEngine(samples, NoutPerformance.THOR, session);
            NoutPlayback.Settings wave = new NoutPlayback.Settings();
            wave.mode = NoutPlayback.Mode.WAVESETS;
            wave.waveGroup = 3;
            wave.waveDepth = 81;
            NoutPlayback.Settings formant = new NoutPlayback.Settings();
            formant.mode = NoutPlayback.Mode.FORMANT;
            formant.formantTune = 76;
            formant.formantRough = 71;
            formant.formantSub = 60;
            formant.formantShift = 8;
            NoutPlayback.Settings pulsar = new NoutPlayback.Settings();
            pulsar.mode = NoutPlayback.Mode.PULSAR;
            pulsar.pulsar.jitter = 79;
            pulsar.pulsar.spray = 47;
            pulsar.pulsar.reverse = 29;
            pulsar.pulsar.burst = 2;
            pulsar.pulsar.omit = 14;
            for (NoutEngine engine : new NoutEngine[]{reference, hybrid}) {
                engine.resetPosition(0, .48f, .12f, -.7f);
                engine.resetPosition(1, 1.64f, .39f, 1.5f);
                engine.resetPosition(2, 2.19f, .83f, .85f);
                engine.setMixer(3, -18, 0, true, false);
                engine.setMixer(1, -13, -43, false, false);
                engine.setPlayback(0, wave);
                engine.setPlayback(1, formant);
                engine.setPlayback(2, pulsar);
                applyWetEffects(engine);
                engine.setOutputDb(-9);
                engine.prepare(48_000);
            }
            session.prepare(48_000, hybrid.heads);
            short[] expected = new short[Session.HEAD_SAMPLES], actual = new short[expected.length];
            int maximum = 0, first = -1, visualDifference = -1;
            for (int block = 0; block < 620; block++) {
                if (block % 40 == 0) {
                    NoutPlayback.Settings settings = new NoutPlayback.Settings(wave);
                    settings.waveProcess = (block / 40) % 10;
                    settings.waveOrder = (block / 40) % 4;
                    settings.waveDetail = (block / 40) % 5;
                    reference.setPlayback(0, settings);
                    hybrid.setPlayback(0, settings);
                }
                if (block == 110 || block == 130 || block == 311 || block == 325) {
                    boolean held = block == 110 || block == 311;
                    reference.move(0, held ? 1.49f : -1, held ? .86f : -1, held, held, true);
                    hybrid.move(0, held ? 1.49f : -1, held ? .86f : -1, held, held, true);
                }
                if (block == 165) {
                    NoutPlayback.Settings frozen = new NoutPlayback.Settings(formant);
                    frozen.formantFreeze = true;
                    frozen.formantShift = -10;
                    reference.setPlayback(1, frozen);
                    hybrid.setPlayback(1, frozen);
                } else if (block == 280) {
                    reference.updateSample(2, samples[0]);
                    hybrid.updateSample(2, samples[0]);
                    session.installSample(2, session.prepareSample(samples[0]), samples[0]);
                } else if (block == 510) {
                    reference.prepare(44_100);
                    hybrid.prepare(44_100);
                    session.prepare(44_100, hybrid.heads);
                }
                boolean playing = block < 310 || block >= 328;
                int touched = block >= 110 && block < 130 || block >= 311 && block < 325 ? 1 : 0;
                reference.render(expected, playing, touched);
                hybrid.render(actual, playing, touched, session);
                for (int sample = 0; sample < actual.length; sample++) {
                    int difference = Math.abs(expected[sample] - actual[sample]);
                    maximum = Math.max(maximum, difference);
                    if (difference > 1 && first < 0) first = block;
                }
                if (visualDifference < 0 && (reference.heads[0].cursor != hybrid.heads[0].cursor
                        || reference.heads[0].visual.waves != hybrid.heads[0].visual.waves
                        || reference.heads[1].visual.formant != hybrid.heads[1].visual.formant
                        || reference.heads[2].visual.pulsar != hybrid.heads[2].visual.pulsar)) visualDifference = block;
            }
            if (maximum > 1 || visualDifference >= 0 || session.renderedReaderModes != 0b11100) {
                throw new AssertionError("Native playback readers Δ" + maximum + " at " + first
                        + ", visual mismatch at " + visualDifference + ", modes=" + session.renderedReaderModes);
            }
            System.out.println("Wavesets, Formant and Pulsar Δ" + maximum + "/620 blocks · controls, visuals and samples");
        }
    }

    private static void verifyFeedbackReader() {
        NoutWave.Sample[] samples = NoutWave.demos();
        try (Session session = openSession(samples)) {
            if (session == null) throw new AssertionError("Native Feedback unavailable");
            session.allowHeadTaps = false;
            NoutEngine engine = new NoutEngine(samples, NoutPerformance.THOR, session);
            short[] output = new short[Session.HEAD_SAMPLES];
            for (int rate : new int[]{48_000, 96_000}) {
                engine.prepare(rate);
                session.prepare(rate, engine.heads);
                for (int head = 0; head < NoutEngine.COUNT; head++) {
                    NoutPlayback.Settings settings = new NoutPlayback.Settings();
                    settings.mode = NoutPlayback.Mode.FEEDBACK;
                    settings.feedbackTime = 18;
                    settings.feedbackRegen = 100;
                    settings.feedbackSource = head % 4;
                    engine.setPlayback(head, settings);
                    engine.setMixer(head, -12, 0, false, false);
                    engine.resetPosition(head, head, .18f, 0);
                    engine.triggerExciter(head, NoutPlayback.Mode.FEEDBACK, NoutPlayback.STRIKE);
                }
                for (int block = 0; block < 160; block++) engine.render(output, false, (1 << NoutEngine.COUNT) - 1, session);
                for (NoutEngine.Head head : engine.heads) {
                    if (head.visual.feedback < 1) throw new AssertionError("Feedback did not sustain at " + rate);
                }
                engine.triggerExciter(0, NoutPlayback.Mode.FEEDBACK, NoutPlayback.DAMP);
                for (int block = 0; block < 20; block++) engine.render(output, true, 0, session);
                if (engine.heads[0].visual.feedback != 0 || engine.heads[1].visual.feedback < 1) {
                    throw new AssertionError("Feedback cut did not isolate its head at " + rate);
                }
            }
            System.out.println("Feedback · four injection sources, independent buffers, paused audition and cut at 48/96 kHz");
        }
    }

    private static void verifyFissureReader() {
        NoutWave.Sample[] samples = NoutWave.demos();
        for (int rate : new int[]{48_000, 96_000}) {
            try (Session session = openSession(samples)) {
                if (session == null) throw new AssertionError("Native Fissure unavailable");
                session.allowHeadTaps = false;
                NoutEngine engine = new NoutEngine(samples, NoutPerformance.THOR, session);
                short[] output = new short[Session.HEAD_SAMPLES];
                for (int head = 0; head < NoutEngine.COUNT; head++) {
                    NoutPlayback.Settings settings = new NoutPlayback.Settings();
                    settings.mode = NoutPlayback.Mode.FISSURE;
                    settings.fissureMaterial = head % 3;
                    settings.fissurePressure = 52;
                    settings.fissureMemory = 78;
                    engine.setPlayback(head, settings);
                    engine.setMixer(head, -12, 0, false, false);
                    engine.resetPosition(head, head * .7f, .18f, 0);
                }
                engine.prepare(rate);
                session.prepare(rate, engine.heads);
                for (int block = 0; block < 16; block++) engine.render(output, false, (1 << NoutEngine.COUNT) - 1, session);
                if (peakOf(output) != 0) throw new AssertionError("Fissure sounded before it was excited");

                for (int head = 0; head < NoutEngine.COUNT; head++) {
                    engine.triggerExciter(head, NoutPlayback.Mode.FISSURE, NoutPlayback.STRIKE);
                }
                long[] timings = new long[220];
                int peak = 0;
                for (int block = 0; block < timings.length; block++) {
                    if (block % 72 == 35) for (int head = 0; head < NoutEngine.COUNT; head++) {
                        engine.triggerExciter(head, NoutPlayback.Mode.FISSURE, NoutPlayback.FRACTURE);
                    }
                    long start = System.nanoTime();
                    engine.render(output, false, (1 << NoutEngine.COUNT) - 1, session);
                    timings[block] = System.nanoTime() - start;
                    peak = Math.max(peak, peakOf(output));
                }
                if (peak < 65 || peak >= 32_767) throw new AssertionError("Fissure strike level " + peak);
                for (NoutEngine.Head head : engine.heads) {
                    if (head.visual.fissure == 0) throw new AssertionError("Inactive Fissure body");
                }

                engine.triggerExciter(0, NoutPlayback.Mode.FISSURE, NoutPlayback.DAMP);
                engine.triggerExciter(1, NoutPlayback.Mode.FISSURE, NoutPlayback.STRIKE);
                for (int block = 0; block < 9; block++) engine.render(output, true, 0, session);
                if (engine.heads[0].visual.fissure != 0 || engine.heads[1].visual.fissure == 0) {
                    throw new AssertionError("Fissure Damp did not isolate the head");
                }

                NoutEngine.Motion motion = new NoutEngine.Motion(new float[]{.1f, 2.7f, 1.1f},
                        new float[]{.94f, .18f, .42f}, 300, null);
                engine.setMotion(0, motion, true);
                for (int block = 0; block < 24; block++) engine.render(output, true, 0, session);
                if (engine.heads[0].visual.fissure == 0) throw new AssertionError("Recorded motion did not excite Fissure");
                java.util.Arrays.sort(timings);
                System.out.printf(java.util.Locale.US, "Fissure at %d Hz · six bodies, strike, fracture, damp and ring motion · p99 %.3f ms%n",
                        rate, timings[(int) (timings.length * .99)] / 1_000_000.0);
            }
        }
    }

    private static void verifyExciterThresholds() {
        NoutWave.Sample[] samples = NoutWave.demos();
        for (NoutPlayback.Mode mode : new NoutPlayback.Mode[]{NoutPlayback.Mode.FEEDBACK, NoutPlayback.Mode.FISSURE}) {
            try (Session session = openSession(samples)) {
                if (session == null) throw new AssertionError("Native threshold test unavailable");
                session.allowHeadTaps = false;
                NoutEngine engine = new NoutEngine(samples, NoutPerformance.THOR, session);
                short[] pcm = new short[Session.HEAD_SAMPLES];
                NoutPlayback.Settings config = new NoutPlayback.Settings();
                config.mode = mode;
                config.feedbackSource = 1;
                config.feedbackTime = 18;
                for (int head = 1; head < NoutEngine.COUNT; head++) engine.setMixer(head, -12, 0, true, false);
                engine.setPlayback(0, config);
                engine.resetPosition(0, 0, .29f, 0);
                engine.prepare(48_000);
                session.prepare(48_000, engine.heads);
                for (int i = 0; i < 12; i++) {
                    engine.render(pcm, true, 0, session);
                    if (peakOf(pcm) != 0) throw new AssertionError(mode + " fired below its threshold");
                }

                NoutPlayback.Settings above = new NoutPlayback.Settings(config);
                above.fissurePressure = 80;
                above.feedbackRegen = 100;
                engine.setPlayback(0, above);
                int peak = 0;
                for (int i = 0; i < 18; i++) {
                    engine.render(pcm, false, 1, session);
                    peak = Math.max(peak, peakOf(pcm));
                }
                if (peak < 60) throw new AssertionError(mode + " pressure/regen crossing did not excite the reader");

                engine.triggerExciter(0, mode, NoutPlayback.DAMP);
                for (int i = 0; i < 36; i++) {
                    engine.render(pcm, true, 0, session);
                    if (i >= 18 && peakOf(pcm) > 1) throw new AssertionError(mode + " re-fired after Damp/Cut");
                }

                engine.setPlayback(0, config);
                NoutEngine.Motion take = new NoutEngine.Motion(
                        new float[]{.2f, 2.55f, .7f}, new float[]{.85f, .15f, .47f}, 290, null);
                engine.setMotion(0, take, true);
                peak = 0;
                for (int i = 0; i < 65; i++) {
                    engine.render(pcm, true, 0, session);
                    peak = Math.max(peak, peakOf(pcm));
                }
                if (peak < 60) throw new AssertionError(mode + " did not rearm and respond to recorded motion");

                NoutPlayback.Settings off = new NoutPlayback.Settings(above);
                off.fissureThreshold = off.feedbackThreshold = 0;
                engine.setPlayback(0, off);
                engine.triggerExciter(0, mode, NoutPlayback.DAMP);
                for (int i = 0; i < 36; i++) {
                    engine.render(pcm, true, 0, session);
                    if (i >= 18 && peakOf(pcm) > 1) throw new AssertionError(mode + " Threshold Off auto-triggered");
                }
            }
        }
        System.out.println("Feedback and Fissure thresholds · idle below threshold, automatic attack, motion rearm, Damp/Cut latch and Off");
    }

    private static int peakOf(short[] samples) {
        int peak = 0;
        for (short value : samples) peak = Math.max(peak, Math.abs((int) value));
        return peak;
    }

    private static void verifyLoopOptions() {
        NoutWave.Sample[] samples = NoutWave.demos();
        short[] mono = new short[15_137];
        for (int i = 0; i < mono.length; i++) {
            mono[i] = (short) (Math.sin(i * .13) * 6900 + Math.cos(i * .021) * 2900);
        }
        samples[1] = new NoutWave.Sample(mono, 32_000, 1);
        try (Session session = openSession(samples)) {
            if (session == null) throw new AssertionError("Native Loop options unavailable");
            session.allowHeadTaps = false;
            NoutEngine reference = new NoutEngine(samples, NoutPerformance.THOR);
            NoutEngine hybrid = new NoutEngine(samples, NoutPerformance.THOR, session);
            NoutEngine[] engines = {reference, hybrid};
            NoutPlayback.Settings[] options = new NoutPlayback.Settings[NoutEngine.COUNT];
            for (int head = 0; head < options.length; head++) {
                NoutPlayback.Settings settings = options[head] = new NoutPlayback.Settings();
                settings.pitchLock = head != 1;
                settings.fitRings = head != 0;
                for (NoutEngine engine : engines) {
                    engine.setPlayback(head, settings);
                    engine.resetPosition(head, (head + .4f) % 3, .09f + head * .27f, head == 1 ? -1.4f : .63f);
                    engine.setMixer(head, -15, head * 28 - 44, false, false);
                }
            }
            for (NoutEngine engine : engines) {
                engine.setLoopSeam(18, 45);
                applyWetEffects(engine);
                engine.setOutputDb(-6);
                engine.prepare(48_000);
            }
            session.prepare(48_000, hybrid.heads);
            short[] expected = new short[Session.HEAD_SAMPLES];
            short[] actual = new short[expected.length];
            int maximum = 0, peak = 0;
            long[] elapsed = new long[480];
            for (int block = 0; block < elapsed.length; block++) {
                boolean playing = block < 247 || block >= 280;
                boolean bareScrub = block >= 237 && block < 245;
                boolean scrub = block >= 166 && block < 183 || block >= 251 && block < 274;
                int scrubHead = bareScrub ? 3 : 2;
                for (NoutEngine engine : engines) {
                    if (block == 47) engine.setRate(0, -.83f);
                    if (block == 76) engine.setRate(2, 1f);
                    if (block == 101) engine.setRate(1, 0f);
                    if (block == 121) {
                        engine.setRate(1, .91f);
                        engine.seekHead(1, 1.6f, .995f, true);
                    }
                    if (block == 144) {
                        engine.matchSource(1, true);
                        engine.setLoopSeam(0, 10);
                    }
                    if (scrub || bareScrub) {
                        float phase = .96f + (block % 18) * .013f;
                        engine.move(scrubHead, 2.37f, (float) NoutEngine.wrap(phase), true, true, playing,
                                block * 5L, bareScrub ? Float.NaN : block < 260 ? .34f : -.31f);
                    }
                    if (block == 183 || block == 274) engine.move(2, -1, -1, false, false, playing);
                    if (block == 245) engine.move(3, -1, -1, false, false, playing);
                    if (block == 205) engine.updateSample(2, samples[1]);
                    if (block == 233) engine.setPlayback(3, new NoutPlayback.Settings());
                    if (block == 302) engine.setPlayback(3, options[3]);
                    if (block == 337) engine.setLoopSeam(25, 62);
                    if (block == 373) engine.prepare(44_100);
                }
                if (block == 205) session.installSample(2, session.prepareSample(samples[1]), samples[1]);
                if (block == 373) session.prepare(44_100, hybrid.heads);
                int touched = scrub || bareScrub ? 1 << scrubHead : 0;
                reference.render(expected, playing, touched);
                long start = System.nanoTime();
                hybrid.render(actual, playing, touched, session);
                elapsed[block] = System.nanoTime() - start;
                for (int sample = 0; sample < actual.length; sample++) {
                    int difference = Math.abs(expected[sample] - actual[sample]);
                    if (difference > 1) {
                        throw new AssertionError("Native Loop options Δ" + difference + " at block " + block
                                + " sample " + sample + " expected " + expected[sample] + " got " + actual[sample]);
                    }
                    maximum = Math.max(maximum, difference);
                    peak = Math.max(peak, Math.abs(actual[sample]));
                }
                for (int head = 0; head < options.length; head++) {
                    if (reference.heads[head].cursor != hybrid.heads[head].cursor) {
                        throw new AssertionError("Native Loop options moved the cursor at block " + block + " head " + head);
                    }
                }
            }
            if (session.renderedLoopOptions != 0b1111 || peak < 100) {
                throw new AssertionError("Missing audible native Loop option combinations: " + session.renderedLoopOptions);
            }
            java.util.Arrays.sort(elapsed);
            System.out.printf(java.util.Locale.US,
                    "Pitch Lock and Fit Rings Δ%d/%d blocks · rate, cue, tape, sample and route changes · p99 %.3f ms%n",
                    maximum, elapsed.length, elapsed[elapsed.length * 99 / 100] / 1_000_000.0);
        }
    }

    private static void assertGrainState(NoutEngine.Head reference, NoutEngine.Head hybrid,
                                         int block, int head) {
        if (reference.cursor != hybrid.cursor || reference.grainDensity != hybrid.grainDensity
                || reference.motionPhase != hybrid.motionPhase
                || reference.events.remaining != hybrid.events.remaining
                || reference.events.randomState() != hybrid.events.randomState()) {
            throw new AssertionError("Grains clock or scheduler changed at " + block + " head " + head);
        }
        for (int index = 0; index < reference.events.voices.length; index++) {
            if (reference.visual.grains.get(index) != hybrid.visual.grains.get(index)) {
                throw new AssertionError("Grain cloud changed at " + block + " head " + head
                        + " voice " + index);
            }
        }
    }

    private static void benchmarkWetHeadTaps() {
        NoutWave.Sample[] samples = NoutWave.demos();
        double javaP99 = benchmarkWetHeads(samples, false, false);
        double dualP99 = benchmarkWetHeads(samples, true, false);
        double hybridP99 = benchmarkWetHeads(samples, true, true);
        System.out.printf(java.util.Locale.US,
                "Four wet Grains p99 · Java %.3f ms · dual %.3f ms · native Grains state %.3f ms%n",
                javaP99, dualP99, hybridP99);
    }

    private static double benchmarkWetHeads(NoutWave.Sample[] samples, boolean useNative, boolean skipReads) {
        Session session = useNative ? openSession(samples) : null;
        if (useNative && session == null) throw new AssertionError("Native benchmark unavailable");
        NoutEngine engine = new NoutEngine(samples, NoutPerformance.THOR, session);
        try {
            if (session != null) session.allowReadSkipping = skipReads;
            setupWetHeads(engine, session, false);
            short[] output = new short[NoutEngine.BLOCK * 2];
            for (int block = 0; block < 300; block++) engine.render(output, true, 0, session);
            long[] timings = new long[960];
            for (int block = 0; block < timings.length; block++) {
                long start = System.nanoTime();
                engine.render(output, true, 0, session);
                timings[block] = System.nanoTime() - start;
            }
            if (session != null && (session.selectedHeads != 0b1111 || session.rejectedTaps != 0
                    || skipReads && session.ownedGrainBlocks < 3500)) {
                throw new AssertionError("Wet Grains benchmark did not use the expected taps");
            }
            java.util.Arrays.sort(timings);
            return timings[(int) (timings.length * .99)] / 1_000_000.0;
        } finally {
            if (session != null) session.close();
        }
    }

    private static void verifyLiveGrains() {
        NoutWave.Sample[] samples = NoutWave.demos();
        NoutEngine engine = new NoutEngine(samples, NoutPerformance.THOR);
        Session session = openSession(samples);
        if (session == null) throw new AssertionError("Native Grains session unavailable");
        try {
            NoutPlayback.Settings[] settings = new NoutPlayback.Settings[NoutEngine.COUNT];
            for (int head = 0; head < settings.length; head++) {
                NoutPlayback.Settings grains = settings[head] = new NoutPlayback.Settings();
                grains.mode = NoutPlayback.Mode.GRAINS;
                grains.size = 120;
                grains.density = 240;
                grains.pitch = head * 6 - 7;
                grains.spray = 20;
                grains.spread = 100;
                grains.scatter = 100;
                grains.reverse = 50;
                grains.grainWindow = head % NoutPulsar.WINDOWS.length;
                float radius = head < 3 ? head + .45f : head;
                float phase = head * .23f + .11f;
                float rate = (head & 1) == 0 ? 1.0f : -.75f;
                engine.resetPosition(head, radius, phase, rate);
                session.setPosition(head, radius, phase);
                session.setRate(head, rate);
                engine.setMixer(head, -15, 0, false, false);
                session.setMixer(head, engine.heads[head].level, 0, false, false);
                engine.setPlayback(head, grains);
                session.setMode(head, grains);
            }
            session.setOutputGain((float) Math.pow(10, NoutEngine.OUTPUT_DEFAULT_DB / 20.0));
            engine.prepare(48_000);
            session.prepare(48_000, engine.heads);
            short[] block = new short[NoutEngine.BLOCK * 2];
            long[] renderTimes = new long[512];
            int maximum = 0, firstMismatch = -1;
            long energy = 0;
            for (int index = 0; index < 512; index++) {
                if (index == 80) {
                    engine.matchSource(1, true);
                    session.setSourceGain(1, samples[1].matchedGain());
                } else if (index == 116) {
                    engine.setLoopSeam(36, 12);
                    session.setLoopSeam(36, 12 * .01f);
                } else if (index == 164) {
                    NoutPlayback.Settings frozen = new NoutPlayback.Settings(settings[2]);
                    frozen.freeze = true;
                    frozen.grainWindow = 4;
                    engine.setPlayback(2, frozen);
                    session.setMode(2, frozen);
                } else if (index == 210) {
                    engine.setRate(1, .85f);
                    session.setRate(1, .85f);
                } else if (index == 244) {
                    engine.setMotion(0, new NoutEngine.Motion(
                            new float[]{.4f, 1.7f, 2.1f}, new float[]{.96f, .14f, .67f}, 444, null), true);
                } else if (index == 306 || index == 330) {
                    boolean held = index == 306;
                    float radius = held ? 1.2f : -1, phase = held ? .71f : -1;
                    engine.move(0, radius, phase, held, held, true, index * 6L, Float.NaN);
                    session.mirrorMove(0, engine.heads[0], radius, phase, true);
                } else if (index == 380) {
                    engine.prepare(44_100);
                    session.prepare(44_100, engine.heads);
                }
                int touched = index >= 306 && index < 330 ? 1 : 0;
                long started = System.nanoTime();
                engine.render(block, true, touched);
                int delta = session.render(block, true, touched, 3, engine);
                renderTimes[index] = System.nanoTime() - started;
                if (delta < 0) throw new AssertionError("Grains block missing: " + index);
                if (delta > 1 && firstMismatch < 0) firstMismatch = index;
                maximum = Math.max(maximum, delta);
                for (short value : block) energy += (long) value * value;
            }
            if (energy == 0 || maximum > 1) {
                throw new AssertionError("Live Grains Δ" + maximum + " starting at block " + firstMismatch);
            }
            java.util.Arrays.sort(renderTimes);
            System.out.printf(java.util.Locale.US,
                    "Live Grains Δ%d/512 blocks, six heads and 44.1 kHz reopen · combined p99 %.3f ms%n",
                    maximum, renderTimes[506] / 1_000_000.0);
        } finally {
            session.close();
        }
    }

    private static int motionParity() {
        NoutWave.Sample[] samples = NoutWave.demos();
        NoutEngine engine = new NoutEngine(samples, NoutPerformance.THOR);
        Session session = openSession(samples);
        if (session == null) return -1;
        try {
            for (int head = 0; head < NoutEngine.COUNT; head++) {
                engine.setMixer(head, -15, 0, head > 1, false);
                session.setMixer(head, engine.heads[head].level, 0, head > 1, false);
                engine.resetPosition(head, head + .15f * (head < 3 ? 1 : 0), .95f, 1f);
                session.setPosition(head, engine.heads[head].radius, .95f);
                session.setRate(head, 1f);
            }
            engine.setLoopSeam(41, 17);
            session.setLoopSeam(41, .17f);
            session.setOutputGain((float) Math.pow(10, NoutEngine.OUTPUT_DEFAULT_DB / 20.0));
            engine.prepare(48_000);
            session.prepare(48_000, engine.heads);
            NoutEngine.MotionClock clock = new NoutEngine.MotionClock("fixture", 432);
            NoutEngine.Motion a = new NoutEngine.Motion(
                    new float[]{.15f, 1.82f, 2.65f}, new float[]{.94f, .08f, .27f, .54f}, 432, clock);
            NoutEngine.Motion b = new NoutEngine.Motion(
                    new float[]{2.1f, .8f, 1.25f}, null, 432, clock);
            engine.setMotion(0, a, true);
            engine.setMotion(1, b, true);
            short[] block = new short[NoutEngine.BLOCK * 2];
            int maximum = 0;
            for (int index = 0; index < 320; index++) {
                if (index == 180) engine.setMotion(0, a, false);
                if (index == 208) engine.setMotion(0, a, true);
                engine.render(block, true, 0);
                int delta = session.render(block, true, 0, 2, engine);
                if (delta < 0) return -1;
                maximum = Math.max(maximum, delta);
            }
            return maximum;
        } finally {
            session.close();
        }
    }

    private static int tapeParity() {
        NoutWave.Sample[] samples = NoutWave.demos();
        NoutEngine engine = new NoutEngine(samples, NoutPerformance.THOR);
        Session session = openSession(samples);
        if (session == null) return -1;
        try {
            for (int head = 0; head < NoutEngine.COUNT; head++) {
                int db = head == 0 ? -15 : -48;
                engine.setMixer(head, db, 0, head != 0, false);
                session.setMixer(head, engine.heads[head].level, 0, head != 0, false);
            }
            engine.resetPosition(0, .35f, .98f, 1f);
            session.setPosition(0, .35f, .98f);
            engine.setOutputDb(12);
            session.setOutputGain((float) Math.pow(10, 12 / 20.0));
            short[] output = new short[NoutEngine.BLOCK * 2];
            int maximum = 0;
            for (int stage = 0; stage < 6; stage++) {
                boolean running = stage == 5;
                boolean held = stage < 4;
                if (stage != 1 && !running) {
                    float radius = held ? stage == 3 ? .8f : .35f : -1f;
                    float phase = held ? .3f : -1f;
                    float velocity = stage == 0 ? .45f : stage == 3 ? -.6f : 0f;
                    engine.move(0, radius, phase, held, held, false, 1_000 + stage * 250, velocity);
                    session.mirrorMove(0, engine.heads[0], radius, phase, false);
                }
                if (stage == 0 || stage == 1 || running) {
                    int rate = stage == 1 ? 44_100 : 48_000;
                    engine.prepare(rate);
                    session.setOutputRate(rate);
                }
                for (int block = 0; block < 48; block++) {
                    int touched = held ? 1 : 0;
                    engine.render(output, running, touched);
                    int delta = session.render(output, running, touched, held ? 2 : 1);
                    if (delta < 0) return -1;
                    maximum = Math.max(maximum, delta);
                }
            }
            return maximum;
        } finally {
            session.close();
        }
    }

    private static String loopParity() {
        NoutWave.Sample[] samples = NoutWave.demos();
        NoutEngine engine = new NoutEngine(samples, NoutPerformance.THOR);
        for (int head = 0; head < NoutEngine.COUNT; head++) {
            engine.setMixer(head, head == 0 ? -11 : -48, 0, head != 0, false);
        }
        engine.resetPosition(0, .35f, .18f, 1f);
        int blocks = 48;
        short[] javaOutput = new short[blocks * NoutEngine.BLOCK * 2];
        short[] block = new short[NoutEngine.BLOCK * 2];
        for (int index = 0; index < blocks; index++) {
            engine.render(block, true, 0);
            System.arraycopy(block, 0, javaOutput, index * block.length, block.length);
        }
        short[][] pcm = new short[samples.length][];
        int[] rates = new int[samples.length], channels = new int[samples.length];
        for (int index = 0; index < samples.length; index++) {
            pcm[index] = samples[index].pcm;
            rates[index] = samples[index].rate;
            channels[index] = samples[index].channels;
        }
        short[] nativeOutput = nativeRenderLoop(java.util.Arrays.copyOf(pcm, 4),
                java.util.Arrays.copyOf(rates, 4), java.util.Arrays.copyOf(channels, 4),
                blocks * NoutEngine.BLOCK);
        if (nativeOutput == null || nativeOutput.length != javaOutput.length) return "Loop fixture failed";
        int maximum = 0;
        long energy = 0;
        for (int index = 0; index < javaOutput.length; index++) {
            int difference = nativeOutput[index] - javaOutput[index];
            maximum = Math.max(maximum, Math.abs(difference));
            energy += (long) difference * difference;
        }
        double rms = Math.sqrt(energy / (double) javaOutput.length);
        return String.format(java.util.Locale.US, "Loop Δ%d/%.2f", maximum, rms);
    }

    private static String grainParity() {
        NoutWave.Sample[] samples = NoutWave.demos();
        NoutEngine engine = new NoutEngine(samples, NoutPerformance.THOR);
        for (int head = 0; head < NoutEngine.COUNT; head++) {
            engine.setMixer(head, head == 0 ? -11 : -48, 0, head != 0, false);
        }
        NoutPlayback.Settings settings = new NoutPlayback.Settings();
        settings.mode = NoutPlayback.Mode.GRAINS;
        settings.size = 120;
        settings.density = 240;
        settings.spray = 20;
        settings.pitch = -7;
        settings.spread = 100;
        settings.scatter = 100;
        settings.reverse = 50;
        engine.setPlayback(0, settings);
        engine.resetPosition(0, .45f, .11f, 1f);
        int blocks = 48;
        short[] javaOutput = new short[blocks * NoutEngine.BLOCK * 2];
        short[] block = new short[NoutEngine.BLOCK * 2];
        for (int index = 0; index < blocks; index++) {
            engine.render(block, true, 0);
            System.arraycopy(block, 0, javaOutput, index * block.length, block.length);
        }
        short[][] pcm = new short[samples.length][];
        int[] rates = new int[samples.length], channels = new int[samples.length];
        for (int index = 0; index < samples.length; index++) {
            pcm[index] = samples[index].pcm;
            rates[index] = samples[index].rate;
            channels[index] = samples[index].channels;
        }
        short[] nativeOutput = nativeRenderGrains(java.util.Arrays.copyOf(pcm, 4),
                java.util.Arrays.copyOf(rates, 4), java.util.Arrays.copyOf(channels, 4),
                blocks * NoutEngine.BLOCK);
        if (nativeOutput == null || nativeOutput.length != javaOutput.length) return "Grain fixture failed";
        int maximum = 0;
        long energy = 0;
        for (int index = 0; index < javaOutput.length; index++) {
            int difference = nativeOutput[index] - javaOutput[index];
            maximum = Math.max(maximum, Math.abs(difference));
            energy += (long) difference * difference;
        }
        double rms = Math.sqrt(energy / (double) javaOutput.length);
        return String.format(java.util.Locale.US, "Grain Δ%d/%.2f", maximum, rms);
    }

    private static native String nativeProbe();
    private static native boolean nativeFadeTransport(short[] pcm, int position, int direction, int frames);
    private static native boolean nativeRenderLoopReader(long session, int head, int reset, int first,
                                                         int end, int outputFrame, int loopOptions,
                                                         double[] frames, float[] mix, float[] scrubLeft, float[] scrubRight);
    private static native long nativeRenderReader(long session, int head, int mode, int reset, int first, int end,
                                                   double[] frames, double[] phase, int[] options, float[] settings,
                                                   float[] gain, float[] step, double overlap, float[] mix);
    private static native long nativeOpenOutput(int[] config);
    private static native boolean nativeStartOutput(long output);
    private static native int nativeEnqueueOutput(long output, short[] pcm);
    private static native int nativeOutputUnderruns(long output);
    private static native int nativeRecoverOutputStart(long output);
    private static native void nativeCloseOutput(long output);
    private static native long nativeCreateSession(short[][] pcm, int[] rates, int[] channels,
                                                    Object[][] analysis, int outputRate);
    private static native long nativePrepareSample(short[] pcm, int rate, int channels, Object[] analysis);
    private static native boolean nativeInstallPreparedSample(long session, int ring, long sample);
    private static native void nativeFlushCommands(long session);
    private static native void nativeCloseSession(long session);
    private static native boolean nativePrepareBus(long session, int rate, int[] settings, float gain);
    private static native void nativeConfigureSends(long session, int[] delay, int[] reverb);
    private static native void nativeConfigureBus(long session, int[] settings);
    private static native void nativeClearBusTails(long session);
    private static native int nativeRenderBus(long session, float[] heads, int javaHeads, int nativeHeads,
                                              int audibleHeads, int[] slots, float[] envelopes, long sounding,
                                              int replaced, float[] inputGain, float targetGain,
                                              short[] pcm, float[] meters);
    private static native int nativeRenderSession(long session, short[] reference, int frames,
                                                  int comparisonKind, boolean transport,
                                                  int touchedHeads, int motionMask,
                                                  float[] motion, int grainLimit);
    private static native int nativeRenderTaps(long session, float[] taps, double[] headStates,
                                               int wanted, int headOwners, boolean directTaps, boolean transport,
                                               int touchedHeads, int motionMask, float[] motion,
                                               int grainLimit);
    private static native String nativeSessionStatus(long session);
    private static native void nativeSetSessionOutputRate(long session, int rate);
    private static native void nativeSetSessionPreparedHead(long session, int head,
            float radius, float speed, double[] phase, double[] beforeSeek, double scrubPhase,
            int grainRandom);
    private static native void nativeSetSessionOutputGain(long session, float gain);
    private static native void nativeSetSessionSourceGain(long session, int ring, float gain);
    private static native void nativeSetSessionLoopSeam(long session, int milliseconds, float duck);
    private static native void nativeSetSessionMixer(long session, int head, float level, float pan,
                                                     boolean muted, boolean solo);
    private static native void nativeSetSessionPosition(long session, int head, float radius, float phase);
    private static native void nativeSetSessionCuePosition(long session, int head, float phase);
    private static native void nativeSetSessionRate(long session, int head, float rate);
    private static native void nativeSetSessionMode(long session, int head, int mode, int flags);
    private static native void nativeSetSessionGrains(long session, int head, int size, int density,
            int spray, int spread, int scatter, int reverse, float pitchRatio, boolean freeze, int window);
    private static native void nativeSetSessionScrub(long session, int head, float radius, float phase,
                                                     float velocity, boolean held,
                                                     boolean velocityDriven, boolean positionServo,
                                                     boolean radialHeld, boolean snapRadius,
                                                     boolean refreshTarget, float cueAngle,
                                                     boolean grainPreview);
    private static native short[] nativeRenderLoop(short[][] pcm, int[] rates, int[] channels, int frames);
    private static native short[] nativeRenderGrains(short[][] pcm, int[] rates, int[] channels, int frames);
}

