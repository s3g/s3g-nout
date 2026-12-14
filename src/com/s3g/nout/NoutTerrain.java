package com.s3g.nout;

import java.util.Arrays;
import java.util.Random;

/** Immutable control-rate mix surface. Rebuilt off the audio thread on edits. */
final class NoutTerrain {
    static final int MAX_CELLS = 48;
    static final String KEY = "terrainLayout";
    static final String ENGINE_KEY = "engineTerrain";
    static final int[] ENGINE_COLORS = {0xff91a994, 0xff5baadb, 0xff6dc1a6, 0xffbf8fe0, 0xffdcaa63};
    static final String[] ENGINES = {"TAPE", "GRAINS", "WAVESETS", "FORMANT", "PULSAR"};
    static final int[] COLORS = {0xff74847c, 0xff59a4dd, 0xffdf9373, 0xff56b5a1,
            0xffc6b664, 0xff98c366, 0xffd880a7, 0xffac8fe3};
    static final String[] LABELS = {"DRY", "STUTTER", "SPOOL", "RERUN", "FILTER", "ROTARY", "PITCH", "BLUR"};
    private static final int SLOTS = NoutLayerPatch.COUNT;
    private static final int COLS = 80, ROWS = 56;
    private static final float SPACING = .065f;
    private static final float[] DEFAULT_X = {.085f,.235f,.409f,.565f,.732f,.907f,.099f,.282f,.364f,.583f,.755f,.913f,
            .086f,.247f,.435f,.555f,.762f,.907f,.106f,.239f,.407f,.601f,.729f,.913f};
    private static final float[] DEFAULT_Y = {.13f,.10f,.17f,.11f,.16f,.11f,.38f,.33f,.42f,.33f,.39f,.37f,
            .59f,.65f,.59f,.62f,.61f,.59f,.88f,.83f,.90f,.88f,.85f,.90f};
    private static final int[] DEFAULT_FX = {0,1,1,2,6,0,4,0,1,2,0,7,3,3,0,6,7,7,0,4,2,0,5,0};

    static final class Cell {
        final float x, y;
        final int effect, reach, falloff, send;

        Cell(float x, float y, int effect, int reach, int falloff, int send) {
            this.x = clamp(x, .06f, .94f);
            this.y = clamp(y, .08f, .92f);
            this.effect = Math.max(0, Math.min(LABELS.length - 1, effect));
            this.reach = percent(reach);
            this.falloff = Math.max(5, percent(falloff));
            this.send = percent(send);
        }

        Cell move(float x, float y) { return new Cell(x, y, effect, reach, falloff, send); }
        float radius() { return .125f + reach * .0024f; }
        float core() { return .62f - falloff * .0052f; }
    }

    private final Cell[] cells;
    final int count;
    final boolean contours;
    private final float[] grid = new float[COLS * ROWS * SLOTS];
    final boolean hasWet;

    private NoutTerrain(Cell[] cells, int count, boolean contours) {
        this.cells = cells;
        this.count = count;
        this.contours = contours;
        boolean wet = false;
        for (int i = 0; i < count; i++) wet |= cells[i].effect != 0 && cells[i].send > 0;
        hasWet = wet;
        if (!wet) return;
        float[] scores = new float[count], gains = new float[SLOTS];
        for (int row = 0; row < ROWS; row++) {
            for (int col = 0; col < COLS; col++) {
                compute(col / (float) (COLS - 1), row / (float) (ROWS - 1), scores, gains);
                System.arraycopy(gains, 0, grid, (row * COLS + col) * SLOTS, SLOTS);
            }
        }
    }

    Cell cell(int index) { return cells[index]; }
    int effectCount() { return LABELS.length; }

