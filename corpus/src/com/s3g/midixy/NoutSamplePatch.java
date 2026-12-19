package com.s3g.midixy;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Locale;

final class NoutSamplePatch {
    enum Engine {
        // The first nine ordinals are used by projects through version 35.
        FORWARD("FORWARD"), REVERSE("REVERSE"), LOOP("LOOP"), CUTUPS("CUTUPS"),
        GRAINS("GRAINS"), WEAVE("WEAVE"), PULSAR("PULSAR"), TEXTURE("TEXTURE"), SPECTRAL("SPECTRAL"),
        SAMPLE("SAMPLE"), PRISM("PRISM"), MORPH("MORPH"), PARTIAL_TRAILS("PARTIAL TRAILS"), MOTION("MOTION"),
        WAVESETS("WAVESETS"), STOCHASTIC("STOCHASTIC"), FORMANT("FORMANT"),
        FREEZE("FREEZE"), RESIDUE("RESIDUE"), IMPRINT("IMPRINT"), TRAILS("TRAILS"), INTERLOCK("INTERLOCK"), RAKE("RAKE"), STRATA("STRATA"), FOLD("FOLD"), STIPPLE("STIPPLE"), ETCH("ETCH"), SPALL("SPALL"),
        SEAM("SEAM"), SHEAR("SHEAR"), DENDRITE("DENDRITE");

        final String label;
        Engine(String label) { this.label = label; }
        // These ordinals remain valid in previously saved patches.
        Engine supported() {
            switch (this) {
                case CUTUPS: return SAMPLE;
                case TEXTURE: return GRAINS;
                case SPECTRAL: case PRISM: case MORPH: case FREEZE: case IMPRINT:
                case INTERLOCK: case STRATA: return STIPPLE;
                case PARTIAL_TRAILS: case TRAILS: case RAKE: case FOLD: return ETCH;
                case RESIDUE: return SPALL;
                default: return this;
            }
         }
        boolean legacyDirect() { return ordinal() <= LOOP.ordinal(); }
        boolean points() { return ordinal() >= STIPPLE.ordinal() && ordinal() <= DENDRITE.ordinal(); }
        boolean timePlate() { return this == MOTION || this == WAVESETS || this == STOCHASTIC || this == FORMANT; }
        boolean overlap() {
            return this == GRAINS || this == WEAVE || this == PULSAR || timePlate();
        }
    }

