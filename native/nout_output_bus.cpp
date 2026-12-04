#include "nout_output_bus.h"

#include <algorithm>
#include <cmath>

namespace nout {
namespace {

constexpr float kPcmScale = 32768.0f;
constexpr float kCeiling = 29204.0f;
constexpr int32_t kPlate = 1;
constexpr double kPi = 3.14159265358979323846;

float smoothing(int32_t rate, int32_t milliseconds) noexcept {
    return static_cast<float>(-std::expm1(-1000.0 / (rate * milliseconds)));
}

float cutoff(int32_t rate, int32_t frequency) noexcept {
    return static_cast<float>(-std::expm1(-2 * kPi * std::min<double>(frequency, rate * .44) / rate));
}

float glide(float from, float to, float step) noexcept {
    return std::abs(to - from) < .0001f ? to : from + (to - from) * step;
}

float bound(float value) noexcept {
    return std::clamp(value, -98304.0f, 98304.0f);
}

int16_t roundPcm(float value) noexcept {
    // Match Math.round(float), including negative half steps, without rounding the addition.
    return static_cast<int16_t>(std::floor(static_cast<double>(value) + .5));
}

}  // namespace

void OutputBus::StereoDelay::prepare(int32_t sampleRate, int32_t maxMilliseconds) {
    rate = sampleRate;
    frames = rate * maxMilliseconds / 1000 + 2;
    buffer.resize(frames * 2);
    fadeFrames = std::max(1, rate * 12 / 1000);
    fadeStep = 1.0f / fadeFrames;
    smooth = smoothing(rate, 9);
    fieldStep = .19f / rate;
    quiet();
}

void OutputBus::StereoDelay::configure(int32_t milliseconds, float gain, float stereo) noexcept {
    desired = std::clamp(rate * milliseconds / 1000, 0, frames - 1);
    targetFeedback = gain;
    targetCross = stereo;
}

void OutputBus::StereoDelay::prime() noexcept {
    oldTap = tap = desired;
    feedback = targetFeedback;
    cross = targetCross;
    field = targetField;
    spread = targetSpread;
    move = targetMove;
    fade = 0;
}

void OutputBus::StereoDelay::quiet() noexcept {
    std::fill(buffer.begin(), buffer.end(), 0.0f);
    write = 0;
    fieldPhase = 0;
    prime();
}

int32_t OutputBus::StereoDelay::at(int32_t gap) const noexcept {
    const int32_t index = write - gap;
    return (index < 0 ? index + frames : index) * 2;
}

void OutputBus::StereoDelay::tick(float inL, float inR) noexcept {
    if (fade == 0 && desired != tap) {
        oldTap = tap;
        tap = desired;
        fade = fadeFrames;
    }
    int32_t index = at(tap);
    left = tap == 0 ? inL : buffer[index];
    right = tap == 0 ? inR : buffer[index + 1];
    float baseGap = static_cast<float>(tap);
    if (fade > 0) {
        index = at(oldTap);
        const float ratio = fade-- * fadeStep;
        baseGap += (oldTap - tap) * ratio;
        left += ((oldTap == 0 ? inL : buffer[index]) - left) * ratio;
        right += ((oldTap == 0 ? inR : buffer[index + 1]) - right) * ratio;
    }
    if (targetField != 0 || field != 0) mixField(baseGap);
    feedback = glide(feedback, targetFeedback, smooth);
    cross = glide(cross, targetCross, smooth);
    buffer[2 * write] = bound(inL + (left + (right - left) * cross) * feedback);
    buffer[2 * write + 1] = bound(inR + (right + (left - right) * cross) * feedback);
    if (++write == frames) write = 0;
}

void OutputBus::StereoDelay::mixField(float baseGap) noexcept {
    field = glide(field, targetField, smooth);
    spread = glide(spread, targetSpread, smooth);
    move = glide(move, targetMove, smooth);
    float sumL = 0, sumR = 0;
    for (int32_t index = 0; index < 4; ++index) {
        const float gap = std::min(static_cast<float>(frames - 1), baseGap * (1 + index * spread));
        const auto whole = static_cast<int32_t>(gap);
        const float fraction = gap - whole;
        const int32_t a = at(whole);
        const int32_t b = fraction == 0 ? a : at(whole + 1);
        float panPhase = fieldPhase + index * .25f;
        if (panPhase >= 1) panPhase -= 1;
        const float pan = (index % 2 == 0 ? -1 : 1) * spread * .55f
                + (1 - 4 * std::abs(panPhase - .5f)) * move * .45f;
        sumL += (buffer[a] + (buffer[b] - buffer[a]) * fraction) * (1 - std::max(0.0f, pan));
        sumR += (buffer[a + 1] + (buffer[b + 1] - buffer[a + 1]) * fraction) * (1 + std::min(0.0f, pan));
    }
    left += (sumL * .25f - left) * field;
    right += (sumR * .25f - right) * field;
    fieldPhase += fieldStep;
    if (fieldPhase >= 1) fieldPhase -= 1;
}

void OutputBus::Reverb::Line::reset(int32_t frames) noexcept {
    length = std::max(1, frames);
    position = 0;
    low = 0;
    std::fill(buffer.begin(), buffer.end(), 0.0f);
}

void OutputBus::Reverb::Line::setFeedback(int32_t rate, int32_t decay) noexcept {
    feedback = .5f * static_cast<float>(std::pow(.001, length / (rate * std::max(.2, decay * .1))));
}

float OutputBus::Reverb::Line::filter(float coefficient) noexcept {
    low += (buffer[position] - low) * coefficient;
    return low;
}

void OutputBus::Reverb::Line::write(float signal) noexcept {
    buffer[position] = signal;
    if (++position == length) position = 0;
}

float OutputBus::Reverb::Line::diffuse(float signal, float gain) noexcept {
    const float old = buffer[position];
    const float next = signal + gain * old;
    write(next);
    return old - gain * next;
}

void OutputBus::Reverb::prepare(int32_t sampleRate, int32_t choice) {
    rate = sampleRate;
    for (Line& line : tank) line.buffer.resize(rate * 90 / 1000 + 2);
    for (Line& line : allpass) line.buffer.resize(rate * 90 / 1000 + 2);
    pre.prepare(rate, 200);
    fadeStep = 100.0f / rate;
    dcStep = cutoff(rate, 20);
    requested = choice;
    reset(choice);
}

void OutputBus::Reverb::configure(int32_t choice, int32_t secondsTenths,
                                  int32_t preMs, int32_t frequency) noexcept {
    requested = choice;
    decay = secondsTenths;
    if (frequency != damping) {
        damping = frequency;
        dampTarget = cutoff(rate, damping);
    }
    pre.configure(preMs, 0, 0);
    setDecay();
}

void OutputBus::Reverb::prime() noexcept {
    pre.prime();
    fade = 1;
    damp = dampTarget;
}

void OutputBus::Reverb::quiet() noexcept {
    pre.quiet();
    reset(requested);
    prime();
}

void OutputBus::Reverb::reset(int32_t choice) noexcept {
    constexpr std::array<int32_t, 4> room{29, 37, 43, 53}, plate{49, 61, 71, 89};
    constexpr std::array<int32_t, 4> diffusion{5, 9, 7, 11};
    algorithm = choice;
    const auto& times = choice == kPlate ? plate : room;
    for (size_t index = 0; index < tank.size(); ++index) {
        tank[index].reset(rate * times[index] / 1000);
        allpass[index].reset(rate * diffusion[index] / 1000);
    }
    dcL = dcR = 0;
    setDecay();
}

void OutputBus::Reverb::setDecay() noexcept {
    for (Line& line : tank) line.setFeedback(rate, decay);
}

void OutputBus::Reverb::tick(float inL, float inR) noexcept {
    if (requested != algorithm) {
        fade = std::max(0.0f, fade - fadeStep);
        if (fade == 0) reset(requested);
    } else {
        fade = std::min(1.0f, fade + fadeStep);
    }
    dcL += (inL - dcL) * dcStep;
    dcR += (inR - dcR) * dcStep;
    pre.tick(inL - dcL, inR - dcR);
    float l = pre.left, r = pre.right;
    if (algorithm == kPlate) {
        l = allpass[1].diffuse(allpass[0].diffuse(l, .68f), .57f);
        r = allpass[3].diffuse(allpass[2].diffuse(r, .68f), .57f);
    }
    damp += (dampTarget - damp) * .003f;
    const float p = tank[0].filter(damp), q = tank[1].filter(damp);
    const float s = tank[2].filter(damp), t = tank[3].filter(damp);
    const float pq = p + q, st = s + t, pd = p - q, sd = s - t;
    tank[0].write(bound(l * .46f + (pq + st) * tank[0].feedback));
    tank[1].write(bound(r * .46f + (pd + sd) * tank[1].feedback));
    tank[2].write(bound(r * .38f + (pq - st) * tank[2].feedback));
    tank[3].write(bound(-l * .38f + (pd - sd) * tank[3].feedback));
    left = (p + s - t) * .43f * fade;
    right = (q + t - s) * .43f * fade;
}

void OutputBus::prepare(int32_t rate, const OutputSettings& settings, float gain) {
    rate_ = rate;
    slew_ = smoothing(rate, 9);
    delay_.prepare(rate, 4 * 750);
    reverb_.prepare(rate, settings.algorithm);
    delayTail_ = reverbTail_ = 0;
    delayPeak_ = reverbPeak_ = 0;
    delayReturn_ = settings.delayReturn * .01f;
    reverbReturn_ = settings.reverbReturn * .01f;
    for (int32_t head = 0; head < kNativeHeadCount; ++head) {
        delayGain_[head] = settings.delay[head] * .01f;
        reverbGain_[head] = settings.reverb[head] * .01f;
    }
    configure(settings);
    delay_.prime();
    reverb_.prime();
    gain_ = gain;
    gainSlew_ = 220.0f / rate;
    limiterGain_ = 1;
    limiterRelease_ = static_cast<float>(1 - std::exp(-1.0 / (rate * .060)));
    meterFrames_ = 0;
    meterEnergy_ = 0;
    meterPeak_ = outputPeak_ = outputRms_ = 0;
}

void OutputBus::configure(const OutputSettings& settings) noexcept {
    const OutputSettings prior = settings_;
    settings_ = settings;
    delay_.configure(settings.delayTime, settings.feedback * .01f, settings.pingPong * .01f);
    delay_.targetField = settings.delayField ? 1 : 0;
    delay_.targetSpread = settings.delaySpread * .01f;
    delay_.targetMove = settings.delayMotion * .01f;
    reverb_.configure(settings.algorithm, settings.decay, settings.predelay, settings.damping);
    const double repeats = settings.feedback <= 0 ? 1 : 1 + std::log(.001) / std::log(settings.feedback * .01);
    const float lastTap = settings.delayField ? 1 + settings.delaySpread * .03f : 1;
    delayMemory_ = std::max(1, static_cast<int32_t>(std::ceil(
            rate_ * settings.delayTime * .001 * lastTap * repeats / kOutputFrames)));
    reverbMemory_ = std::max(1, static_cast<int32_t>(std::ceil(rate_
            * (settings.decay * .1 + settings.predelay * .001 + .2) / kOutputFrames)));
    if (delayTail_ > 0 && (prior.delayTime != settings.delayTime || prior.feedback != settings.feedback
            || prior.delayField != settings.delayField || prior.delaySpread != settings.delaySpread)) {
        delayTail_ = std::max(delayTail_, delayMemory_);
    }
    if (reverbTail_ > 0 && (prior.decay != settings.decay || prior.predelay != settings.predelay)) {
        reverbTail_ = std::max(reverbTail_, reverbMemory_);
    }
}

void OutputBus::clearTails() noexcept {
    delay_.quiet();
    reverb_.quiet();
    delayTail_ = reverbTail_ = 0;
    delayPeak_ = reverbPeak_ = 0;
}

void OutputBus::mixHeads(const HeadSources& heads) noexcept {
    dry_.fill(0);
    for (int32_t head = 0; head < kNativeHeadCount; ++head) {
        const float* source = heads[head];
        if (source == nullptr) continue;
        float d = delayGain_[head], r = reverbGain_[head];
        const float nextD = settings_.delay[head] * .01f, nextR = settings_.reverb[head] * .01f;
        float peakD = 0, peakR = 0;
        for (int32_t sample = 0; sample < kOutputSamples; sample += 2) {
            const float left = source[sample], right = source[sample + 1];
            dry_[sample] += left;
            dry_[sample + 1] += right;
            const float peak = std::max(std::abs(left), std::abs(right));
            if (d != 0 || nextD != 0) {
                d = glide(d, nextD, slew_);
                delayInput_[sample] += left * d;
                delayInput_[sample + 1] += right * d;
                peakD = std::max(peakD, peak * d);
            }
            if (r != 0 || nextR != 0) {
                r = glide(r, nextR, slew_);
                reverbInput_[sample] += left * r;
                reverbInput_[sample + 1] += right * r;
                peakR = std::max(peakR, peak * r);
            }
        }
        delayGain_[head] = d;
        reverbGain_[head] = r;
        if (peakD > .5f) delayTail_ = std::max(delayTail_, delayMemory_);
        if (peakR > .5f) reverbTail_ = std::max(reverbTail_, reverbMemory_);
    }
}

int32_t OutputBus::render(const HeadSources& heads, float targetGain, int16_t* pcm,
                          std::array<float, 4>& meters) noexcept {
    bool haveDelay = delayTail_ > 0, haveReverb = reverbTail_ > 0;
    for (int32_t head = 0; head < kNativeHeadCount; ++head) {
        haveDelay |= settings_.delay[head] > 0 || delayGain_[head] > 0;
        haveReverb |= settings_.reverb[head] > 0 || reverbGain_[head] > 0;
    }
    if (haveDelay) delayInput_.fill(0);
    if (haveReverb) reverbInput_.fill(0);
    mixHeads(heads);
    float peakDelay = 0, peakReverb = 0;
    const float nextDelay = settings_.delayReturn * .01f, nextReverb = settings_.reverbReturn * .01f;
    for (int32_t sample = 0; sample < kOutputSamples; sample += 2) {
        float left = dry_[sample], right = dry_[sample + 1];
        if (haveDelay) {
            delay_.tick(delayInput_[sample], delayInput_[sample + 1]);
            delayReturn_ = glide(delayReturn_, nextDelay, slew_);
            const float l = delay_.left * delayReturn_, r = delay_.right * delayReturn_;
            left += l;
            right += r;
            peakDelay = std::max(peakDelay, std::max(std::abs(l), std::abs(r)));
        }
        if (haveReverb) {
            reverb_.tick(reverbInput_[sample], reverbInput_[sample + 1]);
            reverbReturn_ = glide(reverbReturn_, nextReverb, slew_);
            const float l = reverb_.left * reverbReturn_, r = reverb_.right * reverbReturn_;
            left += l;
            right += r;
            peakReverb = std::max(peakReverb, std::max(std::abs(l), std::abs(r)));
        }
        gain_ += (targetGain - gain_) * gainSlew_;
        left *= gain_;
        right *= gain_;
        const float peak = std::max(std::abs(left), std::abs(right));
        const float limit = peak > kCeiling ? kCeiling / peak : 1;
        limiterGain_ = std::min(limit, limiterGain_ + (1 - limiterGain_) * limiterRelease_);
        left *= limiterGain_;
        right *= limiterGain_;
        pcm[sample] = roundPcm(left);
        pcm[sample + 1] = roundPcm(right);
        meterPeak_ = std::max(meterPeak_, peak * limiterGain_);
        meterEnergy_ += static_cast<double>(left) * left + static_cast<double>(right) * right;
    }
    if (haveDelay || haveReverb) {
        delayPeak_ = std::max(peakDelay / kPcmScale, delayPeak_ * .93f);
        reverbPeak_ = std::max(peakReverb / kPcmScale, reverbPeak_ * .93f);
        if (delayTail_ > 0 && --delayTail_ == 0) delay_.quiet();
        if (reverbTail_ > 0 && --reverbTail_ == 0) reverb_.quiet();
    } else {
        delayPeak_ = reverbPeak_ = 0;
    }
    meterFrames_ += kOutputFrames;
    if (meterFrames_ >= rate_ / 8) {
        outputPeak_ = meterPeak_ / kPcmScale;
        outputRms_ = static_cast<float>(std::sqrt(meterEnergy_ / (2 * meterFrames_)) / kPcmScale);
        meterFrames_ = 0;
        meterEnergy_ = 0;
        meterPeak_ = 0;
    }
    meters = {outputPeak_, outputRms_, delayPeak_, reverbPeak_};
    return (delayTail_ > 0 ? 1 : 0) | (reverbTail_ > 0 ? 2 : 0);
}

}  // namespace nout
