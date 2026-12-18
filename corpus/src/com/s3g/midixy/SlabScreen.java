package com.s3g.midixy;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/** The perforations are measured in field heights, so rotating the screen preserves their shape. */
final class SlabScreen {
    static final int DEFAULT_OPENING = 45;
    enum Response {
        AMP("Amp"), LOW("Low-pass"), HIGH("High-pass"), TRANSIENT("Transient"), BODY("Body"), BANDS("Bands"), MEMORY("Memory");
        final String label;
        Response(String label) { this.label = label; }
    }
    static final int DEFAULT_CUTOFF = 53;
    Response response = Response.AMP;
    int cutoff = DEFAULT_CUTOFF;

    int amount = 50, shape = 50;
    boolean extended() { return response.ordinal() > Response.HIGH.ordinal() || amount != 50 || shape != 50; }
    static int decayMs(int value) { return 20 + value * 4; }
    static int memoryMs(int value) { return 12 + value * 2; }
    static int tailMs(int value) { return 60 + value * 25; }
    static void checkShape(int value) throws IOException { if (value > 100) throw new IOException("Invalid sieve control"); }
    void writeShape(DataOutputStream out) throws IOException { out.writeByte(amount); out.writeByte(shape); }
    void readShape(DataInputStream in) throws IOException {
        amount = in.readUnsignedByte(); shape = in.readUnsignedByte(); checkShape(amount); checkShape(shape);
    }

    static int cutoffHz(int position) {
        return Math.round((float)(60 * Math.pow(200, position * .01)));
    }

    boolean hasResponseSettings() { return extended() || response != Response.AMP || cutoff != DEFAULT_CUTOFF; }

    boolean enabled;
    float centerX = .5f, centerY = .5f, angle;
    int opening = DEFAULT_OPENING;
    private float cosine = 1, sine;
    private int spacing = SlabSieveLayout.MEDIUM;
    private final SlabSieveLayout[] edits = new SlabSieveLayout[SlabSieveLayout.SPACINGS];
    private SlabSieveLayout layout = SlabSieveLayout.initial(spacing);

    int spacing() { return spacing; }
    SlabSieveLayout layout() { return layout; }

    void select(int nextSpacing) {
        spacing = nextSpacing;
        layout = edits[spacing] == null ? SlabSieveLayout.initial(spacing) : edits[spacing];
    }

    private void edit(SlabSieveLayout next) {
        SlabSieveLayout original = SlabSieveLayout.initial(spacing);
        layout = next.same(original) ? original : next;
        edits[spacing] = layout == original ? null : layout;
    }

    void toggle(int cell) { edit(layout.toggle(cell)); }
    void resize(int cell, int amount) { edit(layout.resized(cell, amount)); }

    boolean configured() {
        if (spacing != SlabSieveLayout.MEDIUM) return true;
        for (SlabSieveLayout map : edits) if (map != null) return true;
        return false;
    }

    float at(float fieldX, float fieldY, float aspect) {
        float x = localX(fieldX, fieldY, aspect), y = localY(fieldX, fieldY, aspect);
        return layout.transmission(x, y, radius());
    }

    void place(float x, float y, float degrees) {
        centerX = Math.max(0, Math.min(1, x));
        centerY = Math.max(0, Math.min(1, y));
        if (degrees < -180 || degrees > 180) degrees -= 360 * Math.floor((degrees + 180) / 360);
        if (degrees == angle) return;
        angle = degrees;
        cosine = (float) Math.cos(Math.toRadians(degrees));
        sine = (float) Math.sin(Math.toRadians(degrees));
    }

    float radius() { return .012f + .105f * opening / 100; }

    float localX(float x, float y, float aspect) { return cosine * (x-centerX)*aspect + sine * (y-centerY); }
    float localY(float x, float y, float aspect) { return -sine * (x-centerX)*aspect + cosine * (y-centerY); }

    static float feather(float normalizedDistanceSquared) {
        float gain = Math.min(1, Math.max(0, (1 - normalizedDistanceSquared) / .4375f));
        return gain*gain*(3 - 2*gain);
    }

