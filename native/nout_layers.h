#pragma once

#include <array>
#include <memory>

#include "nout_output_bus.h"

namespace nout {

constexpr int kLayerCorners = 9, kLayerPlaneCorners = 4;

// Values are stored by name in projects. These ordinals are only used across JNI.
enum class LayerEffect { DRY, STUTTER, SPOOL, RERUN, FILTER, ROTARY, PITCH, BLUR };

struct LayerCorner {
    LayerEffect effect = LayerEffect::DRY;
    std::array<int, 4> values{};

    bool operator==(const LayerCorner& other) const {
        return effect == other.effect && values == other.values;
    }
};

struct LayerPlan {
    std::array<LayerCorner, kLayerCorners> corners{};
    struct Mix {
        std::array<std::array<float, kOutputFrames>, kLayerCorners> weights{};
        std::array<float, kOutputFrames> dry{};
    };
    std::array<Mix, kNativeHeadCount> mixes{};
    std::array<float, kNativeHeadCount> amount{}, target{};
    float smoothing = 0;
    uint64_t sounding = 0;
    unsigned replaced = 0;
};

class LayerDsp {
public:
    LayerDsp();
    ~LayerDsp();

    void prepare(int rate);
    void begin(const LayerPlan* plan);
    float process(int index, float* samples, bool audible, const LayerPlan& plan);

private:
    struct State;
    std::unique_ptr<State> state_;
};

}  // namespace nout
