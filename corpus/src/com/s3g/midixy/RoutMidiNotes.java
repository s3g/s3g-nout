package com.s3g.midixy;

import java.util.Arrays;

/** Note ownership for a single bank. Drum gates retrigger, while lanes may share a sustained pitch. */
final class RoutMidiNotes {
    enum Output {
        INTERNAL("Internal"), MIDI("MIDI Note"), BOTH("Both");

        final String label;
        Output(String label) { this.label = label; }
        boolean internal() { return this != MIDI; }
        boolean midi() { return this != INTERNAL; }
    }

    interface Wire { void send(int status, int note, int velocity); }

    private final int channel;
    private final int[] laneNotes = new int[GestureEngine.LANES];
    private final int[] drums = new int[128];
    private int strikeId;

    RoutMidiNotes(int bank) {
        channel = 2 * bank;
        Arrays.fill(laneNotes, RoutSynth.REST);
    }

    void pitch(int lane, int note, int velocity, Wire wire) {
        int old = laneNotes[lane];
        if (old == note) return;
        laneNotes[lane] = RoutSynth.REST;
        if (old >= 0 && !hasPitch(old)) wire.send(0x80 | channel, old, 0);
        if (note < 0) return;
        boolean shared = hasPitch(note);
        laneNotes[lane] = note;
        if (!shared) wire.send(0x90 | channel, note, velocity);
    }

    int hit(int pitch, int velocity, Wire wire) {
        if (drums[pitch] != 0) wire.send(0x80 | channel, pitch, 0);
        if (++strikeId == 0) strikeId = 1;
        int id = strikeId;
        drums[pitch] = id;
        wire.send(0x90 | channel, pitch, velocity);
        return id;
    }

    void releaseHit(int pitch, int id, Wire wire) {
        if (drums[pitch] != id) return;
        drums[pitch] = 0;
        wire.send(0x80 | channel, pitch, 0);
    }

    void clear(Wire wire) {
        for (int lane = 0; lane < laneNotes.length; lane++) pitch(lane, RoutSynth.REST, 0, wire);
        for (int note = 0; note < drums.length; note++) {
            if (drums[note] != 0) releaseHit(note, drums[note], wire);
        }
    }

    private boolean hasPitch(int note) {
        for (int held : laneNotes) if (held == note) return true;
        return false;
    }
}
