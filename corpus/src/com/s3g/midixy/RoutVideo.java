package com.s3g.midixy;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.os.SystemClock;
import android.view.Surface;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;

/** Silent H.264 video of ROUT's windows. Audio from the MIDI host is recorded separately. */
final class RoutVideo {
    static final int FPS = 30;
    private static final String MIME = MediaFormat.MIMETYPE_VIDEO_AVC;
    private static final long DRAIN_TIMEOUT_MS = 3000;

    interface Result {
        void finished(File file, Exception problem);
    }

    private volatile boolean stopping;
    private int track = -1;
    private int samples;

    RoutVideo(RoutScreenVideo.Source source, File target, Result result) {
        new Thread(() -> {
            File saved = null;
            Exception problem = null;
            try {
                File folder = target.getParentFile();
                if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("Cannot open recordings folder.");
                File partial = File.createTempFile(".video-", ".partial", folder);
                try {
                    if (record(source, partial)) {
                        if (target.exists() || !partial.renameTo(target)) throw new IOException("Cannot save video.");
                        saved = target;
                    }
                } finally {
                    if (partial.exists()) partial.delete();
                }
            } catch (IOException | RuntimeException failure) {
                problem = failure;
            }
            result.finished(saved, problem);
        }, "NOUT video encoder").start();
    }

    void stop() { stopping = true; }

    private boolean record(RoutScreenVideo.Source source, File output) throws IOException {
        MediaFormat format = MediaFormat.createVideoFormat(MIME, source.width, source.height);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        format.setInteger(MediaFormat.KEY_BIT_RATE, 8_000_000);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, FPS);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        MediaCodec codec = MediaCodec.createEncoderByType(MIME);
        MediaMuxer muxer = null;
        Surface input = null;
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            input = codec.createInputSurface();
            codec.start();
            muxer = new MediaMuxer(output.getPath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            try (RoutScreenVideo video = new RoutScreenVideo(source, input)) {
                while (!stopping) {
                    long now = System.nanoTime() / 1000;
                    if (video.screenLost(now)) {
                        if (samples == 0) throw new IOException("NOUT's window is unavailable.");
                        break;
                    }
                    video.drawIfDue(now);
                    drain(codec, muxer, info, 5000);
                }
                codec.signalEndOfInputStream();
                long deadline = SystemClock.elapsedRealtime() + DRAIN_TIMEOUT_MS;
                while (!drain(codec, muxer, info, 10_000)) {
                    if (SystemClock.elapsedRealtime() >= deadline) throw new IOException("Video encoder did not finish.");
                }
            }
            if (samples > 0) {
                muxer.stop();
                return true;
            }
            return false;
        } finally {
            try {
                if (muxer != null) muxer.release();
            } finally {
                try { codec.release(); }
                finally { if (input != null) input.release(); }
            }
        }
    }

    private boolean drain(MediaCodec codec, MediaMuxer muxer, MediaCodec.BufferInfo info, long waitUs) {
        for (;;) {
            int index = codec.dequeueOutputBuffer(info, waitUs);
            if (index == MediaCodec.INFO_TRY_AGAIN_LATER) return false;
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = muxer.addTrack(codec.getOutputFormat());
                muxer.start();
            } else if (index >= 0) {
                try {
                    if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        ByteBuffer frame = codec.getOutputBuffer(index);
                        frame.position(info.offset);
                        frame.limit(info.offset + info.size);
                        muxer.writeSampleData(track, frame, info);
                        samples++;
                    }
                } finally { codec.releaseOutputBuffer(index, false); }
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return true;
            }
            waitUs = 0;
        }
    }
}
