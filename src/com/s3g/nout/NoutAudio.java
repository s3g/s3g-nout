package com.s3g.nout;

import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Process;
import android.os.SystemClock;

import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;

final class NoutAudio {
    static final int MIC_SECONDS = 30;
    final NoutEngine engine;
    private final Thread thread;
    private final ConcurrentLinkedQueue<Runnable> commands = new ConcurrentLinkedQueue<>();
    private volatile boolean closed;
    volatile boolean playing, active;
    private volatile int auditionMask;
    volatile NoutCapture capture;
    volatile int outputRate, bufferFrames, underruns;
    volatile boolean fast;
    volatile String error = "";

    NoutAudio(NoutWave.Sample[] samples) {
        engine = new NoutEngine(samples);
        thread = new Thread(this::run, "NOUT audio");
        thread.start();
    }

    void command(Runnable command) {
        commands.add(command);
        LockSupport.unpark(thread);
    }

    void move(int head, float radius, float phase, boolean held, boolean angular) {
        command(() -> engine.move(head, radius, phase, held, angular, playing && active));
    }

    // Touch ownership changes on the UI thread. The audio thread samples it per block.
    void audition(int head, boolean enabled) {
        int bit = 1 << head;
        auditionMask = enabled ? auditionMask | bit : auditionMask & ~bit;
        if (enabled) error = "";
        LockSupport.unpark(thread);
    }

    boolean auditioning() { return auditionMask != 0; }

    void stopAuditions() {
        auditionMask = 0;
        LockSupport.unpark(thread);
    }

    private boolean outputNeeded() {
        return !closed && (playing || auditionMask != 0 || engine.auditionTail());
    }

    void play(boolean enabled) {
        error = "";
        playing = enabled;
        LockSupport.unpark(thread);
    }

    void close() {
        closed = true;
        LockSupport.unpark(thread);
    }

    private void run() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        short[] buffer = new short[NoutEngine.BLOCK * 2];
        while (!closed) {
            drainCommands();
            if (!playing && auditionMask == 0) {
                LockSupport.park();
                continue;
            }
            active = true;
            AudioTrack track = null;
            try {
                outputRate = AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC);
                if (outputRate < 8_000) outputRate = 48_000;
                int compactFrames = compactBuffer(outputRate);
                int capacity = Math.max(compactFrames, outputRate / 10);
                track = openTrack(outputRate, capacity);
                engine.prepare(track.getSampleRate());
                outputRate = track.getSampleRate();
                int requested = engine.playbackBufferFrames(compactFrames, outputRate);
                track.setBufferSizeInFrames(requested);
                bufferFrames = track.getBufferSizeInFrames();
                fast = track.getPerformanceMode() == AudioTrack.PERFORMANCE_MODE_LOW_LATENCY;
                underruns = 0;
                prime(track, buffer);
                if (!outputNeeded()) continue;
                track.play();
                int blocks = 0;
                while (outputNeeded()) {
                    drainCommands();
                    if (requested < capacity) {
                        int next = engine.playbackBufferFrames(compactFrames, outputRate);
                        // Grow the live buffer for heavier scenes. Reopening transport can shrink it.
                        if (next > requested) {
                            track.setBufferSizeInFrames(Math.min(next, capacity));
                            bufferFrames = track.getBufferSizeInFrames();
                            requested = next;
                        }
                    }
                    engine.render(buffer, playing, auditionMask);
                    NoutCapture session = capture;
                    NoutTake take = NoutTake.active;
                    long takeStamp = take == null ? 0 : NoutTake.timeUs();
                    long time = session == null ? 0 : SystemClock.elapsedRealtime();
                    for (int written = 0; written < buffer.length && !closed;) {
                        int result = track.write(buffer, written, buffer.length - written, AudioTrack.WRITE_BLOCKING);
                        if (result <= 0) throw new IOException("Audio output disconnected");
                        written += result;
                    }
                    if (session != null && !closed) session.audio(buffer, outputRate, time);
                    if (take != null && !closed) take.audio(buffer, outputRate, takeStamp);
                    if (++blocks % 25 == 0) underruns = track.getUnderrunCount();
                }
            } catch (IOException | IllegalStateException | IllegalArgumentException failure) {
                error = failure.getMessage() == null ? "Audio output unavailable" : failure.getMessage();
                playing = false;
                auditionMask = 0;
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
            }
        }
    }

    private void prime(AudioTrack track, short[] buffer) throws IOException {
        // Fill the fast track before starting its clock to avoid a startup underrun.
        int remaining = bufferFrames * 2;
        while (remaining > 0 && outputNeeded()) {
            drainCommands();
            engine.render(buffer, playing, auditionMask);
            int count = Math.min(remaining, buffer.length);
            int written = track.write(buffer, 0, count, AudioTrack.WRITE_NON_BLOCKING);
            if (written < 0) throw new IOException("Audio output could not be primed");
            if (written < count) break;
            remaining -= written;
        }
    }

    private void drainCommands() {
        Runnable command;
        while ((command = commands.poll()) != null) command.run();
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
