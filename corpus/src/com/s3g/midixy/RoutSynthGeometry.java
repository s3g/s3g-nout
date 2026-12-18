package com.s3g.midixy;

import java.util.Arrays;

/** One weighted Voronoi field for pitch and rest cells. */
final class RoutSynthGeometry {
    private static final int VERTICES = RoutSynth.FIELD_CELLS + 4;
    private static final float[] EDGE_REST_X = {.055f, .085f, .942f, .902f};
    private static final float[] EDGE_REST_Y = {.102f, .828f, .238f, .945f};

    final int[] cells = new int[RoutSynth.FIELD_CELLS], count = new int[RoutSynth.FIELD_CELLS];
    final float[] siteX = new float[RoutSynth.FIELD_CELLS], siteY = new float[RoutSynth.FIELD_CELLS];
    final float[][] x = new float[RoutSynth.FIELD_CELLS][VERTICES];
    final float[][] y = new float[RoutSynth.FIELD_CELLS][VERTICES];
    private final float[] clipX = new float[VERTICES], clipY = new float[VERTICES];
    private final float[] power = new float[RoutSynth.FIELD_CELLS];
    private int scale = -1, octaves, sourceRevision;
    private NoutCorpus corpus;
    private float aspect, aspectSquared;
    final float[] spacing = new float[RoutSynth.FIELD_CELLS];
    final int[] neighbor = new int[RoutSynth.FIELD_CELLS];
    private final float[] homeX = new float[RoutSynth.FIELD_CELLS], homeY = new float[RoutSynth.FIELD_CELLS];
    private int driftRevision = -1, polygonRevision = -1;
    int size, revision;

    boolean contains(int cell) { return cell >= 0 && cell < count.length && count[cell] > 0; }

    void update(RoutSynth synth) {
        updateSites(synth);
        if (polygonRevision == revision) return;
        for (int i = 0; i < size; i++) buildCell(cells[i]);
        polygonRevision = revision;
    }

    void updateSites(RoutSynth synth) {
        boolean authored = scale != synth.scale || octaves != synth.octaves
                || sourceRevision != synth.geometryRevision || aspect != synth.aspect || corpus != synth.corpus;
        if (!authored && driftRevision == synth.drift.revision) return;
        if (authored) buildHome(synth);
        for (int i = 0; i < size; i++) {
            int c = cells[i];
            power[c] = .004f * synth.cellSize[c] * spacing[c] * spacing[c];
            siteX[c] = Math.max(0f, Math.min(1f, homeX[c] + synth.drift.x[c] * spacing[c] / aspect));
            siteY[c] = Math.max(0f, Math.min(1f, homeY[c] + synth.drift.y[c] * spacing[c]));
        }
        if (synth.drift.moving || synth.drift.frozen) separateSites(synth);
        driftRevision = synth.drift.revision;
        revision++;
    }

