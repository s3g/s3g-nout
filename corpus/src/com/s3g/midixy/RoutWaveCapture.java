package com.s3g.midixy;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.concurrent.locks.LockSupport;

/** Stereo PCM tap with a preallocated single-producer queue and an independent file writer. */
final class RoutWaveCapture {
    interface Result { void done(File file, Exception error); }

    private static final int QUEUE = 256, HEADER = 44, CHANNELS = 2;
    private static final long MAX_DATA = (0xffff_ffffL - 36) & ~3L;
    private final short[][] blocks;
    private final int[] sizes = new int[QUEUE];
    private final File target;
    private final Result result;
    private final Thread writer;
    private volatile long published, consumed;
    private volatile boolean accepting = true, copying;
    private volatile Exception failure;
    private int rate;

    RoutWaveCapture(File target, int blockSamples, Result result) {
        this.target = target;
        this.result = result;
        blocks = new short[QUEUE][blockSamples];
        writer = new Thread(this::write, "SLAB WAV writer");
        writer.start();
    }

    void offer(short[] pcm, int samples, int sampleRate) {
        if (!accepting || samples == 0) return;
        copying = true;
        try {
            if (!accepting) return;
            if (rate == 0) rate = sampleRate;
            if (sampleRate != rate) {
                // Finish this take at its original sample rate.
                stop();
                return;
            }
            long position = published;
            if (position - consumed == QUEUE) {
                failure = new IOException("WAV recording storage could not keep up");
                stop();
                return;
            }
            int slot = (int) (position % QUEUE);
            System.arraycopy(pcm, 0, blocks[slot], 0, samples);
            sizes[slot] = samples;
            published = position + 1;
        } finally {
            copying = false;
            LockSupport.unpark(writer);
        }
    }

    void stop() {
        accepting = false;
        LockSupport.unpark(writer);
    }

    private void write() {
        File parent = target.getParentFile();
        File partial = new File(parent, target.getName() + ".partial");
        File complete = null;
        Exception error = null;
        try {
            if (!parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
                throw new IOException("Cannot create the recordings folder");
            }
            long length = 0;
            byte[] bytes = new byte[blocks[0].length * Short.BYTES];
            try (RandomAccessFile out = new RandomAccessFile(partial, "rw")) {
                out.setLength(0);
                out.seek(HEADER);
                while (accepting || copying || consumed < published) {
                    long position = consumed;
                    if (position == published) {
                        LockSupport.park(this);
                        continue;
                    }
                    int slot = (int) (position % QUEUE);
                    int count = sizes[slot];
                    int size = count * Short.BYTES;
                    if (length + size > MAX_DATA) { stop(); break; }
                    short[] block = blocks[slot];
                    for (int i = 0; i < count; i++) {
                        int sample = block[i];
                        bytes[i * 2] = (byte) sample;
                        bytes[i * 2 + 1] = (byte) (sample >>> 8);
                    }
                    consumed = position + 1;
                    out.write(bytes, 0, size);
                    length += size;
                }
                if (length > 0) {
                    out.seek(0);
                    writeHeader(out, rate, length);
                    out.getFD().sync();
                }
            }
            if (length > 0) {
                if (!partial.renameTo(target)) throw new IOException("Cannot finish the WAV recording");
                complete = target;
            }
            error = failure;
        } catch (IOException | RuntimeException unavailable) {
            error = unavailable;
        } finally {
            stop();
            if (partial.exists()) partial.delete();
            result.done(complete, error);
        }
    }

    private static void writeHeader(RandomAccessFile out, int rate, long length) throws IOException {
        out.writeBytes("RIFF");
        out.writeInt(Integer.reverseBytes((int) (length + 36)));
        out.writeBytes("WAVEfmt ");
        out.writeInt(Integer.reverseBytes(16));
        out.writeShort(Short.reverseBytes((short) 1));
        out.writeShort(Short.reverseBytes((short) CHANNELS));
        out.writeInt(Integer.reverseBytes(rate));
        out.writeInt(Integer.reverseBytes(rate * CHANNELS * Short.BYTES));
        out.writeShort(Short.reverseBytes((short) (CHANNELS * Short.BYTES)));
        out.writeShort(Short.reverseBytes((short) 16));
        out.writeBytes("data");
        out.writeInt(Integer.reverseBytes((int) length));
    }
}
