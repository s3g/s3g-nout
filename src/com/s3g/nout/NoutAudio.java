package com.s3g.nout;

import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Process;
import android.util.Log;

import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.locks.LockSupport;

final class NoutAudio {
    private static final String AUDIO_LOG = "NOUT-audio";

    private static final class OutputDisconnected extends IOException {
        OutputDisconnected() { super("Audio output disconnected"); }
    }
    static final int MIC_SECONDS = 30;
    private static final int AUDIOHUB_FAST_FRAMES = 1920;
    private static final int AUDIOHUB_STARTUP_FRAMES = 2880;
    private static final int AUDIOHUB_DENSE_FRAMES = 2400;
    private static final int AUDIOHUB_MAX_FRAMES = 3840;
    private static final long AUDIOHUB_WARM_NS = 1_250_000_000L;

    private static final class OutputRequest {
        final int rate;
        final AudioDeviceInfo audiohub;

        OutputRequest(int rate, AudioDeviceInfo audiohub) {
            this.rate = rate;
            this.audiohub = audiohub;
        }
    }

    private volatile OutputRequest outputRequest = new OutputRequest(0, null);
    volatile String outputDeviceName = "";
    volatile boolean outputRateFallback;
    final NoutEngine engine;
    final NoutPerformance performance;
    private final NoutNative.Session nativeSession;
    private final NoutLfo lfo;
    private NoutRenderProfile profile;
    private final HeadControls[] controls = new HeadControls[NoutEngine.COUNT];
    private final int[] delaySends = new int[NoutEngine.COUNT], reverbSends = new int[NoutEngine.COUNT];
    private NoutEffects.Settings baseEffects = new NoutEffects.Settings();
    private final Thread thread;
    private final NoutTransportFade transportFade = new NoutTransportFade();
    private final ConcurrentLinkedQueue<Runnable> commands = new ConcurrentLinkedQueue<>();
    private volatile boolean closed;
    private volatile boolean oboeRequested;
    private volatile boolean keepOutputOpen, idleOpenFailed;
    private volatile boolean spillOnPause = true;
    private volatile boolean sendingTail;
    volatile boolean oboeActive;
    volatile boolean playing, active;
    volatile boolean outputIdle;
    volatile int outputStarts;
    private volatile int auditionMask;
    private final AtomicLongArray exciterPreviews = new AtomicLongArray(NoutEngine.COUNT);
    volatile int outputRate, bufferFrames, underruns;
    volatile int renderAveragePercent, renderPeakPercent, deadlineMisses;
    volatile boolean fast;
    volatile String error = "";
    private long renderWindowStart, renderWindowTotal, renderWindowPeak;
    private int renderWindowBlocks;
    private int drainFrames, startupSilenceFrames, tailFadePosition;

    private static final class HeadControls {
        float rate, liveRate, liveLevel, livePan;
        int level, pan, zone = 100, liveZone = -1;
        boolean mute, solo;
        NoutPlayback.Settings playback, livePlayback;

        HeadControls(int head, NoutEngine.Head state) {
            rate = liveRate = state.rate;
            level = NoutEngine.defaultHeadDb(head);
            liveLevel = level;
            playback = state.settings;
            livePlayback = new NoutPlayback.Settings(playback);
        }
    }

    NoutAudio(NoutWave.Sample[] samples) { this(samples, NoutPerformance.STANDARD); }

    NoutAudio(NoutWave.Sample[] samples, NoutPerformance performance) {
        this.performance = performance;
        nativeSession = performance.high ? NoutNative.openSession(samples) : null;
        engine = new NoutEngine(samples, performance, nativeSession);
        lfo = performance.high ? new NoutLfo() : null;
        for (int head = 0; head < controls.length; head++) controls[head] = new HeadControls(head, engine.heads[head]);
        if (nativeSession != null) {
            nativeSession.setOutputGain(amplitude(NoutEngine.OUTPUT_DEFAULT_DB));
            for (int head = 0; head < NoutEngine.COUNT; head++) {
                NoutEngine.Head state = engine.heads[head];
                nativeSession.setMixer(head, state.level, 0, state.mute, state.solo);
                nativeSession.setPosition(head, state.radius, state.phaseOf(Math.round(state.radius)));
                nativeSession.setRate(head, state.rate);
                nativeSession.setMode(head, state.settings);
            }
        }
        thread = new Thread(this::run, "NOUT audio");
        thread.start();
    }

    private static float amplitude(float db) { return (float) Math.pow(10, db / 20.0); }

    void command(Runnable command) {
        commands.add(command);
        LockSupport.unpark(thread);
    }

    void move(int head, float radius, float phase, boolean held, boolean angular) {
        move(head, radius, phase, held, angular, 0, Float.NaN);
    }

    void move(int head, float radius, float phase, boolean held, boolean angular,
              long eventTime, float angularVelocity) {
        command(() -> {
            boolean activePlayback = playing && active;
            engine.move(head, radius, phase, held, angular, activePlayback, eventTime, angularVelocity);
            if (nativeSession != null) nativeSession.mirrorMove(head,
                    engine.heads[head], radius, phase, activePlayback);
        });
    }

