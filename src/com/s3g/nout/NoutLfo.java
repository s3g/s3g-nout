package com.s3g.nout;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicIntegerArray;

/** Control-rate modulation advanced by rendered samples. The UI reads the last applied values. */
final class NoutLfo {
    static final int COUNT = 8, RATE_STEPS = 1_000;
    private static final int PARAMETERS = NoutControlTarget.ALL.length;
    private static final int TARGETS = NoutEngine.COUNT * PARAMETERS;
    private static final int NO_VALUE = Float.floatToIntBits(Float.NaN);

    static final class Route {
        final int target, depth, shape;
        final double hz;
        final boolean automatic;

        Route(int head, NoutControlTarget parameter, int rate, int depth, int shape, boolean automatic) {
            target = index(head, parameter);
            hz = frequency(rate);
            this.depth = depth;
            this.shape = shape;
            this.automatic = automatic;
        }
    }

    private final Route[] routes = new Route[COUNT];
    private final double[] phases = new double[COUNT];
    private final double[] offsets = new double[TARGETS], autoWaves = new double[TARGETS];
    private final int[] autoDepths = new int[TARGETS];
    private final boolean[] routed = new boolean[TARGETS];
    private final AtomicIntegerArray published = new AtomicIntegerArray(TARGETS);
    private boolean active, enabled;

    NoutLfo() {
        for (int i = 0; i < TARGETS; i++) published.set(i, NO_VALUE);
    }

    void install(Route[] next) {
        System.arraycopy(next, 0, routes, 0, COUNT);
        Arrays.fill(phases, 0);
        enabled = true;
    }

    void enable(boolean next) { enabled = next; }

    void configure(int slot, Route next) {
        if (routes[slot] == null || next == null) phases[slot] = 0;
        routes[slot] = next;
    }

    boolean advance(int frames, int sampleRate) {
        boolean previouslyActive = active;
        active = false;
        if (enabled) for (Route route : routes) active |= route != null && route.depth != 0;
        if (!active && !previouslyActive) return false;
        Arrays.fill(offsets, 0);
        Arrays.fill(autoWaves, 0);
        Arrays.fill(autoDepths, 0);
        Arrays.fill(routed, false);
        if (!enabled) return true;
        for (int i = 0; i < COUNT; i++) {
            Route route = routes[i];
            if (route == null) continue;
            int target = route.target;
            double depth = wave(route.shape, phases[i]) * route.depth;
            if (route.depth != 0) {
                routed[target] = true;
                if (route.automatic) {
                    autoDepths[target] += route.depth;
                    autoWaves[target] += depth;
                } else {
                    NoutControlTarget parameter = NoutControlTarget.ALL[target % PARAMETERS];
                    offsets[target] += depth * (parameter.max - parameter.min) / 200.0;
                }
            }
            phases[i] = NoutEngine.wrap(phases[i] + route.hz * frames / sampleRate);
        }
        return true;
    }

    float value(int head, NoutControlTarget parameter, float base) {
        int target = index(head, parameter);
        return routed[target] ? modulatedValue(parameter, base, offsets[target], autoDepths[target], autoWaves[target]) : base;
    }

    void publish(int head, NoutControlTarget parameter, float applied) {
        int target = index(head, parameter);
        int current = routed[target] ? Float.floatToIntBits(applied) : NO_VALUE;
        if (published.get(target) != current) published.set(target, current);
    }

    float display(int head, NoutControlTarget parameter, float base) {
        float live = Float.intBitsToFloat(published.get(index(head, parameter)));
        return Float.isNaN(live) ? base : live;
    }

    static float modulatedValue(NoutControlTarget parameter, float base,
                                double baseOffset, int autoDepth, double autoWave) {
        double halfRange = (parameter.max - parameter.min) * .5;
        double headroom = halfRange * Math.min(autoDepth, 100) / 100;
        double center = Math.max(parameter.min + headroom, Math.min(parameter.max - headroom, base));
        // AUTO slots on the same destination share its available sweep.
        double sweep = halfRange * autoWave / Math.max(100, autoDepth);
        return (float) Math.max(parameter.min, Math.min(parameter.max, center + sweep + baseOffset));
    }

    private static double wave(int shape, double phase) {
        switch (shape) {
            case 1: return phase < .25 ? 4 * phase : phase < .75 ? 2 - 4 * phase : 4 * phase - 4;
            case 2: return 2 * phase - 1;
            case 3: return phase < .5 ? 1 : -1;
            default: return Math.sin(2 * Math.PI * phase);
        }
    }

    static double frequency(int rate) { return .025 * Math.pow(320, rate / (double) RATE_STEPS); }
    private static int index(int head, NoutControlTarget target) { return head * PARAMETERS + target.ordinal(); }
}
