#pragma once

#include <algorithm>
#include <array>
#include <cmath>

#if defined(__aarch64__) || defined(__ARM_NEON)
#include <arm_neon.h>
#endif

#include "nout_pulsar.h"

namespace nout::readers {

struct LoopPcm final {
    float left, right, attenuation;
};

inline LoopPcm readLoopPcmScalar(const ImmutableSample& sample, double phase, float join,
                           float seamDuck) noexcept {
    const double span = static_cast<double>(sample.frames) - join;
    const double position = join + phase * span;
    const int32_t frame = std::min(sample.frames - 1, static_cast<int32_t>(position));
    const int32_t next = frame + 1 < sample.frames ? frame + 1
            : join == 0.0f ? 0 : frame;
    const float fraction = static_cast<float>(position - frame);
    const std::size_t a = static_cast<std::size_t>(frame) * sample.channels;
    const std::size_t b = static_cast<std::size_t>(next) * sample.channels;
    float sampleLeft = sample.pcm[a] + (sample.pcm[b] - sample.pcm[a]) * fraction;
    float sampleRight = sample.channels == 1 ? sampleLeft
            : sample.pcm[a + 1] + (sample.pcm[b + 1] - sample.pcm[a + 1]) * fraction;
    float attenuation = 1.0f;
    if (join > 0.0f && position >= span) {
        const double prefix = position - span;
        const int32_t prefixFrame = static_cast<int32_t>(prefix);
        const float prefixFraction = static_cast<float>(prefix - prefixFrame);
        const std::size_t c = static_cast<std::size_t>(prefixFrame) * sample.channels;
        const std::size_t d = c + sample.channels;
        const float nextLeft = sample.pcm[c]
                + (sample.pcm[d] - sample.pcm[c]) * prefixFraction;
        const float nextRight = sample.channels == 1 ? nextLeft : sample.pcm[c + 1]
                + (sample.pcm[d + 1] - sample.pcm[c + 1]) * prefixFraction;
        const float t = static_cast<float>((position - span) / join);
        const float blend = t * t * (3.0f - 2.0f * t);
        sampleLeft += (nextLeft - sampleLeft) * blend;
        sampleRight += (nextRight - sampleRight) * blend;
        attenuation *= 1.0f - seamDuck * (4.0f * t * (1.0f - t));
    }
    return {sampleLeft, sampleRight, attenuation};
}

[[gnu::always_inline]] inline LoopPcm readLoopPcm(const ImmutableSample& sample, double phase,
                                                   float join, float seamDuck) noexcept {
#if defined(__aarch64__) || defined(__ARM_NEON)
    if (sample.channels == 2) {
        const double span = static_cast<double>(sample.frames) - join;
        const double position = join + phase * span;
        const auto frame = static_cast<int32_t>(position);
        if (frame + 1 < sample.frames && (join == 0.0f || position < span)) {
            const auto fraction = static_cast<float>(position - frame);
            const auto frames = vmovl_s16(vld1_s16(sample.pcm.data() + static_cast<std::size_t>(frame) * 2));
            const int32x2_t from = vget_low_s32(frames);
            const int32x2_t delta = vsub_s32(vget_high_s32(frames), from);
            const float32x2_t mixed = vadd_f32(vcvt_f32_s32(from), vmul_n_f32(vcvt_f32_s32(delta), fraction));
            return {vget_lane_f32(mixed, 0), vget_lane_f32(mixed, 1), 1.0f};
        }
    }
#endif
    return readLoopPcmScalar(sample, phase, join, seamDuck);
}

inline float scrubSampleAt(const ImmutableSample& sample, int32_t frame,
                                 int32_t channel, bool wrapEdge) noexcept {
    if (frame < 0) frame = wrapEdge ? frame + sample.frames : 0;
    if (frame >= sample.frames) frame = wrapEdge ? frame - sample.frames : sample.frames - 1;
    return sample.pcm[static_cast<std::size_t>(frame) * sample.channels + channel];
}

inline float cubicScrubSample(const ImmutableSample& sample, double position,
                                    int32_t channel, bool wrapEdge) noexcept {
    const int32_t frame = static_cast<int32_t>(position);
    const float fraction = static_cast<float>(position - frame);
    const float a = scrubSampleAt(sample, frame - 1, channel, wrapEdge);
    const float b = scrubSampleAt(sample, frame, channel, wrapEdge);
    const float c = scrubSampleAt(sample, frame + 1, channel, wrapEdge);
    const float d = scrubSampleAt(sample, frame + 2, channel, wrapEdge);
    const float slope = 0.5f * (c - a);
    const float curve = a - 2.5f * b + 2.0f * c - 0.5f * d;
    const float cubic = 0.5f * (d - a) + 1.5f * (b - c);
    const float value = ((cubic * fraction + curve) * fraction + slope) * fraction + b;
    return std::max(-32768.0f, std::min(32767.0f, value));
}

inline void filterScrubPcm(const ImmutableSample& sample, double phase, float velocity,
                           float join, float duck, float& gain,
                           float& filterLeft, float& filterRight) noexcept {
    const double span = static_cast<double>(sample.frames) - join;
    const double position = join + phase * span;
    const bool wrapEdge = join == 0.0f;
    float left = cubicScrubSample(sample, position, 0, wrapEdge);
    float right = sample.channels == 1 ? left
            : cubicScrubSample(sample, position, 1, wrapEdge);
    if (join > 0.0f && position >= span) {
        const double prefix = position - span;
        const float nextLeft = cubicScrubSample(sample, prefix, 0, false);
        const float nextRight = sample.channels == 1 ? nextLeft
                : cubicScrubSample(sample, prefix, 1, false);
        const float t = static_cast<float>(prefix / join);
        const float blend = t * t * (3.0f - 2.0f * t);
        left += (nextLeft - left) * blend;
        right += (nextRight - right) * blend;
        gain *= 1.0f - duck * (4.0f * t * (1.0f - t));
    }
    const float ratio = std::abs(velocity) * sample.frames / sample.rate;
    const float filter = ratio <= 1.0f ? 1.0f : std::min(1.0f, 1.8f / ratio);
    filterLeft += (left - filterLeft) * filter;
    filterRight += (right - filterRight) * filter;
}

// A bounded correlation search aligns two pitch-speed reads to the loop timeline.
class StretchReader final {
    static constexpr int kPoints = 48;
    std::array<float, kPoints> referenceL_{}, referenceR_{};
    uint64_t serial_ = 0;
    uint32_t nextFrame_ = 0;
    int age_ = 0;

