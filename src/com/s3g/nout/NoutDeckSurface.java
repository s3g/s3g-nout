package com.s3g.nout;

import android.content.Context;
import android.graphics.Color;
import android.opengl.GLES30;
import android.opengl.GLSurfaceView;
import android.util.Log;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/** On-demand GPU layer for the waveform relief. The touch view draws the live heads above it. */
final class NoutDeckSurface extends GLSurfaceView {
    private static final int FIELDS = 8;
    private static final int TICKS = 24, RAIL_SEGMENTS = 96;
    private static final float TAU = (float) (2 * Math.PI);
    private static final String VERTEX =
            "#version 300 es\n"
            + "layout(location=0) in vec3 point;\n"
            + "layout(location=1) in vec4 color;\n"
            + "layout(location=2) in float ring;\n"
            + "uniform vec2 scale;\n"
            + "uniform vec3 camera;\n"
            + "uniform float selectedRing;\n"
            + "out lowp vec4 ink;\n"
            + "void main() {\n"
            + "  float d = point.y * camera.x - point.z * camera.y;\n"
            + "  float y = point.y * camera.y - point.z * camera.x;\n"
            + "  gl_Position = vec4(point.x * scale.x, -y * scale.y, -d, 1.0 - d / camera.z);\n"
            + "  float emphasis = ring >= 0.0 && ring != selectedRing ? 0.66 : 1.0;\n"
            + "  ink = vec4(color.rgb, color.a * emphasis);\n"
            + "}\n";
    private static final String FRAGMENT =
            "#version 300 es\n"
            + "in lowp vec4 ink;\n"
            + "out lowp vec4 pixel;\n"
            + "void main() { pixel = ink; }\n";

    private volatile boolean ready;
    private volatile float[][] peaks;
    private volatile int selectedRing;

    NoutDeckSurface(Context context, Runnable firstFrame) {
        super(context);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setEGLContextClientVersion(3);
        setRenderer(new Relief(firstFrame));
        setRenderMode(RENDERMODE_WHEN_DIRTY);
        setVisibility(GONE);
    }

    boolean ready() { return ready; }

    void select(int ring) {
        if (selectedRing == ring) return;
        selectedRing = ring;
        requestRender();
    }

    void show() {
        ready = false;
        setVisibility(VISIBLE);
        requestRender();
    }

    void setPeaks(float[][] data) {
        peaks = data;
        requestRender();
    }

