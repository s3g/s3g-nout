#include "SpectralHeadroom.h"
#include "thru_spectral.h"

#include <jni.h>
#include <new>

namespace {
using Plan = s3g_daisy::ThruSpectralPlan;
using Bank = s3g_daisy::ThruSpectralBank;
using Voice = s3g_daisy::ThruSpectralVoice;
using Spectrum = Voice::Spectrum;
constexpr int frameCount = 24;
constexpr int sourceRate = 48000;
constexpr int maxBlock = 192;
constexpr int measurementHop = 128;

enum Control {
    position, field, scan, pitch, blur, decay, tilt, smear, amplitude, frequency, offset,
    gain, fadeMs, fragmentLength, cellFadeMs, partialCount, matchSt, controls
};

float lerp(float a, float b, float t) { return a + (b - a) * t; }
float wrap(float unit) { return unit - std::floor(unit); }

using Frame = Bank::Frame;
struct Frames {
    std::array<float,frameCount> times;
    std::array<Frame,frameCount> bins;
};

#include "PlateLandmarks.h"

void analyseFrame(JNIEnv* env, jshortArray pcm, int start, int length, int center, Frame& frame) {
    constexpr int window = static_cast<int>(Plan::size);
    const int windowStart = center - window / 2 - measurementHop;
    const int lo = std::max(0, windowStart), hi = std::min(length, center + window / 2);
    std::array<jshort, (Plan::size + measurementHop) * 2> input{};
    env->GetShortArrayRegion(pcm, (start + lo) * 2, 2 * (hi - lo), input.data() + 2 * (lo - windowStart));

    std::array<Plan::Complex, Plan::size> left{}, right{}, priorL{}, priorR{};
    const auto& plan = Plan::get();
    for (int i = 0; i < window; ++i) {
        const float scale = plan.window[i] / 32768.f;
        left[i].real = scale * input[2 * (i + measurementHop)];
        right[i].real = scale * input[2 * (i + measurementHop) + 1];
        priorL[i].real = scale * input[2 * i];
        priorR[i].real = scale * input[2 * i + 1];
    }
    plan.fft(left);
    plan.fft(right);
    plan.fft(priorL);
    plan.fft(priorR);
    for (std::size_t k = 1; k + 1 < Plan::bins; ++k) {
        const float pl = std::atan2(left[k].imag, left[k].real) / Plan::tau;
        const float pr = std::atan2(right[k].imag, right[k].real) / Plan::tau;
        auto& out = frame[k];
        out.left = std::hypot(left[k].real, left[k].imag);
        out.right = std::hypot(right[k].real, right[k].imag);
        const bool useLeft = out.left >= out.right * .01f;
        const auto prev = useLeft ? priorL[k] : priorR[k];
        const float oldPhase = std::atan2(prev.imag, prev.real) / Plan::tau;
        const float binCenter = float(k) / Plan::size;
        const float current = useLeft ? pl : pr;
        const float trueBin = std::hypot(prev.real, prev.imag) < 1e-5f ? binCenter
                : binCenter + Plan::wrap(current - oldPhase - binCenter * measurementHop) / measurementHop;
        out.hz = std::max(0.f, trueBin * sourceRate);
        out.phase = static_cast<std::int16_t>(std::lround(pl * 65534));
        out.delta = static_cast<std::int16_t>(std::lround(Plan::wrap(pr - pl) * 65534));
    }
}

Bank::ReadFrame select(const Frames& frames, float unit) {
    auto hi = std::upper_bound(frames.times.begin(), frames.times.end(), unit);
    int b = std::clamp(int(hi - frames.times.begin()), 1, frameCount-1);
    float span = frames.times[b] - frames.times[b-1];
    float t = span > 0 ? std::clamp((unit-frames.times[b-1])/span, 0.f, 1.f) : 0;
    return {&frames.bins[b-1], &frames.bins[b], t};
}

#include "PlatePartialTrails.h"

struct State {
    PartialTrails trails;
    Voice voice;
    Spectrum target{}, shaping{}, previousTarget{};
    float phase = 0, level = 0;
    int fragment = -1, articulation = -1, engine = 0, mode = -1;
    int cellFade = 0, cellFadeLength = 0;
};

void diffuse(Spectrum& bins, float amount) {
    if (amount <= 0) return;
    std::array<float, Plan::bins + 1> left{}, right{};
    for (std::size_t k = 0; k < bins.size(); ++k) {
        left[k + 1] = left[k] + bins[k].left;
        right[k + 1] = right[k] + bins[k].right;
    }
    for (std::size_t k = 1; k + 1 < bins.size(); ++k) {
        const std::size_t lo = k > 5 ? k - 5 : 0, hi = std::min(bins.size(), k + 6);
        bins[k].left = lerp(bins[k].left, (left[hi] - left[lo]) / (hi - lo), amount);
        bins[k].right = lerp(bins[k].right, (right[hi] - right[lo]) / (hi - lo), amount);
    }
}

// A linked stereo gain per bin preserves the carrier's pan and phase.
// EDGES compares each bin with its local neighborhood. CARVE follows the
// partner's band energy relative to its full spectrum, cutting only the carrier.
void shapeBands(Spectrum& carrier, const Spectrum& guide, bool carve, float amount) {
    constexpr auto bins = Plan::bins;
    std::array<float, bins + 1> sum{};
    for (std::size_t k = 0; k < bins; ++k)
        sum[k + 1] = sum[k] + guide[k].left + guide[k].right;
    const float floor = 1.e-4f;
    const float reference = std::max(floor, sum[bins] / bins);
    const std::size_t radius = carve ? 4 : 2 + static_cast<std::size_t>(amount * 10);
    for (std::size_t k = 1; k + 1 < bins; ++k) {
        const auto lo = k > radius ? k - radius : 0, hi = std::min(bins, k + radius + 1);
        const float local = (sum[hi] - sum[lo]) / (hi - lo);
        const float magnitude = carrier[k].left + carrier[k].right;
        const float gain = carve ? 1.f - amount * local / (local + reference)
                : std::clamp(magnitude / (local + floor), .15f, 1.35f);
        carrier[k].left *= gain;
        carrier[k].right *= gain;
    }
}

void blendCell(State& state) {
    const float amount = 1.f - float(state.cellFade) / state.cellFadeLength;
    for (std::size_t k = 1; k + 1 < Plan::bins; ++k) {
        auto& next = state.target[k];
        const auto& prior = state.previousTarget[k];
        const bool hadEnergy = prior.left + prior.right > 1e-8f;
        const bool hasEnergy = next.left + next.right > 1e-8f;
        if (hadEnergy && hasEnergy) {
            next.hz = lerp(prior.hz, next.hz, amount);
            next.delta = prior.delta + Plan::wrap(next.delta - prior.delta) * amount;
        } else if (hadEnergy) {
            next.hz = prior.hz;
            next.delta = prior.delta;
        }
        next.left = lerp(prior.left, next.left, amount);
        next.right = lerp(prior.right, next.right, amount);
    }
    state.cellFade = std::max(0, state.cellFade - static_cast<int>(Plan::hop));
}

void resynthesize(State& state, const Frames* frames, int fragment, int partner, int engine,
                  int mode, int outputRate, const std::array<float, controls>& p) {
    const float start = std::max(0.f, p[position] - .5f * p[field]);
    const float span = std::min(1.f, p[position] + .5f * p[field]) - start;
    const bool prism = engine == 1;
    const bool freeze = prism && mode == 1;
    const bool imprint = !prism && mode == 1, carve = !prism && mode == 2;
    const auto active = select(frames[fragment], freeze ? p[position] : start + state.phase * span);
    const auto other = prism ? select(frames[fragment], p[position])
            : select(frames[partner], start + wrap(state.phase + p[offset]) * span);
    for (std::size_t k = 1; k + 1 < Plan::bins; ++k) {
        const float bin = k / p[pitch];
        auto a = active.sample(bin);
        if (prism) {
            if (mode == 2) { const auto b = other.sample(bin); a.left = b.left; a.right = b.right; }
            if (mode == 3) a.hz = other.sample(bin).hz;
        } else if (imprint || carve) {
            state.shaping[k] = other.sample(k);
        } else {
            const auto b = other.sample(bin);
            a.hz = lerp(a.hz, b.hz, p[frequency]);
            a.left = lerp(a.left, b.left, p[amplitude]);
            a.right = lerp(a.right, b.right, p[amplitude]);
            a.delta += Plan::wrap(b.delta - a.delta) * p[amplitude];
        }
        a.hz *= p[pitch];
        state.target[k] = a;
    }
    if (prism && mode == 5) shapeBands(state.target, state.target, false, p[smear]);
    else if (prism) diffuse(state.target, p[smear]);
    else if (carve && p[amplitude] > 0) shapeBands(state.target, state.shaping, true, p[amplitude]);
    else if (imprint) s3g_daisy::ThruSpectralImprint::apply(state.target, state.shaping, p[amplitude]);
    if (state.cellFade > 0) blendCell(state);
    state.voice.synthesize(state.target, outputRate, p[blur], p[decay], prism && mode == 4, p[tilt]);
    if (!freeze) {
        const float windowFrames = std::max(float(Plan::size), p[fragmentLength] * span);
        state.phase = wrap(state.phase + p[scan] * (Plan::hop * float(sourceRate) / outputRate) / windowFrames);
    }
}
}

