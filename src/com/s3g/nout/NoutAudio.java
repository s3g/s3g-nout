package com.s3g.nout;

import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Process;
import android.util.Log;

import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;

final class NoutAudio {
    private static final String AUDIO_LOG = "NOUT-audio";

    private static final class OutputDisconnected extends IOException {
        OutputDisconnected() { super("Audio output disconnected"); }
    }
    static final int MIC_SECONDS = 30;
    final NoutEngine engine;
    final NoutPerformance performance;
    private final NoutNative.Session nativeSession;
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
    volatile int outputRate, bufferFrames, underruns;
    volatile int renderAveragePercent, renderPeakPercent, deadlineMisses;
    volatile boolean fast;
    volatile String error = "";
    private long renderWindowStart, renderWindowTotal, renderWindowPeak;
    private int renderWindowBlocks;
    private int drainFrames, startupSilenceFrames, tailFadePosition;

    NoutAudio(NoutWave.Sample[] samples) { this(samples, NoutPerformance.STANDARD); }

    NoutAudio(NoutWave.Sample[] samples, NoutPerformance performance) {
        this.performance = performance;
        nativeSession = performance.high ? NoutNative.openSession(samples) : null;
        engine = new NoutEngine(samples, performance, nativeSession);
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

    private static float amplitude(int db) { return (float) Math.pow(10, db / 20.0); }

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

    void setRate(int head, float rate) {
        command(() -> {
            engine.setRate(head, rate);
            if (nativeSession != null) nativeSession.setRate(head, rate);
        });
    }

    void setMixer(int head, int db, int pan, boolean mute, boolean solo) {
        command(() -> {
            engine.setMixer(head, db, pan, mute, solo);
            if (nativeSession != null) nativeSession.setMixer(head,
                    amplitude(Math.max(NoutEngine.HEAD_MIN_DB, Math.min(NoutEngine.HEAD_MAX_DB, db))),
                    Math.max(-100, Math.min(100, pan)) * .01f, mute, solo);
        });
    }

    void setPlayback(int head, NoutPlayback.Settings settings) {
        command(() -> {
            engine.setPlayback(head, settings);
            if (nativeSession != null) nativeSession.setMode(head, settings);
        });
    }

    void resetPosition(int head, float radius, float phase, float rate) {
        command(() -> {
            engine.resetPosition(head, radius, phase, rate);
            if (nativeSession != null) {
                nativeSession.setPosition(head, radius, phase);
                nativeSession.setRate(head, rate);
            }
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
                nativeSession.installSample(ring, prepared);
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
    boolean canUseOboe() { return nativeSession != null; }
    boolean oboeRequested() { return oboeRequested; }
    void toggleOboe() {
        if (!canUseOboe() || playing || auditioning()) return;
        oboeRequested = !oboeRequested;
        idleOpenFailed = false;
        LockSupport.unpark(thread);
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

    boolean auditioning() { return auditionMask != 0; }

    void stopAuditions() {
        auditionMask = 0;
        LockSupport.unpark(thread);
    }

    private boolean outputWarm() { return keepOutputOpen && !idleOpenFailed; }

    private boolean hasAudioToSend() {
        return engine.auditionTail() || !transportFade.silent() || sendingTail || drainFrames > 0;
    }

    boolean pausedEffectTail() { return sendingTail; }

    private boolean outputNeeded(boolean oboe) {
        return !closed && (hasAudioToSend()
                || oboeRequested == oboe && (playing || auditionMask != 0 || outputWarm()));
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
        auditionMask = 0;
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
        boolean mayReopen = true;
        while (!closed) {
            drainCommands();
            if (!playing && auditionMask == 0 && !outputWarm()) {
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
            try {
                outputRate = AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC);
                if (outputRate < 8_000) outputRate = 48_000;
                int compactFrames = compactBuffer(outputRate);
                int capacity = Math.max(compactFrames, outputRate / 4);
                track = openTrack(outputRate, capacity);
                engine.prepare(track.getSampleRate());
                outputRate = track.getSampleRate();
                if (nativeSession != null) nativeSession.prepare(outputRate, engine.heads);
                prepareTransportFade();
                resetRenderMeter();
                int requested = engine.playbackBufferFrames(compactFrames, outputRate);
                track.setBufferSizeInFrames(requested);
                bufferFrames = track.getBufferSizeInFrames();
                fast = track.getPerformanceMode() == AudioTrack.PERFORMANCE_MODE_LOW_LATENCY;
                underruns = 0;
                prime(track, buffer);
                if (!outputNeeded(false)) continue;
                track.play();
                outputStarts++;
                int blocks = 0;
                int routeId = -1;
                while (outputNeeded(false)) {
                    drainCommands();
                    int limit = Math.min(capacity, engine.playbackBufferLimit(compactFrames, outputRate));
                    if (requested < limit) {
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
                    int touched = selected ? auditionMask : 0;
                    NoutTake take = transport || touched != 0 || hasAudioToSend() ? NoutTake.active : null;
                    renderBlock(buffer, transport, touched, NoutNative.AUDIO_TRACK, selected);
                    long takeStamp = take == null ? 0 : NoutTake.timeUs();
                    for (int written = 0; written < buffer.length && !closed;) {
                        int result = track.write(buffer, written, buffer.length - written, AudioTrack.WRITE_BLOCKING);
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
                            Log.i(AUDIO_LOG, "Output route id=" + routeId + " type=" + route.getType()
                                    + " rate=" + outputRate + " buffer=" + bufferFrames);
                        }
                    }
                    if (++blocks % 25 == 0) {
                        mayReopen = true;
                        int missed = track.getUnderrunCount();
                        if (missed > underruns && requested < limit) {
                            // Leave room for scheduling spikes while keeping the normal starting buffer.
                            requested = Math.min(limit, requested + outputRate / 50);
                            track.setBufferSizeInFrames(requested);
                            bufferFrames = track.getBufferSizeInFrames();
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
                    auditionMask = 0;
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
                int touched = selected ? auditionMask : 0;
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
        int remaining = bufferFrames * 2;
        if (performance.high) Arrays.fill(buffer, (short) 0);
        while (remaining > 0 && outputNeeded(false)) {
            drainCommands();
            if (!performance.high) renderBlock(buffer, playing, auditionMask, NoutNative.AUDIO_TRACK, true);
            int count = Math.min(remaining, buffer.length);
            int written = track.write(buffer, 0, count, AudioTrack.WRITE_NON_BLOCKING);
            if (written == AudioTrack.ERROR_DEAD_OBJECT && performance.high) throw new OutputDisconnected();
            if (written < 0) throw new IOException("Audio output could not be primed");
            advanceStartupSilence(written / 2);
            if (written < count) break;
            remaining -= written;
        }
    }

    private void drainCommands() {
        Runnable command;
        while ((command = commands.poll()) != null) command.run();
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
        boolean hasSource = playing || audition || !transportFade.silent();
        boolean letEffectsRing = selected && spillOnPause && outputWarm();
        boolean hasTail = engine.effectTail() && (letEffectsRing || sendingTail);
        if (!hasSource && !hasTail) {
            Arrays.fill(buffer, (short) 0);
            drainFrames = Math.max(0, drainFrames - NoutEngine.BLOCK);
            outputIdle = drainFrames == 0;
            return;
        }
        outputIdle = false;
        drainFrames = 0;
        boolean transport = hasSource && transportFade.transport(playing);
        float[] inputGain = letEffectsRing && hasSource ? transportFade.inputEnvelope(playing, audition) : null;
        long started = performance.high ? System.nanoTime() : 0;
        if (nativeSession != null) nativeSession.setTapSink(outputSink);
        engine.render(buffer, transport, touchedHeads, nativeSession, inputGain);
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

    private static AudioTrack openTrack(int rate, int frames) throws IOException {
        AudioTrack track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setBufferSizeInBytes(frames * 4).build();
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
