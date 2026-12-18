package com.s3g.midixy;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;

/** The four automation takes of one material bank share a playback transport. */
final class NoutClipBank {
    static final int SLOTS = 4;
    final NoutParameterClip[] slots = new NoutParameterClip[SLOTS];
    int selected;
    boolean playing = true;

    NoutClipBank() { Arrays.setAll(slots, i -> new NoutParameterClip()); }

    NoutParameterClip current() { return slots[selected]; }

    boolean same(NoutClipBank other) {
        if (selected != other.selected || playing != other.playing) return false;
        for (int i = 0; i < SLOTS; ++i) if (!slots[i].same(other.slots[i])) return false;
        return true;
    }

    void copyFrom(NoutClipBank other) {
        selected = other.selected;
        playing = other.playing;
        for (int i = 0; i < SLOTS; ++i) slots[i] = other.slots[i].copy();
    }

    void write(DataOutputStream out, boolean fourSlots) throws IOException { write(out, fourSlots, NoutParameterClip.STRIDE); }

    void write(DataOutputStream out, boolean fourSlots, int stride) throws IOException {
        if (fourSlots) {
            out.writeByte(selected);
            out.writeBoolean(playing);
        }
        for (int i = 0; i < (fourSlots ? SLOTS : 1); ++i) {
            out.writeShort(slots[i].length);
            if (!fourSlots) out.writeBoolean(playing);
            slots[i].writeCurves(out, stride);
        }
    }

    void read(DataInputStream in, int stride, boolean hasSlew, boolean wideKey, boolean fourSlots) throws IOException {
        selected = fourSlots ? in.readUnsignedByte() : 0;
        if (selected >= SLOTS) throw new IOException("Invalid clip slot");
        if (fourSlots) playing = in.readBoolean();
        for (int i = 0; i < (fourSlots ? SLOTS : 1); ++i) {
            int length = in.readUnsignedShort();
            if (!fourSlots) playing = in.readBoolean();
            slots[i] = NoutParameterClip.readCurves(in, length, stride, hasSlew, wideKey, fourSlots);
        }
    }
}