extern "C" JNIEXPORT jint JNICALL
Java_com_s3g_midixy_NoutSpectral_frameBytes(JNIEnv*, jclass) { return sizeof(Frames); }

extern "C" JNIEXPORT void JNICALL
Java_com_s3g_midixy_NoutSpectral_analyse(JNIEnv* env, jclass, jshortArray pcm, jintArray index,
                                       jint fragments, jobject storage, jintArray landmarks, jshortArray freezes) {
    auto* data = static_cast<Frames*>(env->GetDirectBufferAddress(storage));
    if (!data || env->GetDirectBufferCapacity(storage) < jlong(fragments) * sizeof(Frames)) return;
    std::array<jint, 256> ranges{};
    if (fragments <= 0 || fragments > 128) return;
    env->GetIntArrayRegion(index, 2, fragments * 2, ranges.data());
    for (int i = 0; i < fragments; ++i) {
        auto& frames = *new (data + i) Frames{};
        const int start = ranges[2 * i], length = ranges[2 * i + 1];
        if (length < 2) continue;
        const auto probes = probePlate(env,pcm,start,length);
        const auto centers = frameCenters(probes,length);
        std::array<jint,2*markersPerKind> marks{};
        findOrigins(probes,length,marks.data());
        env->SetIntArrayRegion(landmarks,i*marks.size(),marks.size(),marks.data());
        for (int f = 0; f < frameCount; ++f) {
            frames.times[f] = float(centers[f]) / (length-1);
            analyseFrame(env, pcm, start, length, centers[f], frames.bins[f]);
        }
        constexpr int slots=5;
        std::array<jshort,2*Plan::size> wave{};
        for (int s=0;s<slots;++s) {
            // Keep the window inside the plate where possible, including at either endpoint.
            int margin=std::min(int(Plan::size)/2,length/2);
            int center=margin+int(std::int64_t(s)*(length-2*margin)/(slots-1));
            Frame frame{};
            analyseFrame(env,pcm,start,length,center,frame);
            makeFreeze(frame,wave.data());
            env->SetShortArrayRegion(freezes,(i*slots+s)*wave.size(),wave.size(),wave.data());
        }
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_s3g_midixy_NoutSpectral_stateBytes(JNIEnv*, jclass) { return sizeof(State); }

extern "C" JNIEXPORT void JNICALL
Java_com_s3g_midixy_NoutSpectral_init(JNIEnv* env, jclass, jobject storage) {
    auto* memory = env->GetDirectBufferAddress(storage);
    if (memory) new (memory) State{};
}

extern "C" JNIEXPORT void JNICALL
Java_com_s3g_midixy_NoutSpectral_render(JNIEnv* env, jclass, jobject storage, jobject analysed,
                                       jfloatArray values, jfloatArray output, jint count, jint rate,
                                       jint fragment, jint partner, jint articulation, jint engine,
                                       jint mode, jboolean reset) {
    auto* state = static_cast<State*>(env->GetDirectBufferAddress(storage));
    const auto* frames = static_cast<const Frames*>(env->GetDirectBufferAddress(analysed));
    if (!state || !frames || count < 1 || count > maxBlock || rate < 1) return;
    std::array<float, controls> p{};
    env->GetFloatArrayRegion(values, 0, p.size(), p.data());
    std::array<jfloat, maxBlock * 2> result{};
    if (reset || (state->engine == 3 && engine != 3)) {
        state->voice.reset();
        state->level = 0;
    }
    if (reset || state->engine != engine || (state->articulation != articulation && engine == 3))
        state->trails = {};
    if (reset || state->engine != engine || p[gain] == 0) state->cellFade = 0;
    if (!reset && p[cellFadeMs] >= 0) {
        state->cellFade = state->cellFadeLength = std::lround(p[cellFadeMs] * rate / 1000);
        if (state->cellFade > 0) state->previousTarget = state->target;
    }
    if (reset || state->fragment != fragment || state->articulation != articulation
            || state->engine != engine || state->mode != mode) {
        state->phase = engine == 1 && mode == 1 ? .5f : p[scan] < 0 ? .999f : 0.f;
        state->fragment = fragment;
        state->articulation = articulation;
        state->engine = engine;
        state->mode = mode;
    }

    const float alpha = -std::expm1(-1000.f / (rate * std::max(2.f, p[fadeMs]) * .22f));
    for (int i = 0; i < count; ++i) {
        std::array<float,2> stereo{};
        if (engine == 3) {
            if (state->trails.remaining <= 0) {
                float lo=std::max(0.f,p[position]-.5f*p[field]);
                float span=std::min(1.f,p[position]+.5f*p[field])-lo;
                auto frame=select(frames[fragment],lo+state->phase*span);
                state->trails.follow(frame,p[pitch],std::clamp(int(p[partialCount]),1,16),
                        std::exp2(p[matchSt]/12.f),std::max(p[blur],float(state->cellFade)*1000/rate),p[decay],rate);
                state->cellFade=std::max(0,state->cellFade-PartialTrails::hop);
                state->phase=wrap(state->phase+p[scan]*PartialTrails::hop*sourceRate/(rate*std::max(1.f,p[fragmentLength]*span)));
            }
            stereo=state->trails.next(1.f/rate);
        } else {
            if (state->voice.needsFrame()) resynthesize(*state, frames, fragment, partner, engine, mode, rate, p);
            stereo = state->voice.next();
        }
        state->level += (p[gain] - state->level) * alpha;
        result[2 * i] = stereo[0] * state->level;
        result[2 * i + 1] = stereo[1] * state->level;
    }
    env->SetFloatArrayRegion(output, 0, 2 * count, result.data());
}