    // Keep the power diagram playable even when adjacent plates drift toward each other.
    private void separateSites(RoutSynth synth) {
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < size; i++) {
                int a = cells[i];
                for (int j = i + 1; j < size; j++) {
                    int b = cells[j];
                    float dx = (siteX[b] - siteX[a]) * aspect, dy = siteY[b] - siteY[a];
                    float min = .30f * Math.min(spacing[a], spacing[b]);
                    float length2 = dx * dx + dy * dy;
                    if (length2 >= min * min) continue;
                    float length = (float)Math.sqrt(length2);
                    if (length < .00001f) { dx = homeX[b] >= homeX[a] ? 1f : -1f; dy = 0; }
                    else { dx /= length; dy /= length; }
                    float push = .5f * (min - length);
                    siteX[a] = clampSite(siteX[a] - dx * push / aspect);
                    siteY[a] = clampSite(siteY[a] - dy * push);
                    siteX[b] = clampSite(siteX[b] + dx * push / aspect);
                    siteY[b] = clampSite(siteY[b] + dy * push);
                }
            }
        }
        for (int i = 0; i < size; i++) {
            int a = cells[i];
            if (synth.cellSize[a] == 0) continue;
            float nearest = spacing[a] * spacing[a];
            for (int j = 0; j < size; j++) if (j != i)
                nearest = Math.min(nearest, distance(a, siteX[cells[j]], siteY[cells[j]]));
            power[a] = .004f * synth.cellSize[a] * nearest;
        }
    }

    private void buildHome(RoutSynth synth) {
        scale = synth.scale;
        octaves = synth.octaves;
        sourceRevision = synth.geometryRevision;
        corpus = synth.corpus;
        aspect = synth.aspect;
        aspectSquared = aspect * aspect;
        size = 0;
        Arrays.fill(spacing, 0);
        Arrays.fill(neighbor, -1);
        Arrays.fill(count, 0);

        int rows = synth.rows();
        int regions = synth.regionCount();
        for (int row = 0; row < rows; row++) {
            int first = row * regions / rows;
            int width = (row + 1) * regions / rows - first;
            for (int col = 0; col < width; col++) {
                int cell = first + col;
                float x = (col + .5f + .15f * (float) Math.sin(row * 1.9 + col * 1.3)) / width;
                float y = 1 - (row + .5f + .17f * (float) Math.cos(col * 1.7 + row)) / rows;
                addSite(cell, x, y);
            }
        }
        if (corpus == null || corpus.fixedEdgeRests) {
            for (int i = 0; i < EDGE_REST_X.length; i++) {
                addSite(RoutSynth.FIRST_REST + i, EDGE_REST_X[i], EDGE_REST_Y[i]);
            }
        }

        for (int i = 0; i < size; i++) {
            int cell = cells[i];
            float nx = synth.cellX[cell], ny = synth.cellY[cell];
            if (nx >= 0 && ny >= 0 && clearSite(cell, nx, ny, rows)) {
                siteX[cell] = nx;
                siteY[cell] = ny;
            }
        }
        for (int i = 0; i < size; i++) {
            int cell = cells[i];
            float nearest = Float.POSITIVE_INFINITY;
            for (int j = 0; j < size; j++) {
                int other = cells[j];
                if (other == cell) continue;
                float d = distance(cell, siteX[other], siteY[other]);
                if (d < nearest) { nearest = d; neighbor[cell] = other; }
            }
            // Bound weights by neighbor spacing so even a shrunken cell keeps its site.
            if (neighbor[cell] < 0) nearest = .25f;
            spacing[cell] = (float)Math.sqrt(nearest);
            power[cell] = .004f * synth.cellSize[cell] * nearest;
            homeX[cell] = siteX[cell];
            homeY[cell] = siteY[cell];
        }
    }

    private void addSite(int cell, float sx, float sy) {
        cells[size++] = cell;
        siteX[cell] = sx;
        siteY[cell] = sy;
    }

    private void buildCell(int cell) {
        float[] px = x[cell], py = y[cell];
        px[0] = px[3] = py[0] = py[1] = 0;
        px[1] = px[2] = py[2] = py[3] = 1;
        int length = 4;
        for (int i = 0; i < size && length > 0; i++) {
            int other = cells[i];
            if (other == cell) continue;
            float ux = (siteX[other] - siteX[cell]) * aspectSquared;
            float uy = siteY[other] - siteY[cell];
            float cx = (siteX[other] + siteX[cell]) * .5f;
            float cy = (siteY[other] + siteY[cell]) * .5f;
            float offset = (power[cell] - power[other]) * .5f;
            length = RoutVoronoi.clip(px, py, length, ux, uy, cx, cy, offset, clipX, clipY);
        }
        count[cell] = length;
    }

    int cellAt(float px, float py) {
        if (px < 0 || px > 1 || py < 0 || py > 1) return RoutSynth.REST;
        int closest = RoutSynth.REST;
        float best = Float.POSITIVE_INFINITY;
        for (int i = 0; i < size; i++) {
            int cell = cells[i];
            float score = distance(cell, px, py) - power[cell];
            if (score < best) {
                closest = cell;
                best = score;
            }
        }
        return closest;
    }

    // Amount increases from zero inside the plate to one half on its weighted bisector.
    // The closest competing site wins, including rests. Never blend across a rest plate.
    static int crossingCell(int crossing) { return (crossing >>> 10) - 1; }
    static float crossingShare(int crossing) { return (crossing & 1023) * .001f; }

    int crossing(int cell, float px, float py) {
        if (corpus == null || !corpus.populated(cell)) return 0;
        float home = distance(cell, px, py) - power[cell];
        float next = Float.POSITIVE_INFINITY;
        int other = -1;
        for (int i = 0; i < size; i++) {
            int c = cells[i];
            if (c == cell) continue;
            float score = distance(c, px, py) - power[c];
            if (score < next) { next = score; other = c; }
        }
        if (!corpus.populated(other)) return 0;
        float d2 = distance(cell, siteX[other], siteY[other]);
        if (d2 < .000001f || next < home - .000001f) return 0;
        float t = 1 - Math.max(0, next - home) / (.48f * d2);
        if (t <= 0) return 0;
        int amount = Math.round(500 * t * t * (3 - 2*t));
        return amount == 0 ? 0 : ((other + 1) << 10) | amount;
    }

    void move(RoutSynth synth, int cell, float px, float py) {
        update(synth);
        if (!contains(cell)) return;
        float nx = clampSite(px), ny = clampSite(py);
        if (!clearSite(cell, nx, ny, synth.rows())) return;
        synth.cellX[cell] = clampSite(nx - synth.drift.x[cell] * spacing[cell] / aspect);
        synth.cellY[cell] = clampSite(ny - synth.drift.y[cell] * spacing[cell]);
        synth.geometryRevision++;
    }

    private boolean clearSite(int cell, float nx, float ny, int rows) {
        float minimum = .176f / rows;
        for (int i = 0; i < size; i++) {
            int other = cells[i];
            if (other == cell) continue;
            if (distance(other, nx, ny) < minimum * minimum) return false;
        }
        return true;
    }

    private static float clampSite(float fraction) { return Math.max(.018f, Math.min(.982f, fraction)); }

    private float distance(int cell, float px, float py) {
        float dx = siteX[cell] - px, dy = siteY[cell] - py;
        return dx * dx * aspectSquared + dy * dy;
    }
}
