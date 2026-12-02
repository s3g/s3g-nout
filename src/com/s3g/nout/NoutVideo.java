package com.s3g.nout;

import android.graphics.Canvas;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;
import android.view.View;

import java.io.IOException;
import java.nio.ByteBuffer;

/** Draws the app into a hardware encoder surface while the codec thread drains it. */
final class NoutVideo implements AutoCloseable {
    private static final String MIME = MediaFormat.MIMETYPE_VIDEO_AVC;
    private static final int FPS = 30;
    private final Handler ui;
    private final View root;
    final NoutCapture.MotionStream stream;
    private final int width, height;
    private final Object drawing = new Object();
    private final Runnable tick = this::draw;
    private volatile boolean closed;
    private volatile Surface surface;
    private long nextAt;

    NoutVideo(Handler ui, View root, NoutCapture.MotionStream stream) {
        this.ui = ui;
        this.root = root;
        this.stream = stream;
        float scale = Math.min(1, Math.min(1600f / root.getWidth(), 1000f / root.getHeight()));
        width = Math.max(2, (int) (root.getWidth() * scale) & ~1);
        height = Math.max(2, (int) (root.getHeight() * scale) & ~1);
        new Thread(this::encode, "NOUT motion encoder").start();
    }

    private void draw() {
        synchronized (drawing) {
            if (closed || surface == null || root.getWidth() <= 0 || root.getHeight() <= 0) return;
            try {
                Canvas canvas = surface.lockHardwareCanvas();
                try {
                    canvas.drawColor(0xff101719);
                    float scale = Math.min(width / (float) root.getWidth(), height / (float) root.getHeight());
                    canvas.translate((width - root.getWidth() * scale) / 2, (height - root.getHeight() * scale) / 2);
                    canvas.scale(scale, scale);
                    root.draw(canvas);
                } finally {
                    surface.unlockCanvasAndPost(canvas);
                }
            } catch (RuntimeException failure) {
                fail(failure);
                return;
            }
        }
        long now = SystemClock.uptimeMillis();
        nextAt = Math.max(nextAt + 1000 / FPS, now);
        if (!closed) ui.postAtTime(tick, nextAt);
    }

    private void encode() {
        MediaCodec codec = null;
        try {
            MediaFormat format = MediaFormat.createVideoFormat(MIME, width, height);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            format.setInteger(MediaFormat.KEY_FRAME_RATE, FPS);
            format.setInteger(MediaFormat.KEY_BIT_RATE, 8_000_000);
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
            codec = openEncoder(format);
            if (closed) return;
            surface = codec.createInputSurface();
            codec.start();
            nextAt = SystemClock.uptimeMillis();
            ui.post(tick);
            drain(codec);
        } catch (IOException | RuntimeException failure) {
            if (!closed) fail(failure);
        } finally {
            close();
            synchronized (drawing) {
                if (surface != null) surface.release();
                surface = null;
            }
            if (codec != null) codec.release();
        }
    }

    static MediaCodec openEncoder(MediaFormat format) throws IOException {
        int width = format.getInteger(MediaFormat.KEY_WIDTH);
        int height = format.getInteger(MediaFormat.KEY_HEIGHT);
        MediaCodecInfo[] encoders = new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos();
        for (MediaCodecInfo encoder : encoders) {
            if (!encoder.isEncoder() || (Build.VERSION.SDK_INT >= 29 && !encoder.isHardwareAccelerated())) continue;
            MediaCodec codec = null;
            try {
                MediaCodecInfo.CodecCapabilities capabilities = encoder.getCapabilitiesForType(MIME);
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

    private void drain(MediaCodec codec) {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        byte[] config = null;
        long clockOffset = SystemClock.elapsedRealtime() - System.nanoTime() / 1_000_000;
        while (!closed) {
            int index = codec.dequeueOutputBuffer(info, 10_000);
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                MediaFormat format = codec.getOutputFormat();
                ByteBuffer sps = format.getByteBuffer("csd-0");
                ByteBuffer pps = format.getByteBuffer("csd-1");
                if (sps != null) {
                    config = new byte[sps.remaining() + (pps == null ? 0 : pps.remaining())];
                    int length = sps.remaining();
                    sps.get(config, 0, length);
                    if (pps != null) pps.get(config, length, pps.remaining());
                }
            } else if (index >= 0) {
                try {
                    if (info.size == 0 || (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) continue;
                    ByteBuffer bytes = codec.getOutputBuffer(index);
                    if (bytes == null) continue;
                    boolean keyframe = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                    int prefix = keyframe && config != null ? config.length : 0;
                    byte[] frame = new byte[prefix + info.size];
                    if (prefix > 0) System.arraycopy(config, 0, frame, 0, prefix);
                    bytes.position(info.offset);
                    bytes.get(frame, prefix, info.size);
                    stream.add(frame, info.presentationTimeUs / 1000 + clockOffset, keyframe);
                } finally {
                    codec.releaseOutputBuffer(index, false);
                }
            }
        }
    }

    private void fail(Exception failure) {
        Log.w("NoutVideo", "Smooth recording unavailable", failure);
        stream.error = "Smooth recording is unavailable on this tablet. Choose Full resolution.";
        close();
    }

    @Override public void close() {
        closed = true;
        ui.removeCallbacks(tick);
    }
}