    boolean atDefault() {
        return !hasResponseSettings() && !enabled && centerX == .5f && centerY == .5f && angle == 0 && opening == DEFAULT_OPENING && !configured();
    }

    void copyFrom(SlabScreen source) {
        System.arraycopy(source.edits, 0, edits, 0, edits.length);
        select(source.spacing);
        response = source.response;
        cutoff = source.cutoff; amount = source.amount; shape = source.shape;
        enabled = source.enabled;
        opening = source.opening;
        place(source.centerX, source.centerY, source.angle);
    }

    boolean same(SlabScreen other) {
        if (spacing != other.spacing) return false;
        for (int i = 0; i < edits.length; i++) {
            if (edits[i] != other.edits[i] && (edits[i] == null || !edits[i].same(other.edits[i]))) return false;
        }
        return response == other.response && cutoff == other.cutoff && amount == other.amount && shape == other.shape && enabled == other.enabled && opening == other.opening && centerX == other.centerX
                && centerY == other.centerY && angle == other.angle;
    }

    void write(DataOutputStream out) throws IOException {
        out.writeBoolean(enabled);
        out.writeFloat(centerX);
        out.writeFloat(centerY);
        out.writeFloat(angle);
        out.writeByte(opening);
    }

    void read(DataInputStream in) throws IOException {
        boolean on = in.readBoolean();
        float x = in.readFloat(), y = in.readFloat(), degrees = in.readFloat();
        int size = in.readUnsignedByte();
        if (!(x >= 0 && x <= 1 && y >= 0 && y <= 1 && degrees >= -180 && degrees <= 180 && size <= 100))
            throw new IOException("Invalid sieve settings");
        place(x, y, degrees);
        opening = size;
        enabled = on;
    }

    void writeResponse(DataOutputStream out) throws IOException {
        out.writeByte(response.ordinal());
        out.writeByte(cutoff);
    }

    void readResponse(DataInputStream in) throws IOException {
        int mode = in.readUnsignedByte(), frequency = in.readUnsignedByte();
        if (mode >= Response.values().length || frequency > 100) throw new IOException("Invalid sieve response");
        response = Response.values()[mode];
        cutoff = frequency;
    }

    void writeLayout(DataOutputStream out) throws IOException {
        out.writeByte(spacing);
        int bits = 0;
        for (int i = 0; i < edits.length; i++) if (edits[i] != null) bits |= 1 << i;
        out.writeShort(bits);
        for (SlabSieveLayout map : edits) if (map != null) map.write(out);
    }

    void readLayout(DataInputStream in) throws IOException {
        int step = in.readUnsignedByte(), bits = in.readUnsignedShort();
        if (step >= edits.length || (bits >>> edits.length) != 0) throw new IOException("Invalid sieve layout");
        for (int i = 0; i < edits.length; i++)
            edits[i] = (bits & (1 << i)) == 0 ? null : SlabSieveLayout.read(in, i);
        select(step);
    }

    void readLegacyLayout(DataInputStream in) throws IOException {
        int type = in.readUnsignedByte(), step = in.readUnsignedByte(), bits = in.readUnsignedShort();
        if (type > 3 || step >= 3 || (bits >>> 9) != 0) throw new IOException("Invalid sieve layout");
        java.util.Arrays.fill(edits, null);
        SlabSieveLayout[][] maps = new SlabSieveLayout[3][3];
        for (int slot = 0; slot < 9; slot++)
            if ((bits & (1 << slot)) != 0) maps[slot / 3][slot % 3] = SlabSieveLayout.oldGrid(slot % 3, in);
        for (int i = 0; i < 3; i++) {
            // Keep the active grid at its spacing. Prefer saved Voronoi edits at other spacings.
            SlabSieveLayout map = maps[2][i];
            if (i == step && type > 0) {
                map = maps[type - 1][i];
                if (map == null && type != 3) map = SlabSieveLayout.oldGrid(i, null);
            } else if (map == null) {
                map = maps[0][i] != null ? maps[0][i] : maps[1][i];
            }
            edits[i] = map == null || map.same(SlabSieveLayout.initial(i)) ? null : map;
        }
        select(step);
    }

