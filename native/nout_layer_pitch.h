#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <vector>

namespace nout::layers {

constexpr double kPi = 3.14159265358979323846;
inline int roundFloat(float value) { return static_cast<int>(std::floor(static_cast<double>(value) + .5)); }

inline const auto kSine = [] {
    std::array<float, 2048> table{};
    for (int index = 0; index < 2048; ++index) {
        table[index] = static_cast<float>(std::sin(index * 2 * kPi / 2048));
    }
    return table;
}();

inline float layerSin(float cycles) { return kSine[static_cast<int>(cycles * 2048) & 2047]; }
inline float unitWrap(float cycles) { return cycles < 0 ? cycles + 1 : cycles >= 1 ? cycles - 1 : cycles; }

// The Thor renderer shares one stereo decimator across all active pitch corners.
struct PitchInput {
    std::array<float, 4> first{}, second{};
    int phase = 1;
    float left = 0, right = 0;

    void tick(float inL, float inR) {
        static const float g = static_cast<float>(std::tan(kPi * .19));
        static const float a = 1 / (1 + g * (g + 1.847759065f));
        static const float b = 1 / (1 + g * (g + .765366865f));
        phase ^= 1;
        left = lowPass(second, 0, g, b, lowPass(first, 0, g, a, inL));
        right = lowPass(second, 2, g, b, lowPass(first, 2, g, a, inR));
    }

    void reset() {
        phase = 1;
        first.fill(0);
        second.fill(0);
    }

    static float lowPass(std::array<float, 4>& state, int index, float g, float response, float input) {
        const float v = response * (state[index] + g * (input - state[index + 1]));
        const float low = state[index + 1] + g * v;
        state[index] = 2 * v - state[index];
        state[index + 1] = 2 * low - state[index + 1];
        return low;
    }
};

// Waveform-aligned overlap-add on a decimated wet path, with native-rate unison.
class LayerPitch {
    static constexpr int READER_MARGIN = 3, FILTER_INTERVAL = 16, ALIGN_POINTS = 12;
    static constexpr int MAX_WINDOW_MS = 120;
    static constexpr float INVERSE_Q_A = 1.847759065f, INVERSE_Q_B = .765366865f;
    inline static const double MAX_RATIO = std::pow(2, 25.75 / 12);

public:
    struct Parameters {
        float ratioL = 1, ratioR = 1, mixL = 0, mixR = 0, g = 0;
        int stride = 2, hop = 0, search = 0, preview = 0, searchStep = 0;

        void configure(const std::array<int, 4>& values, int rate) {
            float left = values[0] + (values[1] - values[2]) * .01f;
            float right = values[0] + (values[1] + values[2]) * .01f;
            ratioL = static_cast<float>(std::pow(2, left / 12.0));
            ratioR = static_cast<float>(std::pow(2, right / 12.0));
            mixL = std::min(1.0f, std::abs(left) * 50);
            mixR = std::min(1.0f, std::abs(right) * 50);
            const int wetRate = rate / stride;
            hop = std::max(1, wetRate * values[3] / 2000);
            search = std::max(1, wetRate * 8 / 1000);
            preview = wetRate * 4 / 1000;
            searchStep = std::max(1, search / 24);
            float fastest = std::max(1.0f, std::max(ratioL, ratioR));
            g = static_cast<float>(std::tan(kPi * .40 / fastest));
        }
    };
 
private:
    struct Channel {
        std::vector<float> history;
        std::array<float, ALIGN_POINTS> reference{};
        std::array<int, ALIGN_POINTS> offsets{};
        int age = 0, hop = 0;
        float ratio = 1, mix = 0, previous = 0, shifted = 0, inverseHop = 0;
        float outgoingLag = 0, outgoingRate = 0, incomingLag = 0, incomingRate = 0;
        float s1 = 0, s2 = 0, s3 = 0, s4 = 0;

        void prepare(int capacity) {
            history.resize(capacity);
        }

        void reset() {
            age = hop = 0;
            ratio = 1;
            mix = previous = shifted = s1 = s2 = s3 = s4 = 0;
        }