    static double wrap(double phase) noexcept {
        if (phase >= 0 && phase < 1) return phase;
        if (phase >= 1 && phase < 2) return phase - 1;
        if (phase >= -1 && phase < 0) return phase + 1;
        return phase - std::floor(phase);
    }

    static int wrapFrame(int frame, int span) noexcept {
        if (frame < 0) return frame + span;
        return frame >= span ? frame - span : frame;
    }

    float reference(const ImmutableSample& sample, int origin, int span, int start, int stride) noexcept {
        float energy = 0;
        for (int index = 0, frame = start; index < kPoints; ++index, frame = wrapFrame(frame + stride, span)) {
            const int offset = (origin + frame) * sample.channels;
            const float left = sample.pcm[offset];
            const float right = sample.channels == 2 ? sample.pcm[offset + 1] : 0.0f;
            referenceL_[index] = left;
            referenceR_[index] = right;
            energy += left * left + right * right;
        }
        return energy;
    }

    float score(const ImmutableSample& sample, int origin, int span, int start, int stride,
                float referenceEnergy) const noexcept {
        float correlation = 0, energy = 0;
        for (int index = 0, frame = wrapFrame(start, span); index < kPoints;
                ++index, frame = wrapFrame(frame + stride, span)) {
            const int offset = (origin + frame) * sample.channels;
            const float left = sample.pcm[offset];
            const float right = sample.channels == 2 ? sample.pcm[offset + 1] : 0.0f;
            correlation += left * referenceL_[index] + right * referenceR_[index];
            energy += left * left + right * right;
        }
        return static_cast<float>(correlation / std::sqrt(static_cast<double>(
                std::max(1.0f, energy) * referenceEnergy)));
    }

