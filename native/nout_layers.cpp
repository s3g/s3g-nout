#include "nout_layers.h"

#include "nout_layer_blur.h"
#include "nout_layer_pitch.h"

namespace nout {
namespace layers {

float smooth(float phase) {
    const float u = std::clamp(phase, 0.0f, 1.0f);
    return u * u * (3 - 2 * u);
}

float approach(float current, float target, float smoothing) {
    return std::abs(current - target) < .0001f ? target : current + (target - current) * smoothing;
}

struct Slot {
    LayerCorner patch;
    float g = 0, damping = 0, drive = 0;
    int response = 0, window = 0, repeats = 0;
    float gate = 0, rotarySpeed = 0, depth = 0, width = 0, ramp = 0, crossover = 0, rate = 0;
    LayerPitch::Parameters pitch;
    BlurParameters blur;

    void configure(const LayerCorner& corner, int sampleRate) {
        const auto& v = corner.values;
        patch = corner;
        rate = sampleRate;
        if (corner.effect == LayerEffect::STUTTER || corner.effect == LayerEffect::RERUN) {
            const bool stutter = corner.effect == LayerEffect::STUTTER;
            window = sampleRate * v[0] / 1000;
            repeats = stutter ? 8 : v[1];
            gate = stutter ? v[1] * .01f : 1;
        }
        switch (corner.effect) {
            case LayerEffect::FILTER:
                g = static_cast<float>(std::tan(kPi * std::min(rate * .38f, static_cast<float>(25 * std::pow(720, v[0] / 1000.0))) / rate));
                damping = 1.75f - .0156f * v[1];
                response = v[2];
                drive = v[3] * .01f;
                break;
            case LayerEffect::ROTARY:
                rotarySpeed = v[0] * .01f / rate;
                depth = v[1] * .01f;
                width = v[2] * .01f;
                ramp = (float) -std::expm1(-1000.0 / (rate * v[3]));
                crossover = (float) -std::expm1(-2 * kPi * 800 / rate);
                break;
            case LayerEffect::PITCH:
                pitch.configure(v, sampleRate);
                break;
            case LayerEffect::BLUR: {
                blur.smear = v[0] * .01f;
                float persistence = v[1] * .01f;
                blur.decay = static_cast<float>(std::exp(-LayerBlur::HOP * LayerBlur::DOWNSAMPLE
                        / (rate * (.05 + 2.4 * persistence * persistence))));
                blur.tone = (v[2] - 50) * .018f;
                break;
            }
            default:
                break;
        }
    }
};

struct History;

struct Repeat {
    int age = 0, cycle = 0, start = 0, outgoing = 0, length = 0;
    float open = 0, edge = 0, edgeStep = 0, seamStep = 0;
    bool captured = false, rejoining = false;

    void reset();
    void mix(History& history, int desired, int repeats, bool gated, float width, float weight);
    void advance(int span);
};

struct ToneVoice {
    float s1L = 0, s2L = 0, s1R = 0, s2R = 0;
    float g = 0, damping = 0;
    bool filterStarted = false;
    float hornRate = 0, drumRate = 0, horn = 0, drum = 0;
    float hornLowL = 0, hornLowR = 0, drumLowL = 0, drumLowR = 0;
    LayerPitch pitch;

    void reset();
    void filter(History& in, const Slot& p, float weight);
    void rotary(History& in, const Slot& p, float weight);
};

struct LayerVoice {
    Repeat repeat;
    ToneVoice tone;
    LayerBlur blur;
    int brakeAge = 0, brakeFrames = 0, recoveryFrames = 0;
    float brakeReverse = 0, brakeStep = 0, recoveryStep = 0;
    double brakePosition = 0;
    bool awake = false;

    void prepare(int rate, int lane) {
        tone.pitch.setLane(lane);
        tone.pitch.prepare(rate);
        blur.setLane(lane);
    }

    void sleep() { if (awake) reset(); }

    void reset() {
        repeat.reset();
        tone.reset();
        blur.reset();
        brakeAge = 0;
        awake = false;
    }

    void mix(History& in, const Slot& slot, float weight, int rate);
    void brake(History& in, const std::array<int, 4>& values, float weight, int rate);
};

struct History {
    std::vector<float> pcm;
    int frames = 0, write = 0, valid = 0, lead = 0, fadeFrames = 0;
    std::array<LayerVoice, kLayerCorners> voices{};
    BlurInput blurInput;
    PitchInput pitchInput;
    int blurAt = -1, pitchAt = -1;
    float blurMid = 0, left = 0, right = 0, liveLeft = 0, liveRight = 0;

