package com.s3g.nout;

import android.graphics.Bitmap;
import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLUtils;
import android.opengl.Matrix;
import android.os.Binder;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.PixelCopy;
import android.view.Surface;
import android.view.Window;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.concurrent.atomic.AtomicBoolean;

/** Composites the projected upper display, lower presentation, and controller into one video. */
final class NoutDualScreenVideo implements AutoCloseable {
    private static final int CAPTURE_SIZE = 1080;

    static final class Source extends Binder {
        final Window lowerWindow;
        final NoutThorCaptureControls.State controls;
        final int width = CAPTURE_SIZE, height = CAPTURE_SIZE;
        final int upperWidth, upperHeight, lowerWidth, lowerHeight, railWidth;

        Source(Window lowerWindow, int upperWidth, int upperHeight, int lowerWidth, int lowerHeight,
               NoutThorCaptureControls.State controls) {
            this.lowerWindow = lowerWindow;
            this.controls = controls;
            // Match the physical proportions of the 6-inch and 3.92-inch Thor panels.
            double lowerScale = (3.92 / 6) * Math.hypot(upperWidth, upperHeight) / Math.hypot(lowerWidth, lowerHeight);
            double lowerPhysicalWidth = lowerWidth * lowerScale, lowerPhysicalHeight = lowerHeight * lowerScale;
            double wide = Math.max(upperWidth, lowerPhysicalWidth);
            double tall = upperHeight + lowerPhysicalHeight;
            double scale = CAPTURE_SIZE / Math.max(wide, tall);
            this.upperWidth = Math.max(2, (int) Math.round(upperWidth * scale) & ~1);
            this.lowerWidth = Math.max(2, Math.min(width - 2, (int) Math.round(lowerPhysicalWidth * scale) & ~1));
            this.lowerHeight = Math.max(2, Math.min(height - 2, (int) Math.round(lowerPhysicalHeight * scale)));
            this.upperHeight = Math.max(2, Math.min(height - this.lowerHeight, (int) Math.round(upperHeight * scale)));
            railWidth = (width - this.lowerWidth) / 2;
        }
    }

    private static final int EGL_RECORDABLE_ANDROID = 0x3142;
    private static final int COPY_IDLE = -2, COPY_PENDING = -1;
    private static final long FRAME_US = 1_000_000 / NoutTake.VIDEO_FPS;
    private static final long LOWER_TIMEOUT_US = 1_500_000;
    private static final String VERTEX =
            "attribute vec2 position; attribute vec2 uv; uniform mat4 transform; varying vec2 tex;"
            + "void main(){gl_Position=vec4(position,0.0,1.0);tex=(transform*vec4(uv,0.0,1.0)).xy;}";
    private static final String FRAGMENT =
            "precision mediump float; varying vec2 tex; uniform %s image;"
            + "void main(){gl_FragColor=texture2D(image,tex);}";

    private final Source source;
    private final float[] upperMatrix = new float[16], lowerMatrix = new float[16];
    private final float[] leftRailMatrix = new float[16], rightRailMatrix = new float[16];
    private final FloatBuffer quad = ByteBuffer.allocateDirect(16 * Float.BYTES)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final AtomicBoolean upperAvailable = new AtomicBoolean();
    private EGLDisplay display = EGL14.EGL_NO_DISPLAY;
    private EGLContext context = EGL14.EGL_NO_CONTEXT;
    private EGLSurface windowSurface = EGL14.EGL_NO_SURFACE;
    private SurfaceTexture upperTexture;
    private Surface upperSurface;
    private Bitmap lowerBitmap;
    private HandlerThread copyThread;
    private Handler copyHandler;
    private QuadProgram upperProgram, lowerProgram;
    private int upperImage, lowerImage, controlsImage;
    private NoutThorCaptureControls controller;
    private volatile int lowerResult = COPY_IDLE;
    private volatile boolean closed;
    private boolean upperReady, lowerReady;
    private long nextFrameUs, lastLowerUs, frameEpochUs, frameIndex;

