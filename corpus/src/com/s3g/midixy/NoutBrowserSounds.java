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
        if (spectralBank) return SPECTRAL;
        assigned = assigned.supported();
        Engine[] choices = TIME;
        for (Engine e : choices) if (e == assigned) return choices;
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
        if (engine == Engine.SEAM) choices.add(new Sound("Porcelain seam", "Close matches ring at the shared edge",
                defaults.with(TOLERANCE,95).with(PAIR_PULL,75).with(DRY_FLOOR,12)));
        if (engine == Engine.SHEAR) choices.add(new Sound("Unzipped snare", "High fragments open before the body",
                defaults.with(FAN_ORDER,1).with(REACH,340).with(FAN_SPREAD,115).with(FAN_RESIDUAL,72)));
        if (engine == Engine.DENDRITE) choices.add(new Sound("Glass offshoots", "Three generations from an inharmonic interval",
                defaults.with(GENERATIONS,3).with(INTERVAL_SCALE,55).with(GROW_SPACING,36)));
        if (engine == Engine.STIPPLE) choices.add(new Sound("Loose mosaic","Wide frequency groups, with space between flashes",defaults.with(SETS,3).with(CLUMP,8).with(DENSITY,6)));
        if (engine == Engine.ETCH) choices.add(new Sound("Bell ladder","Paired resonances step upward with a falling bend",defaults.with(CHORD,2).with(CONTOUR,0).with(BEND,-5)));
        if (engine == Engine.SPALL) choices.add(new Sound("Fraying edge","Five short splinters follow the changing bands",defaults.with(SPLINTERS,5).with(SPACING,14).with(POLARITY,2)));
        if (engine == Engine.WAVESETS) {
            choices.add(new Sound("Liquid cycles", "Six intermediate wave shapes per crossing", defaults.with(WAVE_PROCESS,3).with(REPEATS,6)));
            choices.add(new Sound("Pressed glass", "Collapse four cycles into one", defaults.with(WAVE_PROCESS,4).with(CYCLES,4).with(REPEATS,1)));
        }
        if (engine == Engine.WAVESETS) choices.add(new Sound("Cycle loom", "Eight repeats of one cycle", defaults.with(CYCLES,1).with(REPEATS,8)));
        if (engine == Engine.STOCHASTIC) {
            NoutSamplePatch mutate = defaults.with(STOCH_MODE,1).with(SEED,73);
            choices.add(new Sound("Held alloy", "Body · frozen breakpoint shape",
                    mutate.with(MUTATE_ORIGIN,1).with(MOTION_SPAN,48).with(EVOLVE,0)
                            .with(TIME_DEFORM,78).with(AMP_DEFORM,65)));
            choices.add(new Sound("Restless attack", "Attack · settles as its path comes forward",
                    mutate.with(MUTATE_ORIGIN,0).with(MOTION_SPAN,82).with(EVOLVE,14)
                            .with(WALK_MEMORY,65).with(TIME_DEFORM,85).with(AMP_DEFORM,78).with(LISTEN,90)));
        }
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
        return choices;
    }

    private static int modeControl(Engine engine) {
        switch (engine) {
            case STOCHASTIC: return STOCH_MODE;
            case MOTION: return MOTION_PATH;
            case SAMPLE: return PLAY;
            case GRAINS: return ORIGIN;
            case WEAVE: return SHAPE;
            case PULSAR: return PULSE_WINDOW;
            default: return -1;
        }
    }

    private NoutBrowserSounds() {}
}
