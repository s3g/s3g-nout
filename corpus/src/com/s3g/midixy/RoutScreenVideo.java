package com.s3g.midixy;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.opengl.GLUtils;
import android.opengl.Matrix;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.PixelCopy;
import android.view.Surface;
import android.view.Window;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/** Captures ROUT's own windows into an H.264 encoder surface. */
final class RoutScreenVideo implements AutoCloseable {
    private static final int SQUARE = 1080;

    static final class Source {
        final Window upper, lower;
        final Rect upperBounds, lowerBounds;
        final RoutCaptureControls.State controls;
        final int width, height, upperWidth, upperHeight, lowerWidth, lowerHeight, railWidth;

        Source(Window upper, Rect upperBounds, Window lower, Rect lowerBounds, RoutCaptureControls.State controls) {
            this.upper = upper;
            this.upperBounds = upperBounds;
            this.lower = lower;
            this.lowerBounds = lowerBounds;
            this.controls = controls;
            int uw = upperBounds.width(), uh = upperBounds.height();
            if (lower == null) {
                double scale = Math.min(1, Math.min(1920. / uw, 1080. / uh));
                width = upperWidth = even(uw * scale);
                height = upperHeight = even(uh * scale);
                lowerWidth = lowerHeight = railWidth = 0;
            } else {
                width = height = SQUARE;
                int lw = lowerBounds.width(), lh = lowerBounds.height();
                double physical = (3.92 / 6.) * Math.hypot(uw, uh) / Math.hypot(lw, lh);
                double scale = SQUARE / Math.max(Math.max(uw, lw * physical), uh + lh * physical);
                upperWidth = even(uw * scale);
                lowerWidth = even(lw * physical * scale);
                lowerHeight = even(lh * physical * scale);
                upperHeight = Math.min(SQUARE - lowerHeight, even(uh * scale));
                railWidth = (SQUARE - lowerWidth) / 2;
            }
        }

        private static int even(double pixels) { return Math.max(2, (int) Math.round(pixels) & ~1); }
    }

    private static final int EGL_RECORDABLE_ANDROID = 0x3142;
    private static final int COPY_IDLE = -2, COPY_PENDING = -1;
    private static final long FRAME_US = 1_000_000 / RoutVideo.FPS, TIMEOUT_US = 1_500_000;
    private static final String VERTEX =
            "attribute vec2 position; attribute vec2 uv; uniform mat4 transform; varying vec2 tex;"
            + "void main(){gl_Position=vec4(position,0.0,1.0);tex=(transform*vec4(uv,0.0,1.0)).xy;}";
    private static final String FRAGMENT =
            "precision mediump float; varying vec2 tex; uniform sampler2D image;"
            + "void main(){gl_FragColor=texture2D(image,tex);}";

    private final Source source;
    private final float[] bitmapMatrix = new float[16], leftRail = new float[16], rightRail = new float[16];
    private final FloatBuffer quad = ByteBuffer.allocateDirect(16 * Float.BYTES)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();
    private EGLDisplay display = EGL14.EGL_NO_DISPLAY;
    private EGLContext context = EGL14.EGL_NO_CONTEXT;
    private EGLSurface windowSurface = EGL14.EGL_NO_SURFACE;
    private HandlerThread copyThread;
    private Handler copyHandler;
    private QuadProgram program;
    private Feed upper, lower;
    private RoutCaptureControls rails;
    private int railTexture;
    private volatile boolean closed;
    private long nextFrameUs, epoch, frame;

