package com.s3g.nout;

import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.projection.MediaProjection;
import android.os.Build;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.locks.LockSupport;

final class NoutTake {
    static final int VIDEO_FPS = 30;
    interface Listener {
        void started();
        void finished(String message);
    }

    private static final int RATE = 48_000, CHUNK = 1024, QUEUE = 128;
    private static final long WAV_LIMIT = (0xffffffffL - 36) / 4;
    private static final long PCM_LEAD_US = 100_000;
    static volatile NoutTake active;

    private static final class PcmBlock {
        final short[] samples = new short[NoutEngine.BLOCK * 2];
        long start, end;
        int rate;
    }

    private final File folder;
    private final MediaProjection projection;
    private final NoutDualScreenVideo.Source bothScreens;
    private final Handler ui;
    private final Listener listener;
    private final int width, height, density;
    private final PcmBlock[] pcm = new PcmBlock[QUEUE];
    private final ByteBuffer audioData = ByteBuffer.allocate(CHUNK * 4).order(ByteOrder.LITTLE_ENDIAN);
    private final short[] captureHistory = new short[NoutCaptureDecimator.HISTORY_SAMPLES];
    private long captureHistoryEnd = -1;
    private volatile long written, read, begin, finish;
    private long lastPcmEnd, audioFrames;
    private int lastRate;
    private long resampleRemainder;
    private boolean announced;

    static synchronized void start(File folder, MediaProjection projection, NoutDualScreenVideo.Source bothScreens,
                                   Handler ui, int width, int height, int density, Listener listener) {
        if (active != null) throw new IllegalStateException("A take is already open.");
        NoutTake take = new NoutTake(folder, projection, bothScreens, ui, width, height, density, listener);
        active = take;
        new Thread(take::run, "NOUT on-tablet recording").start();
    }

    private NoutTake(File folder, MediaProjection projection, NoutDualScreenVideo.Source bothScreens,
                     Handler ui, int width, int height,
                     int density, Listener listener) {
        this.folder = folder;
        this.projection = projection;
        this.bothScreens = bothScreens;
        this.ui = ui;
        this.listener = listener;
        float scale = Math.min(1f, Math.min(1600f / Math.max(1, width), 1000f / Math.max(1, height)));
        this.width = bothScreens == null ? Math.max(2, (int) (width * scale) & ~1) : bothScreens.width;
        this.height = bothScreens == null ? Math.max(2, (int) (height * scale) & ~1) : bothScreens.height;
        this.density = density;
        for (int i = 0; i < pcm.length; i++) pcm[i] = new PcmBlock();
    }

    static boolean videoActive() {
        NoutTake take = active;
        return take != null && take.projection != null && take.finish == 0;
    }

    static long timeUs() { return System.nanoTime() / 1000; }

    void stop() {
        if (finish == 0) finish = timeUs();
    }

    // Called by NOUT's audio thread. The recorder never holds a lock on this path.
    void audio(short[] samples, int rate, long stamp) {
        long start = begin;
        long index = written;
        if (start == 0 || finish != 0 || stamp < start || rate < 8_000 || index - read >= QUEUE) return;
        long frame = (stamp - start) * RATE / 1_000_000;
        if (lastRate == rate && Math.abs(frame - lastPcmEnd) < RATE / 25) frame = lastPcmEnd;
        else resampleRemainder = 0;
        frame = Math.max(frame, lastPcmEnd);
        long scaled = (samples.length / 2L) * RATE + resampleRemainder;
        PcmBlock block = pcm[(int) (index & (QUEUE - 1))];
        System.arraycopy(samples, 0, block.samples, 0, samples.length);
        block.start = frame;
        block.end = frame + scaled / rate;
        block.rate = rate;
        resampleRemainder = scaled % rate;
        lastRate = rate;
        lastPcmEnd = block.end;
        written = index + 1;
    }