        void tick(float input, float targetRatio, float targetMix, const Parameters& params, const LayerPitch& p) {
            // A fourth-order low-pass attenuates frequencies that would fold
            // back into the output during upward shifts.
            float part = p.a * (s1 + p.g * (input - s2));
            float low = s2 + p.g * part;
            s1 = 2 * part - s1;
            s2 = 2 * low - s2;
            part = p.b * (s3 + p.g * (low - s4));
            float filtered = s4 + p.g * part;
            s3 = 2 * part - s3;
            s4 = 2 * filtered - s4;
            history[p.write] = filtered;

            ratio += (targetRatio - ratio) * p.ratioSlew;
            if (targetMix == 0 && mix < .0001f) age = hop = 0;
            else if (age == hop) startGrain(params, p);
            mix += ((hop == 0 ? 0 : targetMix) - mix) * p.mixSlew;
            previous = shifted;
            if (hop == 0) {
                shifted = input;
                return;
            }
            // The falling and rising halves of two Hann windows sum to one.
            float weight = .5f - .5f * layerSin(.25f + .5f * age * inverseHop);
            float outgoing = read(outgoingLag, p.write, p.mask);
            float incoming = read(incomingLag, p.write, p.mask);
            shifted = outgoing + (incoming - outgoing) * weight;
            outgoingLag += 1 - outgoingRate;
            incomingLag += 1 - incomingRate;
            age++;
        }

        void startGrain(const Parameters& params, const LayerPitch& p) {
            // Keep the outgoing grain's rate through the overlap. A longer
            // second hop can only extend its lifetime by 25 percent.
            int nextHop = hop == 0 ? params.hop
                    : std::max(hop - hop / 4, std::min(hop + hop / 4, params.hop));
            float nextRate = ratio;
            int nominal = startLag(nextRate, nextHop, params);
            if (p.valid <= nominal + params.search + READER_MARGIN) {
                if (hop == 0) return;
                nextHop = hop;
                nextRate = incomingRate;
                nominal = startLag(nextRate, nextHop, params);
            }

            if (hop == 0) {
                outgoingLag = incomingLag = nominal;
                outgoingRate = incomingRate = nextRate;
                const int head = p.voice / kLayerCorners, slot = p.voice % kLayerCorners;
                constexpr int extra = kLayerCorners - kLayerPlaneCorners;
                // Keep the launch phases of the original four slots.
                age = slot < kLayerPlaneCorners
                        ? (head * kLayerPlaneCorners + slot) * nextHop / (kNativeHeadCount * kLayerPlaneCorners)
                        : (head * extra + slot - kLayerPlaneCorners) * nextHop / (kNativeHeadCount * extra);
            } else {
                outgoingLag = incomingLag;
                outgoingRate = incomingRate;
                incomingLag = align(nominal, params, nextRate, nextHop, p);
                incomingRate = nextRate;
                age = 0;
            }
            hop = nextHop;
            inverseHop = 1.0f / hop;
        }

        static int startLag(float rate, int hop, const Parameters& p) {
            // Keep even the fastest read behind the live input over both hops.
            float travel = std::max(0.0f, rate - 1) * (2 * hop + hop / 4);
            return 2 * READER_MARGIN + p.search + p.preview + (int) std::ceil(travel);
        }

        float align(int nominal, const Parameters& params, float nextRate, int nextHop, const LayerPitch& p) {
            constexpr int points = ALIGN_POINTS;
            int search = params.search, coarse = params.searchStep;
            float span = std::min(nextHop * .5f, std::min((outgoingLag - READER_MARGIN) / outgoingRate,
                    (nominal - search - READER_MARGIN) / nextRate));
            if (span < points) return nominal;
            float step = span / points, energy = 0;
            for (int i = 0; i < points; i++) {
                float offset = i * step;
                float sample = read(outgoingLag - outgoingRate * offset, p.write, p.mask);
                reference[i] = sample;
                offsets[i] = roundFloat(nextRate * offset);
                energy += sample * sample;
            }
            if (energy < points) return nominal;

            float scale = 1 / energy;
            float penalty = .08f / search;
            int origin = p.write - nominal;
            int best = 0;
            float bestScore = similarity(origin, p.mask, points, scale);
            for (int offset = -search; offset <= search; offset += coarse) {
                float score = similarity(origin - offset, p.mask, points, scale) - penalty * std::abs(offset);
                if (score > bestScore) {
                    bestScore = score;
                    best = offset;
                }
            }
            int first = std::max(-search, best - coarse + 1);
            int last = std::min(search, best + coarse - 1);
            for (int offset = first; offset <= last; offset++) {
                float score = similarity(origin - offset, p.mask, points, scale) - penalty * std::abs(offset);
                if (score > bestScore) {
                    bestScore = score;
                    best = offset;
                }
            }
            if (std::abs(best) == search) return nominal + best;
            float before = similarity(origin - best + 1, p.mask, points, scale);
            float center = similarity(origin - best, p.mask, points, scale);
            float after = similarity(origin - best - 1, p.mask, points, scale);
            float curve = before - 2 * center + after;
            float fraction = curve < -1e-6f ? .5f * (before - after) / curve : 0;
            return nominal + best + std::max(-.5f, std::min(.5f, fraction));
        }

