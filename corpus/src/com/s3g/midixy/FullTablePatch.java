package com.s3g.midixy;

import com.s3g.midixy.TonePages.Parameter;
import java.util.function.IntUnaryOperator;

/** The 40 TABLE controls use Thru's field order and fixed-point storage. */
final class FullTablePatch {
    static final int FIRST = FullResonPatch.FIRST + FullResonPatch.COUNT;
    static final int TYPE = FIRST + 0, TUNE = FIRST + 1, WIDTH = FIRST + 2, LEVEL = FIRST + 3,
        ART = FIRST + 4, DECAY = FIRST + 5, NOISE = FIRST + 6, DRIVE = FIRST + 7,
        SHAPE = FIRST + 8, PULSE = FIRST + 9, DETUNE = FIRST + 10, SUB = FIRST + 11,
        CUTOFF = FIRST + 12, RESONANCE = FIRST + 13, POINTS = FIRST + 14, EVOLUTION = FIRST + 15,
        CURVE = FIRST + 16, DRIFT = FIRST + 17, DRIFT_RATE = FIRST + 18, DYNAMICS = FIRST + 19,
        SEED = FIRST + 20, MODEL = FIRST + 21, BANK_A = FIRST + 22, POS_A = FIRST + 23,
        BANK_B = FIRST + 24, POS_B = FIRST + 25, BLEND = FIRST + 26, RATIO = FIRST + 27,
        FM = FIRST + 28, WT_DETUNE = FIRST + 29, BEND = FIRST + 30, PITCH_DECAY = FIRST + 31,
        SCAN = FIRST + 32, SCAN_DECAY = FIRST + 33, WT_SUB = FIRST + 34, IMPACT = FIRST + 35,
        NOISE_DECAY = FIRST + 36, COLOR = FIRST + 37, TONE = FIRST + 38, COMPRESSION = FIRST + 39;
    static final int COUNT = 40;
    private static final String[] PAGE_NAMES = {"MAIN", "WAVE", "SPLINE", "DRUM OSC", "DRUM HIT", "DRUM COLOR"};
    private static final int[][] PAGES = {
        {TYPE, TUNE, WIDTH, LEVEL, ART, DECAY, NOISE, DRIVE},
        {SHAPE, PULSE, DETUNE, SUB, CUTOFF, RESONANCE},
        {POINTS, EVOLUTION, CURVE, DRIFT, DRIFT_RATE, DYNAMICS, SEED},
        {MODEL, BANK_A, POS_A, BANK_B, POS_B, BLEND, RATIO, FM},
        {BEND, PITCH_DECAY, SCAN, SCAN_DECAY, WT_SUB, IMPACT, NOISE_DECAY, COLOR},
        {WT_DETUNE, TONE, COMPRESSION}
    };
    private static final Parameter[] PARAMETERS = {
        new Parameter("TYPE", "TYPE", 0, 2, 0, 1, 1, "", false, "WAVE", "SPLINE", "WT DRUM"),
        new Parameter("TRANSPOSE", "TUNE", -480, 480, 0, 1, 10, "st", false),
        new Parameter("WIDTH", "WID", 0, 100, 40, 1, 1, "%", false),
        new Parameter("LEVEL", "LVL", 0, 100, 75, 1, 1, "%", false),
        new Parameter("ARTICULATION", "ART", 0, 1, 0, 1, 1, "", false, "TONE", "HIT"),
        new Parameter("HIT DECAY", "DEC", 10, 12000, 650, 1, 1, "ms", true),
        new Parameter("NOISE", "NOIS", 0, 100, 0, 1, 1, "%", false),
        new Parameter("DRIVE", "DRIV", 0, 100, 0, 1, 1, "%", false),
        new Parameter("SHAPE", "SHAP", 0, 3, 0, 1, 1, "", false, "SINE", "TRI", "SAW", "SQR"),
        new Parameter("PULSE WIDTH", "PW", 50, 950, 500, 1, 10, "%", false),
        new Parameter("DETUNE", "DET", 0, 500, 0, 1, 10, "ct", false),
        new Parameter("SUB", "SUB", 0, 100, 0, 1, 1, "%", false),
        new Parameter("CUTOFF", "CUT", 20, 20000, 18000, 1, 1, "Hz", true),
        new Parameter("RESONANCE", "RES", 0, 95, 0, 1, 1, "%", false),
        new Parameter("POINTS", "PTS", 10, 320, 40, 1, 10, "", false),
        new Parameter("EVOLUTION", "EVOL", 10, 40960, 160, 1, 10, "", true),
        new Parameter("CURVATURE", "CURV", 0, 100, 100, 1, 1, "%", false),
        new Parameter("PITCH DRIFT", "DRFT", 0, 1200, 15, 1, 100, "st", false),
        new Parameter("DRIFT TIME", "RATE", 1, 1000, 100, 1, 1, "ms", true),
        new Parameter("DYNAMICS", "DYN", 0, 100, 20, 1, 1, "%", false),
        new Parameter("SEED", "SEED", 0, 65535, 1, 1, 1, "", false),
        new Parameter("DRUM START", "MODL", 0, 5, 0, 1, 1, "", false, "KICK", "SNARE", "TOM", "HAT", "CLAP", "METAL"),
        new Parameter("BANK A", "BNKA", 0, 7, 0, 1, 1, "", false, "SINE", "ROUND", "SAW", "ODD", "METAL", "FORM", "HOLLOW", "GLASS"),
        new Parameter("POSITION A", "POSA", 0, 100, 0, 1, 1, "%", false),
        new Parameter("BANK B", "BNKB", 0, 7, 1, 1, 1, "", false, "SINE", "ROUND", "SAW", "ODD", "METAL", "FORM", "HOLLOW", "GLASS"),
        new Parameter("POSITION B", "POSB", 0, 100, 25, 1, 1, "%", false),
        new Parameter("BLEND", "BLND", 0, 100, 15, 1, 1, "%", false),
        new Parameter("RATIO", "RATI", 1250, 160000, 10000, 100, 10000, "×", true),
        new Parameter("PHASE MOD", "FM", 0, 100, 0, 1, 1, "%", false),
        new Parameter("DETUNE", "DET", 0, 500, 0, 1, 10, "ct", false),
        new Parameter("PITCH SWEEP", "BEND", -480, 480, 240, 1, 10, "st", false),
        new Parameter("PITCH TIME", "PDEC", 10, 20000, 300, 1, 10, "ms", true),
        new Parameter("TABLE SWEEP", "SCAN", -100, 100, 30, 1, 1, "%", false),
        new Parameter("SWEEP TIME", "SDEC", 10, 40000, 600, 1, 10, "ms", true),
        new Parameter("SUB", "SUB", 0, 100, 35, 1, 1, "%", false),
        new Parameter("IMPACT", "IMPT", 0, 100, 25, 1, 1, "%", false),
        new Parameter("NOISE DECAY", "NDEC", 10, 40000, 400, 1, 10, "ms", true),
        new Parameter("NOISE COLOR", "COLR", 0, 3, 0, 1, 1, "", false, "WHITE", "PINK", "HP", "METAL"),
        new Parameter("BRIGHTNESS", "TONE", 0, 100, 65, 1, 1, "%", false),
        new Parameter("COMPRESSION", "COMP", 0, 100, 10, 1, 1, "%", false)
    };
    // Same applicability rules as s3g_thru_table::applicable.
    private static boolean applicable(int field, IntUnaryOperator values) {
        int type = values.applyAsInt(TYPE);
        if (field == DECAY) return values.applyAsInt(ART) != 0;
        if (field < SHAPE) return true;
        if (field < POINTS) return type == 0 && (field != PULSE || values.applyAsInt(SHAPE) == 3);
        if (field < MODEL) return type == 1;
        return type == 2 && ((field != NOISE_DECAY && field != COLOR) || values.applyAsInt(NOISE) > 0);
    }

