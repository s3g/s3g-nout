#include "nout_engine.h"

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <limits>
#include <utility>

#include "nout_dsp.h"
#include "nout_pulsar.h"

namespace nout {
namespace {

constexpr double kHalfPi = 1.5707963267948966192;
constexpr float kTwoPi = 6.2831853071795864769f;
constexpr int32_t kLoopMode = 0, kGrainsMode = 1;
constexpr uint16_t kVelocityDriven = 1, kPositionServo = 2, kRadialHeld = 4,
                   kSnapRadius = 8, kRefreshTarget = 16, kGrainPreview = 32;
std::atomic<uint64_t> nextSampleSerial{1};

float smoothing(int32_t rate, int32_t milliseconds) noexcept {
    return static_cast<float>(-std::expm1(-1000.0 / (rate * milliseconds)));
}

float angleDelta(float delta) noexcept {
    if (delta > 0.5f) return delta - 1.0f;
    return delta < -0.5f ? delta + 1.0f : delta;
}

float joinTarget(const ImmutableSample& sample, int32_t milliseconds) noexcept {
    return std::min(sample.frames * 0.25f, sample.rate * (milliseconds * 0.001f));
}

float glide(float value, float target) noexcept {
    return std::abs(target - value) < 0.001f ? target : value + (target - value) * 0.22f;
}

int32_t javaRound(float value) noexcept {
    return static_cast<int32_t>(std::floor(static_cast<double>(value) + 0.5));
}

std::unique_ptr<ImmutableSample> probeSample(float frequency) {
    constexpr int32_t rate = 48000;
    constexpr int32_t frames = 4096;
    std::vector<int16_t> pcm(static_cast<std::size_t>(frames) * 2);
    for (int32_t frame = 0; frame < frames; ++frame) {
        const float phase = frequency * static_cast<float>(frame) / rate;
        pcm[static_cast<std::size_t>(frame) * 2] =
                static_cast<int16_t>(std::lround(std::sin(phase * kTwoPi) * 12000.0f));
        pcm[static_cast<std::size_t>(frame) * 2 + 1] =
                static_cast<int16_t>(std::lround(std::sin((phase + 0.07f) * kTwoPi) * 11000.0f));
    }
    return std::make_unique<ImmutableSample>(std::move(pcm), rate, 2);
}

}  // namespace

ImmutableSample::ImmutableSample(std::vector<int16_t>&& data, int32_t sampleRate,
                                 int32_t channelCount)
        : pcm(std::move(data)),
          rate(sampleRate),
          channels(channelCount),
          frames(channels > 0 ? static_cast<int32_t>(pcm.size()) / channels : 0),
          serial(nextSampleSerial.fetch_add(1, std::memory_order_relaxed)) {}

void PersistentEngine::GrainReader::reset() noexcept {
    cue();
    for (auto& voice : voices) voice.length = 0;
    previewRemaining = 0;
    cuePending = auditionCue = false;
}

float PersistentEngine::GrainReader::random() noexcept {
    rng = rng * 1664525u + 1013904223u;
    return static_cast<float>(rng >> 8) / 16777216.0f;
}

PersistentEngine::PersistentEngine(int32_t outputRate) noexcept
        : outputRate_(std::max(8000, outputRate)) {
    clockSlew_ = 220.0f / outputRate_;
    spatialSlew_ = 160.0f / outputRate_;
    scrubVelocityAttack_ = smoothing(outputRate_, 12);
    scrubVelocityBrake_ = smoothing(outputRate_, 24);
    scrubMixAttack_ = smoothing(outputRate_, 3);
    scrubMixRelease_ = smoothing(outputRate_, 4);
    limiterRelease_ = static_cast<float>(1.0 - std::exp(-1.0 / (outputRate_ * 0.060)));
    for (std::size_t i = 0; i < fade_.size(); ++i) {
        fade_[i] = static_cast<float>(std::sin(i * kHalfPi / 512.0));
    }
    for (std::size_t i = 0; i < grainWindow_[0].size(); ++i) {
        grainWindow_[0][i] = static_cast<float>(0.5 - 0.5 * std::cos(4.0 * kHalfPi * i / 512.0));
        for (int shape = 1; shape < kGrainWindows; ++shape) {
            grainWindow_[shape][i] = readers::Pulsar::windowEnvelope(i / 512.0f, shape);
        }
    }
    for (int32_t head = 0; head < kNativeHeadCount; ++head) {
        heads_[head].radius = static_cast<float>(head);
        heads_[head].manualRadius = heads_[head].radius;
        heads_[head].rate = head == 0 ? 1.0f : head == 1 ? 0.5f : head == 2 ? -0.5f : 0.75f;
        heads_[head].speed = heads_[head].rate;
        heads_[head].phase.fill(0.18 + head * 0.21);
        heads_[head].beforeSeek = heads_[head].phase;
        heads_[head].grainReader.rng = 1871 + head * 1217;
    }
}

PersistentEngine::~PersistentEngine() {
    // Destruction is only legal after the consumer has stopped.
    processCommands();
    collectRetired();
    for (ImmutableSample*& sample : samples_) {
        delete sample;
        sample = nullptr;
    }
}

bool PersistentEngine::push(const EngineCommand& command) noexcept {
    if (commands_.push(command)) return true;
    droppedCommands_.fetch_add(1, std::memory_order_relaxed);
    return false;
}

bool PersistentEngine::installSample(int32_t ring,
                                     std::unique_ptr<ImmutableSample> sample) noexcept {
    if (ring < 0 || ring >= kNativeRingCount || !sample || sample->frames < 2
            || sample->channels < 1 || sample->channels > 2 || sample->rate < 8000) return false;
    int32_t credits = retirementCredits_.load(std::memory_order_relaxed);
    while (credits > 0 && !retirementCredits_.compare_exchange_weak(
            credits, credits - 1, std::memory_order_acq_rel, std::memory_order_relaxed)) {}
    if (credits <= 0) {
        droppedCommands_.fetch_add(1, std::memory_order_relaxed);
        return false;
    }
    EngineCommand command;
    command.type = EngineCommandType::InstallSample;
    command.index = static_cast<uint8_t>(ring);
    command.sample = sample.release();
    if (push(command)) return true;
    delete command.sample;
    retirementCredits_.fetch_add(1, std::memory_order_release);
    return false;
}

bool PersistentEngine::setOutputRate(int32_t rate) noexcept {
    EngineCommand command;
    command.type = EngineCommandType::OutputRate;
    command.integer = rate;
    return push(command);
}

bool PersistentEngine::setOutputGain(float gain) noexcept {
    EngineCommand command;
    command.type = EngineCommandType::OutputGain;
    command.first = gain;
    return push(command);
}

bool PersistentEngine::setSourceGain(int32_t ring, float gain) noexcept {
    if (ring < 0 || ring >= kNativeRingCount) return false;
    EngineCommand command;
    command.type = EngineCommandType::SourceGain;
    command.index = static_cast<uint8_t>(ring);
    command.first = gain;
    return push(command);
}

bool PersistentEngine::setLoopSeam(int32_t milliseconds, float duck) noexcept {
    EngineCommand command;
    command.type = EngineCommandType::LoopSeam;
    command.integer = milliseconds;
    command.first = duck;
    return push(command);
}

bool PersistentEngine::setHeadMixer(int32_t head, float level, float pan,
                                    bool muted, bool solo) noexcept {
    if (head < 0 || head >= kNativeHeadCount) return false;
    EngineCommand command;
    command.type = EngineCommandType::HeadMixer;
    command.index = static_cast<uint8_t>(head);
    command.integer = muted ? 1 : 0;
    command.flags = solo ? 1 : 0;
    command.first = level;
    command.second = pan;
    return push(command);
}

bool PersistentEngine::setHeadPosition(int32_t head, float radius, float phase) noexcept {
    if (head < 0 || head >= kNativeHeadCount) return false;
    EngineCommand command;
    command.type = EngineCommandType::HeadPosition;
    command.index = static_cast<uint8_t>(head);
    command.first = radius;
    command.second = phase;
    return push(command);
}

bool PersistentEngine::setHeadCuePosition(int32_t head, float phase) noexcept {
    if (head < 0 || head >= kNativeHeadCount) return false;
    EngineCommand command;
    command.type = EngineCommandType::HeadCuePosition;
    command.index = static_cast<uint8_t>(head);
    command.first = phase;
    return push(command);
}

bool PersistentEngine::setHeadRate(int32_t head, float rate) noexcept {
    if (head < 0 || head >= kNativeHeadCount) return false;
    EngineCommand command;
    command.type = EngineCommandType::HeadRate;
    command.index = static_cast<uint8_t>(head);
    command.first = rate;
    return push(command);
}

bool PersistentEngine::setHeadMode(int32_t head, int32_t mode, int32_t flags) noexcept {
    if (head < 0 || head >= kNativeHeadCount) return false;
    EngineCommand command;
    command.type = EngineCommandType::HeadMode;
    command.index = static_cast<uint8_t>(head);
    command.integer = mode;
    command.flags = static_cast<uint16_t>(flags);
    return push(command);
}

bool PersistentEngine::setHeadGrains(int32_t head, const GrainSettings& settings) noexcept {
    if (head < 0 || head >= kNativeHeadCount) return false;
    EngineCommand command;
    command.type = EngineCommandType::HeadGrains;
    command.index = static_cast<uint8_t>(head);
    command.grains = settings;
    return push(command);
}

bool PersistentEngine::setHeadScrub(int32_t head, float radius, float phase,
                                    float velocity, bool held, bool velocityDriven,
                                    bool positionServo, bool radialHeld, bool snapRadius,
                                    bool refreshTarget, float cueAngle, bool grainPreview) noexcept {
    if (head < 0 || head >= kNativeHeadCount) return false;
    EngineCommand command;
    command.type = EngineCommandType::HeadScrub;
    command.index = static_cast<uint8_t>(head);
    command.integer = held ? 1 : 0;
    command.flags = (velocityDriven ? kVelocityDriven : 0)
            | (positionServo ? kPositionServo : 0) | (radialHeld ? kRadialHeld : 0)
            | (snapRadius ? kSnapRadius : 0) | (refreshTarget ? kRefreshTarget : 0)
            | (grainPreview ? kGrainPreview : 0);
    command.first = radius;
    command.second = phase;
    command.third = velocity;
    command.cueAngle = cueAngle;
    return push(command);
}

bool PersistentEngine::setPreparedHead(int32_t head, float radius, float speed,
        const std::array<double, kNativeRingCount * 2 + 1>& clock, uint32_t grainRandom) noexcept {
    if (head < 0 || head >= kNativeHeadCount) return false;
    EngineCommand command;
    command.type = EngineCommandType::PreparedHead;
    command.index = static_cast<uint8_t>(head);
    command.first = radius;
    command.second = speed;
    command.preparedClock = clock;
    command.grainRandom = grainRandom;
    return push(command);
}

void PersistentEngine::processCommands() noexcept {
    EngineCommand command;
    while (commands_.pop(command)) apply(command);
}

void PersistentEngine::apply(const EngineCommand& command) noexcept {
    if (command.type == EngineCommandType::InstallSample) {
        const int32_t ring = command.index;
        ImmutableSample* old = samples_[ring];
        samples_[ring] = command.sample;
        const ImmutableSample& sample = *command.sample;
        join_[ring] = joinTarget(sample, joinMs_);
        advance_[ring] = sample.rate / static_cast<double>(outputRate_) / (sample.frames - join_[ring]);
        if (old == nullptr) {
            retirementCredits_.fetch_add(1, std::memory_order_release);
        } else if (!retired_.push(old)) {
            // Credits reserve a queue slot for every pending swap; reaching this
            // branch indicates a violated single-producer lifecycle contract.
            retirementOverflow_.fetch_add(1, std::memory_order_relaxed);
        }
        return;
    }
    if (command.type == EngineCommandType::OutputRate) {
        outputRate_ = std::max(8000, command.integer);
        clockSlew_ = 220.0f / outputRate_;
        spatialSlew_ = 160.0f / outputRate_;
        scrubVelocityAttack_ = smoothing(outputRate_, 12);
        scrubVelocityBrake_ = smoothing(outputRate_, 24);
        scrubMixAttack_ = smoothing(outputRate_, 3);
        scrubMixRelease_ = smoothing(outputRate_, 4);
        limiterRelease_ = static_cast<float>(
                1.0 - std::exp(-1.0 / (outputRate_ * 0.060)));
        outputGain_ = outputTarget_;
        limiterGain_ = 1.0f;
        sourceGain_ = sourceTarget_;
        seamDuck_ = seamDuckTarget_;
        for (int32_t ring = 0; ring < kNativeRingCount; ++ring) {
            const auto* sample = samples_[ring];
            if (sample != nullptr) {
                join_[ring] = joinTarget(*sample, joinMs_);
                advance_[ring] = sample->rate / static_cast<double>(outputRate_)
                        / (sample->frames - join_[ring]);
            }
        }
        for (Head& item : heads_) {
            item.mode = item.targetMode;
            const bool cueAudition = item.grainReader.auditionCue;
            item.grainReader.reset();
            item.grainReader.auditionCue = cueAudition;
            item.gain = 0.0f;
            item.panLeft = item.targetPanLeft;
            item.panRight = item.targetPanRight;
            item.auditioning = false;
            item.touchMix = 0.0f;
            item.scrubVelocity = 0.0f;
            item.scrubbing = item.angularHeld && item.mode == kLoopMode;
            if (item.scrubbing) {
                item.scrubHoldFrames = item.scrubVelocityDriven ? 0 : std::max(1, outputRate_ / 30);
            } else {
                const auto ring = static_cast<int32_t>(std::lround(item.radius));
                item.scrubPhase = item.scrubTarget = static_cast<float>(item.phase[ring]);
                item.scrubTargetVelocity = 0.0f;
                item.scrubHoldFrames = 0;
                item.scrubVelocityDriven = item.scrubPositionServo = false;
                item.scrubTargetValid = false;
            }
            item.scrubFilterLeft.fill(0.0f);
            item.scrubFilterRight.fill(0.0f);
        }
        return;
    }
    if (command.type == EngineCommandType::OutputGain) {
        outputTarget_ = std::max(0.0f, command.first);
        return;
    }
    if (command.type == EngineCommandType::SourceGain) {
        sourceTarget_[command.index] = std::max(0.0f, command.first);
        return;
    }
    if (command.type == EngineCommandType::LoopSeam) {
        joinMs_ = std::max(0, std::min(250, command.integer));
        seamDuckTarget_ = std::max(0.0f, std::min(0.75f, command.first));
        return;
    }
    Head& head = heads_[command.index];
    if (command.type == EngineCommandType::PreparedHead) {
        // Java owns the playheads during effects, motion, and non-Loop playback.
        // Seed once at an output reopen before the shadow advances independently.
        std::copy_n(command.preparedClock.begin(), kNativeRingCount, head.phase.begin());
        std::copy_n(command.preparedClock.begin() + kNativeRingCount,
                    kNativeRingCount, head.beforeSeek.begin());
        head.scrubPhase = command.preparedClock.back();
        head.radius = command.first;
        head.speed = command.second;
        head.grainReader.rng = command.grainRandom;
    } else if (command.type == EngineCommandType::HeadMixer) {
        const float pan = std::max(-1.0f, std::min(1.0f, command.second));
        const int32_t panIndex = static_cast<int32_t>(std::lround((pan + 1.0f) * 256.0f));
        head.level = std::max(0.0f, command.first);
        head.targetPanLeft = fade_[512 - panIndex] * 1.41421356f;
        head.targetPanRight = fade_[panIndex] * 1.41421356f;
        head.muted = command.integer != 0;
        head.solo = (command.flags & 1) != 0;
    } else if (command.type == EngineCommandType::HeadPosition) {
        head.radius = std::max(0.0f, std::min(3.0f, command.first));
        head.manualRadius = head.radius;
        head.phase.fill(wrap(command.second));
        head.beforeSeek = head.phase;
        head.scrubPhase = head.scrubTarget = static_cast<float>(wrap(command.second));
        head.scrubVelocity = head.scrubTargetVelocity = 0.0f;
        head.touchMix = 0.0f;
        head.radialHeld = head.angularHeld = head.auditioning = head.scrubbing = false;
        head.scrubTargetValid = false;
        head.scrubHoldFrames = 0;
        head.scrubVelocityDriven = head.scrubPositionServo = false;
        head.scrubFilterLeft.fill(0.0f);
        head.scrubFilterRight.fill(0.0f);
        head.grainReader.reset();
    } else if (command.type == EngineCommandType::HeadCuePosition) {
        head.phase.fill(wrap(command.first));
    } else if (command.type == EngineCommandType::HeadRate) {
        head.rate = std::max(-8.0f, std::min(8.0f, command.first));
    } else if (command.type == EngineCommandType::HeadMode) {
        head.targetMode = command.integer;
        head.flags = command.flags;
    } else if (command.type == EngineCommandType::HeadGrains) {
        head.grains = command.grains;
    } else if (command.type == EngineCommandType::HeadScrub) {
        const bool held = command.integer != 0;
        const bool wasAngular = head.angularHeld;
        head.angularHeld = held;
        head.radialHeld = (command.flags & kRadialHeld) != 0;
        head.manualRadius = std::max(0.0f, std::min(3.0f, command.first));
        if (head.radialHeld) {
            if (head.auditioning) head.previewRadius = head.manualRadius;
            if ((command.flags & kSnapRadius) != 0) head.radius = head.manualRadius;
        }
        if (held && head.targetMode == kLoopMode) {
            if (!wasAngular) beginScrub(head);
            if ((command.flags & kRefreshTarget) != 0) {
                head.scrubTarget = static_cast<float>(wrap(command.second));
                head.scrubTargetVelocity = std::max(-8.0f, std::min(8.0f, command.third));
                head.scrubVelocityDriven = (command.flags & kVelocityDriven) != 0;
                head.scrubPositionServo = (command.flags & kPositionServo) != 0;
                head.scrubHoldFrames = head.scrubVelocityDriven ? 0 : std::max(1, outputRate_ / 30);
                head.scrubTargetValid = true;
            }
        } else if (wasAngular && !held && head.targetMode == kLoopMode) {
            head.scrubTarget = static_cast<float>(head.scrubPhase);
            head.phase.fill(head.scrubTarget);
            head.previewPhase.fill(head.scrubTarget);
            head.scrubTargetVelocity = 0.0f;
            head.scrubHoldFrames = 0;
            head.scrubVelocityDriven = head.scrubPositionServo = false;
        } else if (head.targetMode == kGrainsMode) {
            auto& reader = head.grainReader;
            if (held && !wasAngular) {
                reader.cue();
                reader.cuePending = (command.flags & kGrainPreview) != 0;
            }
            if (command.cueAngle >= 0.0f) {
                reader.handAngle = static_cast<float>(wrap(command.cueAngle));
                reader.auditionCue = held;
                if (!held) reader.cue();
                head.phase.fill(reader.handAngle);
            }
        }
    }
}

double PersistentEngine::wrap(double phase) noexcept {
    if (phase >= 0.0 && phase < 1.0) return phase;
    if (phase >= 1.0 && phase < 2.0) return phase - 1.0;
    if (phase >= -1.0 && phase < 0.0) return phase + 1.0;
    return phase - std::floor(phase);
}

void PersistentEngine::beginScrub(Head& head) noexcept {
    head.beforeSeek = head.phase;
    const int32_t ring = std::max(0, std::min(kNativeRingCount - 1,
            static_cast<int32_t>(std::lround(head.radius))));
    head.scrubPhase = head.scrubTarget = static_cast<float>(head.phase[ring]);
    head.scrubVelocity = static_cast<float>(advance_[ring] * head.speed * outputRate_);
    head.scrubTargetVelocity = 0.0f;
    head.scrubHoldFrames = 0;
    head.scrubVelocityDriven = head.scrubPositionServo = false;
    head.scrubTargetValid = false;
    head.scrubFilterLeft.fill(0.0f);
    head.scrubFilterRight.fill(0.0f);
}

void PersistentEngine::targetMotionScrub(Head& head, float phase) const noexcept {
    const float velocity = head.scrubTargetValid
            ? angleDelta(phase - head.scrubTarget) * outputRate_ : 0.0f;
    head.scrubTarget = phase;
    head.scrubTargetVelocity = std::clamp(velocity, -8.0f, 8.0f);
    head.scrubHoldFrames = 0;
    head.scrubVelocityDriven = head.scrubPositionServo = head.scrubTargetValid = true;
}

void PersistentEngine::updateScrub(Head& head, bool active) noexcept {
    if (head.scrubHoldFrames > 0) --head.scrubHoldFrames;
    float desired = 0.0f;
    if (active) {
        if (head.scrubVelocityDriven || head.scrubHoldFrames > 0) {
            desired = head.scrubTargetVelocity;
        }
        if (head.scrubPositionServo) {
            float error = head.scrubTarget - static_cast<float>(head.scrubPhase);
            if (error > 0.5f) error -= 1.0f;
            if (error < -0.5f) error += 1.0f;
            desired += error * 18.0f;
        }
        desired = std::max(-8.0f, std::min(8.0f, desired));
    }
    const float slew = desired * head.scrubVelocity < 0.0f
            || std::abs(desired) > std::abs(head.scrubVelocity)
            ? scrubVelocityAttack_ : scrubVelocityBrake_;
    head.scrubVelocity += (desired - head.scrubVelocity) * slew;
    head.scrubPhase = wrap(head.scrubPhase + head.scrubVelocity / outputRate_);
    float error = head.scrubTarget - static_cast<float>(head.scrubPhase);
    if (error > 0.5f) error -= 1.0f;
    if (error < -0.5f) error += 1.0f;
    if (active && std::abs(head.scrubVelocity) < 0.00001f
            && std::abs(error) < 0.000001f) {
        head.scrubPhase = head.scrubTarget;
        head.scrubVelocity = 0.0f;
    }
    const float target = active ? 1.0f : 0.0f;
    const float mixSlew = active ? scrubMixAttack_ : scrubMixRelease_;
    head.touchMix += (target - head.touchMix) * mixSlew;
    if (!active && head.touchMix < 0.00001f) {
        head.touchMix = 0.0f;
        head.scrubVelocity = 0.0f;
    }
}

float PersistentEngine::sampleAt(const ImmutableSample& sample, int32_t frame,
                                 int32_t channel, bool wrapEdge) noexcept {
    if (frame < 0) frame = wrapEdge ? frame + sample.frames : 0;
    if (frame >= sample.frames) frame = wrapEdge ? frame - sample.frames : sample.frames - 1;
    return sample.pcm[static_cast<std::size_t>(frame) * sample.channels + channel];
}

float PersistentEngine::cubicSample(const ImmutableSample& sample, double position,
                                    int32_t channel, bool wrapEdge) noexcept {
    const int32_t frame = static_cast<int32_t>(position);
    const float fraction = static_cast<float>(position - frame);
    const float a = sampleAt(sample, frame - 1, channel, wrapEdge);
    const float b = sampleAt(sample, frame, channel, wrapEdge);
    const float c = sampleAt(sample, frame + 1, channel, wrapEdge);
    const float d = sampleAt(sample, frame + 2, channel, wrapEdge);
    const float slope = 0.5f * (c - a);
    const float curve = a - 2.5f * b + 2.0f * c - 0.5f * d;
    const float cubic = 0.5f * (d - a) + 1.5f * (b - c);
    const float value = ((cubic * fraction + curve) * fraction + slope) * fraction + b;
    return std::max(-32768.0f, std::min(32767.0f, value));
}

void PersistentEngine::readScrubRing(Head& head, int32_t ring, float gain,
                                     float& mixLeft, float& mixRight) const noexcept {
    const ImmutableSample* sample = samples_[ring];
    if (sample == nullptr || gain < 0.00001f) return;
    gain *= sourceAtFrame_[ring];
    const float join = joinAtFrame_[ring];
    const double span = static_cast<double>(sample->frames) - join;
    const double position = join + head.scrubPhase * span;
    const bool wrapEdge = join == 0.0f;
    float left = cubicSample(*sample, position, 0, wrapEdge);
    float right = sample->channels == 1 ? left
            : cubicSample(*sample, position, 1, wrapEdge);
    if (join > 0.0f && position >= span) {
        const double prefix = position - span;
        const float nextLeft = cubicSample(*sample, prefix, 0, false);
        const float nextRight = sample->channels == 1 ? nextLeft
                : cubicSample(*sample, prefix, 1, false);
        const float t = static_cast<float>(prefix / join);
        const float blend = t * t * (3.0f - 2.0f * t);
        left += (nextLeft - left) * blend;
        right += (nextRight - right) * blend;
        gain *= 1.0f - seamDuckAtFrame_ * (4.0f * t * (1.0f - t));
    }
    const float ratio = std::abs(head.scrubVelocity) * sample->frames / sample->rate;
    const float filter = ratio <= 1.0f ? 1.0f : std::min(1.0f, 1.8f / ratio);
    head.scrubFilterLeft[ring] += (left - head.scrubFilterLeft[ring]) * filter;
    head.scrubFilterRight[ring] += (right - head.scrubFilterRight[ring]) * filter;
    constexpr float normalize = 1.0f / 32768.0f;
    mixLeft += head.scrubFilterLeft[ring] * normalize * gain * head.panLeft;
    mixRight += head.scrubFilterRight[ring] * normalize * gain * head.panRight;
}

void PersistentEngine::readRing(int32_t ring, double phase, float gain,
                                float left, float right, float& mixLeft,
                                float& mixRight) const noexcept {
    if (gain < 0.00001f || samples_[ring] == nullptr) return;
    const auto& sample = *samples_[ring];
    gain *= sourceAtFrame_[ring];
    const float join = joinAtFrame_[ring];
    const double span = static_cast<double>(sample.frames) - join;
    const double position = join + phase * span;
    const int32_t frame = std::min(sample.frames - 1, static_cast<int32_t>(position));
    const int32_t next = frame + 1 < sample.frames ? frame + 1
            : join == 0.0f ? 0 : frame;
    const float fraction = static_cast<float>(position - frame);
    const std::size_t a = static_cast<std::size_t>(frame) * sample.channels;
    const std::size_t b = static_cast<std::size_t>(next) * sample.channels;
    float sampleLeft = sample.pcm[a] + (sample.pcm[b] - sample.pcm[a]) * fraction;
    float sampleRight = sample.channels == 1 ? sampleLeft
            : sample.pcm[a + 1] + (sample.pcm[b + 1] - sample.pcm[a + 1]) * fraction;
    const float normalize = 1.0f / 32768.0f;
    if (join > 0.0f && position >= span) {
        const double prefix = position - span;
        const int32_t prefixFrame = static_cast<int32_t>(prefix);
        const float prefixFraction = static_cast<float>(prefix - prefixFrame);
        const std::size_t c = static_cast<std::size_t>(prefixFrame) * sample.channels;
        const std::size_t d = c + sample.channels;
        const float nextLeft = sample.pcm[c]
                + (sample.pcm[d] - sample.pcm[c]) * prefixFraction;
        const float nextRight = sample.channels == 1 ? nextLeft : sample.pcm[c + 1]
                + (sample.pcm[d + 1] - sample.pcm[c + 1]) * prefixFraction;
        const float t = static_cast<float>((position - span) / join);
        const float blend = t * t * (3.0f - 2.0f * t);
        sampleLeft += (nextLeft - sampleLeft) * blend;
        sampleRight += (nextRight - sampleRight) * blend;
        gain *= 1.0f - seamDuckAtFrame_ * (4.0f * t * (1.0f - t));
    }
    mixLeft += sampleLeft * normalize * gain * left;
    mixRight += sampleRight * normalize * gain * right;
}

void PersistentEngine::renderLoop(Head& head, const std::array<double, kNativeRingCount>& phase,
                                  bool scratch, float& left, float& right) const noexcept {
    const int32_t inner = static_cast<int32_t>(head.radius);
    const int32_t outer = std::min(kNativeRingCount - 1, inner + 1);
    const int32_t blend = static_cast<int32_t>((head.radius - inner) * 512.0f);
    const float normalGain = head.gain * (1.0f - head.touchMix);
    const auto& normalPhase = scratch ? head.beforeSeek : phase;
    if (normalGain >= 0.00001f) {
        readRing(inner, normalPhase[inner], fade_[512 - blend] * normalGain,
                 head.panLeft, head.panRight, left, right);
        if (blend > 0) {
            readRing(outer, normalPhase[outer], fade_[blend] * normalGain,
                     head.panLeft, head.panRight, left, right);
        }
    }
    const float scrubGain = head.gain * head.touchMix;
    if (scrubGain >= 0.00001f) {
        readScrubRing(head, inner, fade_[512 - blend] * scrubGain, left, right);
        if (blend > 0) readScrubRing(head, outer, fade_[blend] * scrubGain, left, right);
    }
}

void PersistentEngine::launchGrain(Head& head, const std::array<double, kNativeRingCount>& phase,
                                   int32_t length, float gain) const noexcept {
    auto& reader = head.grainReader;
    auto* slot = &reader.voices.front();
    for (auto& voice : reader.voices) {
        if (!voice.active()) {
            slot = &voice;
            break;
        }
        if (voice.length - voice.age < slot->length - slot->age) slot = &voice;
    }
    auto& voice = *slot;
    const auto& settings = head.grains;
    const int32_t inner = static_cast<int32_t>(head.radius);
    const int32_t outer = std::min(kNativeRingCount - 1, inner + 1);
    const int32_t blend = static_cast<int32_t>((head.radius - inner) * 512.0f);
    voice.inner = inner;
    voice.outer = outer;
    voice.innerGain = fade_[512 - blend] * gain;
    voice.outerGain = fade_[blend] * gain;
    voice.length = length;
    voice.age = 0;
    voice.windowScale = 511.0f / length;
    voice.window = settings.window;
    voice.left = voice.right = 1.0f;
    const float offset = (reader.random() * 2.0f - 1.0f) * settings.spray / 100.0f;
    int32_t direction = head.rate < 0.0f ? -1 : 1;
    if (settings.reverse > 0 && reader.random() * 100.0f < settings.reverse) direction = -direction;
    if (settings.spread > 0) {
        const float position = (reader.random() * 2.0f - 1.0f) * settings.spread / 100.0f;
        const auto pan = javaRound((position + 1.0f) * 256.0f);
        voice.left = fade_[512 - pan] * 1.41421356f;
        voice.right = fade_[pan] * 1.41421356f;
    }
    voice.a = wrap(phase[inner] + offset);
    voice.b = wrap(phase[outer] + offset);
    voice.advanceA = advance_[inner] * direction * settings.pitchRatio;
    voice.advanceB = advance_[outer] * direction * settings.pitchRatio;
}

void PersistentEngine::renderGrains(Head& head, const std::array<double, kNativeRingCount>& phase,
                                    int32_t length, int32_t interval, float grainGain, bool running,
                                    float& left, float& right) const noexcept {
    auto& reader = head.grainReader;
    if (reader.cuePending || (running && reader.remaining-- <= 0)) {
        launchGrain(head, phase, length, grainGain);
        const int32_t scatter = head.grains.scatter;
        const int32_t offset = scatter == 0 ? 0
                : javaRound((reader.random() * 2.0f - 1.0f) * interval * scatter * 0.0045f);
        reader.remaining = interval + offset - reader.timingOffset - 1;
        reader.timingOffset = offset;
        reader.cuePending = false;
        if (head.rate == 0.0f) reader.previewRemaining = length;
    }
    for (auto& voice : reader.voices) {
        if (!voice.active()) continue;
        if (head.gain >= 0.00001f) {
            const float weight = head.gain * grainWindow_[voice.window][static_cast<std::size_t>(
                    voice.age * voice.windowScale)];
            const float panLeft = head.panLeft * voice.left, panRight = head.panRight * voice.right;
            readRing(voice.inner, voice.a, weight * voice.innerGain, panLeft, panRight, left, right);
            if (voice.outerGain > 0.0f) {
                readRing(voice.outer, voice.b, weight * voice.outerGain, panLeft, panRight, left, right);
            }
        }
        voice.a = wrap(voice.a + voice.advanceA);
        voice.b = wrap(voice.b + voice.advanceB);
        ++voice.age;
    }
    if (reader.previewRemaining > 0) --reader.previewRemaining;
}

void PersistentEngine::render(float* output, int32_t frameCount, bool transport,
                              int32_t touchedHeads, const float* motion, uint32_t motionMask,
                              int32_t grainLimit, float* headTaps) noexcept {
    if ((output == nullptr && headTaps == nullptr) || frameCount <= 0) return;
    processCommands();
    if (headTaps != nullptr) {
        std::fill_n(headTaps, static_cast<std::size_t>(kNativeHeadCount * frameCount) * 2, 0.0f);
    }
    auto joinStart = join_;
    std::array<float, kNativeRingCount> joinStep{}, sourceStep{};
    for (int32_t ring = 0; ring < kNativeRingCount; ++ring) {
        if (const auto* sample = samples_[ring]) {
            join_[ring] = glide(join_[ring], joinTarget(*sample, joinMs_));
            advance_[ring] = sample->rate / static_cast<double>(outputRate_)
                    / (sample->frames - (join_[ring] + joinStart[ring]) * 0.5f);
            joinStep[ring] = (join_[ring] - joinStart[ring]) / frameCount;
        }
        sourceStep[ring] = (sourceTarget_[ring] - sourceGain_[ring]) / frameCount;
    }
    const float duckStart = seamDuck_;
    seamDuck_ = glide(seamDuck_, seamDuckTarget_);
    const float duckStep = (seamDuck_ - duckStart) / frameCount;

    struct GrainPlan { int32_t length, interval; float gain; };
    std::array<GrainPlan, kNativeHeadCount> plans{};
    for (int32_t index = 0; index < kNativeHeadCount; ++index) {
        const auto& settings = heads_[index].grains;
        const int32_t size = std::max(1, settings.size);
        const int32_t density = std::max(4, std::min(settings.density, grainLimit / size));
        const int32_t length = std::max(1, outputRate_ * size / 1000);
        const int32_t interval = std::max(1, outputRate_ / density);
        plans[index] = {length, interval, std::min(1.0f, 2.0f * interval / length)};
    }
    bool anySolo = false;
    for (const Head& head : heads_) anySolo |= head.solo;
    for (int32_t frame = 0; frame < frameCount; ++frame) {
        for (int32_t ring = 0; ring < kNativeRingCount; ++ring) {
            joinAtFrame_[ring] = joinStart[ring] + joinStep[ring] * frame;
            sourceAtFrame_[ring] = sourceGain_[ring] + sourceStep[ring] * frame;
        }
        seamDuckAtFrame_ = duckStart + duckStep * frame;
        float left = 0.0f;
        float right = 0.0f;
        for (int32_t index = 0; index < kNativeHeadCount; ++index) {
            Head& head = heads_[index];
            const bool touched = (touchedHeads & (1 << index)) != 0;
            if (!transport && !touched && !head.auditioning) continue;
            const bool audition = !transport || (head.rate == 0.0f
                    && (head.radialHeld || head.auditioning));
            if (frame == 0 && audition != head.auditioning) {
                head.auditioning = audition;
                head.touchMix = 0.0f;
                const bool cueAudition = head.grainReader.auditionCue;
                head.grainReader.reset();
                head.grainReader.auditionCue = cueAudition;
                if (audition) {
                    head.previewRadius = head.radialHeld ? head.manualRadius : head.radius;
                    head.previewPhase = head.phase;
                }
            }
            if (frame == 0) {
                auto& reader = head.grainReader;
                if (audition && reader.auditionCue && head.angularHeld && head.mode == kGrainsMode) {
                    reader.cue();
                    head.previewPhase.fill(reader.handAngle);
                }
                reader.auditionCue = false;
            }
            const uint32_t axes = motion == nullptr ? 0 : (motionMask >> (index * 2)) & 3;
            const int32_t motionPoint = (index * frameCount + frame) * 2;
            const float radiusTarget = (axes & 1) != 0 ? motion[motionPoint]
                    : audition ? head.previewRadius : head.manualRadius;
            head.radius += (radiusTarget - head.radius) * spatialSlew_;
            head.speed += (head.rate - head.speed) * clockSlew_;
            head.panLeft += (head.targetPanLeft - head.panLeft) * clockSlew_;
            head.panRight += (head.targetPanRight - head.panRight) * clockSlew_;
            auto& phase = audition ? head.previewPhase : head.phase;
            const bool moveAngle = (axes & 2) != 0;
            bool switching = head.mode != head.targetMode;
            if (switching && head.gain < 0.0005f) {
                head.mode = head.targetMode;
                head.grainReader.reset();
                head.touchMix = 0.0f;
                switching = false;
            }
            const bool loop = head.mode == kLoopMode;
            const bool grains = head.mode == kGrainsMode;
            const bool scratch = loop && (head.angularHeld || moveAngle);
            if (scratch && !head.scrubbing && !head.angularHeld) beginScrub(head);
            head.scrubbing = scratch;
            if (moveAngle) {
                if (loop) targetMotionScrub(head, motion[motionPoint + 1]);
                else if (grains && !head.grainReader.cuePending) head.phase.fill(motion[motionPoint + 1]);
            }
            const bool enabled = !head.muted && (!anySolo || head.solo);
            const bool running = audition || head.rate != 0.0f || head.angularHeld;
            const bool grainPreview = grains && (head.grainReader.cuePending
                    || head.grainReader.previewRemaining > 0);
            const bool sounding = audition ? touched : running || scratch || grainPreview;
            const float targetGain = enabled && !switching && sounding ? head.level : 0.0f;
            head.gain += (targetGain - head.gain) * clockSlew_;
            float headLeft = 0.0f, headRight = 0.0f;
            float& renderLeft = headTaps != nullptr ? headLeft : left;
            float& renderRight = headTaps != nullptr ? headRight : right;
            if (loop) {
                updateScrub(head, scratch);
                if (scratch) {
                    phase.fill(head.scrubPhase);
                    if (audition) head.phase.fill(head.scrubPhase);
                }
                renderLoop(head, phase, scratch, renderLeft, renderRight);
            } else if (grains) {
                const auto& plan = plans[index];
                renderGrains(head, phase, plan.length, plan.interval, plan.gain, running,
                             renderLeft, renderRight);
            }
            if (headTaps != nullptr) {
                // Java's effects use float samples in PCM16 units before the output limiter.
                headTaps[motionPoint] = headLeft * 32768.0f;
                headTaps[motionPoint + 1] = headRight * 32768.0f;
            }
            const bool advanceClock = (loop ? transport : grains && !head.grains.freeze)
                    && !scratch && !moveAngle && (audition || !head.angularHeld);
            if (advanceClock || scratch) {
                const double speed = loop && !transport ? 0.0
                        : audition && head.rate == 0.0f ? 1.0 : head.speed;
                for (int32_t ring = 0; ring < kNativeRingCount; ++ring) {
                    const double step = advance_[ring] * speed;
                    if (scratch) {
                        head.beforeSeek[ring] = wrap(head.beforeSeek[ring] + step);
                    } else {
                        phase[ring] = wrap(phase[ring] + step);
                    }
                }
            }
        }
        if (output == nullptr) continue;
        outputGain_ += (outputTarget_ - outputGain_) * clockSlew_;
        left *= outputGain_;
        right *= outputGain_;
        const float peak = std::max(std::abs(left), std::abs(right));
        constexpr float ceiling = 29204.0f / 32768.0f;
        const float limit = peak > ceiling ? ceiling / peak : 1.0f;
        limiterGain_ = std::min(limit,
                limiterGain_ + (1.0f - limiterGain_) * limiterRelease_);
        output[frame * 2] = left * limiterGain_;
        output[frame * 2 + 1] = right * limiterGain_;
    }
    sourceGain_ = sourceTarget_;
    for (int32_t index = 0; index < kNativeHeadCount; ++index) {
        Head& head = heads_[index];
        if (head.auditioning && (touchedHeads & (1 << index)) == 0 && head.gain < 0.0001f) {
            head.auditioning = false;
            head.gain = head.touchMix = 0.0f;
            head.grainReader.reset();
        }
    }
    callbackCount_.fetch_add(1, std::memory_order_relaxed);
    frameCount_.fetch_add(frameCount, std::memory_order_relaxed);
}

int32_t PersistentEngine::copyHeadState(int32_t index, HeadState& state) const noexcept {
    const Head& head = heads_[index];
    const GrainReader& reader = head.grainReader;
    if (head.mode != head.targetMode || head.auditioning || head.angularHeld
            || head.radialHeld || head.rate == 0.0f) return 0;
    if (head.mode == kLoopMode) {
        if (head.scrubbing || head.touchMix != 0.0f || head.scrubHoldFrames != 0) return 0;
    } else if (head.mode != kGrainsMode || reader.cuePending || reader.previewRemaining != 0) {
        return 0;
    }

    // Keep the layout in sync with Session.restoreHead and NoutPlayback.restoreGrains.
    std::copy(head.phase.begin(), head.phase.end(), state.begin());
    double* cursor = state.data() + kNativeRingCount;
    *cursor++ = head.radius;
    *cursor++ = head.speed;
    *cursor++ = head.gain;
    *cursor++ = head.panLeft;
    *cursor++ = head.panRight;
    if (head.mode == kLoopMode) return kHeadStateFields;
    *cursor++ = reader.rng;
    *cursor++ = reader.remaining;
    *cursor++ = reader.timingOffset;
    for (const GrainVoice& voice : reader.voices) {
        if (voice.active()) {
            const std::array<double, kGrainVoiceFields> values = {
                static_cast<double>(voice.length), static_cast<double>(voice.age),
                static_cast<double>(voice.inner), static_cast<double>(voice.outer),
                voice.innerGain, voice.outerGain, voice.windowScale, voice.left, voice.right,
                voice.a, voice.b, voice.advanceA, voice.advanceB, static_cast<double>(voice.window)
            };
            std::copy(values.begin(), values.end(), cursor);
        } else {
            *cursor = 0.0;
        }
        cursor += kGrainVoiceFields;
    }
    return static_cast<int32_t>(state.size());
}

int32_t PersistentEngine::collectRetired() noexcept {
    int32_t count = 0;
    ImmutableSample* sample = nullptr;
    while (retired_.popIf(sample, [](const ImmutableSample* retired) {
        return retired->readers.load(std::memory_order_acquire) == 0;
    })) {
        delete sample;
        retirementCredits_.fetch_add(1, std::memory_order_release);
        ++count;
    }
    return count;
}

int32_t PersistentEngine::droppedCommands() const noexcept {
    return droppedCommands_.load(std::memory_order_relaxed);
}

int32_t PersistentEngine::retirementOverflow() const noexcept {
    return retirementOverflow_.load(std::memory_order_relaxed);
}

int64_t PersistentEngine::callbackCount() const noexcept {
    return callbackCount_.load(std::memory_order_relaxed);
}

int64_t PersistentEngine::frameCount() const noexcept {
    return frameCount_.load(std::memory_order_relaxed);
}

EngineLifecycleResult runEngineLifecycleProbe() {
    PersistentEngine engine(48000);
    for (int32_t ring = 0; ring < kNativeRingCount; ++ring) {
        engine.installSample(ring, probeSample(110.0f + ring * 73.0f));
    }
    engine.setOutputGain(0.7f);
    engine.setHeadMixer(0, 0.8f, 0.0f, false, false);
    engine.setHeadPosition(0, 0.35f, 0.18f);
    engine.setHeadRate(0, 1.0f);
    engine.setHeadMode(0, 0, 0);

    std::array<float, 512> output{};
    engine.render(output.data(), 256, true, 0);
    engine.installSample(0, probeSample(523.25f));
    engine.setHeadScrub(0, 0.35f, 0.73f, -0.31f, true, true, false, true, false, true);
    engine.render(output.data(), 256, true, 1);

    EngineLifecycleResult result;
    result.retired = engine.collectRetired();
    result.dropped = engine.droppedCommands();
    result.retirementOverflow = engine.retirementOverflow();
    result.callbacks = engine.callbackCount();
    result.frames = engine.frameCount();
    for (float value : output) {
        const int32_t quantized = static_cast<int32_t>(std::lround(value * 1000000.0f));
        result.audible |= quantized != 0;
        result.checksum = result.checksum * 1099511628211ULL
                ^ static_cast<uint32_t>(quantized);
    }
    return result;
}

}  // namespace nout
