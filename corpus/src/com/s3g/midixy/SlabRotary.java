package com.s3g.midixy;

import static com.s3g.midixy.RoutPercussionMix.Bus.ROTARY;

/** Stereo horn and drum from s3g Thru's stereoBlock, before SLAB's tape stage. */
final class SlabRotary {
    private final int rate;
    private final float[] lowLine, highLine;
    private final float knobSlew, mixSlew;
    private RoutPercussionMix.Settings previous;
    private int head, valid;
    private float pan = -1, depth = .7f, width = 1, hornGain = 1, drumGain = 1, crossover, mix;
    private float targetPan, targetDepth, targetWidth, targetHornGain, targetDrumGain, targetCross, targetMix;
    private float hornHz = .8f, drumHz = .656f, speed, ramp;
    private float hornSin, hornCos = 1, drumSin = 1, drumCos, low;
    private boolean idle = true;

    SlabRotary(int rate) {
        this.rate = rate;
        lowLine = new float[Math.max(4, (int) Math.ceil(.008 * rate) + 2)];
        highLine = new float[lowLine.length];
        knobSlew = (float) -Math.expm1(-1d / (.005 * rate));
        mixSlew = (float) -Math.expm1(-1d / (.012 * rate));
    }

    void configure(RoutPercussionMix.Settings settings) {
        if (previous == settings) return;
        targetPan = settings.value(ROTARY, 0) * .01f;
        speed = settings.value(ROTARY, 1) * .01f;
        targetDepth = settings.value(ROTARY, 2) * .01f;
        targetWidth = settings.value(ROTARY, 3) * .01f;
        ramp = rate * .001f * settings.value(ROTARY, 4);
        float balance = settings.value(ROTARY, 5) * .01f;
        targetHornGain = (float) Math.sqrt(1 + balance);
        targetDrumGain = (float) Math.sqrt(1 - balance);
        targetCross = (float) -Math.expm1(-2 * Math.PI * settings.value(ROTARY, 6) / rate);
        targetMix = settings.value(ROTARY, 7) * .01f;
        if (previous == null) crossover = targetCross;
        previous = settings;
    }

    void process(float[] stereo, int start, int end) {
        if (targetMix == 0 && mix < .00001f && targetPan == -1 && pan < -.9999f) {
            mix = 0;
            pan = -1;
            idle = true;
            return;
        }
        if (idle) {
            valid = 0;
            low = 0;
            idle = false;
        }
        int frames = end - start;
        hornHz += (speed - hornHz) * (float) -Math.expm1(-frames / ramp);
        drumHz += (.82f * speed - drumHz) * (float) -Math.expm1(-frames / (1.6f * ramp));
        double h = 2 * Math.PI * hornHz / rate, d = 2 * Math.PI * drumHz / rate;
        float hs = (float) Math.sin(h), hc = (float) Math.cos(h);
        float ds = (float) Math.sin(d), dc = (float) Math.cos(d);
        for (int frame = start; frame < end; frame++) {
            int i = 2 * frame;
            pan += (targetPan - pan) * knobSlew;
            mix += (targetMix - mix) * mixSlew;
            if (targetMix == 1 && mix > .9999f) mix = 1;
            if (Math.abs(targetPan - pan) < .0001f) pan = targetPan;
            depth += (targetDepth - depth) * knobSlew;
            width += (targetWidth - width) * knobSlew;
            hornGain += (targetHornGain - hornGain) * knobSlew;
            drumGain += (targetDrumGain - drumGain) * knobSlew;
            crossover += (targetCross - crossover) * knobSlew;
            float mid = .5f * (stereo[i] + stereo[i + 1]);
            float side = -.5f * pan * (stereo[i] - stereo[i + 1]);
            float dryL = mid + side, dryR = mid - side;
            low += crossover * (mid - low);
            lowLine[head] = low;
            highLine[head] = mid - low;
            float hornLag = .00085f * depth * hornCos, drumLag = .00038f * depth * drumCos;
            float hornPan = .52f * depth * hornSin, drumPan = .34f * depth * drumSin;
            float retainedSide = side * (.55f + .15f * depth * hornCos);
            float left = hornGain * (1 - hornPan) * tap(highLine, .0032f + hornLag)
                    + drumGain * (1 - drumPan) * tap(lowLine, .0046f + drumLag) + retainedSide;
            float right = hornGain * (1 + hornPan) * tap(highLine, .0032f - hornLag)
                    + drumGain * (1 + drumPan) * tap(lowLine, .0046f - drumLag) - retainedSide;
            float wetMid = .5f * (left + right), wetSide = .5f * width * (left - right);
            stereo[i] = dryL + mix * (wetMid + wetSide - dryL);
            stereo[i + 1] = dryR + mix * (wetMid - wetSide - dryR);
            if (++head == lowLine.length) head = 0;
            if (valid < lowLine.length - 1) valid++;
            float nextHorn = hornCos * hc - hornSin * hs;
            hornSin = hornSin * hc + hornCos * hs;
            hornCos = nextHorn;
            float nextDrum = drumCos * dc - drumSin * ds;
            drumSin = drumSin * dc + drumCos * ds;
            drumCos = nextDrum;
        }
        float hn = (float) Math.sqrt(hornSin * hornSin + hornCos * hornCos);
        float dn = (float) Math.sqrt(drumSin * drumSin + drumCos * drumCos);
        hornSin /= hn;
        hornCos /= hn;
        drumSin /= dn;
        drumCos /= dn;
    }

    private float tap(float[] line, float seconds) {
        float delay = seconds * rate;
        return delay > valid ? 0 : RoutSynthBankFx.readDelay(line, head, delay);
    }
}
