package com.s3g.midixy;

import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.AudioTimestamp;
import android.media.AudioRouting;
import android.os.Handler;
import android.os.Process;
import android.util.Log;

import java.io.File;
import java.util.Comparator;
import java.util.PriorityQueue;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** One low-latency stereo stream shared by the internal instruments. */
final class RoutPercussionAudio {
    private static final String TAG = "RoutPercussionAudio";
    private static final int CHANNELS = 2, BLOCK = RoutPercussionMix.BLOCK, RATE = 48_000, MAX_PENDING = 2048;
    private final Runnable reportFailure, outputChanged;
    private final Handler ui;
    final SlabVoiceLevels plateLevels = new SlabVoiceLevels();
    private final AtomicReferenceArray<SlabScreen.Contact> screenContacts = new AtomicReferenceArray<>(NoutCorpusVoices.PREVIEW);

    void setScreenContact(int slot, SlabScreen screen, GestureEngine.Lane lane, float aspect) {
        SlabScreen.Contact previous = screenContacts.get(slot);
        // A loop wrap or fresh strike can jump across the field without travelling through it.
        long segment = (lane.pathCycle << 10) | lane.articulation();
        SlabScreen.Contact next = screen.contact(previous, lane.current.x, lane.current.y, aspect, segment);
        if (previous != next) screenContacts.set(slot, next);
    }
    final RoutOutputTrim outputTrim = new RoutOutputTrim();
    private final AtomicReferenceArray<NoutCorpusVoices.Target> corpusTargets =
            new AtomicReferenceArray<>(NoutCorpusVoices.SLOTS);

    void material(int slot, NoutCorpus corpus, int cell, int velocity, int articulation, int pathArticulation, float pressure,
                  NoutSamplePatch patch, RoutPercussion.Route route) {
        material(slot, corpus, cell, velocity, articulation, pathArticulation, pressure, patch, route, -1);
    }

    NoutCorpusVoices.Target materialTarget(int slot) { return corpusTargets.get(slot); }

    void material(int slot, NoutCorpus corpus, int cell, int velocity, int articulation, int pathArticulation, float pressure,
                  NoutSamplePatch patch, RoutPercussion.Route route, int adjacent) {
        material(slot, corpus, cell, velocity, articulation, pathArticulation, pressure, patch, route, adjacent, 0, -1);
    }

    void material(int slot, NoutCorpus corpus, int cell, int velocity, int articulation, int pathArticulation, float pressure,
                  NoutSamplePatch patch, RoutPercussion.Route route, int adjacent, int crossing, int edgePartner) {
        material(slot, corpus, cell, velocity, articulation, pathArticulation, pressure, patch, route, adjacent, crossing, edgePartner, 0);
    }

    void material(int slot, NoutCorpus corpus, int cell, int velocity, int articulation, int pathArticulation, float pressure,
                  NoutSamplePatch patch, RoutPercussion.Route route, int adjacent, int crossing, int edgePartner, float edgeDepth) {
        material(slot,corpus,cell,velocity,articulation,pathArticulation,pressure,patch,route,adjacent,crossing,edgePartner,edgeDepth,patch!=null && patch.engine.points() ? -1f : .5f);
    }

    void material(int slot, NoutCorpus corpus, int cell, int velocity, int articulation, int pathArticulation, float pressure,
                  NoutSamplePatch patch, RoutPercussion.Route route, int adjacent, int crossing, int edgePartner, float edgeDepth, float gesture) {
        NoutCorpusVoices.Target previous = corpusTargets.get(slot);
        if (corpus == null || !corpus.populated(cell)) {
            if (previous != null) corpusTargets.set(slot, null);
        } else if (previous == null || previous.corpus != corpus || previous.cell != cell
                || previous.velocity != velocity || previous.articulation != articulation
                || previous.pathArticulation != pathArticulation || previous.pressure != pressure
                || previous.patch != patch || previous.route != route || adjacent >= 0 && previous.partnerCell != adjacent
                || previous.gesture != gesture || previous.edgeDepth != edgeDepth || previous.crossing != crossing || (edgePartner >= 0 && previous.edge.partnerCell != edgePartner)) {
            corpusTargets.set(slot, new NoutCorpusVoices.Target(corpus, cell, velocity, articulation,
                    pathArticulation, pressure, patch, route, adjacent, crossing, edgePartner, edgeDepth, gesture));
        }
    }

