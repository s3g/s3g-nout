package com.s3g.midixy;

import java.util.Arrays;

/** Drum surfaces, contact tracking and beat grid for a gesture bank. Positions use Field coordinates. */
final class RoutPercussion {
    static final int PADS = GestureEngine.LANES;
    static final int DEFAULT_BPM = 120, MIN_BPM = 30, MAX_BPM = 300;
    static final float RADIUS = .135f;
    static final float[] RATES = {.25f, 1f / 3, .5f, 1, 1.5f, 2, 3, 4};
    static final String[] RATE_LABELS = {"1/4", "1/3", "1/2", "1", "3/2", "2", "3", "4"};
    static final String[] GRIDS = {"As drawn", "1/4", "1/8", "1/16", "1/32"};

    enum Sound {
        KICK("Kick"), SNARE("Snare"), CLOSED_HAT("Closed hat"), OPEN_HAT("Open hat"),
        TOM("Tom"), CLAP("Clap"), METAL("Metal");
        final String label;
        Sound(String label) { this.label = label; }
    }

    static final Sound[] SOUNDS = Sound.values();
    static final int MAX_LEVEL = 100;
    static final int AUTO_GM = -1;
    private static final int[] GM_DEFAULTS = {36, 38, 42, 46, 45, 39, 56};
    private static final String[] GM_NAMES = {
        "Acoustic Bass Drum", "Bass Drum 1", "Side Stick", "Acoustic Snare", "Hand Clap",
        "Electric Snare", "Low Floor Tom", "Closed Hi-Hat", "High Floor Tom", "Pedal Hi-Hat",
        "Low Tom", "Open Hi-Hat", "Low-Mid Tom", "Hi-Mid Tom", "Crash Cymbal 1", "High Tom",
        "Ride Cymbal 1", "Chinese Cymbal", "Ride Bell", "Tambourine", "Splash Cymbal", "Cowbell",
        "Crash Cymbal 2", "Vibraslap", "Ride Cymbal 2", "Hi Bongo", "Low Bongo", "Mute Hi Conga",
        "Open Hi Conga", "Low Conga", "High Timbale", "Low Timbale", "High Agogo", "Low Agogo",
        "Cabasa", "Maracas", "Short Whistle", "Long Whistle", "Short Guiro", "Long Guiro", "Claves",
        "Hi Wood Block", "Low Wood Block", "Mute Cuica", "Open Cuica", "Mute Triangle", "Open Triangle"
    };
    private static final int[] DEFAULT_SOUNDS = {0, 1, 4, 2, 3, 5};

    final float[] x = {.18f, .49f, .82f, .20f, .55f, .79f};
    final float[] y = {.74f, .68f, .76f, .25f, .30f, .26f};
    final RoutDrumPatch[] patches = new RoutDrumPatch[PADS];
    final int[] grids = new int[GestureEngine.LANES];
    final int[] levels = new int[PADS], pans = new int[PADS];
    final int[][] sends = new int[PADS][RoutPercussionMix.BUSES.length];
    final Channel[] mix = new Channel[PADS];
    final RoutMixerEq.Settings[] equalizers = new RoutMixerEq.Settings[PADS];
    final double[] flash = new double[PADS];
    final Generation kitGeneration = new Generation();
    final RoutPercussionGeometry geometry = new RoutPercussionGeometry();
    boolean enabled;
    RoutMidiNotes.Output output = RoutMidiNotes.Output.INTERNAL;
    final int[] midiNotes = new int[PADS];
    int bankLevel = 100, muteMask, soloMask;
    private boolean bankMuted;

    void setBankMuted(boolean mute) {
        if (bankMuted == mute) return;
        bankMuted = mute;
        updateMix();
    }
    float aspect = 16f / 9;

    RoutPercussion() {
        for (int i = 0; i < PADS; i++) {
            patches[i] = RoutDrumPatch.preset(DEFAULT_SOUNDS[i]);
            midiNotes[i] = AUTO_GM;
            mix[i] = new Channel();
            equalizers[i] = RoutMixerEq.Settings.FLAT;
            levels[i] = MAX_LEVEL;
        }
        updateMix();
    }

    // The mixer publishes fader and send settings together for the audio thread.
    static final class Route {
        final float left, right, drum, key, delay, reverb, cutoff, ensemble;
        final RoutMixerEq.Settings eq;

        Route(float left, float right, float drum, float key, float delay, float reverb) {
            this(left, right, drum, key, delay, reverb, RoutMixerEq.Settings.FLAT);
        }

        Route(float left, float right, float drum, float key, float delay, float reverb, RoutMixerEq.Settings eq) {
            this(left, right, drum, key, delay, reverb, eq, Float.NaN);
        }

        Route(float left, float right, float drum, float key, float delay, float reverb,
              RoutMixerEq.Settings eq, float cutoff) {
            this(left, right, drum, key, delay, reverb, eq, cutoff, 0);
        }

