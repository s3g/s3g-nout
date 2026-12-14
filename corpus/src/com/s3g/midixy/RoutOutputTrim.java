package com.s3g.midixy;

/** Jack presets are device settings. The published gain applies only to the playback stream. */
final class RoutOutputTrim {
    static final int MIN_DB = -24, MAX_DB = 12;

    enum Route { OTHER, JACK, LINE }

    enum Preset {
        HEADPHONES("Headphones", 0), LINE_OUT("Line Out", 12);

        final String label;
        final int defaultDb;
        Preset(String label, int defaultDb) {
            this.label = label;
            this.defaultDb = defaultDb;
        }
    }

    static final class Playback {
        static final Playback UNITY = new Playback(-1, 1f);
        final int revision;
        final float gain;

        Playback(int revision, float gain) {
            this.revision = revision;
            this.gain = gain;
        }
    }

    private Route route = Route.OTHER;
    private int device = -1, revision;
    private Preset preset = Preset.HEADPHONES;
    private final int[] trims = {Preset.HEADPHONES.defaultDb, Preset.LINE_OUT.defaultDb};
    private volatile Playback playback = new Playback(0, 1f);

    boolean setRoute(Route next, int deviceId) {
        if (route == next && device == deviceId) return false;
        route = next;
        device = deviceId;
        revision++;
        preset = next == Route.LINE ? Preset.LINE_OUT : Preset.HEADPHONES;
        publish();
        return true;
    }

    boolean available() { return route != Route.OTHER; }
    boolean selectable() { return route == Route.JACK; }
    Preset preset() { return preset; }
    int effectiveDb() { return available() ? trims[preset.ordinal()] : 0; }
    Playback playback() { return playback; }
    int db(Preset choice) { return trims[choice.ordinal()]; }

    void select(Preset choice) {
        if (!selectable() || preset == choice) return;
        preset = choice;
        publish();
    }

    void setDb(Preset choice, int db) {
        trims[choice.ordinal()] = Math.max(MIN_DB, Math.min(MAX_DB, db));
        publish();
    }

    private void publish() {
        playback = new Playback(revision, (float) Math.pow(10.0, effectiveDb() / 20.0));
    }
}
