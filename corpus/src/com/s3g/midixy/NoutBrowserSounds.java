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
        return choices;
    }

    private static int modeControl(Engine engine) {
        switch (engine) {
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