    double aligned(const ImmutableSample& sample, float join, double phase, double step, int hop) noexcept {
        const int origin = static_cast<int>(join);
        const int span = sample.frames - origin;
        const int search = std::min(sample.rate * 15 / 1000, span / 4);
        if (search < 8) return phase;
        int stride = std::min(span - 1, std::max(1, static_cast<int>(
                std::abs(step) * span * hop / (kPoints * 2))));
        if (step < 0) stride = -stride;
        const double period = sample.frames - static_cast<double>(join);
        const double from = outgoing * period + join - origin;
        const double to = phase * period + join - origin;
        const int start = static_cast<int>(from), target = static_cast<int>(to);
        const float energy = reference(sample, origin, span, start, stride);
        if (energy < kPoints) return phase;

        auto candidate = [&](int offset) {
            return score(sample, origin, span, target + offset, stride, energy)
                    - .02f * std::abs(offset) / search;
        };
        const int coarse = std::max(1, search / 48);
        int best = 0;
        float bestScore = candidate(0);
        for (int offset = -search; offset <= search; offset += coarse) {
            const float value = candidate(offset);
            if (value > bestScore) {
                bestScore = value;
                best = offset;
            }
        }
        const int first = std::max(-search, best - coarse + 1);
        const int last = std::min(search, best + coarse - 1);
        for (int offset = first; offset <= last; ++offset) {
            const float value = candidate(offset);
            if (value > bestScore) {
                bestScore = value;
                best = offset;
            }
        }
        double fine = 0;
        if (std::abs(best) < search) {
            const float left = score(sample, origin, span, target + best - 1, stride, energy);
            const float center = score(sample, origin, span, target + best, stride, energy);
            const float right = score(sample, origin, span, target + best + 1, stride, energy);
            const float curve = left - 2 * center + right;
            if (curve < -1e-8f) fine = std::clamp(.5 * (left - right) / curve, -.5, .5);
        }
        return wrap((target + best + fine + (from - start) - (join - origin)) / period);
    }

public:
    double outgoing = 0, incoming = 0;
    float blend = 0;

    void reset() noexcept { serial_ = 0; }

    void begin(const ImmutableSample& sample, float join, double phase, double pitchStep,
               double clockStep, int hop, uint32_t frame, int lane) noexcept {
        if (serial_ != sample.serial || frame != nextFrame_) {
            outgoing = incoming = phase;
            age_ = lane * hop / (kNativeHeadCount * kNativeRingCount);
            serial_ = sample.serial;
        } else if (age_ == hop) {
            outgoing = incoming;
            incoming = std::abs(pitchStep - clockStep) < std::abs(pitchStep) * .001
                    ? phase : aligned(sample, join, phase, pitchStep, hop);
            age_ = 0;
        }
        nextFrame_ = frame + 1;
        const float progress = age_ / static_cast<float>(hop);
        blend = progress * progress * (3 - 2 * progress);
    }

