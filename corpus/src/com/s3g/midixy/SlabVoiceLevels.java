package com.s3g.midixy;

import java.util.concurrent.atomic.AtomicIntegerArray;

/** Single audio writer, UI reader. Store the post-fader peak together with its cell. */
final class SlabVoiceLevels {
    private final AtomicIntegerArray slots = new AtomicIntegerArray(NoutCorpusVoices.PREVIEW);
    private final int[] cells = new int[NoutCorpusVoices.PREVIEW];
    private final float[] envelope = new float[NoutCorpusVoices.PREVIEW];

    private volatile long blockTime;

    void beginBlock() { blockTime = System.nanoTime(); }

    void publish(int slot, int cell, float peak, float release) {
        if (cell < 0) {
            if (envelope[slot] == 0) return;
            cell = cells[slot];
        }
        float level = cells[slot] == cell ? Math.max(peak, envelope[slot] * release) : peak;
        if (level < .0003f) level = 0;
        cells[slot] = cell;
        envelope[slot] = level;
        int value = level == 0 ? 0 : ((cell + 1) << 16) | Math.round(Math.min(1f, level) * 65535f);
        if (slots.get(slot) != value) slots.lazySet(slot, value);
    }

    void drive(int slot, int path, SlabDrift drift, RoutSynth synth) {
        if (System.nanoTime() - blockTime > 150_000_000L) return;
        int value = slots.get(slot), cell = (value >>> 16) - 1;
        if (value != 0 && synth.corpus.populated(cell)) {
            drift.drive(path, cell, (value & 65535) / 65535f, synth.geometry);
        }
    }
}
