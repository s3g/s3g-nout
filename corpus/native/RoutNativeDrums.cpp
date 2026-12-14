#include "FullFm.h"
#include "FullNoise.h"
#include "FullReson.h"
#include "FullTable.h"
#include "LowformVoice.h"
#include "thru/thru_reson_density.h"

#include <jni.h>
#include <new>
#include <type_traits>
#include <variant>
#include <vector>

namespace {
constexpr int blockFrames = 192;
using Model = std::variant<std::monostate, trkr::FullFmVoice, trkr::FullResonVoice,
                            trkr::FullTableVoice, trkr::FullNoiseVoice, trkr::LowformVoice>;
struct Voice {
    Model model;
    float frequency = 0;
};
struct Drums {
    const float rate;
    std::vector<Voice> voices;
    std::vector<s3g_thru_reson::Density> density;
    Drums(float rate, int count) : rate(rate), voices(count), density(count) {
        s3g_thru_table::Library::get();
        for (auto& detector : density) detector.prepare(rate);
    }
};
Drums& drums(jlong handle) { return *reinterpret_cast<Drums*>(handle); }
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_s3g_midixy_RoutNativeDrums_create(JNIEnv*, jclass, jint rate, jint count) {
    try {
        return reinterpret_cast<jlong>(new Drums(rate, count));
    } catch (const std::bad_alloc&) {
        return 0;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_s3g_midixy_RoutNativeDrums_destroy(JNIEnv*, jclass, jlong handle) {
    delete reinterpret_cast<Drums*>(handle);
}

extern "C" JNIEXPORT void JNICALL
Java_com_s3g_midixy_RoutNativeDrums_strike(JNIEnv* env, jclass, jlong handle, jint slot,
                                        jint engine, jintArray tone, jint seed, jfloat frequency) {
    std::array<jint, s3g_thru_noise::fields> words{};
    const jsize count = env->GetArrayLength(tone);
    if (size_t(count) > words.size()) return;
    env->GetIntArrayRegion(tone, 0, count, words.data());
    if (env->ExceptionCheck()) return;
    auto& pool = drums(handle);
    Voice& voice = pool.voices[slot];
    voice.frequency = frequency;
    switch (engine) {
        case 0: voice.model.emplace<trkr::FullFmVoice>().start(words.data(), seed); break;
        case 1: voice.model.emplace<trkr::FullResonVoice>().start(words.data(), seed); break;
        case 2: voice.model.emplace<trkr::FullTableVoice>().start(words.data(), seed); break;
        case 3: voice.model.emplace<trkr::FullNoiseVoice>().start(words.data(), seed, frequency, pool.rate); break;
        case 4: voice.model.emplace<trkr::LowformVoice>().start(words.data(), seed, frequency, pool.rate); break;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_s3g_midixy_RoutNativeDrums_render(JNIEnv* env, jclass, jlong handle, jint slot,
                                        jfloatArray output, jint frames) {
    if (frames <= 0 || frames > blockFrames) return;
    auto& pool = drums(handle);
    Voice& voice = pool.voices[slot];
    std::array<float, 2 * blockFrames> pcm;
    std::visit([&](auto& model) {
        using T = std::decay_t<decltype(model)>;
        for (int frame = 0; frame < frames; ++frame) {
            std::array<float, 2> sample {};
            if constexpr (!std::is_same_v<T, std::monostate>) {
                sample = model.tick(voice.frequency, pool.rate);
            }
            pcm[2 * frame] = sample[0];
            pcm[2 * frame + 1] = sample[1];
        }
    }, voice.model);
    env->SetFloatArrayRegion(output, 0, 2 * frames, pcm.data());
}


extern "C" JNIEXPORT void JNICALL
Java_com_s3g_midixy_RoutNativeDrums_density(JNIEnv* env, jclass, jlong handle, jint slot,
                                         jfloatArray stereo, jfloatArray gains, jint frames,
                                         jint amount, jboolean restart) {
    if (frames <= 0 || frames > blockFrames) return;
    auto& detector = drums(handle).density[slot];
    if (restart) detector.reset();
    std::array<float, 2 * blockFrames> input;
    std::array<float, blockFrames> output;
    env->GetFloatArrayRegion(stereo, 0, 2 * frames, input.data());
    if (env->ExceptionCheck()) return;
    for (int frame = 0; frame < frames; ++frame) {
        output[frame] = detector.process(input[2 * frame], input[2 * frame + 1], float(amount));
    }
    env->SetFloatArrayRegion(gains, 0, frames, output.data());
}