    private static int shader(int type, String source) {
        int shader = GLES30.glCreateShader(type);
        GLES30.glShaderSource(shader, source);
        GLES30.glCompileShader(shader);
        int[] status = new int[1];
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0);
        if (status[0] != GLES30.GL_TRUE) {
            Log.e("NOUT-deck", GLES30.glGetShaderInfoLog(shader));
            GLES30.glDeleteShader(shader);
            return 0;
        }
        return shader;
    }

    private final class Relief implements Renderer {
        private final Runnable firstFrame;
        private int program, buffer, count, selectionSlot;
        private float[][] uploaded;

        Relief(Runnable firstFrame) {
            this.firstFrame = firstFrame;
        }

        @Override public void onSurfaceCreated(GL10 ignored, EGLConfig config) {
            ready = false;
            uploaded = null;
            int vertex = shader(GLES30.GL_VERTEX_SHADER, VERTEX);
            int fragment = shader(GLES30.GL_FRAGMENT_SHADER, FRAGMENT);
            program = 0;
            if (vertex != 0 && fragment != 0) {
                int candidate = GLES30.glCreateProgram();
                GLES30.glAttachShader(candidate, vertex);
                GLES30.glAttachShader(candidate, fragment);
                GLES30.glLinkProgram(candidate);
                int[] linked = new int[1];
                GLES30.glGetProgramiv(candidate, GLES30.GL_LINK_STATUS, linked, 0);
                if (linked[0] == GLES30.GL_TRUE) program = candidate;
                else {
                    Log.e("NOUT-deck", GLES30.glGetProgramInfoLog(candidate));
                    GLES30.glDeleteProgram(candidate);
                }
            }
            if (vertex != 0) GLES30.glDeleteShader(vertex);
            if (fragment != 0) GLES30.glDeleteShader(fragment);
            if (program == 0) return;
            int[] names = new int[1];
            GLES30.glGenBuffers(1, names, 0);
            buffer = names[0];
            GLES30.glUseProgram(program);
            int camera = GLES30.glGetUniformLocation(program, "camera");
            GLES30.glUniform3f(camera, NoutRingProjection.SIN, NoutRingProjection.COS, NoutRingProjection.DISTANCE);
            selectionSlot = GLES30.glGetUniformLocation(program, "selectedRing");
            GLES30.glClearColor(Color.red(NoutActivity.PANEL) / 255f, Color.green(NoutActivity.PANEL) / 255f,
                    Color.blue(NoutActivity.PANEL) / 255f, 1);
            GLES30.glEnable(GLES30.GL_BLEND);
            GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA);
        }

        @Override public void onSurfaceChanged(GL10 ignored, int width, int height) {
            GLES30.glViewport(0, 0, width, height);
            if (program != 0 && width > 0 && height > 0) {
                float side = Math.min(width, height);
                GLES30.glUniform2f(GLES30.glGetUniformLocation(program, "scale"), 2 * side / width, 2 * side / height);
            }
        }

        @Override public void onDrawFrame(GL10 ignored) {
            if (program == 0) return;
            float[][] next = peaks;
            if (next != null && next != uploaded) {
                FloatBuffer vertices = geometry(next);
                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffer);
                GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, vertices.remaining() * Float.BYTES,
                        vertices, GLES30.GL_STATIC_DRAW);
                count = vertices.remaining() / FIELDS;
                attribute(0, 3, 0);
                attribute(1, 4, 3);
                attribute(2, 1, 7);
                uploaded = next;
            }
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT);
            GLES30.glUniform1f(selectionSlot, selectedRing);
            GLES30.glDrawArrays(GLES30.GL_LINES, 0, count);
            if (!ready && count > 0) {
                ready = true;
                post(firstFrame);
            }
        }

        private void attribute(int attribute, int size, int offset) {
            GLES30.glVertexAttribPointer(attribute, size, GLES30.GL_FLOAT, false,
                    FIELDS * Float.BYTES, offset * Float.BYTES);
            GLES30.glEnableVertexAttribArray(attribute);
        }
    }

    private static FloatBuffer geometry(float[][] peaks) {
        int segments = TICKS + peaks.length * RAIL_SEGMENTS * 2;
        for (float[] wave : peaks) segments += wave.length * 2;
        FloatBuffer vertices = ByteBuffer.allocateDirect(segments * 2 * FIELDS * Float.BYTES)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        for (int tick = 0; tick < TICKS; tick++) {
            float angle = tick * TAU / TICKS;
            int ink = 0xff587174;
            vertex(vertices, angle, tick % 6 == 0 ? .44f : .457f, 0, ink, .8f, -1);
            vertex(vertices, angle, .471f, 0, ink, .8f, -1);
        }
        for (int ring = 0; ring < peaks.length; ring++) {
            float radius = NoutDeck.INNER + ring * NoutDeck.STEP;
            for (float rail : new float[]{radius - .022f, radius + .022f}) {
                for (int i = 0; i < RAIL_SEGMENTS; i++) {
                    vertex(vertices, i * TAU / RAIL_SEGMENTS, rail, 0, 0xff456166, .66f, -1);
                    vertex(vertices, (i + 1) * TAU / RAIL_SEGMENTS, rail, 0, 0xff456166, .66f, -1);
                }
            }
            float[] wave = peaks[ring];
            int ink = NoutDeck.COLORS[ring];
            for (int i = 0; i < wave.length; i++) {
                float angle = i * TAU / wave.length;
                float height = .007f + wave[i] * .107f;
                vertex(vertices, angle, radius, 0, ink, .08f, ring);
                vertex(vertices, angle, radius, height, ink, .29f, ring);
                vertex(vertices, angle, radius, height, ink, .94f, ring);
                vertex(vertices, (i + 1) * TAU / wave.length, radius,
                        .007f + wave[(i + 1) % wave.length] * .107f, ink, .94f, ring);
            }
        }
        vertices.flip();
        return vertices;
    }

    private static void vertex(FloatBuffer out, float angle, float radius, float height,
                               int ink, float alpha, int ring) {
        out.put((float) Math.sin(angle) * radius);
        out.put(-(float) Math.cos(angle) * radius);
        out.put(height);
        out.put(Color.red(ink) / 255f);
        out.put(Color.green(ink) / 255f);
        out.put(Color.blue(ink) / 255f);
        out.put(alpha);
        out.put(ring);
    }
}
