#include "nout_dsp.h"

#include <algorithm>
#include <array>
#include <cmath>

#if defined(__aarch64__) || defined(__ARM_NEON)
#include <arm_neon.h>
#endif

namespace nout {
namespace {

constexpr float kLimit = 0.891250938f;  // -1 dBFS

inline float limit(float sample) noexcept {
    return std::max(-kLimit, std::min(kLimit, sample));
}

}  // namespace

void scaleAndLimitScalar(float* samples, int32_t sampleCount, float gain) noexcept {
    for (int32_t i = 0; i < sampleCount; ++i) samples[i] = limit(samples[i] * gain);
}

void scaleAndLimit(float* samples, int32_t sampleCount, float gain) noexcept {
    int32_t i = 0;
#if defined(__aarch64__) || defined(__ARM_NEON)
    const float32x4_t gains = vdupq_n_f32(gain);
    const float32x4_t lows = vdupq_n_f32(-kLimit);
    const float32x4_t highs = vdupq_n_f32(kLimit);
    for (; i + 4 <= sampleCount; i += 4) {
        float32x4_t values = vmulq_f32(vld1q_f32(samples + i), gains);
        values = vmaxq_f32(lows, vminq_f32(highs, values));
        vst1q_f32(samples + i, values);
    }
#endif
    for (; i < sampleCount; ++i) samples[i] = limit(samples[i] * gain);
}

float neonParityError() noexcept {
    std::array<float, 37> scalar{};
    std::array<float, 37> selected{};
    for (std::size_t i = 0; i < scalar.size(); ++i) {
        const float value = static_cast<float>(static_cast<int>(i) - 18) * 0.0875f;
        scalar[i] = selected[i] = value;
    }
    scaleAndLimitScalar(scalar.data(), static_cast<int32_t>(scalar.size()), 1.31f);
    scaleAndLimit(selected.data(), static_cast<int32_t>(selected.size()), 1.31f);
    float error = 0.0f;
    for (std::size_t i = 0; i < scalar.size(); ++i) {
        error = std::max(error, std::abs(scalar[i] - selected[i]));
    }
    return error;
}

}  // namespace nout