    private final AtomicIntegerArray synthTargets = new AtomicIntegerArray(RoutSynthVoices.SLOTS);
    private final AtomicReferenceArray<RoutPercussion.Route> synthRoutes =
            new AtomicReferenceArray<>(RoutSynthVoices.SLOTS);
    private final AtomicReferenceArray<RoutDrumPatch> synthPatches =
            new AtomicReferenceArray<>(RoutSynthVoices.SLOTS);
    private final AtomicReferenceArray<RoutSynthBankFx.Settings> synthEffects =
            new AtomicReferenceArray<>(GestureEngine.MIDI_BANKS);
    private enum State { INACTIVE, STARTING, LIVE, STOPPED }
    private State state = State.INACTIVE;
    private Worker worker;
    private boolean requested;
    private int requestedBurst, sampleRate;
    private volatile RoutOutputBuffer buffer = RoutOutputBuffer.STANDARD;
    private RoutOutputBuffer liveBuffer;
    private volatile boolean metersEnabled;
    private final AtomicIntegerArray bankPeaks = new AtomicIntegerArray(2 * GestureEngine.MIDI_BANKS);

    void enableBankMeters(boolean enabled) {
        metersEnabled = enabled;
        if (!enabled) clearPeaks();
    }

    float peak(int bank, int channel) {
        return metersEnabled ? Float.intBitsToFloat(bankPeaks.get(2 * bank + channel)) : 0;
    }

    private void clearPeaks() {
        for (int i = 0; i < bankPeaks.length(); i++) bankPeaks.set(i, 0);
    }

    private volatile float master = 1;
    volatile boolean tapeBrake;
    private int auditionPress;

    private volatile EffectState effectState = new EffectState(RoutPercussionMix.Settings.DEFAULT,
            RoutPercussion.DEFAULT_BPM);

    private static final class EffectState {
        final RoutPercussionMix.Settings settings;
        final int bpm;

        EffectState(RoutPercussionMix.Settings settings, int bpm) {
            this.settings = settings;
            this.bpm = bpm;
        }
    }

    void configureEffects(RoutPercussionMix.Settings settings, int bpm) {
        effectState = new EffectState(settings, bpm);
    }

    void configureSynthEffects(int bank, RoutSynthBankFx.Settings settings) {
        if (synthEffects.get(bank) != settings) synthEffects.set(bank, settings);
    }

    void setMaster(int level) { master = level * .01f; }

    void synthPitch(int bank, int lane, int note, int velocity, float contact, RoutPercussion.Route route,
                    RoutDrumPatch patch, int articulation) {
        synthPitch(bank * GestureEngine.LANES + lane, note, velocity, contact, route, patch, articulation);
    }

    void previewSynth(RoutDrumPatch patch, int note) {
        if (note != RoutSynth.REST) auditionPress = auditionPress % 1023 + 1;
        synthPitch(RoutSynthVoices.PREVIEW, note, 104, .56f, null, patch, auditionPress);
    }

    private void synthPitch(int slot, int note, int velocity, float contact, RoutPercussion.Route route,
                            RoutDrumPatch patch, int articulation) {
        if (route != null && synthRoutes.get(slot) != route) synthRoutes.set(slot, route);
        if ((route != null || note != RoutSynth.REST) && synthPatches.get(slot) != patch) {
            synthPatches.set(slot, patch);
        }
        int previous = synthTargets.get(slot);
        int target = RoutSynthVoices.target(previous, note, velocity, contact, articulation);
        if (target != previous) synthTargets.set(slot, target);
    }

    RoutPercussionAudio(Handler ui, Runnable outputChanged, Runnable reportFailure) {
        this.ui = ui;
        this.outputChanged = outputChanged;
        this.reportFailure = reportFailure;
    }

