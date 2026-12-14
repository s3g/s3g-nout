#pragma once

#include <algorithm>
#include <array>
#include <cmath>

#include "nout_engine.h"

namespace nout::readers {

class Feedback final {
public:
    void configure(int rate, int generation, int time, int regen, int drive, int damp, int source, unsigned head) noexcept {
        const float seconds = .003f * std::pow(800.f / 3.f, time * .01f);
        time_ = seconds * rate;
        regen_ = regen * .0124f;
        drive_ = 1 + drive * .058f;
        damping_ = pole(std::min(rate * .42f, 18000.f * std::pow(.014f, damp * .01f)), rate);
        dcPole_ = pole(5.f, rate);
        slew_ = 1 - pole(32.f, rate);
        source_ = source;
        if (rate_ != rate || generation_ != generation) {
            rate_ = rate;
            generation_ = generation;
            random_ = 0x4f39a12du + 0x6a09e667u * head + 0x13e98b7du * static_cast<unsigned>(generation);
            lowCoefficient_ = 2 * std::cos(6.283185307f * 385.f / rate);
            highCoefficient_ = 2 * std::cos(6.283185307f * 1337.f / rate);
            burstSlew_ = 1 - pole(1500, rate);
            delay_ = time_;
            left = right = 0;
            cut();
            fade_ = 0;
        }
    }

    void tick(float angle, int event, int ring, double phase, const ImmutableSample& source) noexcept {
        if (event & 2) cut();
        if (event & 1) {
            burstFrames_ = sampleFrames_ = 0;
            if (source_ == 1) {
                sampleRing_ = ring;
                samplePosition_ = phase * source.frames;
                sampleFrames_ = sampleLength_ = std::max(1, rate_ * 18 / 1000);
            } else if (source_ >= 2) {
                impact_ = source_ == 3;
                burstFrames_ = burstLength_ = std::max(1, rate_ * (impact_ ? 46 : 23) / 1000);
                noiseL_ = noiseR_ = lowBefore_ = highBefore_ = 0;
                low_ = .30f * std::sin(6.283185307f * 385.f / rate_);
                high_ = .18f * std::sin(6.283185307f * 1337.f / rate_);
            } else impulse_ = .83f;
        }
        const float ratio = angle < 0 ? 1.f : .56f + 1.76f * std::abs(angle - .5f);
        const float target = std::clamp(time_ * ratio, 2.f, static_cast<float>(Capacity - 2));
        delay_ += (target - delay_) * slew_;
        const int whole = static_cast<int>(delay_);
        const float fraction = delay_ - whole;
        const unsigned near = (write_ - whole) & Mask;
        const unsigned far = (near - 1) & Mask;
        const float input = impulse_;
        impulse_ = 0;
        float inputL = input, inputR = input;
        if (burstFrames_ > 0) {
            const float t = 1 - burstFrames_ / static_cast<float>(burstLength_);
            const float decay = 1 - t;
            const float rise = std::min(1.f, t * (impact_ ? 50 : 9));
            const float whiteL = noise(), whiteR = noise();
            noiseL_ += (whiteL - noiseL_) * burstSlew_;
            noiseR_ += (whiteR - noiseR_) * burstSlew_;
            if (impact_) {
                const float low = lowCoefficient_ * low_ - lowBefore_;
                const float high = highCoefficient_ * high_ - highBefore_;
                lowBefore_ = low_;
                highBefore_ = high_;
                low_ = low;
                high_ = high;
                const float envelope = .79f * rise * decay * decay;
                inputL += (low + high + .17f * (whiteL - noiseL_) * decay) * envelope;
                inputR += (low - .6f * high + .17f * (whiteR - noiseR_) * decay) * envelope;
            } else {
                const float envelope = .70f * rise * decay * decay;
                inputL += (whiteL - noiseL_) * envelope;
                inputR += (whiteR - noiseR_) * envelope;
            }
            --burstFrames_;
        }
        if (sampleFrames_ > 0 && ring == sampleRing_ && source.frames > 0) {
            const int frame = static_cast<int>(samplePosition_) % source.frames;
            const float t = 1 - sampleFrames_ / static_cast<float>(sampleLength_);
            const float envelope = 4 * t * (1 - t) / 32768.f;
            const int offset = frame * source.channels;
            inputL += source.pcm[offset] * envelope;
            inputR += source.pcm[offset + source.channels - 1] * envelope;
            samplePosition_ += static_cast<double>(source.rate) / rate_;
            if (samplePosition_ >= source.frames) samplePosition_ = std::fmod(samplePosition_, source.frames);
            --sampleFrames_;
        }
        left = render(historyL_, filterL_, near, far, whole, fraction, inputL) + cutL_ * fade_;
        right = render(historyR_, filterR_, near, far, whole, fraction, inputR) + cutR_ * fade_;
        fade_ = std::max(0.f, fade_ - 160.f / rate_);
        write_ = (write_ + 1) & Mask;
        valid_ = std::min(Capacity, valid_ + 1);
        meter_ += (std::max(std::abs(left), std::abs(right)) - meter_) * .012f;
    }

