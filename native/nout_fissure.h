#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>

#include "s3g/structural_failure.h"

namespace nout::readers {

/** One Fissure object with its own material body, fatigue state, and causal audio history. */
class Fissure final {
public:
    void configure(int rate, int generation, unsigned head, const std::array<int32_t, 10>& settings) noexcept {
        const bool fresh = rate_ != rate || generation_ != generation;
        if (fresh) {
            rate_ = rate;
            generation_ = generation;
            seed_ = 1979u ^ ((head + 1u) * 0x9e3779b9u) ^ (static_cast<uint32_t>(generation) * 0x85ebca6bu);
            failure_.prepare(rate_, seed_);
            body_.fill({});
            clear();
            left = right = meter_ = fade_ = 0;
            dcPole_ = pole(19.f);
            controlSlew_ = 1 - pole(19.f);
        }
        material_ = std::clamp(settings[0], 0, 2);
        pressure_ = settings[1] * .01f;
        mass_ = settings[2] * .01f;
        edge_ = settings[3] * .01f;
        decay_ = settings[4] * .01f;
        memory_ = settings[5] * .01f;
        hitDecay_ = std::exp(-1.f / (rate_ * (.009f + mass_ * .04f)));
        energyDecay_ = std::exp(-1.f / (rate_ * (.22f + decay_ * 1.25f)));
        constexpr std::array<std::array<float, 3>, 3> ratios{{
                {1.f, 2.37f, 4.61f}, {1.f, 2.04f, 6.83f}, {1.f, 3.85f, 7.27f}}};
        constexpr std::array<float, 3> roots{197.f, 125.f, 358.f};
        const float root = roots[material_] * std::exp2((.5f - mass_) * 2.6f);
        for (size_t i = 0; i < body_.size(); ++i) {
            const float duration = (.035f + 1.38f * decay_ * decay_) * (1.f - .21f * i);
            const float damping = std::exp(-1.f / (rate_ * duration));
            const float phase = Tau * root * ratios[material_][i] / rate_;
            body_[i].tune(damping * std::cos(phase), damping * std::sin(phase), fresh);
        }
    }

    void tick(float ring, float angle, float motion, int event) noexcept {
        if (event & 2) clear();
        const bool fracture = (event & 4) != 0;
        if ((event & 1) || fracture) excite(fracture);
        else if (awake_ && motion > .34f && lastMotion_ <= .34f) {
            hit_ = std::max(hit_, .46f);
            failure_.excite(.35f);
        }
        lastMotion_ = motion;
        if (!awake_) {
            publish(0, 0);
            return;
        }

        const float position = angle < 0 ? .5f : 1.f - 2.f * std::abs(angle - .5f);
        const float feel = std::clamp(pressure_ + (position - .5f) * .56f + motion * .25f, 0.f, 1.f);
        load_ += (feel - load_) * controlSlew_;
        energy_ = std::max(energy_ * energyDecay_, .82f * motion);
        hit_ *= hitDecay_;

        s3g::StructuralFailureParams params;
        const float force = std::max(energy_, std::max(0.f, (load_ - .62f) * 1.9f));
        params.drive = std::min(1.f, (.08f + load_ * load_ * .87f) * force + .44f * hit_);
        params.motion = std::clamp(.30f * edge_ + .65f * motion, 0.f, 1.f);
        params.hierarchy = std::clamp(ring / 3.f, 0.f, 1.f);
        params.stiffness = .24f + edge_ * .63f;
        params.toughness = .25f + decay_ * .50f;
        params.damage = load_ * load_;
        params.highDetail = edge_;
        params.consequence = .30f + edge_ * .54f;
        params.mass = mass_;
        params.mode = material_ == 0 ? s3g::StructuralConsequence::PlateRupture
                                     : s3g::StructuralConsequence::HingeFall;
        const auto structure = failure_.process(params);
        if (structure.consequenceTriggered && remaining_ == 0) snag();
        const float crack = structure.crack * .52f + structure.snap * .58f + structure.rupture * .46f;
        const float flex = structure.flex * .38f + structure.fall * .32f + structure.impact * .58f;

        random_ ^= random_ << 13;
        random_ ^= random_ >> 17;
        random_ ^= random_ << 5;
        const float noise = static_cast<float>(random_ >> 8) * (1.f / 8388608.f) - 1.f;
        const float impulse = .071f * hit_ * noise + .011f * flex;
        const float hard = (.009f + edge_ * .018f) * crack + .032f * hit_ * noise;
        const float low = body_[0].tick(impulse, controlSlew_);
        const float mid = body_[1].tick(.68f * impulse + .59f * hard, controlSlew_);
        const float high = body_[2].tick(hard, controlSlew_);
        const float sourceL = .72f * low + .27f * mid + .64f * high + .74f * flex + .68f * crack;
        const float sourceR = .63f * low + .62f * mid + .26f * high + .76f * flex - .37f * crack;
        history_[write_] = (sourceL + sourceR) * .5f;
        write_ = (write_ + 1) & Mask;
        valid_ = std::min(Capacity, valid_ + 1);

        float fragment = 0, cut = 0;
        if (remaining_ > 0) {
            const float t = 1.f - remaining_ / static_cast<float>(span_);
            cut = 4.f * t * (1.f - t);
            fragment = history_[read_] * cut;
            read_ = (read_ - ((remaining_ & 1) ? 1 : 0)) & Mask;
            --remaining_;
        }
        const float live = 1.f - cut * memory_ * .86f;
        const float replay = fragment * memory_ * 1.24f;
        leftDc_ = sourceL * live + replay - previousL_ + leftDc_ * dcPole_;
        rightDc_ = sourceR * live - replay * .74f - previousR_ + rightDc_ * dcPole_;
        previousL_ = sourceL * live + replay;
        previousR_ = sourceR * live - replay * .74f;
        publish(leftDc_, rightDc_);
        if (energy_ < .0004f && force < .0004f && meter_ < .0007f && structure.activity < .0004f) {
            awake_ = false;
        }
    }

