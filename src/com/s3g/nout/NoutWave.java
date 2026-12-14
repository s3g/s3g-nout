package com.s3g.nout;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Random;

final class NoutWave {
    static final int MAX_SECONDS = 60;
    static final int LIBRARY_RATE = 48_000;
    static final int MAX_FRAMES = LIBRARY_RATE * MAX_SECONDS;

    static final class Sample {
        final short[] pcm;
        final int rate, channels, frames;
        final float peak, rms;
        volatile float[] peaks;
        volatile NoutWavesets.Map[] wavesets;
        volatile NoutFormant.Bank formants;

        Sample(short[] pcm, int rate, int channels) {
            this.pcm = pcm;
            this.rate = rate;
            this.channels = channels;
            frames = pcm.length / channels;
            int maximum = 0;
            long energy = 0;
            for (int frame = 0; frame < frames; frame++) {
                for (int channel = 0; channel < channels; channel++) {
                    int value = pcm[frame * channels + channel];
                    int magnitude = Math.abs(value);
                    maximum = Math.max(maximum, magnitude);
                    energy += (long) value * value;
                }
            }
            peak = maximum / 32768f;
            rms = (float) (Math.sqrt(energy / (double) pcm.length) / 32768);
            peaks = analyzePeaks(192, maximum);
        }

        void setPeakCount(int count) {
            count = Math.max(32, count);
            if (peaks.length != count) peaks = analyzePeaks(count, Math.max(1, Math.round(peak * 32768)));
        }

        private float[] analyzePeaks(int count, int maximum) {
            float[] result = new float[count];
            for (int frame = 0; frame < frames; frame++) {
                int bin = (int) ((long) frame * count / frames);
                for (int channel = 0; channel < channels; channel++) {
                    result[bin] = Math.max(result[bin], Math.abs(pcm[frame * channels + channel]));
                }
            }
            for (int bin = 0; bin < result.length; bin++) result[bin] /= Math.max(1, maximum);
            return result;
        }

        void prepareWavesets() {
            if (wavesets == null) wavesets = NoutWavesets.analyze(this);
        }

        void prepareFormants() {
            if (formants == null) formants = NoutFormant.analyze(this);
        }

        float matchedGain() {
            if (rms < 1f / 32768) return 1f;
            // Bring up quiet sources toward −18 dBFS RMS, while retaining peak headroom.
            return Math.max(1f, Math.min(16f, Math.min(.126f / rms, .708f / peak)));
        }
    }

    static Sample[] demos() {
        int rate = 24_000;
        double[] frequency = {74, 243, 117, 159, 311, 93};
        double[] beatLength = {0.6, 0.8, 0.3, 1.2, 0.48, 2.4};
        double[] decayRate = {7, 9, 19, 3, 13, .6};
        Sample[] result = new Sample[NoutEngine.COUNT];
        Random noise = new Random(42);
        for (int slot = 0; slot < result.length; slot++) {
            short[] pcm = new short[rate * 12 / 5 * 2];
            for (int i = 0; i < pcm.length / 2; i++) {
                double t = i / (double) rate;
                double beat = t % beatLength[slot];
                double decay = Math.exp(-beat * decayRate[slot]);
                double env = Math.min(1, beat * 220) * decay * Math.min(1, (2.4 - t) * 180);
                double phase = t * frequency[slot] * Math.PI * 2;
                double sound;
                switch (slot) {
                    case 0: sound = Math.sin(phase) * 0.72 + Math.sin(phase * 2) * 0.28; break;
                    case 1: sound = Math.sin(phase + Math.sin(phase * 1.5) * 1.7 * decay); break;
                    case 2: sound = (noise.nextDouble() * 2 - 1) * 0.7 + Math.sin(phase) * 0.3; break;
                    case 4: sound = .58 * Math.sin(phase + 1.8 * Math.sin(phase * 1.37)); break;
                    case 5: sound = .6 * Math.sin(phase) + .35 * Math.sin(phase * 1.009); break;
                    default: sound = (Math.sin(phase) + Math.sin(phase * 1.5) * 0.48) * 0.65;
                }
                pcm[i * 2] = (short) (sound * env * 16_000);
                pcm[i * 2 + 1] = (short) ((sound * 0.93 + Math.sin(phase * 0.5) * 0.07) * env * 16_000);
            }
            result[slot] = new Sample(pcm, rate, 2);
        }
        return result;
    }

    static Sample read(InputStream stream) throws IOException {
        return read(stream, false);
    }

    static Sample readImport(InputStream stream) throws IOException {
        return read(stream, true);
    }

