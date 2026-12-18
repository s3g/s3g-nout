package com.s3g.midixy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static com.s3g.midixy.NoutSamplePatch.*;

/** Sound Browser choices use the selected path's patches and the engine's existing modes. */
final class NoutBrowserSounds {
    static final class Sound {
        final String name, detail;
        final NoutSamplePatch patch;

        Sound(String name, String detail, NoutSamplePatch patch) {
            this.name = name;
            this.detail = detail;
            this.patch = patch;
        }
    }

    static Engine[] engines(boolean spectralBank, Engine assigned) {
        assigned = assigned.supported();
        Engine[] choices = spectralBank ? SPECTRAL : TIME;
        if (assigned.spectral() == spectralBank) return choices;
        Engine[] withAssigned = Arrays.copyOf(choices, choices.length + 1);
        withAssigned[choices.length] = assigned;
        return withAssigned;
    }

    static List<Sound> sounds(NoutSamplePatch current, Engine engine) {
        List<Sound> choices = new ArrayList<>();
        if (current.engine == engine) choices.add(new Sound("KEEP SETTINGS", "Stored path sound", current));
        NoutSamplePatch defaults = current.engineDefaults(engine);
        choices.add(new Sound("Default", "Engine defaults with the path's pitch and envelopes", defaults));
        int parameter = modeControl(engine);
        if (parameter >= 0) {
            Control control = CONTROLS[parameter];
            for (int value = 0; value < control.choices.length; value++) {
                if (value != defaults.values[parameter]) {
                    choices.add(new Sound(control.choices[value], control.label + " · Engine starting point",
                            defaults.with(parameter, value)));
                }
            }
        }
        if (engine == Engine.GRAINS || engine == Engine.WEAVE) {
            choices.add(new Sound("Border weave", "Alternating cells · adjacent plate", defaults.with(ORIGIN, 4)
                    .with(PARTNER, -1).with(SPREAD, 50)));
        }
        if (engine == Engine.PRISM) choices.add(new Sound("Glass ridges", "Moving spectral peaks", defaults
                .with(PRISM_MODE, 5).with(SMEAR, 35).with(BLUR, 85).with(SCAN_RATE, 65)));
        if (engine == Engine.MORPH) choices.add(new Sound("Hollow pair", "Adjacent plate carves the spectrum",
                defaults.with(MORPH_MODE, 2).with(PARTNER, -1).with(AMPLITUDE, 85)));
        if (engine == Engine.WAVESETS) choices.add(new Sound("Cycle loom", "Eight repeats of one cycle", defaults.with(CYCLES,1).with(REPEATS,8)));
        if (engine == Engine.STOCHASTIC) choices.add(new Sound("Bent tape", "Slow time deformation", defaults.with(TIME_DEFORM,88).with(MOTION_SPAN,180)));
        if (engine == Engine.FORMANT) choices.add(new Sound("Small throat", "Raised resonance at source pitch", defaults.with(FORM_SHIFT,7)));
        if (engine == Engine.MOTION) choices.add(new Sound("Motor swell", "Mirror travel · nested motor",
                defaults.with(MOTION_PATH,5).with(PACKET,1).with(MOTOR_RATE,14).with(OUTER_RATE,7).with(MOTOR_DEPTH,85)));
        if (engine == Engine.WAVESETS) choices.add(new Sound("Folded cycles", "Shuffled groups · alternating reverse",
                defaults.with(CYCLES,8).with(REPEATS,3).with(WAVE_ORDER,3).with(WAVE_PROCESS,2)));
        if (engine == Engine.STOCHASTIC) choices.add(new Sound("Tethered walk", "Wide excursions · restoring pull",
                defaults.with(WALK_LAW,2).with(WALK_MEMORY,88).with(WALK_PULL,36).with(TIME_DEFORM,87)));
        if (engine == Engine.FORMANT) choices.add(new Sound("Tuned throat", "C4 attraction · sub emphasis",
                defaults.with(EPOCH_TUNE,80).with(EPOCH_SUB,45).with(PERIOD_SMOOTH,35)));
        if (engine == Engine.PARTIAL_TRAILS) choices.add(new Sound("Long filaments", "Four lingering partials", defaults.with(PARTIAL_COUNT,4).with(DECAY,3600)));
        return choices;
    }

    private static int modeControl(Engine engine) {
        switch (engine) {
            case MOTION: return MOTION_PATH;
            case SAMPLE: return PLAY;
            case GRAINS: return ORIGIN;
            case WEAVE: return SHAPE;
            case PULSAR: return PULSE_WINDOW;
            case PRISM: return PRISM_MODE;
            case MORPH: return MORPH_MODE;
            default: return -1;
        }
    }

    private NoutBrowserSounds() {}
}
