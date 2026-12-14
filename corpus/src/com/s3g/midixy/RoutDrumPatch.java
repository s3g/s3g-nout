package com.s3g.midixy;

import java.util.Locale;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/** Immutable tone and envelope settings. Voices take a patch snapshot at each strike. */
final class RoutDrumPatch {
    static final class Parameter {
        final String label, unit;
        final int min, max;
        final String[] choices;
        final TonePages.Parameter full;

        Parameter(String label, int min, int max, String unit) {
            this.label = label; this.min = min; this.max = max; this.unit = unit;
            choices = null;
            full = null;
        }

        Parameter(String label, String... choices) {
            this.label = label; this.choices = choices;
            min = 0; max = choices.length - 1; unit = "";
            full = null;
        }

        Parameter(TonePages.Parameter full) {
            this.full = full;
            label = full.label;
            unit = full.unit;
            min = full.min;
            max = full.max;
            choices = full.choices.length == 0 ? null : full.choices;
        }

        String value(int value) {
            if (full != null) return full.display(value).toUpperCase(Locale.ROOT);
            return choices == null ? String.format(Locale.US, "%d%s", value, unit) : choices[value];
        }
    }

    static final int GATE = 4, TUNE = 5, FILTER = 6;
    static final int CUTOFF = FILTER + 4, RESONANCE = FILTER + 5;
    static final int PEAK = FILTER + 6, AMOUNT = FILTER + 7;
    private static final int LEGACY_SHAPE_FIELDS = AMOUNT + 1;
    static final int AMP_ATTACK_CURVE = LEGACY_SHAPE_FIELDS, FILTER_ATTACK_CURVE = AMP_ATTACK_CURVE + 1;
    static final Parameter[] SHAPE = {
        new Parameter("ATTACK", 1, 500, " MS"), new Parameter("DECAY", 0, 4000, " MS"),
        new Parameter("SUSTAIN", 0, 100, "%"), new Parameter("RELEASE", 1, 4000, " MS"),
        new Parameter("GATE", 1, 30000, " MS"), new Parameter("TUNE", -24, 24, " ST"),
        new Parameter("ATTACK", 0, 1000, " MS"), new Parameter("DECAY", 0, 4000, " MS"),
        new Parameter("SUSTAIN", 0, 100, "%"), new Parameter("RELEASE", 0, 4000, " MS"),
        new Parameter("CUTOFF", 40, 20000, " HZ"), new Parameter("RESONANCE", 0, 100, "%"),
        new Parameter("PEAK CUTOFF", 0, 20000, " HZ"), new Parameter("ENV AMOUNT", -100, 100, "%"),
        new Parameter("ATTACK CURVE", -100, 100, "%"), new Parameter("ATTACK CURVE", -100, 100, "%")
    };

