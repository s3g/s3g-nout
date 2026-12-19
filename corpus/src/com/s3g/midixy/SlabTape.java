package com.s3g.midixy;

import static com.s3g.midixy.RoutPercussionMix.Bus.TAPE;

/** Port of the aligned record head, mechanical transport and stereo noise in Thru's tapeBlock. */
final class SlabTape {
    private static final float[] FRESH = {21000, 19000, 16500, 13000, 9000};
    private static final float[] WORN = {8500, 7600, 6500, 5200, 3800};
    private static final float[] WIDTH = {1, .985f, .955f, .90f, .80f};
    private static final float[] HEAD = {.015f, .020f, .030f, .045f, .065f};
    private static final float[] SATURATION = {.015f, .025f, .040f, .065f, .10f};
    private static final float[] HISS_CUTOFF = {19000, 17500, 15500, 12500, 9000};

    private final int rate;
    private final float[][] history;
    private final float[] low = new float[2], head = new float[2], crinkleLow = new float[2];
    private final float[] hissLow = new float[2], hissHighpass = new float[2], wet = new float[2];
    private final int[] noise = {0x574f5746, 0x719acf35, 0x53a8c527};
    private final float slew, formatSlew, mixSlew, headPole, crinklePole, hissHighPole, driftPole;
    private RoutPercussionMix.Settings previous;
    private int write, valid, driftWait, crinkleWait, crinkleLeft, crinkleLength;
    private float mix, aligned, format, drive = .1f, age, mechanics = .05f, crinkle;
    private float targetMix, targetFormat, targetDrive, targetAge, targetMechanics, targetCrinkle;
    private float bandwidth, width = 1, headAmount, saturation, hissBand, hissGain;
    private float targetBandwidth, targetWidth, targetHead, targetSat, targetHissBand, targetHissGain;
    private float wowSin, wowCos = 1, flutterSin, flutterCos = 1, ws, wc, fs, fc;
    private float drift, driftTarget, crinkleAmplitude;
    private int inertiaFrames, gestureFrames;
    private double progress;
    private boolean active;

    SlabTape(int rate) {
        this.rate = rate;
        history = new float[2][(int) Math.ceil(2.10 * rate) + 4];
        slew = (float) -Math.expm1(-1d / (.005 * rate));
        formatSlew = (float) -Math.expm1(-1d / (.020 * rate));
        mixSlew = (float) -Math.expm1(-1d / (.012 * rate));
        driftPole = (float) -Math.expm1(-1d / (.22 * rate));
        headPole = pole(85);
        crinklePole = pole(3200);
        hissHighPole = pole(650);
    }

    static int inertiaMs(int setting) {
        return setting == 0 ? 0 : (int) Math.round(50 * Math.pow(80, (setting - 1) / 99d));
    }

    private float pole(double hz) {
        return (float) -Math.expm1(-2 * Math.PI * Math.min(hz, .45 * rate) / rate);
    }

    void configure(RoutPercussionMix.Settings settings) {
        if (previous == settings) return;
        int fmt = settings.value(TAPE, 0);
        targetFormat = fmt;
        targetDrive = settings.value(TAPE, 1) * .01f;
        targetAge = settings.value(TAPE, 2) * .01f;
        targetCrinkle = settings.value(TAPE, 3) * .01f;
        targetMechanics = settings.value(TAPE, 4) * .01f;
        int inertia = settings.value(TAPE, 5), hiss = settings.value(TAPE, 6);
        inertiaFrames = Math.round(rate * .001f * inertiaMs(inertia));
        targetHissGain = hiss == -84 ? 0 : (float) (Math.sqrt(3) * Math.pow(10, hiss / 20d));
        targetMix = settings.value(TAPE, 7) * .01f;
        float wear = targetAge * (float) Math.sqrt(targetAge);
        targetBandwidth = pole(FRESH[fmt] * Math.pow(WORN[fmt] / FRESH[fmt], wear));
        targetHissBand = pole(HISS_CUTOFF[fmt] * Math.pow(.55, wear));
        targetWidth = WIDTH[fmt] * (1 - .18f * wear);
        targetHead = HEAD[fmt] + .08f * wear;
        targetSat = SATURATION[fmt] + .22f * wear;
        double w = 2 * Math.PI * (.14 + .26 * targetMechanics + .025 * fmt) / rate;
        double f = 2 * Math.PI * (5.5 + 3 * targetMechanics + .75 * fmt) / rate;
        ws = (float) Math.sin(w);
        wc = (float) Math.cos(w);
        fs = (float) Math.sin(f);
        fc = (float) Math.cos(f);
        previous = settings;
    }

    private float random(int stream) {
        int n = noise[stream];
        n ^= n << 13;
        n ^= n >>> 17;
        n ^= n << 5;
        noise[stream] = n;
        return (n & 0xffffff) * (2f / 16777215f) - 1;
    }

    private float crease() {
        if (crinkleLeft > 0) {
            float phase = 1 - (float) crinkleLeft-- / crinkleLength;
            float t = 1 - Math.abs(2 * phase - 1);
            return crinkleAmplitude * t * t * t * (t * (t * 6 - 15) + 10);
        }
        if (crinkle < .0001f) crinkleWait = 0;
        else if (crinkleWait == 0) {
            float hz = .04f + 1.36f * crinkle * crinkle;
            crinkleWait = Math.max(1, (int) (rate / hz * (1 + .4f * random(0))));
        } else if (--crinkleWait == 0) {
            float variation = .5f + .5f * random(0);
            crinkleLength = Math.max(1, (int) (rate * (.055f + .225f * variation * (.35f + .65f * crinkle))));
            crinkleLeft = crinkleLength;
            crinkleAmplitude = crinkle * crinkle * (.25f + .75f * crinkle) * (.35f + .65f * variation);
        }
        return 0;
    }

