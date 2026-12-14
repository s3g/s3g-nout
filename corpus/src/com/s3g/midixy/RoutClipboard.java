package com.s3g.midixy;

/** A copy holds its own snapshot, independent of later edits to the source. */
abstract class RoutClipboard {
    final String source;

    private RoutClipboard(String source) { this.source = source; }

    static final class Path extends RoutClipboard {
        final GestureEngine.Take take;
        final int grid;
        final boolean noteMode;

        Path(String source, GestureEngine bank, GestureEngine.Lane lane) {
            super("PATH " + source);
            take = bank.snapshot(lane);
            grid = bank.laneGrid(lane);
            noteMode = bank.noteMode();
        }

        boolean canPaste(GestureEngine bank, GestureEngine.Lane lane) {
            return take != null && bank.canGeneratePath(lane) && (take.keys == null || bank.synthMode());
        }

        void paste(GestureEngine bank, GestureEngine.Lane lane, long now) {
            bank.pastePath(lane, take, now);
            if (noteMode && bank.noteMode()) bank.setLaneGrid(lane, grid, now);
        }
    }

    static final class Sound extends RoutClipboard {
        final boolean melodic;
        final RoutDrumPatch patch;
        final String name;
        final NoutSamplePatch sample;
        final boolean spectral;

        Sound(String source, GestureEngine bank, int slot) {
            super("SOUND " + source);
            melodic = bank.synthMode();
            patch = melodic ? bank.synth.patches[slot] : bank.percussion.patches[slot];
            name = melodic ? bank.synth.soundNames[slot] : null;
            sample = melodic ? bank.synth.samplePatch(slot) : null;
            spectral = melodic && sample.engine.spectral();
        }

        boolean canPaste(GestureEngine bank) {
            return melodic ? bank.synthMode() && (bank.synth.spectralMode == spectral || bank.synth.migratedSpectralPaths != 0) : bank.percussionMode();
        }

        void paste(GestureEngine bank, int slot) {
            if (melodic) {
                bank.synth.setSamplePatch(slot, sample);
                bank.synth.patches[slot] = patch;
                bank.synth.soundNames[slot] = name;
            } else {
                bank.percussion.patches[slot] = patch;
            }
        }
    }

    static final class Bank extends RoutClipboard {
        final GestureScenes.Scene state;

        Bank(String source, GestureScenes.Scene state) {
            super("BANK " + source);
            this.state = state;
        }
    }
}