    int meter() const noexcept { return static_cast<int>(255.f * std::min(1.f, meter_)); }
    float left = 0, right = 0;

private:
    static constexpr float Tau = 6.28318530718f;
    static constexpr int Capacity = 1 << 15;
    static constexpr unsigned Mask = Capacity - 1;
    struct Mode {
        float x = 0, y = 0, c = 0, s = 0, targetC = 0, targetS = 0;

        void tune(float cosine, float sine, bool fresh) noexcept {
            targetC = cosine;
            targetS = sine;
            if (fresh) { c = cosine; s = sine; }
        }

        float tick(float input, float slew) noexcept {
            c += (targetC - c) * slew;
            s += (targetS - s) * slew;
            const float nextX = c * x - s * y + input;
            y = s * x + c * y;
            x = nextX;
            return y;
        }
    };

    float pole(float hz) const noexcept { return std::exp(-Tau * hz / rate_); }

    void clear() noexcept {
        failure_.reset(seed_);
        random_ = seed_ ? seed_ : 1u;
        for (auto& mode : body_) mode.x = mode.y = 0;
        previousL_ = previousR_ = leftDc_ = rightDc_ = 0;
        valid_ = remaining_ = 0;
        energy_ = hit_ = load_ = lastMotion_ = 0;
        awake_ = false;
        tailL_ = left;
        tailR_ = right;
        fade_ = 1;
    }

    void excite(bool fracture) noexcept {
        if (!awake_) load_ = pressure_;
        awake_ = true;
        energy_ = 1;
        hit_ = fracture ? .72f : 1.f;
        for (size_t i = 0; i < body_.size(); ++i) {
            constexpr std::array<float, 3> strike{.47f, -.29f, .24f};
            body_[i].x = std::clamp(body_[i].x + strike[i] * (fracture ? .58f : 1.f), -1.6f, 1.6f);
        }
        failure_.excite(fracture ? 1.f : .61f, fracture);
        if (fracture) snag();
    }

    void snag() noexcept {
        if (memory_ < .001f || valid_ < rate_ / 50) return;
        const int delay = std::min(valid_ / 3, static_cast<int>(rate_ * (.010f + .080f * memory_)));
        const int readable = std::min(2 * (valid_ - delay - 1), 2 * (Capacity - delay - 2) / 3);
        span_ = std::min(readable, static_cast<int>(rate_ * (.025f + .155f * memory_)));
        read_ = (write_ - delay - 1) & Mask;
        remaining_ = span_;
    }

    void publish(float l, float r) noexcept {
        const float gain = .96f;
        left = gain * l / (1.f + 1.2f * std::abs(l)) + fade_ * tailL_;
        right = gain * r / (1.f + 1.2f * std::abs(r)) + fade_ * tailR_;
        fade_ = std::max(0.f, fade_ - 168.f / rate_);
        meter_ += (std::max(std::abs(left), std::abs(right)) - meter_) * .018f;
    }

    s3g::StructuralFailureModel failure_;
    std::array<Mode, 3> body_{};
    std::array<float, Capacity> history_;
    unsigned write_ = 0, read_ = 0;
    uint32_t seed_ = 1, random_ = 1;
    int rate_ = 0, generation_ = 0, material_ = 0, span_ = 0, remaining_ = 0, valid_ = 0;
    bool awake_ = false;
    float pressure_ = 0, mass_ = 0, edge_ = 0, decay_ = 0, memory_ = 0;
    float dcPole_ = 0, controlSlew_ = 0, hitDecay_ = 0, energyDecay_ = 0;
    float previousL_ = 0, previousR_ = 0, leftDc_ = 0, rightDc_ = 0;
    float tailL_ = 0, tailR_ = 0, fade_ = 0, meter_ = 0;
    float energy_ = 0, hit_ = 0, load_ = 0, lastMotion_ = 0;
};

}  // namespace nout::readers
