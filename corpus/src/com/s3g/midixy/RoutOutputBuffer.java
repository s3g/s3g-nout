package com.s3g.midixy;

/** Starting queue sizes for the shared output stream, measured in hardware bursts. */
enum RoutOutputBuffer {
    STANDARD(0), STABILITY(1);

    private final int extraBursts;

    RoutOutputBuffer(int extraBursts) {
        this.extraBursts = extraBursts;
    }

    static RoutOutputBuffer fromPreference(String saved) {
        return STABILITY.name().equals(saved) ? STABILITY : STANDARD;
    }

    int requestedCapacity(int burst) {
        return (6 + extraBursts) * burst;
    }

    int startingFrames(int burst, int renderBlock, int minimumFrames, boolean fast, int capacity) {
        int standard = fast ? 2 * burst : Math.min(Math.max(renderBlock, minimumFrames), 5 * burst);
        return Math.min(capacity, standard + extraBursts * burst);
    }
}