    static final TonePages DEFINITION = new TonePages(FIRST, PAGE_NAMES, PAGES, PARAMETERS, FullTablePatch::applicable, TYPE, ART, SHAPE, NOISE);

    // From s3g_thru_table::start, expressed in the same units as the editor.
    private static final int[] START_FIELDS = {
        DECAY, NOISE, BANK_A, POS_A, BANK_B, POS_B, BLEND, RATIO, FM,
        BEND, PITCH_DECAY, SCAN, SCAN_DECAY, WT_SUB, IMPACT, NOISE_DECAY, TONE, COMPRESSION
    };
    private static final int[][] STARTS = {
        {650, 0, 0, 0, 1, 25, 15, 10000, 0, 240, 300, 30, 600, 35, 25, 400, 65, 10},
        {240, 65, 2, 30, 3, 60, 35, 15000, 12, 120, 180, 50, 450, 5, 40, 1400, 85, 20},
        {550, 3, 1, 20, 0, 0, 15, 15000, 8, 120, 600, 35, 1000, 25, 25, 400, 70, 10},
        {90, 70, 4, 70, 7, 80, 50, 37000, 25, 70, 120, 30, 350, 0, 35, 700, 90, 10},
        {200, 85, 2, 50, 4, 80, 35, 17000, 10, 30, 120, 30, 400, 0, 35, 1000, 90, 15},
        {1800, 20, 4, 80, 7, 70, 50, 27100, 45, 50, 400, 60, 4000, 5, 30, 1600, 75, 20}
    };

    static boolean contains(int field) { return field >= FIRST && field < FIRST + COUNT; }

    static int drumStartValue(int model, int field, int base) {
        if (field == TYPE) return 2;
        if (field == ART) return 1;
        if (field == MODEL) return model;
        if (field == COLOR) return model == 3 ? 3 : 0;
        for (int i = 0; i < START_FIELDS.length; ++i)
            if (START_FIELDS[i] == field) return STARTS[model][i];
        return base;
    }

    static int[] drumStart(int model) {
        int[] changes = new int[2 * (START_FIELDS.length + 4)];
        changes[0] = TYPE;
        changes[1] = 2;
        changes[2] = ART;
        changes[3] = 1;
        changes[4] = MODEL;
        changes[5] = model;
        changes[6] = COLOR;
        changes[7] = model == 3 ? 3 : 0;
        for (int i = 0; i < START_FIELDS.length; ++i) {
            changes[8 + 2 * i] = START_FIELDS[i];
            changes[9 + 2 * i] = STARTS[model][i];
        }
        return changes;
    }

    static void edit(int[] patch, int offset, int field, int value) {
        Parameter param = DEFINITION.parameter(field);
        int index = offset + field - FIRST;
        int clamped = Math.max(param.min, Math.min(param.max, value));
        if (field == MODEL) {
            int[] start = drumStart(clamped);
            for (int i = 0; i < start.length; i += 2)
                patch[offset + start[i] - FIRST] = start[i + 1];
        } else {
            if (field == TYPE && clamped != patch[index]) patch[offset + ART - FIRST] = clamped == 2 ? 1 : 0;
            patch[index] = clamped;
        }
    }

    private FullTablePatch() {}
}