    void prepare(int rate, int head) {
        frames = rate * 2 + 2;
        pcm.resize(frames * 2);
        lead = rate * 120 / 1000;
        fadeFrames = std::max(1, rate * 6 / 1000);
        for (int i = 0; i < kLayerCorners; ++i) voices[i].prepare(rate, head * kLayerCorners + i);
        reset();
    }

    void reset() {
        if (valid == 0) return;
        write = valid = 0;
        blurAt = -1;
        blurInput.reset();
        pitchAt = -1;
        pitchInput.reset();
        for (auto& voice : voices) voice.reset();
    }

    void capture(float inL, float inR, float dry) {
        liveLeft = inL;
        liveRight = inR;
        pcm[write * 2] = inL;
        pcm[write * 2 + 1] = inR;
        valid = std::min(frames, valid + 1);
        left = inL * dry;
        right = inR * dry;
    }

    void advance() { if (++write == frames) write = 0; }

    float blurSample() {
        if (blurAt != write) {
            int previous = write == 0 ? frames - 1 : write - 1;
            if (blurAt != previous) blurInput.reset();
            blurMid = blurInput.tick((liveLeft + liveRight) * .5f);
            blurAt = write;
        }
        return blurMid;
    }

    void preparePitchInput() {
        if (pitchAt == write) return;
        int previous = write == 0 ? frames - 1 : write - 1;
        if (pitchAt != previous) pitchInput.reset();
        pitchInput.tick(liveLeft, liveRight);
        pitchAt = write;
    }

    bool has(float lag) { return valid > lag + 2; }

    float read(float lag, int channel) {
        // Wrap the integer index before interpolating. A float just below zero
        // can round up to frames when the full history length is added.
        const int whole = static_cast<int>(lag);
        int recent = write - whole;
        if (recent < 0) recent += frames;
        int earlier = recent == 0 ? frames - 1 : recent - 1;
        float value = pcm[recent * 2 + channel];
        return value + (pcm[earlier * 2 + channel] - value) * (lag - whole);
    }

    void live(float gain) {
        left += liveLeft * gain;
        right += liveRight * gain;
    }

    void add(double position, float weight) {
        const int first = static_cast<int>(position);
        int next = first + 1 == frames ? 0 : first + 1;
        const float u = static_cast<float>(position - first);
        int a = first * 2, b = next * 2;
        left += (pcm[a] + (pcm[b] - pcm[a]) * u) * weight;
        right += (pcm[a + 1] + (pcm[b + 1] - pcm[a + 1]) * u) * weight;
    }

    void addFrame(int position, float weight) {
        int index = (position >= frames ? position - frames : position) * 2;
        left += pcm[index] * weight;
        right += pcm[index + 1] * weight;
    }