    private void updateOutputRoute(Worker source, AudioTrack track) {
        if (worker != source || source.activeTrack != track || !source.running) return;
        AudioDeviceInfo device = track.getRoutedDevice();
        RoutOutputTrim.Route route = RoutOutputTrim.Route.OTHER;
        if (device != null) {
            switch (device.getType()) {
                case AudioDeviceInfo.TYPE_WIRED_HEADSET:
                case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
                    route = RoutOutputTrim.Route.JACK;
                    break;
                case AudioDeviceInfo.TYPE_LINE_ANALOG:
                case AudioDeviceInfo.TYPE_AUX_LINE:
                    route = RoutOutputTrim.Route.LINE;
                    break;
                default: break;
            }
        }
        boolean changed = outputTrim.setRoute(route, device == null ? -1 : device.getId());
        source.confirmedOutputTrack = track;
        if (changed) outputChanged.run();
    }

    private void clearOutputRoute() {
        if (outputTrim.setRoute(RoutOutputTrim.Route.OTHER, -1)) outputChanged.run();
    }

    String status() {
        switch (state) {
            case STARTING: return "AUDIO STARTING";
            case LIVE: return "AUDIO LIVE  " + sampleRate + " HZ";
            case STOPPED: return "AUDIO STOPPED";
            default: return "AUDIO INACTIVE";
        }
    }

    boolean canRestart() { return requested && state != State.STARTING; }

    RoutOutputBuffer buffer() { return buffer; }
    void setBuffer(RoutOutputBuffer choice) { buffer = choice; }
    boolean bufferChangePending() { return state == State.LIVE && liveBuffer != buffer; }

    private void status(State next) {
        state = next;
        outputChanged.run();
    }

    void open(AudioManager manager) {
        if (requested) return;
        requestedBurst = burst(manager);
        requested = true;
        if (worker == null) startWorker();
        else {
            worker.restartRequested = true;
            status(State.STARTING);
        }
    }

    private void startWorker() {
        worker = new Worker(requestedBurst);
        status(State.STARTING);
        new Thread(worker, "SLAB audio").start();
    }

    void restart() {
        if (!canRestart()) return;
        if (worker == null) startWorker();
        else {
            worker.restartRequested = true;
            worker.running = false;
            status(State.STARTING);
        }
    }

    void close() {
        requested = false;
        if (worker != null) worker.running = false;
        clearOutputRoute();
        if (state != State.INACTIVE) status(State.INACTIVE);
    }

    private void workerFinished(Worker source, boolean failed) {
        if (worker != source) return;
        worker = null;
        clearPeaks();
        clearOutputRoute();
        if (!requested) return;
        if (failed && !source.restartRequested) {
            status(State.STOPPED);
            reportFailure.run();
        } else {
            startWorker();
        }
    }

    RoutWaveCapture record(File file, RoutWaveCapture.Result finished) {
        Worker active = worker;
        if (active == null || !active.running) return null;
        RoutWaveCapture take = new RoutWaveCapture(file, BLOCK * CHANNELS, finished);
        active.recording = take;
        if (!active.running) take.stop();
        return take;
    }

    void releaseRecording(RoutWaveCapture capture) {
        Worker active = worker;
        if (active != null && active.recording == capture) active.recording = null;
    }

    void strike(RoutPercussion.Hit hit) {
        Worker active = worker;
        if (active == null || !active.running) return;
        synchronized (active.hits) {
            if (active.hits.size() >= MAX_PENDING) active.hits.removeIf(next -> !next.valid());
            if (active.hits.size() < MAX_PENDING) active.hits.add(hit);
        }
    }

    void preview(RoutDrumPatch patch) {
        Worker active = worker;
        if (active != null && active.running) active.preview = new Preview(patch);
    }

    private static final class Preview {
        final RoutDrumPatch patch;
        Preview(RoutDrumPatch patch) { this.patch = patch; }
    }

