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

std::array<int, frameCount> frameCenters(const std::vector<PlateProbe> &probes, int length) {
    std::array<int, frameCount> centers{};
    int last = length - 1;
    if (length < frameCount * 2) {
        for (int i = 0; i < frameCount; ++i)
            centers[i] = i * last / (frameCount - 1);
        return centers;
    }
    constexpr int uniform = frameCount / 2;
    int used = uniform;
    for (int i = 0; i < used; ++i)
        centers[i] = int(std::int64_t(i) * last / (uniform - 1));
    for (; used < frameCount; ++used) {
        std::sort(centers.begin(), centers.begin() + used);
        float best = 0;
        int pick = -1;
        for (const auto &p : probes) {
            auto hi = std::lower_bound(centers.begin(), centers.begin() + used, p.center);
            if (hi == centers.begin() || hi == centers.begin() + used)
                continue;
            int gap = std::min(*hi - p.center, p.center - *(hi - 1));
            if (gap < std::min(128, std::max(1, last / (frameCount * 3))))
                continue;
            float score = p.change * std::min(1.f, gap / float(Plan::size));
            if (score > best) {
                best = score;
                pick = p.center;
            }
        }
        if (pick < 0) {
            int widest = 0;
            for (int i = 1; i < used; ++i)
                if (centers[i] - centers[i - 1] > widest) {
                    widest = centers[i] - centers[i - 1];
                    pick = centers[i - 1] + widest / 2;
                }
        }
        centers[used] = pick;
    }
    std::sort(centers.begin(), centers.end());
    return centers;
}

// A fixed phase reference for all five waves makes intermediate positions interpolate coherently.
void makeFreeze(const Frame &frame, jshort *destination) {
    std::array<Plan::Complex, Plan::size> l{}, r{};
    std::uint32_t seed = 1640531527u;
    for (int k = 1; k < int(Plan::size / 2); ++k) {
        seed = seed * 1664525u + 1013904223u;
        float phase = (seed >> 8) * (Plan::tau / 16777216.f);
        float right = phase + frame[k].delta * (Plan::tau / 65534.f);
        l[k] = {frame[k].left * std::cos(phase), frame[k].left * std::sin(phase)};
        r[k] = {frame[k].right * std::cos(right), frame[k].right * std::sin(right)};
        l[Plan::size - k] = {l[k].real, -l[k].imag};
        r[Plan::size - k] = {r[k].real, -r[k].imag};
    }
    Plan::get().fft(l, true);
    Plan::get().fft(r, true);
    const float gain = freezeGain(l, r);
    for (int i = 0; i < int(Plan::size); ++i) {
        destination[2 * i] = std::lround(32767 * std::clamp(gain * l[i].real, -1.f, 1.f));
        destination[2 * i + 1] = std::lround(32767 * std::clamp(gain * r[i].real, -1.f, 1.f));
    }
}