    RoutScreenVideo(Source source, Surface output) throws IOException {
        this.source = source;
        try {
            createEgl(output);
            quad.put(new float[]{-1, -1, 0, 0, 1, -1, 1, 0, -1, 1, 0, 1, 1, 1, 1, 1});
            Matrix.setIdentityM(bitmapMatrix, 0);
            bitmapMatrix[5] = -1;
            bitmapMatrix[13] = 1;
            System.arraycopy(bitmapMatrix, 0, leftRail, 0, bitmapMatrix.length);
            System.arraycopy(bitmapMatrix, 0, rightRail, 0, bitmapMatrix.length);
            leftRail[0] = rightRail[0] = .5f;
            rightRail[12] = .5f;
            program = new QuadProgram();
            upper = new Feed(source.upper, source.upperBounds, source.upperWidth, source.upperHeight);
            if (source.lower != null) {
                lower = new Feed(source.lower, source.lowerBounds, source.lowerWidth, source.lowerHeight);
                if (source.railWidth == 0) throw new IOException("No room for controller graphics.");
                rails = new RoutCaptureControls(source.controls, source.railWidth, source.lowerHeight);
                railTexture = createTexture(GLES20.GL_TEXTURE_2D);
                rails.update();
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, rails.bitmap, 0);
            }
            copyThread = new HandlerThread("SLAB screen copy");
            copyThread.start();
            copyHandler = new Handler(copyThread.getLooper());
        } catch (IOException | RuntimeException failure) {
            close();
            throw failure;
        }
    }

    boolean screenLost(long now) {
        return upper.lost(now) || (lower != null && lower.lost(now));
    }

    void drawIfDue(long now) throws IOException {
        if (now < nextFrameUs) return;
        nextFrameUs = now + FRAME_US;
        upper.update(now);
        if (lower != null) lower.update(now);
        if (upper.lastCopy == 0 || lower != null && lower.lastCopy == 0) return;

        if (epoch == 0) epoch = now;
        frame = Math.max(frame, (now - epoch) * RoutVideo.FPS / 1_000_000);
        long presentationNs = epoch * 1000 + frame * 1_000_000_000 / RoutVideo.FPS;
        nextFrameUs = epoch + (++frame * 1_000_000 + RoutVideo.FPS - 1) / RoutVideo.FPS;
        int background = PanelStyle.BACK;
        GLES20.glClearColor(((background >> 16) & 255) / 255f, ((background >> 8) & 255) / 255f,
                (background & 255) / 255f, 1);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        GLES20.glViewport((source.width - source.upperWidth) / 2, source.lowerHeight,
                source.upperWidth, source.upperHeight);
        program.draw(quad, upper.texture, bitmapMatrix);
        if (lower != null) {
            if (rails.update()) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, railTexture);
                GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, rails.bitmap);
            }
            GLES20.glViewport(source.railWidth, 0, source.lowerWidth, source.lowerHeight);
            program.draw(quad, lower.texture, bitmapMatrix);
            GLES20.glViewport(0, 0, source.railWidth, source.lowerHeight);
            program.draw(quad, railTexture, leftRail);
            GLES20.glViewport(source.width - source.railWidth, 0, source.railWidth, source.lowerHeight);
            program.draw(quad, railTexture, rightRail);
        }
        if (!EGLExt.eglPresentationTimeANDROID(display, windowSurface, presentationNs)
                || !EGL14.eglSwapBuffers(display, windowSurface)) {
            throw new IOException("The encoder surface stopped accepting frames.");
        }
    }

    private final class Feed {
        final Window window;
        final Rect bounds;
        final Bitmap image;
        final int texture;
        volatile int result = COPY_IDLE;
        long firstRequest, lastCopy;

        Feed(Window window, Rect bounds, int width, int height) {
            this.window = window;
            this.bounds = bounds;
            image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            texture = createTexture(GLES20.GL_TEXTURE_2D);
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, image, 0);
        }

        void update(long now) {
            if (firstRequest == 0) firstRequest = now;
            int state = result;
            if (state == COPY_PENDING) return;
            if (state == PixelCopy.SUCCESS) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
                GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, image);
                lastCopy = now;
            }
            result = COPY_PENDING;
            copyHandler.post(() -> {
                if (closed) return;
                try {
                    PixelCopy.request(window, bounds, image, code -> result = code, copyHandler);
                } catch (IllegalArgumentException unavailable) {
                    result = PixelCopy.ERROR_SOURCE_INVALID;
                }
            });
        }

        boolean lost(long now) {
            long seen = lastCopy == 0 ? firstRequest : lastCopy;
            return seen != 0 && now - seen > TIMEOUT_US;
        }
    }

    private void createEgl(Surface output) throws IOException {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] version = new int[2];
        if (display == EGL14.EGL_NO_DISPLAY || !EGL14.eglInitialize(display, version, 0, version, 1)) {
            throw new IOException("Could not initialize screen video graphics.");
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
            throw new IOException("Could not open the screen encoder surface.");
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
        final int program, position, uv, transform;

        QuadProgram() throws IOException {
            int vertex = shader(GLES20.GL_VERTEX_SHADER, VERTEX);
            int fragment = shader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT);
            program = GLES20.glCreateProgram();
            GLES20.glAttachShader(program, vertex);
            GLES20.glAttachShader(program, fragment);
            GLES20.glLinkProgram(program);
            GLES20.glDeleteShader(vertex);
            GLES20.glDeleteShader(fragment);
            int[] linked = new int[1];
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0);
            if (linked[0] == 0) throw new IOException("Could not link the screen video shader.");
            position = GLES20.glGetAttribLocation(program, "position");
            uv = GLES20.glGetAttribLocation(program, "uv");
            transform = GLES20.glGetUniformLocation(program, "transform");
        }

        void draw(FloatBuffer quad, int texture, float[] matrix) {
            GLES20.glUseProgram(program);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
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
            if (compiled[0] == 0) throw new IOException("Could not compile the screen video shader.");
            return shader;
        }
    }
}
