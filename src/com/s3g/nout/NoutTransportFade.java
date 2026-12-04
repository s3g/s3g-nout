package com.s3g.nout;

/** Short stereo envelope for transport changes. */
final class NoutTransportFade {
    private final float[] envelope = new float[NoutEngine.BLOCK];
    private int frames, position;
    private boolean transport;

    void prepare(int rate, boolean playing) {
        frames = Math.max(1, rate / 200);
        position = 0;
        transport = playing;
    }

    boolean transport(boolean playing) {
        if (position == 0) transport = playing;
        return transport;
    }

    boolean silent() { return position == 0; }
    int length() { return frames; }

    private int direction(boolean playing, boolean audition) {
        return transport == playing && (playing || audition) ? 1 : -1;
    }

    private boolean atTarget(int direction) { return position == (direction > 0 ? frames : 0); }

    float[] inputEnvelope(boolean playing, boolean audition) {
        int direction = direction(playing, audition);
        if (atTarget(direction)) return null;
        for (int frame = 0; frame < envelope.length; frame++) {
            position = Math.max(0, Math.min(frames, position + direction));
            envelope[frame] = gain(position, frames);
        }
        return envelope;
    }

    int process(short[] pcm, boolean playing, boolean audition, boolean nativeAudio) {
        int direction = direction(playing, audition);
        if (atTarget(direction)) return 0;
        if (!nativeAudio || !NoutNative.fadeTransport(pcm, position, direction, frames)) {
            apply(pcm, position, direction, frames);
        }
        position = Math.max(0, Math.min(frames, position + direction * (pcm.length / 2)));
        return direction;
    }

    static void apply(short[] pcm, int position, int direction, int frames) {
        for (int sample = 0; sample < pcm.length; sample += 2) {
            position = Math.max(0, Math.min(frames, position + direction));
            float scale = gain(position, frames);
            pcm[sample] = (short) Math.round(pcm[sample] * scale);
            pcm[sample + 1] = (short) Math.round(pcm[sample + 1] * scale);
        }
    }

    private static float gain(int position, int frames) {
        float t = position / (float) frames;
        return t * t * (3 - 2 * t);
    }
}
