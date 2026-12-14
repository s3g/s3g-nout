package com.s3g.nout;

import java.util.function.ObjIntConsumer;
import java.util.function.ToIntFunction;

/** Stable assignable parameter names and the ranges shared with the panel faders. */
enum NoutControlTarget {
    LEVEL("Level", NoutEngine.HEAD_MIN_DB, NoutEngine.HEAD_MAX_DB),
    PAN("Pan", -100, 100),
    RATE("Playback rate", -80, 80),
    ZONE_SEND("FX Zones send", 0, 100),
    DELAY_SEND("Delay send", 0, 100),
    REVERB_SEND("Reverb send", 0, 100),

    GRAIN_SIZE("Grains · Size", 24, 120, s -> s.size, (s, v) -> s.size = v),
    GRAIN_DENSITY("Grains · Density", 4, NoutPerformance.THOR.maxGrainDensity, s -> s.density, (s, v) -> s.density = v),
    GRAIN_SPRAY("Grains · Spray", 0, 20, s -> s.spray, (s, v) -> s.spray = v),
    GRAIN_SCATTER("Grains · Timing scatter", 0, 100, s -> s.scatter, (s, v) -> s.scatter = v),
    GRAIN_PITCH("Grains · Pitch", -24, 24, s -> s.pitch, (s, v) -> s.pitch = v),
    GRAIN_REVERSE("Grains · Reverse chance", 0, 100, s -> s.reverse, (s, v) -> s.reverse = v),
    GRAIN_SPREAD("Grains · Stereo spread", 0, 100, s -> s.spread, (s, v) -> s.spread = v),

    WAVE_GROUP("Wavesets · Group", 0, 5, s -> s.waveGroup, (s, v) -> s.waveGroup = v),
    WAVE_REPEATS("Wavesets · Repeats", 1, 16, s -> s.waveRepeats, (s, v) -> s.waveRepeats = v),
    WAVE_STRIDE("Wavesets · Stride", 1, 16, s -> s.waveStride, (s, v) -> s.waveStride = v),
    WAVE_DEPTH("Wavesets · Depth", 0, 100, s -> s.waveDepth, (s, v) -> s.waveDepth = v),

    FORMANT_PITCH("Formant · Pitch", -24, 24, s -> s.formantPitch, (s, v) -> s.formantPitch = v),
    FORMANT_SHIFT("Formant · Shift", -24, 24, s -> s.formantShift, (s, v) -> s.formantShift = v),
    FORMANT_TUNE("Formant · Pitch lock", 0, 100, s -> s.formantTune, (s, v) -> s.formantTune = v),
    FORMANT_NOTE("Formant · Target note", 36, 84, s -> s.formantNote, (s, v) -> s.formantNote = v),
    FORMANT_ROUGH("Formant · Roughness", 0, 100, s -> s.formantRough, (s, v) -> s.formantRough = v),
    FORMANT_SUB("Formant · Subharmonic", 0, 100, s -> s.formantSub, (s, v) -> s.formantSub = v),
    FORMANT_SMOOTH("Formant · Smoothing", 5, 200, s -> s.formantSmooth, (s, v) -> s.formantSmooth = v),

    PULSE_RATE("Pulsar · Pulse rate", 0, NoutPulsar.SLIDER_STEPS, s -> s.pulsar.rate, (s, v) -> s.pulsar.rate = v),
    PULSE_FORM("Pulsar · Form", 0, NoutPulsar.SLIDER_STEPS, s -> s.pulsar.form, (s, v) -> s.pulsar.form = v),
    PULSE_SIZE("Pulsar · Size", 0, NoutPulsar.SLIDER_STEPS, s -> s.pulsar.size, (s, v) -> s.pulsar.size = v),
    PULSE_SKEW("Pulsar · Skew", 0, 100, s -> s.pulsar.skew, (s, v) -> s.pulsar.skew = v),
    PULSE_OMIT("Pulsar · Omit", 0, 100, s -> s.pulsar.omit, (s, v) -> s.pulsar.omit = v),
    PULSE_JITTER("Pulsar · Jitter", 0, 100, s -> s.pulsar.jitter, (s, v) -> s.pulsar.jitter = v),
    PULSE_SPRAY("Pulsar · Spray", 0, 100, s -> s.pulsar.spray, (s, v) -> s.pulsar.spray = v),
    PULSE_REVERSE("Pulsar · Reverse", 0, 100, s -> s.pulsar.reverse, (s, v) -> s.pulsar.reverse = v),

    FISSURE_PRESSURE("Fissure · Pressure", 0, 100, s -> s.fissurePressure, (s, v) -> s.fissurePressure = v),
    FISSURE_MASS("Fissure · Mass", 0, 100, s -> s.fissureMass, (s, v) -> s.fissureMass = v),
    FISSURE_EDGE("Fissure · Edge", 0, 100, s -> s.fissureEdge, (s, v) -> s.fissureEdge = v),
    FISSURE_DECAY("Fissure · Decay", 0, 100, s -> s.fissureDecay, (s, v) -> s.fissureDecay = v),
    FISSURE_MEMORY("Fissure · Memory", 0, 100, s -> s.fissureMemory, (s, v) -> s.fissureMemory = v),
    FISSURE_THRESHOLD("Fissure · Threshold", 0, 100, s -> s.fissureThreshold, (s, v) -> s.fissureThreshold = v),
    FEEDBACK_THRESHOLD("Feedback · Threshold", 0, NoutPlayback.MAX_REGEN_PERCENT,
            s -> s.feedbackThreshold, (s, v) -> s.feedbackThreshold = v);

    static final NoutControlTarget[] ALL = values();
    final String label;
    final int min, max;
    final ToIntFunction<NoutPlayback.Settings> get;
    final ObjIntConsumer<NoutPlayback.Settings> set;

    NoutControlTarget(String label, int min, int max) {
        this(label, min, max, null, null);
    }

    NoutControlTarget(String label, int min, int max, ToIntFunction<NoutPlayback.Settings> get,
                      ObjIntConsumer<NoutPlayback.Settings> set) {
        this.label = label;
        this.min = min;
        this.max = max;
        this.get = get;
        this.set = set;
    }

    boolean isSend() { return this == ZONE_SEND || this == DELAY_SEND || this == REVERB_SEND; }
    int sendIndex() { return ordinal() - ZONE_SEND.ordinal(); }

    int limit(int value) { return Math.max(min, Math.min(max, value)); }

    int fromCc(int value) { return min + (value * (max - min) + 63) / 127; }

    String label(int head) { return "H" + (head + 1) + " · " + label; }

    static String key(int head, NoutControlTarget parameter) { return head + "." + parameter.name(); }
}