    private void run() {
        File partial = null;
        String message;
        try {
            if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("Recording folder is unavailable.");
            partial = File.createTempFile(".take-", ".part", folder);
            if (projection == null) writeWav(partial);
            else writeMp4(partial);
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.ROOT).format(new Date());
            File saved = new File(folder, "NOUT-" + stamp + (projection == null ? ".wav" : ".mp4"));
            if (!partial.renameTo(saved)) throw new IOException("Could not finish saving the take.");
            message = "Saved " + saved.getName();
        } catch (IOException | RuntimeException failure) {
            Log.w("NoutTake", "Recording failed", failure);
            message = failure.getMessage() == null ? "Recording failed." : failure.getMessage();
        } finally {
            synchronized (NoutTake.class) { active = null; }
            if (projection != null) projection.stop();
            if (partial != null && partial.exists() && !partial.delete()) partial.deleteOnExit();
        }
        String result = message;
        ui.post(() -> listener.finished(result));
    }

    private void announce() {
        if (announced) return;
        announced = true;
        ui.post(listener::started);
    }

    private int availableFrames() {
        long end = finish;
        long time = end == 0 ? timeUs() - PCM_LEAD_US : end;
        long elapsedFrames = (time - begin) * RATE / 1_000_000;
        long available = (projection == null ? Math.min(WAV_LIMIT, elapsedFrames) : elapsedFrames) - audioFrames;
        if (available >= CHUNK) return CHUNK;
        return end != 0 ? (int) Math.max(0, available) : 0;
    }

    private void fillPcm(int frames) {
        audioData.clear();
        for (long frame = audioFrames; frame < audioFrames + frames; frame++) {
            PcmBlock block = nextBlock(frame);
            if (block == null || frame < block.start) { audioData.putInt(0); continue; }
            long position = (frame - block.start) * block.rate;
            int count = block.samples.length / 2;
            int index = Math.min(count - 1, (int) (position / RATE));
            if (block.rate == RATE * 2) {
                short[] history = captureHistoryEnd == block.start ? captureHistory : null;
                audioData.putShort(NoutCaptureDecimator.sample(block.samples, history, index * 2));
                audioData.putShort(NoutCaptureDecimator.sample(block.samples, history, index * 2 + 1));
                continue;
            }
            int next = Math.min(count - 1, index + 1);
            int fraction = (int) (position % RATE);
            for (int channel = 0; channel < 2; channel++) {
                int from = block.samples[2 * index + channel], to = block.samples[2 * next + channel];
                audioData.putShort((short) (from + (to - from) * (long) fraction / RATE));
            }
        }
        audioData.flip();
    }

    private PcmBlock nextBlock(long frame) {
        while (read < written) {
            PcmBlock block = pcm[(int) (read & (QUEUE - 1))];
            if (frame < block.end) return block;
            if (block.rate == RATE * 2) {
                System.arraycopy(block.samples, block.samples.length - captureHistory.length,
                        captureHistory, 0, captureHistory.length);
                captureHistoryEnd = block.end;
            } else {
                captureHistoryEnd = -1;
            }
            read++;
        }
        return null;
    }

    private void writeWav(File file) throws IOException {
        try (RandomAccessFile out = new RandomAccessFile(file, "rw")) {
            out.seek(44);
            begin = timeUs();
            announce();
            while (true) {
                if (audioFrames == WAV_LIMIT) stop();
                int frames = availableFrames();
                if (frames > 0) {
                    fillPcm(frames);
                    out.write(audioData.array(), 0, frames * 4);
                    audioFrames += frames;
                } else if (finish != 0) break;
                else LockSupport.parkNanos(5_000_000);
            }
            if (audioFrames == 0) throw new IOException("The take was too short to save.");
            int bytes = (int) (audioFrames * 4);
            ByteBuffer header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
            header.putInt(0x46464952).putInt(bytes + 36).putInt(0x45564157);
            header.putInt(0x20746d66).putInt(16).putShort((short) 1).putShort((short) 2);
            header.putInt(RATE).putInt(RATE * 4).putShort((short) 4).putShort((short) 16);
            header.putInt(0x61746164).putInt(bytes);
            out.seek(0);
            out.write(header.array());
        }
    }

    private MediaFormat videoFormat() {
        MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        format.setInteger(MediaFormat.KEY_BIT_RATE, 10_000_000);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, VIDEO_FPS);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        format.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 200_000);
        return format;
    }

    private MediaFormat audioFormat() {
        MediaFormat format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 2);
        format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        format.setInteger(MediaFormat.KEY_BIT_RATE, 192_000);
        return format;
    }

    private void writeMp4(File file) throws IOException {
        if (Build.VERSION.SDK_INT < 29) throw new IOException("Video recording needs Android 10 or newer.");
        MediaProjection.Callback callback = new MediaProjection.Callback() {
            @Override public void onStop() { stop(); }
        };
        projection.registerCallback(callback, ui);
        Surface surface = null;
        try (EncodeTrack video = new EncodeTrack(videoFormat(), true);
             EncodeTrack audio = new EncodeTrack(audioFormat(), false);
             TakeMuxer mux = new TakeMuxer(file)) {
            surface = video.codec.createInputSurface();
            video.codec.start();
            audio.codec.start();
            try (NoutDualScreenVideo composite = bothScreens == null ? null : new NoutDualScreenVideo(bothScreens, surface)) {
                begin = timeUs();
                encodeVideo(video, audio, mux, composite, surface);
            }
            if (!mux.started || video.count < 2 || audio.count == 0)
                throw new IOException("The take was too short to save.");
            mux.finish();
        } finally {
            if (surface != null) surface.release();
            projection.unregisterCallback(callback);
        }
    }

    private void encodeVideo(EncodeTrack video, EncodeTrack audio, TakeMuxer mux,
                             NoutDualScreenVideo composite, Surface surface) throws IOException {
        VirtualDisplay display = projection.createVirtualDisplay("NOUT recording",
                composite == null ? width : bothScreens.upperWidth,
                composite == null ? height : bothScreens.upperHeight, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                composite == null ? surface : composite.upperSurface(), null, ui);
        if (display == null) throw new IOException("Android did not start screen capture.");
        try {
            long stopDeadline = 0;
            while (!video.ended || !audio.ended) {
                long now = timeUs();
                if (finish == 0 && composite != null) {
                    if (composite.lowerScreenLost(now)) stop();
                    else composite.drawIfDue(now);
                }
                if (finish != 0 && stopDeadline == 0) {
                    display.release();
                    display = null;
                    video.codec.signalEndOfInputStream();
                    stopDeadline = SystemClock.elapsedRealtime() + 5000;
                }
                feedAudio(audio);
                mux.drain(video);
                mux.drain(audio);
                if (video.count > 0) announce();
                if (stopDeadline > 0 && SystemClock.elapsedRealtime() > stopDeadline)
                    throw new IOException("The recorder did not finish encoding the take.");
                if (!announced && now - begin > 5_000_000)
                    throw new IOException(composite == null ? "Android did not provide screen frames."
                            : "Both NOUT displays did not provide video frames.");
                LockSupport.parkNanos(2_000_000);
            }
        } finally {
            if (display != null) display.release();
        }
    }

    private void feedAudio(EncodeTrack audio) {
        if (audio.inputEnded) return;
        int frames = availableFrames();
        if (frames == 0 && finish == 0) return;
        int index = audio.codec.dequeueInputBuffer(0);
        if (index < 0) return;
        long stamp = audioFrames * 1_000_000 / RATE;
        if (frames == 0) {
            audio.codec.queueInputBuffer(index, 0, 0, stamp, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            audio.inputEnded = true;
        } else {
            fillPcm(frames);
            ByteBuffer target = audio.codec.getInputBuffer(index);
            target.clear();
            target.put(audioData);
            audio.codec.queueInputBuffer(index, 0, frames * 4, stamp, 0);
            audioFrames += frames;
        }
    }

    private static MediaCodec openVideoEncoder(MediaFormat format) throws IOException {
        int width = format.getInteger(MediaFormat.KEY_WIDTH);
        int height = format.getInteger(MediaFormat.KEY_HEIGHT);
        MediaCodecInfo[] encoders = new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos();
        for (MediaCodecInfo encoder : encoders) {
            if (!encoder.isEncoder() || (Build.VERSION.SDK_INT >= 29 && !encoder.isHardwareAccelerated())) continue;
            MediaCodec codec = null;
            try {
                MediaCodecInfo.CodecCapabilities capabilities = encoder.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC);
                if (!capabilities.getVideoCapabilities().isSizeSupported(width, height)) continue;
                codec = MediaCodec.createByCodecName(encoder.getName());
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                return codec;
            } catch (IOException | IllegalArgumentException | IllegalStateException unavailable) {
                if (codec != null) codec.release();
            }
        }
        throw new IOException("No compatible hardware H.264 encoder");
    }

    private static final class EncodeTrack implements AutoCloseable {
        final MediaCodec codec;
        final boolean video;
        final MediaCodec.BufferInfo sample = new MediaCodec.BufferInfo();
        int track = -1, count;
        boolean inputEnded, ended;

        EncodeTrack(MediaFormat format, boolean video) throws IOException {
            this.video = video;
            codec = video ? openVideoEncoder(format) : MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            if (!video) {
                try {
                    codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                } catch (RuntimeException failure) {
                    codec.release();
                    throw failure;
                }
            }
        }

        @Override public void close() { codec.release(); }
    }

    private final class TakeMuxer implements AutoCloseable {
        final MediaMuxer writer;
        final List<EncodedSample> pending = new ArrayList<>();
        int tracks;
        boolean started, stopped;

        TakeMuxer(File file) throws IOException {
            writer = new MediaMuxer(file.getPath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        }

        void drain(EncodeTrack track) throws IOException {
            for (int step = 0; step < 16 && !track.ended; step++) {
                MediaCodec.BufferInfo info = track.sample;
                int index = track.codec.dequeueOutputBuffer(info, 0);
                if (index == MediaCodec.INFO_TRY_AGAIN_LATER) break;
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track.track = writer.addTrack(track.codec.getOutputFormat());
                    if (++tracks == 2) start();
                } else if (index >= 0) {
                    try {
                        track.ended = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                        if (info.size == 0 || (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) continue;
                        if (track.track < 0) throw new IOException("The encoder did not provide a track format.");
                        long stamp = track.video ? Math.max(0, info.presentationTimeUs - begin) : info.presentationTimeUs;
                        ByteBuffer data = track.codec.getOutputBuffer(index);
                        info.presentationTimeUs = stamp;
                        info.flags &= ~MediaCodec.BUFFER_FLAG_END_OF_STREAM;
                        if (started) writer.writeSampleData(track.track, data, info);
                        else {
                            if (pending.size() == 120) throw new IOException("The audio and video encoders did not start together.");
                            byte[] bytes = new byte[info.size];
                            data.position(info.offset);
                            data.get(bytes);
                            pending.add(new EncodedSample(track.track, bytes, stamp, info.flags));
                        }
                        track.count++;
                    } finally {
                        track.codec.releaseOutputBuffer(index, false);
                    }
                }
            }
        }

        private void start() {
            writer.start();
            started = true;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            for (EncodedSample sample : pending) {
                info.set(0, sample.bytes.length, sample.time, sample.flags);
                writer.writeSampleData(sample.track, ByteBuffer.wrap(sample.bytes), info);
            }
            pending.clear();
        }

        void finish() {
            writer.stop();
            stopped = true;
        }

        @Override public void close() {
            if (started && !stopped) {
                try { writer.stop(); } catch (RuntimeException ignored) { }
            }
            writer.release();
        }
    }

    private static final class EncodedSample {
        final int track, flags;
        final byte[] bytes;
        final long time;

        EncodedSample(int track, byte[] bytes, long time, int flags) {
            this.track = track;
            this.bytes = bytes;
            this.time = time;
            this.flags = flags;
        }
    }
}
