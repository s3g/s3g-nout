#include "PlateFft.h"
#include "thru_spectral.h"

#include <jni.h>
#include <new>

namespace {
using Plan = s3g_daisy::ThruSpectralPlan;
constexpr int sourceRate = 48000;
constexpr int maxBlock = 192;
enum Control { position, pitch, gain, fadeMs, contactX, pointControls, pointDensity = pointControls + 8, pointLength, edgeWeight, pressure, pointWindow, pointOverlap, controls };

float lerp(float a, float b, float t) { return a + (b - a) * t; }
float wrap(float unit) { return unit - std::floor(unit); }

#include "PlateLandmarks.h"
#include "PlateSpectralAnalysis.h"
struct Frames { field_spectrum::Plate field; };

#include "PlatePoints.h"

struct State {
    PlatePoints points;
    unsigned noiseSeed = 0;
    int engine = -1, fragment = -1, articulation = -1;
    float level = 0;
};
}

extern "C" JNIEXPORT jint JNICALL
Java_com_s3g_midixy_NoutSpectral_frameBytes(JNIEnv*, jclass) { return sizeof(Frames); }

extern "C" JNIEXPORT void JNICALL
Java_com_s3g_midixy_NoutSpectral_analyse(JNIEnv* env, jclass, jshortArray pcm, jintArray index,
                                       jint fragments, jobject storage, jobject texture, jintArray landmarks) {
    auto* data = static_cast<Frames*>(env->GetDirectBufferAddress(storage));
    auto* residual=static_cast<jshort*>(env->GetDirectBufferAddress(texture));
    if (!residual || env->GetDirectBufferCapacity(texture)<2LL*env->GetArrayLength(pcm)) return;
    if (!data || env->GetDirectBufferCapacity(storage) < jlong(fragments) * sizeof(Frames)) return;
    std::array<jint, 256> ranges{};
    if (fragments <= 0 || fragments > 128) return;
    env->GetIntArrayRegion(index, 2, fragments * 2, ranges.data());
    for (int i = 0; i < fragments; ++i) {
        auto& frames = *new (data + i) Frames{};
        const int start = ranges[2 * i], length = ranges[2 * i + 1];
        if (length < 2) continue;
        const auto probes = probePlate(env,pcm,start,length);
        std::array<jint,2*markersPerKind> marks{};
        findOrigins(probes,length,marks.data());
        field_spectrum::prepare(frames.field,env,pcm,start,length,probes);
        field_spectrum::extractTexture(frames.field,env,pcm,residual);
        env->SetIntArrayRegion(landmarks,i*marks.size(),marks.size(),marks.data());
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_s3g_midixy_NoutSpectral_stateBytes(JNIEnv*, jclass) { return sizeof(State); }

extern "C" JNIEXPORT void JNICALL
Java_com_s3g_midixy_NoutSpectral_init(JNIEnv* env, jclass, jobject storage, jint seed) {
    auto* memory = env->GetDirectBufferAddress(storage);
    if (memory) { auto* state=new (memory) State{}; state->noiseSeed=0x75914231u ^ (unsigned(seed)+1)*0x9e3779b9u; }
}

extern "C" JNIEXPORT void JNICALL
Java_com_s3g_midixy_NoutSpectral_render(JNIEnv* env, jclass, jobject storage, jobject analysed,
                                       jobject texture, jfloatArray values, jfloatArray output, jint count, jint rate,
                                       jint fragment, jint partner, jint articulation, jint engine, jboolean reset) {
    auto* state = static_cast<State*>(env->GetDirectBufferAddress(storage));
    const auto* frames = static_cast<const Frames*>(env->GetDirectBufferAddress(analysed));
    const auto* residual=static_cast<const jshort*>(env->GetDirectBufferAddress(texture));
    const jlong plates = env->GetDirectBufferCapacity(analysed) / jlong(sizeof(Frames));
    if (fragment < 0 || fragment >= plates) return;
    if (partner < 0 || partner >= plates) partner = fragment;
    if (!state || !frames || !residual || count < 1 || count > maxBlock || rate < 1) return;
    std::array<float, controls> p{};
    env->GetFloatArrayRegion(values, 0, p.size(), p.data());
    std::array<jfloat, maxBlock * 2> result{};
    const bool fresh = reset || state->engine != engine;
    if (fresh) {
        state->points.reset(state->noiseSeed);
        state->level = 0;
    }
    if (fresh || state->articulation != articulation || state->fragment != fragment)
        state->points.contact();
    state->engine = engine;
    state->fragment = fragment;
    state->articulation = articulation;

    const float alpha = -std::expm1(-1000.f / (rate * std::max(2.f, p[fadeMs]) * .22f));
    for (int i = 0; i < count; ++i) {
        auto stereo = state->points.tick(frames[fragment], frames[partner], residual, p, engine, rate);
        state->level += (p[gain] - state->level) * alpha;
        result[2 * i] = stereo[0] * state->level;
        result[2 * i + 1] = stereo[1] * state->level;
    }
    env->SetFloatArrayRegion(output, 0, 2 * count, result.data());
}
