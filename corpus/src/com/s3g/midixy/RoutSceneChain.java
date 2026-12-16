package com.s3g.midixy;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Ordered scene references and their beat lengths. */
final class RoutSceneChain {
    static final int MAX_STEPS = 256, MAX_BEATS = 128, QUARTERS_PER_BEAT = 4, MAX_REPEATS = 64;
    static final int MAX_QUARTERS = MAX_BEATS * QUARTERS_PER_BEAT;
    private static final int FORMAT = 1, REST_FORMAT = 2, QUARTER_FORMAT = 3, PHRASE_FORMAT = 4;
    final List<Step> steps;
    final boolean loop;

    static final class Step {
        final String scene, label;
        final int quarters, repeats;

        Step(String scene, String label, double beats) {
            this(scene, label, (int) Math.round(beats * QUARTERS_PER_BEAT), 0);
        }

        private Step(String scene, String label, int quarters, int repeats) {
            this.scene = scene;
            this.label = label;
            this.quarters = quarters;
            this.repeats = repeats;
        }

        static Step rest() { return new Step("", "Rest", 1); }
        boolean isRest() { return scene.isEmpty(); }
        boolean countsPhrases() { return repeats > 0; }
        double beats() { return quarters / (double) QUARTERS_PER_BEAT; }
        Step withQuarters(int length) { return new Step(scene, label, length, repeats); }
        Step withRepeats(int count) { return new Step(scene, label, quarters, count); }
    }

    static final class Phrase {
        static final Phrase AUTO = new Phrase(0);
        private final int setting;

        private Phrase(int setting) { this.setting = setting; }

        static Phrase fixed(int quarters) { return fromSetting(quarters); }
        static Phrase reference(int bank, int path) { return fromSetting(-1 - bank * GestureEngine.LANES - path); }

        static Phrase fromSetting(int value) {
            if (value > MAX_QUARTERS || value < -GestureEngine.MIDI_BANKS * GestureEngine.LANES) {
                throw new IllegalArgumentException("Invalid phrase length or reference");
            }
            return value == 0 ? AUTO : new Phrase(value);
        }

        int setting() { return setting; }

        double resolve(GestureScenes.Scene scene, int bpm) {
            if (setting > 0) return setting / (double) QUARTERS_PER_BEAT;
            if (setting < 0) {
                int path = -1 - setting;
                GestureScenes.Scene bank = scene.bank(path / GestureEngine.LANES);
                return bank == null ? 0 : cycle(bank, path % GestureEngine.LANES, bpm, false);
            }
            double longest = 0;
            for (int i = 0; i < GestureEngine.MIDI_BANKS; i++) {
                GestureScenes.Scene bank = scene.bank(i);
                if (bank == null) continue;
                for (int path = 0; path < bank.takes.length; path++) {
                    longest = Math.max(longest, cycle(bank, path, bpm, true));
                }
            }
            return longest;
        }

        private static double cycle(GestureScenes.Scene bank, int path, int bpm, boolean playingOnly) {
            GestureEngine.Take take = bank.takes[path];
            if (take == null || playingOnly && !take.playing) return 0;
            boolean synth = bank.synth != null && bank.synth.enabled;
            boolean perc = bank.percussion != null && bank.percussion.enabled;
            int grid = perc ? bank.percussion.grids[path] : synth && take.keys == null ? bank.synth.grids[path] : 0;
            return GestureEngine.takeCycleBeats(take, synth || perc, grid, bpm);
        }
    }

    RoutSceneChain(List<Step> steps, boolean loop) {
        this.steps = Collections.unmodifiableList(new ArrayList<>(steps));
        this.loop = loop;
    }

    void write(DataOutputStream out) throws IOException {
        if (steps.isEmpty() || steps.size() > MAX_STEPS) throw new IOException("Invalid chain size");
        boolean phrases = steps.stream().anyMatch(Step::countsPhrases);
        boolean fractional = steps.stream().anyMatch(step -> step.quarters % QUARTERS_PER_BEAT != 0);
        out.writeInt(phrases ? PHRASE_FORMAT : fractional ? QUARTER_FORMAT
                : steps.stream().anyMatch(Step::isRest) ? REST_FORMAT : FORMAT);
        out.writeBoolean(loop);
        out.writeShort(steps.size());
        for (Step step : steps) {
            out.writeUTF(step.scene);
            out.writeUTF(step.label);
            out.writeShort(phrases || fractional ? step.quarters : step.quarters / QUARTERS_PER_BEAT);
            if (phrases) out.writeByte(step.repeats);
        }
    }