    void seekHead(int head, float radius, float phase) {
        command(() -> {
            boolean activePlayback = playing && active;
            engine.seekHead(head, radius, phase, activePlayback);
            if (nativeSession != null) {
                nativeSession.mirrorMove(head, engine.heads[head], radius, phase, activePlayback);
                nativeSession.setCuePosition(head, phase);
            }
        });
    }

    void setOutputDb(int db) {
        command(() -> {
            engine.setOutputDb(db);
            if (nativeSession != null) nativeSession.setOutputGain(amplitude(NoutEngine.boundOutputDb(db)));
        });
    }

    void profile(NoutRenderProfile next) { command(() -> profile = next); }

    void installLfos(NoutLfo.Route[] routes) {
        command(() -> {
            lfo.install(routes);
            applyLfos(0);
        });
    }

    void enableLfos(boolean enabled) {
        command(() -> {
            lfo.enable(enabled);
            applyLfos(0);
        });
    }

    void setLfo(int slot, NoutLfo.Route route) {
        command(() -> {
            lfo.configure(slot, route);
            applyLfos(0);
        });
    }

    float liveControl(int head, NoutControlTarget target, float base) {
        return lfo == null ? base : lfo.display(head, target, base);
    }

    private float modulated(int head, NoutControlTarget target, float base) {
        return lfo == null ? base : lfo.value(head, target, base);
    }

    private float publish(int head, NoutControlTarget target, float value) {
        if (lfo != null) lfo.publish(head, target, value);
        return value;
    }

    private int modulatedInt(int head, NoutControlTarget target, int base) {
        return (int) publish(head, target, Math.round(modulated(head, target, base)));
    }

    private boolean applyLfos(int frames) {
        if (lfo == null || !lfo.advance(frames, Math.max(8_000, outputRate))) return false;
        for (int head = 0; head < controls.length; head++) {
            applyRate(head, false);
            applyMixer(head, false);
            applyPlayback(head, false);
            applyZone(head);
        }
        updateSendValues();
        engine.setEffectSends(delaySends, reverbSends);
        return true;
    }

    void setRate(int head, float rate) {
        command(() -> {
            controls[head].rate = rate;
            applyRate(head, true);
        });
    }

    private void applyRate(int head, boolean manual) {
        HeadControls control = controls[head];
        NoutControlTarget target = NoutControlTarget.RATE;
        float rate = publish(head, target, modulated(head, target, control.rate * 40f)) / 40f;
        if (!manual && control.liveRate == rate) return;
        control.liveRate = rate;
        engine.setRate(head, rate);
        if (nativeSession != null) nativeSession.setRate(head, rate, manual);
    }

    void setMixer(int head, int db, int pan, boolean mute, boolean solo) {
        command(() -> {
            HeadControls control = controls[head];
            control.level = db;
            control.pan = pan;
            control.mute = mute;
            control.solo = solo;
            applyMixer(head, true);
        });
    }

    private void applyMixer(int head, boolean manual) {
        HeadControls control = controls[head];
        NoutControlTarget levelTarget = NoutControlTarget.LEVEL, panTarget = NoutControlTarget.PAN;
        float level = publish(head, levelTarget, modulated(head, levelTarget, control.level));
        float pan = publish(head, panTarget, modulated(head, panTarget, control.pan));
        if (!manual && control.liveLevel == level && control.livePan == pan) return;
        control.liveLevel = level;
        control.livePan = pan;
        engine.setMixer(head, level, pan, control.mute, control.solo);
        if (nativeSession != null) nativeSession.setMixer(head,
                amplitude(Math.max(NoutEngine.HEAD_MIN_DB, Math.min(NoutEngine.HEAD_MAX_DB, level))),
                Math.max(-100, Math.min(100, pan)) / 100f, control.mute, control.solo, manual);
    }

    void setPlayback(int head, NoutPlayback.Settings settings) {
        command(() -> {
            HeadControls control = controls[head];
            control.playback = settings;
            control.livePlayback = new NoutPlayback.Settings(settings);
            applyPlayback(head, true);
        });
    }

    private void applyPlayback(int head, boolean manual) {
        HeadControls control = controls[head];
        NoutPlayback.Settings settings = control.livePlayback;
        boolean changed = false;
        for (NoutControlTarget target : NoutControlTarget.ALL) {
            if (target.set == null) continue;
            int live = modulatedInt(head, target, target.get.applyAsInt(control.playback));
            if (live == target.get.applyAsInt(settings)) continue;
            target.set.accept(settings, live);
            changed = true;
        }
        if (!manual && !changed) return;
        engine.setPlayback(head, settings);
        if (nativeSession != null) {
            if (manual) nativeSession.setMode(head, settings);
            else nativeSession.modulateGrains(head, settings);
        }
    }

