package com.s3g.midixy;

import java.util.Arrays;

/** Plate and room networks adapted from s3g Thru. See Thru-Reverb-LICENSE.txt. */
final class RoutReverb {
    private static final float DIFFUSION = .72f;
    private static final int[] PLATE_TIMES = {142, 107, 379, 277, 672, 4453, 1800, 3720, 908, 4217, 2656, 3163};
    private static final float[] ROOM_TIMES = {.0199f, .0277f, .0353f, .0437f};
    private static final int[] LEFT_LINES = {9, 9, 10, 11, 5, 6, 7}, RIGHT_LINES = {5, 5, 6, 7, 9, 10, 11};
    private static final int[] LEFT_TAPS = {266, 2974, -1913, 1996, -1990, -187, -1066};
    private static final int[] RIGHT_TAPS = {353, 3627, -1228, 2673, -2111, -335, -121};

    private static final class Line {
        final float length;
        final float[] data;
        int cursor, valid;

        Line(float frames, int margin) {
            length = frames;
            data = new float[(int) Math.ceil(frames) + margin + 2];
        }

        void reset() { cursor = valid = 0; }

        float tap(int lag) {
            if (lag < 1 || lag > valid) return 0;
            int index = cursor - lag;
            return data[index < 0 ? index + data.length : index];
        }

        float read(float lag) {
            int whole = (int) lag;
            float first = tap(whole);
            return first + (tap(whole + 1) - first) * (lag - whole);
        }

        void push(float value) {
            data[cursor] = Math.abs(value) < 1e-20f ? 0 : value;
            if (++cursor == data.length) cursor = 0;
            if (valid < data.length - 1) valid++;
        }

        float delay(float input) {
            float value = read(length);
            push(input);
            return value;
        }

        float allpass(float input, float coefficient, float modulation) {
            float value = read(length + modulation) - coefficient * input;
            push(input + coefficient * value);
            return value;
        }
    }

    private final Line[] plate = new Line[PLATE_TIMES.length], room = new Line[ROOM_TIMES.length];
    private final Line[] pre = new Line[2];
    private final int[] leftTaps = new int[LEFT_TAPS.length], rightTaps = new int[RIGHT_TAPS.length];
    private final float[] low = new float[4], roomGain = new float[4], roomFeedback = new float[4], roomTarget = new float[4];
    private final int rate, fadeFrames;
    private final float slew, dcCoefficient, sinDelta, cosDelta, modulationDepth;
    private float sin, cos = 1, tankL, tankR, bandwidth, dcL, dcR;
    private float damping, feedback, dampingTarget, feedbackTarget, width = 1;
    private int decayFrames, remaining, algorithm = 1, requested = 1, algorithmFade;
    private int preFrames, nextPreFrames, oldPreFrames, preFade;
    float left, right;

    RoutReverb(int rate) {
        this.rate = rate;
        float scale = rate / 29761f;
        int margin = (int) Math.ceil(16f * rate / 44100);
        for (int i = 0; i < plate.length; i++) plate[i] = new Line(PLATE_TIMES[i] * scale, margin);
        for (int i = 0; i < room.length; i++) room[i] = new Line(ROOM_TIMES[i] * rate, 4);
        for (int i = 0; i < pre.length; i++) pre[i] = new Line(.1f * rate + 1, 2);
        for (int i = 0; i < leftTaps.length; i++) {
            leftTaps[i] = (int) (Math.abs(LEFT_TAPS[i]) * scale);
            rightTaps[i] = (int) (Math.abs(RIGHT_TAPS[i]) * scale);
        }
        slew = coefficient(rate, 200);
        dcCoefficient = coefficient(rate, (float) (2 * Math.PI * 20));
        fadeFrames = Math.max(1, rate / 50);
        double angle = 2 * Math.PI * .31 / rate;
        sinDelta = (float) Math.sin(angle);
        cosDelta = (float) Math.cos(angle);
        modulationDepth = .96f * rate / 44100;
    }

    void configure(int type, int ms, int preMs, int tone, int stereoWidth) {
        requested = type;
        nextPreFrames = Math.round(preMs * rate * .001f);
        dampingTarget = coefficient(rate, (float) (2 * Math.PI * (600 + 135 * tone)));
        feedbackTarget = (float) Math.pow(.001, 181.4 / ms);
        for (int i = 0; i < room.length; i++) {
            roomTarget[i] = (float) Math.pow(.001, room[i].length * 1000 / (rate * ms));
        }
        width = stereoWidth * .01f;
        decayFrames = rate * (ms + 400) / 1000;
        if (remaining == 0) {
            algorithm = requested;
            preFrames = nextPreFrames;
            damping = dampingTarget;
            feedback = feedbackTarget;
            System.arraycopy(roomTarget, 0, roomGain, 0, roomGain.length);
        } else if (algorithm != requested && algorithmFade == 0) algorithmFade = -fadeFrames;
    }

    boolean ringing() { return remaining > 0; }

