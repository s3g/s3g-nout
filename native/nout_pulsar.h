#pragma once

#include <algorithm>
#include <array>
#include <cmath>

#include "nout_engine.h"

namespace nout::readers {

using RingSamples = std::array<const ImmutableSample*, kNativeRingCount>;
using RingPhases = std::array<double, kNativeRingCount>;
using RingGains = std::array<float, kNativeRingCount>;
using FadeTable = std::array<float, 513>;

constexpr double kPi = 3.14159265358979323846;
inline int rounded(float value) { return static_cast<int>(std::floor(static_cast<double>(value) + .5)); }

inline const FadeTable kFade = [] {
    FadeTable table{};
    for (int i = 0; i <= 512; ++i) table[i] = static_cast<float>(std::sin(i * (kPi / 2) / 512));
    return table;
}();

struct PulsarSettings {
    int rate, form, size, window, skew, omit, burst, jitter, spray, reverse;
};

// Pulse scheduling and window shapes adapted from s3g Thru.
// Copyright (c) 2026, Shawn Greenlee. BSD-3-Clause, see licenses/thru-pulsar.txt.
class Pulsar {
    static constexpr int TABLE = 256;
    static constexpr double ROOT_HZ = 261.625565;
    inline static constexpr std::array<int, 9> ON{1, 2, 3, 4, 1, 2, 3, 4, 8};
    inline static constexpr std::array<int, 9> PERIOD{1, 3, 4, 5, 2, 4, 6, 8, 16};
    using Windows = std::array<std::array<float, TABLE + 1>, 5>;
    static const Windows WINDOW;

    static float smooth(float value) {
        const float t = std::min(1.0f, value);
        return t * t * (3 - 2 * t);
    }

    static Windows makeWindows() {
        Windows window{};
        float peak = 0;
        for (int i = 1; i < TABLE; ++i) {
            const float t = i / static_cast<float>(TABLE), end = 1 - t;
            window[0][i] = static_cast<float>(.5 - .5 * std::cos(2 * kPi * t));
            window[1][i] = 16 * t * t * end * end;
            window[2][i] = smooth(std::min(t, end) * 4);
            window[3][i] = smooth(t / .12f) * smooth(end / .12f)
                    * static_cast<float>(std::exp(static_cast<double>(-6 * t)));
            peak = std::max(peak, window[3][i]);
        }
        for (int i = 1; i < TABLE; ++i) window[3][i] /= peak;
        for (int i = 1; i < TABLE; ++i) window[4][i] = window[3][TABLE - i];
        return window;
    }

    static int position(double value, double low, double high) {
        return static_cast<int>(std::floor(1000 * std::log(value / low) / std::log(high / low) + .5));
    }

    static double scaled(int step, double low, double high) {
        return low * std::pow(high / low, step / 1000.0);
    }

    static double pulseRate(int step) {
        static const int defaultRate = position(ROOT_HZ, .1, 2000);
        return step == defaultRate ? ROOT_HZ : scaled(step, .1, 2000);
    }

    static double pulseForm(int step) {
        static const int defaultForm = position(500, 1, 2000);
        return step == defaultForm ? 500 : scaled(step, 1, 2000);
    }

    static double pulseSize(int step) {
        static const int defaultSize = position(4, .5, 1000);
        return step == defaultSize ? 4 : scaled(step, .5, 1000);
    }

    static float envelope(float phase, int shape, float peak) {
        if (phase <= 0 || phase >= 1) return 0;
        const float at = phase < peak ? .5f * phase / peak : .5f + .5f * (phase - peak) / (1 - peak);
        const float index = at * TABLE;
        const int i = std::min(TABLE - 1, static_cast<int>(index));
        const auto& table = WINDOW[shape];
        return table[i] + (table[i + 1] - table[i]) * (index - i);
    }

    struct Tap {
        const ImmutableSample* sample = nullptr;
        int ring = 0;
        double low = 0, span = 0, high = 0, filterWidth = 0;
        float weight = 0, filterMix = 0;

        void set(const ImmutableSample& source, int layer, double phase, double sizeMs, double inverse, float gain) {
            clear();
            if (gain > 0) {
                sample = &source;
                sample->readers.fetch_add(1, std::memory_order_relaxed);
            }
            ring = layer;
            span = std::min<double>(source.frames - 1, source.rate * sizeMs * .001);
            low = std::min(source.frames - 1 - span, phase * (source.frames - 1));
            high = low + span;
            weight = gain;
            double increment = span * inverse;
            filterMix = increment <= 1.05 ? 0 : static_cast<float>(std::min(1.0, (increment - 1) * 2));
            filterWidth = std::min(64.0, increment);
        }

