// FFT adapted from s3g Thru’s offline stereo convolution.
#pragma once
#include <complex>
namespace s3g_thru_synth {
using ConvolutionComplex = std::complex<float>;
template <class Cancel, class Progress>
bool convolutionFft(std::vector<ConvolutionComplex> &a, bool inverse,
                    Cancel cancel, Progress progress) {
  const auto n = a.size();
  for (std::size_t i = 1, j = 0; i < n; ++i) {
    std::size_t bit = n >> 1;
    for (; j & bit; bit >>= 1)
      j ^= bit;
    j ^= bit;
    if (i < j)
      std::swap(a[i], a[j]);
    if ((i & 4095u) == 0 && cancel())
      return false;
  }
  for (std::size_t width = 2; width <= n; width *= 2) {
    const auto step =
        std::polar(1.0, (inverse ? 1 : -1) * 6.283185307179586 / double(width));
    for (std::size_t base = 0; base < n; base += width) {
      std::complex<double> w = 1;
      for (std::size_t j = 0; j < width / 2; ++j) {
        if (((base + j) & 4095u) == 0 && cancel())
          return false;
        const auto x = a[base + j],
                   y = a[base + j + width / 2] *
                       ConvolutionComplex(float(w.real()), float(w.imag()));
        a[base + j] = x + y;
        a[base + j + width / 2] = x - y;
        w *= step;
      }
    }
    progress();
  }
  if (inverse)
    for (auto &v : a)
      v /= float(n);
  return !cancel();
}
// Overlap-add bounds FFT scratch by impulse length, even on a long source.
template<class Cancel>
bool convolvePlate(const SourceAudio& source, const SourceAudio& impulse,
                   SourceAudio& out, bool tail, Cancel cancel) {
  const auto m = impulse.left.size();
  const auto length = source.left.size();
  const auto total = tail ? length + m - 1 : length;
  std::size_t n = 512;
  while (n < 2 * m) n *= 2;
  const auto block = n - m + 1;
  double power[2]{};
  for (std::size_t i = 0; i < m; ++i) {
    power[0] += double(impulse.left[i]) * impulse.left[i];
    power[1] += double(impulse.right[i]) * impulse.right[i];
  }
  const float gain = 1.f / std::sqrt(std::max({1., power[0], power[1]}));
  const auto tick = [] {};
  std::vector<ConvolutionComplex> kernel(n), data(n);
  for (int channel = 0; channel < 2; ++channel) {
    const auto& ir = channel ? impulse.right : impulse.left;
    const auto& src = channel ? source.right : source.left;
    auto& dst = channel ? out.right : out.left;
    dst.assign(total, 0);
    std::fill(kernel.begin(), kernel.end(), ConvolutionComplex{});
    for (std::size_t i = 0; i < m; ++i) kernel[i] = ir[i] * gain;
    if (!convolutionFft(kernel, false, cancel, tick)) return false;
    for (std::size_t pos = 0; pos < length; pos += block) {
      const auto take = std::min(block, length - pos);
      std::fill(data.begin(), data.end(), ConvolutionComplex{});
      std::copy_n(src.data() + pos, take, data.begin());
      if (!convolutionFft(data, false, cancel, tick)) return false;
      for (std::size_t i = 0; i < n; ++i) data[i] *= kernel[i];
      if (!convolutionFft(data, true, cancel, tick)) return false;
      for (std::size_t i = 0; i < std::min(total-pos,take+m-1); ++i) dst[pos+i] += data[i].real();
    }
  }
  return true;
}
} // namespace s3g_thru_synth
