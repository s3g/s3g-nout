package com.s3g.nout;

/** Stable corner and parameter identifiers shared by project storage and the editor. */
final class NoutLayerPatch {
    static final int COUNT = NoutLayerVolume.COUNT;
    static final String[] CORNERS = {"Top left", "Top right", "Bottom left", "Bottom right"};

    enum Effect {
        DRY("Dry"),
        STUTTER("Stutter", p("Window", "fxStutterWindow", 24, 160, 80, " ms"),
                p("Gate", "fxStutterGate", 10, 100, 83, "%")),
        SPOOL("Spool", p("Brake", "fxSpoolBrake", 100, 600, 450, " ms"),
                p("Reverse", "fxSpoolReverse", 0, 100, 76, "%"),
                p("Recovery", "fxSpoolRecovery", 100, 600, 450, " ms")),
        RERUN("Rerun", p("Window", "fxRerunWindow", 120, 500, 420, " ms"),
                p("Repeats", "fxRerunRepeats", 1, 3, 3, "×")),
        FILTER("Filter", p("Cutoff", "cutoff", 0, 1000, 680, "Hz"),
                p("Resonance", "resonance", 0, 100, 20, "%"),
                p("Response", "response", 0, 2, 0, "response"),
                p("Drive", "drive", 0, 100, 0, "%")),
        ROTARY("Rotary", p("Rate", "rate", 0, 800, 115, "Hz/100"),
                p("Depth", "depth", 0, 100, 75, "%"),
                p("Width", "width", 0, 200, 100, "%"),
                p("Ramp", "ramp", 50, 1800, 450, " ms")),
        PITCH("Pitch/Detune", p("Pitch", "pitch", -24, 24, 0, " st"),
                p("Fine", "fine", -100, 100, 0, " cents"),
                p("Spread", "spread", 0, 75, 18, " cents"),
                p("Window", "window", 20, 120, 52, " ms")),
        BLUR("Spectral Blur", p("Smear", "smear", 0, 100, 50, "%"),
                p("Persistence", "persistence", 0, 100, 55, "%"),
                p("Tone", "tone", 0, 100, 50, "%"));

        final String label;
        final Parameter[] parameters;

        Effect(String label, Parameter... parameters) {
            this.label = label;
            this.parameters = parameters;
        }

        static Effect fromId(String id, Effect fallback) {
            for (Effect effect : values()) if (effect.name().equals(id)) return effect;
            return fallback;
        }
    }

    static final Effect[] DEFAULTS = {Effect.DRY, Effect.STUTTER, Effect.SPOOL, Effect.RERUN,
            Effect.DRY, Effect.DRY, Effect.DRY, Effect.DRY, Effect.DRY};
    static final Effect[] VOLUME_DEFAULTS = {Effect.DRY, Effect.STUTTER, Effect.SPOOL, Effect.RERUN,
            Effect.FILTER, Effect.ROTARY, Effect.PITCH, Effect.BLUR, Effect.STUTTER};
    static final String[] FILTER_RESPONSES = {"Low-pass", "Band-pass", "High-pass"};

    static final class Parameter {
        final String title, key, unit;
        final int minimum, maximum, defaultValue;

        Parameter(String title, String key, int minimum, int maximum, int defaultValue, String unit) {
            this.title = title;
            this.key = key;
            this.minimum = minimum;
            this.maximum = maximum;
            this.defaultValue = defaultValue;
            this.unit = unit;
        }

        int bound(int value) { return Math.max(minimum, Math.min(maximum, value)); }
    }

    static final class Corner {
        final Effect effect;
        final int[] values;

        Corner(Effect effect) {
            this.effect = effect;
            values = new int[effect.parameters.length];
            for (int i = 0; i < values.length; i++) values[i] = effect.parameters[i].defaultValue;
        }

        Corner(Corner from) {
            effect = from.effect;
            values = from.values.clone();
        }
    }

    static String typeKey(int corner) { return "layerCorner" + corner; }

    static String parameterKey(int corner, Effect effect, Parameter parameter) {
        return typeKey(corner) + "_" + effect.name() + "_" + parameter.key;
    }

    static float cutoff(int step) { return (float) (25 * Math.pow(720, step / 1000.0)); }

    private static Parameter p(String title, String key, int min, int max, int initial, String unit) {
        return new Parameter(title, key, min, max, initial, unit);
    }

    private NoutLayerPatch() { }
}
