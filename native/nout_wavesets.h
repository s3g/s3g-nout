#pragma once

#include "nout_pulsar.h"

namespace nout::readers {

struct WavesetSettings {
    int waveGroup = 3, waveRepeats = 2, waveStride = 1;
    int waveAdvance = 0, waveOrder = 0, waveProcess = 0, waveDepth = 0, waveDetail = 0;
};

inline float sample(const ImmutableSample& audio, double position, int channel) {
    int index = (int) position;
    int first = index * audio.channels + channel;
    int next = index + 1 < audio.frames ? first + audio.channels : first;
    return audio.pcm[first] + (audio.pcm[next] - audio.pcm[first]) * (float) (position - index);
}

struct WaveSegment {
    double start = 0, length = 0, inverseLength = 0;
    float l0 = 0, l1 = 0, r0 = 0, r1 = 0, left = 0, right = 0;

    void set(const ImmutableSample& audio, double from, double to) {
        start = from;
        length = std::max(.25, to - from);
        inverseLength = 1 / length;
        l0 = sample(audio, from, 0);
        l1 = sample(audio, to, 0);
        r0 = sample(audio, from, audio.channels - 1);
        r1 = sample(audio, to, audio.channels - 1);
    }

    void read(const ImmutableSample& audio, double phase) {
        double position = start + length * phase;
        float t = (float) phase;
        int frame = (int) position;
        int first = frame * audio.channels;
        int next = frame + 1 < audio.frames ? first + audio.channels : first;
        float fraction = (float) (position - frame);
        const auto& pcm = audio.pcm;
        left = pcm[first] + (pcm[next] - pcm[first]) * fraction - (l0 + (l1 - l0) * t);
        right = audio.channels == 1 ? left
                : pcm[first + 1] + (pcm[next + 1] - pcm[first + 1]) * fraction - (r0 + (r1 - r0) * t);
    }
};

class Waveset {
    WaveSegment original, alternate;
    std::array<int, 32> permutation{};
    std::array<int, 3> copyFactors{};
    std::array<float, 3> copyWeights{};
    const WaveMap* map = nullptr;
    const ImmutableSample* audio = nullptr;
    uint64_t sourceSerial = 0;
    WavesetSettings active;
    int base = 0, group = 0, index = 0, repeat = 0, strongest = 0, current = 0, sequence = 0, direction = 0;
    uint32_t rng = 0;
    double elapsed = 0, position_ = 0, phaseScale = 0;
    float depthSlew = 0, fadeStep = 0, copyGain = 1;
    int outputRate = 0, copies = 0, copyRefresh = 0;
    bool seek = true, omit = false;
    float depth = 0, lastLeft = 0, lastRight = 0, correctionLeft = 0, correctionRight = 0;
    int fade = 0, fadeLength = 0;

    int cycles() const {
        return map == nullptr ? 0 : static_cast<int>(map->peak.size());
    }

    static int wrap(int value, int modulus) {
        if (value >= 0 && value < modulus) return value;
        const int remainder = value % modulus;
        return remainder < 0 ? remainder + modulus : remainder;
    }

    static double wrap(double value) { return value - static_cast<int>(value); }

public:
    float left = 0, right = 0;

    void setSeed(uint32_t seed) { rng = seed; }

    void cue() { seek = true; }

    double position() const { return position_; }

    uint64_t visual(int ring) const {
        if (seek || map == nullptr || cycles() == 0) return 0;
        int first = direction > 0 ? base : cycle(group - 1);
        return static_cast<uint64_t>(first & 262143)
                | (static_cast<uint64_t>(current & 262143) << 18)
                | (static_cast<uint64_t>(group) << 36)
                | (static_cast<uint64_t>(repeat + 1) << 42)
                | (static_cast<uint64_t>(active.waveRepeats) << 47)
                | (static_cast<uint64_t>(active.waveDetail) << 52)
                | (static_cast<uint64_t>(ring) << 55);
    }

    void tick(const ImmutableSample& sample, const WavesetSettings& settings, double phase, double step, int renderRate) {
        int sign = step < 0 ? -1 : 1;
        double increment = std::abs(step);
        if (outputRate != renderRate) {
            outputRate = renderRate;
            depthSlew = 95.0f / renderRate;
            fadeLength = std::max(1, renderRate / 250);
            fadeStep = 1.0f / fadeLength;
        }
        if (seek || sourceSerial != sample.serial || sign != direction) {
            audio = &sample;
            sourceSerial = sample.serial;
            phaseScale = 1.0 / sample.frames;
            direction = sign;
            start(settings, phase * sample.frames);
            elapsed = 0;
            fade = fadeLength;
            correctionLeft = lastLeft;
            correctionRight = lastRight;
            seek = false;
        }
        double t = elapsed * original.inverseLength;
        position_ = (original.start + elapsed) * phaseScale;
        original.read(*audio, t);
        float dryLeft = original.left, dryRight = original.right;
        left = dryLeft;
        right = dryRight;
        depth += (settings.waveDepth * .01f - depth) * depthSlew;
        if (depth > .0001f && active.waveProcess != 0) {
            process(t, increment);
            left = dryLeft + (left - dryLeft) * depth;
            right = dryRight + (right - dryRight) * depth;
        }
        if (fade > 0) {
            float weight = 1.0f - fade-- * fadeStep;
            left = correctionLeft + (left - correctionLeft) * weight;
            right = correctionRight + (right - correctionRight) * weight;
        }
        lastLeft = left;
        lastRight = right;
        elapsed += increment;
        while (elapsed >= original.length) {
            elapsed -= original.length;
            next(settings);
        }
    }

