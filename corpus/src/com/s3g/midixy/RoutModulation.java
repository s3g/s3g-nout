package com.s3g.midixy;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

final class RoutModulation {
    private static final String[] PATH_SIGNALS = {"X", "Y", "Z", "X VELOCITY", "Y VELOCITY"};
    static final String[] SPATIAL_SIGNALS = {"CENTER X", "CENTER Y", "SPREAD", "MOTION ENERGY", "PEAK Z"};
    static final int PATH_SIZE = PATH_SIGNALS.length;
    static final int SPATIAL_START = GestureEngine.LANES * PATH_SIZE;
    static final int SOURCES = SPATIAL_START + SPATIAL_SIGNALS.length;
    static final int MAX_MAPPINGS = 256;
    static final float MIN_CUTOFF = 40f, MAX_CUTOFF = 20_000f;
    private static final double CUTOFF_LOG_SPAN = Math.log(MAX_CUTOFF / MIN_CUTOFF);

    enum Output {
        USB("USB MIDI"), INTERNAL("INTERNAL"), BOTH("BOTH");

        final String label;
        Output(String label) { this.label = label; }
        boolean usb() { return this != INTERNAL; }
        boolean internal() { return this != USB; }
    }

    enum Mode { RANGE, OFFSET }

    enum Status {
        UNMAPPED(""), USB_ONLY("MOD USB ONLY"), WAITING("MOD WAITING FOR SOURCE"), LIVE("MOD CUTOFF");

        final String label;
        Status(String label) { this.label = label; }
    }

    enum Parameter {
        LEVEL("LEVEL"), PAN("PAN"), DELAY("DELAY SEND"), REVERB("REVERB SEND"), CUTOFF("FILTER CUTOFF");

        final String label;
        Parameter(String label) { this.label = label; }
    }

    private static final Parameter[] PARAMETERS = Parameter.values();
    private static final int STRIPS = GestureEngine.MIDI_BANKS * GestureEngine.LANES * 2;

    static String sourceLabel(int source) {
        if (source >= SPATIAL_START) return SPATIAL_SIGNALS[source - SPATIAL_START];
        return "P" + (source / PATH_SIZE + 1) + "  " + PATH_SIGNALS[source % PATH_SIZE];
    }

    static float cutoffPosition(float hz) {
        return GestureEngine.clamp((float) (Math.log(hz / MIN_CUTOFF) / CUTOFF_LOG_SPAN));
    }

    static float cutoffHz(float position) {
        return (float) (MIN_CUTOFF * Math.exp(position * CUTOFF_LOG_SPAN));
    }

    static int target(int bank, boolean synth, int strip, Parameter parameter) {
        return ((2 * bank + (synth ? 1 : 0)) * GestureEngine.LANES + strip)
                * PARAMETERS.length + parameter.ordinal();
    }

    static int targetBank(int target) { return target / (PARAMETERS.length * GestureEngine.LANES * 2); }
    static boolean targetSynth(int target) { return target / (PARAMETERS.length * GestureEngine.LANES) % 2 != 0; }
    static int targetStrip(int target) { return target / PARAMETERS.length % GestureEngine.LANES; }
    static Parameter targetParameter(int target) { return PARAMETERS[target % PARAMETERS.length]; }

    static String targetLabel(int target) {
        return RoutPercussion.bankName(targetBank(target)) + ":" + (targetSynth(target) ? "P" : "N")
                + (targetStrip(target) + 1) + "  " + targetParameter(target).label;
    }

    static final class Mapping {
        final String port;
        final int source, target, low, high, depth;
        final Mode mode;

        // A null port identifies a signal on the bank that owns the mapping.
        Mapping(String port, int source, int target, Mode mode, int low, int high, int depth) {
            this.port = port;
            this.source = source;
            this.target = target;
            this.mode = mode;
            this.low = low;
            this.high = high;
            this.depth = depth;
        }

        String sourceLabel() {
            if (port == null) return RoutModulation.sourceLabel(source);
            return "CH " + (source / 128 + 1) + "  CC " + (source % 128);
        }

        @Override public boolean equals(Object other) {
            if (!(other instanceof Mapping)) return false;
            Mapping m = (Mapping) other;
            return source == m.source && target == m.target && mode == m.mode
                    && low == m.low && high == m.high && depth == m.depth && Objects.equals(port, m.port);
        }

        @Override public int hashCode() { return Objects.hash(port, source, target, mode, low, high, depth); }
    }

    static final class Config {
        static final Config DEFAULT = new Config(Output.USB, Collections.emptyList());
        final Output output;
        final List<Mapping> mappings;

        Config(Output output, List<Mapping> mappings) {
            this.output = output;
            this.mappings = Collections.unmodifiableList(new ArrayList<>(mappings));
        }