        void clear() {
            if (sample == nullptr) return;
            sample->readers.fetch_sub(1, std::memory_order_release);
            sample = nullptr;
        }

        float from() const { return (float) (low / (sample->frames - 1)); }
        float to() const { return static_cast<float>(high / (sample->frames - 1)); }
    };

    struct Pulse {
        Tap inner, outer;
        double age = 0, duration = 0, inverse = 0;
        float peak = 0;
        int shape = 0;
        bool reverse = false;

        bool active() const { return age < duration; }

        void clear() {
            duration = 0;
            inner.clear();
            outer.clear();
        }
    };

    std::array<Pulse, 8> pulses{};
    uint32_t seed = 0, randomState = 0;
    int sampleRate = 48000, lastRing = 0;
    uint64_t event = 0;
    double clock = 0, frequency = 0, form = 0, size = 0;
    double targetFrequency = 0, targetForm = 0, targetSize = 0;
    float smoothing = 0, pole = 0, overlapGain = 1;
    float lastFrom = 0, lastTo = 0, lastMs = 0, inL = 0, inR = 0, outL = 0, outR = 0;
    bool limited = false;

public:
    static float windowEnvelope(float phase, int shape) { return envelope(phase, shape, .5f); }

    float left = 0, right = 0;

    Pulsar() = default;
    Pulsar(const Pulsar&) = delete;
    Pulsar& operator=(const Pulsar&) = delete;
    ~Pulsar() { reset(); }
    void setSeed(uint32_t value) { seed = value; }

    void prepare(int rate) {
        sampleRate = rate;
        smoothing = (float) -std::expm1(-1.0 / (.025 * sampleRate));
        pole = static_cast<float>(std::exp(-2 * kPi * 8 / sampleRate));
        reset();
    }

    void reset() {
        for (auto& pulse : pulses) pulse.clear();
        clock = event = 0;
        randomState = seed;
        frequency = 0;
        overlapGain = 1;
        lastFrom = lastTo = lastMs = 0;
        inL = inR = outL = outR = left = right = 0;
        limited = false;
    }

    void set(const PulsarSettings& config) {
        targetFrequency = pulseRate(config.rate);
        targetForm = pulseForm(config.form);
        targetSize = pulseSize(config.size);
    }

    void tick(const RingSamples& samples, const RingPhases& phase, float radius, const FadeTable& fade, const PulsarSettings& config,
              const RingGains& sourceGain, const RingGains& sourceStep, int frame, double maximumOverlap, bool emit) {
        if (frequency == 0) {
            frequency = targetFrequency;
            form = targetForm;
            size = targetSize;
        }
        frequency += (targetFrequency - frequency) * smoothing;
        form += (targetForm - form) * smoothing;
        size += (targetSize - size) * smoothing;
        double step = frequency / sampleRate;
        if (emit) {
            if (clock <= 0) {
                double jitter = config.jitter * .0045;
                launch(samples, phase, radius, fade, config, -clock / step, maximumOverlap * (1 - jitter) / step);
                clock += 1 + (jitter > 0 ? jitter * (2 * random() - 1) : 0);
            }
            clock -= step;
        }

        left = right = 0;
        float envelopes = 0;
        for (auto& pulse : pulses) {
            if (!pulse.active()) continue;
            double fraction = pulse.age * pulse.inverse;
            float gain = envelope((float) fraction, pulse.shape, pulse.peak);
            envelopes += gain;
            double position = pulse.reverse ? 1 - fraction : fraction;
            if (gain > 0) {
                read(pulse.inner, position, gain, sourceGain, sourceStep, frame);
                if (pulse.outer.sample != nullptr) {
                    read(pulse.outer, position, gain, sourceGain, sourceStep, frame);
                }
            }
            if (++pulse.age >= pulse.duration) pulse.clear();
        }
        overlapGain += (1 / std::max(1.0f, envelopes) - overlapGain) * smoothing;
        float dryL = left * overlapGain * .8f, dryR = right * overlapGain * .8f;
        outL = dc(dryL - inL + pole * outL);
        outR = dc(dryR - inR + pole * outR);
        inL = dryL;
        inR = dryR;
        left = outL;
        right = outR;
    }