    static final int PITCH = 0, SPREAD = 1, SIZE = 2, DENSITY = 3, JOIN = 4,
            SCATTER = 5, RANGE = 6, GROUP = 7, WIDTH = 8, MODE = 9;
    static final int PLAY = 10, VARIATION = 11, POSITION = 12, FIELD = 13, ORIGIN = 14, WINDOW = 15,
            PAN = 16, SPRAY = 17, BIAS = 18, PITCH_SPRAY = 19, REVERSE_CHANCE = 20,
            SIZE_VAR = 21, LEVEL_VAR = 22, JITTER = 23, PROCESS = 24, STRENGTH = 25, SKEW = 26,
            REGIONS = 27, ADVANCE = 28, QUALITY = 29, SCAN_RATE = 30, WEAVE_LENGTH = 31, LAYERS = 32,
            SHAPE = 33, EDGE = 34, PHASE = 35, SEED = 36, TEXTURE_RATE = 37, WRAP = 38, SCALE = 39,
            CUT_ORDER = 40, CUT_RATE = 41, GATE = 42, REPEATS = 43,
            PULSE_RATE = 44, FORM = 45, PULSE_WINDOW = 46, OMIT = 47, BURST = 48,
            PRISM_MODE = 49, BLUR = 50, DECAY = 51, TILT = 52, SMEAR = 53,
            MORPH_MODE = 54, AMPLITUDE = 55, FREQUENCY = 56, PARTNER = 57, OFFSET = 58, TEXTURE_SOURCE = 59, CELL_FADE = 60;
    static final int AMP_ATTACK = 61, AMP_DECAY = 62, AMP_SUSTAIN = 63, AMP_RELEASE = 64, AMP_CURVE = 65,
            FILTER_ATTACK = 66, FILTER_DECAY = 67, FILTER_SUSTAIN = 68, FILTER_RELEASE = 69, FILTER_CURVE = 70,
            FILTER_CUTOFF = 71, FILTER_RESONANCE = 72, FILTER_PEAK = 73, FILTER_AMOUNT = 74;
    static final int LEGACY_PARAMETERS = 5, EXTENDED_PARAMETERS = 10, DOMAIN_PARAMETERS = 60,
            CELL_FADE_PARAMETERS = 61, ENVELOPE_PARAMETERS = 75, TRAVEL_PARAMETERS = 78, PLATE_PARAMETERS = 91, DETAIL_PARAMETERS = 106, FIELD_PARAMETERS = 114, CONTACT_PARAMETERS = 120, POINT_PARAMETERS = 144, FIGURE_PARAMETERS = 168, WINDOW_PARAMETERS = 170, TIME_PARAMETERS = 171, PARAMETERS = 175;
    static final int REGISTER = 114, RAKE_WIDTH = 115, CROSSOVER = 116, UPPER_RATE = 117, FOLD_FLOOR = 118, FOLD_SPAN = 119;
    static final int SETS=120, CLUMP=121, SET_ORDER=122, SET_HOLD=123, RECAST=124, BLEED=125, POINT_FLOOR=126, CONTRAST=127;
    static final int CANDIDATES=128, CONTOUR=129, RANK_STEP=130, CHORD=131, RANK_GAP=132, HARMONIZE=133, DIVISOR=134, BEND=135;
    static final int SEAM_PARTNER=144, RELATION=145, TOLERANCE=146, COMPARE_DEPTH=147, PAIR_VOICES=148, PAIR_BIAS=149, PAIR_PULL=150, DRY_FLOOR=151;
    static final int FAN_BANDS=152, PIVOT=153, REACH=154, SLOPE=155, FAN_ORDER=156, FAN_SPREAD=157, FAN_CURVE=158, FAN_RESIDUAL=159;
    static final int PEAK_RANK=160, PARTNER_RANK=161, INTERVAL_SCALE=162, GROW_DIR=163, BRANCHES=164, GENERATIONS=165, GROW_SPACING=166, FALLOFF=167;
    static final int POINT_WINDOW=168, GRAIN_OVERLAP=169, FORMANT_OVERLAP=170;
    static final int STOCH_MODE=171, MUTATE_ORIGIN=172, EVOLVE=173, LISTEN=174;
    boolean mutates() { return engine == Engine.STOCHASTIC && values[STOCH_MODE] == 1; }

    private static final float[] GRAIN_FACTORS = {0, .5f, 1, 1.5f, 2, 3, 4};
    // Values 0–4 are the original Weave Layers patch and clip values.
    private static final float[] WEAVE_FACTORS = {0, 1, 2, 3, 4, .5f, 1.5f, 2.5f};
    static final int[] WEAVE_MENU_ORDER = {0, 5, 1, 6, 2, 7, 3, 4};
    private static final float[] FORMANT_FACTORS = {1, 1.5f, 2, 2.5f, 3};

    float grainOverlap() { return GRAIN_FACTORS[values[GRAIN_OVERLAP]]; }
    float weaveOverlap() { return WEAVE_FACTORS[values[LAYERS]]; }
    float formantOverlap() { return FORMANT_FACTORS[values[FORMANT_OVERLAP]]; }
    static final int LOOKBACK=136, POLARITY=137, CHANGE_GATE=138, BAND_WIDTH=139, SPLINTERS=140, SPACING=141, EROSION=142, BODY=143;
    static final int FIELD_MOTION = 106, TONE_NOISE = 107, ATTACK_THRU = 108, TONE_REJECT = 109,
            NOISE_GRAIN = 110, RESPONSE = 111, CARRIER = 112, TRANSFER = 113;
    static final int SPLICE = 78, SPLICE_WAIT = 79, MOTION_PATH = 80, MOTION_DRIVE = 81,
            PACKET = 82, CYCLES = 83, TIME_DEFORM = 84, AMP_DEFORM = 85, FORM_SHIFT = 86,
            PARTIAL_COUNT = 87, MATCH = 88, MOTOR_RATE = 89, MOTION_SPAN = 90;
    static final int PACKET_DUTY = 91, OUTER_RATE = 92, MOTOR_DEPTH = 93, SYMMETRY = 94,
            WAVE_ORDER = 95, WAVE_STRIDE = 96, WAVE_ADVANCE = 97, WAVE_PROCESS = 98,
            WALK_LAW = 99, WALK_MEMORY = 100, WALK_PULL = 101,
            PERIOD_SMOOTH = 102, EPOCH_ROUGH = 103, EPOCH_SUB = 104, EPOCH_TUNE = 105;
    static final int CELL_CLOCK = 75, AMP_SOURCE = 76, FREEZE_POSITION = 77;

