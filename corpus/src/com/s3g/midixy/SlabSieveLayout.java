package com.s3g.midixy;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;

/** Immutable screen-local geometry and open cells shared by the field and the audio threads. */
final class SlabSieveLayout {
    static final int MEDIUM = 1;
    static final String[] SPACING_NAMES = {"Coarse", "Medium", "Fine", "Dense", "Micro"};
    static final int SPACINGS = SPACING_NAMES.length;
    private static final int[] ROWS = {3, 4, 5, 6, 8}, COLS = {5, 7, 9, 11, 15};
    private static final SlabSieveLayout[] defaults = new SlabSieveLayout[SPACINGS];

    // A byte encodes size (25..150%) in its low seven bits and closure in its high bit.
    private static final int CLOSED = 0x80;
    final Mesh mesh;
    private final byte[] holes;

    static synchronized SlabSieveLayout initial(int spacing) {
        if (defaults[spacing] == null) {
            Mesh mesh = new Mesh(spacing);
            byte[] holes = new byte[mesh.count];
            for (int i = 0; i < mesh.count; i++) {
                boolean open = ((i % mesh.cols + i / mesh.cols) & 1) == 0;
                holes[i] = (byte)((100 - 25) | (open ? 0 : CLOSED));
            }
            defaults[spacing] = new SlabSieveLayout(mesh, holes);
        }
        return defaults[spacing];
    }

    private SlabSieveLayout(Mesh mesh, byte[] holes) {
        this.mesh = mesh;
        this.holes = holes;
    }

    boolean open(int cell) { return (holes[cell] & CLOSED) == 0; }
    int size(int cell) { return (holes[cell] & 127) + 25; }

    SlabSieveLayout toggle(int cell) {
        byte[] next = holes.clone();
        next[cell] ^= CLOSED;
        return new SlabSieveLayout(mesh, next);
    }

    SlabSieveLayout resized(int cell, int amount) {
        if (size(cell) == amount) return this;
        byte[] next = holes.clone();
        next[cell] = (byte)((next[cell] & CLOSED) | (amount - 25));
        return new SlabSieveLayout(mesh, next);
    }

    boolean same(SlabSieveLayout other) {
        return this == other || other != null && mesh == other.mesh && Arrays.equals(holes, other.holes);
    }

    void write(DataOutputStream out) throws IOException { out.write(holes); }

    static SlabSieveLayout read(DataInputStream in, int spacing) throws IOException {
        Mesh mesh = initial(spacing).mesh;
        byte[] holes = new byte[mesh.count];
        in.readFully(holes);
        for (byte hole : holes)
            if ((hole & 127) > 125) throw new IOException("Invalid sieve hole size");
        return new SlabSieveLayout(mesh, holes);
    }

    // v47 had three editable shape families, each with at most 45 cells and a 64-bit mask.
    static SlabSieveLayout oldGrid(int spacing, DataInputStream in) throws IOException {
        Mesh mesh = initial(spacing).mesh;
        byte[] holes = new byte[mesh.count];
        if (in == null) {
            Arrays.fill(holes, (byte)(100 - 25)); // Square and staggered defaults were all open.
        } else {
            long open = in.readLong();
            if ((open >>> mesh.count) != 0) throw new IOException("Invalid sieve openings");
            for (int i = 0; i < holes.length; i++) {
                int size = in.readUnsignedByte();
                if (size < 25 || size > 150) throw new IOException("Invalid sieve hole size");
                holes[i] = (byte)((size - 25) | ((open & (1L << i)) == 0 ? CLOSED : 0));
            }
        }
        return new SlabSieveLayout(mesh, holes);
    }

    // radius uses the original screen's units so size changes can glide through the existing gate.
    float scale(int cell, float radius) {
        return Math.min(.98f, (.10f + .86f * (radius - .012f) / .105f) * size(cell) * .01f);
    }

    float transmission(float x, float y, float radius) {
        x = Mesh.wrap(x, mesh.halfW);
        y = Mesh.wrap(y, mesh.halfH);
        int cell = mesh.nearest(x, y);
        if (!open(cell)) return 0;
        float dx = Mesh.delta(x - mesh.x[cell], mesh.halfW);
        float dy = Mesh.delta(y - mesh.y[cell], mesh.halfH);
        float scale = scale(cell, radius);
        float fraction = 0;
        float[] nx = mesh.edgeX[cell], ny = mesh.edgeY[cell];
        for (int i = 0; i < nx.length; i++) fraction = Math.max(fraction, dx * nx[i] + dy * ny[i]);
        return SlabScreen.feather(fraction * fraction / (scale * scale));
    }

