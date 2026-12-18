package com.s3g.midixy;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/** Per-bank material analysis. Legacy retains the original layout and source budget. */
final class NoutAnalysis {
    static final NoutAnalysis LEGACY = new NoutAnalysis(32, 60, 12, 120, -1, true);
    static final NoutAnalysis DEFAULT = new NoutAnalysis(128, 120, 45, 600, 0, false);
    final int cells, single, perFile, total, rests;
    final boolean legacy, regions;

    NoutAnalysis(int cells, int single, int perFile, int total, int rests, boolean legacy) {
        this(cells, single, perFile, total, rests, legacy, false);
    }

    NoutAnalysis(int cells, int single, int perFile, int total, int rests, boolean legacy, boolean regions) {
        this.regions = regions;
        this.cells = cells;
        this.single = single;
        this.perFile = perFile;
        this.total = total;
        this.rests = rests;
        this.legacy = legacy;
    }

    String key() { return cells + "/" + single + "/" + perFile + "/" + total + "/" + rests + "/" + legacy + (regions ? "/regions" : ""); }

    boolean same(NoutAnalysis other) {
        return cells == other.cells && single == other.single && perFile == other.perFile
                && total == other.total && regions == other.regions && rests == other.rests && legacy == other.legacy;
    }

    void write(DataOutputStream out) throws IOException {
        out.writeByte(cells);
        out.writeByte(single);
        out.writeByte(perFile);
        out.writeShort(total);
        out.writeBoolean(legacy);
        out.writeByte(rests);
    }

    static NoutAnalysis read(DataInputStream in, boolean distributedRests, boolean regions) throws IOException {
        int cells = in.readUnsignedByte(), single = in.readUnsignedByte(), file = in.readUnsignedByte();
        int total = in.readUnsignedShort();
        boolean legacy = in.readBoolean();
        int rests = distributedRests ? in.readByte() : -1;
        if (cells < 1 || cells > 128 || single < 1 || single > 120 || file < 1 || file > 120
                || total < 32 || total > 600 || rests < -1 || rests >= cells) throw new IOException("Invalid analysis limits");
        return legacy ? LEGACY : new NoutAnalysis(cells, single, file, total, rests, false, regions);
    }
}