    void setZoneSend(int head, int value) {
        command(() -> {
            controls[head].zone = value;
            applyZone(head);
        });
    }

    private void applyZone(int head) {
        HeadControls control = controls[head];
        int amount = modulatedInt(head, NoutControlTarget.ZONE_SEND, control.zone);
        if (control.liveZone == amount) return;
        control.liveZone = amount;
        engine.layers().setAmount(head, amount * .01f);
    }

    void setEffects(NoutEffects.Settings settings) {
        command(() -> {
            baseEffects = settings;
            updateSendValues();
            NoutEffects.Settings effective = new NoutEffects.Settings(settings);
            System.arraycopy(delaySends, 0, effective.delay, 0, controls.length);
            System.arraycopy(reverbSends, 0, effective.reverb, 0, controls.length);
            engine.setEffects(effective);
        });
    }

    private void updateSendValues() {
        for (int head = 0; head < controls.length; head++) {
            delaySends[head] = modulatedInt(head, NoutControlTarget.DELAY_SEND, baseEffects.delay[head]);
            reverbSends[head] = modulatedInt(head, NoutControlTarget.REVERB_SEND, baseEffects.reverb[head]);
        }
    }

    void resetPosition(int head, float radius, float phase, float rate) {
        command(() -> {
            controls[head].rate = rate;
            applyRate(head, true);
            float live = controls[head].liveRate;
            engine.resetPosition(head, radius, phase, live);
            if (nativeSession != null) nativeSession.setPosition(head, radius, phase);
        });
    }

    void setCuePosition(int head, float phase) {
        command(() -> {
            engine.setCuePosition(head, phase);
            if (nativeSession != null) nativeSession.setCuePosition(head, phase);
        });
    }

    void setLoopSeam(int milliseconds, int percent) {
        command(() -> {
            engine.setLoopSeam(milliseconds, percent);
            if (nativeSession != null) nativeSession.setLoopSeam(milliseconds,
                    Math.max(0, Math.min(NoutEngine.MAX_SEAM_DUCK, percent)) * .01f);
        });
    }

    void updateSample(int ring, NoutWave.Sample sample, boolean matched) {
        long prepared = nativeSession == null ? 0 : nativeSession.prepareSample(sample);
        command(() -> {
            engine.updateSample(ring, sample);
            engine.matchSource(ring, matched);
            if (nativeSession != null) {
                nativeSession.installSample(ring, prepared, sample);
                nativeSession.setSourceGain(ring, matched ? sample.matchedGain() : 1f);
            }
        });
    }

    void matchSource(int ring, boolean enabled) {
        command(() -> {
            engine.matchSource(ring, enabled);
            if (nativeSession != null) nativeSession.setSourceGain(
                    ring, enabled ? engine.sourceMatchedGain(ring) : 1f);
        });
    }

    String nativeShadowStatus() { return nativeSession == null ? "" : nativeSession.status(); }
    boolean hasSelectedNativeOutput(int sink, boolean grains) {
        return nativeSession != null && nativeSession.hasSelectedOutput(sink, grains);
    }
    boolean hasRenderedNativeBus(int sink) {
        return nativeSession != null && nativeSession.hasRenderedBus(sink);
    }
    boolean hasRenderedNativeReader(int sink, NoutPlayback.Mode mode) {
        return nativeSession != null && nativeSession.hasRenderedReader(sink, mode);
    }
    boolean hasRenderedNativeScrub(int sink) {
        return nativeSession != null && nativeSession.hasRenderedScrub(sink);
    }
    long nativeGrainBlocks() { return nativeSession == null ? 0 : nativeSession.nativeGrainBlocks(); }
    boolean canUseOboe() { return nativeSession != null; }
    boolean oboeRequested() { return oboeRequested; }
    void toggleOboe() {
        if (!canUseOboe() || playing || auditioning()) return;
        oboeRequested = !oboeRequested;
        idleOpenFailed = false;
        LockSupport.unpark(thread);
    }

    void configureOutput(int rate, AudioDeviceInfo audiohub) {
        if (rate == 0) audiohub = null;
        OutputRequest current = outputRequest;
        if (current.rate == rate && deviceId(current.audiohub) == deviceId(audiohub)) return;
        outputRequest = new OutputRequest(rate, audiohub);
        idleOpenFailed = false;
        LockSupport.unpark(thread);
    }

    private static int deviceId(AudioDeviceInfo device) {
        return device == null ? -1 : device.getId();
    }

    static AudioDeviceInfo findFastAudiohub(AudioManager manager) {
        for (AudioDeviceInfo device : manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            int type = device.getType();
            if ((type == AudioDeviceInfo.TYPE_USB_DEVICE || type == AudioDeviceInfo.TYPE_USB_HEADSET)
                    && device.getProductName().toString().contains("Audiohub 2x4")
                    && Arrays.stream(device.getSampleRates()).anyMatch(rate -> rate == 96_000)
                    && Arrays.stream(device.getChannelCounts()).anyMatch(count -> count == 4)) {
                return device;
            }
        }
        return null;
    }