        Route(float left, float right, float drum, float key, float delay, float reverb,
              RoutMixerEq.Settings eq, float cutoff, float ensemble) {
            this.eq = eq;
            this.ensemble = ensemble;
            this.cutoff = cutoff;
            this.left = left;
            this.right = right;
            this.drum = drum;
            this.key = key;
            this.delay = delay;
            this.reverb = reverb;
        }

        static final Route SILENT = new Route(0, 0, 0, 0, 0, 0);
        static final Route PREVIEW = new Route(.70710677f, .70710677f, 0, 0, 0, 0);

        void smoothSends(float[] current, float slew) {
            current[0] += slew * (drum - current[0]);
            current[1] += slew * (key - current[1]);
            current[2] += slew * (delay - current[2]);
            current[3] += slew * (reverb - current[3]);
        }

        boolean hasSends() { return drum + key + delay + reverb > 0; }
    }

    static final class Channel {
        volatile int bank = -1;
        volatile Route route = Route.SILENT;
        volatile Route modulation;

        Route currentRoute() {
            Route modulated = modulation;
            return modulated == null ? route : modulated;
        }
    }

    void updateMix() {
        for (int i = 0; i < PADS; i++) updateMix(i);
    }

    void updateMix(int node) {
        mix[node].route = mixRoute(node, levels[node] * .01f, pans[node] * .01f,
                sends[node][RoutPercussionMix.DELAY] * .01f, sends[node][RoutPercussionMix.REVERB] * .01f);
    }

    Route mixRoute(int node, float level, float pan, float delay, float reverb) {
        level = !bankMuted && audible(node) ? level * bankLevel * .01f : 0f;
        float left = level * (float) Math.sqrt(.5f - pan * .5f);
        float right = level * (float) Math.sqrt(.5f + pan * .5f);
        int[] send = sends[node];
        return new Route(left, right, send[0] * .01f, send[1] * .01f, delay, reverb, equalizers[node]);
    }

    void setEq(int node, RoutMixerEq.Settings settings) {
        equalizers[node] = settings;
        updateMix(node);
    }

    boolean audible(int node) {
        int bit = 1 << node;
        return (muteMask & bit) == 0 && (soloMask == 0 || (soloMask & bit) != 0);
    }

    boolean hasMidiSettings() {
        if (output != RoutMidiNotes.Output.INTERNAL) return true;
        for (int note : midiNotes) if (note != AUTO_GM) return true;
        return false;
    }

    int note(int pad) {
        return midiNotes[pad] == AUTO_GM ? GM_DEFAULTS[patches[pad].sound] : midiNotes[pad];
    }

    static String gmName(int note) {
        return note >= 35 && note <= 81 ? note + "  " + GM_NAMES[note - 35] : Integer.toString(note);
    }

    RoutPercussion copy() {
        RoutPercussion result = new RoutPercussion();
        result.applySettings(this);
        return result;
    }

    boolean sameSettings(RoutPercussion other) {
        return other != null && enabled == other.enabled && output == other.output && bankLevel == other.bankLevel
                && muteMask == other.muteMask && soloMask == other.soloMask
                && Arrays.equals(midiNotes, other.midiNotes) && Arrays.equals(x, other.x)
                && Arrays.equals(y, other.y) && Arrays.equals(patches, other.patches)
                && Arrays.equals(grids, other.grids) && Arrays.equals(levels, other.levels)
                && Arrays.equals(pans, other.pans) && Arrays.deepEquals(sends, other.sends)
                && Arrays.equals(equalizers, other.equalizers);
    }

    void applySettings(RoutPercussion source) {
        enabled = source.enabled;
        output = source.output;
        System.arraycopy(source.midiNotes, 0, midiNotes, 0, PADS);
        bankLevel = source.bankLevel;
        muteMask = source.muteMask;
        soloMask = source.soloMask;
        aspect = source.aspect;
        System.arraycopy(source.x, 0, x, 0, PADS);
        System.arraycopy(source.y, 0, y, 0, PADS);
        System.arraycopy(source.patches, 0, patches, 0, PADS);
        System.arraycopy(source.grids, 0, grids, 0, grids.length);
        System.arraycopy(source.levels, 0, levels, 0, PADS);
        System.arraycopy(source.pans, 0, pans, 0, PADS);
        System.arraycopy(source.equalizers, 0, equalizers, 0, PADS);
        for (int i = 0; i < PADS; i++) {
            System.arraycopy(source.sends[i], 0, sends[i], 0, sends[i].length);
        }
        updateMix();
    }

    static final class Clock {
        int bpm = DEFAULT_BPM;
        private double origin;

        void reset(long time, int bpm) {
            this.bpm = bpm;
            origin = time;
        }

        double beat(double time) { return (time - origin) * bpm / 60000d; }
        double time(double beat) { return origin + beat * 60000d / bpm; }

        void setTempo(int tempo, long now) {
            double phase = beat(now);
            bpm = tempo;
            origin = now - phase * 60000d / bpm;
        }

        double deadline(double time, int grid) {
            int divisions = divisions(grid);
            double due = divisions == 0 ? time
                    : time(Math.ceil(beat(time) * divisions - 1e-9) / divisions);
            // Allow a display-frame crossing to reach the small audio queue before the onset.
            return due + 24;
        }
    }

