package com.s3g.midixy;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Map;
import java.util.TreeMap;

/** Loop automation. Beginning a new pass on a control replaces that control's previous take. */
final class NoutParameterClip {
    static final int TICKS = 4096, POINTS = 2048;
    static final int STRIDE = NoutSamplePatch.PARAMETERS;
    final TreeMap<Integer, TreeMap<Integer, Integer>> lanes = new TreeMap<>();
    static final int MAX_SLEW_MS = 500;
    static final int DEFAULT_LENGTH = 4000, DEFAULT_SLEW = 35;
    int length = DEFAULT_LENGTH, slewMs = DEFAULT_SLEW;
    // Keep mix IDs outside the engine control range so patch strides can grow.
    static final int MIX_BASE = 0x4000, ENSEMBLE = 4;
    static final String[] MIX_NAMES = {"LEVEL", "PAN", "DELAY SEND", "REVERB SEND", "ENSEMBLE SEND"};

    static int mixKey(int path, int control) { return MIX_BASE + path * MIX_NAMES.length + control; }

    static int pathOf(int key) { return key < MIX_BASE ? key / STRIDE : (key - MIX_BASE) / MIX_NAMES.length; }

    static int controlOf(int key) { return key < MIX_BASE ? key % STRIDE : (key - MIX_BASE) % MIX_NAMES.length; }

    static boolean discrete(int key) {
        return key < MIX_BASE && NoutSamplePatch.CONTROLS[key % STRIDE].discrete();
    }

    boolean hasMix(int path) {
        if (lanes.isEmpty()) return false;
        int first = mixKey(path, 0);
        Integer id = lanes.ceilingKey(first);
        return id != null && id < first + MIX_NAMES.length;
    }
    private int points;

    int tick(long millis) { return (int) (Math.floorMod(millis, length) * TICKS / length); }

    boolean record(int parameter, int tick, int before, int value, boolean replace) {
        TreeMap<Integer, Integer> lane = lanes.get(parameter);
        if (replace || lane == null) {
            int remaining = points - (lane == null ? 0 : lane.size());
            if (remaining > POINTS - 3) return false;
            points = remaining;
            lane = new TreeMap<>();
            lanes.put(parameter, lane);
            lane.put(0, before);
            if (tick > 1) lane.put(tick - 1, before);
            points += lane.size();
        }
        if (points < POINTS || lane.containsKey(tick)) {
            if (lane.put(tick, value) == null) points++;
            return true;
        }
        return false;
    }

    boolean playsPath(int path) {
        if (lanes.isEmpty()) return false;
        int first = path * STRIDE;
        Integer parameter = lanes.ceilingKey(first);
        return parameter != null && parameter < first + STRIDE;
    }

    int value(int parameter, int tick, int fallback) {
        return Math.round(target(parameter, tick, fallback));
    }

    float target(int parameter, int tick, int fallback) {
        TreeMap<Integer, Integer> lane = lanes.get(parameter);
        if (lane == null || lane.isEmpty()) return fallback;
        Map.Entry<Integer, Integer> lower = lane.floorEntry(tick);
        Map.Entry<Integer, Integer> upper = lane.higherEntry(tick);
        if (lower == null) return lane.firstEntry().getValue();
        if (upper == null || discrete(parameter)) return lower.getValue();
        float fraction = (tick - lower.getKey()) / (float) (upper.getKey() - lower.getKey());
        return lower.getValue() + (upper.getValue() - lower.getValue()) * fraction;
    }

    NoutParameterClip copy() {
        NoutParameterClip result = new NoutParameterClip();
        result.length = length;
        result.slewMs = slewMs;
        result.points = points;
        lanes.forEach((param, lane) -> result.lanes.put(param, new TreeMap<>(lane)));
        return result;
    }

    boolean same(NoutParameterClip other) {
        return length == other.length && slewMs == other.slewMs && lanes.equals(other.lanes);
    }

    void clear() { lanes.clear(); points = 0; }

    void writeCurves(DataOutputStream out) throws IOException { writeCurves(out, STRIDE); }

    void writeCurves(DataOutputStream out, int stride) throws IOException {
        out.writeShort(points);
        for (Map.Entry<Integer, TreeMap<Integer, Integer>> lane : lanes.entrySet()) {
            for (Map.Entry<Integer, Integer> point : lane.getValue().entrySet()) {
                int key = lane.getKey();
                out.writeShort(key >= MIX_BASE ? key : pathOf(key) * stride + controlOf(key));
                out.writeShort(point.getKey());
                out.writeShort(point.getValue());
            }
        }
        out.writeShort(slewMs);
    }

    static NoutParameterClip readCurves(DataInputStream in, int length, int stride, boolean hasSlew, boolean wideKey, boolean mixKeys) throws IOException {
        NoutParameterClip clip = new NoutParameterClip();
        clip.length = length;
        int size = in.readUnsignedShort();
        if (clip.length < 250 || clip.length > 30_000 || size > POINTS) throw new IOException("Invalid clip");
        for (int i = 0; i < size; i++) {
            int key = wideKey ? in.readUnsignedShort() : in.readUnsignedByte();
            int tick = in.readUnsignedShort(), value = in.readShort();
            if (tick >= TICKS) throw new IOException("Invalid clip time");
            if (mixKeys && key >= MIX_BASE) {
                int min = controlOf(key) == RoutSynth.Mix.PAN.ordinal() ? -100 : 0;
                if (pathOf(key) >= GestureEngine.LANES || value < min || value > 100)
                    throw new IOException("Invalid mixer clip point");
            } else {
                int lane = key / stride, parameter = key % stride;
                if (lane >= GestureEngine.LANES || value < NoutSamplePatch.CONTROLS[parameter].min
                        || value > NoutSamplePatch.CONTROLS[parameter].max) throw new IOException("Invalid clip point");
                key = lane * STRIDE + parameter;
            }
            if (clip.lanes.computeIfAbsent(key, ignored -> new TreeMap<>()).put(tick, value) != null)
                throw new IOException("Duplicate clip point");
            clip.points++;
        }
        if (hasSlew) {
            clip.slewMs = in.readUnsignedShort();
            if (clip.slewMs > MAX_SLEW_MS) throw new IOException("Invalid clip slew");
        }
        return clip;
    }
}