    private static int burst(AudioManager manager) {
        if (manager != null) {
            try {
                int frames = Integer.parseInt(manager.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER));
                if (frames > 0 && frames <= 2048) return frames;
            } catch (NumberFormatException ignored) {}
        }
        return BLOCK;
    }

    private final class Worker implements Runnable {
        final int burst;
        Worker(int burst) { this.burst = burst; }

        final PriorityQueue<RoutPercussion.Hit> hits =
                new PriorityQueue<>(Comparator.comparingDouble(hit -> hit.at));
        volatile boolean running = true;
        boolean restartRequested;
        volatile AudioTrack activeTrack, confirmedOutputTrack;
        volatile RoutWaveCapture recording;
        volatile Preview preview;
        private Preview lastPreview;

        @Override public void run() {
            boolean failed = false;
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
                if (stream() && running) {
                    ui.post(() -> {
                        if (worker == this && running) status(State.STARTING);
                    });
                    if (stream() && running) throw new IllegalStateException("Audio output route disconnected twice");
                }
            } catch (RuntimeException | LinkageError error) {
                if (running) {
                    failed = true;
                    Log.e(TAG, "SLAB output stopped", error);
                }
            } finally {
                running = false;
                RoutWaveCapture take = recording;
                if (take != null) take.stop();
                boolean stoppedWithError = failed;
                ui.post(() -> workerFinished(this, stoppedWithError));
            }
        }

        private AudioTrack openTrack(int rate, RoutOutputBuffer profile) {
            AudioTrack track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setBufferSizeInBytes(profile.requestedCapacity(burst) * CHANNELS * Short.BYTES)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY).build();
            if (track.getState() == AudioTrack.STATE_INITIALIZED) return track;
            track.release();
            throw new IllegalStateException("PCM16 stereo track not initialized");
        }

        // A dead stream can occur when Android changes output routes. Reopen once.
        private boolean stream() {
            RoutOutputBuffer profile = buffer;
            AudioTrack track;
            try {
                track = openTrack(RATE, profile);
            } catch (IllegalArgumentException | IllegalStateException unavailable) {
                int nativeRate = AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC);
                if (nativeRate <= 0 || nativeRate == RATE) throw unavailable;
                track = openTrack(nativeRate, profile);
            }
            final AudioTrack playingTrack = track;
            activeTrack = playingTrack;
            AudioRouting.OnRoutingChangedListener listener = ignored -> updateOutputRoute(this, playingTrack);
            track.addOnRoutingChangedListener(listener, ui);
            try (RoutNativeDrums full = new RoutNativeDrums(track.getSampleRate(), RoutDrumSynth.VOICES + RoutSynthVoices.NATIVE_SLOTS)) {
                int rate = track.getSampleRate();
                int capacity = track.getBufferCapacityInFrames();
                boolean fast = track.getPerformanceMode() == AudioTrack.PERFORMANCE_MODE_LOW_LATENCY;
                int minimumBytes = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO,
                        AudioFormat.ENCODING_PCM_16BIT);
                int minimumFrames = minimumBytes / (CHANNELS * Short.BYTES);
                int queue = resize(track, profile.startingFrames(burst, BLOCK, minimumFrames, fast, capacity));
                RoutDrumSynth synth = new RoutDrumSynth(rate, full, null);
                synth.setCorpusVoices(new NoutCorpusVoices(rate, corpusTargets, synthEffects, plateLevels, screenContacts));
                RoutDrumSynth.BankPeaks meters = new RoutDrumSynth.BankPeaks(rate);
                boolean wasMetering = false;
                short[] wire = new short[BLOCK * CHANNELS], recordWire = new short[wire.length];
                float[] samples = new float[wire.length], recordSamples = new float[wire.length];
                long submitted = 0;
                while (submitted < queue && running) {
                    int size = CHANNELS * Math.min(BLOCK, queue - (int) submitted);
                    int count = track.write(wire, 0, size, AudioTrack.WRITE_NON_BLOCKING);
                    if (count < 0) throw new IllegalStateException("PCM prime error " + count);
                    if (count == 0) break;
                    submitted += count / CHANNELS;
                }
                if (!running) return false;
                track.play();
                ui.post(() -> {
                    if (worker != this || activeTrack != playingTrack || !running) return;
                    sampleRate = rate;
                    liveBuffer = profile;
                    updateOutputRoute(this, playingTrack);
                    status(State.LIVE);
                });
                Log.i(TAG, "PCM16 " + rate + " Hz, " + BLOCK + " frame blocks, FAST=" + fast
                        + ", queue=" + queue + ", capacity=" + capacity + ", prime=" + submitted
                        + ", buffer=" + profile.name());
                AudioTimestamp stamp = new AudioTimestamp();
                boolean timed = false;
                int blocks = 0, lastUnderruns = 0, trimRevision = Integer.MIN_VALUE;
                while (running) {
                    long readHead = Integer.toUnsignedLong(track.getPlaybackHeadPosition());
                    long ahead = Math.min(capacity, (submitted - readHead) & 0xffffffffL);
                    double now = System.nanoTime() * .000001;
                    double start = now + ahead * 1000d / rate;
                    if ((blocks & 15) == 0) timed = track.getTimestamp(stamp);
                    if (timed) {
                        double estimated = stamp.nanoTime * .000001 + (submitted - stamp.framePosition) * 1000d / rate;
                        if (Math.abs(estimated - start) < 35) start = estimated;
                    }
                    int cursor = 0;
                    boolean meterBlock = metersEnabled;
                    if (meterBlock) {
                        if (!wasMetering) meters.clear();
                        meters.begin();
                    }
                    synth.meter(meterBlock ? meters : null);
                    wasMetering = meterBlock;
                    synth.setMaster(master);
                    RoutOutputTrim.Playback trim = confirmedOutputTrack == playingTrack
                            ? outputTrim.playback() : RoutOutputTrim.Playback.UNITY;
                    synth.setOutputTrim(trim.gain, trim.revision != trimRevision);
                    trimRevision = trim.revision;
                    RoutWaveCapture take = recording;
                    float[] capture = take == null ? null : recordSamples;
                    EffectState effect = effectState;
                    synth.configureEffects(effect.settings, effect.bpm);
                    synth.tapeBrake = tapeBrake;
                    Preview request = preview;
                    if (request != lastPreview) {
                        synth.preview(request.patch);
                        lastPreview = request;
                    }
                    while (cursor < BLOCK) {
                        RoutPercussion.Hit hit = poll(start + BLOCK * 1000d / rate);
                        if (hit == null) break;
                        int offset = Math.max(cursor, Math.min(BLOCK - 1, (int) ((hit.at - start) * rate / 1000)));
                        synth.render(samples, cursor, offset, capture);
                        if (hit.valid()) synth.strike(hit);
                        cursor = offset;
                    }
                    synth.render(samples, cursor, BLOCK, capture);
                    if (meterBlock && metersEnabled) {
                        float[] peaks = meters.measure();
                        for (int i = 0; i < peaks.length; i++) bankPeaks.set(i, Float.floatToRawIntBits(peaks[i]));
                    }
                    for (int i = 0; i < wire.length; i++) wire[i] = (short) (samples[i] * 32767);
                    if (capture != null) {
                        for (int i = 0; i < recordWire.length; i++) recordWire[i] = (short) (capture[i] * 32767);
                    }
                    int written = 0;
                    while (running && written < wire.length) {
                        int count = track.write(wire, written, wire.length - written, AudioTrack.WRITE_BLOCKING);
                        if (count == AudioTrack.ERROR_DEAD_OBJECT) return true;
                        if (count <= 0) throw new IllegalStateException("AudioTrack write error " + count);
                        written += count;
                        submitted += count / CHANNELS;
                    }
                    if (take != null) take.offer(recordWire, written - written % CHANNELS, rate);
                    if ((++blocks & 63) == 0) {
                        int underruns = track.getUnderrunCount();
                        if (blocks > 256 && underruns > lastUnderruns && queue < capacity) {
                            queue = resize(track, Math.min(capacity, queue + burst));
                            Log.i(TAG, "Queue raised to " + queue + " frames after " + underruns + " underruns");
                        }
                        lastUnderruns = underruns;
                    }
                }
                return false;
            } finally {
                activeTrack = confirmedOutputTrack = null;
                track.removeOnRoutingChangedListener(listener);
                track.release();
                ui.post(() -> {
                    if (worker == this && activeTrack == null) clearOutputRoute();
                });
            }
        }

        private int resize(AudioTrack track, int frames) {
            int actual = track.setBufferSizeInFrames(frames);
            return actual > 0 ? actual : track.getBufferSizeInFrames();
        }

        private RoutPercussion.Hit poll(double before) {
            synchronized (hits) {
                while (!hits.isEmpty() && !hits.peek().valid()) hits.remove();
                return !hits.isEmpty() && hits.peek().at < before ? hits.remove() : null;
            }
        }
    }
}
