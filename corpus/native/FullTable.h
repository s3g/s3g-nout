#pragma once

#include "thru/thru_table_voice.h"

namespace trkr {
constexpr int fullTableScale(int field) {
    using namespace s3g_thru_table;
    switch (field) {
        case ratio: return 10000;
        case drift: return 100;
        case tune: case pulse: case detune: case points: case evolution: case wt_detune:
        case bend: case pitch_decay: case scan_decay: case noise_decay: return 10;
        default: return 1;
    }
}

inline s3g_thru_table::Config fullTableConfig(const int* words) {
    using namespace s3g_thru_table;
    Config patch;
    for (int field = 0; field < fields; ++field)
        set(patch, field, words[field] / float(fullTableScale(field)));
    return patch;
}

inline void applyTableDrumStart(int* words, int recipe) {
    using namespace s3g_thru_table;
    Config preset;
    start(preset, recipe);
    constexpr int changed[] {type, art, model, decay, noise, bank_a, pos_a, bank_b, pos_b, blend, ratio, fm, bend,
                            pitch_decay, scan, scan_decay, wt_sub, impact, noise_decay, color, tone, compression};
    for (int field : changed)
        words[field] = int(std::lround(preset.v[field] * fullTableScale(field)));
}

struct FullTableVoice {
    s3g_thru_table::Instrument instrument;
    std::array<s3g_thru_table::Config, 4> patches;

    void start(const int* words, uint32_t seed) {
        patches[0] = fullTableConfig(words);
        instrument.prepare();
        instrument.identity = seed;
        instrument.setPatchRange(0, 0);
        // The patch is latched for this note, so skip per-sample target checks.
        instrument.beginBlock(patches);
    }

    std::array<float, 2> tick(float frequency, float rate) {
        return instrument.tick(patches, 0.f, frequency, rate);
    }
};
}
