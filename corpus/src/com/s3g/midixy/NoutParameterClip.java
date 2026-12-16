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
    static final int PARAMS = GestureEngine.LANES * STRIDE;
    final TreeMap<Integer, TreeMap<Integer, Integer>> lanes = new TreeMap<>();
    static final int MAX_SLEW_MS = 500;
    static final int DEFAULT_LENGTH = 4000, DEFAULT_SLEW = 35;
    int length = DEFAULT_LENGTH, slewMs = DEFAULT_SLEW;
    boolean enabled = true;
    private int points;

    int tick(long millis) { return (int) (Math.floorMod(millis, length) * TICKS / length); }

    void record(int parameter, int tick, int before, int value, boolean replace) {
        TreeMap<Integer, Integer> lane = lanes.get(parameter);
        if (replace || lane == null) {
            int remaining = points - (lane == null ? 0 : lane.size());
            if (remaining > POINTS - 3) return;
            points = remaining;
            lane = new TreeMap<>();
            lanes.put(parameter, lane);
            lane.put(0, before);
            if (tick > 1) lane.put(tick - 1, before);
            points += lane.size();
        }
        if (points < POINTS || lane.containsKey(tick)) {
            if (lane.put(tick, value) == null) points++;
        }
    }

    boolean playsPath(int path) {
        if (!enabled || lanes.isEmpty()) return false;
        int first = path * STRIDE;
        Integer parameter = lanes.ceilingKey(first);
        return parameter != null && parameter < first + STRIDE;
    }

    int value(int parameter, int tick, int fallback) {
        return Math.round(target(parameter, tick, fallback));
    }

    float target(int parameter, int tick, int fallback) {
        TreeMap<Integer, Integer> lane = lanes.get(parameter);
        if (!enabled || lane == null || lane.isEmpty()) return fallback;
        Map.Entry<Integer, Integer> lower = lane.floorEntry(tick);
        Map.Entry<Integer, Integer> upper = lane.higherEntry(tick);
        if (lower == null) return lane.firstEntry().getValue();
        if (upper == null || NoutSamplePatch.CONTROLS[parameter % STRIDE].discrete()) return lower.getValue();
        float fraction = (tick - lower.getKey()) / (float) (upper.getKey() - lower.getKey());
        return lower.getValue() + (upper.getValue() - lower.getValue()) * fraction;
    }

    NoutParameterClip copy() {
        NoutParameterClip result = new NoutParameterClip();
        result.length = length;
        result.slewMs = slewMs;
        result.enabled = enabled;
        result.points = points;
        lanes.forEach((param, lane) -> result.lanes.put(param, new TreeMap<>(lane)));
        return result;
    }

    boolean same(NoutParameterClip other) {
        return enabled == other.enabled && length == other.length && slewMs == other.slewMs && lanes.equals(other.lanes);
    }

    void clear() { lanes.clear(); points = 0; }

    void write(DataOutputStream out) throws IOException {
        out.writeShort(length);
        out.writeBoolean(enabled);
        out.writeShort(points);
        for (Map.Entry<Integer, TreeMap<Integer, Integer>> lane : lanes.entrySet()) {
            for (Map.Entry<Integer, Integer> point : lane.getValue().entrySet()) {
                out.writeShort(lane.getKey());
                out.writeShort(point.getKey());
                out.writeShort(point.getValue());
            }
        }
        out.writeShort(slewMs);
    }

    static NoutParameterClip read(DataInputStream in, int stride, boolean hasSlew, boolean wideKey) throws IOException {
        NoutParameterClip clip = new NoutParameterClip();
        clip.length = in.readUnsignedShort();
        clip.enabled = in.readBoolean();
        int size = in.readUnsignedShort();
        if (clip.length < 250 || clip.length > 30_000 || size > POINTS) throw new IOException("Invalid clip");
        for (int i = 0; i < size; i++) {
            int key = wideKey ? in.readUnsignedShort() : in.readUnsignedByte();
            int tick = in.readUnsignedShort(), value = in.readShort();
            int parameter = key % stride;
            int lane = key / stride;
            if (lane >= GestureEngine.LANES || tick >= TICKS || value < NoutSamplePatch.CONTROLS[parameter].min
                    || value > NoutSamplePatch.CONTROLS[parameter].max) throw new IOException("Invalid clip point");
            clip.record(lane * NoutSamplePatch.PARAMETERS + parameter, tick, value, value, false);
        }
        if (hasSlew) {
            clip.slewMs = in.readUnsignedShort();
            if (clip.slewMs > MAX_SLEW_MS) throw new IOException("Invalid clip slew");
        }
        return clip;
    }
}