    static RoutSceneChain read(DataInputStream in) throws IOException {
        int format = in.readInt();
        if (format < FORMAT || format > PHRASE_FORMAT) throw new IOException("Unsupported ROUT chain format");
        boolean loop = in.readBoolean();
        int count = in.readUnsignedShort();
        if (count == 0 || count > MAX_STEPS) throw new IOException("Invalid chain size");
        List<Step> steps = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String scene = in.readUTF(), label = in.readUTF();
            int duration = in.readUnsignedShort();
            int quarters = format >= QUARTER_FORMAT ? duration : duration * QUARTERS_PER_BEAT;
            int repeats = format >= PHRASE_FORMAT ? in.readUnsignedByte() : 0;
            if (scene.isEmpty() && (format == FORMAT || repeats != 0) || scene.length() > 120
                    || label.isEmpty() || label.length() > 120 || quarters < 1 || quarters > MAX_QUARTERS
                    || repeats > MAX_REPEATS) throw new IOException("Invalid scene step");
            steps.add(new Step(scene, label, quarters, repeats));
        }
        if (in.read() != -1) throw new IOException("Unexpected chain data");
        return new RoutSceneChain(steps, loop);
    }

    RoutSceneChain remap(Map<String, String> scenes) {
        List<Step> mapped = new ArrayList<>(steps.size());
        for (Step step : steps) {
            if (step.isRest()) {
                mapped.add(step);
            } else {
                String id = scenes.get(step.scene);
                mapped.add(new Step(id == null ? "missing-" + UUID.randomUUID() : id, step.label, step.quarters, step.repeats));
            }
        }
        return new RoutSceneChain(mapped, loop);
    }

    static String beatText(int quarters) {
        int beats = quarters / QUARTERS_PER_BEAT;
        switch (quarters % QUARTERS_PER_BEAT) {
            case 1: return beats + ".25";
            case 2: return beats + ".5";
            case 3: return beats + ".75";
            default: return Integer.toString(beats);
        }
    }

    static int parseQuarters(String value) {
        try {
            return new java.math.BigDecimal(value.replace(',', '.')).multiply(java.math.BigDecimal.valueOf(QUARTERS_PER_BEAT))
                    .intValueExact();
        } catch (NumberFormatException | ArithmeticException invalid) {
            return 0;
        }
    }

    static double[] resolvePhrases(RoutSceneChain chain, List<GestureScenes.Scene> scenes, int bpm) throws IOException {
        double[] resolved = new double[chain.steps.size()];
        for (int i = 0; i < resolved.length; i++) {
            Step step = chain.steps.get(i);
            if (!step.countsPhrases()) continue;
            GestureScenes.Scene scene = scenes.get(i);
            if (scene == null || (resolved[i] = scene.phrase.resolve(scene, bpm)) <= 0) {
                throw new IOException("Set a phrase length or reference path for " + step.label);
            }
        }
        return resolved;
    }

    static String displayBeats(double beats) {
        return java.math.BigDecimal.valueOf(Math.round(beats * 100), 2).stripTrailingZeros().toPlainString();
    }

    static final class Cursor {
        final RoutSceneChain chain;
        final double totalBeats;
        private final double[] phraseBeats, stepEnds;
        private double origin, endBeat, stepOffset, phraseOffset;
        private double pausedAt = Double.NaN;
        double stepBeat, phraseBeat;
        int step = -1, repeat;
        boolean finished, stepChanged;

        Cursor(RoutSceneChain chain, double beat) {
            this(chain, beat, new double[chain.steps.size()]);
        }

        Cursor(RoutSceneChain chain, double beat, double[] resolved) {
            this.chain = chain;
            origin = beat;
            phraseBeats = resolved.clone();
            stepEnds = new double[chain.steps.size()];
            double length = 0;
            for (int i = 0; i < stepEnds.length; i++) {
                Step step = chain.steps.get(i);
                double duration = step.countsPhrases() ? phraseBeats[i] * step.repeats : step.beats();
                if (!(duration > 0) || !Double.isFinite(duration)) throw new IllegalArgumentException("Invalid chain length");
                stepEnds[i] = length += duration;
            }
            totalBeats = length;
            endBeat = chain.loop ? Double.POSITIVE_INFINITY : length;
        }

        boolean paused() { return !Double.isNaN(pausedAt); }
        boolean looping() { return endBeat == Double.POSITIVE_INFINITY; }

        void pause(double beat) { if (!paused()) pausedAt = beat; }

        void resume(double beat) {
            if (!paused()) return;
            double delay = Math.max(0, beat - pausedAt);
            origin += delay;
            stepBeat += delay;
            phraseBeat += delay;
            pausedAt = Double.NaN;
        }

        void rewind(double beat) {
            endBeat = looping() ? Double.POSITIVE_INFINITY : totalBeats;
            origin = stepBeat = phraseBeat = beat;
            pausedAt = Double.NaN;
            step = -1;
            repeat = 0;
            finished = false;
        }

        void setLoop(boolean loop, double beat) {
            endBeat = loop ? Double.POSITIVE_INFINITY : cycleStart(elapsed(beat)) + totalBeats;
        }

        double phraseLength() { return step < 0 ? 0 : phraseBeats[step]; }

        int quartersIntoStep(double beat) {
            if (step < 0) return 0;
            int limit = phraseLength() == 0 ? chain.steps.get(step).quarters
                    : (int) Math.ceil(phraseLength() * QUARTERS_PER_BEAT);
            return Math.min(limit, (int) (Math.max(0, elapsed(beat) - phraseOffset) * QUARTERS_PER_BEAT));
        }

        private double elapsed(double beat) {
            return Math.max(0, (paused() ? pausedAt : beat) - origin + 1e-8);
        }

        private double cycleStart(double elapsed) {
            return totalBeats == 0 ? 0 : Math.floor(elapsed / totalBeats) * totalBeats;
        }

        boolean advance(double beat) {
            if (finished || paused()) return false;
            double elapsed = elapsed(beat);
            if (totalBeats == 0 || elapsed >= endBeat) {
                finished = true;
                return false;
            }
            double cycle = cycleStart(elapsed);
            double phase = elapsed - cycle;
            double edge = 0;
            for (int i = 0; i < stepEnds.length; i++) {
                if (phase < stepEnds[i]) {
                    double offset = cycle + edge;
                    stepChanged = step < 0 || offset != stepOffset;
                    int repetition = 0;
                    if (phraseBeats[i] > 0) {
                        repetition = Math.min(chain.steps.get(i).repeats - 1, (int) ((phase - edge) / phraseBeats[i]));
                    }
                    boolean changed = stepChanged || repetition != repeat;
                    stepOffset = offset;
                    phraseOffset = offset + repetition * phraseBeats[i];
                    stepBeat = origin + offset;
                    phraseBeat = origin + phraseOffset;
                    step = i;
                    repeat = repetition;
                    return changed;
                }
                edge = stepEnds[i];
            }
            return false;
        }
    }
}