    static final class Control {
        final String label, unit;
        final int min, max, initial;
        final String[] choices;

        Control(String label, int min, int max, int initial, String unit, String... choices) {
            this.label = label;
            this.min = min;
            this.max = max;
            this.initial = initial;
            this.unit = unit;
            this.choices = choices;
        }

        boolean discrete() { return choices.length != 0 || unit.equals("STEP") || unit.equals("PARTNER") || unit.equals("SOURCE"); }

        String display(int value) {
            if (choices.length > 0) return choices[value - min];
            if (unit.equals("PEAK")) return value == 0 ? "OFF" : value + " HZ";
            if (unit.equals("CUTOFF")) return value == max ? "OPEN" : value + " HZ";
            if (unit.equals("CURVE") && value == 0) return "LINEAR";
            if (unit.equals("CURVE")) return (value > 0 ? "+" : "") + value + " %";
            if (unit.equals("FREEZE")) return value < 0 ? "ORIGINAL" : value + " %";
            if (unit.equals("FADE")) return value == 0 ? "AUTO" : value + " MS";
            if (unit.equals("CHZ")) return value == 0 ? "BASE RATE" : String.format(Locale.ROOT, "%.2f HZ", value / 100f);
            if (unit.equals("MHZ")) return value == 0 ? "BASE RATE" : String.format(Locale.ROOT, "%.1f HZ", value / 10f);
            if (unit.equals("SOURCE")) return value == 0 ? "FIRST PLATE" : "CELL " + value;
            if (unit.equals("PARTNER")) return value < 0 ? "ADJACENT" : value == 0 ? "TIMBRE" : "CELL " + value;
            if (unit.equals("CUT")) return value == 0 ? "FOLLOW LENGTH" : String.format(Locale.ROOT, "%.1f HZ", value / 10f);
            if (unit.isEmpty() || discrete()) return Integer.toString(value);
            return value + " " + unit;
        }
    }

    private static Control slider(String label, int min, int max, int initial, String unit) {
        return new Control(label, min, max, initial, unit);
    }

    private static Control choices(String label, int initial, String... values) {
        return new Control(label, 0, values.length - 1, initial, "", values);
    }