        @Override public boolean equals(Object other) {
            if (!(other instanceof Config)) return false;
            Config config = (Config) other;
            return output == config.output && mappings.equals(config.mappings);
        }

        @Override public int hashCode() { return Objects.hash(output, mappings); }

        void write(DataOutputStream out) throws IOException {
            out.writeByte(output.ordinal());
            writeMappings(out, mappings, false);
        }

        static Config read(DataInputStream in) throws IOException {
            Output[] outputs = Output.values();
            Output output = outputs[check(in.readUnsignedByte(), 0, outputs.length - 1)];
            return new Config(output, readMappings(in, false));
        }
    }

    static void writeMappings(DataOutputStream out, List<Mapping> mappings, boolean external) throws IOException {
        out.writeShort(mappings.size());
        for (Mapping mapping : mappings) {
            if (external) out.writeUTF(mapping.port);
            out.writeShort(mapping.source);
            out.writeShort(mapping.target);
            out.writeByte(mapping.mode.ordinal());
            out.writeByte(mapping.low);
            out.writeByte(mapping.high);
            out.writeByte(mapping.depth);
        }
    }

    static List<Mapping> readMappings(DataInputStream in, boolean external) throws IOException {
        int count = check(in.readUnsignedShort(), 0, MAX_MAPPINGS);
        List<Mapping> mappings = new ArrayList<>(count);
        Mode[] modes = Mode.values();
        for (int i = 0; i < count; i++) {
            String port = external ? in.readUTF() : null;
            if (external && (port.isEmpty() || port.length() > 512)) throw new IOException("Invalid MIDI port");
            int source = check(in.readUnsignedShort(), 0, external ? 2047 : SOURCES - 1);
            int target = check(in.readUnsignedShort(), 0, STRIPS * PARAMETERS.length - 1);
            if (!targetSynth(target) && targetParameter(target) == Parameter.CUTOFF) {
                throw new IOException("Invalid modulation target");
            }
            mappings.add(new Mapping(port, source, target,
                    modes[check(in.readUnsignedByte(), 0, modes.length - 1)],
                    check(in.readUnsignedByte(), 0, 100), check(in.readUnsignedByte(), 0, 100),
                    check(in.readByte(), -100, 100)));
        }
        return Collections.unmodifiableList(mappings);
    }

    private static int check(int value, int min, int max) throws IOException {
        if (value < min || value > max) throw new IOException("Invalid modulation setting");
        return value;
    }

    /** One RANGE anchor per target, plus the sum of its OFFSET mappings. */
    static final class Frame {
        private final float[] ranges = new float[STRIPS * PARAMETERS.length];
        private final float[] offsets = new float[ranges.length];
        private final boolean[] active = new boolean[STRIPS];
        private final Status[] status = new Status[ranges.length];

        Frame() { clear(); }

        void clear() {
            Arrays.fill(ranges, Float.NaN);
            Arrays.fill(offsets, 0f);
            Arrays.fill(active, false);
            Arrays.fill(status, Status.UNMAPPED);
        }

        void apply(Mapping mapping, float value) {
            if (Float.isNaN(value)) return;
            int target = mapping.target;
            active[target / PARAMETERS.length] = true;
            status[target] = Status.LIVE;
            if (mapping.mode == Mode.RANGE) {
                ranges[target] = (mapping.low + (mapping.high - mapping.low) * value) * .01f;
            } else {
                offsets[target] += (2f * value - 1f) * mapping.depth * .01f;
            }
        }

        boolean active(int first) { return active[first / PARAMETERS.length]; }
        boolean mapped(int target) { return status[target] == Status.LIVE; }

        Status status(int target) { return status[target]; }

        void awaiting(int target, Status wanted) {
            if (status[target].ordinal() < wanted.ordinal()) status[target] = wanted;
        }

        float value(int target, float base) {
            float range = ranges[target];
            return GestureEngine.clamp((Float.isNaN(range) ? base : range) + offsets[target]);
        }
    }

    interface CcSink { void cc(int source, int value); }

    /** Streaming MIDI byte decoder, including running status and interleaved real-time bytes. */
    static final class CcDecoder {
        private int status, first = -1;

        void reset() {
            status = 0;
            first = -1;
        }

        void read(byte[] data, int offset, int count, CcSink sink) {
            for (int end = offset + count; offset < end; offset++) {
                int value = data[offset] & 255;
                if (value >= 0xf8) continue;
                if (value >= 128) {
                    status = value < 0xf0 ? value : 0;
                    first = -1;
                } else if (status != 0) {
                    int type = status & 0xf0;
                    if (type == 0xc0 || type == 0xd0) continue;
                    if (first < 0) first = value;
                    else {
                        if (type == 0xb0) sink.cc((status & 15) * 128 + first, value);
                        first = -1;
                    }
                }
            }
        }
    }

    private RoutModulation() { }
}