    void start(const WavesetSettings& settings, double frame) {
        active = settings;
        copyRefresh = 0;
        map = &audio->wavesets[settings.waveDetail];
        if (map == nullptr || cycles() == 0) {
            index = repeat = 0;
            omit = false;
            double length = std::min<double>(audio->rate * .02, audio->frames - 1);
            original.set(*audio, std::min(frame, audio->frames - 1 - length),
                    std::min(frame, audio->frames - 1 - length) + length);
            alternate.set(*audio, original.start, original.start + original.length);
            return;
        }
        base = map->find(frame);
        group = std::min(cycles(), 1 << settings.waveGroup);
        index = repeat = sequence = 0;
        selectOrder();
        segment();
    }

    void next(const WavesetSettings& settings) {
        if (structuralChange(settings)) {
            double nextFrame = std::min<double>(audio->frames - 1, original.start + original.length);
            start(settings, nextFrame);
            return;
        }
        if (map == nullptr || cycles() == 0) return;
        if (++index == group) {
            index = 0;
            if (++repeat == active.waveRepeats) {
                repeat = 0;
                if (active.waveAdvance != 2) {
                    int stride = group * active.waveStride;
                    if (active.waveAdvance == 1) stride *= active.waveRepeats;
                    base = wrap(base + direction * stride, cycles());
                    sequence++;
                    selectOrder();
                }
            }
        }
        segment();
    }

    bool structuralChange(const WavesetSettings& next) {
        return active.waveDetail != next.waveDetail || active.waveGroup != next.waveGroup
                || active.waveRepeats != next.waveRepeats || active.waveStride != next.waveStride
                || active.waveAdvance != next.waveAdvance || active.waveOrder != next.waveOrder
                || active.waveProcess != next.waveProcess;
    }

    void selectOrder() {
        strongest = base;
        for (int ordinal = 0; ordinal < group; ordinal++) {
            permutation[ordinal] = ordinal;
            const int candidate = cycle(ordinal);
            if (map->peak[candidate] > map->peak[strongest]) strongest = candidate;
        }
        if (active.waveOrder == 3) {
            for (int i = group - 1; i > 0; i--) {
                int j = (int) (random() * (i + 1));
                int swap = permutation[i];
                permutation[i] = permutation[j];
                permutation[j] = swap;
            }
        }
    }

    void segment() {
        bool reverse = active.waveOrder == 1 || (active.waveOrder == 2 && (sequence & 1) != 0);
        int ordinal = reverse ? group - 1 - index : index;
        current = cycle(permutation[ordinal]);
        setCycle(original, current);
        copyRefresh = 0;
        switch (active.waveProcess) {
            case 1: omit = random() < depth; break;
            case 2: setCycle(alternate, strongest); break;
            case 5: setCycle(alternate, wrap(current + direction, cycles())); break;
            case 8: setCycle(alternate, cycle(permutation[group - 1 - ordinal])); break;
            default: break;
        }
    }

    int cycle(int ordinal) const { return wrap(base + direction * ordinal, cycles()); }

    void setCycle(WaveSegment& segment, int cycle) {
        segment.set(*audio, map->crossing[cycle], map->crossing[cycle + 1]);
    }

    void process(double t, double increment) {
        switch (active.waveProcess) {
            case 1:
                if (omit) left = right = 0;
                break;
            case 2:
                alternate.read(*audio, t);
                left = alternate.left;
                right = alternate.right;
                break;
            case 3: {
                float envelope = (float) (4 * t * (1 - t));
                left *= envelope;
                right *= envelope;
                break;
            }
            case 4: {
                double folds = std::min<double>(1 + 3 * depth, original.length / std::max(.01, increment * 4));
                int lower = std::max(1, (int) folds);
                float fraction = std::max(0.0f, (float) (folds - lower));
                original.read(*audio, wrap(t * lower));
                left = original.left;
                right = original.right;
                if (fraction > 0) {
                    original.read(*audio, wrap(t * (lower + 1)));
                    left += (original.left - left) * fraction;
                    right += (original.right - right) * fraction;
                }
                break;
            }
            case 5: {
                alternate.read(*audio, t);
                float progress = (repeat + 1.0f) / active.waveRepeats;
                left += (alternate.left - left) * progress;
                right += (alternate.right - right) * progress;
                break;
            }
            case 6:
            case 7:
                if (copyRefresh-- <= 0) prepareCopies(increment);
                for (int copy = 0; copy < copies; copy++) {
                    original.read(*audio, wrap(t * copyFactors[copy]));
                    left += original.left * copyWeights[copy];
                    right += original.right * copyWeights[copy];
                }
                left *= copyGain;
                right *= copyGain;
                break;
            case 8:
            case 9: {
                WaveSegment& backwards = active.waveProcess == 8 ? alternate : original;
                backwards.read(*audio, 1 - t);
                left = backwards.left;
                right = backwards.right;
                break;
            }
            default: break;
        }
    }

    void prepareCopies(double increment) {
        // Update the copy mix at short control intervals and at each new cycle.
        copyRefresh = 24;
        copies = 0;
        float total = 1;
        float limit = (float) (original.length / std::max(.0001, increment * 4));
        for (int copy = 1; copy <= 3; copy++) {
            int factor = active.waveProcess == 6 ? 1 << copy : copy + 1;
            if (limit <= factor || 3 * depth <= copy - 1) break;
            float inverse = 1.0f / factor;
            float weight = std::min(1.0f, 3 * depth - copy + 1)
                    * std::min(1.0f, limit * inverse - 1) * inverse;
            copyFactors[copies] = factor;
            copyWeights[copies++] = weight;
            total += weight;
        }
        copyGain = 1.0f / total;
    }

    float random() {
        rng = rng * 1664525 + 1013904223;
        return (rng >> 8) / 16777216.0f;
    }
};

}  // namespace nout::readers