    static final Control[] CONTROLS = {
        slider("PITCH", -24, 24, 0, "ST"), slider("SPREAD", 0, 100, 28, "%"),
        slider("SIZE", 8, 2000, 64, "MS"), slider("DENSITY", 1, 96, 26, "HZ"),
        slider("JOIN", 2, 64, 9, "MS"), slider("SCATTER", 0, 100, 25, "%"),
        slider("RANGE", 0, 24, 7, "ST"), slider("GROUP", 2, 8, 4, "STEP"),
        slider("STEREO", 0, 100, 50, "%"), choices("MODE", 0, "SPRAY", "GROUPED", "MOTIF", "ORNAMENT"),
        choices("PLAY", 0, "FORWARD", "REVERSE", "LOOP", "PING PONG"),
        choices("VARIATION", 0, "CELL", "CYCLE", "RANDOM", "NO REPEAT", "VELOCITY"),
        slider("POSITION", 0, 100, 0, "%"), slider("FIELD", 1, 100, 100, "%"),
        choices("ORIGIN", 2, "SCAN", "FREEZE", "CLOUD", "SLICE", "PAIR", "ATTACK", "BODY"),
        choices("WINDOW", 0, "CLASSIC", "PARZEN", "SINE", "HANN", "TRIANGLE", "GAUSSIAN", "BELL"),
        slider("STEREO", 0, 100, 0, "%"), slider("POSITION SPRAY", 0, 100, 0, "%"),
        choices("SPRAY BIAS", 1, "BEHIND", "AROUND", "AHEAD"), slider("PITCH SPRAY", 0, 24, 0, "ST"),
        slider("REVERSE", 0, 100, 0, "%"), slider("SIZE VAR", 0, 100, 0, "%"),
        slider("LEVEL VAR", 0, 100, 0, "%"), slider("TIME SCATTER", 0, 100, 0, "%"),
        choices("PROCESS", 0, "ORDINARY", "STUTTER", "SHRINK", "DOUBLETS", "SORTER"),
        slider("AMOUNT", 0, 100, 0, "%"), slider("SKEW", 5, 95, 50, "%"),
        slider("REGIONS", 1, 64, 8, "STEP"), choices("ADVANCE", 0, "SCAN", "PER EVENT"),
        choices("QUALITY", 2, "4", "12", "24"),
        slider("SCAN RATE", -400, 400, 100, "%"), slider("LENGTH", 250, 12000, 2400, "MS"),
        choices("OVERLAP", 0, "CLASSIC", "1×", "2×", "3×", "4×", "0.5×", "1.5×", "2.5×"),
        choices("SHAPE", 2, "BELL", "HANN", "TRIANGLE", "PLATEAU"),
        slider("EDGE", 5, 2000, 180, "MS"), slider("PHASE", 0, 100, 40, "%"),
        slider("SEED", 0, 9999, 0, "STEP"), slider("EVENT RATE", 0, 2400, 0, "CHZ"),
        choices("BOUNDARY", 0, "STOP", "LOOP"),
        choices("SCALE", 0, "CHROMATIC", "MAJOR", "MINOR", "MAJ PENTA", "MIN PENTA", "WHOLE TONE"),
        choices("ORDER", 0, "CLASSIC", "FORWARD", "REVERSE", "PING PONG", "RANDOM", "WALK", "RANDOM CYCLE"),
        slider("CUT RATE", 0, 640, 0, "CUT"), slider("GATE", 5, 100, 100, "%"),
        slider("REPEATS", 1, 16, 1, "STEP"),
        slider("PULSE RATE", 0, 20000, 0, "MHZ"), slider("FORM", 1, 2000, 180, "HZ"),
        choices("PULSE WINDOW", 0, "CLASSIC", "HANN", "BELL", "TAPER", "PERC", "REVERSE"),
        slider("OMIT", 0, 100, 0, "%"),
        choices("BURST", 0, "CONTINUOUS", "2:1", "3:1", "4:1", "1:1", "2:2", "3:3", "4:4", "8:8"),
        choices("MODE", 0, "SCAN", "FREEZE", "AMP HOLD", "FREQ HOLD", "ACCUMULATE", "EDGES"),
        slider("BLUR", 0, 2000, 65, "MS"), slider("DECAY", 50, 20000, 1600, "MS"),
        slider("TILT", -100, 100, 0, "%"), slider("SMEAR", 0, 100, 0, "%"),
        choices("MODE", 0, "MORPH", "IMPRINT", "CARVE"), slider("AMPLITUDE", 0, 100, 50, "%"),
        slider("FREQUENCY", 0, 100, 35, "%"), slider("PARTNER", -1, 128, 0, "PARTNER"),
        slider("OFFSET", -100, 100, 0, "%"), choices("REGION MAP", 0, "CORPUS CELL", "EQUAL"),
        slider("CELL FADE", 0, 500, 0, "FADE"),
        slider("ATTACK", 0, 5000, 0, "MS"), slider("DECAY", 0, 5000, 0, "MS"),
        slider("SUSTAIN", 0, 100, 100, "%"), slider("RELEASE", 0, 5000, 0, "MS"),
        slider("ATTACK CURVE", -100, 100, 0, "CURVE"),
        slider("ATTACK", 0, 5000, 0, "MS"), slider("DECAY", 0, 5000, 100, "MS"),
        slider("SUSTAIN", 0, 100, 0, "%"), slider("RELEASE", 0, 5000, 0, "MS"),
        slider("ATTACK CURVE", -100, 100, 0, "CURVE"),
        slider("CUTOFF", 40, 20000, 20000, "CUTOFF"), slider("RESONANCE", 0, 100, 0, "%"),
        slider("PEAK CUTOFF", 0, 20000, 0, "PEAK"), slider("ENV AMOUNT", -100, 100, 0, "%"),
        choices("CELL CLOCK", 0, "RETRIGGER", "CONTINUE"), choices("AMP SOURCE", 0, "MANUAL", "EDGE"),
        slider("POSITION", -1, 100, -1, "FREEZE"),
        choices("SPLICE", 0, "IMMEDIATE", "NEXT ATTACK", "NEXT BODY"), slider("MAX WAIT", 0, 250, 80, "MS"),
        choices("PATH", 1, "HOVER", "MOVING LOOP", "ZIGZAG", "DRUNK", "REVERSE", "MIRROR"),
        choices("DRIVE", 0, "CLOCK", "GESTURE"), choices("SOUND", 0, "CONTINUOUS", "MOTOR", "PACKETS"),
        slider("CYCLES", 1, 32, 3, "STEP"), slider("TIME DEFORM", 0, 100, 45, "%"),
        slider("AMP DEFORM", 0, 100, 30, "%"), slider("FORMANT SHIFT", -24, 24, 0, "ST"),
        slider("PARTIALS", 1, 16, 8, "STEP"), slider("MATCH", 1, 24, 3, "ST"),
        slider("MOTOR RATE", 1, 64, 8, "HZ"), slider("WINDOW", 8, 500, 65, "MS"),
        slider("DUTY", 2, 98, 75, "%"), slider("OUTER RATE", 1, 200, 10, "MHZ"),
        slider("MOTOR DEPTH", 0, 100, 0, "%"), slider("SYMMETRY", 5, 95, 50, "%"),
        choices("CYCLE ORDER", 0, "FORWARD", "REVERSE", "PENDULUM", "SHUFFLE"),
        slider("STRIDE", 1, 8, 1, "STEP"), choices("ADVANCE", 0, "STRETCH", "PRESERVE", "HOLD"),
        choices("PROCESS", 0, "REPEAT", "CYCLE REVERSE", "ALTERNATE REVERSE", "INTERPOLATE", "TELESCOPE"),
        choices("WALK LAW", 0, "UNIFORM", "SMOOTH", "WIDE"), slider("MEMORY", 0, 100, 0, "%"),
        slider("PULL", 0, 100, 0, "%"), slider("PERIOD SMOOTH", 0, 150, 0, "MS"),
        slider("ROUGHNESS", 0, 100, 0, "%"), slider("SUB EMPHASIS", 0, 100, 0, "%"),
        slider("TUNE TO C4", 0, 100, 0, "%"),
        slider("MOTION", 0, 200, 0, "%"), slider("TONE / NOISE", 0, 100, 50, "%"),
        slider("ATTACK THRU", 0, 100, 0, "%"), slider("TONE REJECT", 0, 100, 100, "%"),
        slider("NOISE GRAIN", 0, 100, 20, "%"), slider("RESPONSE", 4, 500, 22, "MS"),
        slider("SOURCE", 0, 128, 0, "SOURCE"), slider("DEPTH", 0, 100, 100, "%"),
        slider("REGISTER", 0, 100, 50, "%"), slider("WIDTH", 1, 100, 24, "%"),
        slider("CROSSOVER", 80, 8000, 900, "HZ"), slider("UPPER RATE", 0, 200, 25, "%"),
        slider("FLOOR", 80, 6000, 350, "HZ"), slider("SPAN", 3, 48, 19, "ST"),
        slider("SETS",2,12,4,"STEP"), slider("CLUMP",1,16,3,"BINS"), choices("SET ORDER",0,"UP","DOWN","BOUNCE","SHUFFLE"),
        slider("SET HOLD",1,8,1,"GRAINS"), slider("RECAST",0,100,75,"%"), slider("BLEED",0,80,5,"%"),
        slider("FLOOR",-72,-6,-54,"DB"), slider("CONTRAST",0,100,25,"%"),
        slider("CANDIDATES",1,16,8,"STEP"), choices("CONTOUR",2,"UP","DOWN","BOUNCE","SHUFFLE"),
        slider("RANK STEP",1,7,1,"STEP"), slider("CHORD",1,4,1,"PEAKS"), slider("RANK GAP",1,7,2,"STEP"),
        slider("HARMONIZE",0,100,0,"%"), slider("DIVISOR",1,8,2,"STEP"), slider("BEND",-24,24,0,"ST"),
        slider("LOOKBACK",5,500,65,"MS"), choices("POLARITY",0,"RISE","FALL","BOTH"),
        slider("CHANGE GATE",0,95,8,"%"), slider("BANDWIDTH",10,200,60,"%"),
        slider("SPLINTERS",1,6,3,"STEP"), slider("SPACING",5,90,23,"MS"),
        slider("EROSION",0,100,40,"%"), slider("BODY",0,100,18,"%"),
        slider("PARTNER",-1,128,-1,"PARTNER"), choices("RELATION",0,"COMMON","DIFFERENCE","ALTERNATE"),
        slider("TOLERANCE",10,1200,180,"CENTS"), slider("DEPTH",0,100,85,"%"),
        slider("VOICES",1,12,5,"STEP"), slider("BIAS",0,100,35,"%"), slider("PULL",0,100,45,"%"), slider("DRY FLOOR",0,100,18,"%"),
        slider("BANDS",2,6,4,"STEP"), slider("PIVOT",65,8000,850,"HZ"), slider("REACH",0,900,220,"MS"),
        slider("SLOPE",-100,100,75,"%"), choices("ORDER",0,"LOW FIRST","HIGH FIRST","OUTSIDE IN"),
        slider("SPREAD",0,250,80,"MS"), slider("CURVE",-100,100,0,"%"), slider("RESIDUAL",0,100,50,"%"),
        slider("PEAK RANK",1,16,1,"STEP"), slider("PARTNER RANK",1,16,2,"STEP"),
        slider("INTERVAL SCALE",0,200,70,"%"), choices("DIRECTION",2,"UP","DOWN","ALTERNATE"),
        slider("BRANCHES",1,3,2,"STEP"), slider("DEPTH",0,5,2,"STEP"), slider("SPACING",8,180,45,"MS"), slider("FALLOFF",0,100,36,"%"),
        choices("WINDOW",0,"HANN","SINE","TRIANGLE","TUKEY","PERC","REVERSE"),
        choices("OVERLAP",0,"FREE","0.5×","1×","1.5×","2×","3×","4×"),
        choices("OVERLAP",2,"1×","1.5×","2×","2.5×","3×"),
        choices("MODE",0,"WALK","MUTATE"), choices("ORIGIN",1,"ATTACK","BODY"),
        slider("EVOLVE",0,32,4,"HZ"), slider("LISTEN",0,100,0,"%")
    };