    void keepOutputOpen(boolean enabled) {
        keepOutputOpen = performance.high && enabled;
        if (enabled) idleOpenFailed = false;
        LockSupport.unpark(thread);
    }

    // Touch ownership changes on the UI thread. The audio thread samples it per block.
    void audition(int head, boolean enabled) {
        int bit = 1 << head;
        auditionMask = enabled ? auditionMask | bit : auditionMask & ~bit;
        if (enabled) {
            error = "";
            idleOpenFailed = false;
        }
        LockSupport.unpark(thread);
    }

    boolean hasNativePlayback() { return nativeSession != null; }

    void triggerExciter(int head, NoutPlayback.Mode mode, int event) {
        if (!hasNativePlayback()) return;
        command(() -> engine.triggerExciter(head, mode, event));
        if (event != NoutPlayback.DAMP) previewExciter(head);
    }

    void previewExciter(int head) {
        if (playing || !hasNativePlayback()) return;
        error = "";
        idleOpenFailed = false;
        exciterPreviews.set(head, System.nanoTime() + 2_000_000_000L);
        LockSupport.unpark(thread);
    }

    private int activeAuditions() {
        int mask = auditionMask;
        if (playing) return mask;
        long now = System.nanoTime();
        for (int head = 0; head < NoutEngine.COUNT; head++) {
            long until = exciterPreviews.get(head);
            if (until != 0 && until - now > 0) mask |= 1 << head;
        }
        return mask;
    }

    boolean auditioning() { return activeAuditions() != 0; }

    void stopAuditions() {
        clearAuditions();
        LockSupport.unpark(thread);
    }

    private void clearAuditions() {
        auditionMask = 0;
        for (int head = 0; head < NoutEngine.COUNT; head++) exciterPreviews.set(head, 0);
    }

    private boolean outputWarm() { return keepOutputOpen && !idleOpenFailed; }

    private boolean hasAudioToSend() {
        return engine.auditionTail() || !transportFade.silent() || sendingTail || drainFrames > 0;
    }

    boolean pausedEffectTail() { return sendingTail; }

    private boolean outputNeeded(boolean oboe) {
        return !closed && (hasAudioToSend()
                || oboeRequested == oboe && (playing || auditioning() || outputWarm()));
    }

    void play(boolean enabled) {
        error = "";
        if (enabled) idleOpenFailed = false;
        spillOnPause = true;
        playing = enabled;
        LockSupport.unpark(thread);
    }

    void stopPlayback() {
        spillOnPause = false;
        if (playing) error = "";
        playing = false;
        clearAuditions();
        LockSupport.unpark(thread);
    }

    void close() {
        closed = true;
        LockSupport.unpark(thread);
    }

    boolean awaitClosed(long milliseconds) throws InterruptedException {
        thread.join(milliseconds);
        return !thread.isAlive();
    }