    /** Null is bypass. The UI publishes a new immutable contact only when it moves or changes size. */
    static final class Contact {
        final float x, y, radius;
        final long articulation;
        final SlabSieveLayout layout;
        final Response response;
        final int cutoff, amount, shape;
        Contact(float x, float y, float radius, long articulation, SlabSieveLayout layout) {
            this(x, y, radius, articulation, layout, Response.AMP, DEFAULT_CUTOFF);
        }
        Contact(float x, float y, float radius, long articulation, SlabSieveLayout layout, Response response, int cutoff) {
            this(x,y,radius,articulation,layout,response,cutoff,50,50);
        }
        Contact(float x, float y, float radius, long articulation, SlabSieveLayout layout, Response response, int cutoff, int amount, int shape) {
            this.amount = amount; this.shape = shape;
            this.response = response;
            this.cutoff = cutoff;
            this.layout = layout;
            this.x = x;
            this.y = y;
            this.radius = radius;
            this.articulation = articulation;
        }
    }

    Contact contact(Contact previous, float x, float y, float aspect, long articulation) {
        if (!enabled) return null;
        float u = localX(x,y,aspect), v = localY(x,y,aspect), r = radius();
        if (previous != null && previous.x == u && previous.y == v && previous.radius == r
                && previous.response == response && previous.cutoff == cutoff && previous.amount == amount && previous.shape == shape
                && previous.articulation == articulation && previous.layout == layout) return previous;
        return new Contact(u, v, r, articulation, layout, response, cutoff, amount, shape);
    }

    /** Audio-thread trajectory between UI positions. Both heads of a border blend read the same envelope. */
    static final class Gate {
        private final float[] output = new float[RoutPercussionMix.BLOCK];
        private final int maxTravel, minTravel;
        private final float slew;
        private Contact target;
        private float x, y, radius, stepX, stepY, stepRadius, goal = 1, gain = 1;
        private int remaining, elapsed;
        private boolean fresh = true;

        Gate(int rate) {
            maxTravel = Math.max(1, rate / 40);
            minTravel = Math.max(1, rate / 250);
            slew = 1f / Math.max(1, rate / 1000);
        }

        private float transmissionAt(Contact contact) {
            return contact.layout.transmission(x, y, radius);
        }

        void idle() { fresh = true; }

        float[] render(Contact next, int frames) {
            if (fresh || target != next) {
                if (next == null) {
                    remaining = 0;
                    goal = 1;
                } else if (fresh || target == null || next.articulation != target.articulation || next.layout != target.layout) {
                    remaining = 0;
                    x = next.x;
                    y = next.y;
                    radius = next.radius;
                    goal = transmissionAt(next);
                } else {
                    remaining = Math.max(minTravel, elapsed);
                    stepX = (next.x - x) / remaining;
                    stepY = (next.y - y) / remaining;
                    stepRadius = (next.radius - radius) / remaining;
                }
                if (fresh) gain = goal;
                fresh = false;
                target = next;
                elapsed = 0;
            }
            elapsed = Math.min(maxTravel, elapsed + frames);
            if (remaining == 0 && gain == goal) {
                if (gain == 1) return null;
                java.util.Arrays.fill(output, 0, frames, gain);
                return output;
            }
            for (int i = 0; i < frames; i++) {
                if (remaining > 0) {
                    x += stepX;
                    y += stepY;
                    radius += stepRadius;
                    if (--remaining == 0) {
                        x = target.x;
                        y = target.y;
                        radius = target.radius;
                    }
                    if ((i & 7) == 0 || remaining == 0) goal = transmissionAt(next);
                }
                gain += Math.max(-slew, Math.min(slew, goal - gain));
                output[i] = gain;
            }
            return output;
        }
    }
}
