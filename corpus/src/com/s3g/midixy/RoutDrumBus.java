package com.s3g.midixy;

/** Parallel drum processor adapted from TRKR's MixFx. */
final class RoutDrumBus {
    private static final int SOFT = 0, CLIP = 1, FOLD = 2;
    private final float bass, tilt, dcTame, attackFast, releaseFast, attackSlow, releaseSlow, slew;
    private final float[] inputLow = new float[2], driveLow = new float[2], tiltLow = new float[2];
    private final float[] previous = new float[2], dc = new float[2];
    private float drive = 1, newDrive = 1, shape, newShape, glue, room, weight, tone;
    private float fast, slow, bodyGain = 1, clipMix, foldMix;
    private int circuit;
    float left, right;

    RoutDrumBus(int rate) {
        bass = coefficient((float) (2 * Math.PI * 155), rate);
        tilt = coefficient((float) (2 * Math.PI * 1500), rate);
        dcTame = coefficient((float) (2 * Math.PI * 33), rate);
        attackFast = coefficient(500, rate);
        releaseFast = coefficient(1 / .035f, rate);
        attackSlow = coefficient(1 / .034f, rate);
        releaseSlow = coefficient(1 / .17f, rate);
        slew = coefficient(125, rate);
    }

    void configure(int nextCircuit, int nextDrive, int nextGlue, int nextRoom,
                   int nextWeight, int nextTone, int nextShape) {
        circuit = nextCircuit;
        float amount = .01f * nextDrive;
        newDrive = circuit == SOFT ? 1 + 4 * amount : 1 + 23 * amount * amount;
        newShape = .01f * nextShape;
        glue = .01f * nextGlue;
        room = .01f * nextRoom;
        weight = .01f * nextWeight;
        tone = .02f * (nextTone - 50);
    }

    void process(float inputL, float inputR) {
        float peak = Math.max(Math.abs(inputL), Math.abs(inputR));
        fast += (peak - fast) * (peak > fast ? attackFast : releaseFast);
        slow += (peak - slow) * (peak > slow ? attackSlow : releaseSlow);
        float body = 1 - GestureEngine.clamp((fast - slow) / (slow + .025f));
        bodyGain += (1 + .88f * room * body - bodyGain) * releaseFast;
        float reduction = 1 / (1 + 5 * glue * fast);
        drive += (newDrive - drive) * slew;
        shape += (newShape - shape) * slew;
        clipMix += ((circuit == CLIP ? 1 : 0) - clipMix) * slew;
        foldMix += ((circuit == FOLD ? 1 : 0) - foldMix) * slew;
        left = channel(0, inputL, inputR, reduction);
        right = channel(1, inputR, inputL, reduction);
    }

    private float channel(int side, float input, float other, float reduction) {
        float driven = input * bodyGain;
        float signal = driven * drive;
        float soft = signal / (1 + Math.abs(signal));
        float adjusted = signal * (1 + 1.8f * shape * Math.abs(other));
        float midpoint = .5f * (adjusted + previous[side]);
        previous[side] = adjusted;
        float hard = 0;
        if (clipMix > 1e-5f) hard += clipMix * .5f * (clip(adjusted) + clip(midpoint));
        if (foldMix > 1e-5f) hard += foldMix * .5f * (shapeFold(adjusted) + shapeFold(midpoint));
        dc[side] += dcTame * (hard - dc[side]);
        float shaped = (soft * (1 - clipMix - foldMix) + hard - dc[side]) * reduction;
        inputLow[side] += bass * (driven - inputLow[side]);
        driveLow[side] += bass * (shaped - driveLow[side]);
        float weighted = shaped + weight * (inputLow[side] - driveLow[side]);
        tiltLow[side] += tilt * (weighted - tiltLow[side]);
        return weighted + .6f * tone * (weighted - 2 * tiltLow[side]);
    }

    private float clip(float signal) {
        float bias = .4f * shape, ceiling = .78f - .22f * shape;
        return GestureEngine.bounded(signal + bias, -ceiling, .91f) - bias;
    }

    private float shapeFold(float signal) {
        float folded = fold(signal * (1 + 2 * shape));
        return folded * (.88f - .23f * shape) + .18f * shape * fold(folded * 3.1f);
    }

    private static float fold(float signal) {
        float phase = signal - 4 * (float) Math.floor((signal + 2) * .25f);
        return Math.abs(phase) <= 1 ? phase : Math.copySign(2 - Math.abs(phase), phase);
    }

    private static float coefficient(float speed, int rate) {
        return (float) -Math.expm1(-speed / rate);
    }
}
