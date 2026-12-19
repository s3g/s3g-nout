// Immutable, bounded analysis per plate. Positions are in original sample time.
// Included in NoutSpectral.cpp after the existing transient probes.
namespace field_spectrum {
using FFT = s3g_thru_synth::ResynthPlan;
constexpr int bands = 10, peaks = 16, maxFrames = 80;
constexpr std::array<float, bands> centersHz{65, 130, 260, 520, 1040, 2080, 4000, 7200, 11500, 17500};
int bandAt(float hz) {
    constexpr float edges[]{92, 184, 368, 736, 1470, 2884, 5367, 9099, 14186};
    return int(std::upper_bound(std::begin(edges), std::end(edges), hz) - std::begin(edges));
}
struct Peak {
    float hz = 0, left = 0, right = 0, delta = 0;
};
struct Profile {
    std::array<Peak, peaks> tone{};
    std::array<float, bands> envelope{};
    float time = 0;
};
struct Plate {
    std::array<Profile, maxFrames> frames{};
    int count = 0, start = 0, length = 0;
};

void describe(JNIEnv *env, jshortArray pcm, int start, int length, int center, Profile &f,
              const Profile *prior) {
    const auto &fft = FFT::get();
    FFT::Block l{}, r{};
    std::array<jshort, FFT::size * 2> input{};
    int lo = std::max(0, center - FFT::size / 2), hi = std::min(length, center + FFT::size / 2);
    env->GetShortArrayRegion(pcm, 2 * (start + lo), 2 * (hi - lo),
                             input.data() + 2 * (lo - center + FFT::size / 2));
    for (int i = 0; i < FFT::size; i++) {
        float w = fft.window[i] / 32768.f;
        l[i] = w * input[2 * i];
        r[i] = w * input[2 * i + 1];
    }
    fft.fft(l);
    fft.fft(r);
    std::array<float, FFT::bins> power{}, prefix{};
    for (int k = 1; k < FFT::bins; k++) {
        power[k] = std::norm(l[k]) + std::norm(r[k]);
        prefix[k] = prefix[k - 1] + power[k];
    }
    struct Candidate {
        int bin;
        float strength;
    };
    std::array<Candidate, peaks> best{};
    for (int k = 1; k < FFT::bins - 2; k++) {
        float p = power[k];
        if (p < 1e-7f || p <= power[k - 1] || p < power[k + 1])
            continue;
        // Estimate local noise outside the Hann main lobe. Broadband peaks must stand
        // well above the floor to be admitted to the tonal reconstruction.
        int left = std::max(0, k - 9), right = std::min(FFT::bins - 1, k + 9);
        float floor = (prefix[right] - prefix[left] - (prefix[k + 2] - prefix[std::max(0, k - 3)])) /
                      std::max(1, right - left - 5);
        float confidence = std::clamp((p / (std::max(0.f, floor) + 1e-7f) - 5.f) / 12.f, 0.f, 1.f);
        float strength = p * confidence;
        if (strength <= best.back().strength)
            continue;
        int at = peaks - 1;
        while (at > 0 && strength > best[at - 1].strength) {
            best[at] = best[at - 1];
            at--;
        }
        best[at] = {k, strength};
    }
    int distance = std::min(512, std::max(0, length - FFT::size));
    int shift = center >= FFT::size / 2 + distance ? -distance : distance;
    std::array<jshort, 2 * FFT::size> shifted{};
    bool haveBassPhase =
        shift != 0 && center + shift >= FFT::size / 2 && center + shift + FFT::size / 2 <= length;
    std::array<Peak, peaks> found{};
    int n = 0;
    for (auto candidate : best) {
        int k = candidate.bin;
        if (!k)
            break;
        float a = std::log(power[k - 1] + 1e-15f), b = std::log(power[k] + 1e-15f),
              c = std::log(power[k + 1] + 1e-15f);
        float offset = std::clamp(.5f * (a - c) / std::min(-1e-6f, a + c - 2 * b), -.5f, .5f);
        if (k == 1 && haveBassPhase) {
            env->GetShortArrayRegion(pcm, 2 * (start + center + shift - FFT::size / 2), 2 * FFT::size,
                                     shifted.data());
            int ch = std::norm(l[k]) >= std::norm(r[k]) ? 0 : 1;
            FFT::Complex previous{};
            for (int j = 0; j < FFT::size; j++) {
                auto root = fft.roots[j % (FFT::size / 2)];
                if (j >= FFT::size / 2)
                    root = -root;
                previous += root * (shifted[2 * j + ch] * fft.window[j] / 32768.f);
            }
            auto current = ch == 0 ? l[k] : r[k];
            float advance = std::arg(previous * std::conj(current)) / Plan::tau;
            offset =
                std::clamp(Plan::wrap(advance - float(shift) / FFT::size) * FFT::size / shift, -.48f, .5f);
        }
        float certainty = candidate.strength / power[k];
        float correction = 4.f / FFT::size * std::exp(.125f * (c - a) * offset) * std::sqrt(certainty);
        auto lr = r[k] * std::conj(l[k]);
        found[n++] = {(k + offset) * sourceRate / FFT::size, correction * std::abs(l[k]),
                      correction * std::abs(r[k]), std::arg(lr) / Plan::tau};
    }
    // Match neighboring snapshots in frequency order of importance before admitting new tracks.
    std::array<bool, peaks> assigned{}, placed{};
    if (prior)
        for (int i = 0; i < n; i++) {
            int target = -1;
            float distance = 1.13f;
            for (int j = 0; j < peaks; j++)
                if (!assigned[j] && prior->tone[j].hz > 0) {
                    float ratio = found[i].hz / prior->tone[j].hz;
                    float d = std::max(ratio, 1 / ratio);
                    if (d < distance) {
                        distance = d;
                        target = j;
                    }
                }
            if (target >= 0) {
                f.tone[target] = found[i];
                assigned[target] = placed[i] = true;
            }
        }
    int j = 0;
    for (int i = 0; i < n; i++)
        if (!placed[i]) {
            while (assigned[j])
                j++;
            f.tone[j] = found[i];
            assigned[j] = true;
        }
    constexpr float scale = 2.f / (.375f * FFT::size * FFT::size);
    for (int k = 1; k < FFT::bins - 1; k++)
        f.envelope[bandAt(k * float(sourceRate) / FFT::size)] += scale * .5f * power[k];
    for (float &value : f.envelope)
        value = std::sqrt(value);
}
void prepare(Plate &p, JNIEnv *env, jshortArray pcm, int start, int length,
             const std::vector<PlateProbe> &probes) {
    p.start = start;
    p.length = length;
    std::vector<float> weight(probes.size());
    float total = 0;
    for (size_t i = 0; i < probes.size(); i++)
        weight[i] = total += 1.f + std::min(5.f, probes[i].change * .65f);
    p.count = std::clamp(2 + int(total / 8), 2, maxFrames);
    for (int i = 0; i < p.count; i++) {
        float unit = float(i) / (p.count - 1);
        float q = unit * total;
        int j = std::min(int(probes.size()) - 1,
                         int(std::lower_bound(weight.begin(), weight.end(), q) - weight.begin()));
        float before = j ? weight[j - 1] : 0;
        float sample = 256 * (j + (q - before) / (weight[j] - before));
        int at = std::clamp(int(.25f * unit * (length - 1) + .75f * sample), 0, length - 1);
        if (i == p.count - 1)
            at = length - 1;
        auto &f = p.frames[i];
        f.time = float(at) / (length - 1);
        // Avoid silent/padded endpoint bodies when freezing the first or last frame.
        int margin = std::min(FFT::size / 2, length / 2);
        describe(env, pcm, start, length, std::clamp(at, margin, length - margin), f,
                 i ? &p.frames[i - 1] : nullptr);
    }
}
struct Read {
    const Profile &a, &b;
    float t;
    Peak tone(int i) const {
        Peak x = a.tone[i], y = b.tone[i];
        if (x.hz == 0) {
            x.hz = y.hz;
            x.delta = y.delta;
        }
        if (y.hz == 0) {
            y.hz = x.hz;
            y.delta = x.delta;
        }
        if (y.hz > x.hz * 1.14f || x.hz > y.hz * 1.14f) {
            Peak keep = t < .5f ? x : y;
            keep.left *= std::abs(1 - 2 * t);
            keep.right *= std::abs(1 - 2 * t);
            return keep;
        }
        return {lerp(x.hz, y.hz, t), lerp(x.left, y.left, t), lerp(x.right, y.right, t),
                x.delta + Plan::wrap(y.delta - x.delta) * t};
    }
    float envelope(int i) const { return lerp(a.envelope[i], b.envelope[i], t); }
};
Read read(const Plate &p, float position) {
    int count = std::max(1, p.count);
    auto it = std::upper_bound(p.frames.begin(), p.frames.begin() + count, position,
                               [](float t, const Profile &f) { return t < f.time; });
    int b = std::min(count - 1, int(it - p.frames.begin())), a = std::max(0, b - 1);
    const auto &x = p.frames[a];
    const auto &y = p.frames[b];
    return {x, y, std::clamp((position - x.time) / std::max(1e-8f, y.time - x.time), 0.f, 1.f)};
}

// Reconstruct the part of the *recording* not represented by the tracked oscillators.
// Packed complex stereo shares one mask, preserving polarity, spectral gaps and modulation.
void extractTexture(const Plate &plate, JNIEnv *env, jshortArray pcm, jshort *out) {
    constexpr int n = FFT::size, hop = n / 2;
    const auto &fft = FFT::get();
    std::array<std::array<float, 2>, hop> tail{};
    std::array<jshort, 2 * n> input{};
    FFT::Block bins{};
    std::array<float, n / 2 + 1> keep{};
    std::array<float, n> synthesis{};
    for (int i = 0; i < n; i++) {
        float w = fft.window[i], v = fft.window[(i + hop) % n];
        synthesis[i] = w / (w * w + v * v);
    }
    for (int center = 0; center < plate.length + hop; center += hop) {
        int start = center - hop, lo = std::max(0, start), hi = std::min(plate.length, center + hop);
        env->GetShortArrayRegion(pcm, 2 * (plate.start + lo), 2 * (hi - lo), input.data() + 2 * (lo - start));
        for (int i = 0; i < n; i++) {
            if (start + i < lo || start + i >= hi)
                bins[i] = {};
            else
                bins[i] = {input[2 * i] * fft.window[i], input[2 * i + 1] * fft.window[i]};
        }
        fft.fft(bins);
        keep.fill(1);
        Read frame = read(plate, std::clamp(float(center) / std::max(1, plate.length - 1), 0.f, 1.f));
        for (int i = 0; i < peaks; i++) {
            Peak peak = frame.tone(i);
            if (peak.hz <= 0 || peak.left + peak.right < .00002f)
                continue;
            float bin = peak.hz * n / sourceRate;
            int nearest = std::clamp(int(std::round(bin)), 1, n / 2 - 1);
            // Scale by the measured peak here. A disappearing partial must not hollow out a new texture.
            float measured = std::sqrt(std::norm(bins[nearest]) + std::norm(bins[n - nearest]));
            float predicted = .3535534f * n * 32768.f * std::hypot(peak.left, peak.right);
            float strength = std::min(1.f, predicted / std::max(1.f, measured));
            for (int k = std::max(0, nearest - 3); k <= std::min(n / 2, nearest + 3); k++) {
                float mask = std::clamp(3.f - std::abs(k - bin), 0.f, 1.f) * strength;
                keep[k] = std::min(keep[k], 1 - mask);
            }
        }
        for (int k = 0; k < n; k++)
            bins[k] *= keep[std::min(k, n - k)];
        fft.fft(bins, true);
        for (int i = 0; i < hop; i++) {
            int pos = start + i;
            if (pos >= 0 && pos < plate.length) {
                auto x = bins[i] * synthesis[i];
                for (int ch = 0; ch < 2; ch++) {
                    float value = tail[i][ch] + (ch == 0 ? x.real() : x.imag());
                    out[2 * (plate.start + pos) + ch] =
                        static_cast<jshort>(std::clamp(std::lround(value), -32768L, 32767L));
                }
            }
            auto next = bins[i + hop] * synthesis[i + hop];
            tail[i] = {next.real(), next.imag()};
        }
    }
}
} // namespace field_spectrum
