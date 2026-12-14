package com.s3g.midixy;

import com.s3g.midixy.TonePages.Parameter;
import java.util.function.IntUnaryOperator;

/** Thru NOISE controls in their native order, with fixed-point pattern storage. */
final class FullNoisePatch {
    static final int FIRST = FullTablePatch.FIRST + FullTablePatch.COUNT;
    static final int TYPE = FIRST, COUNT_BANDS = FIRST + 8, STYLE = FIRST + 15;
    static final int RATE = FIRST + 16, SIZE = FIRST + 17, FAULT = FIRST + 23;
    static final int RATIOS = FIRST + 24, LEVELS = FIRST + 56, COUNT = 88;
    private static final int CUSTOM = 3;

    private static final int CLUMP = FIRST + 18, VARIATION = FIRST + 20;

    // Same applicability rules as s3g_thru_noise::applicable.
    private static boolean applicable(int field, IntUnaryOperator values) {
        int type = values.applyAsInt(TYPE);
        if (field < COUNT_BANDS) return true;
        if (field <= STYLE || field >= RATIOS) return type == 0;
        if (type == 0) return false;
        if (field == FAULT) return type == 6;
        return type != 3 || field == RATE || field == SIZE || field == CLUMP || field == VARIATION;
    }

    static final TonePages DEFINITION = createPages();

    private static TonePages createPages() {
        Parameter[] params = {
            new Parameter("TYPE", "TYPE", 0, 6, 0, 1, 1, "", false, "BANK", "DUST", "CRACKLE", "STATIC", "CLICK", "CUTS", "DATA"),
            new Parameter("TRANSPOSE", "TUNE", -480, 480, 0, 1, 10, "st", false),
            new Parameter("WIDTH", "WID", 0, 100, 50, 1, 1, "%", false),
            new Parameter("LEVEL", "LVL", 0, 100, 75, 1, 1, "%", false),
            new Parameter("COLOR", "COLR", 0, 3, 0, 1, 1, "", false, "WHITE", "PINK", "BROWN", "BLUE"),
            new Parameter("LOW PASS", "TONE", 20, 20000, 16000, 1, 1, "Hz", true),
            new Parameter("RESOLUTION", "BITS", 20, 240, 240, 1, 10, "bit", false),
            new Parameter("SEED", "SEED", 0, 65535, 1, 1, 1, "", false),
            new Parameter("BAND COUNT", "BAND", 10, 320, 80, 1, 10, "", false),
            new Parameter("BAND WIDTH", "BW", 1, 480, 20, 1, 10, "st", true),
            new Parameter("TILT", "TILT", -240, 120, 0, 1, 10, "dB", false),
            new Parameter("STRETCH", "STR", 25, 400, 100, 1, 100, "", true),
            new Parameter("MOTION", "MOVE", 0, 240, 0, 1, 10, "st", false),
            new Parameter("MOTION RATE", "M.RT", 1, 2000, 20, 1, 100, "Hz", true),
            new Parameter("LEAK", "LEAK", 0, 100, 0, 1, 1, "%", false),
            new Parameter("BAND GRID", "GRID", 0, 3, 0, 1, 1, "", false, "HARMONIC", "ODD", "METALLIC", "CUSTOM"),
            new Parameter("EVENT RATE", "RATE", 1, 20000, 200, 1, 10, "Hz", true),
            new Parameter("EVENT SIZE", "SIZE", 2, 50000, 120, 1, 100, "ms", true),
            new Parameter("CLUSTERING", "CLMP", 0, 100, 20, 1, 1, "%", false),
            new Parameter("EDGE", "EDGE", 0, 100, 25, 1, 1, "%", false),
            new Parameter("VARIATION", "VAR", 0, 100, 75, 1, 1, "%", false),
            new Parameter("NOISE BED", "BED", 0, 100, 0, 1, 1, "%", false),
            new Parameter("REPEATS", "RPT", 1, 16, 1, 1, 1, "", false),
            new Parameter("DATA VAR", "FAIL", 0, 100, 25, 1, 1, "%", false)
        };
        Parameter[] all = java.util.Arrays.copyOf(params, COUNT);
        String[] names = new String[11];
        names[0] = "MAIN";
        names[1] = "BANK";
        names[2] = "EVENTS";
        int[][] pages = new int[names.length][8];
        for (int i = 0; i < params.length; ++i) pages[i / 8][i % 8] = FIRST + i;
        for (int band = 0; band < 32; ++band) {
            int n = band + 1;
            all[RATIOS - FIRST + band] = new Parameter("RATIO " + n, "R" + n, 100, 6400, n * 100, 1, 100, "×", true);
            all[LEVELS - FIRST + band] = new Parameter("LEVEL " + n, "L" + n, -100, 100, 100, 1, 100, "", false);
            int page = 3 + band / 4;
            if (band % 4 == 0) names[page] = "BANDS " + n + "–" + (n + 3);
            pages[page][band % 4] = RATIOS + band;
            pages[page][4 + band % 4] = LEVELS + band;
        }
        return new TonePages(FIRST, names, pages, all, FullNoisePatch::applicable, TYPE);
    }

    static int resolved(int field, int value, int style) {
        if (field < RATIOS || field >= LEVELS || style == CUSTOM) return value;
        int band = field - RATIOS;
        if (style == 0) return (band + 1) * 100;
        if (style == 1) return (band * 2 + 1) * 100;
        return Math.round((1f + 1.41421356f * band) * 100);
    }

    static void edit(int[] values, int base, int field, int value) {
        int style = values[base + STYLE - FIRST];
        if (field >= RATIOS && style != CUSTOM) {
            for (int ratio = RATIOS; ratio < LEVELS; ++ratio)
                values[base + ratio - FIRST] = resolved(ratio, 0, style);
            values[base + STYLE - FIRST] = CUSTOM;
        }
        Parameter parameter = DEFINITION.parameter(field);
        values[base + field - FIRST] = Math.max(parameter.min, Math.min(parameter.max, value));
    }

    private FullNoisePatch() {}
}
