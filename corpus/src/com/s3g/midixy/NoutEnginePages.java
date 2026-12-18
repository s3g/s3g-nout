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

    static int sliderMax(Engine engine, int id) {
        return engine == Engine.SPECTRAL && id == DENSITY ? 24 : CONTROLS[id].max;
    }

    static int sliderTravel(Engine engine, int id) {
        if (CONTROLS[id].choices.length != 0) return 0;
        if (lowRange(engine, id) != null) return LowRange.TRAVEL;
        if (id == FILTER_CUTOFF || id == FILTER_PEAK || NoutEnvelope.timedControl(id)) return 1000;
        return sliderMax(engine, id) - CONTROLS[id].min;
    }

    static int sliderPosition(Engine engine, int id, int value) {
        LowRange range = lowRange(engine, id);
        if (range != null) return range.positionOf(value);
        if (NoutEnvelope.timedControl(id)) return NoutEnvelope.timePosition(value, sliderMax(engine, id));
        if (id == FILTER_CUTOFF || id == FILTER_PEAK) {
            return value == 0 ? 0 : 1 + Math.round(999 * (float) (Math.log(Math.max(40, value) / 40.0) / Math.log(500)));
        }
        return value - CONTROLS[id].min;
    }

    static int sliderValue(Engine engine, int id, int position) {
        LowRange range = lowRange(engine, id);
        int high = sliderMax(engine, id);
        int low = CONTROLS[id].min;
        if (range != null) return range.valueAt(position);
        if (NoutEnvelope.timedControl(id)) return NoutEnvelope.timeAtPosition(position, high);
        if (id == FILTER_CUTOFF || id == FILTER_PEAK) {
            return position == 0 && low == 0 ? 0
                    : (int) Math.round(40 * Math.pow(500, Math.max(0, position - 1) / 999.0));
        }
        return Math.max(low, Math.min(high, low + position));
    }

    static Page[] forEngine(Engine engine) {
        switch (engine) {
            case SAMPLE: return new Page[]{
                    new Page("PLAY", PLAY, VARIATION, PITCH, JOIN),
                    new Page("SOURCE", CELL_FADE, SPREAD, POSITION, FIELD)};
            case GRAINS: return new Page[]{
                    new Page("GRAINS", ORIGIN, SIZE, DENSITY, PITCH, WINDOW, PAN),
                    new Page("SOURCE", CELL_FADE, SPREAD, POSITION, FIELD, SCAN_RATE, ADVANCE, REGIONS, PARTNER),
                    new Page("CLOUD", SPRAY, BIAS, PITCH_SPRAY, REVERSE_CHANCE, SIZE_VAR, LEVEL_VAR),
                    new Page("PROCESS", PROCESS, STRENGTH, SKEW, JITTER, QUALITY, SEED), new Page("SPLICE", SPLICE, SPLICE_WAIT)};
            case WEAVE: return new Page[]{
                    new Page("WEAVE", ORIGIN, WEAVE_LENGTH, LAYERS, DENSITY, SIZE, PITCH),
                    new Page("SHAPE", SHAPE, EDGE, PAN, SIZE_VAR, LEVEL_VAR, REVERSE_CHANCE),
                    new Page("SOURCE", CELL_FADE, SPREAD, POSITION, FIELD, SCAN_RATE, ADVANCE, REGIONS, PARTNER),
                    new Page("SCAN", PHASE, SPRAY, BIAS, PITCH_SPRAY, SEED, CELL_CLOCK), new Page("SPLICE", SPLICE, SPLICE_WAIT)};
            case PULSAR: return new Page[]{
                    new Page("PULSAR", PULSE_RATE, FORM, DENSITY, SIZE, PITCH, PULSE_WINDOW, SKEW),
                    new Page("BURST", BURST, OMIT, JITTER, REVERSE_CHANCE, SEED),
                    new Page("SOURCE", CELL_FADE, SPREAD, POSITION, FIELD, SPRAY, BIAS, CELL_CLOCK)};
            case MOTION: return new Page[]{
                    new Page("MOTION", MOTION_PATH, MOTION_DRIVE, SCAN_RATE, MOTION_SPAN),
                    new Page("PACKETS / MOTOR", PACKET, MOTOR_RATE, PACKET_DUTY, JITTER, OUTER_RATE, MOTOR_DEPTH, SYMMETRY),
                    new Page("SOURCE", POSITION, FIELD, PITCH, CELL_CLOCK, CELL_FADE)};
            case WAVESETS: return new Page[]{
                    new Page("WAVESETS", CYCLES, REPEATS, WAVE_STRIDE, WAVE_ADVANCE, WAVE_ORDER, WAVE_PROCESS),
                    new Page("SOURCE", PITCH, POSITION, FIELD, CELL_FADE)};
            case STOCHASTIC: return new Page[]{
                    new Page("STOCHASTIC", TIME_DEFORM, AMP_DEFORM, MOTION_SPAN, WALK_LAW, WALK_MEMORY, WALK_PULL, SEED),
                    new Page("SOURCE", POSITION, FIELD, PITCH, CELL_FADE)};
            case FORMANT: return new Page[]{
                    new Page("FORMANT", PITCH, FORM_SHIFT, EPOCH_TUNE, PERIOD_SMOOTH, EPOCH_ROUGH, EPOCH_SUB),
                    new Page("SOURCE", SCAN_RATE, POSITION, FIELD, CELL_FADE)};
            case PARTIAL_TRAILS: return new Page[]{
                    new Page("TRAILS", PARTIAL_COUNT, MATCH, BLUR, DECAY, PITCH),
                    new Page("SOURCE", POSITION, FIELD, SCAN_RATE, CELL_FADE)};
            case PRISM: return new Page[]{
                    new Page("PRISM", PRISM_MODE, PITCH, BLUR, DECAY, TILT, SMEAR),
                    new Page("SOURCE", CELL_FADE, POSITION, FIELD, SCAN_RATE, JOIN)};
            case MORPH: return new Page[]{
                    new Page("MORPH", MORPH_MODE, AMPLITUDE, FREQUENCY, PITCH, BLUR, AMP_SOURCE),
                    new Page("SOURCE", CELL_FADE, PARTNER, OFFSET, POSITION, FIELD, SCAN_RATE, JOIN)};
            default: return new Page[]{
                    new Page("SPECTRAL", PITCH, SPREAD, SIZE, DENSITY, JOIN),
                    new Page("SOURCE", CELL_FADE, FREEZE_POSITION)};
        }
    }

    static boolean visible(NoutSamplePatch patch, int parameter) {
        switch (parameter) {
            case PARTNER: return patch.usesPartner();
            case DENSITY: case SIZE: return patch.engine != Engine.WEAVE || patch.values[LAYERS] == 0;
            case WEAVE_LENGTH: return patch.values[LAYERS] != 0;
            case SCAN_RATE: return patch.engine != Engine.MOTION || patch.values[MOTION_DRIVE] == 0 && patch.values[MOTION_PATH] != 0;
            case MOTOR_RATE: case PACKET_DUTY: return patch.values[PACKET] != 0;
            case JITTER: return patch.engine != Engine.MOTION || patch.values[PACKET] != 0;
            case MOTOR_DEPTH: return patch.values[PACKET] == 1;
            case OUTER_RATE: case SYMMETRY: return patch.values[PACKET] == 1;
            case WAVE_STRIDE: return patch.values[WAVE_ADVANCE] != 2;
            case SPLICE_WAIT: return patch.values[SPLICE] != 0;
            case DECAY: return patch.engine == Engine.PARTIAL_TRAILS || patch.values[PRISM_MODE] == 4;
            case FREQUENCY: return patch.values[MORPH_MODE] == 0;
            case GROUP: return patch.values[MODE] != 0;
            case EDGE: return patch.values[SHAPE] == 3;
            case BIAS: return patch.values[SPRAY] != 0;
            case STRENGTH: return patch.values[PROCESS] != 0;
            default: return true;
        }
    }

}
