package com.s3g.midixy;

/** Fixed-frequency channel EQ, applied to the dry signal and effect sends. */
final class RoutMixerEq {
    static final int MAX_GAIN = 12;
    static final int MIN_MID_STEP = -32, MAX_MID_STEP = 36;
    static final int MID_STEPS = MAX_MID_STEP - MIN_MID_STEP + 1;

    enum Band {
        LOW("LOW 180 Hz", 180), MID("MID", 1000), HIGH("HIGH 4.5 kHz", 4500);

        final String label;
        final int hz;

        Band(String label, int hz) {
            this.label = label;
            this.hz = hz;
        }
    }

    static final Band[] BANDS = Band.values();

    // Semitone steps make the frequency control logarithmic and keep 1 kHz exact.
    static int midFrequency(int step) {
        return Math.max(160, (int) Math.round(Band.MID.hz * Math.pow(2, step / 12d)));
    }

    static final class Settings {
        static final Settings FLAT = new Settings(0, 0, 0, 0);
        private final int low, mid, high;
        final int midStep;

        private Settings(int low, int mid, int high, int midStep) {
            this.low = low;
            this.mid = mid;
            this.high = high;
            this.midStep = midStep;
        }

        static Settings of(int low, int mid, int high, int midStep) {
            return (low | mid | high | midStep) == 0 ? FLAT : new Settings(low, mid, high, midStep);
        }

        boolean hasGain() { return (low | mid | high) != 0; }

        Settings withMidStep(int step) {
            return step == midStep ? this : of(low, mid, high, step);
        }

        int gain(Band band) {
            switch (band) {
                case LOW: return low;
                case MID: return mid;
                default: return high;
            }
        }

        Settings edit(Band band, int gain) {
            if (gain(band) == gain) return this;
            switch (band) {
                case LOW: return of(gain, mid, high, midStep);
                case MID: return of(low, gain, high, midStep);
                default: return of(low, mid, gain, midStep);
            }
        }
    }

    private static final float[] BYPASS = {1, 0, 0, 0, 0};

    /** Build both boost and cut coefficients once per sample rate. */
    static final class Table {
        private final float[][] low, high;
        private final float[][][] mid = new float[MID_STEPS][][];
        final int transition;

        Table(int rate) {
            transition = Math.max(1, rate / 125);
            low = bandCoefficients(Band.LOW, Band.LOW.hz, rate);
            high = bandCoefficients(Band.HIGH, Band.HIGH.hz, rate);
            for (int i = 0; i < mid.length; i++) {
                mid[i] = bandCoefficients(Band.MID, midFrequency(i + MIN_MID_STEP), rate);
            }
        }

        float[] get(Band band, Settings settings) {
            int gain = settings.gain(band) + MAX_GAIN;
            switch (band) {
                case LOW: return low[gain];
                case MID: return mid[settings.midStep - MIN_MID_STEP][gain];
                default: return high[gain];
            }
        }

        private static float[][] bandCoefficients(Band band, int hz, int rate) {
            double omega = 2 * Math.PI * Math.min(hz, rate * .43) / rate;
            double cos = Math.cos(omega), sin = Math.sin(omega);
            float[][] gains = new float[2 * MAX_GAIN + 1][];
            for (int gain = -MAX_GAIN; gain <= MAX_GAIN; gain++) {
                gains[gain + MAX_GAIN] = coefficients(band, gain, cos, sin);
            }
            return gains;
        }

        private static float[] coefficients(Band band, int gain, double cos, double sin) {
            if (gain == 0) return BYPASS;
            double a = Math.pow(10, gain / 40d);
            if (band == Band.MID) {
                double alpha = sin / (2 * .8);
                return normalize(1 + alpha * a, -2 * cos, 1 - alpha * a,
                        1 + alpha / a, -2 * cos, 1 - alpha / a);
            }
            double plus = a + 1, minus = a - 1;
            double edge = Math.sqrt(2 * a) * sin; // Shelf slope of one.
            if (band == Band.LOW) {
                return normalize(a * (plus - minus * cos + edge), 2 * a * (minus - plus * cos),
                        a * (plus - minus * cos - edge), plus + minus * cos + edge,
                        -2 * (minus + plus * cos), plus + minus * cos - edge);
            }
            return normalize(a * (plus + minus * cos + edge), -2 * a * (minus + plus * cos),
                    a * (plus + minus * cos - edge), plus - minus * cos + edge,
                    2 * (minus - plus * cos), plus - minus * cos - edge);
        }

        private static float[] normalize(double b0, double b1, double b2, double a0, double a1, double a2) {
            return new float[] {(float) (b0 / a0), (float) (b1 / a0), (float) (b2 / a0),
                    (float) (a1 / a0), (float) (a2 / a0)};
        }
    }

    static final class Filter {
        private final Stage[] stages = {new Stage(), new Stage(), new Stage()};
        private final Table table;
        private Settings settings;
        float left, right;

        Filter(Table table) {
            this.table = table;
            reset(Settings.FLAT);
        }

        void reset(Settings next) {
            settings = next;
            for (Band band : BANDS) stages[band.ordinal()].reset(table.get(band, next));
        }

        void prepare(Settings next) {
            if (settings == next) return;
            settings = next;
            for (Band band : BANDS) stages[band.ordinal()].set(table.get(band, next), table.transition);
        }

        boolean active() {
            return settings.hasGain() || stages[0].remaining + stages[1].remaining + stages[2].remaining != 0;
        }

        float mono(float input) {
            if (!active()) return input;
            for (Stage stage : stages) {
                if (stage.bypassed()) continue;
                stage.advance();
                input = stage.left.tick(input, stage.current);
            }
            return input;
        }

        void stereo(float l, float r) {
            for (Stage stage : stages) {
                if (stage.bypassed()) continue;
                stage.advance();
                l = stage.left.tick(l, stage.current);
                r = stage.right.tick(r, stage.current);
            }
            left = l;
            right = r;
        }
    }

    private static final class Stage {
        final State left = new State(), right = new State();
        final float[] current = new float[BYPASS.length], step = new float[BYPASS.length];
        float[] target;
        int remaining;

        void reset(float[] coefficients) {
            target = coefficients;
            remaining = 0;
            System.arraycopy(target, 0, current, 0, current.length);
            left.clear();
            right.clear();
        }

        void set(float[] coefficients, int frames) {
            if (target == coefficients) return;
            target = coefficients;
            remaining = frames;
            for (int i = 0; i < step.length; i++) step[i] = (target[i] - current[i]) / frames;
        }

        boolean bypassed() { return target == BYPASS && remaining == 0; }

        void advance() {
            if (remaining == 0) return;
            if (--remaining == 0) {
                System.arraycopy(target, 0, current, 0, current.length);
                if (target == BYPASS) {
                    left.clear();
                    right.clear();
                }
            } else {
                for (int i = 0; i < current.length; i++) current[i] += step[i];
            }
        }
    }

    private static final class State {
        private float z1, z2;

        float tick(float input, float[] c) {
            float output = c[0] * input + z1;
            z1 = c[1] * input - c[3] * output + z2;
            z2 = c[2] * input - c[4] * output;
            return output;
        }

        void clear() { z1 = z2 = 0; }
    }
}