    void advance(double step) noexcept {
        incoming = wrap(incoming + step);
        outgoing = wrap(outgoing + step);
        ++age_;
    }
};

constexpr int kLoopHeaderFields = kNativeRingCount * 5 + 2;
constexpr int kLoopFrameFields = 9 + kNativeRingCount * 2;
constexpr int kPitchLock = 1, kFitRings = 2;

struct LoopBlock final {
    struct Ramp final { float join, joinStep, gain, gainStep; double advance; };
    std::array<Ramp, kNativeRingCount> rings{};
    float duck, duckStep;
    explicit LoopBlock(const double* header) noexcept {
        // Match NoutEngine.finishReader's loop header packing.
        for (auto& ramp : rings) {
            ramp.join = *header++;
            ramp.joinStep = *header++;
            ramp.gain = *header++;
            ramp.gainStep = *header++;
            ramp.advance = *header++;
        }
        duck = *header++;
        duckStep = *header;
    }
};

class LoopOptionsReader final {
    std::array<StretchReader, kNativeRingCount> stretch_{};
    int reset_ = -1;

public:
    void reset(int token) noexcept {
        if (reset_ == token) return;
        for (auto& reader : stretch_) reader.reset();
        reset_ = token;
    }

    void render(const RingSamples& samples, const LoopBlock& block, const double* control,
                int frame, uint32_t position, int hop, int head, int options,
                RingGains& filterLeft, RingGains& filterRight,
                float& outL, float& outR) noexcept {
        const float radius = control[0], gain = control[1], left = control[2], right = control[3];
        const float scrubGain = control[6];
        const double speed = control[4];
        const float fade = control[5];
        const double scrubPhase = control[7];
        const float velocity = control[8];
        const double* phase = control + 9;
        const double* before = phase + kNativeRingCount;
        const int inner = static_cast<int>(radius);
        const int fraction = static_cast<int>((radius - inner) * 512);
        const int outer = fraction > 0 && inner + 1 < kNativeRingCount ? inner + 1 : inner;
        const bool fit = (options & kFitRings) != 0;
        const bool lock = (options & kPitchLock) != 0;
        const float duck = block.duck + block.duckStep * frame;
        if (gain >= .00001f) for (int ring = inner; ring <= outer; ++ring) {
            const auto& sample = *samples[ring];
            const auto& ramp = block.rings[ring];
            const float join = ramp.join + ramp.joinStep * frame;
            const float source = ramp.gain + ramp.gainStep * frame;
            const float weight = kFade[ring == inner ? 512 - fraction : fraction] * gain;
            auto mix = [&](double position, float contribution) {
                if (contribution < .00001f) return;
                const auto pcm = readLoopPcm(sample, position, join, duck);
                contribution *= source;
                contribution *= pcm.attenuation;
                outL += pcm.left * contribution * left;
                outR += pcm.right * contribution * right;
            };
            if (fade == 0 && speed != 0 && (lock || (fit && ring != 0))) {
                const double pitchStep = ramp.advance * (lock ? std::copysign(1.0, speed) : speed);
                const double clockStep = block.rings[fit ? 0 : ring].advance * speed;
                auto& reader = stretch_[ring];
                reader.begin(sample, join, phase[ring], pitchStep, clockStep, hop,
                             position, head * kNativeRingCount + ring);
                if (reader.outgoing == reader.incoming) mix(reader.incoming, weight);
                else {
                    mix(reader.outgoing, weight * (1 - reader.blend));
                    mix(reader.incoming, weight * reader.blend);
                }
                reader.advance(pitchStep);
            } else {
                mix(phase[ring], weight * (1 - fade));
                if (fade > 0) mix(before[ring], weight * fade);
            }
        }
        if (scrubGain < .00001f) return;
        for (int ring = inner; ring <= outer; ++ring) {
            const auto& ramp = block.rings[ring];
            float contribution = kFade[ring == inner ? 512 - fraction : fraction] * scrubGain;
            if (contribution < .00001f) continue;
            contribution *= ramp.gain + ramp.gainStep * frame;
            filterScrubPcm(*samples[ring], scrubPhase, velocity, ramp.join + ramp.joinStep * frame,
                           duck, contribution, filterLeft[ring], filterRight[ring]);
            outL += filterLeft[ring] * contribution * left;
            outR += filterRight[ring] * contribution * right;
        }
    }
};

}  // namespace nout::readers
