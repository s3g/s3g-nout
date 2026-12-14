package com.s3g.midixy;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static com.s3g.midixy.RoutDrumPatch.Engine.*;

final class RoutSynthPresets {
    static final String[] CATEGORIES = {"Bass", "Pad"};
    static final RoutDrumPatch.Engine[] ENGINES = {FM_FULL, LOWFORM, NOISE_FULL, RESON_FULL, WT_FULL};
    static final int AUDITION_MS = 1200;

    // Start from TRKR's FULL patches and supply ADSRs for finger- and path-held gates.
    static final List<RoutDrumPresets.Preset> FACTORY = Collections.unmodifiableList(Arrays.asList(
        bass("FM Bass", "Low two-operator tone with feedback", FM_FULL,
                FullFmPatch.ALGORITHM, 0, FullFmPatch.TUNE, -120, FullFmPatch.INDEX1, 300,
                FullFmPatch.FEEDBACK, 15, FullFmPatch.HARM, -25, FullFmPatch.CUTOFF, 6000,
                FullFmPatch.DECAY1, 350, FullFmPatch.END1, 35, FullFmPatch.END2, 0),
        bass("Soft FM Bass", "Round carrier and a subdued second operator", FM_FULL,
                FullFmPatch.RATIO1, 10000, FullFmPatch.INDEX1, 95, FullFmPatch.FEEDBACK, 4,
                FullFmPatch.END1, 60, FullFmPatch.CUTOFF, 3200),
        pad("FM Pad", "Detuned operators with a slow rise in modulation", FM_FULL,
                FullFmPatch.ALGORITHM, 1, FullFmPatch.RATIO2, 5000, FullFmPatch.INDEX1, 200,
                FullFmPatch.INDEX2, 100, FullFmPatch.ATTACK1, 800, FullFmPatch.ATTACK2, 1500,
                FullFmPatch.DECAY1, 1200, FullFmPatch.DECAY2, 1800, FullFmPatch.END1, 80,
                FullFmPatch.END2, 50, FullFmPatch.DETUNE, 90, FullFmPatch.HARM, 20),
        pad("Glass FM", "Soft upper partials with a slow second operator", FM_FULL,
                FullFmPatch.ALGORITHM, 2, FullFmPatch.RATIO2, 30000, FullFmPatch.INDEX1, 105,
                FullFmPatch.INDEX2, 180, FullFmPatch.ATTACK2, 580, FullFmPatch.END2, 75),
        bass("Lowform Acid", "Resonant ladder bass with a short sweep", LOWFORM,
                LowformPatch.BODY, 2, LowformPatch.CUTOFF, 900,
                LowformPatch.FILTER_ENV, 30, LowformPatch.FILTER_DECAY, 220),
        bass("Lowform Rave", "Folded bass over a clean foundation", LOWFORM,
                LowformPatch.BODY, 3, LowformPatch.CUTOFF, 1600, LowformPatch.PUNCH, 12),
        pad("Lowform Swarm", "Seven-voice body with a slow amp rise", LOWFORM,
                LowformPatch.BODY, 1, LowformPatch.CUTOFF, 2600, LowformPatch.PUNCH, 0, LowformPatch.FILTER_ENV, 4),
        pad("Lowform Throat", "Formant body with a sustained low foundation", LOWFORM,
                LowformPatch.BODY, 4, LowformPatch.CUTOFF, 6000, LowformPatch.PUNCH, 0,
                LowformPatch.FILTER_ENV, 2),
        bass("Noise Sub", "Narrow harmonic noise bands around the played pitch", NOISE_FULL,
                FullNoisePatch.COUNT_BANDS, 30, FullNoisePatch.FIRST + 9, 13,
                FullNoisePatch.FIRST + 4, 2, FullNoisePatch.FIRST + 10, -120),
        bass("Grain Bass", "Low odd bands with a soft layer of noise", NOISE_FULL,
                FullNoisePatch.COUNT_BANDS, 40, FullNoisePatch.STYLE, 1,
                FullNoisePatch.FIRST + 9, 20, FullNoisePatch.FIRST + 14, 8),
        pad("Air Pad", "Harmonic noise with slow movement", NOISE_FULL,
                FullNoisePatch.COUNT_BANDS, 100, FullNoisePatch.FIRST + 4, 1, FullNoisePatch.FIRST + 9, 24,
                FullNoisePatch.FIRST + 12, 19, FullNoisePatch.FIRST + 13, 34),
        pad("Mist Pad", "Wide odd bands behind a slow envelope", NOISE_FULL,
                FullNoisePatch.COUNT_BANDS, 120, FullNoisePatch.STYLE, 1,
                FullNoisePatch.FIRST + 4, 1, FullNoisePatch.FIRST + 9, 36, FullNoisePatch.FIRST + 10, -85),
        bass("Reson Bass", "Low harmonic body with a dark attack", RESON_FULL,
                FullResonPatch.MODEL, 7, FullResonPatch.BRIGHTNESS, 35,
                FullResonPatch.DAMPING, 66, FullResonPatch.MASS, 73, FullResonPatch.TUNE, -120),
        bass("Wood Bass", "Damped resonator with a clear fundamental", RESON_FULL,
                FullResonPatch.MODEL, 0, FullResonPatch.BRIGHTNESS, 30,
                FullResonPatch.DAMPING, 54, FullResonPatch.COUPLING, 9),
        pad("Reson Open Pad", "TRKR’s open body with a slow gated envelope", RESON_FULL,
                FullResonPatch.HIT, 0, FullResonPatch.PUNCH, 0, FullResonPatch.DECAY, 1800,
                FullResonPatch.COUPLING, 15, FullResonPatch.DAMPING, 35),
        pad("Reson Glass Pad", "Bright body with softened upper modes", RESON_FULL,
                FullResonPatch.MODEL, 4, FullResonPatch.HIT, 0, FullResonPatch.BRIGHTNESS, 65,
                FullResonPatch.DAMPING, 33, FullResonPatch.POSITION, 47),
        bass("Table Sub Wave", "Triangle oscillator with a sub octave", WT_FULL,
                FullTablePatch.SHAPE, 1, FullTablePatch.SUB, 20),
        bass("Table Pulse Bass", "Pulse with a resonant filter sweep", WT_FULL,
                FullTablePatch.SHAPE, 3, FullTablePatch.PULSE, 330, FullTablePatch.SUB, 22,
                FullTablePatch.CUTOFF, 8500),
        pad("Table Spline Drift", "Eight-point spline with slow drift", WT_FULL,
                FullTablePatch.TYPE, 1, FullTablePatch.POINTS, 80, FullTablePatch.DRIFT, 65,
                FullTablePatch.DYNAMICS, 34),
        pad("Table Soft Pad", "Soft triangle, light detune and an extended release", WT_FULL,
                FullTablePatch.SHAPE, 1, FullTablePatch.DETUNE, 90, FullTablePatch.CUTOFF, 3400)
    ));