    static final Engine[] TIME = {Engine.SAMPLE, Engine.GRAINS, Engine.WEAVE, Engine.PULSAR, Engine.MOTION, Engine.WAVESETS, Engine.STOCHASTIC, Engine.FORMANT};
    static final Engine[] SPECTRAL = {Engine.STIPPLE, Engine.ETCH, Engine.SPALL, Engine.SEAM, Engine.SHEAR, Engine.DENDRITE};
    static final NoutSamplePatch SAMPLE = defaults(Engine.SAMPLE);
    static final NoutSamplePatch GRAIN = defaults(Engine.GRAINS);
    static final NoutSamplePatch STIPPLE = defaults(Engine.STIPPLE);
    final Engine engine;
    final int[] values;
    final float ratio;
    final boolean glidePitch;
    private final float[] currentValues;

    private NoutSamplePatch(Engine engine, int[] values, float[] currentValues, boolean glidePitch) {
        this.engine = engine;
        this.values = values;
        this.currentValues = currentValues;
        this.glidePitch = glidePitch;
        ratio = (float) Math.pow(2, value(PITCH) / 12.0);
    }

    static NoutSamplePatch defaults(Engine engine) {
        engine = engine.supported();
        int[] values = new int[PARAMETERS];
        for (int i = 0; i < values.length; i++) values[i] = CONTROLS[i].initial;
        switch (engine) {
            case STIPPLE: values[DENSITY]=10; values[SIZE]=32; break;
            case ETCH: values[DENSITY]=7; values[SIZE]=55; break;
            case SEAM: values[DENSITY]=9; values[SIZE]=38; break;
            case SHEAR: values[DENSITY]=4; values[SIZE]=28; break;
            case DENDRITE: values[DENSITY]=3; values[SIZE]=30; break;
            case SPALL: values[DENSITY]=5; values[SIZE]=17; break;
            case SAMPLE: values[SPREAD] = 20; values[SIZE] = 85; values[DENSITY] = 24; break;
            case WEAVE: values[LAYERS] = 3; values[PAN] = 65; values[ORIGIN] = 0; break;
            case WAVESETS: values[REPEATS] = 3; break;
            case PULSAR: values[PULSE_RATE] = 520; values[PULSE_WINDOW] = 1; break;
            default: break;
        }
        return new NoutSamplePatch(engine, values, null, false);
    }