    private float at(float[] line, int ageFrames) {
        if (ageFrames >= valid) return 0;
        int index = write - ageFrames;
        return line[index < 0 ? index + line.length : index];
    }

    private float read(float[] line, float delay) {
        int n = (int) Math.ceil(delay);
        float a = at(line, n);
        float t = n - delay;
        if (t == 0) return a;
        float z = at(line, n + 1), b = at(line, n - 1), c = at(line, n - 2);
        return ((.5f * (c - z) + 1.5f * (a - b)) * t + z - 2.5f * a + 2 * b - .5f * c)
                * t * t + .5f * (b - z) * t + a;
    }

    void process(float[] stereo, int start, int end, boolean brake) {
        if (targetMix == 0 && aligned < .00001f) {
            if (active) {
                active = false;
                progress = 0;
                valid = driftWait = crinkleLeft = crinkleWait = 0;
                aligned = mix = 0;
                for (int c = 0; c < 2; c++) low[c] = head[c] = crinkleLow[c] = hissLow[c] = hissHighpass[c] = 0;
            }
            return;
        }
        active = true;
        for (int frame = start; frame < end; frame++) {
            int index = frame * 2;
            mix += mixSlew * (targetMix - mix);
            aligned += mixSlew * ((targetMix > 0 ? 1 : 0) - aligned);
            if (aligned > .9999f && targetMix > 0) aligned = 1;
            if (mix > .9999f && targetMix == 1) mix = 1;
            format += formatSlew * (targetFormat - format);
            drive += slew * (targetDrive - drive);
            age += slew * (targetAge - age);
            crinkle += slew * (targetCrinkle - crinkle);
            mechanics += slew * (targetMechanics - mechanics);
            bandwidth += formatSlew * (targetBandwidth - bandwidth);
            width += formatSlew * (targetWidth - width);
            saturation += formatSlew * (targetSat - saturation);
            headAmount += formatSlew * (targetHead - headAmount);
            hissBand += formatSlew * (targetHissBand - hissBand);
            hissGain += slew * (targetHissGain - hissGain);
            if (driftWait-- <= 0) {
                driftTarget = random(0);
                driftWait = (int) (rate * (.45f + .25f * random(0)));
            }
            drift += driftPole * (driftTarget - drift);
            float crease = crease();
            if (progress == 0) gestureFrames = Math.max(1, inertiaFrames);
            if (brake && inertiaFrames > 0) progress = Math.min(1, progress + 1d / gestureFrames);
            else if (progress > 0) progress = Math.max(0, progress - 1d / gestureFrames);
            float stop = (float) (progress * progress);
            float travel = mechanics * mechanics * (.22f + .78f * mechanics) * (1 + .12f * format) * (1 + .35f * age);
            float wow = .68f * wowSin + .32f * drift;
            float flutter = flutterSin * (.76f + .48f * flutterCos);
            float delay = 2 + rate * (travel * (.007f + .0028f * wow + .00022f * flutter) + .00075f * crease)
                    + .5f * gestureFrames * stop;
            float sat = saturation + .34f * drive * drive;
            float rec = 1 + .9952623f * drive * drive;
            float stability = 1 - .018f * age * (.35f + .65f * age) * (.5f + .5f * drift);
            if (valid < history[0].length) valid++;
            for (int c = 0; c < 2; c++) {
                history[c][write] = stereo[index + c];
                float x = read(history[c], delay);
                low[c] += bandwidth * (x - low[c]);
                head[c] += headPole * (low[c] - head[c]);
                float v = (low[c] + headAmount * head[c]) * rec;
                float shaped = v / (1 + sat * Math.abs(v)) * (1 + .18f * sat);
                crinkleLow[c] += crinklePole * (shaped - crinkleLow[c]);
                float hiss = 0;
                if (hissGain > 1e-9f) {
                    hissLow[c] += hissBand * (random(c + 1) - hissLow[c]);
                    hissHighpass[c] += hissHighPole * (hissLow[c] - hissHighpass[c]);
                    hiss = (hissLow[c] - hissHighpass[c]) * hissGain;
                }
                wet[c] = (shaped + .72f * crease * (crinkleLow[c] - shaped))
                        * stability * (1 - .18f * crease) + hiss;
            }
            float mid = (wet[0] + wet[1]) * .5f, side = (wet[0] - wet[1]) * .5f * width;
            float moving = 1 - stop * stop;
            for (int c = 0; c < 2; c++) {
                float input = stereo[index + c], reference = at(history[c], 2);
                float dry = input + aligned * (reference - input);
                float colored = (mid + (c == 0 ? side : -side)) * moving;
                stereo[index + c] = dry + mix * mix * (colored - dry);
            }
            if (++write == history[0].length) write = 0;
            float nextWow = wowCos * wc - wowSin * ws;
            wowSin = wowSin * wc + wowCos * ws;
            wowCos = nextWow;
            float nextFlutter = flutterCos * fc - flutterSin * fs;
            flutterSin = flutterSin * fc + flutterCos * fs;
            flutterCos = nextFlutter;
        }
        float wn = (float) Math.sqrt(wowSin * wowSin + wowCos * wowCos);
        float fn = (float) Math.sqrt(flutterSin * flutterSin + flutterCos * flutterCos);
        wowSin /= wn;
        wowCos /= wn;
        flutterSin /= fn;
        flutterCos /= fn;
    }
}
