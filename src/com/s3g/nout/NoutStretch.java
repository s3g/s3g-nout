package com.s3g.nout;

/** Aligns overlapping loop reads while the transport and playback pitch advance independently. */
final class NoutStretch {
    private static final int POINTS = 48;

    static final class Reader {
        private final int lane;
        private final float[] referenceL = new float[POINTS], referenceR = new float[POINTS];
        private int nextFrame, age;
        private boolean active;
        double outgoing, incoming;
        float blend;

        Reader(int lane) { this.lane = lane; }

        void reset() { active = false; }

        void begin(NoutWave.Sample sample, float join, double phase, double pitchStep, double clockStep,
                   int hop, int frame) {
            if (!active || frame != nextFrame) {
                outgoing = incoming = phase;
                // Spread the correlation searches for several simultaneously sounding taps.
                age = lane * hop / (NoutEngine.COUNT * NoutEngine.COUNT);
                active = true;
            } else if (age == hop) {
                outgoing = incoming;
                // At unity, ease both reads back to the timeline after a speed change.
                incoming = Math.abs(pitchStep - clockStep) < Math.abs(pitchStep) * .001
                        ? phase : aligned(sample, join, phase, pitchStep, hop);
                age = 0;
            }
            nextFrame = frame + 1;
            float progress = age / (float) hop;
            blend = progress * progress * (3 - 2 * progress);
        }

        void advance(double step) {
            incoming = NoutEngine.wrap(incoming + step);
            outgoing = NoutEngine.wrap(outgoing + step);
            age++;
        }

        private double aligned(NoutWave.Sample sample, float join, double phase, double step, int hop) {
            int origin = (int) join, span = sample.frames - origin;
            int search = Math.min(sample.rate * 15 / 1000, span / 4);
            if (search < 8) return phase;
            int stride = Math.min(span - 1, Math.max(1, (int) (Math.abs(step) * span * hop / (POINTS * 2))));
            if (step < 0) stride = -stride;
            double period = sample.frames - (double) join;
            double from = outgoing * period + join - origin;
            double to = phase * period + join - origin;
            int start = (int) from, target = (int) to;
            float energy = reference(sample, origin, span, start, stride);
            if (energy < POINTS) return phase;

            int coarse = Math.max(1, search / 48);
            int best = 0;
            float bestScore = score(sample, origin, span, target, stride, energy);
            for (int offset = -search; offset <= search; offset += coarse) {
                float value = score(sample, origin, span, target + offset, stride, energy)
                        - .02f * Math.abs(offset) / search;
                if (value > bestScore) {
                    bestScore = value;
                    best = offset;
                }
            }
            int first = Math.max(-search, best - coarse + 1);
            int last = Math.min(search, best + coarse - 1);
            for (int offset = first; offset <= last; offset++) {
                float value = score(sample, origin, span, target + offset, stride, energy)
                        - .02f * Math.abs(offset) / search;
                if (value > bestScore) {
                    bestScore = value;
                    best = offset;
                }
            }
            double fine = 0;
            if (Math.abs(best) < search) {
                float left = score(sample, origin, span, target + best - 1, stride, energy);
                float center = score(sample, origin, span, target + best, stride, energy);
                float right = score(sample, origin, span, target + best + 1, stride, energy);
                float curve = left - 2 * center + right;
                if (curve < -1e-8f) fine = Math.max(-.5, Math.min(.5, .5 * (left - right) / curve));
            }
            return NoutEngine.wrap((target + best + fine + (from - start) - (join - origin)) / period);
        }

        private float reference(NoutWave.Sample sample, int origin, int span, int start, int stride) {
            short[] pcm = sample.pcm;
            int channels = sample.channels;
            float energy = 0;
            for (int i = 0, frame = start; i < POINTS; i++, frame = wrapFrame(frame + stride, span)) {
                int index = (origin + frame) * channels;
                float l = pcm[index], r = channels == 2 ? pcm[index + 1] : 0;
                referenceL[i] = l;
                referenceR[i] = r;
                energy += l * l + r * r;
            }
            return energy;
        }

        private float score(NoutWave.Sample sample, int origin, int span, int start, int stride, float referenceEnergy) {
            short[] pcm = sample.pcm;
            int channels = sample.channels;
            float correlation = 0, energy = 0;
            for (int i = 0, frame = wrapFrame(start, span); i < POINTS; i++, frame = wrapFrame(frame + stride, span)) {
                int index = (origin + frame) * channels;
                float l = pcm[index], r = channels == 2 ? pcm[index + 1] : 0;
                correlation += l * referenceL[i] + r * referenceR[i];
                energy += l * l + r * r;
            }
            return (float) (correlation / Math.sqrt(Math.max(1, energy) * referenceEnergy));
        }

        private static int wrapFrame(int frame, int span) {
            if (frame < 0) return frame + span;
            return frame >= span ? frame - span : frame;
        }
    }
}