    int sampleRing() const noexcept { return sampleRing_; }
    int meter() const noexcept { return static_cast<int>(std::min(1.f, meter_) * 255); }
    float left = 0, right = 0;

private:
    static constexpr int Capacity = 1 << 17;
    static constexpr unsigned Mask = Capacity - 1;
    struct Filter { float damp = 0, last = 0, dc = 0; };

    static float pole(float hz, int rate) noexcept { return std::exp(-6.283185307f * hz / rate); }

    float render(std::array<float, Capacity>& history, Filter& filter, unsigned near, unsigned far,
                 int age, float fraction, float input) noexcept {
        const float a = age <= valid_ ? history[near] : 0;
        const float b = age + 1 <= valid_ ? history[far] : 0;
        const float delay = a + (b - a) * fraction;
        filter.damp = delay + (filter.damp - delay) * damping_;
        filter.dc = filter.damp - filter.last + dcPole_ * filter.dc;
        filter.last = filter.damp;
        const float signal = input * drive_ + filter.dc * regen_;
        const float bounded = signal / (1 + .85f * std::abs(signal));
        history[write_] = bounded;
        return bounded;
    }

    float noise() noexcept {
        random_ ^= random_ << 13;
        random_ ^= random_ >> 17;
        random_ ^= random_ << 5;
        return static_cast<float>(random_ >> 8) * (1.f / 8388608.f) - 1;
    }

    void cut() noexcept {
        valid_ = sampleFrames_ = burstFrames_ = 0;
        impulse_ = 0;
        filterL_ = filterR_ = {};
        cutL_ = left;
        cutR_ = right;
        fade_ = 1;
    }

    std::array<float, Capacity> historyL_, historyR_;
    Filter filterL_, filterR_;
    unsigned write_ = 0;
    int valid_ = 0, rate_ = 0, generation_ = 0;
    int sampleRing_ = 0, sampleFrames_ = 0, sampleLength_ = 0;
    double samplePosition_ = 0;
    float time_ = 0, delay_ = 0, regen_ = 0, drive_ = 1, damping_ = 0, dcPole_ = 0, slew_ = 0;
    float impulse_ = 0, cutL_ = 0, cutR_ = 0, fade_ = 0, meter_ = 0;
    unsigned random_ = 0x4f39a12du;
    int source_ = 0, burstFrames_ = 0, burstLength_ = 0;
    float lowCoefficient_ = 0, highCoefficient_ = 0, low_ = 0, high_ = 0, lowBefore_ = 0, highBefore_ = 0;
    float noiseL_ = 0, noiseR_ = 0, burstSlew_ = 0;
    bool impact_ = false;
};

}  // namespace nout::readers
