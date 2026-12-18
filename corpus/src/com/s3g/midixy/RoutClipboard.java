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
            if (!melodic) return bank.percussionMode();
            if (!bank.synthMode()) return false;
            if (bank.synth.spectralMode) return spectral;
            // Legacy Time banks can have both kinds of sound until their migrated paths are replaced.
            return !spectral || bank.synth.migratedSpectralPaths != 0;
        }

        boolean changes(GestureEngine bank, int slot, NoutSamplePatch sound) {
            if (!melodic) return bank.percussion.patches[slot] != patch;
            RoutSynth synth = bank.synth;
            return !synth.soundAssigned(slot) || !synth.samplePatch(slot).same(sound)
                    || synth.patches[slot] != patch || !java.util.Objects.equals(synth.soundNames[slot], name);
        }

        NoutSamplePatch variation(java.util.Random random, int percent) {
            if (percent <= 0 || sample == null) return sample;
            NoutSamplePatch result = sample;
            for (NoutEnginePages.Page page : NoutEnginePages.forEngine(sample.engine)) {
                for (int id : page.controls) {
                    if (NoutEnginePages.visible(sample, id)) result = varySlider(result, id, random, percent);
                }
            }
            for (int id = NoutSamplePatch.AMP_ATTACK; id <= NoutSamplePatch.FILTER_AMOUNT; id++) {
                if (id != NoutSamplePatch.FILTER_AMOUNT || sample.values[NoutSamplePatch.FILTER_PEAK] == 0) {
                    result = varySlider(result, id, random, percent);
                }
            }
            return result;
        }

        private NoutSamplePatch varySlider(NoutSamplePatch result, int id, java.util.Random random, int percent) {
            NoutSamplePatch.Control control = NoutSamplePatch.CONTROLS[id];
            if (control.discrete()) return result;
            int low = control.min, high = NoutEnginePages.sliderMax(sample.engine, id);
            // Some slider endpoints select a playback behavior (Auto, Base Rate, Original, Off or Open).
            if (id == NoutSamplePatch.CELL_FADE || id == NoutSamplePatch.PULSE_RATE
                    || id == NoutSamplePatch.FREEZE_POSITION || id == NoutSamplePatch.FILTER_PEAK) low++;
            if (id == NoutSamplePatch.FILTER_CUTOFF) high--;
            int original = sample.values[id];
            if (original < low || original > high) return result;
            int position = NoutEnginePages.sliderPosition(sample.engine, id, original);
            int travel = NoutEnginePages.sliderTravel(sample.engine, id);
            int radius = Math.max(1, Math.round(travel * percent * .01f));
            int first = Math.max(0, position - radius), last = Math.min(travel, position + radius);
            int value = NoutEnginePages.sliderValue(sample.engine, id, first + random.nextInt(last - first + 1));
            return result.with(id, Math.max(low, Math.min(high, value)));
        }

        void paste(GestureEngine bank, int slot, NoutSamplePatch sound) {
            if (melodic) {
                bank.synth.setSamplePatch(slot, sound);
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
