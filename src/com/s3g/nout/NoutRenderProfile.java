package com.s3g.nout;

import java.util.Arrays;
import java.util.Locale;

/** Bounded timing capture for the Android DSP fixture. Only the render worker writes it. */
final class NoutRenderProfile {
    private final long[] total, cpu, controls, preparation, taps, heads, bus;
    private long start, cpuStart, afterControls, beforeTaps, afterTaps, afterHeads;
    private volatile int blocks;

    NoutRenderProfile(int count) {
        total = new long[count];
        cpu = new long[count];
        preparation = new long[count];
        controls = new long[count];
        taps = new long[count];
        heads = new long[count];
        bus = new long[count];
    }

    boolean complete() { return blocks == total.length; }
    void begin(long time, long cpuTime) {
        start = time;
        cpuStart = cpuTime;
    }
    void controlsReady() { afterControls = System.nanoTime(); }
    void preparingTaps() { beforeTaps = System.nanoTime(); }
    void tapsReady() { afterTaps = System.nanoTime(); }
    void headsReady() { afterHeads = System.nanoTime(); }

    void end(long time, long cpuTime) {
        int index = blocks;
        if (index >= total.length) return;
        total[index] = time - start;
        cpu[index] = cpuTime - cpuStart;
        controls[index] = afterControls - start;
        preparation[index] = beforeTaps - afterControls;
        taps[index] = afterTaps - beforeTaps;
        heads[index] = afterHeads - afterTaps;
        bus[index] = time - afterHeads;
        blocks = index + 1;
    }

    double totalAt(int percentile) { return percentile(total, percentile); }

    String summary() {
        return String.format(Locale.US,
                "%d blocks · p50/p99 total %.3f/%.3f ms · CPU %.3f · controls %.3f · prep %.3f · taps %.3f · heads %.3f · bus %.3f ms (p99)",
                blocks, totalAt(50), totalAt(99), percentile(cpu, 99), percentile(controls, 99),
                percentile(preparation, 99), percentile(taps, 99), percentile(heads, 99), percentile(bus, 99));
    }

    private static double percentile(long[] samples, int percentile) {
        long[] sorted = samples.clone();
        Arrays.sort(sorted);
        return sorted[Math.min(sorted.length - 1, sorted.length * percentile / 100)] / 1_000_000.0;
    }
}