    private void compute(float x, float y, float[] scores, float[] gains) {
        Arrays.fill(gains, 0);
        float dryMask = 1, uncovered = 1, nearest = Float.POSITIVE_INFINITY, sum = 0;
        for (int index = 0; index < count; index++) {
            Cell cell = cells[index];
            float dx = x - cell.x, dy = y - cell.y;
            float d = 2.6f * dx * dx + dy * dy;
            if (contours) {
                float core = cell.core();
                float strength = smooth(1f - ((float) Math.sqrt(d) / cell.radius() - core) / (1f - core));
                scores[index] = strength;
                if (cell.effect == 0) dryMask *= 1f - strength;
                else {
                    uncovered *= 1f - strength;
                    sum += strength;
                }
            } else {
                scores[index] = d - (cell.reach - 50) * .00024f;
                nearest = Math.min(nearest, scores[index]);
            }
        }
        if (!contours) {
            for (int index = 0; index < count; index++) {
                scores[index] = smooth(1f - (scores[index] - nearest) / (.004f + .00043f * cells[index].falloff));
                sum += scores[index];
            }
        }
        if (sum == 0) return;
        float common = contours ? (1f - uncovered) * dryMask / sum : 1f / sum;
        for (int index = 0; index < count; index++) {
            Cell cell = cells[index];
            if (cell.effect != 0) gains[cell.effect] += scores[index] * (cell.send * .01f) * common;
        }
    }

    void gains(float x, float y, float[] out) {
        float xx = clamp(x, 0, 1) * (COLS - 1), yy = clamp(y, 0, 1) * (ROWS - 1);
        int col = Math.min(COLS - 2, (int) xx), row = Math.min(ROWS - 2, (int) yy);
        float tx = xx - col, ty = yy - row;
        int a = (row * COLS + col) * SLOTS, b = a + COLS * SLOTS;
        for (int slot = 0; slot < SLOTS; slot++) {
            float top = grid[a + slot] + tx * (grid[a + SLOTS + slot] - grid[a + slot]);
            float bottom = grid[b + slot] + tx * (grid[b + SLOTS + slot] - grid[b + slot]);
            out[slot] = top + ty * (bottom - top);
        }
    }

    NoutTerrain withModel(boolean next) { return next == contours ? this : new NoutTerrain(cells, count, next); }

    NoutTerrain withCell(int index, Cell cell) {
        if (!clear(cell, cells, count, index)) return this;
        Cell[] copy = cells.clone();
        copy[index] = cell;
        return new NoutTerrain(copy, count, contours);
    }

    NoutTerrain withCount(int size, Random random) {
        size = Math.max(1, Math.min(MAX_CELLS, size));
        if (size == count) return this;
        Cell[] copy = Arrays.copyOf(cells, Math.max(size, cells.length));
        for (int i = count; i < size; i++) {
            Cell old = copy[i];
            if (old == null) old = new Cell(.5f, .5f, i % LABELS.length, 50, 42, 100);
            copy[i] = clear(old, copy, i, -1) ? old : scatter(old, copy, i, random);
        }
        return new NoutTerrain(copy, size, contours);
    }

    NoutTerrain randomize(Random random) {
        Cell[] copy = cells.clone();
        for (int i = 0; i < count; i++) {
            Cell next = new Cell(.5f, .5f, cells[i].effect, 10 + random.nextInt(81),
                    5 + random.nextInt(96), 25 + random.nextInt(76));
            copy[i] = scatter(next, copy, i, random);
        }
        return new NoutTerrain(copy, count, contours);
    }

    private static Cell scatter(Cell cell, Cell[] placed, int count, Random random) {
        Cell best = cell;
        float maxSpace = 0;
        for (int trial = 0; trial < 12; trial++) {
            Cell next = cell.move(.06f + random.nextFloat() * .88f, .08f + random.nextFloat() * .84f);
            float near = Float.POSITIVE_INFINITY;
            for (int i = 0; i < count; i++) {
                float dx = next.x - placed[i].x, dy = next.y - placed[i].y;
                near = Math.min(near, dx * dx + dy * dy);
            }
            if (near > maxSpace) { best = next; maxSpace = near; }
        }
        if (maxSpace > SPACING * SPACING) return best;
        // Each placed cell can exclude at most one of the 49 lattice positions.
        int start = random.nextInt(49);
        for (int step = 0; step < 49; step++) {
            int at = (start + step) % 49;
            Cell next = cell.move(.06f + at % 7 * (.88f / 6), .08f + at / 7 * (.84f / 6));
            if (clear(next, placed, count, -1)) return next;
        }
        return best;
    }

