package com.s3g.midixy;

import static com.s3g.midixy.NoutSamplePatch.*;

final class NoutEnginePages {
    static final class Page {
        final String name;
        final int[] controls;

        Page(String name, int... controls) {
            this.name = name;
            this.controls = controls;
        }
    }

    // Slider positions are private to the editor. Patches and clips keep physical units.
    static final class LowRange {
        static final int TRAVEL = 1000;
        private final int min;
        private final double logSpan;

        LowRange(int parameter) {
            Control control = CONTROLS[parameter];
            min = control.min;
            logSpan = Math.log1p(control.max - min);
        }

        int valueAt(int position) {
            return min + (int) Math.round(Math.expm1(logSpan * position / TRAVEL));
        }

        int positionOf(int value) {
            return (int) Math.round(TRAVEL * Math.log1p(value - min) / logSpan);
        }
    }

    private static final LowRange PULSE_SPEED = new LowRange(PULSE_RATE);
    private static final LowRange PULSE_FORM = new LowRange(FORM);
    private static final LowRange PULSE_DENSITY = new LowRange(DENSITY);
    private static final LowRange PULSE_SIZE = new LowRange(SIZE);

    static LowRange lowRange(Engine engine, int parameter) {
        if (engine != Engine.PULSAR) return null;
        switch (parameter) {
            case PULSE_RATE: return PULSE_SPEED;
            case FORM: return PULSE_FORM;
            case DENSITY: return PULSE_DENSITY;
            case SIZE: return PULSE_SIZE;
            default: return null;
        }
    }

    static Page[] forEngine(Engine engine) {
        switch (engine) {
            case SAMPLE: return new Page[]{
                    new Page("PLAY", PLAY, VARIATION, PITCH, JOIN),
                    new Page("SOURCE", CELL_FADE, SPREAD, POSITION, FIELD)};
            case GRAINS: return new Page[]{
                    new Page("GRAINS", ORIGIN, SIZE, DENSITY, PITCH, WINDOW, PAN),
                    new Page("SOURCE", CELL_FADE, SPREAD, POSITION, FIELD, SCAN_RATE, ADVANCE, REGIONS),
                    new Page("CLOUD", SPRAY, BIAS, PITCH_SPRAY, REVERSE_CHANCE, SIZE_VAR, LEVEL_VAR),
                    new Page("PROCESS", PROCESS, STRENGTH, SKEW, JITTER, QUALITY, SEED)};
            case WEAVE: return new Page[]{
                    new Page("WEAVE", ORIGIN, WEAVE_LENGTH, LAYERS, DENSITY, SIZE, PITCH),
                    new Page("SHAPE", SHAPE, EDGE, PAN, SIZE_VAR, LEVEL_VAR, REVERSE_CHANCE),
                    new Page("SOURCE", CELL_FADE, SPREAD, POSITION, FIELD, SCAN_RATE, ADVANCE, REGIONS),
                    new Page("SCAN", PHASE, SPRAY, BIAS, PITCH_SPRAY, SEED)};
            case PULSAR: return new Page[]{
                    new Page("PULSAR", PULSE_RATE, FORM, DENSITY, SIZE, PITCH, PULSE_WINDOW, SKEW),
                    new Page("BURST", BURST, OMIT, JITTER, REVERSE_CHANCE, SEED),
                    new Page("SOURCE", CELL_FADE, SPREAD, POSITION, FIELD, SPRAY, BIAS)};
            case PRISM: return new Page[]{
                    new Page("PRISM", PRISM_MODE, PITCH, BLUR, DECAY, TILT, SMEAR),
                    new Page("SOURCE", CELL_FADE, POSITION, FIELD, SCAN_RATE, JOIN)};
            case MORPH: return new Page[]{
                    new Page("MORPH", MORPH_MODE, AMPLITUDE, FREQUENCY, PITCH, BLUR),
                    new Page("SOURCE", CELL_FADE, PARTNER, OFFSET, POSITION, FIELD, SCAN_RATE, JOIN)};
            default: return new Page[]{
                    new Page("SPECTRAL", PITCH, SPREAD, SIZE, DENSITY, JOIN),
                    new Page("SOURCE", CELL_FADE)};
        }
    }

    static boolean visible(NoutSamplePatch patch, int parameter) {
        switch (parameter) {
            case DENSITY: case SIZE: return patch.engine != Engine.WEAVE || patch.values[LAYERS] == 0;
            case WEAVE_LENGTH: return patch.values[LAYERS] != 0;
            case DECAY: return patch.values[PRISM_MODE] == 4;
            case FREQUENCY: return patch.values[MORPH_MODE] == 0;
            case GROUP: return patch.values[MODE] != 0;
            case EDGE: return patch.values[SHAPE] == 3;
            case BIAS: return patch.values[SPRAY] != 0;
            case STRENGTH: return patch.values[PROCESS] != 0;
            default: return true;
        }
    }

}
