// Stereo additive trails from the strongest local peaks of each analysed plate.
// Included after Frames/select so both spectral renderers sample the same analysis.
struct PartialTrails {
    struct Track {
        float hz = 0, phase = 0, delta = 0, l = 0, r = 0, dh = 0, dl = 0, dr = 0, dd = 0;
    };
    std::array<Track, 16> tracks{};
    int remaining = 0;
    static constexpr int hop = 128;

    void follow(const Bank::ReadFrame& frame, float pitchRatio, int count, float matchRatio, float glideMs,
                float decayMs, int rate) {
        using Feature = s3g_daisy::ThruSpectralFeature;
        std::array<Feature, 16> peaks{};
        std::array<float, 16> power{};
        auto prev = frame.sample(0), curr = frame.sample(1);
        for (std::size_t i = 1; i + 1 < Plan::bins; i++) {
            auto next = frame.sample(i + 1);
            float mass = curr.left + curr.right;
            if (mass > 1e-5f && mass >= prev.left + prev.right && mass > next.left + next.right &&
                curr.hz * pitchRatio > 12 && curr.hz * pitchRatio < rate * .48f && mass > power[count - 1]) {
                int j = count - 1;
                while (j > 0 && mass > power[j - 1]) {
                    power[j] = power[j - 1];
                    peaks[j] = peaks[j - 1];
                    j--;
                }
                power[j] = mass;
                peaks[j] = curr;
            }
            prev = curr;
            curr = next;
        }
        std::array<bool, 16> used{};
        float alpha = -std::expm1(-1000.f * hop / (rate * std::max(3.f, glideMs)));
        float loss = -std::expm1(-1000.f * hop / (rate * std::max(20.f, decayMs)));
        for (int i = 0; i < count && power[i] > 0; i++) {
            auto p = peaks[i];
            float hz = p.hz * pitchRatio, nearest = matchRatio;
            int slot = -1, freeSlot = -1;
            float quiet = 1e30f;
            for (int k = 0; k < count; k++) {
                if (used[k]) continue;
                auto& t = tracks[k];
                if (t.l + t.r < quiet) {
                    quiet = t.l + t.r;
                    freeSlot = k;
                }
                if (t.hz <= 0) continue;
                float ratio = std::max(hz / t.hz, t.hz / hz);
                if (ratio <= nearest) {
                    slot = k;
                    nearest = ratio;
                }
            }
            if (slot < 0) {
                // A departed partial keeps ringing until its replacement has enough energy.
                if (freeSlot < 0 || quiet > power[i] * 4 / Plan::size) continue;
                slot = freeSlot;
            }
            used[slot] = true;
            auto& t = tracks[slot];
            if (t.l + t.r < 1e-5f) {
                t.phase = p.phase;
                t.hz = hz;
                t.delta = p.delta;
            }
            t.dh = alpha * (hz - t.hz) / hop;
            t.dd = alpha * Plan::wrap(p.delta - t.delta) / hop;
            float l = p.left * 4 / Plan::size, r = p.right * 4 / Plan::size;
            t.dl = (l > t.l ? alpha : loss) * (l - t.l) / hop;
            t.dr = (r > t.r ? alpha : loss) * (r - t.r) / hop;
        }
        for (std::size_t i = 0; i < tracks.size(); i++)
            if (!used[i]) {
                auto& t = tracks[i];
                t.dh = t.dd = 0;
                t.dl = -(i >= static_cast<std::size_t>(count) ? 1 : loss) * t.l / hop;
                t.dr = -(i >= static_cast<std::size_t>(count) ? 1 : loss) * t.r / hop;
            }
        remaining = hop;
    }

    std::array<float, 2> next(float inverseRate) {
        std::array<float, 2> out{};
        const auto& plan = Plan::get();
        for (auto& t : tracks) {
            t.l = std::max(0.f, t.l + t.dl);
            t.r = std::max(0.f, t.r + t.dr);
            t.hz += t.dh;
            t.delta += t.dd;
            if (t.l + t.r < 1e-8f) continue;
            t.phase += t.hz * inverseRate;
            t.phase -= std::floor(t.phase);
            out[0] += t.l * plan.sinCycle(t.phase + .25f);
            out[1] += t.r * plan.sinCycle(t.phase + t.delta + .25f);
        }
        remaining--;
        return out;
    }
};
