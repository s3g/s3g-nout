#pragma once

#include "thru/thru_fm_voice.h"

namespace trkr {
using FullFmWords = std::array<int, s3g_thru_fm::fields>;

inline s3g_thru_fm::Config fullFmConfig(const int* words) {
    using namespace s3g_thru_fm;
    Config patch;
    for (int field = 0; field < fields; ++field) {
        float divisor = 1.f;
        switch (field) {
            case ratio1: case ratio2: divisor = 10000.f; break;
            case index1: case index2: divisor = 100.f; break;
            case tune: case detune: case bend: divisor = 10.f; break;
        }
        set(patch, field, words[field] / divisor);
    }
    return patch;
}

struct FullFmVoice {
    s3g_thru_fm::Instrument instrument;
    std::array<s3g_thru_fm::Config, 4> patches;

    void start(const int* words, uint32_t seed) {
        patches[0] = fullFmConfig(words);
        instrument.identity = seed;
        instrument.setPatchRange(0, 0);
    }

    std::array<float, 2> tick(float frequency, float rate) {
        return instrument.tick(patches, 0.f, frequency, rate);
    }
};
}
