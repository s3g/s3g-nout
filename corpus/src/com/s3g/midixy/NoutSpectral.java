package com.s3g.midixy;

import java.nio.ByteBuffer;

import static com.s3g.midixy.NoutSamplePatch.*;

/** Spectral grain state owned by the audio worker. Analysis tables are immutable. */
final class NoutSpectral {
    static { System.loadLibrary("nout_material"); }

    private static final int FRAME_BYTES = frameBytes();
    private static final int STATE_BYTES = stateBytes();
    private static native int frameBytes();
    private static native int stateBytes();
    private static native void analyse(short[] pcm, int[] index, int count, ByteBuffer data, ByteBuffer residual, int[] landmarks);
    private static native void init(ByteBuffer state, int seed);
    private static native void render(ByteBuffer state, ByteBuffer data, ByteBuffer residual, float[] parameters, float[] output,
                                      int count, int rate, int fragment, int partner, int articulation,
                                      int engine, boolean reset);

    static ByteBuffer prepare(NoutCorpus corpus) {
        ByteBuffer frames = ByteBuffer.allocateDirect(corpus.count * FRAME_BYTES);
        analyse(corpus.pcm, corpus.index, corpus.count, frames, corpus.residual, corpus.landmarks);
        return frames;
    }

    private final ByteBuffer state = ByteBuffer.allocateDirect(STATE_BYTES);
    private final float[] settings = new float[19];
    final float[] output = new float[RoutPercussionMix.BLOCK * 2];
    private NoutCorpusVoices.Target previous;
    private int tail;
    private boolean running;

    NoutSpectral(int path) { init(state, path); }

    void silence() {
        running = false;
        previous = null;
        tail = 0;
    }

    boolean render(NoutCorpusVoices.Target target, int frames, int rate, int articulation) {
        boolean sounding = target != null && target.patch.engine.points();
        if (!sounding && tail == 0) {
            if (running) silence();
            return false;
        }
        NoutCorpusVoices.Target source = sounding ? target : previous;
        NoutCorpus corpus = source.corpus;
        NoutSamplePatch patch = source.patch;
        int fragment = corpus.neighbor(source.cell, 0);
        // The six point engines have consecutive wire IDs and eight dedicated controls each.
        int index = patch.engine.ordinal() - Engine.STIPPLE.ordinal();
        int base = SETS + 8 * index;
        int algorithm = 12 + index;
        settings[0] = patch.value(POSITION) * .01f;
        settings[1] = patch.ratio;
        settings[2] = sounding ? .34f + .46f * source.velocity / 127f : 0;
        settings[3] = patch.value(JOIN);
        settings[4] = source.gesture;
        for (int i = 0; i < 8; i++) settings[5 + i] = patch.value(base + i);
        settings[13] = patch.value(DENSITY);
        settings[14] = patch.value(SIZE);
        settings[15] = source.gesture < 0 ? 1f : source.edgeDepth;
        settings[16] = source.gesture < 0 ? 1f : source.pressure;
        settings[17] = patch.value(POINT_WINDOW);
        settings[18] = patch.value(GRAIN_OVERLAP);
        boolean reset = !running || previous.corpus != corpus || previous.patch.engine != patch.engine;
        render(state, corpus.frames, corpus.residual, settings, output, frames, rate, fragment, source.partnerFragment,
                articulation, algorithm, reset);
        previous = source;
        running = true;
        tail = sounding ? Math.max(1, Math.round(rate * patch.value(JOIN) * .002f))
                : Math.max(0, tail - frames);
        return true;
    }
}
