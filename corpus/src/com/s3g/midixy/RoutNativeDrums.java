package com.s3g.midixy;

/** Block interface to TRKR's FULL engines. One pool belongs to each audio stream. */
final class RoutNativeDrums implements AutoCloseable {
    static { System.loadLibrary("rout_drums"); }

    private final long handle;

    RoutNativeDrums(int rate, int voices) {
        handle = create(rate, voices);
        if (handle == 0) throw new IllegalStateException("Could not allocate FULL drum voices");
    }

    void strike(int slot, RoutDrumPatch patch, int seed, float frequency) {
        patch.startFull(this, slot, seed, frequency);
    }

    void strike(int slot, int engine, int[] tone, int seed, float frequency) {
        strike(handle, slot, engine, tone, seed, frequency);
    }

    void render(int slot, float[] output, int frames) { render(handle, slot, output, frames); }

    void density(int slot, float[] input, float[] gains, int frames, int amount, boolean restart) {
        density(handle, slot, input, gains, frames, amount, restart);
    }

    @Override public void close() { destroy(handle); }

    private static native long create(int rate, int voices);
    private static native void destroy(long handle);
    private static native void strike(long handle, int slot, int engine, int[] tone, int seed, float frequency);
    private static native void render(long handle, int slot, float[] output, int frames);
    private static native void density(long handle, int slot, float[] input, float[] gains,
                                       int frames, int amount, boolean restart);
}
