#pragma once

#include "thru/thru_lowform_voice.h"

namespace trkr {

struct LowformVoice {
    s3g_thru_lowform::Model model;
    std::array<s3g_thru_table::Decimator, 2> output;

    void start(const int* patch, uint32_t seed, float note, int rate) {
        using namespace s3g_thru_lowform;
        Config config;
        for (int i = 0; i < fields; ++i) {
            const float scale = i == tune || i == filter_env || i == punch ? .1f : 1.f;
            set(config, i, patch[i] * scale);
        }
        model.reset(config, seed, rate, note);
    }

    std::array<float, 2> tick(float note, int rate) {
        using namespace s3g_thru_lowform;
        const auto oversampled = model.tick(note, rate, true);
        std::array<float, 2> result {};
        const float gain = model.current.v[level] * .0065f * model.readGain;
        const float wide = model.current.v[width] * .01f;
        for (const auto& pair : oversampled) {
            const float mid = .5f * (pair[0] + pair[1]);
            for (int ch = 0; ch < 2; ++ch)
                result[ch] = output[ch].tick((mid + (pair[ch] - mid) * wide) * gain);
        }
        return result;
    }
};

}
