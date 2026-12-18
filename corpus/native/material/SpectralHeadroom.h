#pragma once

#include <algorithm>
#include <cmath>

// One scale for the whole stereo wavetable keeps its phase and waveform intact at wraparound.
template<class Bins>
float freezeGain(const Bins& left, const Bins& right) {
    float peak = 0;
    for (std::size_t i = 0; i < left.size(); ++i)
        peak = std::max({peak, std::abs(left[i].real), std::abs(right[i].real)});
    return peak > .94f / 1.45f ? .94f / peak : 1.45f;
}