    static float dc(float value) { return std::abs(value) < 1e-6f ? 0 : value; }

    void launch(const RingSamples& samples, const RingPhases& phase, float radius, const FadeTable& fade, const PulsarSettings& config,
                        double age, double longestPulse) {
        const uint64_t ordinal = event++;
        if (ordinal % PERIOD[config.burst] >= static_cast<uint64_t>(ON[config.burst])
                || (config.omit > 0 && random() < config.omit * .01f)) return;
        Pulse* pulse = nullptr;
        for (auto& candidate : pulses) {
            if (!candidate.active()) {
                pulse = &candidate;
                break;
            }
        }
        if (pulse == nullptr) {
            limited = true;
            return;
        }

        double requested = sampleRate / form;
        pulse->duration = std::max(16.0, std::min(requested, longestPulse));
        pulse->inverse = 1 / pulse->duration;
        pulse->age = age;
        pulse->peak = .1f + .008f * config.skew;
        pulse->shape = config.window;
        pulse->reverse = config.reverse > 0 && random() < config.reverse * .01f;
        double offset = config.spray == 0 ? 0 : (2 * random() - 1) * config.spray * .005;
        const int inner = static_cast<int>(radius);
        const int outer = std::min(kNativeRingCount - 1, inner + 1);
        int index = (int) ((radius - inner) * (fade.size() - 1));
        pulse->inner.set(*samples[inner], inner, bound(phase[inner] + offset), size, pulse->inverse, fade[fade.size() - 1 - index]);
        pulse->outer.set(*samples[outer], outer, bound(phase[outer] + offset), size, pulse->inverse, fade[index]);
        const Tap& marker = index <= 256 ? pulse->inner : pulse->outer;
        lastRing = marker.ring;
        lastFrom = marker.from();
        lastTo = marker.to();
        lastMs = (float) (pulse->duration * 1000 / sampleRate);
        limited = std::abs(pulse->duration - requested) > .01;
    }

    void read(const Tap& tap, double phase, float envelope, const RingGains& gain, const RingGains& step, int frame) {
        const auto& sample = *tap.sample;
        double position = tap.low + phase * tap.span;
        float mix = tap.weight * envelope * (gain[tap.ring] + step[tap.ring] * frame);
        float filtered = tap.filterMix;
        if (filtered == 0) {
            addSample(sample, position, mix);
            return;
        }
        // Average a bounded neighborhood when a short pulse reads the source faster than 1×.
        if (filtered < 1) addSample(sample, position, mix * (1 - filtered));
        double spread = tap.filterWidth;
        for (int tapIndex = 0; tapIndex < 4; tapIndex++) {
            double at = std::max(tap.low, std::min(tap.high, position + spread * (tapIndex * .5 - .75)));
            addSample(sample, at, mix * filtered * .25f);
        }
    }

    void addSample(const ImmutableSample& audio, double position, float weight) {
        int frame = std::min(audio.frames - 1, (int) position);
        int first = frame * audio.channels;
        int next = frame + 1 < audio.frames ? first + audio.channels : first;
        float fraction = (float) (position - frame);
        const auto& pcm = audio.pcm;
        float l = pcm[first] + (pcm[next] - pcm[first]) * fraction;
        float r = audio.channels == 1 ? l : pcm[first + 1] + (pcm[next + 1] - pcm[first + 1]) * fraction;
        left += l * weight;
        right += r * weight;
    }

    float random() {
        randomState ^= randomState << 13;
        randomState ^= randomState >> 17;
        randomState ^= randomState << 5;
        return (randomState & 0xffffff) / 16777216.0f;
    }

    static double bound(double value) { return std::clamp(value, 0.0, 1.0); }

    uint64_t visual() const {
        if (lastMs == 0) return 0;
        int active = 0;
        for (auto& pulse : pulses) if (pulse.active()) active++;
        return static_cast<uint64_t>(rounded(lastFrom * 65535))
                | (static_cast<uint64_t>(rounded(lastTo * 65535)) << 16)
                | (static_cast<uint64_t>(rounded(lastMs * 10)) << 32)
                | (static_cast<uint64_t>(active) << 46)
                | (static_cast<uint64_t>(lastRing) << 49)
                | (static_cast<uint64_t>(limited) << 51);
    }
};

inline const Pulsar::Windows Pulsar::WINDOW = Pulsar::makeWindows();

}  // namespace nout::readers
