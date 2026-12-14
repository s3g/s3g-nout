#pragma once

#include "thru/thru_reson_voice.h"

namespace trkr {
inline s3g_thru_reson::Config fullResonConfig(const int* words) {
    using namespace s3g_thru_reson;
    Config patch;
    for (int field = 0; field < fields; ++field) {
        float divisor = 1.f;
        switch (field) {
            case stretch: divisor = 100.f; break;
            case tune: case bend: case hit_decay: case detune: case output: divisor = 10.f; break;
        }
        set(patch, field, words[field] / divisor);
    }
    return patch;
}

struct FullResonVoice {
    s3g_thru_reson::Instrument instrument;
    std::array<s3g_thru_reson::Config, 4> patches;
    float density = 0;

    void start(const int* words, uint32_t seed) {
        patches[0] = fullResonConfig(words);
        density = float(std::clamp(words[s3g_thru_reson::fields], 0, 100));
        instrument.identity = seed;
        instrument.setPatchRange(0, 0);
    }

    std::array<float, 2> tick(float frequency, float rate) {
        return instrument.tick(patches, 0.f, frequency, rate);
    }
};
}