    boolean continueClock() { return (engine == Engine.PULSAR || engine == Engine.WEAVE || engine == Engine.MOTION) && values[CELL_CLOCK] == 1; }

    boolean pairedGrains() { return (engine == Engine.GRAINS || engine == Engine.WEAVE) && values[ORIGIN] == 4; }
    int partnerChoice() { return values[engine == Engine.SEAM ? SEAM_PARTNER : PARTNER]; }
    boolean usesPartner() { return engine == Engine.SEAM || pairedGrains(); }

    float value(int parameter) {
        return currentValues == null ? values[parameter] : currentValues[parameter];
    }

    NoutSamplePatch forPlayback(float[] settings, boolean glide, NoutSamplePatch last) {
        if (last != null && last.engine == engine && last.glidePitch == glide
                && Arrays.equals(settings, last.currentValues)) return last;
        int[] rounded = new int[settings.length];
        for (int p = 0; p < rounded.length; p++) rounded[p] = Math.round(settings[p]);
        return new NoutSamplePatch(engine, rounded, settings.clone(), glide);
    }

    NoutSamplePatch with(int parameter, int value) {
        if (values[parameter] == value) return this;
        int[] next = values.clone();
        next[parameter] = value;
        return new NoutSamplePatch(engine, next, null, false);
    }