    enum Engine {
        FM("FM LITE",
            new Parameter("BEND", -48, 48, " ST"), new Parameter("SWEEP", 1, 1000, " MS"),
            new Parameter("RATIO ×100", 25, 1600, ""), new Parameter("INDEX", 0, 600, ""),
            new Parameter("INDEX DECAY", 1, 1500, " MS"), new Parameter("IMPACT", 0, 100, "%"),
            new Parameter("NOISE", 0, 100, "%"), new Parameter("NOISE DECAY", 1, 2000, " MS")),
        RESON("RESON LITE",
            new Parameter("BODY", "OPEN", "KICK", "SNARE", "TOM", "BELL", "HAT", "CRASH", "BASS"),
            new Parameter("RING", 10, 2400, " MS"), new Parameter("DAMP", 0, 100, "%"),
            new Parameter("BRIGHTNESS", 0, 100, "%"), new Parameter("STRIKE", 0, 100, "%"),
            new Parameter("POSITION", 0, 100, "%"), new Parameter("NOISE", 0, 100, "%"),
            new Parameter("STRETCH", 50, 160, "%")),
        NOISE("NOISE LITE",
            new Parameter("TYPE", "BAND", "DUST", "CRACKLE", "STATIC", "CLICK", "DATA"),
            new Parameter("COLOR", -100, 100, ""), new Parameter("BANDWIDTH", 0, 100, "%"),
            new Parameter("DENSITY", 1, 240, " HZ"), new Parameter("EDGE", 0, 100, "%"),
            new Parameter("WIDTH", 0, 100, "%")),
        WT("WT LITE",
            new Parameter("TABLE", "SINE", "ROUND", "SAW", "ODD", "METAL", "FORM", "HOLLOW", "GLASS"),
            new Parameter("SHAPE", 0, 100, "%"), new Parameter("SCAN", -100, 100, "%"),
            new Parameter("SCAN DECAY", 1, 2400, " MS"), new Parameter("BEND", -48, 48, " ST"),
            new Parameter("SWEEP", 1, 1500, " MS"), new Parameter("IMPACT", 0, 100, "%"),
            new Parameter("NOISE", 0, 100, "%")),
        FM_FULL("FM FULL", FullFmPatch.DEFINITION),
        RESON_FULL("RESON FULL", FullResonPatch.DEFINITION),
        WT_FULL("WT FULL", FullTablePatch.DEFINITION),
        NOISE_FULL("NOISE FULL", FullNoisePatch.DEFINITION),
        LOWFORM("LOWFORM", LowformPatch.PAGES);

        final String label;
        final TonePages pages;
        final Parameter[] parameters;
        Engine(String label, Parameter... parameters) {
            this.label = label;
            this.parameters = parameters;
            pages = null;
        }

        Engine(String label, TonePages pages) {
            this.label = label;
            this.pages = pages;
            parameters = new Parameter[pages.fields.length];
            for (int i = 0; i < parameters.length; i++) parameters[i] = new Parameter(pages.parameter(pages.first + i));
        }
    }

    private static final Engine[] ALL_ENGINES = Engine.values();
    static final Engine[] ENGINES = java.util.Arrays.copyOf(ALL_ENGINES, Engine.LOWFORM.ordinal());
    private static final float[] FREQUENCIES = {51, 176, 3011, 3011, 98, 637, 813};
    private static final float[] FULL_FREQUENCIES = {65.406f, 73.416f, 92.499f, 103.826f, 87.307f, 77.782f, 138.591f};
    private static final int[] RESON_BODIES = {1, 2, 5, 6, 3, 2, 4};
    private static final int[] WT_MODELS = {0, 1, 3, 3, 2, 4, 5};
    private static final int[] NOISE_TYPES = {0, 2, 4, 1, 0, 2, 0};
    private static final int[] BODY_MS = {330, 190, 78, 320, 310, 218, 530};
    private static final int[][] FM = {
        {30, 78, 150, 45, 44, 20, 2, 65}, {11, 42, 167, 135, 100, 36, 79, 230},
        {0, 32, 183, 85, 65, 13, 73, 126}, {0, 32, 183, 85, 122, 13, 91, 280},
        {17, 106, 159, 95, 140, 20, 10, 95}, {0, 45, 183, 85, 78, 48, 88, 186},
        {2, 60, 359, 290, 380, 31, 29, 320}
    };
    private static final int[][] RESON = {
        {1, 560, 62, 39, 46, 18, 3, 100}, {2, 195, 62, 82, 64, 33, 58, 100},
        {5, 115, 57, 98, 51, 43, 72, 102}, {5, 350, 49, 98, 51, 43, 79, 102},
        {3, 420, 45, 66, 40, 37, 13, 96}, {0, 180, 76, 88, 63, 55, 88, 128},
        {4, 740, 32, 95, 48, 56, 16, 108}
    };
    private static final int[][] NOISE = {
        {0, -83, 17, 8, 12, 0}, {0, 62, 71, 45, 70, 19}, {0, 94, 90, 55, 52, 20},
        {0, 77, 85, 52, 50, 45}, {0, -65, 33, 20, 35, 10},
        {2, 56, 72, 188, 81, 44}, {5, 34, 37, 160, 38, 54}
    };
    private static final int[][] WT = {
        {1, 12, 62, 90, 31, 74, 34, 3}, {3, 39, 50, 92, 8, 44, 57, 62},
        {4, 71, 25, 73, 0, 60, 36, 78}, {4, 79, 43, 190, 0, 60, 36, 78},
        {1, 27, 49, 142, 17, 115, 36, 13}, {6, 40, 43, 100, 0, 53, 57, 88},
        {7, 64, 34, 360, 2, 85, 40, 23}
    };

