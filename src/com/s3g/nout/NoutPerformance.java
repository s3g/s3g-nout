package com.s3g.nout;

/** Runtime DSP budget. Standard NOUT remains compatible with older tablets; THOR is the high tier. */
final class NoutPerformance {
    static final NoutPerformance STANDARD = new NoutPerformance(
            "Legacy", false, 120, 16, 28_800, 4, 4, 2.9, 1.9, 192, 32,
            6_000, 6_000, 3_000, 2_000);
    static final NoutPerformance THOR = new NoutPerformance(
            "Thor High", true, 240, 32, 96_000, 8, 8, 4.8, 3.2, 512, 16,
            16_000, 12_000, 8_000, 4_000);

    final String label;
    final boolean high;
    final int maxGrainDensity, grainVoices, grainBudget;
    final int formantVoices, pulsarVoices;
    final double pulsarOverlap, crowdedPulsarOverlap;
    final int waveformPoints, visualFrameMs;
    final int layersCost, formantCost, pulsarCost, wavesCost;

    private NoutPerformance(String label, boolean high, int maxGrainDensity, int grainVoices, int grainBudget,
                            int formantVoices, int pulsarVoices, double pulsarOverlap,
                            double crowdedPulsarOverlap, int waveformPoints, int visualFrameMs,
                            int layersCost, int formantCost, int pulsarCost, int wavesCost) {
        this.label = label;
        this.high = high;
        this.maxGrainDensity = maxGrainDensity;
        this.grainVoices = grainVoices;
        this.grainBudget = grainBudget;
        this.formantVoices = formantVoices;
        this.pulsarVoices = pulsarVoices;
        this.pulsarOverlap = pulsarOverlap;
        this.crowdedPulsarOverlap = crowdedPulsarOverlap;
        this.waveformPoints = waveformPoints;
        this.visualFrameMs = visualFrameMs;
        this.layersCost = layersCost;
        this.formantCost = formantCost;
        this.pulsarCost = pulsarCost;
        this.wavesCost = wavesCost;
    }

    static NoutPerformance forThor(boolean thor) { return thor ? THOR : STANDARD; }
}
