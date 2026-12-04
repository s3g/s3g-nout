#include "nout_reference.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>

namespace nout {
namespace {

constexpr int32_t kCount = 4;
constexpr int32_t kFadeSize = 512;
constexpr int32_t kOutputRate = 48000;
constexpr float kOutputCeiling = 29204.0f;
constexpr double kHalfPi = 1.5707963267948966192;
constexpr double kTwoPi = 6.2831853071795864769;

double wrap(double phase) noexcept {
    if (phase >= 0.0 && phase < 1.0) return phase;
    if (phase >= 1.0 && phase < 2.0) return phase - 1.0;
    if (phase >= -1.0 && phase < 0.0) return phase + 1.0;
    return phase - std::floor(phase);
}

float amplitude(int32_t db) noexcept {
    return static_cast<float>(std::pow(10.0, db / 20.0));
}

int16_t javaRoundToShort(float value) noexcept {
    const int32_t rounded = static_cast<int32_t>(std::floor(value + 0.5f));
    return static_cast<int16_t>(rounded);
}

int32_t javaRound(float value) noexcept {
    return static_cast<int32_t>(std::floor(value + 0.5f));
}

void readRing(const ReferenceSample& sample, double phase, float join,
              float gain, float left, float right, float& mixLeft,
              float& mixRight) noexcept {
    if (gain < 0.00001f || sample.frames < 2) return;
    const double span = static_cast<double>(sample.frames) - join;
    const double position = join + phase * span;
    const int32_t index = std::min(sample.frames - 1, static_cast<int32_t>(position));
    const int32_t a = index * sample.channels;
    const int32_t b = index + 1 < sample.frames ? a + sample.channels : (join == 0.0f ? 0 : a);
    const float fraction = static_cast<float>(position - index);
    const auto& pcm = sample.pcm;
    float l = pcm[a] + (pcm[b] - pcm[a]) * fraction;
    float r = sample.channels == 1
            ? l : pcm[a + 1] + (pcm[b + 1] - pcm[a + 1]) * fraction;
    if (join > 0.0f && position >= span) {
        const double prefix = position - span;
        const int32_t at = static_cast<int32_t>(prefix);
        const int32_t c = at * sample.channels;
        const int32_t d = c + sample.channels;
        const float u = static_cast<float>(prefix - at);
        const float nextL = pcm[c] + (pcm[d] - pcm[c]) * u;
        const float nextR = sample.channels == 1
                ? nextL : pcm[c + 1] + (pcm[d + 1] - pcm[c + 1]) * u;
        const float t = static_cast<float>(prefix / join);
        const float blend = t * t * (3.0f - 2.0f * t);
        l += (nextL - l) * blend;
        r += (nextR - r) * blend;
    }
    mixLeft += l * gain * left;
    mixRight += r * gain * right;
}

}  // namespace

void renderLoopFixture(const std::array<ReferenceSample, 4>& samples,
                       int32_t frames, int16_t* output) noexcept {
    std::array<float, kFadeSize + 1> fade{};
    for (int32_t i = 0; i <= kFadeSize; ++i) {
        fade[i] = static_cast<float>(std::sin(i * kHalfPi / kFadeSize));
    }
    std::array<double, kCount> phase{0.18, 0.18, 0.18, 0.18};
    std::array<double, kCount> advance{};
    std::array<float, kCount> join{};
    for (int32_t ring = 0; ring < kCount; ++ring) {
        const auto& sample = samples[ring];
        join[ring] = std::min(sample.frames * 0.25f, sample.rate * 0.003f);
        const double sourceStep = sample.rate / static_cast<double>(kOutputRate);
        advance[ring] = sourceStep / (sample.frames - join[ring]);
    }

    constexpr float radius = 0.35f;
    const int32_t inner = static_cast<int32_t>(radius);
    const int32_t fraction = static_cast<int32_t>((radius - inner) * kFadeSize);
    const float clockSlew = 220.0f / kOutputRate;
    const float level = amplitude(-11);
    const float targetPan = fade[kFadeSize / 2] * 1.41421356f;
    float panLeft = 1.0f;
    float panRight = 1.0f;
    float headGain = 0.0f;
    const float outputTarget = amplitude(12);
    float outputGain = outputTarget;
    float limiterGain = 1.0f;
    const float limiterRelease = static_cast<float>(1.0 - std::exp(-1.0 / (kOutputRate * 0.060)));

    for (int32_t frame = 0; frame < frames; ++frame) {
        panLeft += (targetPan - panLeft) * clockSlew;
        panRight += (targetPan - panRight) * clockSlew;
        headGain += (level - headGain) * clockSlew;
        float left = 0.0f;
        float right = 0.0f;
        readRing(samples[inner], phase[inner], join[inner],
                 fade[kFadeSize - fraction] * headGain, panLeft, panRight, left, right);
        if (fraction > 0 && inner + 1 < kCount) {
            readRing(samples[inner + 1], phase[inner + 1], join[inner + 1],
                     fade[fraction] * headGain, panLeft, panRight, left, right);
        }
        for (int32_t ring = 0; ring < kCount; ++ring) {
            phase[ring] = wrap(phase[ring] + advance[ring]);
        }

        outputGain += (outputTarget - outputGain) * clockSlew;
        left *= outputGain;
        right *= outputGain;
        const float peak = std::max(std::abs(left), std::abs(right));
        const float limit = peak > kOutputCeiling ? kOutputCeiling / peak : 1.0f;
        limiterGain = std::min(limit, limiterGain + (1.0f - limiterGain) * limiterRelease);
        output[frame * 2] = javaRoundToShort(left * limiterGain);
        output[frame * 2 + 1] = javaRoundToShort(right * limiterGain);
    }
}

void renderGrainFixture(const std::array<ReferenceSample, 4>& samples,
                        int32_t frames, int16_t* output) noexcept {
    struct Voice final {
        int32_t inner = 0, outer = 0, age = 0, length = 0;
        float innerGain = 0.0f, outerGain = 0.0f, windowScale = 0.0f;
        float left = 1.0f, right = 1.0f;
        double a = 0.0, b = 0.0, advanceA = 0.0, advanceB = 0.0;
        bool active() const noexcept { return age < length; }
    };

    std::array<float, kFadeSize + 1> fade{};
    for (int32_t i = 0; i <= kFadeSize; ++i) {
        fade[i] = static_cast<float>(std::sin(i * kHalfPi / kFadeSize));
    }
    std::array<float, kFadeSize> window{};
    for (int32_t i = 0; i < kFadeSize; ++i) {
        window[i] = static_cast<float>(0.5 - 0.5 * std::cos(kTwoPi * i / kFadeSize));
    }
    std::array<double, kCount> phase{0.11, 0.11, 0.11, 0.11};
    std::array<double, kCount> advance{};
    std::array<float, kCount> join{};
    for (int32_t ring = 0; ring < kCount; ++ring) {
        const auto& sample = samples[ring];
        join[ring] = std::min(sample.frames * 0.25f, sample.rate * 0.003f);
        const double sourceStep = sample.rate / static_cast<double>(kOutputRate);
        advance[ring] = sourceStep / (sample.frames - join[ring]);
    }

    constexpr int32_t grainSizeMs = 120;
    constexpr int32_t density = 240;
    constexpr int32_t scatter = 100;
    constexpr int32_t reverse = 50;
    constexpr int32_t spread = 100;
    constexpr float spray = 20.0f;
    constexpr float radius = 0.45f;
    const int32_t grainLength = kOutputRate * grainSizeMs / 1000;
    const int32_t grainInterval = kOutputRate / density;
    const float grainGain = std::min(1.0f, 2.0f * grainInterval / grainLength);
    const float pitchRatio = static_cast<float>(std::pow(2.0, -7.0 / 12.0));
    const float clockSlew = 220.0f / kOutputRate;
    const float level = amplitude(-11);
    const float targetPan = fade[kFadeSize / 2] * 1.41421356f;
    const float outputTarget = amplitude(12);
    const float limiterRelease = static_cast<float>(1.0 - std::exp(-1.0 / (kOutputRate * 0.060)));
    float panLeft = 1.0f, panRight = 1.0f, headGain = 0.0f;
    float outputGain = outputTarget, limiterGain = 1.0f;
    int32_t remaining = 0, timingOffset = 0;
    uint32_t rng = 1871;
    std::array<Voice, 32> voices{};

    const auto random = [&rng]() noexcept {
        rng = rng * 1664525u + 1013904223u;
        return static_cast<float>(rng >> 8) / 16777216.0f;
    };
    const auto launch = [&]() noexcept {
        Voice* oldest = &voices[0];
        for (auto& voice : voices) {
            if (!voice.active()) {
                oldest = &voice;
                break;
            }
            if (voice.length - voice.age < oldest->length - oldest->age) oldest = &voice;
        }
        const int32_t inner = static_cast<int32_t>(radius);
        const int32_t outer = std::min(kCount - 1, inner + 1);
        const int32_t fraction = static_cast<int32_t>((radius - inner) * kFadeSize);
        oldest->length = grainLength;
        oldest->age = 0;
        oldest->inner = inner;
        oldest->outer = outer;
        oldest->innerGain = fade[kFadeSize - fraction] * grainGain;
        oldest->outerGain = fade[fraction] * grainGain;
        oldest->windowScale = (kFadeSize - 1.0f) / grainLength;
        oldest->left = oldest->right = 1.0f;

        const float offset = (random() * 2.0f - 1.0f) * spray / 100.0f;
        int32_t direction = 1;
        if (random() * 100.0f < reverse) direction = -direction;
        const float voicePan = (random() * 2.0f - 1.0f) * spread / 100.0f;
        const int32_t pan = javaRound((voicePan + 1.0f) * kFadeSize / 2.0f);
        oldest->left = fade[kFadeSize - pan] * 1.41421356f;
        oldest->right = fade[pan] * 1.41421356f;
        oldest->a = wrap(phase[inner] + offset);
        oldest->b = wrap(phase[outer] + offset);
        oldest->advanceA = advance[inner] * direction * pitchRatio;
        oldest->advanceB = advance[outer] * direction * pitchRatio;
    };

    for (int32_t frame = 0; frame < frames; ++frame) {
        panLeft += (targetPan - panLeft) * clockSlew;
        panRight += (targetPan - panRight) * clockSlew;
        headGain += (level - headGain) * clockSlew;
        if (remaining-- <= 0) {
            launch();
            const int32_t nextOffset = javaRound((random() * 2.0f - 1.0f)
                                                  * grainInterval * scatter * 0.0045f);
            remaining = grainInterval + nextOffset - timingOffset - 1;
            timingOffset = nextOffset;
        }

        float left = 0.0f;
        float right = 0.0f;
        for (auto& voice : voices) {
            if (!voice.active()) continue;
            if (headGain >= 0.00001f) {
                const int32_t windowIndex = static_cast<int32_t>(voice.age * voice.windowScale);
                const float weight = headGain * window[windowIndex];
                const float voiceLeft = panLeft * voice.left;
                const float voiceRight = panRight * voice.right;
                readRing(samples[voice.inner], voice.a, join[voice.inner],
                         weight * voice.innerGain, voiceLeft, voiceRight, left, right);
                if (voice.outerGain > 0.0f) {
                    readRing(samples[voice.outer], voice.b, join[voice.outer],
                             weight * voice.outerGain, voiceLeft, voiceRight, left, right);
                }
            }
            voice.a = wrap(voice.a + voice.advanceA);
            voice.b = wrap(voice.b + voice.advanceB);
            ++voice.age;
        }
        for (int32_t ring = 0; ring < kCount; ++ring) phase[ring] = wrap(phase[ring] + advance[ring]);

        outputGain += (outputTarget - outputGain) * clockSlew;
        left *= outputGain;
        right *= outputGain;
        const float peak = std::max(std::abs(left), std::abs(right));
        const float limit = peak > kOutputCeiling ? kOutputCeiling / peak : 1.0f;
        limiterGain = std::min(limit, limiterGain + (1.0f - limiterGain) * limiterRelease);
        output[frame * 2] = javaRoundToShort(left * limiterGain);
        output[frame * 2 + 1] = javaRoundToShort(right * limiterGain);
    }
}

}  // namespace nout

