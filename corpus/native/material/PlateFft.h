#pragma once
#include <algorithm>
#include <array>
#include <cmath>
#include <complex>

namespace s3g_thru_synth {
constexpr float plateTau = 6.2831853071795864769f;
// Worker-only, streaming STFT: keep three analysis windows rather than an
// entire spectral file.
struct ResynthPlan {
  static constexpr int size = 2048, hop = 512, bins = size / 2 + 1;
  using Complex = std::complex<float>;
  using Block = std::array<Complex, size>;
  std::array<int, size> reverse{};
  std::array<Complex, size / 2> roots{};
  std::array<float, size> window{};
  ResynthPlan() {
    for (int i = 0; i < size; ++i) {
      int v = i, r = 0;
      for (int j = 0; j < 11; ++j) {
        r = (r << 1) | (v & 1);
        v >>= 1;
      }
      reverse[i] = r;
      window[i] = .5f - .5f * std::cos(plateTau * i / size);
    }
    for (int i = 0; i < size / 2; ++i)
      roots[i] = std::polar(1.f, -plateTau * i / size);
  }
  static const ResynthPlan &get() {
    static const ResynthPlan p;
    return p;
  }
  void fft(Block &a, bool inverse = false) const {
    for (int i = 0; i < size; ++i)
      if (reverse[i] > i)
        std::swap(a[i], a[reverse[i]]);
    for (int width = 2; width <= size; width *= 2)
      for (int base = 0; base < size; base += width)
        for (int i = 0; i < width / 2; ++i) {
          const auto w = inverse ? std::conj(roots[i * size / width])
                                 : roots[i * size / width];
          const auto x = a[base + i], y = a[base + i + width / 2] * w;
          a[base + i] = x + y;
          a[base + i + width / 2] = x - y;
        }
    if (inverse)
      for (auto &v : a)
        v /= size;
  }
};
} // namespace s3g_thru_synth
