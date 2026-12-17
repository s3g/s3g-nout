package com.s3g.midixy;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;

/** Per-bank plate motion. Offsets are fractions of each site's authored neighbor spacing. */
final class SlabDrift {
    static final int DEFAULT_AMOUNT = 60, DEFAULT_SETTLE = 55;
    private static final int CELLS = RoutSynth.FIELD_CELLS, PATHS = GestureEngine.LANES;
    private static final float LIMIT = 1.45f;
    int amount = DEFAULT_AMOUNT, settle = DEFAULT_SETTLE, revision;
    boolean frozen, moving;
    final float[] x = new float[CELLS], y = new float[CELLS];
    private final float[] vx = new float[CELLS], vy = new float[CELLS];
    private final float[] forceX = new float[CELLS], forceY = new float[CELLS];
    private final float[] lastX = new float[PATHS], lastY = new float[PATHS];
    private final float[] dirX = new float[PATHS], dirY = new float[PATHS];
    private final int[] contact = new int[PATHS];
    private final int[] drivenCell = new int[PATHS];
    private final long[] drivenAt = new long[PATHS];
    private long previous, frameTime;
    private boolean collecting;

    SlabDrift() { resetContacts(); }

    private void resetContacts() {
        Arrays.fill(lastX, Float.NaN);
        Arrays.fill(contact, RoutSynth.REST);
        Arrays.fill(dirX, 0);
        Arrays.fill(dirY, 0);
        Arrays.fill(drivenCell, -1);
    }

    void home() {
        Arrays.fill(x, 0); Arrays.fill(y, 0);
        Arrays.fill(vx, 0); Arrays.fill(vy, 0);
        resetContacts();
        previous = 0;
        moving = collecting = false;
        revision++;
    }

    void release(int path) { lastX[path] = Float.NaN; }

    int noteAt(int path, float px, float py, RoutSynth synth) {
        if (amount == 0 && !frozen) return synth.noteAt(px, py);
        float dx = (px - lastX[path]) * synth.aspect, dy = py - lastY[path];
        float length = (float)Math.sqrt(dx * dx + dy * dy);
        if (length < .0015f) return contact[path];
        if (Float.isNaN(length)) {
            // A stationary strike still exerts pressure, directed away from its plate center.
            int cell = synth.noteAt(px, py) - RoutSynth.FIRST_CELL;
            if (cell >= 0 && cell < CELLS) {
                dx = (px - synth.geometry.siteX[cell]) * synth.aspect;
                dy = py - synth.geometry.siteY[cell];
                length = (float)Math.sqrt(dx * dx + dy * dy);
            }
        }
        if (length > .0001f) {
            dirX[path] = dx / length;
            dirY[path] = dy / length;
        } else {
            dirX[path] = (path % 2 == 0) ? .8f : -.8f;
            dirY[path] = .6f;
        }
        lastX[path] = px; lastY[path] = py;
        return contact[path] = synth.noteAt(px, py);
    }

    boolean begin(long now) {
        collecting = false;
        if (frozen || amount == 0) { previous = 0; return false; }
        if (previous != 0 && now - previous < 40) return false;
        frameTime = now;
        Arrays.fill(forceX, 0); Arrays.fill(forceY, 0);
        return collecting = true;
    }

    void drive(int path, int cell, float level, RoutSynthGeometry g) {
        if (!collecting || level < .0003f || cell < 0 || cell >= RoutSynth.FIRST_REST || g.spacing[cell] <= 0) return;
        // Compress the measured level for motion so a quiet fragment still makes a readable strike.
        float energy = (float)Math.sqrt(Math.sqrt(Math.min(1f, level / .22f)));
        float response = amount * .01f * energy;
        float strength = 13f * response;
        float dx = dirX[path], dy = dirY[path];
        if (dx == 0 && dy == 0) { dx = .8f; dy = .6f; }
        boolean strike = drivenCell[path] != cell || frameTime - drivenAt[path] > 130;
        drivenCell[path] = cell;
        drivenAt[path] = frameTime;
        if (strike) {
            vx[cell] += 5.5f * response * dx;
            vy[cell] += 5.5f * response * dy;
        }
        forceX[cell] += strength * dx;
        forceY[cell] += strength * dy;
        int neighbor = g.neighbor[cell];
        if (neighbor >= 0 && neighbor < RoutSynth.FIRST_REST) {
            forceX[neighbor] += .48f * strength * dx;
            forceY[neighbor] += .48f * strength * dy;
            if (strike) {
                vx[neighbor] += 2.6f * response * dx;
                vy[neighbor] += 2.6f * response * dy;
            }
        }
    }

    void advance(long now) {
        if (!collecting) return;
        collecting = false;
        float dt = previous == 0 ? .04f : Math.min(.065f, (now - previous) * .001f);
        previous = now;
        boolean changed = false;
        moving = false;
        float spring = 10f - .075f * settle;
        float damping = (float)Math.exp(-1.55f * Math.sqrt(spring) * dt);
        for (int c = 0; c < CELLS; c++) {
            float ox = x[c], oy = y[c];
            vx[c] = (vx[c] + (forceX[c] - spring * ox) * dt) * damping;
            vy[c] = (vy[c] + (forceY[c] - spring * oy) * dt) * damping;
            float nx = ox + vx[c] * dt, ny = oy + vy[c] * dt;
            float radius2 = nx * nx + ny * ny;
            if (radius2 > LIMIT * LIMIT) {
                float k = LIMIT / (float)Math.sqrt(radius2);
                nx *= k; ny *= k;
                float outward = Math.max(0f, (vx[c] * nx + vy[c] * ny) / (LIMIT * LIMIT));
                vx[c] -= outward * nx; vy[c] -= outward * ny;
            }
            if (Math.abs(nx) + Math.abs(ny) + Math.abs(vx[c]) + Math.abs(vy[c]) < .001f) {
                nx = ny = vx[c] = vy[c] = 0;
            } else moving = true;
            x[c] = nx; y[c] = ny;
            changed |= nx != ox || ny != oy;
        }
        if (changed) revision++;
    }

    boolean same(SlabDrift other) {
        return amount == other.amount && settle == other.settle && frozen == other.frozen
                && (!frozen || Arrays.equals(x, other.x) && Arrays.equals(y, other.y));
    }

    void copyFrom(SlabDrift other) {
        home();
        amount = other.amount; settle = other.settle; frozen = other.frozen;
        if (frozen) {
            System.arraycopy(other.x, 0, x, 0, CELLS);
            System.arraycopy(other.y, 0, y, 0, CELLS);
        }
    }

    void write(DataOutputStream out) throws IOException {
        out.writeByte(amount); out.writeByte(settle); out.writeBoolean(frozen);
        if (frozen) for (int c = 0; c < CELLS; c++) { out.writeFloat(x[c]); out.writeFloat(y[c]); }
    }

    void read(DataInputStream in) throws IOException {
        home();
        amount = in.readUnsignedByte(); settle = in.readUnsignedByte(); frozen = in.readBoolean();
        if (amount > 100 || settle > 100) throw new IOException("Invalid drift setting");
        if (frozen) for (int c = 0; c < CELLS; c++) {
            x[c] = in.readFloat(); y[c] = in.readFloat();
            if (!(x[c]*x[c]+y[c]*y[c] <= LIMIT*LIMIT+.0001f)) throw new IOException("Invalid plate position");
        }
    }
}