    final int sound, tune, attack, decay, cutoff, gate, resonance;
    final Engine engine;
    final boolean ampAdsr;
    final Envelope amp, filter;
    final float filterDepth;
    private final int[] tone, shape;

    RoutDrumPatch(int sound, Engine engine, int tune, int attack, int decay, int cutoff, int[] tone) {
        this(sound, engine, tone.clone(), new int[] {
            attack, decay, 0, 60, attack + decay, tune, 0, 90, 0, 60, cutoff, 0, 0, 0, 0, 0
        }, false);
    }

    private RoutDrumPatch(int sound, Engine engine, int[] tone, int[] shape, boolean ampAdsr) {
        this.sound = sound;
        this.engine = engine;
        this.tone = tone;
        this.shape = shape;
        this.ampAdsr = ampAdsr;
        tune = shape[TUNE];
        attack = shape[0];
        decay = shape[1];
        cutoff = shape[CUTOFF];
        gate = shape[GATE];
        resonance = shape[RESONANCE];
        amp = new Envelope(shape, 0, gate, shape[AMP_ATTACK_CURVE]);
        filter = new Envelope(shape, FILTER, gate, shape[FILTER_ATTACK_CURVE]);
        filterDepth = shape[PEAK] == 0 ? (float) (Math.log(2) * .04 * shape[AMOUNT])
                : (float) Math.log(shape[PEAK] / (float) cutoff);
    }

    static final class Envelope {
        final int attack, decay, release, gate;
        final float sustain, atGate;
        private final float attackCurve;

        Envelope(int[] fields, int offset, int gate, int attackCurve) {
            attack = fields[offset];
            decay = fields[offset + 1];
            sustain = fields[offset + 2] * .01f;
            release = fields[offset + 3];
            this.gate = gate;
            this.attackCurve = attackCurve * .01f;
            atGate = held(gate);
        }

        float attackLevel(float progress) {
            float t = Math.min(1f, progress);
            return t + attackCurve * t * (1f - t);
        }

        float held(float ms) {
            if (ms < attack) return attackLevel(ms / attack);
            float elapsed = ms - attack;
            if (elapsed < decay) return 1 + (sustain - 1) * elapsed / decay;
            return sustain;
        }

        float level(float ms) {
            if (ms < gate) return held(ms);
            return release == 0 ? 0 : atGate * Math.max(0, 1 - (ms - gate) / release);
        }

        int end() { return gate + release; }

        boolean sameHeldShape(Envelope other) {
            return attack == other.attack && decay == other.decay && sustain == other.sustain
                    && attackCurve == other.attackCurve;
        }
    }

    float sweptCutoff(float ms) {
        return GestureEngine.bounded((float) (cutoff * Math.exp(filterDepth * filter.level(ms))), 40, 20000);
    }

    static RoutDrumPatch preset(int sound) {
        return preset(sound, sound == 4 || sound == 6 ? Engine.RESON : Engine.FM);
    }

