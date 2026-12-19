// Offline analysis of retained stereo PCM. Times are relative to one playable plate.
struct PlateProbe {
    int center;
    float energy, rise, change, motion;
};

std::vector<PlateProbe> probePlate(JNIEnv *env, jshortArray pcm, int start, int length) {
    const auto &plan = Plan::get();
    constexpr int window = Plan::size;
    constexpr int edges[]{1, 2, 3, 5, 8, 13, 20, 32, 50, 78, 118, 176, Plan::bins};
    constexpr int bands = 12;
    std::array<float, bands> previous{};
    std::array<jshort, 2 * window> samples{};
    std::array<Plan::Complex, window> bins{};
    std::vector<PlateProbe> probes;
    probes.reserve(1 + length / (window / 2));
    for (int at = 0; at < length; at += window / 2) {
        int n = std::min(window, length - at);
        env->GetShortArrayRegion(pcm, 2 * (start + at), 2 * n, samples.data());
        for (int j = 0; j < window; ++j) {
            float w = j < n ? plan.window[j] / 32768.f : 0;
            bins[j] = {w * samples[2 * j], w * samples[2 * j + 1]};
        }
        // Packing L and R as real and imaginary preserves energy even for opposite-polarity stereo.
        plan.fft(bins);
        float energy = 0, rise = 0, change = 0;
        for (int b = 0; b < bands; ++b) {
            float power = 0;
            for (int k = edges[b]; k < edges[b + 1]; ++k) {
                const auto a = bins[k], z = bins[window - k];
                power += a.real * a.real + a.imag * a.imag + z.real * z.real + z.imag * z.imag;
            }
            energy += power;
            float level = std::log1p(std::sqrt(power / (edges[b + 1] - edges[b])) * 8.f);
            float delta = level - previous[b];
            rise += std::max(0.f, delta);
            change += std::abs(delta);
            previous[b] = level;
        }
        probes.push_back({at + n / 2, energy, rise, change, 0});
    }
    // Average nearby band-level changes so Body favors sustained energy over post-attack silence.
    for (int i = 0; i < int(probes.size()); ++i) {
        int lo = std::max(0, i - 3), hi = std::min(int(probes.size()), i + 4);
        for (int j = lo; j < hi; ++j)
            probes[i].motion += probes[j].change;
        probes[i].motion /= hi - lo;
    }
    return probes;
}

constexpr int markersPerKind = 4;
void findOrigins(const std::vector<PlateProbe> &probes, int length, jint *marks) {
    float peak = 0;
    for (const auto &p : probes)
        peak = std::max(peak, p.energy);
    for (int kind = 0; kind < 2; ++kind) {
        int used = 0;
        int separation = std::clamp(length / 12, 256, 4800);
        for (; used < markersPerKind; ++used) {
            float best = -1;
            int position = -1;
            for (const auto &p : probes) {
                if (p.energy < std::max(1e-9f, peak * .0001f))
                    continue;
                int at = kind ? p.center : std::max(0, p.center - int(Plan::size) / 2);
                bool near = false;
                for (int k = 0; k < used; ++k)
                    near |= std::abs(marks[k] - at) < separation;
                if (near)
                    continue;
                float score = kind ? std::sqrt(p.energy / peak) / (1.f + p.motion * p.motion) : p.rise;
                if (!kind && score <= .01f)
                    continue;
                if (score > best) {
                    best = score;
                    position = at;
                }
            }
            if (position < 0)
                break;
            marks[used] = std::min(length - 1, position);
        }
        std::sort(marks, marks + used);
        std::fill(marks + used, marks + markersPerKind, -1);
        marks += markersPerKind;
    }
}
