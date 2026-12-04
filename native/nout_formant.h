#pragma once

#include "nout_pulsar.h"

namespace nout::readers {

struct FormantControls {
    float pitch, shift, tune, targetHz, rough, sub, slew;
    int rate;
};

// Stereo pitch-synchronous overlap-add, adapted from Thru (licenses/thru-formant.txt).
class Formant {
    static constexpr int TABLE_SIZE = 512;
    inline static const auto HANN = [] {
        std::array<float, TABLE_SIZE + 1> table{};
        for (int i = 0; i <= TABLE_SIZE; ++i) {
            table[i] = static_cast<float>(.5 - .5 * std::cos(2 * kPi * i / TABLE_SIZE));
        }
        return table;
    }();

    struct Grain {
        double position = 0, step = 0;
        float window = 0, windowStep = 0;
        int remaining = 0;
    };

    std::array<Grain, 8> grains{};
    uint64_t sourceSerial = 0;
    float edge = 0, inverseEdge = 0;
    double remaining = 0, subPhase = 0, subStep = 0;
    float period = 0, pitch = 1, shift = 1, tune = 0, frequency = 0, rough = 0, sub = 0;
    float jitter = 0, interval = 1;
    uint32_t rng = 0;

public:
    float left = 0, right = 0;
    int visual = 0;

    void setSeed(uint32_t value) { rng = value; }

    void reset() {
        sourceSerial = 0;
        remaining = subPhase = subStep = 0;
        jitter = 0;
        visual = 0;
        for (auto& grain : grains) grain.remaining = 0;
    }

    void tick(const ImmutableSample& sample, double phase, const FormantControls& control) {
        const FormantBank* bank = sample.formant.periods.empty() ? nullptr : &sample.formant;
        if (sourceSerial != sample.serial) {
            reset();
            sourceSerial = sample.serial;
            period = bank == nullptr ? sample.rate / 150.0f : bank->periodAt(phase * (sample.frames - 1));
            edge = std::min((sample.frames - 1) * .25f, sample.rate * .001f);
            inverseEdge = 1.0f / edge;
            pitch = control.pitch;
            shift = control.shift;
            tune = control.tune;
            frequency = control.targetHz;
            rough = control.rough;
            sub = control.sub;
        }
        if (pitch != control.pitch || shift != control.shift || tune != control.tune
                || frequency != control.targetHz || rough != control.rough || sub != control.sub) {
            pitch = smooth(pitch, control.pitch, control.slew);
            shift = smooth(shift, control.shift, control.slew);
            tune = smooth(tune, control.tune, control.slew);
            frequency = smooth(frequency, control.targetHz, control.slew);
            rough = smooth(rough, control.rough, control.slew);
            sub = smooth(sub, control.sub, control.slew);
        }
        if (remaining <= 0) launch(sample, bank, phase * (sample.frames - 1), control);
        remaining--;
        left = right = 0;
        float weight = 0;
        const auto& pcm = sample.pcm;
        int channels = sample.channels;
        int end = sample.frames - 1;
        for (auto& grain : grains) {
            if (grain.remaining == 0) continue;
            float window = HANN[std::min(TABLE_SIZE, (int) grain.window)];
            double at = grain.position;
            if (at > 0 && at < end) {
                int frame = (int) at;
                int a = frame * channels, b = a + channels;
                float fraction = (float) (at - frame);
                float scale = window;
                if (at < edge) scale *= (float) at * inverseEdge;
                else if (at > end - edge) scale *= (float) (end - at) * inverseEdge;
                float l = pcm[a] + (pcm[b] - pcm[a]) * fraction;
                left += l * scale;
                right += (channels == 1 ? l : pcm[a + 1] + (pcm[b + 1] - pcm[a + 1]) * fraction) * scale;
            }
            weight += window;
            grain.position += grain.step;
            grain.window += grain.windowStep;
            grain.remaining--;
        }
        float emphasis = sub > .0001f ? 1 - sub * HANN[(int) (subPhase * TABLE_SIZE)] : 1;
        subPhase += subStep;
        if (subPhase >= 1) subPhase -= 1;
        float gain = emphasis / std::max(1.0f, weight);
        left *= gain;
        right *= gain;
    }

    void launch(const ImmutableSample& sample, const FormantBank* bank, double position, const FormantControls& control) {
        float actual = bank == nullptr ? sample.rate / 150.0f : bank->periodAt(position);
        float trust = bank == nullptr ? 0 : std::max(0.0f, std::min(1.0f, (bank->confidenceAt(position) - .6f) * 4));
        float voiced = trust * trust * (3 - 2 * trust);
        period += (actual - period) * std::min(1.0f, control.slew * interval);
        float free = sample.rate * pitch / period;
        float hz = std::max(20.0f, std::min(4800.0f, free + (frequency - free) * tune * voiced));
        interval = control.rate / hz;
        visual = std::min(2047, rounded(voiced > 0 ? sample.rate / actual : 0))
                | (std::min(8191, rounded(hz)) << 11) | (rounded(voiced * 255) << 24);
        if (rough > .0001f) {
            rng = rng * 1664525 + 1013904223;
            float target = (rng >> 8) / 8388608.0f - 1;
            jitter += (target - jitter) * .55f;
        }
        double clock = interval * (1 + .27f * rough * jitter);
        remaining += clock;
        subStep = .5 / clock;
        for (auto& grain : grains) {
            if (grain.remaining != 0) continue;
            float ratio = pitch + (shift - pitch) * voiced;
            float step = sample.rate / (float) control.rate * ratio;
            int duration = (int) std::max(4.0f, std::min(1.75f * actual / step, interval * 3.25f));
            double mark = bank == nullptr || voiced == 0 ? position : bank->markAt(position, actual);
            double center = position + (mark - position) * voiced;
            grain.position = center - duration * .5 * step;
            grain.step = step;
            grain.window = 0;
            grain.windowStep = TABLE_SIZE / (float) duration;
            grain.remaining = duration;
            break;
        }
    }

    static float smooth(float from, float to, float step) {
        float next = from + (to - from) * step;
        return std::abs(to - from) < 1e-5f || next == from ? to : next;
    }
};

}  // namespace nout::readers
