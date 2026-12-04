#pragma once

#include "nout_layer_pitch.h"

namespace nout::layers {

struct BlurLowPass {
    float b0, b1, a1, a2;
    float s1 = 0, s2 = 0;

    BlurLowPass(double cutoff, double q) {
        double angle = 2 * kPi * cutoff;
        double c = std::cos(angle), alpha = std::sin(angle) / (2 * q);
        b0 = (float) ((1 - c) / (2 * (1 + alpha)));
        b1 = 2 * b0;
        a1 = (float) (-2 * c / (1 + alpha));
        a2 = (float) ((1 - alpha) / (1 + alpha));
    }

    float tick(float x) {
        float y = b0 * x + s1;
        s1 = b1 * x - a1 * y + s2;
        s2 = b0 * x - a2 * y;
        return y;
    }

    void reset() { s1 = s2 = 0; }
};

// Three Butterworth sections suppress foldback before the 4× rate reduction.
struct BlurInput {
    BlurLowPass first{.080, .51763809}, second{.080, .70710678}, third{.080, 1.93185165};

    float tick(float sample) { return third.tick(second.tick(first.tick(sample))); }

    void reset() {
        first.reset();
        second.reset();
        third.reset();
    }
};

struct BlurParameters {
    float smear = 0, decay = 0, tone = 0;
};

// A band-limited spectral tail mixed with the time-aligned stereo input.
class LayerBlur {
    static constexpr int SIZE = 128, HALF = SIZE / 2, OLA = SIZE * 2;
    struct Tables {
        std::array<float, SIZE> window{};
        std::array<float, HALF> cosine{}, sine{};
        std::array<int, SIZE> reverse{};
    };

    static Tables makeTables() {
        Tables result;
        for (int index = 0; index < SIZE; ++index) {
            const double angle = 2 * kPi * index / SIZE;
            result.window[index] = static_cast<float>(std::sqrt(.5 - .5 * std::cos(angle)));
            for (int bit = 0; bit < 7; ++bit) {
                result.reverse[index] = (result.reverse[index] << 1) | ((index >> bit) & 1);
            }
            if (index < HALF) {
                result.cosine[index] = static_cast<float>(std::cos(angle));
                result.sine[index] = static_cast<float>(-std::sin(angle));
            }
        }
        return result;
    }

    static const Tables tables;
    std::array<float, SIZE> input{}, real{}, imaginary{};
    std::array<float, OLA> output{};
    std::array<float, HALF + 1> memory{}, held{}, phaseR{}, phaseI{}, stepR{}, stepI{};
    std::array<bool, HALF + 1> observed{};
    BlurLowPass reconstruction{.095, .70710678};
    int offset = 0, valid = 0, write = 0, read = 0, hop = 0, sub = 0;
    float previous = 0, next = 0, energy = 0;

public:
    static constexpr int HOP = HALF, DOWNSAMPLE = 4;

    void setLane(int lane) { offset = (lane * 7) & (HOP - 1); }

    void reset() {
        if (valid == 0 && sub == 0) return;
        input.fill(0);
        output.fill(0);
        memory.fill(0);
        held.fill(0);
        phaseR.fill(0);
        phaseI.fill(0);
        observed.fill(false);
        write = read = sub = valid = 0;
        hop = offset;
        previous = next = energy = 0;
        reconstruction.reset();
    }

    void mix(float mid, float liveL, float liveR, const BlurParameters& p, float weight,
             float& left, float& right) {
        if (valid == 0 && sub == 0) hop = offset;
        float body = reconstruction.tick(previous + (next - previous) * (sub * .25f));
        if (++sub == DOWNSAMPLE) {
            sub = 0;
            input[write] = mid;
            write = (write + 1) & (SIZE - 1);
            previous = next;
            next = output[read];
            output[read] = 0;
            if (++hop == HOP) {
                hop = 0;
                spectrum(p);
            }
            read = (read + 1) & (OLA - 1);
            if (valid < SIZE * 2) valid++;
        }
        float direct = 1 - .24f * p.smear;
        float tail = body * (.24f + .66f * p.smear);
        left += (liveL * direct + tail) * weight;
        right += (liveR * direct + tail) * weight;
    }

