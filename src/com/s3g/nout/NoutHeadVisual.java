package com.s3g.nout;

import java.util.concurrent.atomic.AtomicLongArray;

/** Small, allocation-free audio snapshots. The UI never reads live voice objects. */
final class NoutHeadVisual {
    private static final long CYCLE_MASK = (1L << 18) - 1;
    final AtomicLongArray grains;
    volatile long waves;
    volatile int formant;
    volatile long pulsar;
    volatile int feedback, fissure;

    NoutHeadVisual(int grainCount) { grains = new AtomicLongArray(grainCount); }

    void publishGrains(NoutPlayback playback) {
        for (int index = 0; index < playback.voices.length; index++) {
            NoutPlayback.Voice voice = playback.voices[index];
            long value = 0;
            if (voice.active()) {
                int pan = 128 + Math.round(127 * (voice.right - voice.left) / (voice.right + voice.left));
                int strength = 1 + Math.round(126 * voice.envelope());
                value = phaseBits(voice.a) | (phaseBits(voice.b) << 16)
                        | ((long) voice.inner << 32) | ((long) voice.outer << 35)
                        | ((long) pan << 38) | ((long) strength << 46)
                        | (voice.outerGain > .02f ? 1L << 53 : 0L);
            }
            grains.set(index, value);
        }
    }

    private static long phaseBits(double phase) { return (long) (phase * 65536) & 65535L; }

    static float grainPhase(long value, boolean outer) { return ((value >>> (outer ? 16 : 0)) & 65535L) / 65536f; }
    static int grainRing(long value, boolean outer) { return (int) ((value >>> (outer ? 35 : 32)) & 7); }
    static float grainPan(long value) { return (((value >>> 38) & 255) - 128) / 127f; }
    static float grainStrength(long value) { return ((value >>> 46) & 127) / 127f; }
    static boolean grainBlends(long value) { return (value & (1L << 53)) != 0; }

    static long wave(int first, int current, int count, int repeat, int repeats, int detail, int ring) {
        return (first & CYCLE_MASK) | ((current & CYCLE_MASK) << 18) | ((long) count << 36)
                | ((long) repeat << 42) | ((long) repeats << 47) | ((long) detail << 52) | ((long) ring << 55);
    }

    static int waveFirst(long value) { return (int) (value & CYCLE_MASK); }
    static int waveCurrent(long value) { return (int) ((value >>> 18) & CYCLE_MASK); }
    static int waveCount(long value) { return (int) ((value >>> 36) & 63); }
    static int waveRepeat(long value) { return (int) ((value >>> 42) & 31); }
    static int waveRepeats(long value) { return (int) ((value >>> 47) & 31); }
    static int waveDetail(long value) { return (int) ((value >>> 52) & 7); }
    static int waveRing(long value) { return (int) ((value >>> 55) & 7); }

    static long pulsar(int ring, float from, float to, float duration, int active, boolean limited) {
        return Math.round(from * 65535) | ((long) Math.round(to * 65535) << 16)
                | ((long) Math.round(duration * 10) << 32) | ((long) active << 46)
                | ((long) ring << 49) | (limited ? 1L << 52 : 0L);
    }

    static float pulsarStart(long value) { return (value & 65535L) / 65535f; }
    static float pulsarEnd(long value) { return ((value >>> 16) & 65535L) / 65535f; }
    static float pulsarDuration(long value) { return ((value >>> 32) & 16383L) / 10f; }
    static int pulsarActive(long value) { return (int) ((value >>> 46) & 7); }
    static int pulsarRing(long value) { return (int) ((value >>> 49) & 7); }
    static boolean pulsarLimited(long value) { return (value & (1L << 52)) != 0; }

    static int formant(float detected, float pulse, float voiced) {
        return Math.min(2047, Math.round(detected)) | (Math.min(8191, Math.round(pulse)) << 11)
                | (Math.round(voiced * 255) << 24);
    }

    static int detected(int packed) { return packed & 2047; }
    static int pulse(int packed) { return (packed >>> 11) & 8191; }
    static float voiced(int packed) { return (packed >>> 24) / 255f; }
}