    static int divisions(int grid) { return grid == 0 ? 0 : 1 << (grid - 1); }

    static float strikeVelocity(float speed, float size) {
        float attack = Math.min(1, speed / 3.2f);
        return GestureEngine.clamp(.28f + .54f * attack + .18f * size);
    }

    static float loopSpeed(float multiplier, int recordedBpm, int duration, int grid, Clock clock) {
        return loopSpeed(multiplier, recordedBpm, duration, grid, clock.bpm);
    }

    static float loopSpeed(float multiplier, int recordedBpm, int duration, int grid, int currentBpm) {
        if (duration == 0) return multiplier;
        double step = grid == 0 ? 0 : 60000d / recordedBpm / divisions(grid);
        double length = step == 0 ? duration : Math.max(1, Math.round(duration / step)) * step;
        return (float) (multiplier * currentBpm / recordedBpm * duration / length);
    }

    Hit hit(int pad, double now, double due, float velocity, float size, Generation source) {
        flash[pad] = now;
        return new Hit(pad, patches[pad], velocity, size, mix[pad], due, kitGeneration, source);
    }

    static String bankName(int bank) { return String.valueOf((char) ('A' + bank)); }
    static String nodeName(int pad) { return "N" + (pad + 1); }
    static String pathName(int lane) { return "P" + (lane + 1); }

    int nearest(float px, float py) {
        int closest = 0;
        float distance = Float.POSITIVE_INFINITY;
        for (int pad = 0; pad < PADS; pad++) {
            float next = distanceSquared(pad, px, py);
            if (next < distance) {
                closest = pad;
                distance = next;
            }
        }
        return closest;
    }

    float distanceSquared(int pad, float px, float py) {
        float dx = (px - x[pad]) * aspect, dy = py - y[pad];
        return dx * dx + dy * dy;
    }

    static int rateIndex(float rate) {
        int closest = 0;
        for (int i = 1; i < RATES.length; i++) {
            if (Math.abs(RATES[i] - rate) < Math.abs(RATES[closest] - rate)) closest = i;
        }
        return closest;
    }

    interface HitSink { void accept(Hit hit); }

    static final class Generation {
        volatile int value;
        void cancel() { value++; }
    }

    static final class Hit {
        final int pad;
        final RoutDrumPatch patch;
        final Channel mix;
        final float velocity, size;
        final double at;
        private final Generation kit, source;
        private final int kitVersion, sourceVersion;

        Hit(int pad, RoutDrumPatch patch, float velocity, float size, Channel mix, double at,
            Generation kit, Generation source) {
            this.pad = pad;
            this.patch = patch;
            this.mix = mix;
            this.velocity = velocity;
            this.size = size;
            this.at = at;
            this.kit = kit;
            this.source = source;
            kitVersion = kit.value;
            sourceVersion = source.value;
        }

        boolean valid() { return kitVersion == kit.value && sourceVersion == source.value; }
    }

    /** Finds entrances on swept segments, including a fast pass with both endpoints outside. */
    static final class Contact {
        private final Generation generation = new Generation();
        private double time = Double.NaN;
        private float x, y, size;
        private int inside = -1;

        boolean tracking() { return !Double.isNaN(time); }
        double time() { return time; }

        void lift() {
            time = Double.NaN;
            inside = -1;
        }

        void cancel() {
            generation.cancel();
            lift();
        }

        void follow(RoutPercussion kit, double at, float px, float py, float touchSize,
                    float recordedSpeed, Clock clock, int grid, boolean audition, HitSink output) {
            if (!tracking()) {
                check(kit, at, px, py, touchSize, Math.max(0, recordedSpeed), clock, grid, audition, output);
            } else {
                if (at <= time) return;
                float dx = (px - x) * kit.aspect, dy = py - y;
                float distance = (float) Math.sqrt(dx * dx + dy * dy);
                int steps = Math.max(1, (int) Math.ceil(distance / (RADIUS * .18f)));
                float speed = recordedSpeed < 0 ? (float) (distance * 1000 / (at - time)) : recordedSpeed;
                for (int step = 1; step <= steps; step++) {
                    float mix = (float) step / steps;
                    check(kit, time + mix * (at - time), x + mix * (px - x), y + mix * (py - y),
                            size + mix * (touchSize - size), speed, clock, grid, audition, output);
                }
            }
            time = at;
            x = px;
            y = py;
            size = touchSize;
        }

        private void check(RoutPercussion kit, double now, float x, float y, float size, float speed,
                           Clock clock, int grid, boolean audition, HitSink output) {
            int pad = kit.nearest(x, y);
            float distance = kit.distanceSquared(pad, x, y);
            if (pad == inside && distance <= RADIUS * RADIUS * 1.28f) return;
            inside = distance <= RADIUS * RADIUS ? pad : -1;
            if (inside < 0 || !audition) return;
            float velocity = strikeVelocity(speed, size);
            output.accept(kit.hit(pad, now, clock == null ? now : clock.deadline(now, grid),
                    velocity, size, generation));
        }
    }
}