    private static Sample read(InputStream stream, boolean convert) throws IOException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(stream, 32 * 1024));
        if (in.readInt() != 0x52494646) throw new IOException("Choose a RIFF WAV file");
        long remaining = uint32(in);
        if (in.readInt() != 0x57415645) throw new IOException("Choose a WAV file");
        remaining -= 4;
        int format = 0, channels = 0, rate = 0, bits = 0, block = 0;
        while (remaining >= 8) {
            int type = in.readInt();
            long bytes = uint32(in);
            remaining -= 8;
            long padded = bytes + (bytes & 1);
            if (padded > remaining) throw new IOException("Truncated WAV chunk");
            if (type == 0x666d7420) {
                if (bytes < 16 || bytes > 4096) throw new IOException("Invalid WAV format");
                format = uint16(in);
                channels = uint16(in);
                rate = (int) uint32(in);
                uint32(in);
                block = uint16(in);
                bits = uint16(in);
                int consumed = 16;
                if (format == 0xfffe && bytes >= 40) {
                    skip(in, 8);
                    format = uint16(in);
                    consumed = 26;
                }
                skip(in, padded - consumed);
            } else if (type == 0x64617461) {
                if (channels < 1 || channels > 2 || rate < 8_000 || rate > 96_000
                        || block != channels * (bits / 8) || block == 0
                        || !(format == 1 && (bits == 16 || bits == 24 || bits == 32)
                        || format == 3 && bits == 32)) {
                    throw new IOException("Use mono or stereo 16/24/32-bit PCM or float WAV");
                }
                long frames = bytes / block;
                if (bytes % block != 0 || frames < 2) throw new IOException("Invalid WAV audio length");
                if (frames > Math.min(MAX_FRAMES, rate * MAX_SECONDS)) {
                    throw new IOException("WAV exceeds the sample limit (60 seconds at 48 kHz)");
                }
                int samples = (int) frames * channels;
                if (convert && rate != LIBRARY_RATE) {
                    NoutResampler resampler = new NoutResampler(rate, (int) frames, channels);
                    for (int i = 0; i < samples; i++) {
                        resampler.input[resampler.inputOffset + i] = readValue(in, format, bits);
                    }
                    return resampler.convert();
                }
                short[] pcm = new short[samples];
                for (int i = 0; i < samples; i++) pcm[i] = quantize(readValue(in, format, bits));
                return new Sample(pcm, rate, channels);
            } else skip(in, padded);
            remaining -= padded;
        }
        throw new IOException("No WAV audio found");
    }

    // Decode into PCM16 amplitude units, retaining fractional precision until the final quantization.
    private static float readValue(DataInputStream in, int format, int bits) throws IOException {
        if (bits == 16) return (short) uint16(in);
        if (bits == 24) {
            int lo = in.readUnsignedByte();
            return (short) uint16(in) + lo * (1f / 256);
        }
        int value = (int) uint32(in);
        if (format == 1) return value * (1f / 65536);
        float sample = Float.intBitsToFloat(value);
        return Float.isNaN(sample) ? 0 : Math.max(-1f, Math.min(1f, sample)) * 32768f;
    }

    static short quantize(float value) {
        return (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(value)));
    }

    static void write(Sample sample, OutputStream out) throws IOException {
        int bytes = sample.pcm.length * 2;
        out.write(new byte[] {'R', 'I', 'F', 'F'});
        little(out, bytes + 36, 4);
        out.write(new byte[] {'W', 'A', 'V', 'E', 'f', 'm', 't', ' '});
        little(out, 16, 4);
        little(out, 1, 2);
        little(out, sample.channels, 2);
        little(out, sample.rate, 4);
        little(out, sample.rate * sample.channels * 2, 4);
        little(out, sample.channels * 2, 2);
        little(out, 16, 2);
        out.write(new byte[] {'d', 'a', 't', 'a'});
        little(out, bytes, 4);
        byte[] block = new byte[8192];
        for (int index = 0; index < sample.pcm.length;) {
            int count = Math.min(sample.pcm.length - index, block.length / 2);
            for (int i = 0; i < count; i++) {
                short value = sample.pcm[index++];
                block[i * 2] = (byte) value;
                block[i * 2 + 1] = (byte) (value >> 8);
            }
            out.write(block, 0, count * 2);
        }
    }

    private static int uint16(DataInputStream in) throws IOException {
        return Short.toUnsignedInt(Short.reverseBytes(in.readShort()));
    }
    private static long uint32(DataInputStream in) throws IOException {
        return Integer.toUnsignedLong(Integer.reverseBytes(in.readInt()));
    }
    private static void little(OutputStream out, int value, int bytes) throws IOException {
        for (int i = 0; i < bytes; i++) {
            out.write(value);
            value >>>= 8;
        }
    }
    private static void skip(DataInputStream in, long bytes) throws IOException {
        while (bytes > 0) {
            long skipped = in.skip(bytes);
            if (skipped == 0) {
                if (in.read() == -1) throw new EOFException("Truncated WAV file");
                skipped = 1;
            }
            bytes -= skipped;
        }
    }
}