    private void run() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        short[] buffer = new short[NoutEngine.BLOCK * 2];
        short[] quadBuffer = performance.high ? new short[NoutEngine.BLOCK * 4] : null;
        boolean mayReopen = true;
        while (!closed) {
            drainCommands();
            if (!playing && !auditioning() && !outputWarm()) {
                mayReopen = true;
                LockSupport.park();
                continue;
            }
            active = true;
            if (oboeRequested) {
                try {
                    if (!runOboe(buffer)) {
                        Log.w(AUDIO_LOG, "Oboe output interrupted, resuming with AudioTrack");
                        oboeRequested = false;
                    }
                } finally {
                    oboeActive = false;
                    active = false;
                    outputIdle = false;
                    sendingTail = false;
                }
                continue;
            }
            AudioTrack track = null;
            OutputRequest request = outputRequest;
            try {
                int nativeRate = AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC);
                if (nativeRate < 8_000) nativeRate = 48_000;
                if (request.rate == 96_000 && request.audiohub != null) {
                    track = openFastAudiohub(request.audiohub);
                }
                boolean quad = track != null;
                outputRateFallback = request.rate == 96_000 && !quad;
                int rate = quad ? 96_000 : request.rate == 0 ? nativeRate : 48_000;
                int compactFrames = quad ? AUDIOHUB_FAST_FRAMES
                        : request.audiohub != null ? 960 : compactBuffer(rate);
                if (track == null) {
                    track = openTrack(rate, Math.max(compactFrames, rate / 4),
                            AudioFormat.CHANNEL_OUT_STEREO);
                }
                int capacity = track.getBufferCapacityInFrames();
                short[] wire = quad ? quadBuffer : buffer;
                engine.prepare(track.getSampleRate());
                outputRate = track.getSampleRate();
                if (nativeSession != null) nativeSession.prepare(outputRate, engine.heads);
                prepareTransportFade();
                resetRenderMeter();
                int requested = Math.min(capacity, quad ? AUDIOHUB_STARTUP_FRAMES
                        : engine.playbackBufferFrames(compactFrames, outputRate));
                setTrackBuffer(track, requested, quad);
                boolean warmingAudiohub = quad && bufferFrames > AUDIOHUB_FAST_FRAMES;
                fast = track.getPerformanceMode() == AudioTrack.PERFORMANCE_MODE_LOW_LATENCY;
                underruns = 0;
                outputDeviceName = "";
                prime(track, wire);
                if (!outputNeeded(false) || outputRequest != request) continue;
                track.play();
                long warmUntil = warmingAudiohub ? System.nanoTime() + AUDIOHUB_WARM_NS : 0;
                outputStarts++;
                int blocks = 0;
                int routeId = -1;
                boolean previousTransport = false;
                while (outputNeeded(false) && outputRequest == request) {
                    drainCommands();
                    int limit = quad ? capacity : Math.min(capacity,
                            engine.playbackBufferLimit(compactFrames, outputRate));
                    if (!quad && requested < limit) {
                        int next = engine.playbackBufferFrames(compactFrames, outputRate);
                        // Grow the live buffer for heavier scenes. Reopening transport can shrink it.
                        if (next > requested) {
                            track.setBufferSizeInFrames(Math.min(next, limit));
                            bufferFrames = track.getBufferSizeInFrames();
                            requested = Math.min(next, limit);
                        }
                    }
                    boolean selected = !oboeRequested;
                    boolean transport = selected && playing;
                    if (quad && !warmingAudiohub && transport && !previousTransport
                            && requested < Math.min(capacity, AUDIOHUB_STARTUP_FRAMES)
                            && engine.playbackBufferFrames(AUDIOHUB_FAST_FRAMES, outputRate) > AUDIOHUB_FAST_FRAMES) {
                        int previous = bufferFrames;
                        requested = Math.min(capacity, AUDIOHUB_STARTUP_FRAMES);
                        setTrackBuffer(track, requested, true);
                        primeAudiohubReserve(track, wire, bufferFrames - previous);
                        warmUntil = System.nanoTime() + AUDIOHUB_WARM_NS;
                        warmingAudiohub = bufferFrames > AUDIOHUB_DENSE_FRAMES;
                        Log.i(AUDIO_LOG, "Audiohub dense-start reserve " + bufferFrames + " frames");
                    }
                    previousTransport = transport;
                    int touched = selected ? activeAuditions() : 0;
                    NoutTake take = transport || touched != 0 || hasAudioToSend() ? NoutTake.active : null;
                    renderBlock(buffer, transport, touched, NoutNative.AUDIO_TRACK, selected);
                    long takeStamp = take == null ? 0 : NoutTake.timeUs();
                    if (quad) packStereoForAudiohub(buffer, quadBuffer);
                    for (int written = 0; written < wire.length && !closed;) {
                        int result = track.write(wire, written, wire.length - written, AudioTrack.WRITE_BLOCKING);
                        if (result == AudioTrack.ERROR_DEAD_OBJECT && performance.high) {
                            throw new OutputDisconnected();
                        }
                        if (result <= 0) throw new IOException("Audio output disconnected");
                        written += result;
                    }
                    if (take != null && !closed) take.audio(buffer, outputRate, takeStamp);
                    if (performance.high && (blocks == 0 || blocks % 25 == 0)) {
                        AudioDeviceInfo route = track.getRoutedDevice();
                        if (route != null && route.getId() != routeId) {
                            routeId = route.getId();
                            outputDeviceName = route.getProductName().toString();
                            Log.i(AUDIO_LOG, "Output route id=" + routeId + " type=" + route.getType()
                                    + " requested=" + request.rate + " rate=" + outputRate
                                    + " channels=" + track.getChannelCount() + " fast=" + fast
                                    + " buffer=" + bufferFrames + " fallback=" + outputRateFallback);
                        }
                    }
                    if (++blocks % 25 == 0) {
                        mayReopen = true;
                        int missed = track.getUnderrunCount();
                        if (warmingAudiohub) {
                            if (routeId == deviceId(request.audiohub) && System.nanoTime() >= warmUntil) {
                                boolean dense = transport && engine.playbackBufferFrames(
                                        AUDIOHUB_FAST_FRAMES, outputRate) > AUDIOHUB_FAST_FRAMES;
                                requested = Math.min(capacity, dense ? AUDIOHUB_DENSE_FRAMES : AUDIOHUB_FAST_FRAMES);
                                setTrackBuffer(track, requested, true);
                                warmingAudiohub = false;
                                Log.i(AUDIO_LOG, "Audiohub warm-up complete: "
                                        + missed + " underruns, " + bufferFrames + " frames");
                            }
                        } else if (quad && !transport && outputIdle && requested > AUDIOHUB_FAST_FRAMES) {
                            requested = AUDIOHUB_FAST_FRAMES;
                            setTrackBuffer(track, requested, true);
                        } else if (missed > underruns && requested < limit) {
                            // Add headroom for real underruns on either output.
                            int increment = quad ? 480 : outputRate / 50;
                            requested = Math.min(limit, requested + increment);
                            setTrackBuffer(track, requested, quad);
                        }
                        underruns = missed;
                    }
                }
            } catch (IOException | IllegalStateException | IllegalArgumentException failure) {
                if (failure instanceof OutputDisconnected && mayReopen && outputNeeded(false)) {
                    mayReopen = false;
                    Log.i(AUDIO_LOG, "AudioTrack disconnected, reopening");
                } else {
                    error = failure.getMessage() == null ? "Audio output unavailable" : failure.getMessage();
                    playing = false;
                    clearAuditions();
                    idleOpenFailed = true;
                }
            } finally {
                if (track != null) {
                    try {
                        if (track.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) track.pause();
                        track.flush();
                        underruns = track.getUnderrunCount();
                    } catch (IllegalStateException ignored) {
                        // The output route may disappear while stopping.
                    }
                    track.release();
                }
                active = false;
                outputIdle = false;
                sendingTail = false;
            }
        }
        drainCommands();
        if (nativeSession != null) nativeSession.close();
    }

    private boolean runOboe(short[] buffer) {
        try (NoutNative.Output output = NoutNative.Output.open()) {
            if (output == null) return false;
            outputRate = output.sampleRate;
            bufferFrames = output.bufferFrames + output.primeBlocks * NoutEngine.BLOCK;
            fast = output.lowLatency;
            outputRateFallback = false;
            outputDeviceName = "";
            engine.prepare(outputRate);
            nativeSession.prepare(outputRate, engine.heads);
            prepareTransportFade();
            resetRenderMeter();
            underruns = 0;
            Arrays.fill(buffer, (short) 0);
            for (int block = 0; block < output.primeBlocks; block++) {
                if (!outputNeeded(true)) return true;
                drainCommands();
                if (output.enqueue(buffer) != 1) return false;
                advanceStartupSilence(NoutEngine.BLOCK);
            }
            if (!outputNeeded(true)) return true;
            if (!output.start()) return false;
            oboeActive = true;
            outputStarts++;
            int blocks = 0;
            boolean mayGrowStartupBuffer = true;
            while (outputNeeded(true)) {
                drainCommands();
                boolean selected = oboeRequested;
                boolean transport = selected && playing;
                int touched = selected ? activeAuditions() : 0;
                NoutTake take = transport || touched != 0 || hasAudioToSend() ? NoutTake.active : null;
                renderBlock(buffer, transport, touched, NoutNative.OBOE, selected);
                long takeStamp = take == null ? 0 : NoutTake.timeUs();
                long deadline = System.nanoTime() + 250_000_000L;
                for (;;) {
                    if (closed) return true;
                    int result = output.enqueue(buffer);
                    if (result > 0) break;
                    if (result < 0) return false;
                    if (System.nanoTime() >= deadline) {
                        if (!mayGrowStartupBuffer) return false;
                        mayGrowStartupBuffer = false;
                        int grown = output.recoverStartup();
                        if (grown == 0) return false;
                        bufferFrames = grown + output.primeBlocks * NoutEngine.BLOCK;
                        deadline = System.nanoTime() + 250_000_000L;
                    }
                    LockSupport.parkNanos(500_000L);
                }
                if (take != null && !closed) take.audio(buffer, outputRate, takeStamp);
                if (++blocks % 25 == 0) underruns = output.underruns();
            }
            return true;
        } catch (RuntimeException | LinkageError failure) {
            Log.w(AUDIO_LOG, "Oboe output unavailable", failure);
            return false;
        }
    }

    private void prime(AudioTrack track, short[] buffer) throws IOException {
        // Fill the fast track before starting its clock to avoid a startup underrun.
        int channels = track.getChannelCount();
        int remaining = bufferFrames * channels;
        if (performance.high) Arrays.fill(buffer, (short) 0);
        while (remaining > 0 && outputNeeded(false)) {
            drainCommands();
            if (!performance.high) renderBlock(buffer, playing, activeAuditions(), NoutNative.AUDIO_TRACK, true);
            int count = Math.min(remaining, buffer.length);
            int written = track.write(buffer, 0, count, AudioTrack.WRITE_NON_BLOCKING);
            if (written == AudioTrack.ERROR_DEAD_OBJECT && performance.high) throw new OutputDisconnected();
            if (written < 0) throw new IOException("Audio output could not be primed");
            advanceStartupSilence(written / channels);
            if (written < count) break;
            remaining -= written;
        }
    }

    private void drainCommands() {
        Runnable command;
        int pending = 0;
        while ((command = commands.poll()) != null) {
            command.run();
            if (++pending == 16) {
                if (nativeSession != null) nativeSession.flushCommands();
                pending = 0;
            }
        }
        if (pending > 0 && nativeSession != null) nativeSession.flushCommands();
    }

    private void resetRenderMeter() {
        renderWindowStart = renderWindowTotal = renderWindowPeak = 0;
        renderWindowBlocks = 0;
        renderAveragePercent = renderPeakPercent = deadlineMisses = 0;
    }

    private void prepareTransportFade() {
        transportFade.prepare(outputRate, playing);
        startupSilenceFrames = performance.high ? outputRate / 50 : 0;
        drainFrames = tailFadePosition = 0;
        sendingTail = false;
    }

    private void advanceStartupSilence(int frames) {
        startupSilenceFrames = Math.max(0, startupSilenceFrames - frames);
    }

    private void renderBlock(short[] buffer, boolean playing, int touchedHeads, int outputSink,
                             boolean selected) {
        boolean audition = touchedHeads != 0 || engine.auditionTail();
        if (startupSilenceFrames > 0) {
            Arrays.fill(buffer, (short) 0);
            advanceStartupSilence(NoutEngine.BLOCK);
            return;
        }
        long started = performance.high ? System.nanoTime() : 0;
        NoutRenderProfile measuring = profile;
        long cpuStart = measuring == null ? 0 : android.os.Debug.threadCpuTimeNanos();
        boolean modulated = applyLfos(NoutEngine.BLOCK);
        boolean hasSource = playing || audition || !transportFade.silent();
        boolean letEffectsRing = selected && spillOnPause && outputWarm();
        boolean hasTail = engine.effectTail() && (letEffectsRing || sendingTail);
        if (!hasSource && !hasTail) {
            if (modulated && nativeSession != null) nativeSession.flushCommands();
            Arrays.fill(buffer, (short) 0);
            drainFrames = Math.max(0, drainFrames - NoutEngine.BLOCK);
            outputIdle = drainFrames == 0;
            return;
        }
        outputIdle = false;
        drainFrames = 0;
        boolean transport = hasSource && transportFade.transport(playing);
        float[] inputGain = letEffectsRing && hasSource ? transportFade.inputEnvelope(playing, audition) : null;
        if (measuring != null) {
            measuring.begin(started, cpuStart);
            measuring.controlsReady();
        }
        if (nativeSession != null) nativeSession.setTapSink(outputSink);
        engine.render(buffer, transport, touchedHeads, nativeSession, inputGain, measuring);
        if (hasSource || letEffectsRing) tailFadePosition = 0;
        if (!letEffectsRing) {
            if (hasSource) {
                transportFade.process(buffer, playing, audition, nativeSession != null);
                if (transportFade.silent() && engine.effectTail()) engine.clearEffectTails();
            } else {
                fadeStoppedTail(buffer);
            }
        }
        boolean sourceStopped = !playing && touchedHeads == 0 && !engine.auditionTail()
                && transportFade.silent();
        sendingTail = sourceStopped && engine.effectTail();
        if (sourceStopped && !sendingTail) {
            // Drain the block containing the end of the fade or wet tail.
            drainFrames = bufferFrames + 2 * NoutEngine.BLOCK;
        }
        if (!performance.high) return;
        long finished = System.nanoTime();
        if (measuring != null) {
            measuring.end(finished, android.os.Debug.threadCpuTimeNanos());
            if (measuring.complete()) profile = null;
        }
        long elapsed = finished - started;
        long deadline = 1_000_000_000L * NoutEngine.BLOCK / Math.max(8_000, outputRate);
        if (elapsed > deadline) deadlineMisses++;
        if (renderWindowStart == 0) renderWindowStart = started;
        renderWindowTotal += elapsed;
        renderWindowPeak = Math.max(renderWindowPeak, elapsed);
        renderWindowBlocks++;
        if (finished - renderWindowStart >= 1_000_000_000L) {
            long average = renderWindowTotal / Math.max(1, renderWindowBlocks);
            renderAveragePercent = (int) Math.min(999, Math.round(average * 100.0 / deadline));
            renderPeakPercent = (int) Math.min(999, Math.round(renderWindowPeak * 100.0 / deadline));
            renderWindowStart = finished;
            renderWindowTotal = renderWindowPeak = 0;
            renderWindowBlocks = 0;
        }
    }

    private void fadeStoppedTail(short[] buffer) {
        int length = transportFade.length();
        if (tailFadePosition == 0) tailFadePosition = length;
        if (nativeSession == null || !NoutNative.fadeTransport(buffer, tailFadePosition, -1, length)) {
            NoutTransportFade.apply(buffer, tailFadePosition, -1, length);
        }
        tailFadePosition = Math.max(0, tailFadePosition - NoutEngine.BLOCK);
        if (tailFadePosition == 0 && engine.effectTail()) engine.clearEffectTails();
    }

    private static int compactBuffer(int rate) throws IOException {
        int minBytes = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT);
        if (minBytes <= 0) throw new IOException("Stereo playback is unavailable");
        return Math.max(minBytes / 4, NoutEngine.BLOCK * 2);
    }

    private static void primeAudiohubReserve(AudioTrack track, short[] wire, int extraFrames)
            throws IOException {
        Arrays.fill(wire, (short) 0);
        int channels = track.getChannelCount();
        int remaining = extraFrames * channels;
        while (remaining > 0) {
            int count = Math.min(remaining, wire.length);
            int written = track.write(wire, 0, count, AudioTrack.WRITE_NON_BLOCKING);
            if (written == AudioTrack.ERROR_DEAD_OBJECT) throw new OutputDisconnected();
            if (written < 0) throw new IOException("Audiohub could not prime its playback reserve");
            if (written < count) break;
            remaining -= written;
        }
    }

    private void setTrackBuffer(AudioTrack track, int frames, boolean fastAudiohub) {
        track.setBufferSizeInFrames(frames);
        bufferFrames = track.getBufferSizeInFrames();
        if (fastAudiohub && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            track.setStartThresholdInFrames(bufferFrames);
        }
    }

    private static AudioTrack openFastAudiohub(AudioDeviceInfo device) {
        // Some builds grant the fast path only for particular buffer capacities.
        AudioTrack track = tryFastAudiohub(device, AUDIOHUB_MAX_FRAMES);
        return track != null ? track : tryFastAudiohub(device, AUDIOHUB_FAST_FRAMES);
    }

    private static AudioTrack tryFastAudiohub(AudioDeviceInfo device, int capacity) {
        AudioTrack track = null;
        try {
            track = openTrack(96_000, capacity, AudioFormat.CHANNEL_OUT_QUAD);
            if (track.setPreferredDevice(device)
                    && track.getPerformanceMode() == AudioTrack.PERFORMANCE_MODE_LOW_LATENCY
                    && track.getSampleRate() == 96_000 && track.getChannelCount() == 4) {
                return track;
            }
            Log.i(AUDIO_LOG, "Android did not grant the Audiohub fast track at " + capacity + " frames");
        } catch (IOException | IllegalStateException | IllegalArgumentException failure) {
            Log.w(AUDIO_LOG, "Audiohub fast track unavailable at " + capacity + " frames", failure);
        }
        if (track != null) track.release();
        return null;
    }

    private static void packStereoForAudiohub(short[] source, short[] target) {
        for (int i = 0; i < source.length; i += 2) {
            target[2 * i] = source[i];
            target[2 * i + 1] = source[i + 1];
        }
    }

    private static AudioTrack openTrack(int rate, int frames, int channelMask) throws IOException {
        int frameBytes = Integer.bitCount(channelMask) * Short.BYTES;
        AudioTrack track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate)
                        .setChannelMask(channelMask)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setBufferSizeInBytes(frames * frameBytes).build();
        if (track.getState() == AudioTrack.STATE_INITIALIZED) return track;
        track.release();
        throw new IOException("Audio output could not open");
    }

    NoutWave.Sample record(AtomicBoolean stop, AudioManager manager, java.util.function.IntConsumer progress)
            throws IOException {
        // Keep the speaker path closed before starting the mic.
        for (int i = 0; active && i < 100; i++) LockSupport.parkNanos(5_000_000);
        if (active) throw new IOException("Playback is still closing");
        if (stop.get()) return null;
        int rate = 48_000;
        AudioRecord mic = openMic(rate, manager);
        if (mic == null) {
            rate = 44_100;
            mic = openMic(rate, manager);
        }
        if (mic == null) throw new IOException("Built-in mic is unavailable");
        try {
            short[] pcm = new short[rate * MIC_SECONDS];
            mic.startRecording();
            if (mic.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                throw new IOException("Microphone could not start");
            }
            AudioDeviceInfo routed = mic.getRoutedDevice();
            if (routed != null && routed.getType() != AudioDeviceInfo.TYPE_BUILTIN_MIC) {
                throw new IOException("Built-in mic was not routed");
            }
            int frames = 0, seconds = 0;
            while (!stop.get() && frames < pcm.length) {
                int read = mic.read(pcm, frames, Math.min(1024, pcm.length - frames), AudioRecord.READ_BLOCKING);
                if (read < 0) throw new IOException("Microphone read failed");
                frames += read;
                if (frames / rate != seconds) progress.accept(seconds = frames / rate);
            }
            mic.stop();
            return frames >= rate / 10 ? new NoutWave.Sample(Arrays.copyOf(pcm, frames), rate, 1) : null;
        } finally {
            mic.release();
        }
    }

    private static AudioRecord openMic(int rate, AudioManager manager) throws IOException {
        int size = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        if (size <= 0) return null;
        AudioRecord mic = new AudioRecord(MediaRecorder.AudioSource.MIC, rate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(size, 4096));
        if (mic.getState() != AudioRecord.STATE_INITIALIZED) {
            mic.release();
            return null;
        }
        for (AudioDeviceInfo device : manager.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            if (device.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC) {
                if (mic.setPreferredDevice(device)) return mic;
                break;
            }
        }
        mic.release();
        throw new IOException("Android could not select the built-in mic");
    }
}