    static RoutDrumPatch preset(int sound, Engine engine) {
        if (engine.pages != null) {
            RoutDrumPatch base = fullPreset(sound, engine);
            int[] tone = base.tone.clone();
            int first = engine.pages.first;
            switch (engine) {
                case FM_FULL:
                    tone[FullFmPatch.MODE - first] = 1;
                    tone[FullFmPatch.NOISE - first] = FM[sound][6];
                    tone[FullFmPatch.NOISE_DECAY - first] = FM[sound][7];
                    tone[FullFmPatch.IMPACT - first] = FM[sound][5];
                    break;
                case RESON_FULL:
                    tone[FullResonPatch.MODE - first] = 1;
                    tone[FullResonPatch.MODEL - first] = RESON_BODIES[sound];
                    tone[FullResonPatch.HIT - first] = 45;
                    tone[FullResonPatch.NOISE - first] = RESON[sound][6];
                    break;
                case WT_FULL:
                    int model = WT_MODELS[sound];
                    for (int i = 0; i < tone.length; i++) tone[i] = FullTablePatch.drumStartValue(model, i + first, tone[i]);
                    tone[FullTablePatch.BLEND - first] += 10;
                    tone[FullTablePatch.SCAN - first] /= 2;
                    if (sound == RoutPercussion.Sound.OPEN_HAT.ordinal()) tone[FullTablePatch.DECAY - first] = 350;
                    break;
                case NOISE_FULL:
                    tone[0] = NOISE_TYPES[sound];
                    tone[FullNoisePatch.RATE - first] = 10 * NOISE[sound][3];
                    break;
                default: throw new AssertionError(engine);
            }
            return base.withTone(tone);
        }
        int[][] tones;
        switch (engine) {
            case RESON: tones = RESON; break;
            case NOISE: tones = NOISE; break;
            case WT: tones = WT; break;
            default: tones = FM; break;
        }
        return new RoutDrumPatch(sound, engine, 0, 1, BODY_MS[sound], 20000, tones[sound]);
    }

    static RoutDrumPatch fullPreset(int sound, Engine engine, int... changes) {
        TonePages pages = engine.pages;
        int[] tone = new int[pages.fields.length];
        for (int i = 0; i < tone.length; i++) tone[i] = pages.parameter(pages.first + i).initial;
        for (int i = 0; i < changes.length; i += 2) tone[changes[i] - pages.first] = changes[i + 1];
        return new RoutDrumPatch(sound, engine, 0, 1, BODY_MS[sound], 20000, tone);
    }

    private RoutDrumPatch withTone(int[] values) {
        return new RoutDrumPatch(sound, engine, values, shape, ampAdsr);
    }

    boolean sameVoiceSource(RoutDrumPatch other) {
        return other != null && engine == other.engine && tune == other.tune
                && (tone == other.tone || java.util.Arrays.equals(tone, other.tone));
    }

    void startFull(RoutNativeDrums nativeDrums, int slot, int seed, float frequency) {
        nativeDrums.strike(slot, engine.ordinal() - Engine.FM_FULL.ordinal(), tone, seed, frequency);
    }

    boolean hasAttackCurves() {
        return shape[AMP_ATTACK_CURVE] != 0 || shape[FILTER_ATTACK_CURVE] != 0;
    }

    void write(DataOutputStream out, boolean attackCurves) throws IOException {
        out.writeByte(sound);
        out.writeByte(engine.ordinal());
        out.writeBoolean(ampAdsr);
        int fields = attackCurves ? shape.length : LEGACY_SHAPE_FIELDS;
        for (int i = 0; i < fields; i++) out.writeShort(shape[i]);
        for (int value : tone) {
            if (engine.pages != null) out.writeInt(value);
            else out.writeShort(value);
        }
    }