    private static boolean clear(Cell cell, Cell[] placed, int count, int ignore) {
        for (int i = 0; i < count; i++) {
            if (i == ignore) continue;
            float dx = cell.x - placed[i].x, dy = cell.y - placed[i].y;
            if (dx * dx + dy * dy <= SPACING * SPACING) return false;
        }
        return true;
    }

    String encode() {
        StringBuilder data = new StringBuilder(contours ? "C," : "V,").append(count);
        for (Cell cell : cells) data.append(';').append(cell.x).append(',').append(cell.y).append(',')
                .append(cell.effect).append(',').append(cell.reach).append(',').append(cell.falloff).append(',').append(cell.send);
        return data.toString();
    }

    static NoutTerrain decode(String data) {
        if (data != null) {
            try {
                String[] rows = data.split(";");
                String[] header = rows[0].split(",");
                int count = Integer.parseInt(header[1]);
                if (count > 0 && count < rows.length && rows.length <= MAX_CELLS + 1) {
                    Cell[] restored = new Cell[rows.length - 1];
                    for (int i = 0; i < restored.length; i++) {
                        String[] values = rows[i + 1].split(",");
                        restored[i] = new Cell(Float.parseFloat(values[0]), Float.parseFloat(values[1]),
                                Integer.parseInt(values[2]), Integer.parseInt(values[3]),
                                Integer.parseInt(values[4]), Integer.parseInt(values[5]));
                    }
                    return new NoutTerrain(restored, count, header[0].equals("C"));
                }
            } catch (IllegalArgumentException | IndexOutOfBoundsException ignored) { }
        }
        Cell[] defaults = new Cell[DEFAULT_FX.length];
        for (int i = 0; i < defaults.length; i++) defaults[i] =
                new Cell(DEFAULT_X[i], DEFAULT_Y[i], DEFAULT_FX[i], 50, 42, 100);
        return new NoutTerrain(defaults, defaults.length, true);
    }

    static NoutTerrain engineField(String data) {
        String defaults = "C,9;.15,.106,0,64,39,100;.277,.37,1,73,56,100;.63,.21,4,59,47,100;"
                + ".462,.604,2,80,55,100;.758,.58,3,76,45,100;.162,.78,0,55,50,100;"
                + ".723,.867,1,55,47,100;.91,.16,0,43,45,100;.084,.49,3,40,58,100";
        NoutTerrain terrain = decode(data == null ? defaults : data);
        for (Cell cell : terrain.cells) if (cell.effect >= ENGINES.length) return decode(defaults);
        return terrain;
    }

    NoutTerrain withEngineCount(int size, Random random) {
        NoutTerrain changed = withCount(size, random);
        Cell[] adjusted = changed.cells.clone();
        for (int i = 0; i < adjusted.length; i++) {
            Cell cell = adjusted[i];
            if (cell.effect >= ENGINES.length) {
                adjusted[i] = new Cell(cell.x, cell.y, i % ENGINES.length, cell.reach, cell.falloff, cell.send);
            }
        }
        return new NoutTerrain(adjusted, changed.count, changed.contours);
    }

    void engineMix(float x, float y, float[] out) {
        gains(x, y, out);
        float sum = 0;
        for (int i = 1; i < ENGINES.length; i++) sum += out[i];
        out[0] = Math.max(0, 1 - sum);
    }

    void enginePair(float x, float y, float[] out) {
        engineMix(x, y, out);
        int first = out[0] >= out[1] ? 0 : 1, second = 1 - first;
        for (int i = 2; i < ENGINES.length; i++) {
            if (out[i] > out[first]) { second = first; first = i; }
            else if (out[i] > out[second]) second = i;
        }
        float total = out[first] + out[second];
        for (int i = 0; i < ENGINES.length; i++) {
            out[i] = i == first || i == second ? out[i] / total : 0;
        }
    }

    private static float smooth(float t) {
        t = clamp(t, 0, 1);
        return t * t * (3 - 2 * t);
    }

    private static int percent(int value) { return Math.max(0, Math.min(100, value)); }
    private static float clamp(float n, float low, float high) {
        return Float.isFinite(n) ? Math.min(high, Math.max(low, n)) : (low + high) * .5f;
    }
}
