package com.s3g.nout;

/** Stereo versions of Filter, Rotary, and Pitch/Detune. */
final class NoutLayerTone {
    private static final int TABLE = 2048;
    private static final float[] SINE = new float[TABLE];
    static {
        for (int i = 0; i < TABLE; i++) SINE[i] = (float) Math.sin(i * 2 * Math.PI / TABLE);
    }

    static final class Parameters {
        float g, damping, drive;
        int response;
        float rotarySpeed, depth, width, ramp, crossover, rate;
        final NoutLayerPitch.Parameters pitch = new NoutLayerPitch.Parameters();
        float smear, decay, tone;

        void configure(NoutLayerPatch.Corner corner, int sampleRate, int pitchStride) {
            int[] v = corner.values;
            rate = sampleRate;
            switch (corner.effect) {
                case FILTER:
                    g = (float) Math.tan(Math.PI * Math.min(rate * .38f, NoutLayerPatch.cutoff(v[0])) / rate);
                    damping = 1.75f - .0156f * v[1];
                    response = v[2];
                    drive = v[3] * .01f;
                    break;
                case ROTARY:
                    rotarySpeed = v[0] * .01f / rate;
                    depth = v[1] * .01f;
                    width = v[2] * .01f;
                    ramp = (float) -Math.expm1(-1000.0 / (rate * v[3]));
                    crossover = (float) -Math.expm1(-2 * Math.PI * 800 / rate);
                    break;
                case PITCH:
                    pitch.configure(v, sampleRate, pitchStride);
                    break;
                case BLUR:
                    smear = v[0] * .01f;
                    float persistence = v[1] * .01f;
                    decay = (float) Math.exp(-NoutLayerBlur.HOP * NoutLayerBlur.DOWNSAMPLE
                            / (rate * (.05 + 2.4 * persistence * persistence)));
                    tone = (v[2] - 50) * .018f;
                    break;
                default:
                    break;
            }
        }

    }

    static final class Voice {
        private float s1L, s2L, s1R, s2R;
        private float g, damping;
        private boolean filterStarted;
        private float hornRate, drumRate, horn, drum;
        private float hornLowL, hornLowR, drumLowL, drumLowR;
        private final NoutLayerPitch pitch;

        Voice(int seed) { pitch = new NoutLayerPitch(seed); }

        void prepare(int rate) { pitch.prepare(rate); }

        void reset() {
            s1L = s2L = s1R = s2R = 0;
            filterStarted = false;
            hornRate = drumRate = horn = 0;
            drum = .17f;
            hornLowL = hornLowR = drumLowL = drumLowR = 0;
            pitch.reset();
        }

        void filter(NoutLayerEffects.History in, Parameters p, float weight) {
            if (!filterStarted) {
                g = p.g;
                damping = p.damping;
                filterStarted = true;
            }
            g += (p.g - g) * .006f;
            damping += (p.damping - damping) * .006f;
            float a = 1 / (1 + g * (g + damping));
            float hL = in.liveLeft - s2L, hR = in.liveRight - s2R;
            float bandL = a * (s1L + g * hL), bandR = a * (s1R + g * hR);
            float lowL = s2L + g * bandL, lowR = s2R + g * bandR;
            s1L = 2 * bandL - s1L;
            s1R = 2 * bandR - s1R;
            s2L = 2 * lowL - s2L;
            s2R = 2 * lowR - s2R;
            float left = p.response == 0 ? lowL : p.response == 1 ? bandL : in.liveLeft - lowL - damping * bandL;
            float right = p.response == 0 ? lowR : p.response == 1 ? bandR : in.liveRight - lowR - damping * bandR;
            if (p.drive > 0) {
                left = drive(left, p.drive);
                right = drive(right, p.drive);
            }
            in.left += left * weight;
            in.right += right * weight;
        }

        private float drive(float input, float amount) {
            float pushed = input * (1 + amount * 2.4f);
            return pushed / (1 + Math.abs(pushed) * amount / 32768);
        }

        void rotary(NoutLayerEffects.History in, Parameters p, float weight) {
            float hornBase = p.rate * .0031f, drumBase = p.rate * .0047f;
            if (p.depth == 0 || !in.has(drumBase + p.rate * .0005f)) {
                in.left += in.liveLeft * weight;
                in.right += in.liveRight * weight;
                return;
            }
            hornRate += (p.rotarySpeed - hornRate) * p.ramp;
            drumRate += (p.rotarySpeed * .82f - drumRate) * p.ramp * .63f;
            horn = wrap(horn + hornRate);
            drum = wrap(drum + drumRate);
            float hornLag = p.rate * .00076f * sin(horn + .25f);
            float drumLag = p.rate * .00038f * sin(drum + .25f);
            float hornPan = .52f * sin(horn), drumPan = .34f * sin(drum);
            float highL = in.read(hornBase + hornLag, 0), highR = in.read(hornBase - hornLag, 1);
            hornLowL += (highL - hornLowL) * p.crossover;
            hornLowR += (highR - hornLowR) * p.crossover;
            drumLowL += (in.read(drumBase + drumLag, 0) - drumLowL) * p.crossover;
            drumLowR += (in.read(drumBase - drumLag, 1) - drumLowR) * p.crossover;
            float left = (highL - hornLowL) * (1 - hornPan) + drumLowL * (1 - drumPan);
            float right = (highR - hornLowR) * (1 + hornPan) + drumLowR * (1 + drumPan);
            float mid = (left + right) * .5f, side = (left - right) * .5f * p.width;
            in.left += (in.liveLeft + (mid + side - in.liveLeft) * p.depth) * weight;
            in.right += (in.liveRight + (mid - side - in.liveRight) * p.depth) * weight;
        }

        void pitch(NoutLayerEffects.History in, Parameters p, float weight) {
            pitch.mix(in, p.pitch, weight);
        }
    }

    static float sin(float cycles) { return SINE[(int) (cycles * TABLE) & (TABLE - 1)]; }
    static float wrap(float cycles) { return cycles < 0 ? cycles + 1 : cycles >= 1 ? cycles - 1 : cycles; }

    private NoutLayerTone() { }
}
