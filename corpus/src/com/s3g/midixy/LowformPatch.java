package com.s3g.midixy;

import com.s3g.midixy.TonePages.Parameter;
import java.util.function.IntUnaryOperator;

final class LowformPatch {
    static final int FIRST = FullNoisePatch.FIRST + FullNoisePatch.COUNT, COUNT = 32;
    static final int BODY = FIRST, FOUNDATION = FIRST + 6, BODY_LEVEL = FIRST + 7;
    static final int TEXTURE = FIRST + 14, TEXTURE_LEVEL = FIRST + 15, FILTER = FIRST + 19;
    static final int CUTOFF = FIRST + 20, FILTER_DECAY = FIRST + 25;
    static final int FILTER_ENV = FIRST + 24, PUNCH = FIRST + 26;
    static final String[] BODIES = {"PRESS", "SWARM", "ACID", "RAVE", "THROAT", "SYNC"};

    static final TonePages PAGES = new TonePages(FIRST,
        new String[]{"VOICE", "BODY", "TEXTURE", "FILTER", "TRANSIENT"},
        new int[][]{fields(0, 7), fields(7, 14), {TEXTURE, TEXTURE_LEVEL, FIRST + 16, FIRST + 17,
            FIRST + 18, FIRST + 30, FIRST + 31}, fields(19, 26), fields(26, 30)},
        new Parameter[]{
            choice("BODY", 0, BODIES), number("TRANSPOSE", "TUNE", -480, 480, 0, 10, "st"),
            pct("WIDTH", "WID", 45), pct("LEVEL", "LVL", 80), choice("FOUNDATION WAVE", 0, "SINE", "TRI", "ROUND"),
            number("FOUNDATION OCTAVE", "OCT", -1, 0, 0, 1, ""), pct("FOUNDATION LEVEL", "F.LV", 80),
            pct("BODY LEVEL", "B.LV", 65), pct("BODY A", "B.A", 42), pct("BODY B", "B.B", 48),
            pct("BODY C", "B.C", 40), pct("BODY D", "B.D", 24), pct("BODY E", "B.E", 45),
            time("BODY DECAY", "B.DC", 20, 12000, 12000), choice("TEXTURE TYPE", 0, "OFF", "NOISE", "CORR", "RING", "WIRE"),
            pct("TEXTURE LEVEL", "T.LV", 0), pct("TEXTURE COLOR", "T.CL", 52),
            pct("TEXTURE TRACK", "T.TR", 72), pct("TEXTURE WIDTH", "T.WD", 45),
            choice("FILTER TYPE", 2, "OFF", "LP12", "LP24", "BP", "HP", "NOTCH"),
            new Parameter("LOWFORM CUTOFF", "L.CF", 20, 18000, 1200, 1, 1, "Hz", true),
            number("LOWFORM RESONANCE", "L.Q", 0, 95, 18, 1, "%"),
            pct("FILTER DRIVE", "DRV", 25), number("KEY TRACK", "KEY", -100, 100, 34, 1, "%"),
            number("FILTER ENV", "ENV", -80, 80, 14, 10, "oct"), time("FILTER DECAY", "F.DC", 5, 4000, 180),
            number("PUNCH", "PNCH", -240, 480, 30, 10, "st"), time("PUNCH TIME", "P.TM", 1, 1000, 48),
            pct("OUTPUT DRIVE", "O.DR", 0), pct("LOW RETURN", "LOW", 72),
            time("TEXTURE DECAY", "T.DC", 20, 12000, 12000),
            number("TEXTURE ATTACK", "T.AT", 0, 2000, 0, 1, "ms")
        }, LowformPatch::applicable, BODY, FOUNDATION, BODY_LEVEL, TEXTURE, TEXTURE_LEVEL, FILTER, FILTER_ENV, PUNCH);

    private static boolean applicable(int field, IntUnaryOperator values) {
        int index = field - FIRST;
        if (index == 4 || index == 5 || index == 29) return values.applyAsInt(FOUNDATION) > 0;
        if (index >= 8 && index <= 13) return values.applyAsInt(BODY_LEVEL) > 0;
        if ((index >= 15 && index <= 18) || index >= 30) {
            int type = values.applyAsInt(TEXTURE);
            return type != 0 && (index == 15 || values.applyAsInt(TEXTURE_LEVEL) > 0)
                && (index != 17 || type == 2 || type == 4);
        }
        if (index >= 20 && index <= 25)
            return (values.applyAsInt(FILTER) > 0 || (values.applyAsInt(BODY) == 2 && values.applyAsInt(BODY_LEVEL) > 0))
                && (index != 25 || values.applyAsInt(FILTER_ENV) != 0);
        return index != 27 || values.applyAsInt(PUNCH) != 0;
    }

    private static int[] fields(int from, int to) {
        int[] fields = new int[to - from];
        for (int i = 0; i < fields.length; ++i) fields[i] = FIRST + from + i;
        return fields;
    }

    private static Parameter choice(String name, int initial, String... values) {
        return new Parameter(name, name.length() > 4 ? name.substring(0, 4) : name, 0, values.length - 1,
            initial, 1, 1, "", false, values);
    }
    private static Parameter pct(String name, String key, int initial) {
        return number(name, key, 0, 100, initial, 1, "%");
    }
    private static Parameter time(String name, String key, int min, int max, int initial) {
        return new Parameter(name, key, min, max, initial, 1, 1, "ms", true);
    }
    private static Parameter number(String name, String key, int min, int max, int initial, int scale, String units) {
        return new Parameter(name, key, min, max, initial, 1, scale, units, false);
    }

    private LowformPatch() {}
}
