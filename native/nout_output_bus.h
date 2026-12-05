#pragma once

#include <array>
#include <cstdint>
#include <vector>

#include "nout_engine.h"

namespace nout {

constexpr int32_t kOutputFrames = 256;
constexpr int32_t kOutputSamples = 2 * kOutputFrames;
using StereoBlock = std::array<float, kOutputSamples>;
using HeadSources = std::array<const float*, kNativeHeadCount>;

struct OutputSettings final {
    std::array<int32_t, kNativeHeadCount> delay{}, reverb{};
    int32_t delayTime = 320, feedback = 42, pingPong = 100, delayReturn = 65;
    bool delayField = false;
    int32_t delaySpread = 55, delayMotion = 25;
    int32_t algorithm = 0, decay = 18, predelay = 15, damping = 5200, reverbReturn = 60;
};

class OutputBus final {
public:
    // Allocation and buffer preparation happen on output open or sample-rate change.
    void prepare(int32_t rate, const OutputSettings& settings, float gain);
    void configure(const OutputSettings& settings) noexcept;
    void configureSends(const std::array<int32_t, kNativeHeadCount>& delay,
                        const std::array<int32_t, kNativeHeadCount>& reverb) noexcept {
        settings_.delay = delay;
        settings_.reverb = reverb;
    }
    void clearTails() noexcept;

    // The result indicates delay and reverb tails. Meters are normalized linear amplitudes.
    int32_t render(const HeadSources& heads, float targetGain, int16_t* pcm,
                   std::array<float, 4>& meters) noexcept;

private:
    struct StereoDelay final {
        void prepare(int32_t sampleRate, int32_t maxMilliseconds);
        void configure(int32_t milliseconds, float gain, float stereo) noexcept;
        void prime() noexcept;
        void quiet() noexcept;
        void tick(float inL, float inR) noexcept;
        int32_t at(int32_t gap) const noexcept;
        void mixField(float baseGap) noexcept;

        std::vector<float> buffer;
        int32_t rate = 0, frames = 0, write = 0;
        int32_t tap = 0, oldTap = 0, desired = 0, fade = 0, fadeFrames = 0;
        float fadeStep = 0, feedback = 0, cross = 0, targetFeedback = 0, targetCross = 0, smooth = 0;
        float field = 0, spread = 0, move = 0, fieldPhase = 0, fieldStep = 0;
        float targetField = 0, targetSpread = 0, targetMove = 0;
        float left = 0, right = 0;
    };

    struct Reverb final {
        struct Line final {
            void reset(int32_t frames) noexcept;
            void setFeedback(int32_t rate, int32_t decay) noexcept;
            float filter(float coefficient) noexcept;
            void write(float signal) noexcept;
            float diffuse(float signal, float gain) noexcept;

            std::vector<float> buffer;
            int32_t position = 0, length = 1;
            float low = 0, feedback = 0;
        };

        void prepare(int32_t sampleRate, int32_t choice);
        void configure(int32_t choice, int32_t secondsTenths, int32_t preMs, int32_t frequency) noexcept;
        void prime() noexcept;
        void quiet() noexcept;
        void reset(int32_t choice) noexcept;
        void setDecay() noexcept;
        void tick(float inL, float inR) noexcept;

        StereoDelay pre;
        std::array<Line, 4> tank, allpass;
        int32_t rate = 0, algorithm = 0, requested = 0, decay = 0, damping = 0;
        float damp = 0, dampTarget = 0, fade = 0, fadeStep = 0, dcL = 0, dcR = 0, dcStep = 0;
        float left = 0, right = 0;
    };

    void mixHeads(const HeadSources& heads) noexcept;

    OutputSettings settings_;
    StereoBlock dry_{}, delayInput_{}, reverbInput_{};
    std::array<float, kNativeHeadCount> delayGain_{}, reverbGain_{};
    StereoDelay delay_;
    Reverb reverb_;
    int32_t rate_ = 0, delayTail_ = 0, reverbTail_ = 0, delayMemory_ = 0, reverbMemory_ = 0;
    float slew_ = 0, delayReturn_ = 0, reverbReturn_ = 0, delayPeak_ = 0, reverbPeak_ = 0;
    float gain_ = 0, gainSlew_ = 0, limiterGain_ = 1, limiterRelease_ = 0;
    int32_t meterFrames_ = 0;
    double meterEnergy_ = 0;
    float meterPeak_ = 0, outputPeak_ = 0, outputRms_ = 0;
};

}  // namespace nout