    NoutSamplePatch engine(Engine next) {
        if (next.legacyDirect()) return engine(Engine.SAMPLE).with(PLAY, next.ordinal()).with(VARIATION, 3);
        return next == engine ? this : engineDefaults(next);
    }

    NoutSamplePatch engineDefaults(Engine next) {
        next = next.supported();
        int[] settings = defaults(next).values;
        for (int shared : new int[]{PITCH, SPREAD, JOIN, CELL_FADE}) settings[shared] = values[shared];
        System.arraycopy(values, AMP_ATTACK, settings, AMP_ATTACK, ENVELOPE_PARAMETERS - AMP_ATTACK);
        return new NoutSamplePatch(next, settings, null, false);
    }

    boolean same(NoutSamplePatch other) {
        return engine == other.engine && Arrays.equals(values, other.values);
    }

    void write(DataOutputStream out) throws IOException {
        write(out, PARAMETERS);
    }

    void write(DataOutputStream out, int count) throws IOException {
        out.writeByte(engine.ordinal());
        for (int i = 0; i < count; i++) out.writeShort(values[i]);
    }

    static NoutSamplePatch read(DataInputStream in, int parameters) throws IOException {
        int type = in.readUnsignedByte();
        if (type >= Engine.values().length || parameters < DOMAIN_PARAMETERS && type > Engine.SPECTRAL.ordinal())
            throw new IOException("Invalid engine");
        Engine engine = Engine.values()[type];
        int[] values = defaults(engine).values;
        for (int i = 0; i < parameters; i++) {
            values[i] = in.readShort();
            if (values[i] < CONTROLS[i].min || values[i] > CONTROLS[i].max)
                throw new IOException("Invalid engine setting");
        }
        if (engine != engine.supported() && engine.supported().points()) {
            NoutSamplePatch source = new NoutSamplePatch(engine, values, null, false);
            NoutSamplePatch replacement = source.engineDefaults(engine.supported());
            if (parameters > POSITION) replacement = replacement.with(POSITION, values[POSITION]);
            if (engine == Engine.SPECTRAL) {
                replacement = replacement.with(SIZE, Math.max(8, Math.min(240, values[SIZE])))
                        .with(DENSITY, Math.max(1, Math.min(40, values[DENSITY])));
            }
            return replacement;
        }
        if (engine.legacyDirect()) {
            values[PLAY] = engine.ordinal();
            values[VARIATION] = 3;
            engine = Engine.SAMPLE;
        }
        if (parameters < DOMAIN_PARAMETERS) {
            if (engine == Engine.WEAVE) {
                values[LAYERS] = 0;
                values[ORIGIN] = 2;
                values[PAN] = 0;
            }
            if (engine == Engine.PULSAR) {
                values[PULSE_RATE] = 0;
                values[PULSE_WINDOW] = 0;
            }
            if (engine == Engine.TEXTURE) {
                values[SEED] = 0;
                values[WRAP] = 0;
            }
        }
        return new NoutSamplePatch(engine.supported(), values, null, false);
    }
}
