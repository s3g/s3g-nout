package com.s3g.midixy;

import com.s3g.midixy.TonePages.Parameter;
import java.util.function.IntUnaryOperator;

/** Full FM controls in the stable s3g Thru field order. Values use fixed-point integers. */
final class FullFmPatch {
    static final int FIRST = 80;
    static final int MODE = FIRST + 0, TUNE = FIRST + 1, WIDTH = FIRST + 2, LEVEL = FIRST + 3,
        ALGORITHM = FIRST + 4, RATIO1 = FIRST + 5, INDEX1 = FIRST + 6, FEEDBACK = FIRST + 7,
        RATIO2 = FIRST + 8, INDEX2 = FIRST + 9, DETUNE = FIRST + 10, MIX = FIRST + 11,
        CUTOFF = FIRST + 12, RESONANCE = FIRST + 13, DRIVE = FIRST + 14, DECAY = FIRST + 15,
        FM_DECAY = FIRST + 16, BEND = FIRST + 17, SWEEP_TIME = FIRST + 18, IMPACT = FIRST + 19,
        NOISE = FIRST + 20, NOISE_DECAY = FIRST + 21, HARDNESS = FIRST + 22, HARM = FIRST + 23,
        ATTACK1 = FIRST + 24, DECAY1 = FIRST + 25, END1 = FIRST + 26, CURVE1 = FIRST + 27,
        ATTACK2 = FIRST + 28, DECAY2 = FIRST + 29, END2 = FIRST + 30, CURVE2 = FIRST + 31;
    static final int COUNT = 32;
    static final String[] PAGE_NAMES = {"MAIN", "COLOR", "HIT", "OP ENVELOPES"};
    static final int[][] PAGES = {
        {MODE, TUNE, WIDTH, LEVEL, ALGORITHM, RATIO1, INDEX1, FEEDBACK},
        {RATIO2, INDEX2, DETUNE, MIX, CUTOFF, RESONANCE, DRIVE, HARM},
        {DECAY, FM_DECAY, BEND, SWEEP_TIME, IMPACT, NOISE, NOISE_DECAY, HARDNESS},
        {ATTACK1, DECAY1, END1, CURVE1, ATTACK2, DECAY2, END2, CURVE2}
    };
    private static final Parameter[] PARAMETERS = {
        new Parameter("MODE", "MODE", 0, 1, 0, 1, 1, "", false, "TONE", "DRUM"),
        new Parameter("TRANSPOSE", "TUNE", -480, 480, 0, 1, 10, "st", false),
        new Parameter("WIDTH", "WID", 0, 100, 35, 1, 1, "%", false),
        new Parameter("LEVEL", "LVL", 0, 100, 75, 1, 1, "%", false),
        new Parameter("ALGORITHM", "ALG", 0, 3, 0, 1, 1, "", false, "2OP", "SER", "PAR", "RING"),
        new Parameter("MOD 1 RATIO", "RAT1", 1250, 320000, 10000, 1250, 10000, "×", false),
        new Parameter("MOD 1 INDEX", "IDX1", 0, 1200, 100, 5, 100, "", false),
        new Parameter("FEEDBACK", "FDBK", 0, 90, 0, 1, 1, "%", false),
        new Parameter("MOD 2 RATIO", "RAT2", 1250, 320000, 20000, 1250, 10000, "×", false),
        new Parameter("MOD 2 INDEX", "IDX2", 0, 1200, 200, 5, 100, "", false),
        new Parameter("DETUNE", "DETN", 0, 300, 0, 1, 10, "ct", false),
        new Parameter("FM MIX", "MIX", 0, 100, 100, 1, 1, "%", false),
        new Parameter("FM CUTOFF", "CUTO", 20, 20000, 18000, 1, 1, "Hz", true),
        new Parameter("FM RESONANCE", "RES", 0, 85, 0, 1, 1, "%", false),
        new Parameter("DRIVE", "DRIV", 0, 100, 0, 1, 1, "%", false),
        new Parameter("BODY DECAY", "DEC", 10, 8000, 600, 1, 1, "ms", true),
        new Parameter("INDEX DECAY", "FDEC", 2, 4000, 120, 1, 1, "ms", true),
        new Parameter("PITCH SWEEP", "BEND", -480, 480, 240, 1, 10, "st", false),
        new Parameter("SWEEP TIME", "TIME", 1, 2000, 25, 1, 1, "ms", true),
        new Parameter("IMPACT", "HIT", 0, 100, 20, 1, 1, "%", false),
        new Parameter("NOISE", "NOIS", 0, 100, 0, 1, 1, "%", false),
        new Parameter("NOISE DECAY", "NDEC", 1, 4000, 70, 1, 1, "ms", true),
        new Parameter("HARDNESS", "HARD", 0, 100, 60, 1, 1, "%", false),
        new Parameter("HARMONICS", "HARM", -100, 100, 0, 1, 1, "%", false),
        new Parameter("MOD 1 ATTACK", "ATK1", 0, 4000, 0, 1, 1, "ms", false),
        new Parameter("MOD 1 DECAY", "DEC1", 0, 8000, 750, 1, 1, "ms", false),
        new Parameter("MOD 1 END", "END1", -1, 100, 35, 1, 1, "%", false),
        new Parameter("MOD 1 CURVE", "CRV1", 0, 2, 1, 1, 1, "", false, "LIN", "EXP", "LOG"),
        new Parameter("MOD 2 ATTACK", "ATK2", 0, 4000, 0, 1, 1, "ms", false),
        new Parameter("MOD 2 DECAY", "DEC2", 0, 8000, 1200, 1, 1, "ms", false),
        new Parameter("MOD 2 END", "END2", -1, 100, 20, 1, 1, "%", false),
        new Parameter("MOD 2 CURVE", "CRV2", 0, 2, 1, 1, 1, "", false, "LIN", "EXP", "LOG")
    };
    // Same applicability rules as s3g_thru_fm::applicable.
    private static boolean applicable(int field, IntUnaryOperator values) {
        int algorithm = values.applyAsInt(ALGORITHM);
        boolean drum = values.applyAsInt(MODE) == 1;
        if ((field == RATIO2 || field == INDEX2 || field >= ATTACK2) && algorithm == 0) return false;
        if (field == FM_DECAY)
            return usesIndexDecay(values, DECAY1, END1, drum) || (algorithm != 0 && usesIndexDecay(values, DECAY2, END2, drum));
        if (field >= DECAY && field <= HARDNESS && !drum) return false;
        if (field == SWEEP_TIME) return values.applyAsInt(BEND) != 0;
        if (field == NOISE_DECAY) return values.applyAsInt(NOISE) > 0;
        if (field == HARDNESS) return values.applyAsInt(IMPACT) > 0;
        return true;
    }

    private static boolean usesIndexDecay(IntUnaryOperator values, int decay, int end, boolean drum) {
        int level = values.applyAsInt(end);
        return values.applyAsInt(decay) == 0 && (level >= 0 ? level < 100 : drum);
    }

    static final TonePages DEFINITION = new TonePages(FIRST, PAGE_NAMES, PAGES, PARAMETERS,
        FullFmPatch::applicable, MODE, ALGORITHM, DECAY1, END1, DECAY2, END2, BEND, NOISE, IMPACT);

    static String display(int field, int value) {
        if ((field == END1 || field == END2) && value == -1) return "AUTO";
        if ((field == DECAY1 || field == DECAY2) && value == 0) return "INDEX";
        return DEFINITION.parameter(field).display(value);
    }

    private FullFmPatch() {}
}