    NoutDualScreenVideo(Source source, Surface output) throws IOException {
        this.source = source;
        try {
            createEgl(output);
            quad.put(new float[] {-1, -1, 0, 0, 1, -1, 1, 0, -1, 1, 0, 1, 1, 1, 1, 1});
            Matrix.setIdentityM(lowerMatrix, 0);
            lowerMatrix[5] = -1;
            lowerMatrix[13] = 1;
            System.arraycopy(lowerMatrix, 0, leftRailMatrix, 0, lowerMatrix.length);
            System.arraycopy(lowerMatrix, 0, rightRailMatrix, 0, lowerMatrix.length);
            leftRailMatrix[0] = rightRailMatrix[0] = .5f;
            rightRailMatrix[12] = .5f;
            upperProgram = new QuadProgram(true);
            lowerProgram = new QuadProgram(false);
            upperImage = createTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES);
            upperTexture = new SurfaceTexture(upperImage);
            upperTexture.setDefaultBufferSize(source.upperWidth, source.upperHeight);
            upperSurface = new Surface(upperTexture);

            lowerImage = createTexture(GLES20.GL_TEXTURE_2D);
            lowerBitmap = Bitmap.createBitmap(source.lowerWidth, source.lowerHeight, Bitmap.Config.ARGB_8888);
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, lowerBitmap, 0);
            controller = new NoutThorCaptureControls(source.controls, source.railWidth, source.lowerHeight);
            controlsImage = createTexture(GLES20.GL_TEXTURE_2D);
            controller.update();
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, controller.bitmap, 0);
            // Android 13 may wait for the source buffer inside PixelCopy.request.
            copyThread = new HandlerThread("NOUT lower screen copy");
            copyThread.start();
            copyHandler = new Handler(copyThread.getLooper());
            upperTexture.setOnFrameAvailableListener(ignored -> upperAvailable.set(true), copyHandler);
        } catch (IOException | RuntimeException failure) {
            close();
            throw failure;
        }
    }

    Surface upperSurface() { return upperSurface; }

    boolean lowerScreenLost(long now) {
        return lowerReady && now - lastLowerUs > LOWER_TIMEOUT_US;
    }

    void drawIfDue(long now) throws IOException {
        if (now < nextFrameUs) return;
        nextFrameUs = now + FRAME_US;
        if (upperAvailable.getAndSet(false)) {
            upperTexture.updateTexImage();
            upperTexture.getTransformMatrix(upperMatrix);
            upperReady = true;
        }
        int result = lowerResult;
        if (result != COPY_PENDING) {
            if (result == PixelCopy.SUCCESS) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lowerImage);
                GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, lowerBitmap);
                lastLowerUs = now;
                lowerReady = true;
            }
            lowerResult = COPY_PENDING;
            copyHandler.post(() -> {
                if (closed) return;
                try {
                    PixelCopy.request(source.lowerWindow, lowerBitmap, status -> lowerResult = status, copyHandler);
                } catch (IllegalArgumentException unavailable) {
                    lowerResult = PixelCopy.ERROR_SOURCE_INVALID;
                }
            });
        }
        if (!upperReady || !lowerReady) return;
        if (frameEpochUs == 0) frameEpochUs = now;
        long due = (now - frameEpochUs) * NoutTake.VIDEO_FPS / 1_000_000;
        // Keep the frame grid on the audio clock and skip old slots if rendering falls behind.
        frameIndex = Math.max(frameIndex, due - 1);
        long presentationNs = frameEpochUs * 1_000 + frameIndex * 1_000_000_000 / NoutTake.VIDEO_FPS;
        nextFrameUs = frameEpochUs + (++frameIndex * 1_000_000 + NoutTake.VIDEO_FPS - 1) / NoutTake.VIDEO_FPS;
        if (controller.update()) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, controlsImage);
            GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, controller.bitmap);
        }
        int background = NoutActivity.PANEL;
        GLES20.glClearColor(((background >> 16) & 255) / 255f,
                ((background >> 8) & 255) / 255f, (background & 255) / 255f, 1);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        GLES20.glViewport((source.width - source.upperWidth) / 2, source.lowerHeight,
                source.upperWidth, source.upperHeight);
        upperProgram.draw(quad, upperImage, upperMatrix);
        GLES20.glViewport(source.railWidth, 0, source.lowerWidth, source.lowerHeight);
        lowerProgram.draw(quad, lowerImage, lowerMatrix);
        GLES20.glViewport(0, 0, source.railWidth, source.lowerHeight);
        lowerProgram.draw(quad, controlsImage, leftRailMatrix);
        GLES20.glViewport(source.width - source.railWidth, 0, source.railWidth, source.lowerHeight);
        lowerProgram.draw(quad, controlsImage, rightRailMatrix);
        if (!EGLExt.eglPresentationTimeANDROID(display, windowSurface, presentationNs)
                || !EGL14.eglSwapBuffers(display, windowSurface)) {
            throw new IOException("The two-screen encoder surface stopped accepting frames.");
        }
    }

    private void createEgl(Surface output) throws IOException {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] version = new int[2];
        if (display == EGL14.EGL_NO_DISPLAY || !EGL14.eglInitialize(display, version, 0, version, 1)) {
            throw new IOException("Could not initialize two-screen video graphics.");
        }
        int[] attributes = {EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE};
        EGLConfig[] configs = new EGLConfig[1];
        int[] count = new int[1];
        if (!EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) || count[0] == 0) {
            throw new IOException("No recordable graphics configuration.");
        }
        context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
                new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
        windowSurface = EGL14.eglCreateWindowSurface(display, configs[0], output, new int[]{EGL14.EGL_NONE}, 0);
        if (context == EGL14.EGL_NO_CONTEXT || windowSurface == EGL14.EGL_NO_SURFACE
                || !EGL14.eglMakeCurrent(display, windowSurface, windowSurface, context)) {
            throw new IOException("Could not open the two-screen encoder surface.");
        }
    }

    private static int createTexture(int target) {
        int[] id = new int[1];
        GLES20.glGenTextures(1, id, 0);
        GLES20.glBindTexture(target, id[0]);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        return id[0];
    }

    @Override public void close() {
        closed = true;
        if (upperSurface != null) upperSurface.release();
        if (upperTexture != null) upperTexture.release();
        if (copyThread != null) copyThread.quitSafely();
        if (display != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            if (windowSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, windowSurface);
            if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context);
            EGL14.eglReleaseThread();
            EGL14.eglTerminate(display);
        }
    }

    private static final class QuadProgram {
        final int program, position, uv, transform, target;

        QuadProgram(boolean external) throws IOException {
            target = external ? GLES11Ext.GL_TEXTURE_EXTERNAL_OES : GLES20.GL_TEXTURE_2D;
            int vertex = shader(GLES20.GL_VERTEX_SHADER, VERTEX);
            String prefix = external ? "#extension GL_OES_EGL_image_external : require\n" : "";
            int fragment = shader(GLES20.GL_FRAGMENT_SHADER, prefix
                    + String.format(java.util.Locale.ROOT, FRAGMENT, external ? "samplerExternalOES" : "sampler2D"));
            program = GLES20.glCreateProgram();
            GLES20.glAttachShader(program, vertex);
            GLES20.glAttachShader(program, fragment);
            GLES20.glLinkProgram(program);
            GLES20.glDeleteShader(vertex);
            GLES20.glDeleteShader(fragment);
            int[] linked = new int[1];
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0);
            if (linked[0] == 0) throw new IOException("Could not link the two-screen video shader.");
            position = GLES20.glGetAttribLocation(program, "position");
            uv = GLES20.glGetAttribLocation(program, "uv");
            transform = GLES20.glGetUniformLocation(program, "transform");
        }

        void draw(FloatBuffer quad, int texture, float[] matrix) {
            GLES20.glUseProgram(program);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(target, texture);
            GLES20.glUniformMatrix4fv(transform, 1, false, matrix, 0);
            quad.position(0);
            GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 16, quad);
            quad.position(2);
            GLES20.glVertexAttribPointer(uv, 2, GLES20.GL_FLOAT, false, 16, quad);
            GLES20.glEnableVertexAttribArray(position);
            GLES20.glEnableVertexAttribArray(uv);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            GLES20.glDisableVertexAttribArray(position);
            GLES20.glDisableVertexAttribArray(uv);
        }

        private static int shader(int type, String source) throws IOException {
            int shader = GLES20.glCreateShader(type);
            GLES20.glShaderSource(shader, source);
            GLES20.glCompileShader(shader);
            int[] compiled = new int[1];
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0);
            if (compiled[0] == 0) throw new IOException("Could not compile the two-screen video shader.");
            return shader;
        }
    }
}