    static RoutDrumPatch read(DataInputStream in, boolean adsr, boolean fullEngines, boolean melodic,
                              boolean attackCurves) throws IOException {
        int sound = check(in.readUnsignedByte(), 0, RoutPercussion.SOUNDS.length - 1);
        int last = melodic ? Engine.LOWFORM.ordinal() : fullEngines ? ENGINES.length - 1 : Engine.WT.ordinal();
        Engine engine = ALL_ENGINES[check(in.readUnsignedByte(), 0, last)];
        if (!adsr) {
            int tune = check(in.readShort(), -24, 24);
            int attack = check(in.readShort(), 1, 100);
            int decay = check(in.readShort(), 18, 2400);
            int cutoff = check(in.readShort(), 200, 20000);
            return new RoutDrumPatch(sound, engine, tune, attack, decay, cutoff, readParams(in, engine.parameters, engine.pages != null));
        }
        boolean ampAdsr = in.readBoolean();
        int[] shape = new int[SHAPE.length];
        int fields = attackCurves ? SHAPE.length : LEGACY_SHAPE_FIELDS;
        for (int i = 0; i < fields; i++) shape[i] = check(in.readShort(), SHAPE[i].min, SHAPE[i].max);
        if (shape[PEAK] > 0 && shape[PEAK] < 40) throw new IOException("Invalid peak cutoff");
        return new RoutDrumPatch(sound, engine, readParams(in, engine.parameters, engine.pages != null), shape, ampAdsr);
    }

    private static int[] readParams(DataInputStream in, Parameter[] parameters, boolean wide) throws IOException {
        int[] values = new int[parameters.length];
        for (int i = 0; i < values.length; i++) {
            values[i] = check(wide ? in.readInt() : in.readShort(), parameters[i].min, parameters[i].max);
        }
        return values;
    }

    private static int check(int value, int min, int max) throws IOException {
        if (value < min || value > max) throw new IOException("Invalid drum patch parameter");
        return value;
    }

    float frequency() { return (engine.pages == null ? FREQUENCIES : FULL_FREQUENCIES)[sound]; }
    int tone(int index) { return tone[index]; }
    int shape(int index) { return shape[index]; }

    RoutDrumPatch editTone(int field, int value) {
        int[] edited = tone.clone();
        if (engine == Engine.WT_FULL) {
            FullTablePatch.edit(edited, 0, field + FullTablePatch.FIRST, value);
        } else if (engine == Engine.NOISE_FULL) {
            FullNoisePatch.edit(edited, 0, field + FullNoisePatch.FIRST, value);
        } else {
            edited[field] = value;
        }
        return withTone(edited);
    }

    RoutDrumPatch randomizePage(boolean enginePage, int[] visible, java.util.Random random) {
        RoutDrumPatch next = this;
        boolean[] editable = new boolean[enginePage ? tone.length : shape.length];
        for (int index : visible) editable[index] = true;
        for (int index : visible) {
            Parameter parameter = enginePage ? engine.parameters[index] : SHAPE[index];
            double position = random.nextDouble();
            boolean curved = parameter.max >= 500 && (" MS".equals(parameter.unit) || " HZ".equals(parameter.unit));
            if (curved) position *= position;
            int value = parameter.min + (int) Math.round((parameter.max - parameter.min) * position);
            if (enginePage) {
                if (value == next.tone[index]) continue;
                RoutDrumPatch candidate = next.editTone(index, value);
                if (next.sameHiddenTone(candidate, editable)) next = candidate;
            } else if (value != next.shape[index]) {
                next = next.editShape(index, value);
            }
        }
        return next;
    }

    private boolean sameHiddenTone(RoutDrumPatch next, boolean[] visible) {
        for (int i = 0; i < tone.length; i++) {
            if (visible[i]) continue;
            if (tone[i] != next.tone[i]) return false;
            if (engine == Engine.NOISE_FULL) {
                int first = FullNoisePatch.FIRST, style = FullNoisePatch.STYLE - first;
                if (FullNoisePatch.resolved(i + first, tone[i], tone[style])
                        != FullNoisePatch.resolved(i + first, next.tone[i], next.tone[style])) return false;
            }
        }
        return true;
    }

    RoutDrumPatch editShape(int field, int value) {
        int[] edited = shape.clone();
        edited[field] = field == PEAK && value > 0 ? Math.max(40, value) : value;
        return new RoutDrumPatch(sound, engine, tone, edited, ampAdsr || field < TUNE);
    }
}