    void process(float inputL, float inputR) {
        if (Math.abs(inputL) + Math.abs(inputR) > 1e-9f) remaining = decayFrames;
        if (remaining == 0) { left = right = 0; return; }

        damping += slew * (dampingTarget - damping);
        feedback += slew * (feedbackTarget - feedback);
        float phase = 1;
        if (algorithmFade < 0) {
            phase = -algorithmFade / (float) fadeFrames;
            if (++algorithmFade == 0) {
                algorithm = requested;
                resetNetwork();
                algorithmFade = fadeFrames;
            }
        } else if (algorithmFade > 0) {
            phase = 1 - algorithmFade / (float) fadeFrames;
            if (--algorithmFade == 0 && requested != algorithm) algorithmFade = -fadeFrames;
        }
        dcL += dcCoefficient * (inputL - dcL);
        dcR += dcCoefficient * (inputR - dcR);
        inputL -= dcL;
        inputR -= dcR;
        if (preFade == 0 && preFrames != nextPreFrames) {
            oldPreFrames = preFrames;
            preFrames = nextPreFrames;
            preFade = fadeFrames;
        }
        float a = preFrames == 0 ? inputL : pre[0].tap(preFrames);
        float b = preFrames == 0 ? inputR : pre[1].tap(preFrames);
        if (preFade > 0) {
            float fade = preFade-- / (float) fadeFrames;
            a += ((oldPreFrames == 0 ? inputL : pre[0].tap(oldPreFrames)) - a) * fade;
            b += ((oldPreFrames == 0 ? inputR : pre[1].tap(oldPreFrames)) - b) * fade;
        }
        pre[0].push(inputL);
        pre[1].push(inputR);
        if (algorithm == 0) renderPlate(a, b);
        else renderRoom(a, b);
        float mid = .5f * (left + right), side = .5f * width * (left - right);
        left = phase * (mid + side);
        right = phase * (mid - side);
        float nextCos = cos * cosDelta - sin * sinDelta;
        sin = sin * cosDelta + cos * sinDelta;
        cos = nextCos;
        if (--remaining == 0) {
            resetNetwork();
            for (Line line : pre) line.reset();
            dcL = dcR = 0;
            algorithm = requested;
            algorithmFade = preFade = 0;
        }
    }

    private void resetNetwork() {
        for (Line line : plate) line.reset();
        for (Line line : room) line.reset();
        Arrays.fill(low, 0);
        tankL = tankR = bandwidth = 0;
        sin = 0;
        cos = 1;
    }

    private void renderPlate(float leftIn, float rightIn) {
        float mid = .5f * (leftIn + rightIn), side = .5f * (leftIn - rightIn);
        bandwidth += .75f * (mid - bandwidth);
        float diffused = bandwidth;
        for (int i = 0; i < 4; i++) {
            diffused = plate[i].allpass(diffused, (i < 2 ? .75f : .625f) * DIFFUSION, 0);
        }
        float a = plate[4].allpass(.5f * (diffused + side) + tankR * feedback,
                -.7f * DIFFUSION, modulationDepth * sin);
        float b = plate[8].allpass(.5f * (diffused - side) + tankL * feedback,
                -.7f * DIFFUSION, modulationDepth * cos);
        low[0] += damping * (plate[5].delay(a) - low[0]);
        low[1] += damping * (plate[9].delay(b) - low[1]);
        tankL = plate[7].delay(plate[6].allpass(low[0] * feedback, .5f * DIFFUSION, 0));
        tankR = plate[11].delay(plate[10].allpass(low[1] * feedback, .5f * DIFFUSION, 0));
        left = .6f * plateOutput(LEFT_LINES, LEFT_TAPS, leftTaps);
        right = .6f * plateOutput(RIGHT_LINES, RIGHT_TAPS, rightTaps);
    }

    private float plateOutput(int[] lines, int[] offsets, int[] taps) {
        float sum = 0;
        for (int i = 0; i < lines.length; i++) {
            float tap = plate[lines[i]].tap(taps[i]);
            sum += offsets[i] < 0 ? -tap : tap;
        }
        return sum;
    }

    private void renderRoom(float leftIn, float rightIn) {
        for (int i = 0; i < room.length; i++) {
            float delayed = room[i].read(room[i].length + .084f * ((i & 1) == 0 ? cos : sin));
            low[i] += damping * (delayed - low[i]);
            roomGain[i] += slew * (roomTarget[i] - roomGain[i]);
            roomFeedback[i] = low[i] * roomGain[i];
        }
        float a = roomFeedback[0], b = roomFeedback[1], c = roomFeedback[2], d = roomFeedback[3];
        float l = plate[2].allpass(plate[0].allpass(.5f * leftIn, .7f * DIFFUSION, 0), .5f * DIFFUSION, 0);
        float r = plate[3].allpass(plate[1].allpass(.5f * rightIn, .7f * DIFFUSION, 0), .5f * DIFFUSION, 0);
        room[0].push(.5f * (a + b + c + d) + l);
        room[1].push(.5f * (a - b + c - d) + r);
        room[2].push(.5f * (a + b - c - d) - l);
        room[3].push(.5f * (a - b - c + d) - r);
        left = .5f * (a + b - c);
        right = .5f * (a - b + d);
    }

    private static float coefficient(int rate, float speed) {
        return (float) -Math.expm1(-speed / rate);
    }
}
