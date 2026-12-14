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
    static final int MAX_STEPS = 256, MAX_BEATS = 128;
    private static final int FORMAT = 1;
    final List<Step> steps;
    final boolean loop;

    static final class Step {
        final String scene, label;
        final int beats;
        Step(String scene, String label, int beats) {
            this.scene = scene;
            this.label = label;
            this.beats = beats;
        }
    }

    RoutSceneChain(List<Step> steps, boolean loop) {
        this.steps = Collections.unmodifiableList(new ArrayList<>(steps));
        this.loop = loop;
    }

    void write(DataOutputStream out) throws IOException {
        if (steps.isEmpty() || steps.size() > MAX_STEPS) throw new IOException("Invalid chain size");
        out.writeInt(FORMAT);
        out.writeBoolean(loop);
        out.writeShort(steps.size());
        for (Step step : steps) {
            out.writeUTF(step.scene);
            out.writeUTF(step.label);
            out.writeShort(step.beats);
        }
    }

    static RoutSceneChain read(DataInputStream in) throws IOException {
        if (in.readInt() != FORMAT) throw new IOException("Unsupported NOUT chain format");
        boolean loop = in.readBoolean();
        int count = in.readUnsignedShort();
        if (count == 0 || count > MAX_STEPS) throw new IOException("Invalid chain size");
        List<Step> steps = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String scene = in.readUTF(), label = in.readUTF();
            int beats = in.readUnsignedShort();
            if (scene.isEmpty() || scene.length() > 120 || label.isEmpty() || label.length() > 120
                    || beats < 1 || beats > MAX_BEATS) throw new IOException("Invalid scene step");
            steps.add(new Step(scene, label, beats));
        }
        if (in.read() != -1) throw new IOException("Unexpected chain data");
        return new RoutSceneChain(steps, loop);
    }

    RoutSceneChain remap(Map<String, String> scenes) {
        List<Step> mapped = new ArrayList<>(steps.size());
        for (Step step : steps) {
            String id = scenes.get(step.scene);
            mapped.add(new Step(id == null ? "missing-" + UUID.randomUUID() : id, step.label, step.beats));
        }
        return new RoutSceneChain(mapped, loop);
    }

    static final class Cursor {
        final RoutSceneChain chain;
        final int totalBeats;
        private final double origin;
        private double last = Double.NaN;
        double stepBeat;
        int step = -1;
        boolean finished;

        Cursor(RoutSceneChain chain, double beat) {
            this.chain = chain;
            origin = beat;
            int length = 0;
            for (Step step : chain.steps) length += step.beats;
            totalBeats = length;
        }

        boolean advance(double beat) {
            double elapsed = Math.max(0, beat - origin + 1e-8);
            if (totalBeats == 0 || !chain.loop && elapsed >= totalBeats) {
                finished = true;
                return false;
            }
            double cycle = Math.floor(elapsed / totalBeats) * totalBeats;
            double phase = elapsed - cycle;
            int edge = 0;
            for (int i = 0; i < chain.steps.size(); i++) {
                int end = edge + chain.steps.get(i).beats;
                if (phase < end) {
                    stepBeat = origin + cycle + edge;
                    step = i;
                    boolean changed = stepBeat != last;
                    last = stepBeat;
                    return changed;
                }
                edge = end;
            }
            return false;
        }
    }
}
