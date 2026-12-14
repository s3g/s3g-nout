package com.s3g.midixy;

import com.s3g.midixy.TonePages.Parameter;
import java.util.function.IntUnaryOperator;

/** Thru's 32 RESON parameters in DSP order, followed by overlap compression. */
final class FullResonPatch {
    static final int FIRST = FullFmPatch.FIRST + FullFmPatch.COUNT;
    static final int MODE = FIRST + 0, TUNE = FIRST + 1, WIDTH = FIRST + 2, LEVEL = FIRST + 3,
        MODEL = FIRST + 4, DECAY = FIRST + 5, BRIGHTNESS = FIRST + 6, DAMPING = FIRST + 7,
        STRETCH = FIRST + 8, INHARMONIC = FIRST + 9, MASS = FIRST + 10, BEND = FIRST + 11,
        SWEEP = FIRST + 12, NOISE = FIRST + 13, NOISE_DECAY = FIRST + 14, COLOR = FIRST + 15,
        HIT = FIRST + 16, HARDNESS = FIRST + 17, HIT_DECAY = FIRST + 18, PUNCH = FIRST + 19,
        POSITION = FIRST + 20, COUPLING = FIRST + 21, DETUNE = FIRST + 22, SEED = FIRST + 23,
        DRIVE = FIRST + 24, CLIP = FIRST + 25, BIAS = FIRST + 26, SAG = FIRST + 27,
        RECOVERY = FIRST + 28, TONE = FIRST + 29, MIX = FIRST + 30, OUTPUT = FIRST + 31,
        DENSITY = FIRST + 32;
    static final int COUNT = 33;
    private static final String[] PAGE_NAMES = {"MAIN", "BODY", "HIT", "DRIVE", "OUTPUT"};
    private static final int[][] PAGES = {
        {MODE, TUNE, WIDTH, LEVEL, MODEL, DECAY, BRIGHTNESS, DAMPING},
        {STRETCH, INHARMONIC, MASS, BEND, SWEEP, NOISE, NOISE_DECAY, COLOR},
        {HIT, HARDNESS, HIT_DECAY, PUNCH, POSITION, COUPLING, DETUNE, SEED},
        {DRIVE, CLIP, BIAS, SAG, RECOVERY},
        {TONE, MIX, OUTPUT, DENSITY}
    };
    private static final Parameter[] PARAMETERS = {
        new Parameter("MODE", "MODE", 0, 1, 0, 1, 1, "", false, "TONE", "HIT"),
        new Parameter("TRANSPOSE", "TUNE", -480, 480, 0, 1, 10, "st", false),
        new Parameter("WIDTH", "WID", 0, 100, 30, 1, 1, "%", false),
        new Parameter("LEVEL", "LVL", 0, 100, 80, 1, 1, "%", false),
        new Parameter("BODY", "BODY", 0, 7, 0, 1, 1, "", false, "OPEN", "KICK", "SNARE", "TOM", "BELL", "HAT", "CRASH", "CONTRABASS"),
        new Parameter("RING DECAY", "DEC", 10, 8000, 1000, 1, 1, "ms", false),
        new Parameter("BRIGHTNESS", "BRGT", 0, 100, 55, 1, 1, "%", false),
        new Parameter("DAMPING", "DAMP", 0, 100, 35, 1, 1, "%", false),
        new Parameter("STRETCH", "STRC", 50, 200, 100, 1, 100, "×", false),
        new Parameter("INHARMONIC", "INHR", 0, 100, 100, 1, 1, "%", false),
        new Parameter("MASS", "MASS", 0, 100, 50, 1, 1, "%", false),
        new Parameter("PITCH SWEEP", "BEND", -480, 480, 0, 1, 10, "st", false),
        new Parameter("SWEEP TIME", "TIME", 1, 2000, 25, 1, 1, "ms", false),
        new Parameter("BODY NOISE", "NOIS", 0, 100, 0, 1, 1, "%", false),
        new Parameter("NOISE DECAY", "NDEC", 1, 4000, 120, 1, 1, "ms", false),
        new Parameter("NOISE COLOR", "COLR", 0, 100, 50, 1, 1, "%", false),
        new Parameter("STRIKE", "HIT", 0, 100, 10, 1, 1, "%", false),
        new Parameter("HARDNESS", "HARD", 0, 100, 60, 1, 1, "%", false),
        new Parameter("STRIKE DECAY", "HDEC", 2, 1000, 40, 1, 10, "ms", false),
        new Parameter("PUNCH", "PNCH", 0, 100, 35, 1, 1, "%", false),
        new Parameter("STRIKE POSITION", "SPOT", 0, 100, 20, 1, 1, "%", false),
        new Parameter("COUPLING", "COUP", 0, 100, 10, 1, 1, "%", false),
        new Parameter("DETUNE", "DETN", 0, 300, 0, 1, 10, "ct", false),
        new Parameter("SEED", "SEED", 0, 65535, 1, 1, 1, "", false),
        new Parameter("DRIVE", "DRIV", 0, 100, 0, 1, 1, "%", false),
        new Parameter("CLIP", "CLIP", 0, 100, 20, 1, 1, "%", false),
        new Parameter("BIAS", "BIAS", -100, 100, 0, 1, 1, "%", false),
        new Parameter("SAG", "SAG", 0, 100, 15, 1, 1, "%", false),
        new Parameter("SAG RECOVERY", "REC", 5, 500, 80, 1, 1, "ms", false),
        new Parameter("DRIVE LOW PASS", "TONE", 200, 20000, 20000, 1, 1, "Hz", true),
        new Parameter("DRIVE MIX", "MIX", 0, 100, 100, 1, 1, "%", false),
        new Parameter("DRIVE OUTPUT", "OUT", -180, 120, 0, 5, 10, "dB", false),
        new Parameter("DENSITY", "DENS", 0, 100, 0, 1, 1, "%", false)
    };
    // Same applicability rules as s3g_thru_reson::applicable.
    private static boolean applicable(int field, IntUnaryOperator values) {
        boolean hitMode = values.applyAsInt(MODE) == 1;
        if (field == BEND) return hitMode;
        if (field == SWEEP) return hitMode && values.applyAsInt(BEND) != 0;
        if (field == COLOR || field == NOISE_DECAY)
            return values.applyAsInt(NOISE) > 0 && (field != NOISE_DECAY || hitMode);
        if (field == HARDNESS || field == HIT_DECAY) return values.applyAsInt(HIT) > 0;
        if (field >= CLIP && field <= RECOVERY)
            return values.applyAsInt(DRIVE) > 0 && (field != RECOVERY || values.applyAsInt(SAG) > 0);
        return true;
    }

    static final TonePages DEFINITION = new TonePages(FIRST, PAGE_NAMES, PAGES, PARAMETERS, FullResonPatch::applicable, MODE, BEND, NOISE, HIT, DRIVE, SAG);

    private FullResonPatch() {}
}