    static final RoutDrumPatch DEFAULT = defaults(WT_FULL, 0);

    static RoutDrumPatch defaults(RoutDrumPatch.Engine engine, int category) {
        for (RoutDrumPresets.Preset preset : FACTORY) {
            if (preset.patch.engine == engine && preset.patch.sound == category) return preset.patch;
        }
        throw new IllegalArgumentException("Unsupported SYNTH engine or category");
    }

    private static RoutDrumPresets.Preset bass(String name, String detail, RoutDrumPatch.Engine engine,
                                             int... tone) {
        return preset(name, detail, engine, 0, 8, 245, 75, 126, 1350, 3200, tone);
    }

    private static RoutDrumPresets.Preset pad(String name, String detail, RoutDrumPatch.Engine engine,
                                            int... tone) {
        return preset(name, detail, engine, 1, 440, 730, 78, 770, 2400, 6200, tone);
    }

    private static RoutDrumPresets.Preset preset(String name, String detail, RoutDrumPatch.Engine engine,
            int category, int attack, int decay, int sustain, int release, int cutoff, int peak, int... tone) {
        RoutDrumPatch patch = RoutDrumPatch.fullPreset(category, engine, tone);
        int[] shape = {attack, decay, sustain, release, AUDITION_MS, 0,
                attack, decay, 44, release, cutoff, 14, peak, 0};
        for (int i = 0; i < shape.length; i++) patch = patch.editShape(i, shape[i]);
        return new RoutDrumPresets.Preset(name, detail, patch);
    }
}