        float similarity(int frame, int mask, int points, float scale) {
            float correlation = 0, energy = 0;
            for (int i = 0; i < points; i++) {
                float sample = history[(frame + offsets[i]) & mask];
                correlation += sample * reference[i];
                energy += sample * sample;
            }
            // Signed squared correlation ranks candidates without a square root.
            return correlation * std::abs(correlation) * scale / std::max(1.0f, energy);
        }

        float output(float input, float interpolation) {
            if (mix < .0001f) return input;
            float signal = previous + (shifted - previous) * interpolation;
            return input + (signal - input) * mix;
        }

        float read(float lag, int write, int mask) {
            int whole = (int) lag;
            int frame = write - whole;
            float t = lag - whole;
            float a = history[(frame + 1) & mask], b = history[frame & mask];
            float c = history[(frame - 1) & mask], d = history[(frame - 2) & mask];
            return b + .5f * t * (c - a + t * (2 * a - 5 * b + 4 * c - d + t * (3 * (b - c) + d - a)));
        }
    };
    Channel left, right;
    int voice = 0, sampleRate = 0, mask = 0, write = 0, valid = 0, stride = 0;
    float g = 0, a = 0, b = 0;
    float ratioSlew = 0, filterSlew = 0, mixSlew = 0, inverseStride = 0;
    bool primed = false;
 
public:
    void setLane(int lane) { voice = lane; }

    void prepare(int rate) {
        int capacity = 1;
        // Size for the fastest reader at half rate, a longer second hop,
        // plus the alignment search and preview on either side of its center.
        double maxHop = rate * MAX_WINDOW_MS / 4000.0;
        int required = (int) std::ceil(2.25 * maxHop * (MAX_RATIO - 1) + rate * .010)
                + 2 * READER_MARGIN + 4;
        while (capacity < required) capacity *= 2;
        mask = capacity - 1;
        left.prepare(capacity);
        right.prepare(capacity);
        sampleRate = rate;
        stride = 0;
        reset();
    }

    void reset() {
        left.reset();
        right.reset();
        write = valid = 0;
        primed = false;
    }

    void mix(const PitchInput& input, float liveL, float liveR,
             const Parameters& p, float weight, float& outputL, float& outputR) {
        if (stride != p.stride) {
            stride = p.stride;
            ratioSlew = slew(stride, sampleRate, .030);
            filterSlew = slew(stride * FILTER_INTERVAL, sampleRate, .012);
            mixSlew = slew(stride, sampleRate, .012);
            inverseStride = 1.0f / stride;
            reset();
        }
        if (input.phase == 0) tick(input.left, input.right, p);
        const float interpolation = (input.phase + 1) * inverseStride;
        outputL += left.output(liveL, interpolation) * weight;
        outputR += right.output(liveR, interpolation) * weight;
    }
 
    void tick(float inL, float inR, const Parameters& p) {
        if (!primed) {
            g = p.g;
            left.ratio = p.ratioL;
            right.ratio = p.ratioR;
            primed = true;
        }
        if ((write & (FILTER_INTERVAL - 1)) == 0) {
            g += (p.g - g) * filterSlew;
            a = 1 / (1 + g * (g + INVERSE_Q_A));
            b = 1 / (1 + g * (g + INVERSE_Q_B));
        }
        if (valid <= mask) valid++;
        left.tick(inL, p.ratioL, p.mixL, p, *this);
        right.tick(inR, p.ratioR, p.mixR, p, *this);
        write = (write + 1) & mask;
    }

    static float slew(int interval, int rate, double seconds) {
        return (float) -std::expm1(-interval / (rate * seconds));
    }
};

}  // namespace nout::layers
