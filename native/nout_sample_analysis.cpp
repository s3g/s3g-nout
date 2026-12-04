#include "nout_engine.h"

#include <algorithm>
#include <cmath>

namespace nout {

int WaveMap::find(double frame) const noexcept {
    if (peak.empty()) return 0;
    const auto after = std::upper_bound(crossing.begin(), crossing.end(), frame);
    const int index = static_cast<int>(after - crossing.begin()) - 1;
    return std::clamp(index, 0, static_cast<int>(peak.size()) - 1);
}

namespace {

float at(const std::vector<float>& values, double position) noexcept {
    const auto first = static_cast<std::size_t>(position);
    if (first + 1 >= values.size()) return values.back();
    return values[first] + (values[first + 1] - values[first]) * static_cast<float>(position - first);
}

}  // namespace

float FormantBank::periodAt(double position) const noexcept { return at(periods, position * hopScale); }
float FormantBank::confidenceAt(double position) const noexcept { return at(confidence, position * hopScale); }

double FormantBank::markAt(double position, float period) const noexcept {
    if (marks.empty()) return position;
    const auto right = std::lower_bound(marks.begin(), marks.end(), static_cast<float>(position));
    if (right != marks.end() && *right == static_cast<float>(position)) return *right;
    const auto left = right == marks.begin() ? right : right - 1;
    double best = right == marks.end() ? marks.back() : *right;
    if (std::abs(*left - position) < std::abs(best - position)) best = *left;
    return std::abs(best - position) <= period * 1.5 ? best : position;
}

}  // namespace nout
