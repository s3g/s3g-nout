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

    static Page[] forEngine(Engine engine) {
        switch (engine) {
            case SAMPLE: return new Page[]{
                    new Page("PLAY", PLAY, VARIATION, PITCH, JOIN),
                    new Page("SOURCE", CELL_FADE, SPREAD, POSITION, FIELD)};
            case CUTUPS: return new Page[]{
                    new Page("CLOCK", CUT_ORDER, CUT_RATE, GATE, REPEATS, SIZE, JOIN),
                    new Page("SOURCE", CELL_FADE, REGIONS, SPREAD, POSITION, FIELD),
                    new Page("VARIATION", PITCH, PITCH_SPRAY, REVERSE_CHANCE, JITTER, LEVEL_VAR, SEED)};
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
            case TEXTURE: return new Page[]{
                    new Page("EVENT", MODE, TEXTURE_RATE, DENSITY, SIZE, JOIN, SCATTER),
                    new Page("PHRASE", RANGE, GROUP, SCALE, WIDTH, SEED, PITCH),
                    new Page("SOURCE", CELL_FADE, TEXTURE_SOURCE, REGIONS, SPREAD, POSITION, FIELD, WRAP)};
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
            case REGIONS:
                return (patch.engine != Engine.TEXTURE || patch.values[TEXTURE_SOURCE] == 1)
                        && (patch.engine != Engine.CUTUPS || patch.values[CUT_ORDER] != 0);
            case REPEATS: return patch.values[CUT_ORDER] != 0;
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
