#pragma once

#include "thru/thru_noise_voice.h"

namespace trkr {
constexpr int fullNoiseScale(int field) {
    using namespace s3g_thru_noise;
    if (field >= ratios || field == stretch || field == motion_rate || field == size) return 100;
    if (field == tune || field == bits || field == count || field == bandwidth || field == tilt ||
            field == motion || field == rate) return 10;
    return 1;
}

inline s3g_thru_noise::Config fullNoiseConfig(const int* words) {
    using namespace s3g_thru_noise;
    Config patch;
    for (int field = 0; field < fields; ++field)
        patch.v[field] = std::clamp(words[field] / float(fullNoiseScale(field)), low[field], high[field]);
    return patch;
}

inline void customizeNoiseGrid(int* words) {
    using namespace s3g_thru_noise;
    if (words[style] == 3) return;
    Config patch;
    patch.v[style] = words[style];
    for (int field = ratios; field < bands; ++field)
        words[field] = int(std::lround(resolved(patch, field) * fullNoiseScale(field)));
    words[style] = 3;
}

struct FullNoiseVoice {
    s3g_thru_noise::Model model;

    void start(const int* words, uint32_t seed, float hz, float rate) {
        model.reset(fullNoiseConfig(words), seed, rate, hz);
    }

    std::array<float, 2> tick(float hz, float rate) {
        auto signal = model.tick(hz, rate, true);
        for (auto& sample : signal) sample *= model.current.v[s3g_thru_noise::level] * .0075f;
        return signal;
    }
};
}