    static final class Mesh {
        final int rows, cols, count;
        final float pitch, halfW, halfH;
        final float[] x, y;
        final float[][] px, py, edgeX, edgeY;

        Mesh(int spacing) {
            rows = ROWS[spacing];
            cols = COLS[spacing];
            count = rows * cols;
            pitch = Math.min(1f / rows, 1.72f / cols);
            halfW = cols * pitch * .5f;
            halfH = rows * pitch * .5f;
            x = new float[count];
            y = new float[count];
            px = new float[count][];
            py = new float[count][];
            edgeX = new float[count][];
            edgeY = new float[count][];
            java.util.Random jitter = new java.util.Random(24691 + spacing);
            for (int i = 0; i < count; i++) {
                int row = i / cols;
                x[i] = (i % cols + .5f - cols * .5f) * pitch;
                y[i] = halfH - (row + .5f) * pitch;
                x[i] += (jitter.nextFloat() - .5f) * .48f * pitch;
                y[i] += (jitter.nextFloat() - .5f) * .48f * pitch;
            }
            float[] vx = new float[53], vy = new float[53];
            float[] tempX = new float[vx.length], tempY = new float[vx.length];
            for (int i = 0; i < count; i++) {
                vx[0] = vx[3] = x[i] - 2 * pitch;
                vx[1] = vx[2] = x[i] + 2 * pitch;
                vy[0] = vy[1] = y[i] - 2 * pitch;
                vy[2] = vy[3] = y[i] + 2 * pitch;
                int n = 4;
                // Use neighbors across the tile boundary so even an outer hole has a complete polygon.
                int row = i / cols, col = i % cols;
                for (int r = row - 2; r <= row + 2; r++) {
                    for (int c = col - 2; c <= col + 2; c++) {
                        if (r == row && c == col) continue;
                        int j = Math.floorMod(r, rows) * cols + Math.floorMod(c, cols);
                        float nx = x[j] + Math.floorDiv(c, cols) * 2 * halfW;
                        float ny = y[j] - Math.floorDiv(r, rows) * 2 * halfH;
                        n = RoutVoronoi.clip(vx, vy, n, nx - x[i], ny - y[i],
                                (nx + x[i]) * .5f, (ny + y[i]) * .5f, 0, tempX, tempY);
                    }
                }
                px[i] = Arrays.copyOf(vx, n);
                py[i] = Arrays.copyOf(vy, n);
                edgeX[i] = new float[n];
                edgeY[i] = new float[n];
                for (int k = 0; k < n; k++) {
                    int next = (k + 1) % n;
                    float nx = vy[next] - vy[k], ny = vx[k] - vx[next];
                    float distance = nx * (vx[k] - x[i]) + ny * (vy[k] - y[i]);
                    // Coincident corners from a four-way grid junction have no edge.
                    if (distance > 1e-9f) {
                        edgeX[i][k] = nx / distance;
                        edgeY[i][k] = ny / distance;
                    }
                }
            }
        }

        int adjacentCell(int cell, int dx, int dy) {
            int row = Math.floorMod(cell / cols + dy, rows);
            int col = Math.floorMod(cell % cols + dx, cols);
            return row * cols + col;
        }

        static float wrap(float v, float half) {
            if (v >= -half && v < half) return v;
            return v - 2 * half * (float)Math.floor((v + half) / (2 * half));
        }

        static float delta(float v, float half) {
            if (v > half) return v - 2 * half;
            if (v < -half) return v + 2 * half;
            return v;
        }

        // Sites jitter less than a quarter pitch. Only the immediately neighboring bins can win.
        int cellAt(float u, float v) {
            return nearest(wrap(u, halfW), wrap(v, halfH));
        }

        private int nearest(float u, float v) {
            int col = Math.max(0, Math.min(cols - 1, (int)Math.floor(u / pitch + cols * .5f)));
            int row = Math.min(rows - 1, (int)((halfH - v) / pitch));
            float best = Float.POSITIVE_INFINITY;
            int cell = -1;
            for (int r = row - 1; r <= row + 1; r++) {
                int base = (r < 0 ? rows - 1 : r == rows ? 0 : r) * cols;
                for (int c = col - 1; c <= col + 1; c++) {
                    int i = base + (c < 0 ? cols - 1 : c == cols ? 0 : c);
                    float dx = delta(x[i] - u, halfW), dy = delta(y[i] - v, halfH);
                    float d = dx * dx + dy * dy;
                    if (d < best) { best = d; cell = i; }
                }
            }
            return cell;
        }
    }
}
