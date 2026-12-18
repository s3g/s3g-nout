package com.s3g.midixy;

import static com.s3g.midixy.NoutSamplePatch.*;

/** Path gate and stereo low-pass after the engine's grains, readers, or spectral output. */
final class NoutEnvelope {
    private final int rate;
    private final float msPerFrame, gainSlew;
    private NoutSamplePatch patch;
    private boolean held, ampEnabled, filterEnabled;
    private int age, released, cutoffCountdown;
    private float ampFrom, lastAmp = 1, lastFilter, releaseAmp, releaseFilter;
    private float ampRelease, filterRelease;
    private double baseLog, depthLog;
    private float resonance, g, targetG, filterMix, ic1L, ic2L, ic1R, ic2R;
    float left, right;

    NoutEnvelope(int rate) {
        this.rate = rate;
        msPerFrame = 1000f / rate;
        gainSlew = (float) -Math.expm1(-1 / (.0007 * rate));
    }

    static boolean timedControl(int parameter) {
        return parameter == AMP_ATTACK || parameter == AMP_DECAY || parameter == AMP_RELEASE
                || parameter == FILTER_ATTACK || parameter == FILTER_DECAY || parameter == FILTER_RELEASE;
    }

    static int timePosition(int ms, int max) {
        return (int) Math.round(1000 * Math.cbrt(ms / (double) max));
    }

    static int timeAtPosition(int position, int max) {
        double t = position / 1000d;
        return (int) Math.round(max * t * t * t);
    }

    static int auditionGateMs(NoutSamplePatch patch) {
        int amp = patch.values[AMP_ATTACK] + patch.values[AMP_DECAY];
        int filter = movingFilter(patch) ? patch.values[FILTER_ATTACK] + patch.values[FILTER_DECAY] : 0;
        return Math.max(1200, Math.max(amp, filter) + 250);
    }

    private static boolean shapesAmplitude(NoutSamplePatch patch) {
        return patch.value(AMP_ATTACK) > 0 || patch.value(AMP_SUSTAIN) < 100 || patch.value(AMP_RELEASE) > 0;
    }

    private static boolean movingFilter(NoutSamplePatch patch) {
        return patch.value(FILTER_PEAK) > 0 || patch.value(FILTER_AMOUNT) != 0;
    }

    static boolean shapesPath(NoutSamplePatch patch) {
        return shapesAmplitude(patch) || movingFilter(patch);
    }

    static float shape(NoutSamplePatch patch, int first, float ms) {
        float attack = patch.value(first), decay = patch.value(first + 1);
        float sustain = patch.value(first + 2) * .01f;
        if (ms < attack) {
            return attackShape(ms / attack, patch.value(first + 4));
        }
        float elapsed = ms - attack;
        return elapsed < decay ? 1 + (sustain - 1) * elapsed / decay : sustain;
    }

    static float attackShape(float t, float curve) {
        return t + curve * .01f * t * (1 - t);
    }

    static double depth(NoutSamplePatch patch) {
        float peak = patch.value(FILTER_PEAK);
        return peak > 0 ? Math.log(Math.max(40, peak) / patch.value(FILTER_CUTOFF))
                : Math.log(2) * .04 * patch.value(FILTER_AMOUNT);
    }

    void prepare(NoutSamplePatch next) {
        if (patch == next) return;
        patch = next;
        ampRelease = patch.value(AMP_RELEASE);
        filterRelease = patch.value(FILTER_RELEASE);
        ampEnabled = shapesAmplitude(patch);
        filterEnabled = patch.value(FILTER_CUTOFF) < 20000 || patch.value(FILTER_RESONANCE) > 0
                || movingFilter(patch);
        if (filterEnabled) {
            baseLog = Math.log(patch.value(FILTER_CUTOFF));
            depthLog = depth(patch);
            resonance = 2f - .0183f * patch.value(FILTER_RESONANCE);
            cutoffCountdown = 0;
        }
    }

    void start(boolean fromSilence) {
        ampFrom = fromSilence ? 0 : lastAmp;
        if (fromSilence) {
            lastAmp = ampEnabled ? 0 : 1;
            lastFilter = ic1L = ic2L = ic1R = ic2R = g = filterMix = 0;
            cutoffCountdown = 0;
        }
        held = true;
        age = 0;
    }

    void followGate(NoutEnvelope active) {
        // A second source entering an open path joins its current attack/decay.
        if (!active.held) return;
        age = active.age;
        ampFrom = active.ampFrom;
        lastAmp = active.lastAmp;
        lastFilter = active.lastFilter;
    }

    void release() {
        held = false;
        released = 0;
        releaseAmp = lastAmp;
        releaseFilter = lastFilter;
    }

    boolean releasingSource() { return !held && ampRelease > released * msPerFrame; }

    void apply(float l, float r) {
        float ms = (held ? age : released) * msPerFrame;
        if (held && age < rate * 10) age++;
        if (!held && released < rate * 5) released++;
        if (ampEnabled) {
            float next;
            if (held) {
                next = shape(patch, AMP_ATTACK, ms);
                if (ms < patch.value(AMP_ATTACK)) next = ampFrom + (1 - ampFrom) * next;
            } else next = ampRelease > 0 ? releaseAmp * Math.max(0, 1 - ms / ampRelease) : releaseAmp;
            lastAmp += (next - lastAmp) * gainSlew;
        } else lastAmp = 1;

        if (filterEnabled) {
            lastFilter = held ? shape(patch, FILTER_ATTACK, ms)
                    : filterRelease > 0 ? releaseFilter * Math.max(0, 1 - ms / filterRelease) : 0;
            if (cutoffCountdown-- <= 0) {
                double cutoff = Math.min(rate * .42, Math.max(40, Math.exp(baseLog + depthLog * lastFilter)));
                targetG = (float) Math.tan(Math.PI * cutoff / rate);
                if (g == 0) g = targetG;
                cutoffCountdown = 15;
            }
        }
        if (filterEnabled || filterMix > .0001f) {
            filterMix += ((filterEnabled ? 1 : 0) - filterMix) * gainSlew;
            g += (targetG - g) * gainSlew;
            float a1 = 1 / (1 + g * (g + resonance)), a2 = g * a1, a3 = g * a2;
            float inputL = l - ic2L, inputR = r - ic2R;
            float bandL = a1 * ic1L + a2 * inputL, bandR = a1 * ic1R + a2 * inputR;
            float filteredL = ic2L + a2 * ic1L + a3 * inputL;
            float filteredR = ic2R + a2 * ic1R + a3 * inputR;
            ic1L = 2 * bandL - ic1L;
            ic1R = 2 * bandR - ic1R;
            ic2L = 2 * filteredL - ic2L;
            ic2R = 2 * filteredR - ic2R;
            l += filterMix * (filteredL - l);
            r += filterMix * (filteredR - r);
        } else if (filterMix > 0) {
            lastFilter = ic1L = ic2L = ic1R = ic2R = g = filterMix = 0;
        }
        left = l * lastAmp;
        right = r * lastAmp;
    }
}
