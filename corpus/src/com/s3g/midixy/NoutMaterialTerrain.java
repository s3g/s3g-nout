package com.s3g.midixy;

/** Smooth interpolation of the same material descriptors used to color the Field. */
final class NoutMaterialTerrain {
    static final int COLS = 25, ROWS = 19;
    final float[] levels = new float[COLS * ROWS];
    private final float[] sites = new float[RoutSynth.FIELD_CELLS];
    private RoutSynthGeometry geometry;
    private NoutCorpus corpus;
    private int revision, sort;

    void update(RoutSynth synth) {
        synth.geometry.updateSites(synth);
        RoutSynthGeometry next = synth.geometry;
        if (geometry == next && revision == next.revision && corpus == synth.corpus && sort == synth.materialSort) return;
        geometry = next;
        revision = next.revision;
        corpus = synth.corpus;
        sort = synth.materialSort;
        if (corpus == null) {
            java.util.Arrays.fill(levels, 0);
            return;
        }
        for (int i = 0; i < geometry.size; i++) {
            int cell = geometry.cells[i];
            sites[cell] = corpus.height(cell, sort);
        }
        float aspectSquared = synth.aspect * synth.aspect;
        float width = .12f / geometry.size;
        for (int row = 0; row < ROWS; row++) {
            float y = row / (float) (ROWS - 1);
            for (int col = 0; col < COLS; col++) {
                float x = col / (float) (COLS - 1);
                float weighted = 0, weights = 0;
                for (int i = 0; i < geometry.size; i++) {
                    int site = geometry.cells[i];
                    float dx = x - geometry.siteX[site], dy = y - geometry.siteY[site];
                    float d = width + dx * dx * aspectSquared + dy * dy;
                    float weight = 1 / (d * d * d);
                    weighted += weight * sites[site];
                    weights += weight;
                }
                levels[row * COLS + col] = weighted / weights;
            }
        }
    }

    float height(float x, float y) {
        float px = Math.max(0, Math.min(1, x)) * (COLS - 1), py = Math.max(0, Math.min(1, y)) * (ROWS - 1);
        int col = Math.min(COLS - 2, (int) px), row = Math.min(ROWS - 2, (int) py);
        int p = row * COLS + col;
        float a = levels[p] + (px - col) * (levels[p + 1] - levels[p]);
        float b = levels[p + COLS] + (px - col) * (levels[p + COLS + 1] - levels[p + COLS]);
        return a + (py - row) * (b - a);
    }

    static int tint(float level, boolean spectral) {
        if (spectral) return 0xff000000 | Math.round(39 + 88 * level) << 16
                | Math.round(33 + 56 * level) << 8 | Math.round(61 + 89 * level);
        return 0xff000000 | Math.round(27 + 104 * level) << 16
                | Math.round(48 + 78 * level) << 8 | Math.round(52 + 15 * level);
    }
}
