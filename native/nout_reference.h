#pragma once

#include <array>
#include <cstdint>
#include <vector>

namespace nout {

struct ReferenceSample final {
    std::vector<int16_t> pcm;
    int32_t rate = 0;
    int32_t channels = 0;
    int32_t frames = 0;
};

// First migration fixture: the unwarped Loop path used by both engines. This
// is intentionally independent of Oboe so Java/C++ output can be compared
// before the native engine is allowed to own the device stream.
void renderLoopFixture(const std::array<ReferenceSample, 4>& samples,
                       int32_t frames, int16_t* output) noexcept;
void renderGrainFixture(const std::array<ReferenceSample, 4>& samples,
                        int32_t frames, int16_t* output) noexcept;

}  // namespace nout

