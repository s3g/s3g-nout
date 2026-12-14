package com.s3g.midixy;

import java.util.Arrays;

/** Per-lane MIDI 1.0 routing. The paired map is stable for Trill compatibility. */
final class GestureMidiMap {
    static final int OFF = -1;
    static final int MAX_CC = 119;
    static final int GATE = 5;
    static final int READY = 6;
    static final int SIGNALS = 7;
    static final int LSB_OFFSET = 32;
    private static final int SIZE = GestureEngine.LANES * SIGNALS;
    private static final int[] TRILL_BASE = {0, 6, 12, 18, 24, 80, 90};
    private static final int[] STANDARD_BASE = {16, 22, 70, 76, 102, 108, 114};
    private static final String[] NAMES = {"X", "Y", "Z", "VX", "VY", "Gate", "Ready"};

    final boolean paired;
    private final int[] standard;

    GestureMidiMap(boolean paired, int[] standard) {
        String problem = validate(standard);
        if (problem != null) throw new IllegalArgumentException(problem);
        this.paired = paired;
        this.standard = standard.clone();
    }

    static int[] defaults() {
        int[] cc = new int[SIZE];
        for (int lane = 0; lane < GestureEngine.LANES; lane++) {
            for (int signal = 0; signal < SIGNALS; signal++) {
                cc[index(lane, signal)] = STANDARD_BASE[signal] + lane;
            }
        }
        return cc;
    }

    static GestureMidiMap fromPreference(boolean paired, String stored) {
        if (stored != null) {
            String[] parts = stored.split(",", -1);
            if (parts.length == SIZE) {
                try {
                    int[] cc = new int[SIZE];
                    for (int i = 0; i < cc.length; i++) cc[i] = Integer.parseInt(parts[i]);
                    return new GestureMidiMap(paired, cc);
                } catch (IllegalArgumentException ignored) {
                    // Older or incomplete preferences fall back to the default assignments.
                }
            }
        }
        return new GestureMidiMap(paired, defaults());
    }

    String preference() {
        StringBuilder result = new StringBuilder();
        for (int cc : standard) {
            if (result.length() != 0) result.append(',');
            result.append(cc);
        }
        return result.toString();
    }

    int[] standardCopy() {
        return standard.clone();
    }

    int cc(int lane, int signal) {
        return paired ? TRILL_BASE[signal] + lane : standard[index(lane, signal)];
    }

    String formatLabel() {
        return paired ? "14-bit CC" : "7-bit CC";
    }

    boolean sameOutput(GestureMidiMap other) {
        return paired == other.paired && (paired || Arrays.equals(standard, other.standard));
    }

    int quantize(int value14) {
        return paired ? value14 : (value14 * 127 + 8191) / 16383;
    }

    static int index(int lane, int signal) {
        return lane * SIGNALS + signal;
    }

    static String signalName(int signal) {
        return NAMES[signal];
    }

    static String validate(int[] values) {
        if (values.length != SIZE) return "Wrong number of assignments";
        int[] owners = new int[MAX_CC + 1];
        Arrays.fill(owners, OFF);
        for (int i = 0; i < values.length; i++) {
            int cc = values[i];
            if (cc == OFF) continue;
            if (cc < 0 || cc > MAX_CC) return "Use CC 0–119 or leave the field blank";
            if (owners[cc] != OFF) {
                return "CC " + cc + " is assigned to " + describe(owners[cc])
                        + " and " + describe(i);
            }
            owners[cc] = i;
        }
        return null;
    }

    private static String describe(int index) {
        return "lane " + (index / SIGNALS + 1) + " " + signalName(index % SIGNALS);
    }
}