    private:
    void spectrum(const BlurParameters& p) {
        for (int i = 0; i < SIZE; i++) {
            real[tables.reverse[i]] = input[(write + i) & (SIZE - 1)] * tables.window[i];
            imaginary[tables.reverse[i]] = 0;
        }
        transform(false);
        float inputEnergy = 0;
        for (int k = 1; k < HALF; k++) {
            float r = real[k], j = imaginary[k];
            float power = r * r + j * j;
            inputEnergy += power;
            float magnitude = static_cast<float>(std::sqrt(power));
            memory[k] = std::max(magnitude, memory[k] * p.decay);
            if (memory[k] < .025f) {
                memory[k] = held[k] = phaseR[k] = phaseI[k] = 0;
                observed[k] = false;
                continue;
            }
            bool trusted = magnitude > .025f && magnitude >= memory[k] * .68f;
            float priorR = phaseR[k], priorI = phaseI[k];
            if (trusted) {
                float inv = 1.0f / magnitude;
                float currentR = r * inv, currentI = j * inv;
                if (observed[k]) {
                    // The complex phase ratio measures the actual frequency, including off-bin notes.
                    stepR[k] = currentR * priorR + currentI * priorI;
                    stepI[k] = currentI * priorR - currentR * priorI;
                } else if (priorR == 0 && priorI == 0) {
                    stepR[k] = (k & 1) == 0 ? 1 : -1;
                    stepI[k] = 0;
                }
                phaseR[k] = currentR;
                phaseI[k] = currentI;
            } else {
                phaseR[k] = priorR * stepR[k] - priorI * stepI[k];
                phaseI[k] = priorR * stepI[k] + priorI * stepR[k];
            }
            observed[k] = trusted;
            // Synthesize the lingering energy without adding a delayed copy of the live signal.
            held[k] = std::max(0.0f, memory[k] - magnitude);
        }
        energy = std::max(inputEnergy, energy * p.decay * p.decay);
        float outputEnergy = 0;
        for (int k = 1; k < HALF; k++) {
            float adjacent = (held[k - 1] + held[k + 1]) * .5f;
            float magnitude = held[k] + (adjacent - held[k]) * p.smear * .42f;
            float tone = 1 + p.tone * (k / (float) HALF - .5f);
            float r = phaseR[k] * magnitude * tone;
            float j = phaseI[k] * magnitude * tone;
            real[k] = real[SIZE - k] = r;
            imaginary[k] = j;
            imaginary[SIZE - k] = -j;
            outputEnergy += r * r + j * j;
        }
        real[0] = real[HALF] = imaginary[0] = imaginary[HALF] = 0;
        for (int i = 1; i < SIZE; i++) {
            int j = tables.reverse[i];
            if (j <= i) continue;
            float r = real[i], q = imaginary[i];
            real[i] = real[j];
            imaginary[i] = imaginary[j];
            real[j] = r;
            imaginary[j] = q;
        }
        transform(true);
        float gain = (outputEnergy > energy && outputEnergy > 0 ? (float) std::sqrt(energy / outputEnergy) : 1) / SIZE;
        for (int i = 0; i < SIZE; i++) {
            output[(read + 1 + i) & (OLA - 1)] += real[i] * tables.window[i] * gain;
        }
    }

    void transform(bool inverse) {
        for (int span = 2; span <= SIZE; span *= 2) {
            int half = span / 2, step = SIZE / span;
            for (int i = 0; i < SIZE; i += span) {
                for (int a = i, b = i + half, twiddle = 0; a < i + half; a++, b++, twiddle += step) {
                    float c = tables.cosine[twiddle], s = inverse ? -tables.sine[twiddle] : tables.sine[twiddle];
                    float r = real[b] * c - imaginary[b] * s;
                    float q = real[b] * s + imaginary[b] * c;
                    real[b] = real[a] - r;
                    imaginary[b] = imaginary[a] - q;
                    real[a] += r;
                    imaginary[a] += q;
                }
            }
        }
    }
};

inline const LayerBlur::Tables LayerBlur::tables = LayerBlur::makeTables();

}  // namespace nout::layers
