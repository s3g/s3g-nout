#pragma once

#include <cstdint>

namespace nout {

void scaleAndLimitScalar(float* samples, int32_t sampleCount, float gain) noexcept;
void scaleAndLimit(float* samples, int32_t sampleCount, float gain) noexcept;

// Runs on a non-real-time thread and compares the scalar reference with the
// selected SIMD kernel. A zero result means bit-identical output.
float neonParityError() noexcept;

}  // namespace nout

