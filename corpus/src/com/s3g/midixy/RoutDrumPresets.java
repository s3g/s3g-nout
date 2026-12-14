package com.s3g.midixy;

import static com.s3g.midixy.RoutDrumPatch.Engine.*;
import static com.s3g.midixy.RoutPercussion.Sound.*;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class RoutDrumPresets {
    private static final int LEGACY_MAGIC = 0x52445031, ADSR_MAGIC = 0x52445032, FULL_MAGIC = 0x52445033;
    private static final int ATTACK_CURVE_MAGIC = 0x52445034;
    static final int MAX_NAME = 48;
    private static final int MAX_COUNT = 8192;
    static final class Preset {
        final String name, detail;
        final RoutDrumPatch patch;

        Preset(String name, RoutDrumPatch patch) { this(name, "", patch); }

        Preset(String name, String detail, RoutDrumPatch patch) {
            this.name = name;
            this.detail = detail;
            this.patch = patch;
        }
    }

    static final List<Preset> FACTORY = factory();

    private static List<Preset> factory() {
        List<Preset> items = new ArrayList<>();
        for (RoutDrumPatch.Engine engine : RoutDrumPatch.ENGINES) {
            for (RoutPercussion.Sound sound : RoutPercussion.SOUNDS) {
                items.add(new Preset(sound.label + " Default", RoutDrumPatch.preset(sound.ordinal(), engine)));
            }
        }
        // Reuse TRKR's names and settings for parameters the ROUT engines share.
        items.add(preset("Sub Drop", KICK, FM, -9, 1, 380, 2200, 43, 108, 150, 45, 44, 8, 2, 65));
        items.add(preset("Dry Punch", KICK, FM, 0, 1, 96, 20000, 19, 32, 150, 92, 44, 57, 2, 65));
        items.add(preset("Wire Snap", SNARE, FM, 0, 1, 98, 8300, 11, 42, 167, 318, 100, 63, 92, 135));
        items.add(preset("Paper Crack", SNARE, FM, 4, 1, 54, 3100, 11, 42, 167, 66, 100, 36, 48, 74));
        items.add(preset("Tin Tick", CLOSED_HAT, FM, 0, 1, 34, 20000, 0, 32, 287, 230, 65, 32, 27, 126));
        items.add(preset("Air Wash", OPEN_HAT, FM, 0, 1, 200, 11300, 0, 32, 183, 61, 122, 13, 98, 430));
        items.add(preset("Low Hide", TOM, FM, -8, 1, 370, 2400, 19, 88, 159, 95, 140, 20, 4, 95));
        items.add(preset("Short Slap", CLAP, FM, 0, 1, 68, 20000, 0, 45, 183, 85, 78, 71, 62, 90));
        items.add(preset("Steel Ping", METAL, FM, 5, 1, 430, 20000, 2, 60, 242, 390, 380, 44, 9, 320));
        items.add(preset("Deep Drum", KICK, RESON, -11, 1, 435, 20000, 1, 1180, 32, 39, 46, 18, 3, 100));
        items.add(preset("Pressed Skin", SNARE, RESON, 3, 1, 90, 20000, 2, 130, 92, 82, 77, 33, 39, 100));
        items.add(preset("Pinch Hat", CLOSED_HAT, RESON, 0, 1, 32, 20000, 5, 50, 91, 100, 51, 73, 72, 102));
        items.add(preset("Loose Foil", OPEN_HAT, RESON, 0, 1, 270, 20000, 5, 490, 32, 98, 51, 62, 81, 127));
        items.add(preset("Glass Bell", METAL, RESON, 4, 1, 620, 20000, 4, 1420, 18, 94, 48, 56, 9, 108));
        items.add(preset("Ash Snap", SNARE, NOISE, 0, 1, 140, 20000, 0, -63, 80, 45, 80, 19));
        items.add(preset("Tin Sand", CLOSED_HAT, NOISE, 0, 1, 40, 20000, 0, 87, 92, 55, 52, 20));
        items.add(preset("Foil Sizzle", OPEN_HAT, NOISE, 0, 1, 320, 20000, 2, 57, 85, 183, 50, 65));
        items.add(preset("Hollow Kick", KICK, WT, -5, 1, 235, 20000, 6, 66, -59, 90, 31, 74, 34, 3));
        items.add(preset("Form Snap", SNARE, WT, 0, 1, 87, 20000, 5, 54, -45, 68, 8, 44, 57, 36));
        items.add(preset("Glass Fleck", CLOSED_HAT, WT, 0, 1, 37, 20000, 7, 40, 39, 73, 0, 29, 36, 44));
        items.add(preset("Hollow Air", OPEN_HAT, WT, 0, 1, 193, 20000, 6, 82, -71, 230, 0, 60, 36, 90));
        items.add(preset("Round Shell", TOM, WT, -8, 1, 300, 20000, 1, 14, 49, 142, 29, 150, 36, 13));
        items.add(preset("Diffuse Hands", CLAP, WT, 0, 1, 189, 20000, 5, 21, 78, 230, 0, 53, 57, 93));
        items.add(preset("Chrome Sweep", METAL, WT, 0, 1, 500, 20000, 4, 16, 100, 390, 2, 85, 40, 14));
        RoutDrumFactory.add(items);
        return Collections.unmodifiableList(items);
    }

    private static Preset preset(String name, RoutPercussion.Sound sound, RoutDrumPatch.Engine engine,
                                 int tune, int attack, int decay, int cutoff, int... tone) {
        return new Preset(name, new RoutDrumPatch(sound.ordinal(), engine, tune, attack, decay, cutoff, tone));
    }

    static void write(DataOutputStream out, List<Preset> items) throws IOException {
        if (items.size() > MAX_COUNT) throw new IOException("Too many drum presets");
        boolean attackCurves = items.stream().anyMatch(item -> item.patch.hasAttackCurves());
        out.writeInt(attackCurves ? ATTACK_CURVE_MAGIC : FULL_MAGIC);
        out.writeInt(items.size());
        for (Preset item : items) {
            out.writeUTF(item.name);
            item.patch.write(out, attackCurves);
        }
    }

    static List<Preset> read(DataInputStream in) throws IOException { return read(in, false); }

    static List<Preset> read(DataInputStream in, boolean melodic) throws IOException {
        int magic = in.readInt();
        boolean attackCurves = magic == ATTACK_CURVE_MAGIC;
        boolean full = attackCurves || magic == FULL_MAGIC;
        if (!full && magic != ADSR_MAGIC && magic != LEGACY_MAGIC) throw new IOException("Invalid drum preset library");
        int count = in.readInt();
        if (count < 0 || count > MAX_COUNT) throw new IOException("Invalid drum preset count");
        List<Preset> presets = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String name = in.readUTF();
            if (name.trim().isEmpty() || name.length() > MAX_NAME) throw new IOException("Invalid drum preset name");
            RoutDrumPatch patch = RoutDrumPatch.read(in, magic != LEGACY_MAGIC, full, melodic, attackCurves);
            if (melodic && (patch.engine.pages == null || patch.sound >= RoutSynthPresets.CATEGORIES.length)) {
                throw new IOException("Invalid SYNTH preset");
            }
            presets.add(new Preset(name, patch));
        }
        if (in.read() != -1) throw new IOException("Unexpected drum preset data");
        return Collections.unmodifiableList(presets);
    }
}