    double wrap(double at) {
        return at < 0 ? at + frames : at >= frames ? at - frames : at;
    }
};

void Repeat::reset() {
    captured = rejoining = false;
    cycle = age = 0;
}

void Repeat::mix(History& history, int desired, int repeats, bool gated, float width, float weight) {
    if (weight < .0001f || history.valid <= desired) {
        reset();
        history.live(weight);
        return;
    }
    if (!captured) {
        captured = true;
        length = desired;
        start = static_cast<int>(history.wrap(history.write - length));
    }
    if (age == 0) {
        if (cycle >= repeats || length != desired) {
            outgoing = start;
            length = desired;
            start = static_cast<int>(history.wrap(history.write - length));
            cycle = 0;
            rejoining = true;
        }
        open = width * (length - history.fadeFrames);
        edge = std::min<float>(history.fadeFrames, open * .35f);
        edgeStep = 1 / edge;
        seamStep = 1.0f / history.fadeFrames;
    }
    int seam = history.fadeFrames;
    int span = length - seam;
    if (gated && age >= open) {
        advance(span);
        return;
    }
    float gain = weight;
    if (cycle == 0 && age < seam && !rejoining) {
        float in = smooth(age * seamStep);
        history.live(gain * (1 - in));
        gain *= in;
    }
    if (gated) {
        if (age < edge) gain *= smooth(age * edgeStep);
        if (age > open - edge) gain *= smooth((open - age) * edgeStep);
    }
    if (rejoining && age < seam) {
        float cross = smooth(age * seamStep);
        history.addFrame(outgoing + seam + age, gain * (1 - cross));
        gain *= cross;
    } else if (age >= seam) rejoining = false;
    if (age > span - seam) {
        float blend = smooth((age - span + seam) * seamStep);
        history.addFrame(start + seam + age, gain * (1 - blend));
        history.addFrame(start + age - span + seam, gain * blend);
    } else history.addFrame(start + seam + age, gain);
    advance(span);
}

void Repeat::advance(int span) {
    if (++age >= span) {
        age = 0;
        cycle++;
    }
}

float drive(float input, float amount) {
    const float pushed = input * (1 + amount * 2.4f);
    return pushed / (1 + std::abs(pushed) * amount / 32768);
}

void ToneVoice::reset() {
    s1L = s2L = s1R = s2R = 0;
    filterStarted = false;
    hornRate = drumRate = horn = 0;
    drum = .17f;
    hornLowL = hornLowR = drumLowL = drumLowR = 0;
    pitch.reset();
}

void ToneVoice::filter(History& in, const Slot& p, float weight) {
    if (!filterStarted) {
        g = p.g;
        damping = p.damping;
        filterStarted = true;
    }
    g += (p.g - g) * .006f;
    damping += (p.damping - damping) * .006f;
    float a = 1 / (1 + g * (g + damping));
    float hL = in.liveLeft - s2L, hR = in.liveRight - s2R;
    float bandL = a * (s1L + g * hL), bandR = a * (s1R + g * hR);
    float lowL = s2L + g * bandL, lowR = s2R + g * bandR;
    s1L = 2 * bandL - s1L;
    s1R = 2 * bandR - s1R;
    s2L = 2 * lowL - s2L;
    s2R = 2 * lowR - s2R;
    float left = p.response == 0 ? lowL : p.response == 1 ? bandL : in.liveLeft - lowL - damping * bandL;
    float right = p.response == 0 ? lowR : p.response == 1 ? bandR : in.liveRight - lowR - damping * bandR;
    if (p.drive > 0) {
        left = drive(left, p.drive);
        right = drive(right, p.drive);
    }
    in.left += left * weight;
    in.right += right * weight;
}

void ToneVoice::rotary(History& in, const Slot& p, float weight) {
    float hornBase = p.rate * .0031f, drumBase = p.rate * .0047f;
    if (p.depth == 0 || !in.has(drumBase + p.rate * .0005f)) {
        in.left += in.liveLeft * weight;
        in.right += in.liveRight * weight;
        return;
    }
    hornRate += (p.rotarySpeed - hornRate) * p.ramp;
    drumRate += (p.rotarySpeed * .82f - drumRate) * p.ramp * .63f;
    horn = unitWrap(horn + hornRate);
    drum = unitWrap(drum + drumRate);
    float hornLag = p.rate * .00076f * layerSin(horn + .25f);
    float drumLag = p.rate * .00038f * layerSin(drum + .25f);
    float hornPan = .52f * layerSin(horn), drumPan = .34f * layerSin(drum);
    float highL = in.read(hornBase + hornLag, 0), highR = in.read(hornBase - hornLag, 1);
    hornLowL += (highL - hornLowL) * p.crossover;
    hornLowR += (highR - hornLowR) * p.crossover;
    drumLowL += (in.read(drumBase + drumLag, 0) - drumLowL) * p.crossover;
    drumLowR += (in.read(drumBase - drumLag, 1) - drumLowR) * p.crossover;
    float left = (highL - hornLowL) * (1 - hornPan) + drumLowL * (1 - drumPan);
    float right = (highR - hornLowR) * (1 + hornPan) + drumLowR * (1 + drumPan);
    float mid = (left + right) * .5f, side = (left - right) * .5f * p.width;
    in.left += (in.liveLeft + (mid + side - in.liveLeft) * p.depth) * weight;
    in.right += (in.liveRight + (mid - side - in.liveRight) * p.depth) * weight;
}

void LayerVoice::brake(History& in, const std::array<int, 4>& values, float weight, int rate) {
    if (in.valid <= in.lead) {
        brakeAge = 0;
        in.live(weight);
        return;
    }
    if (brakeAge == 0) {
        brakePosition = in.wrap(in.write - in.lead);
        brakeFrames = rate * values[0] / 1000;
        brakeReverse = values[1] * .01f;
        recoveryFrames = rate * values[2] / 1000;
        brakeStep = 1.0f / brakeFrames;
        recoveryStep = 1.0f / recoveryFrames;
    }
    int pass = brakeFrames + recoveryFrames;
    float phase = brakeAge < brakeFrames ? brakeAge * brakeStep : (pass - brakeAge) * recoveryStep;
    float speed = 1 - (1 + brakeReverse) * smooth(phase);
    float engaged = smooth(std::min(brakeAge, pass - brakeAge) / (in.fadeFrames * 3.0f));
    float level = smooth(std::abs(speed) * 10.0f);
    in.add(brakePosition, weight * engaged * level);
    in.live(weight * (1 - engaged));
    brakePosition = in.wrap(brakePosition + speed);
    if (++brakeAge >= pass) brakeAge = 0;
}

void LayerVoice::mix(History& in, const Slot& slot, float weight, int rate) {
    if (weight < .0001f) {
        in.live(weight);
        sleep();
        return;
    }
    awake = true;
    switch (slot.patch.effect) {
        case LayerEffect::STUTTER:
        case LayerEffect::RERUN:
            repeat.mix(in, slot.window, slot.repeats, slot.patch.effect == LayerEffect::STUTTER,
                       slot.gate, weight);
            break;
        case LayerEffect::SPOOL:
            brake(in, slot.patch.values, weight, rate);
            break;
        case LayerEffect::FILTER:
            tone.filter(in, slot, weight);
            break;
        case LayerEffect::ROTARY:
            tone.rotary(in, slot, weight);
            break;
        case LayerEffect::PITCH:
            in.preparePitchInput();
            tone.pitch.mix(in.pitchInput, in.liveLeft, in.liveRight, slot.pitch, weight, in.left, in.right);
            break;
        case LayerEffect::BLUR:
            blur.mix(in.blurSample(), in.liveLeft, in.liveRight, slot.blur, weight, in.left, in.right);
            break;
        case LayerEffect::DRY:
            in.live(weight);
            break;
    }
}

}  // namespace layers

struct LayerDsp::State {
    std::array<layers::History, kNativeHeadCount> heads{};
    std::array<layers::Slot, kLayerCorners> slots{};
    int rate = 0;
    bool active = false;
};

LayerDsp::LayerDsp() = default;
LayerDsp::~LayerDsp() = default;

void LayerDsp::prepare(int rate) {
    if (!state_) state_ = std::make_unique<State>();
    state_->rate = rate;
    state_->active = false;
    for (int head = 0; head < kNativeHeadCount; ++head) state_->heads[head].prepare(rate, head);
    for (auto& slot : state_->slots) slot.configure(slot.patch, rate);
}

void LayerDsp::begin(const LayerPlan* plan) {
    if (plan == nullptr) {
        if (state_->active) for (auto& head : state_->heads) head.reset();
        state_->active = false;
        return;
    }
    state_->active = true;
    for (int corner = 0; corner < kLayerCorners; ++corner) {
        auto& slot = state_->slots[corner];
        if (!(slot.patch == plan->corners[corner])) slot.configure(plan->corners[corner], state_->rate);
        if ((plan->replaced & (1u << corner)) != 0) {
            for (auto& head : state_->heads) head.voices[corner].reset();
        }
    }
}

float LayerDsp::process(int index, float* samples, bool audible, const LayerPlan& plan) {
    auto& head = state_->heads[index];
    const auto& mix = plan.mixes[index];
    const unsigned sounding = static_cast<unsigned>(plan.sounding >> (index * kLayerCorners));
    float amount = plan.amount[index];
    const float target = plan.target[index];
    if (!audible || (amount == 0 && target == 0)) {
        head.reset();
        return amount;
    }
    for (int frame = 0; frame < kOutputFrames; ++frame) {
        amount = layers::approach(amount, target, plan.smoothing);
        const int sample = frame * 2;
        head.capture(samples[sample], samples[sample + 1], 1 - amount * (1 - mix.dry[frame]));
        for (int corner = 0; corner < kLayerCorners; ++corner) {
            if ((sounding & (1u << corner)) == 0) continue;
            head.voices[corner].mix(head, state_->slots[corner], mix.weights[corner][frame] * amount, state_->rate);
        }
        samples[sample] = head.left;
        samples[sample + 1] = head.right;
        head.advance();
    }
    for (int corner = 0; corner < kLayerCorners; ++corner) {
        if ((sounding & (1u << corner)) == 0) head.voices[corner].sleep();
    }
    return amount;
}

}  // namespace nout
