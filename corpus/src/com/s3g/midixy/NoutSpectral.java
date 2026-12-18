package com.s3g.midixy;

import java.nio.ByteBuffer;

import static com.s3g.midixy.NoutSamplePatch.*;

/** Native phase-vocoder state owned by the audio worker. Analysis tables are immutable. */
final class NoutSpectral {
    static { System.loadLibrary("nout_material"); }

    private static final int FRAME_BYTES = frameBytes();
    private static final int STATE_BYTES = stateBytes();
    private static native int frameBytes();
    private static native int stateBytes();
    private static native void analyse(short[] pcm, int[] index, int count, ByteBuffer data, int[] landmarks, short[] freezes);
    private static native void init(ByteBuffer state);
    private static native void render(ByteBuffer state, ByteBuffer data, float[] parameters, float[] output,
                                      int count, int rate, int fragment, int partner, int articulation,
                                      int engine, int mode, boolean reset);

    static ByteBuffer prepare(NoutCorpus corpus) {
        ByteBuffer frames = ByteBuffer.allocateDirect(corpus.count * FRAME_BYTES);
        analyse(corpus.pcm, corpus.index, corpus.count, frames, corpus.landmarks, corpus.freezes);
        return frames;
    }

    private final ByteBuffer state = ByteBuffer.allocateDirect(STATE_BYTES);
    private final float[] settings = new float[17];
    final float[] output = new float[RoutPercussionMix.BLOCK * 2];
    private NoutCorpusVoices.Target previous;
    private int tail;
    private boolean running, active;

    NoutSpectral() { init(state); }

    void silence() {
        running = active = false;
        previous = null;
        tail = 0;
    }

    boolean render(NoutCorpusVoices.Target target, int frames, int rate, int articulation) {
        boolean sounding = target != null && target.patch.engine.resynthesis();
        if (!sounding && tail == 0) {
            running = active = false;
            previous = null;
            return false;
        }
        NoutCorpusVoices.Target source = sounding ? target : previous;
        NoutCorpus corpus = source.corpus;
        NoutSamplePatch patch = source.patch;
        boolean prism = patch.engine == Engine.PRISM;
        int fragment = corpus.neighbor(source.cell, 0);
        int partner = source.partnerFragment;
        settings[0] = patch.value(POSITION) * .01f;
        settings[1] = patch.value(FIELD) * .01f;
        settings[2] = patch.value(SCAN_RATE) * .01f;
        settings[3] = patch.ratio;
        settings[4] = patch.value(BLUR);
        settings[5] = patch.value(DECAY);
        settings[6] = prism ? patch.value(TILT) * .01f : 0;
        settings[7] = patch.value(SMEAR) * .01f;
        settings[8] = patch.value(AMPLITUDE) * .01f * (patch.edgeAmplitude() ? source.edgeDepth : 1);
        settings[9] = patch.value(FREQUENCY) * .01f;
        settings[10] = patch.value(OFFSET) * .01f;
        settings[11] = sounding ? .34f + .46f * source.velocity / 127f : 0;
        settings[12] = patch.value(JOIN);
        settings[13] = corpus.length(fragment);
        boolean reset = !running || corpus != previous.corpus;
        boolean crossing = sounding && active && !reset && previous.cell != source.cell
                && previous.patch.engine == patch.engine;
        settings[15]=patch.values[PARTIAL_COUNT];
        settings[16]=patch.value(MATCH);
        settings[14] = crossing ? patch.value(CELL_FADE) : -1;
        render(state, corpus.frames, settings, output, frames, rate, fragment, partner, articulation,
                patch.engine==Engine.PARTIAL_TRAILS ? 3 : prism ? 1 : 2, patch.values[prism ? PRISM_MODE : MORPH_MODE], reset);
        previous = source;
        running = true;
        active = sounding;
        tail = sounding ? Math.max(1, Math.round(rate * patch.value(JOIN) * .002f))
                : Math.max(0, tail - frames);
        return true;
    }
}
