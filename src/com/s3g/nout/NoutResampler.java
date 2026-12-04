package com.s3g.nout;

/** Windowed-sinc sample-rate conversion on the import worker. */
final class NoutResampler {
    private static final int FILTER_RADIUS = 32, MAX_PHASES = 8192;

    final float[] input;
    final int inputOffset;
    private final int frames, channels, outputFrames, radius, taps, inputStep, outputStep;

    NoutResampler(int rate, int frames, int channels) {
        int target = NoutWave.LIBRARY_RATE;
        this.frames = frames;
        this.channels = channels;
        outputFrames = Math.max(2, (int) Math.round(frames * (double) target / rate));
        radius = (int) Math.ceil(FILTER_RADIUS * Math.max(1, rate / (double) target));
        taps = 2 * radius + 1;
        input = new float[(frames + taps) * channels];
        inputOffset = radius * channels;
        int divisor = gcd(rate, target);
        inputStep = rate / divisor;
        outputStep = target / divisor;
    }

    NoutWave.Sample convert() {
        int end = inputOffset + frames * channels;
        // Extend edge samples so a DC input also stays constant at a file's endpoints.
        for (int i = 0; i < inputOffset; i += channels) {
            System.arraycopy(input, inputOffset, input, i, channels);
        }
        for (int i = end; i < input.length; i += channels) {
            System.arraycopy(input, end - channels, input, i, channels);
        }

        int phases = Math.min(outputStep, MAX_PHASES);
        float[] kernel = coefficients(phases);
        short[] pcm = new short[outputFrames * channels];
        boolean stereo = channels == 2;
        long position = 0;
        for (int frame = 0, out = 0; frame < outputFrames; frame++, position += inputStep) {
            int source = (int) (position / outputStep) * channels;
            int remainder = (int) (position % outputStep);
            int phase = (remainder * phases + outputStep / 2) / outputStep;
            int coefficient = phase * taps;
            float left = 0, right = 0;
            for (int i = coefficient, last = coefficient + taps; i < last; i++, source += channels) {
                float weight = kernel[i];
                left += input[source] * weight;
                if (stereo) right += input[source + 1] * weight;
            }
            pcm[out++] = NoutWave.quantize(left);
            if (stereo) pcm[out++] = NoutWave.quantize(right);
        }
        return new NoutWave.Sample(pcm, NoutWave.LIBRARY_RATE, channels);
    }

    private float[] coefficients(int phases) {
        // Leave a transition band below the lower Nyquist frequency before decimation.
        double cutoff = .96 * Math.min(1, outputStep / (double) inputStep);
        float[] weights = new float[(phases + 1) * taps];
        for (int phase = 0, row = 0; phase <= phases; phase++, row += taps) {
            double fraction = phase / (double) phases;
            double total = 0;
            for (int tap = 0; tap < taps; tap++) {
                double distance = tap - radius - fraction;
                if (Math.abs(distance) >= radius) continue;
                double angle = Math.PI * distance / radius;
                double window = .42 + .5 * Math.cos(angle) + .08 * Math.cos(2 * angle);
                double sinc = distance == 0 ? cutoff : Math.sin(Math.PI * cutoff * distance) / (Math.PI * distance);
                float weight = (float) (sinc * window);
                weights[row + tap] = weight;
                total += weight;
            }
            for (int tap = 0; tap < taps; tap++) weights[row + tap] /= (float) total;
        }
        return weights;
    }

    private static int gcd(int a, int b) {
        while (b != 0) {
            int remainder = a % b;
            a = b;
            b = remainder;
        }
        return a;
    }
}
