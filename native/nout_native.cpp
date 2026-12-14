#include <jni.h>

#if defined(__ANDROID__)
#include <android/log.h>
#include <oboe/Oboe.h>
#endif

#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <limits>
#include <memory>
#include <new>
#include <thread>
#include <vector>

#include "nout_dsp.h"
#include "nout_engine.h"
#include "nout_feedback.h"
#include "nout_fissure.h"
#include "nout_formant.h"
#include "nout_layers.h"
#include "nout_loop.h"
#include "nout_output_bus.h"
#include "nout_pulsar.h"
#include "nout_reference.h"
#include "nout_wavesets.h"
#include "spsc_queue.h"

namespace nout {
namespace {

#if defined(__ANDROID__)
constexpr char kLogTag[] = "NOUT-native";
constexpr int32_t kChannels = 2;
constexpr int32_t kRequestedRate = 48000;
constexpr float kTwoPi = 6.2831853071795864769f;

enum class CommandType : uint8_t { Gain, TestTone };

struct Command final {
    CommandType type{};
    float value{};
};

class NativeStream final {
    class DataCallback final : public oboe::AudioStreamDataCallback {
    public:
        explicit DataCallback(NativeStream& owner) : owner_(owner) {}
        oboe::DataCallbackResult onAudioReady(oboe::AudioStream*, void* audioData,
                                               int32_t numFrames) override {
            return owner_.render(audioData, numFrames);
        }
    private:
        NativeStream& owner_;
    };

    class ErrorCallback final : public oboe::AudioStreamErrorCallback {
    public:
        explicit ErrorCallback(NativeStream& owner) : owner_(owner) {}
        void onErrorAfterClose(oboe::AudioStream*, oboe::Result error) override {
            owner_.reportError(error);
        }
    private:
        NativeStream& owner_;
    };

public:
    NativeStream()
            : dataCallback_(std::make_shared<DataCallback>(*this)),
              errorCallback_(std::make_shared<ErrorCallback>(*this)) {}

    oboe::Result open(oboe::AudioApi api) {
        oboe::AudioStreamBuilder builder;
        builder.setAudioApi(api)
                ->setDirection(oboe::Direction::Output)
                ->setSharingMode(api == oboe::AudioApi::AAudio
                                 ? oboe::SharingMode::Exclusive : oboe::SharingMode::Shared)
                ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
                ->setUsage(oboe::Usage::Media)
                ->setContentType(oboe::ContentType::Music)
                ->setFormat(oboe::AudioFormat::Float)
                ->setChannelCount(kChannels)
                ->setSampleRate(kRequestedRate)
                ->setFramesPerDataCallback(256)
                ->setPackageName("com.s3g.nout.thor")
                ->setDataCallback(dataCallback_)
                ->setErrorCallback(errorCallback_);
        oboe::Result result = builder.openStream(stream_);
        exclusiveResult_ = result;
        if (result != oboe::Result::OK && api == oboe::AudioApi::AAudio) {
            builder.setSharingMode(oboe::SharingMode::Shared);
            result = builder.openStream(stream_);
        }
        if (result == oboe::Result::OK) {
            sampleRate_ = stream_->getSampleRate();
            phaseStep_ = 220.0f / static_cast<float>(std::max(1, sampleRate_));
        }
        return result;
    }

    oboe::Result start() {
        return stream_ ? stream_->requestStart() : oboe::Result::ErrorClosed;
    }

    void stopAndClose() noexcept {
        if (!stream_) return;
        stream_->requestStop();
        stream_->close();
        stream_.reset();
    }

    bool command(CommandType type, float value) noexcept {
        if (commands_.push(Command{type, value})) return true;
        droppedCommands_.fetch_add(1, std::memory_order_relaxed);
        return false;
    }

    oboe::DataCallbackResult render(void* audioData, int32_t numFrames) noexcept {
        Command commandValue;
        while (commands_.pop(commandValue)) {
            if (commandValue.type == CommandType::Gain) gain_ = commandValue.value;
            if (commandValue.type == CommandType::TestTone) testTone_ = commandValue.value != 0.0f;
        }

        auto* output = static_cast<float*>(audioData);
        const int32_t samples = numFrames * kChannels;
        int32_t observed = minCallbackFrames_.load(std::memory_order_relaxed);
        while (numFrames < observed && !minCallbackFrames_.compare_exchange_weak(
                observed, numFrames, std::memory_order_relaxed)) {}
        observed = maxCallbackFrames_.load(std::memory_order_relaxed);
        while (numFrames > observed && !maxCallbackFrames_.compare_exchange_weak(
                observed, numFrames, std::memory_order_relaxed)) {}
        if (!testTone_) {
            std::fill_n(output, samples, 0.0f);
        } else {
            for (int32_t frame = 0; frame < numFrames; ++frame) {
                // Test-only source. Production Loop/Grains will replace this fixture.
                const float sample = std::sin(phase_ * kTwoPi) * 0.08f;
                output[frame * 2] = sample;
                output[frame * 2 + 1] = sample;
                phase_ += phaseStep_;
                if (phase_ >= 1.0f) phase_ -= 1.0f;
            }
            scaleAndLimit(output, samples, gain_);
        }
        callbackCount_.fetch_add(1, std::memory_order_relaxed);
        frameCount_.fetch_add(numFrames, std::memory_order_relaxed);
        return oboe::DataCallbackResult::Continue;
    }

    void reportError(oboe::Result error) noexcept {
        lastError_.store(static_cast<int32_t>(error), std::memory_order_relaxed);
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "AAudio stream closed: %s",
                            oboe::convertToText(error));
    }

    const std::shared_ptr<oboe::AudioStream>& stream() const noexcept { return stream_; }
    int64_t callbackCount() const noexcept { return callbackCount_.load(std::memory_order_relaxed); }
    int64_t frameCount() const noexcept { return frameCount_.load(std::memory_order_relaxed); }
    int32_t droppedCommands() const noexcept {
        return droppedCommands_.load(std::memory_order_relaxed);
    }
    int32_t lastError() const noexcept { return lastError_.load(std::memory_order_relaxed); }
    int32_t minCallbackFrames() const noexcept {
        const int32_t value = minCallbackFrames_.load(std::memory_order_relaxed);
        return value == std::numeric_limits<int32_t>::max() ? 0 : value;
    }
    int32_t maxCallbackFrames() const noexcept {
        return maxCallbackFrames_.load(std::memory_order_relaxed);
    }
    oboe::Result exclusiveResult() const noexcept { return exclusiveResult_; }

    ~NativeStream() { stopAndClose(); }

private:
    std::shared_ptr<oboe::AudioStream> stream_;
    std::shared_ptr<DataCallback> dataCallback_;
    std::shared_ptr<ErrorCallback> errorCallback_;
    SpscQueue<Command, 256> commands_;
    std::atomic<int64_t> callbackCount_{0};
    std::atomic<int64_t> frameCount_{0};
    std::atomic<int32_t> droppedCommands_{0};
    std::atomic<int32_t> lastError_{0};
    std::atomic<int32_t> minCallbackFrames_{std::numeric_limits<int32_t>::max()};
    std::atomic<int32_t> maxCallbackFrames_{0};
    oboe::Result exclusiveResult_ = oboe::Result::OK;
    int32_t sampleRate_ = kRequestedRate;
    float gain_ = 1.0f;
    float phase_ = 0.0f;
    float phaseStep_ = 220.0f / static_cast<float>(kRequestedRate);
    bool testTone_ = false;
};

const char* sharingText(oboe::SharingMode mode) noexcept {
    return mode == oboe::SharingMode::Exclusive ? "exclusive" : "shared";
}

struct ProbeStats final {
    oboe::Result result = oboe::Result::ErrorInternal;
    oboe::Result exclusiveResult = oboe::Result::OK;
    oboe::AudioApi api = oboe::AudioApi::Unspecified;
    oboe::SharingMode sharing = oboe::SharingMode::Shared;
    oboe::PerformanceMode performance = oboe::PerformanceMode::None;
    int32_t rate = 0;
    int32_t burst = 0;
    int32_t capacity = 0;
    int32_t minCallback = 0;
    int32_t maxCallback = 0;
    int32_t dropped = 0;
    int32_t error = 0;
    int64_t callbacks = 0;
    int64_t frames = 0;
};

ProbeStats runProbe(oboe::AudioApi requestedApi) {
    NativeStream engine;
    ProbeStats stats;
    stats.result = engine.open(requestedApi);
    stats.exclusiveResult = engine.exclusiveResult();
    if (stats.result != oboe::Result::OK) return stats;

    const auto stream = engine.stream();
    stats.result = engine.start();
    if (stats.result == oboe::Result::OK) {
        std::this_thread::sleep_for(std::chrono::milliseconds(180));
    }
    stats.rate = stream->getSampleRate();
    stats.burst = stream->getFramesPerBurst();
    stats.capacity = stream->getBufferCapacityInFrames();
    stats.sharing = stream->getSharingMode();
    stats.api = stream->getAudioApi();
    stats.performance = stream->getPerformanceMode();
    engine.stopAndClose();
    stats.minCallback = engine.minCallbackFrames();
    stats.maxCallback = engine.maxCallbackFrames();
    stats.callbacks = engine.callbackCount();
    stats.frames = engine.frameCount();
    stats.dropped = engine.droppedCommands();
    stats.error = engine.lastError();
    return stats;
}

#endif

bool copyAnalysis(JNIEnv* env, jobjectArray analysis, ImmutableSample& sample) {
    if (analysis == nullptr) return true;
    if (env->GetArrayLength(analysis) != 5) return false;
    auto copyFloats = [env](jfloatArray input, std::vector<float>& destination) {
        if (input == nullptr) return;
        const jsize count = env->GetArrayLength(input);
        destination.resize(count);
        if (count > 0) env->GetFloatArrayRegion(input, 0, count, destination.data());
        env->DeleteLocalRef(input);
    };
    auto crossings = static_cast<jobjectArray>(env->GetObjectArrayElement(analysis, 0));
    auto peaks = static_cast<jobjectArray>(env->GetObjectArrayElement(analysis, 1));
    if (crossings != nullptr && peaks != nullptr) {
        const auto count = static_cast<jsize>(sample.wavesets.size());
        if (env->GetArrayLength(crossings) != count || env->GetArrayLength(peaks) != count) return false;
        for (jsize index = 0; index < count; ++index) {
            auto& map = sample.wavesets[index];
            copyFloats(static_cast<jfloatArray>(env->GetObjectArrayElement(crossings, index)), map.crossing);
            auto strength = static_cast<jshortArray>(env->GetObjectArrayElement(peaks, index));
            if (strength == nullptr) return false;
            const jsize cycles = env->GetArrayLength(strength);
            map.peak.resize(cycles);
            if (cycles > 0) env->GetShortArrayRegion(strength, 0, cycles, map.peak.data());
            env->DeleteLocalRef(strength);
            if (cycles > 0 && map.crossing.size() != static_cast<size_t>(cycles) + 1) return false;
        }
        env->DeleteLocalRef(crossings);
        env->DeleteLocalRef(peaks);
    }
    auto& bank = sample.formant;
    copyFloats(static_cast<jfloatArray>(env->GetObjectArrayElement(analysis, 2)), bank.periods);
    copyFloats(static_cast<jfloatArray>(env->GetObjectArrayElement(analysis, 3)), bank.confidence);
    copyFloats(static_cast<jfloatArray>(env->GetObjectArrayElement(analysis, 4)), bank.marks);
    bank.hopScale = 1.0 / std::max(1, sample.rate / 50);
    return !env->ExceptionCheck() && bank.periods.size() == bank.confidence.size();
}

std::unique_ptr<ImmutableSample> copySample(JNIEnv* env, jshortArray pcm,
                                            int32_t rate, int32_t channels, jobjectArray analysis) {
    if (pcm == nullptr || rate < 8000 || channels < 1 || channels > 2) return nullptr;
    const jsize length = env->GetArrayLength(pcm);
    if (length < channels * 2 || length % channels != 0) return nullptr;
    std::vector<int16_t> data(static_cast<std::size_t>(length));
    env->GetShortArrayRegion(pcm, 0, length, reinterpret_cast<jshort*>(data.data()));
    if (env->ExceptionCheck()) return nullptr;
    auto sample = std::make_unique<ImmutableSample>(std::move(data), rate, channels);
    if (!copyAnalysis(env, analysis, *sample)) return nullptr;
    return sample;
}

constexpr int32_t kTapFrames = kOutputFrames;
constexpr int32_t kTapSamples = kOutputSamples;
using HeadBlock = std::array<jfloat, kTapSamples * kNativeHeadCount>;
constexpr int32_t kLayerEnvelopeSize = (kLayerCorners + 1) * kOutputFrames * kNativeHeadCount + kNativeHeadCount * 2 + 1;
constexpr int32_t kReaderFrameFields = 7 + kNativeRingCount;

bool readOutputSettings(JNIEnv* env, jintArray packed, OutputSettings& settings) noexcept {
    constexpr jsize count = kNativeHeadCount * 2 + 12;
    if (packed == nullptr || env->GetArrayLength(packed) != count) return false;
    std::array<jint, count> values{};
    env->GetIntArrayRegion(packed, 0, count, values.data());
    if (env->ExceptionCheck()) return false;
    // Layout matches Session.packOutputSettings.
    auto cursor = values.begin();
    std::copy_n(cursor, kNativeHeadCount, settings.delay.begin());
    cursor += kNativeHeadCount;
    std::copy_n(cursor, kNativeHeadCount, settings.reverb.begin());
    cursor += kNativeHeadCount;
    settings.delayTime = *cursor++;
    settings.feedback = *cursor++;
    settings.pingPong = *cursor++;
    settings.delayReturn = *cursor++;
    settings.delayField = *cursor++ != 0;
    settings.delaySpread = *cursor++;
    settings.delayMotion = *cursor++;
    settings.algorithm = *cursor++;
    settings.decay = *cursor++;
    settings.predelay = *cursor++;
    settings.damping = *cursor++;
    settings.reverbReturn = *cursor;
    return true;
}

bool copyMotionBlock(JNIEnv* env, jfloatArray motion, jint mask, HeadBlock& control) {
    if (mask == 0) return true;
    if (motion == nullptr || env->GetArrayLength(motion) != static_cast<jsize>(control.size())) {
        return false;
    }
    for (int32_t head = 0; head < kNativeHeadCount; ++head) {
        if (((mask >> (head * 2)) & 3) == 0) continue;
        const int32_t offset = head * kTapSamples;
        env->GetFloatArrayRegion(motion, offset, kTapSamples, control.data() + offset);
        if (env->ExceptionCheck()) return false;
    }
    return true;
}

class LiveSession final {
public:
    explicit LiveSession(int32_t rate) : engine_(rate) {
        for (int head = 0; head < kNativeHeadCount; ++head) {
            for (int ring = 0; ring < kNativeRingCount; ++ring) {
                const uint32_t seed = 6823 + head * 493 + ring * 1301;
                waves_[head][ring].setSeed(seed);
                formants_[head][ring].setSeed(seed);
            }
        }
    }

    PersistentEngine& engine() noexcept { return engine_; }

    bool prepareBus(int32_t rate, const OutputSettings& settings, float gain) noexcept {
        busReady_ = false;
        if (rate < 8000 || rate > 384000) return false;
        try {
            bus_.prepare(rate, settings, gain);
            layers_.prepare(rate);
        } catch (const std::bad_alloc&) {
            return false;
        }
        busReady_ = true;
        readerRate_ = rate;
        for (int32_t head = 0; head < kNativeHeadCount; ++head) {
            pulsars_[head].setSeed(9539 + head * 7253);
            pulsars_[head].prepare(rate);
            pulsarResets_[head] = -1;
            loopOptions_[head].reset(-1);
        }
        return true;
    }

    void configureBus(const OutputSettings& settings) noexcept {
        if (busReady_) bus_.configure(settings);
    }

    void configureSends(const std::array<int32_t, kNativeHeadCount>& delay,
                        const std::array<int32_t, kNativeHeadCount>& reverb) noexcept {
        if (busReady_) bus_.configureSends(delay, reverb);
    }

    void flushCommands() noexcept { engine_.processCommands(); }

    void clearBusTails() noexcept {
        if (busReady_) bus_.clearTails();
    }

    jint renderBus(JNIEnv* env, jfloatArray heads, jint javaHeads, jint nativeHeads, jint audibleHeads,
                   jintArray slots, jfloatArray envelopes, jlong sounding, jint replaced,
                   jfloatArray inputGain, jfloat targetGain, jshortArray output, jfloatArray meters) noexcept {
        if (!busReady_ || heads == nullptr || output == nullptr || meters == nullptr
                || env->GetArrayLength(heads) != kOutputSamples * kNativeHeadCount
                || env->GetArrayLength(output) != kOutputSamples
                || env->GetArrayLength(meters) != 4 + kNativeHeadCount) return -1;
        const bool layersActive = slots != nullptr;
        if (layersActive && !readLayerPlan(env, slots, envelopes, sounding, replaced)) return -1;
        std::array<float, kOutputFrames> gate{};
        if (inputGain != nullptr) {
            if (env->GetArrayLength(inputGain) != kOutputFrames) return -1;
            env->GetFloatArrayRegion(inputGain, 0, kOutputFrames, gate.data());
            if (env->ExceptionCheck()) return -1;
        }
        HeadSources sources{};
        layers_.begin(layersActive ? &layerPlan_ : nullptr);
        for (int32_t head = 0; head < kNativeHeadCount; ++head) {
            const jint bit = 1 << head;
            float* samples;
            if ((nativeHeads & bit) != 0) {
                samples = taps_.data() + head * kOutputSamples;
            } else if ((javaHeads & bit) != 0) {
                samples = busHeads_[head].data();
                env->GetFloatArrayRegion(heads, head * kOutputSamples, kOutputSamples, samples);
                if (env->ExceptionCheck()) return -1;
            } else continue;
            if (layersActive) layerPlan_.amount[head] = layers_.process(
                    head, samples, (audibleHeads & bit) != 0, layerPlan_);
            if (inputGain != nullptr) {
                for (int32_t frame = 0; frame < kOutputFrames; ++frame) {
                    samples[frame * 2] *= gate[frame];
                    samples[frame * 2 + 1] *= gate[frame];
                }
            }
            sources[head] = samples;
        }
        std::array<float, 4> levels{};
        const jint status = bus_.render(sources, targetGain, busPcm_.data(), levels);
        env->SetShortArrayRegion(output, 0, kOutputSamples, busPcm_.data());
        if (env->ExceptionCheck()) return -1;
        env->SetFloatArrayRegion(meters, 0, levels.size(), levels.data());
        if (layersActive && !env->ExceptionCheck()) {
            env->SetFloatArrayRegion(meters, 4, kNativeHeadCount, layerPlan_.amount.data());
        }
        return env->ExceptionCheck() ? -1 : status;
    }

    bool readLayerPlan(JNIEnv* env, jintArray slots, jfloatArray envelopes,
                       jlong sounding, jint replaced) noexcept {
        std::array<jint, kLayerCorners * 5> layout{};
        if (envelopes == nullptr || env->GetArrayLength(slots) != static_cast<jsize>(layout.size())
                || env->GetArrayLength(envelopes) != kLayerEnvelopeSize) return false;
        env->GetIntArrayRegion(slots, 0, layout.size(), layout.data());
        if (env->ExceptionCheck()) return false;
        env->GetFloatArrayRegion(envelopes, 0, kLayerEnvelopeSize, layerEnvelopes_.data());
        if (env->ExceptionCheck()) return false;
        for (int32_t corner = 0; corner < kLayerCorners; ++corner) {
            const int32_t effect = layout[corner * 5];
            if (effect < 0 || effect > static_cast<int32_t>(LayerEffect::BLUR)) return false;
            layerPlan_.corners[corner].effect = static_cast<LayerEffect>(effect);
            std::copy_n(layout.begin() + corner * 5 + 1, 4, layerPlan_.corners[corner].values.begin());
        }
        auto cursor = layerEnvelopes_.begin();
        for (auto& mix : layerPlan_.mixes) {
            for (auto& weights : mix.weights) {
                std::copy_n(cursor, kOutputFrames, weights.begin());
                cursor += kOutputFrames;
            }
            std::copy_n(cursor, kOutputFrames, mix.dry.begin());
            cursor += kOutputFrames;
        }
        std::copy_n(cursor, kNativeHeadCount, layerPlan_.amount.begin());
        cursor += kNativeHeadCount;
        std::copy_n(cursor, kNativeHeadCount, layerPlan_.target.begin());
        layerPlan_.smoothing = cursor[kNativeHeadCount];
        layerPlan_.sounding = sounding;
        layerPlan_.replaced = replaced;
        return true;
    }

    bool renderLoopReader(JNIEnv* env, jint index, jint reset, jint first, jint end,
                          jint outputFrame, jint options, jdoubleArray frames, jfloatArray mix,
                          jfloatArray scrubLeft, jfloatArray scrubRight) noexcept {
        constexpr int header = readers::kLoopHeaderFields;
        constexpr int stride = readers::kLoopFrameFields;
        if (index < 0 || index >= kNativeHeadCount || options < 0 || options > 3
                || first < 0 || end > kOutputFrames || first >= end || frames == nullptr || mix == nullptr
                || env->GetArrayLength(frames) != header + kOutputFrames * stride
                || env->GetArrayLength(mix) != kOutputSamples
                || scrubLeft == nullptr || scrubRight == nullptr
                || env->GetArrayLength(scrubLeft) != kNativeRingCount
                || env->GetArrayLength(scrubRight) != kNativeRingCount) return false;
        const int count = end - first;
        env->GetDoubleArrayRegion(frames, 0, header, readerFrames_.data());
        env->GetDoubleArrayRegion(frames, header + first * stride, count * stride, readerFrames_.data() + header);
        env->GetFloatArrayRegion(mix, first * 2, count * 2, readerMix_.data());
        readers::RingGains filterLeft{}, filterRight{};
        env->GetFloatArrayRegion(scrubLeft, 0, kNativeRingCount, filterLeft.data());
        env->GetFloatArrayRegion(scrubRight, 0, kNativeRingCount, filterRight.data());
        if (env->ExceptionCheck()) return false;
        readers::RingSamples samples{};
        std::copy(engine_.samples().begin(), engine_.samples().end(), samples.begin());
        for (const auto* sample : samples) if (sample == nullptr) return false;

        const readers::LoopBlock block(readerFrames_.data());
        auto& reader = loopOptions_[index];
        reader.reset(reset);
        const int hop = std::max(1, readerRate_ * 28 / 1000);
        for (int frame = 0; frame < count; ++frame) {
            const int offset = first + frame;
            reader.render(samples, block, readerFrames_.data() + header + frame * stride,
                          offset, static_cast<uint32_t>(outputFrame) + offset, hop, index, options,
                          filterLeft, filterRight, readerMix_[frame * 2], readerMix_[frame * 2 + 1]);
        }
        env->SetFloatArrayRegion(mix, first * 2, count * 2, readerMix_.data());
        env->SetFloatArrayRegion(scrubLeft, 0, kNativeRingCount, filterLeft.data());
        env->SetFloatArrayRegion(scrubRight, 0, kNativeRingCount, filterRight.data());
        return !env->ExceptionCheck();
    }

    jlong renderReader(JNIEnv* env, jint index, jint mode, jint reset, jint first, jint end,
                       jdoubleArray frames, jdoubleArray phase, jintArray options, jfloatArray settings,
                       jfloatArray gain, jfloatArray step, jdouble overlap, jfloatArray mix) noexcept {
        if (index < 0 || index >= kNativeHeadCount || mode < 2 || mode > 6 || first < 0 || end > kOutputFrames
                || first >= end || frames == nullptr || options == nullptr || phase == nullptr
                || settings == nullptr || gain == nullptr || step == nullptr || mix == nullptr
                || env->GetArrayLength(frames) != kOutputFrames * kReaderFrameFields
                || env->GetArrayLength(phase) != kNativeRingCount || env->GetArrayLength(options) != 10
                || env->GetArrayLength(settings) != 7
                || env->GetArrayLength(gain) != kNativeRingCount || env->GetArrayLength(step) != kNativeRingCount
                || env->GetArrayLength(mix) != kOutputSamples) return -1;
        const int32_t count = end - first;
        env->GetDoubleArrayRegion(frames, first * kReaderFrameFields, count * kReaderFrameFields, readerFrames_.data());
        if (env->ExceptionCheck()) return -1;
        std::array<jint, 10> controls{};
        env->GetIntArrayRegion(options, 0, controls.size(), controls.data());
        std::array<jfloat, 7> formantControls{};
        env->GetFloatArrayRegion(settings, 0, formantControls.size(), formantControls.data());
        readers::RingGains sourceGain{}, sourceStep{};
        readers::RingPhases wavePosition{};
        if (mode == 2) env->GetDoubleArrayRegion(phase, 0, kNativeRingCount, wavePosition.data());
        env->GetFloatArrayRegion(gain, 0, kNativeRingCount, sourceGain.data());
        env->GetFloatArrayRegion(step, 0, kNativeRingCount, sourceStep.data());
        env->GetFloatArrayRegion(mix, first * 2, count * 2, readerMix_.data());
        if (env->ExceptionCheck()) return -1;
        readers::RingSamples samples{};
        std::copy(engine_.samples().begin(), engine_.samples().end(), samples.begin());
        if (mode != 6) {
            for (const auto* sample : samples) if (sample == nullptr) return -1;
        }

        auto& fissure = fissure_[index];
        if (mode == 6) fissure.configure(readerRate_, reset, index, controls);
        auto& feedback = feedback_[index];
        if (mode == 5) {
            feedback.configure(readerRate_, reset, controls[0], controls[1], controls[2], controls[3], controls[4], index);
        }
        auto& pulsar = pulsars_[index];
        if (pulsarResets_[index] != reset) {
            pulsar.reset();
            pulsarResets_[index] = reset;
        }
        const readers::PulsarSettings pulse{controls[0], controls[1], controls[2], controls[3], controls[4],
                controls[5], controls[6], controls[7], controls[8], controls[9]};
        if (mode == 4) pulsar.set(pulse);
        const readers::WavesetSettings waveset{controls[0], controls[1], controls[2], controls[3], controls[4],
                controls[5], controls[6], controls[7]};
        const readers::FormantControls formant{formantControls[0], formantControls[1], formantControls[2],
                formantControls[3], formantControls[4], formantControls[5], formantControls[6], readerRate_};
        int visualRing = 0;
        for (int32_t frame = 0; frame < count; ++frame) {
            const auto* control = readerFrames_.data() + frame * kReaderFrameFields;
            const float radius = control[0], level = control[1], left = control[2], right = control[3];
            const int32_t sourceFrame = first + frame;
            auto& outL = readerMix_[frame * 2];
            auto& outR = readerMix_[frame * 2 + 1];
            if (mode == 6) {
                fissure.tick(radius, static_cast<float>(control[5]), static_cast<float>(control[4]), static_cast<int>(control[6]));
                outL += fissure.left * 32768.f * level * left;
                outR += fissure.right * 32768.f * level * right;
                continue;
            }
            if (mode == 5) {
                const int event = static_cast<int>(control[6]);
                const int ring = event & 1 ? readers::rounded(radius) : feedback.sampleRing();
                feedback.tick(static_cast<float>(control[5]), event, ring, control[7 + ring], *samples[ring]);
                outL += feedback.left * 32768.f * level * left;
                outR += feedback.right * 32768.f * level * right;
                continue;
            }
            if (mode == 4) {
                readers::RingPhases position{};
                std::copy_n(control + 7, kNativeRingCount, position.begin());
                pulsar.tick(samples, position, radius, readers::kFade, pulse,
                        sourceGain, sourceStep, sourceFrame, overlap, control[4] > 0);
                outL += pulsar.left * level * left;
                outR += pulsar.right * level * right;
                continue;
            }
            const int inner = static_cast<int>(radius);
            const int fraction = static_cast<int>((radius - inner) * 512);
            const int outer = fraction > 0 && inner + 1 < kNativeRingCount ? inner + 1 : inner;
            visualRing = readers::rounded(radius);
            const int joining = static_cast<int>(control[6]);
            for (int ring = inner; ring <= outer; ++ring) {
                const auto& source = *samples[ring];
                const bool joined = (joining & (1 << ring)) != 0;
                float sampleL, sampleR;
                if (mode == 2) {
                    auto& reader = waves_[index][ring];
                    if (joined) reader.cue();
                    const double anchor = joined && control[5] >= 0 ? control[5] : wavePosition[ring];
                    const double stepSize = (source.rate / static_cast<double>(readerRate_)) * control[4];
                    reader.tick(source, waveset, anchor, stepSize, readerRate_);
                    wavePosition[ring] = reader.position();
                    sampleL = reader.left;
                    sampleR = reader.right;
                } else {
                    auto& reader = formants_[index][ring];
                    if (joined) reader.reset();
                    reader.tick(source, control[7 + ring], formant);
                    sampleL = reader.left;
                    sampleR = reader.right;
                }
                float weight = level * readers::kFade[ring == inner ? 512 - fraction : fraction];
                weight *= sourceGain[ring] + sourceStep[ring] * sourceFrame;
                outL += sampleL * weight * left;
                outR += sampleR * weight * right;
            }
        }
        env->SetFloatArrayRegion(mix, first * 2, count * 2, readerMix_.data());
        if (env->ExceptionCheck()) return -1;
        if (mode == 2) {
            env->SetDoubleArrayRegion(phase, 0, kNativeRingCount, wavePosition.data());
            return env->ExceptionCheck() ? -1 : static_cast<jlong>(waves_[index][visualRing].visual(visualRing));
        }
        if (mode == 3) return static_cast<uint32_t>(formants_[index][visualRing].visual);
        if (mode == 5) return feedback.meter();
        if (mode == 6) return fissure.meter();
        return static_cast<jlong>(pulsar.visual());
    }

    jint renderTaps(JNIEnv* env, jfloatArray output, jdoubleArray headStates, jint wanted,
                    jint headOwners, bool directTaps, bool transport, jint touchedHeads, const float* motion,
                    uint32_t motionMask, jint grainLimit) noexcept {
        engine_.render(nullptr, kTapFrames, transport, touchedHeads, motion, motionMask,
                       grainLimit, taps_.data());
        if (engine_.droppedCommands() != 0 || engine_.retirementOverflow() != 0) return 0;
        jint finite = 0;
        for (int32_t head = 0; head < kNativeHeadCount; ++head) {
            const jint bit = 1 << head;
            if ((wanted & bit) == 0) continue;
            const jint offset = head * kTapSamples;
            const auto* tap = taps_.data() + offset;
            bool valid = true, signal = false;
            for (int32_t index = 0; index < kTapSamples; ++index) {
                valid &= std::isfinite(tap[index]);
                signal |= tap[index] != 0.0f;
            }
            if (!valid) {
                invalidRenders_.fetch_add(1, std::memory_order_relaxed);
                continue;
            }
            if (signal) tapSignal_.store(true, std::memory_order_relaxed);
            jint owned = 0;
            if ((headOwners & (bit | (bit << kNativeHeadCount))) != 0) {
                const jint fields = engine_.copyHeadState(head, headState_);
                const jint modeBit = fields == kHeadStateFields ? bit : bit << kNativeHeadCount;
                if (fields != 0 && (headOwners & modeBit) != 0) {
                    const auto stride = static_cast<jsize>(headState_.size());
                    env->SetDoubleArrayRegion(headStates, head * stride, fields, headState_.data());
                    if (env->ExceptionCheck()) return 0;
                    owned = modeBit << kNativeHeadCount;
                }
            }
            if (!directTaps || owned == 0) {
                env->SetFloatArrayRegion(output, offset, kTapSamples, tap);
                if (env->ExceptionCheck()) return 0;
            }
            finite |= bit | owned;
        }
        return finite;
    }

    int32_t render(int32_t frames, const int16_t* reference, int32_t comparisonKind,
                   bool transport, int32_t touchedHeads, const float* motion,
                   uint32_t motionMask, int32_t grainLimit) noexcept {
        if (frames <= 0 || frames > kMaxFrames) {
            invalidRenders_.fetch_add(1, std::memory_order_relaxed);
            return -1;
        }
        engine_.render(shadow_.data(), frames, transport, touchedHeads, motion, motionMask, grainLimit);
        uint64_t checksum = checksum_.load(std::memory_order_relaxed);
        for (int32_t index = 0; index < frames * 2; ++index) {
            const int32_t quantized = static_cast<int32_t>(
                    std::lround(shadow_[index] * 1000000.0f));
            checksum = checksum * 1099511628211ULL ^ static_cast<uint32_t>(quantized);
        }
        checksum_.store(checksum, std::memory_order_relaxed);
        if (reference != nullptr && comparisonKind >= 1 && comparisonKind <= 3) {
            return compare(reference, frames, comparisons_[comparisonKind - 1]);
        }
        return -1;
    }

    int32_t collectRetired() noexcept {
        const int32_t count = engine_.collectRetired();
        retired_.fetch_add(count, std::memory_order_relaxed);
        return count;
    }

    int32_t retired() const noexcept { return retired_.load(std::memory_order_relaxed); }
    int32_t invalidRenders() const noexcept {
        return invalidRenders_.load(std::memory_order_relaxed);
    }
    uint64_t checksum() const noexcept { return checksum_.load(std::memory_order_relaxed); }
    bool signalSeen() const noexcept {
        return tapSignal_.load(std::memory_order_relaxed) || checksum() != 0;
    }

    struct ComparisonSnapshot final {
        int64_t blocks = 0;
        int64_t samples = 0;
        uint64_t squared = 0;
        int32_t maximum = 0;
    };

    ComparisonSnapshot comparison(int32_t kind) const noexcept {
        ComparisonSnapshot result;
        if (kind < 1 || kind > 3) return result;
        const Comparison& comparison = comparisons_[kind - 1];
        result.blocks = comparison.blocks.load(std::memory_order_relaxed);
        result.samples = comparison.samples.load(std::memory_order_relaxed);
        result.squared = comparison.squared.load(std::memory_order_relaxed);
        result.maximum = comparison.maximum.load(std::memory_order_relaxed);
        return result;
    }

    bool shouldReportStatus() noexcept {
        const int64_t callbacks = engine_.callbackCount();
        const int32_t dropped = engine_.droppedCommands();
        const int32_t retired = retired_.load(std::memory_order_relaxed);
        const int32_t overflow = engine_.retirementOverflow();
        const int32_t invalid = invalidRenders_.load(std::memory_order_relaxed);
        const bool signal = signalSeen();
        const int64_t steadyBlocks = comparison(1).blocks;
        const int64_t scrubBlocks = comparison(2).blocks;
        const int64_t grainBlocks = comparison(3).blocks;
        const bool steady = steadyBlocks > 0;
        const bool scrub = scrubBlocks > 0;
        const bool changed = callbacks > 0 && (!reported_ || dropped != reportedDropped_
                || retired != reportedRetired_ || overflow != reportedOverflow_
                || invalid != reportedInvalid_ || signal != reportedSignal_
                || steady != reportedSteady_ || scrub != reportedScrub_
                || (grainBlocks > 0 && reportedGrainBlocks_ == 0)
                || grainBlocks >= reportedGrainBlocks_ + 1024
                || steadyBlocks >= reportedSteadyBlocks_ + 1024
                || scrubBlocks >= reportedScrubBlocks_ + 64);
        if (changed) {
            reported_ = true;
            reportedDropped_ = dropped;
            reportedRetired_ = retired;
            reportedOverflow_ = overflow;
            reportedInvalid_ = invalid;
            reportedSignal_ = signal;
            reportedSteady_ = steady;
            reportedScrub_ = scrub;
            reportedSteadyBlocks_ = steadyBlocks;
            reportedScrubBlocks_ = scrubBlocks;
            reportedGrainBlocks_ = grainBlocks;
        }
        return changed;
    }

private:
    int32_t pcmAt(int32_t index) const noexcept {
        return std::max(-32768, std::min(32767, static_cast<int32_t>(
                std::floor(static_cast<double>(shadow_[index]) * 32768.0 + 0.5))));
    }

    struct Comparison final {
        std::atomic<int64_t> blocks{0};
        std::atomic<int64_t> samples{0};
        std::atomic<uint64_t> squared{0};
        std::atomic<int32_t> maximum{0};
    };

    int32_t compare(const int16_t* reference, int32_t frames, Comparison& comparison) noexcept {
        const int32_t sampleCount = frames * 2;
        uint64_t blockSquared = 0;
        int32_t blockMaximum = 0;
        for (int32_t index = 0; index < sampleCount; ++index) {
            const int32_t rendered = pcmAt(index);
            const int32_t difference = rendered - reference[index];
            const int32_t magnitude = std::abs(difference);
            blockMaximum = std::max(blockMaximum, magnitude);
            blockSquared += static_cast<uint64_t>(static_cast<int64_t>(difference) * difference);
        }
        int32_t maximum = comparison.maximum.load(std::memory_order_relaxed);
        while (maximum < blockMaximum && !comparison.maximum.compare_exchange_weak(
                maximum, blockMaximum, std::memory_order_relaxed, std::memory_order_relaxed)) {}
        const uint64_t total = comparison.squared.load(std::memory_order_relaxed);
        comparison.squared.store(blockSquared > std::numeric_limits<uint64_t>::max() - total
                ? std::numeric_limits<uint64_t>::max() : total + blockSquared,
                std::memory_order_relaxed);
        comparison.samples.fetch_add(sampleCount, std::memory_order_relaxed);
        comparison.blocks.fetch_add(1, std::memory_order_relaxed);
        return blockMaximum;
    }

    static constexpr int32_t kMaxFrames = 256;
    PersistentEngine engine_;
    std::array<readers::Feedback, kNativeHeadCount> feedback_{};
    std::array<readers::Fissure, kNativeHeadCount> fissure_{};
    std::array<readers::Pulsar, kNativeHeadCount> pulsars_{};
    std::array<std::array<readers::Waveset, kNativeRingCount>, kNativeHeadCount> waves_{};
    std::array<std::array<readers::Formant, kNativeRingCount>, kNativeHeadCount> formants_{};
    int32_t readerRate_ = 48000;
    std::array<int32_t, kNativeHeadCount> pulsarResets_{};
    std::array<readers::LoopOptionsReader, kNativeHeadCount> loopOptions_{};
    std::array<double, readers::kLoopHeaderFields + kOutputFrames * readers::kLoopFrameFields> readerFrames_{};
    StereoBlock readerMix_{};
    OutputBus bus_;
    LayerDsp layers_;
    LayerPlan layerPlan_;
    std::array<float, kLayerEnvelopeSize> layerEnvelopes_{};
    std::array<StereoBlock, kNativeHeadCount> busHeads_{};
    std::array<jshort, kOutputSamples> busPcm_{};
    bool busReady_ = false;
    std::array<float, kMaxFrames * 2> shadow_{};
    HeadBlock taps_{};
    HeadState headState_{};
    std::array<Comparison, 3> comparisons_{};
    std::atomic<int32_t> retired_{0};
    std::atomic<int32_t> invalidRenders_{0};
    std::atomic<uint64_t> checksum_{0};
    std::atomic<bool> tapSignal_{false};
    bool reported_ = false;
    int32_t reportedDropped_ = 0;
    int32_t reportedRetired_ = 0;
    int32_t reportedOverflow_ = 0;
    int32_t reportedInvalid_ = 0;
    bool reportedSignal_ = false;
    bool reportedSteady_ = false;
    bool reportedScrub_ = false;
    int64_t reportedSteadyBlocks_ = 0;
    int64_t reportedScrubBlocks_ = 0;
    int64_t reportedGrainBlocks_ = 0;
};

template <typename Type>
Type* fromHandle(jlong handle) noexcept {
    return reinterpret_cast<Type*>(static_cast<uintptr_t>(handle));
}

jlong toHandle(void* pointer) noexcept {
    return static_cast<jlong>(reinterpret_cast<uintptr_t>(pointer));
}

}  // namespace
}  // namespace nout

#if defined(__ANDROID__)
extern "C" JNIEXPORT jstring JNICALL
Java_com_s3g_nout_NoutNative_nativeProbe(JNIEnv* env, jclass) {
    const nout::ProbeStats aaudio = nout::runProbe(oboe::AudioApi::AAudio);
    if (aaudio.result != oboe::Result::OK) {
        char failure[160];
        std::snprintf(failure, sizeof(failure), "native unavailable: %s",
                      oboe::convertToText(aaudio.result));
        return env->NewStringUTF(failure);
    }
    const nout::ProbeStats opensl = nout::runProbe(oboe::AudioApi::OpenSLES);
    const float parity = nout::neonParityError();
    const nout::EngineLifecycleResult lifecycle = nout::runEngineLifecycleProbe();
    char status[320];
    std::snprintf(status, sizeof(status),
                  "AAudio %df/%s cb%d%s · SL %df cb%d · NEON %.1g · Life q%d/r%d/o%d",
                  aaudio.burst, nout::sharingText(aaudio.sharing), aaudio.maxCallback,
                  aaudio.performance == oboe::PerformanceMode::LowLatency ? " low" : "",
                  opensl.burst, opensl.maxCallback, parity, lifecycle.dropped,
                  lifecycle.retired, lifecycle.retirementOverflow);
    __android_log_print(ANDROID_LOG_INFO, "NOUT-native",
                        "%s; AAudio ex=%s cap=%d callbacks=%lld frames=%lld q=%d e=%d; "
                        "OpenSL result=%s cap=%d callbacks=%lld frames=%lld q=%d e=%d; "
                        "Lifecycle callbacks=%lld frames=%lld audible=%d sum=%llx",
                        status, oboe::convertToText(aaudio.exclusiveResult), aaudio.capacity,
                        static_cast<long long>(aaudio.callbacks),
                        static_cast<long long>(aaudio.frames), aaudio.dropped, aaudio.error,
                        oboe::convertToText(opensl.result), opensl.capacity,
                        static_cast<long long>(opensl.callbacks),
                        static_cast<long long>(opensl.frames), opensl.dropped, opensl.error,
                        static_cast<long long>(lifecycle.callbacks),
                        static_cast<long long>(lifecycle.frames), lifecycle.audible ? 1 : 0,
                        static_cast<unsigned long long>(lifecycle.checksum));
    return env->NewStringUTF(status);
}
#endif

extern "C" JNIEXPORT jlong JNICALL
Java_com_s3g_nout_NoutNative_nativeCreateSession(JNIEnv* env, jclass,
                                                  jobjectArray pcmArrays,
                                                  jintArray rates,
                                                  jintArray channels,
                                                  jobjectArray analysis,
                                                  jint outputRate) try {
    if (pcmArrays == nullptr || rates == nullptr || channels == nullptr || analysis == nullptr
            || env->GetArrayLength(pcmArrays) != nout::kNativeRingCount
            || env->GetArrayLength(rates) != nout::kNativeRingCount
            || env->GetArrayLength(channels) != nout::kNativeRingCount
            || env->GetArrayLength(analysis) != nout::kNativeRingCount) return 0;
    std::array<jint, nout::kNativeRingCount> sampleRates{};
    std::array<jint, nout::kNativeRingCount> sampleChannels{};
    env->GetIntArrayRegion(rates, 0, nout::kNativeRingCount, sampleRates.data());
    env->GetIntArrayRegion(channels, 0, nout::kNativeRingCount, sampleChannels.data());
    if (env->ExceptionCheck()) return 0;

    auto session = std::make_unique<nout::LiveSession>(outputRate);
    for (jsize ring = 0; ring < nout::kNativeRingCount; ++ring) {
        auto pcm = static_cast<jshortArray>(env->GetObjectArrayElement(pcmArrays, ring));
        auto data = static_cast<jobjectArray>(env->GetObjectArrayElement(analysis, ring));
        auto sample = nout::copySample(env, pcm, sampleRates[ring], sampleChannels[ring], data);
        if (pcm != nullptr) env->DeleteLocalRef(pcm);
        if (data != nullptr) env->DeleteLocalRef(data);
        if (!sample || !session->engine().installSample(ring, std::move(sample))) return 0;
    }
    return nout::toHandle(session.release());
} catch (const std::bad_alloc&) {
    return 0;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_s3g_nout_NoutNative_nativePrepareSample(JNIEnv* env, jclass,
                                                  jshortArray pcm, jint rate,
                                                  jint channels, jobjectArray analysis) try {
    auto sample = nout::copySample(env, pcm, rate, channels, analysis);
    return sample ? nout::toHandle(sample.release()) : 0;
} catch (const std::bad_alloc&) {
    return 0;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_s3g_nout_NoutNative_nativeInstallPreparedSample(JNIEnv*, jclass,
                                                          jlong sessionHandle,
                                                          jint ring,
                                                          jlong sampleHandle) {
    std::unique_ptr<nout::ImmutableSample> sample(
            nout::fromHandle<nout::ImmutableSample>(sampleHandle));
    nout::LiveSession* session = nout::fromHandle<nout::LiveSession>(sessionHandle);
    return session != nullptr && sample != nullptr
            && session->engine().installSample(ring, std::move(sample));
}

extern "C" JNIEXPORT void JNICALL
Java_com_s3g_nout_NoutNative_nativeFlushCommands(JNIEnv*, jclass, jlong handle) {
    auto* session = nout::fromHandle<nout::LiveSession>(handle);
    if (session != nullptr) session->flushCommands();
}

extern "C" JNIEXPORT void JNICALL
Java_com_s3g_nout_NoutNative_nativeCloseSession(JNIEnv*, jclass, jlong handle) {
    delete nout::fromHandle<nout::LiveSession>(handle);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_s3g_nout_NoutNative_nativePrepareBus(JNIEnv* env, jclass, jlong handle, jint rate,
                                             jintArray packed, jfloat gain) {
    auto* session = nout::fromHandle<nout::LiveSession>(handle);
    nout::OutputSettings settings;
    return session != nullptr && nout::readOutputSettings(env, packed, settings)
            && session->prepareBus(rate, settings, gain);
}

extern "C" JNIEXPORT void JNICALL
Java_com_s3g_nout_NoutNative_nativeConfigureBus(JNIEnv* env, jclass, jlong handle, jintArray packed) {
    auto* session = nout::fromHandle<nout::LiveSession>(handle);
    nout::OutputSettings settings;
    if (session != nullptr && nout::readOutputSettings(env, packed, settings)) session->configureBus(settings);
}

extern "C" JNIEXPORT void JNICALL
Java_com_s3g_nout_NoutNative_nativeConfigureSends(JNIEnv* env, jclass, jlong handle,
                                                jintArray delay, jintArray reverb) {
    auto* session = nout::fromHandle<nout::LiveSession>(handle);
    if (session == nullptr || delay == nullptr || reverb == nullptr
            || env->GetArrayLength(delay) != nout::kNativeHeadCount
            || env->GetArrayLength(reverb) != nout::kNativeHeadCount) return;
    std::array<int32_t, nout::kNativeHeadCount> delayValues{}, reverbValues{};
    env->GetIntArrayRegion(delay, 0, nout::kNativeHeadCount, delayValues.data());
    env->GetIntArrayRegion(reverb, 0, nout::kNativeHeadCount, reverbValues.data());
    if (env->ExceptionCheck()) return;
    session->configureSends(delayValues, reverbValues);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_s3g_nout_NoutNative_nativeRenderBus(JNIEnv* env, jclass, jlong handle, jfloatArray heads,
        jint javaHeads, jint nativeHeads, jint audibleHeads, jintArray slots, jfloatArray envelopes,
        jlong sounding, jint replaced, jfloatArray inputGain, jfloat targetGain, jshortArray output,
        jfloatArray meters) {
    auto* session = nout::fromHandle<nout::LiveSession>(handle);
    return session == nullptr ? -1 : session->renderBus(env, heads, javaHeads, nativeHeads, audibleHeads,
            slots, envelopes, sounding, replaced, inputGain, targetGain, output, meters);
}

extern "C" JNIEXPORT void JNICALL
Java_com_s3g_nout_NoutNative_nativeClearBusTails(JNIEnv*, jclass, jlong handle) {
    auto* session = nout::fromHandle<nout::LiveSession>(handle);
    if (session != nullptr) session->clearBusTails();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_s3g_nout_NoutNative_nativeRenderLoopReader(JNIEnv* env, jclass, jlong handle,
        jint index, jint reset, jint first, jint end, jint outputFrame, jint options,
        jdoubleArray frames, jfloatArray mix, jfloatArray scrubLeft, jfloatArray scrubRight) {
    auto* session = nout::fromHandle<nout::LiveSession>(handle);
    return session != nullptr && session->renderLoopReader(env, index, reset, first, end,
            outputFrame, options, frames, mix, scrubLeft, scrubRight);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_s3g_nout_NoutNative_nativeRenderReader(JNIEnv* env, jclass, jlong handle,
        jint index, jint mode, jint reset, jint first, jint end, jdoubleArray frames, jdoubleArray phase,
        jintArray options, jfloatArray settings, jfloatArray gain, jfloatArray step, jdouble overlap, jfloatArray mix) {
    auto* session = nout::fromHandle<nout::LiveSession>(handle);
    return session == nullptr ? -1 : session->renderReader(env, index, mode, reset, first, end, frames,
            phase, options, settings, gain, step, overlap, mix);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_s3g_nout_NoutNative_nativeFadeTransport(JNIEnv* env, jclass, jshortArray pcm,
                                                 jint position, jint direction, jint frames) {
    if (pcm == nullptr || env->GetArrayLength(pcm) != nout::kOutputSamples
            || frames <= 0 || (direction != -1 && direction != 1)) return false;
    std::array<jshort, nout::kOutputSamples> block{};
    env->GetShortArrayRegion(pcm, 0, block.size(), block.data());
    if (env->ExceptionCheck()) return false;
    for (int sample = 0; sample < nout::kOutputSamples; sample += 2) {
        position = std::clamp(position + direction, 0, frames);
        const float t = static_cast<float>(position) / frames;
        const float gain = t * t * (3 - 2 * t);
        const float left = block[sample] * gain, right = block[sample + 1] * gain;
        block[sample] = static_cast<jshort>(std::floor(static_cast<double>(left) + .5));
        block[sample + 1] = static_cast<jshort>(std::floor(static_cast<double>(right) + .5));
    }
    env->SetShortArrayRegion(pcm, 0, block.size(), block.data());
    return !env->ExceptionCheck();
}

extern "C" JNIEXPORT jint JNICALL
Java_com_s3g_nout_NoutNative_nativeRenderTaps(JNIEnv* env, jclass, jlong handle, jfloatArray output,
        jdoubleArray headStates, jint wanted, jint headOwners, jboolean directTaps, jboolean transport,
        jint touchedHeads, jint motionMask,
        jfloatArray motion, jint grainLimit) {
    auto* session = nout::fromHandle<nout::LiveSession>(handle);
    nout::HeadBlock control;
    if (session == nullptr || output == nullptr
            || env->GetArrayLength(output) != static_cast<jsize>(control.size())
            || (headOwners != 0 && (headStates == nullptr
                    || env->GetArrayLength(headStates)
                        != static_cast<jsize>(nout::HeadState{}.size() * nout::kNativeHeadCount)))
            || !nout::copyMotionBlock(env, motion, motionMask, control)) return 0;
    return session->renderTaps(env, output, headStates, wanted, headOwners, directTaps, transport, touchedHeads,
                              motionMask == 0 ? nullptr : control.data(), motionMask, grainLimit);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_s3g_nout_NoutNative_nativeRenderSession(JNIEnv* env, jclass, jlong handle,
                                                  jshortArray reference, jint frames,
                                                  jint comparisonKind, jboolean transport,
                                                  jint touchedHeads, jint motionMask,
                                                  jfloatArray motion, jint grainLimit) {
    nout::LiveSession* session = nout::fromHandle<nout::LiveSession>(handle);
    if (session == nullptr) return -1;
    constexpr int32_t maxSamples = nout::kTapSamples;
    nout::HeadBlock control;
    const jfloat* motionData = nullptr;
    if (motionMask != 0) {
        if (frames != nout::kTapFrames || !nout::copyMotionBlock(env, motion, motionMask, control)) {
            return -1;
        }
        motionData = control.data();
    }
    std::array<int16_t, maxSamples> copy{};
    if (comparisonKind >= 1 && comparisonKind <= 3 && reference != nullptr
            && frames > 0 && frames <= maxSamples / 2
            && env->GetArrayLength(reference) >= frames * 2) {
        env->GetShortArrayRegion(reference, 0, frames * 2,
                                 reinterpret_cast<jshort*>(copy.data()));
        if (!env->ExceptionCheck()) {
            return session->render(
                    frames, copy.data(), comparisonKind, transport, touchedHeads, motionData,
                    motionMask, grainLimit);
        }
    }
    return session->render(frames, nullptr, 0, transport, touchedHeads, motionData, motionMask, grainLimit);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_s3g_nout_NoutNative_nativeSessionStatus(JNIEnv* env, jclass, jlong handle) {
    nout::LiveSession* session = nout::fromHandle<nout::LiveSession>(handle);
    if (session == nullptr) return env->NewStringUTF("shadow closed");
    session->collectRetired();
    const nout::PersistentEngine& engine = session->engine();
    const nout::LiveSession::ComparisonSnapshot steady = session->comparison(1);
    const nout::LiveSession::ComparisonSnapshot scrub = session->comparison(2);
    const nout::LiveSession::ComparisonSnapshot grains = session->comparison(3);
    const double steadyRms = steady.samples == 0 ? 0.0
            : std::sqrt(steady.squared / static_cast<double>(steady.samples));
    const double scrubRms = scrub.samples == 0 ? 0.0
            : std::sqrt(scrub.squared / static_cast<double>(scrub.samples));
    const double grainRms = grains.samples == 0 ? 0.0
            : std::sqrt(grains.squared / static_cast<double>(grains.samples));
    char status[192];
    std::snprintf(status, sizeof(status),
                  "S%lld a%d q%d r%d o%d x%d p%lld/%d/%.1f t%lld/%d/%.1f g%lld/%d/%.1f",
                  static_cast<long long>(engine.callbackCount()),
                  session->signalSeen() ? 1 : 0, engine.droppedCommands(),
                  session->retired(), engine.retirementOverflow(), session->invalidRenders(),
                  static_cast<long long>(steady.blocks), steady.maximum, steadyRms,
                  static_cast<long long>(scrub.blocks), scrub.maximum, scrubRms,
                  static_cast<long long>(grains.blocks), grains.maximum, grainRms);
#if defined(__ANDROID__)
    if (session->shouldReportStatus()) {
        __android_log_print(ANDROID_LOG_INFO, "NOUT-native",
                            "Shadow callbacks=%lld frames=%lld q=%d retired=%d overflow=%d "
                            "invalid=%d signal=%d sum=%llx steady=%lld/%d/%.2f "
                            "scrub=%lld/%d/%.2f grains=%lld/%d/%.2f",
                            static_cast<long long>(engine.callbackCount()),
                            static_cast<long long>(engine.frameCount()), engine.droppedCommands(),
                            session->retired(), engine.retirementOverflow(), session->invalidRenders(),
                            session->signalSeen() ? 1 : 0,
                            static_cast<unsigned long long>(session->checksum()),
                            static_cast<long long>(steady.blocks), steady.maximum, steadyRms,
                            static_cast<long long>(scrub.blocks), scrub.maximum, scrubRms,
                            static_cast<long long>(grains.blocks), grains.maximum, grainRms);
    }
#endif
    return env->NewStringUTF(status);
}

extern "C" JNIEXPORT void JNICALL
Java_com_s3g_nout_NoutNative_nativeSetSessionOutputRate(JNIEnv*, jclass, jlong handle,
                                                         jint rate) {
    nout::LiveSession* session = nout::fromHandle<nout::LiveSession>(handle);
    if (session != nullptr) session->engine().setOutputRate(rate);
}

extern "C" JNIEXPORT void JNICALL
Java_com_s3g_nout_NoutNative_nativeSetSessionPreparedHead(JNIEnv* env, jclass, jlong handle,
        jint head, jfloat radius, jfloat speed, jdoubleArray phase, jdoubleArray beforeSeek,
        jdouble scrubPhase, jint grainRandom) {
    auto* session = nout::fromHandle<nout::LiveSession>(handle);
    constexpr auto rings = nout::kNativeRingCount;
    if (session == nullptr || env->GetArrayLength(phase) != rings
            || env->GetArrayLength(beforeSeek) != rings) return;
    std::array<double, rings * 2 + 1> clock{};
    env->GetDoubleArrayRegion(phase, 0, rings, clock.data());
    env->GetDoubleArrayRegion(beforeSeek, 0, rings, clock.data() + rings);
    clock.back() = scrubPhase;
    if (!env->ExceptionCheck()) session->engine().setPreparedHead(
            head, radius, speed, clock, static_cast<uint32_t>(grainRandom));
}

extern "C" JNIEXPORT void JNICALL
Java_com_s3g_nout_NoutNative_nativeSetSessionOutputGain(JNIEnv*, jclass, jlong handle,
                                                         jfloat gain) {
    nout::LiveSession* session = nout::fromHandle<nout::LiveSession>(handle);
    if (session != nullptr) session->engine().setOutputGain(gain);
}

extern "C" JNIEXPORT void JNICALL
Java_com_s3g_nout_NoutNative_nativeSetSessionSourceGain(JNIEnv*, jclass, jlong handle,
                                                         jint ring, jfloat gain) {
    nout::LiveSession* session = nout::fromHandle<nout::LiveSession>(handle);
    if (session != nullptr) session->engine().setSourceGain(ring, gain);
}

extern "C" JNIEXPORT void JNICALL
Java_com_s3g_nout_NoutNative_nativeSetSessionLoopSeam(JNIEnv*, jclass, jlong handle,
                                                       jint milliseconds, jfloat duck) {
    nout::LiveSession* session = nout::fromHandle<nout::LiveSession>(handle);
    if (session != nullptr) session->engine().setLoopSeam(milliseconds, duck);
}

extern "C" JNIEXPORT void JNICALL
Java_com_s3g_nout_NoutNative_nativeSetSessionMixer(JNIEnv*, jclass, jlong handle,
                                                    jint head, jfloat level, jfloat pan,
                                                    jboolean muted, jboolean solo) {
    nout::LiveSession* session = nout::fromHandle<nout::LiveSession>(handle);
    if (session != nullptr) session->engine().setHeadMixer(head, level, pan, muted, solo);
}

extern "C" JNIEXPORT void JNICALL
Java_com_s3g_nout_NoutNative_nativeSetSessionPosition(JNIEnv*, jclass, jlong handle,
                                                       jint head, jfloat radius,
                                                       jfloat phase) {
    nout::LiveSession* session = nout::fromHandle<nout::LiveSession>(handle);
    if (session != nullptr) session->engine().setHeadPosition(head, radius, phase);
}

extern "C" JNIEXPORT void JNICALL
Java_com_s3g_nout_NoutNative_nativeSetSessionCuePosition(JNIEnv*, jclass, jlong handle,
                                                        jint head, jfloat phase) {
    auto* session = nout::fromHandle<nout::LiveSession>(handle);
    if (session != nullptr) session->engine().setHeadCuePosition(head, phase);
}

extern "C" JNIEXPORT void JNICALL
Java_com_s3g_nout_NoutNative_nativeSetSessionRate(JNIEnv*, jclass, jlong handle,
                                                   jint head, jfloat rate) {
    nout::LiveSession* session = nout::fromHandle<nout::LiveSession>(handle);
    if (session != nullptr) session->engine().setHeadRate(head, rate);
}

extern "C" JNIEXPORT void JNICALL
Java_com_s3g_nout_NoutNative_nativeSetSessionMode(JNIEnv*, jclass, jlong handle,
                                                   jint head, jint mode, jint flags) {
    nout::LiveSession* session = nout::fromHandle<nout::LiveSession>(handle);
    if (session != nullptr) session->engine().setHeadMode(head, mode, flags);
}

extern "C" JNIEXPORT void JNICALL
Java_com_s3g_nout_NoutNative_nativeSetSessionGrains(JNIEnv*, jclass, jlong handle, jint head,
        jint size, jint density, jint spray, jint spread, jint scatter, jint reverse,
        jfloat pitchRatio, jboolean freeze, jint window) {
    auto* session = nout::fromHandle<nout::LiveSession>(handle);
    if (session == nullptr) return;
    const nout::GrainSettings settings{
            std::clamp(size, 24, 120), std::clamp(density, 4, 240), std::clamp(spray, 0, 20),
            std::clamp(spread, 0, 100), std::clamp(scatter, 0, 100), std::clamp(reverse, 0, 100),
            std::clamp(pitchRatio, 0.25f, 4.0f), freeze != JNI_FALSE, std::clamp(window, 0, nout::kGrainWindows - 1)};
    session->engine().setHeadGrains(head, settings);
}

extern "C" JNIEXPORT void JNICALL
Java_com_s3g_nout_NoutNative_nativeSetSessionScrub(JNIEnv*, jclass, jlong handle,
                                                    jint head, jfloat radius, jfloat phase,
                                                    jfloat velocity, jboolean held,
                                                    jboolean velocityDriven,
                                                    jboolean positionServo, jboolean radialHeld,
                                                    jboolean snapRadius, jboolean refreshTarget,
                                                    jfloat cueAngle, jboolean grainPreview) {
    nout::LiveSession* session = nout::fromHandle<nout::LiveSession>(handle);
    if (session != nullptr) session->engine().setHeadScrub(
            head, radius, phase, velocity, held, velocityDriven, positionServo,
            radialHeld, snapRadius, refreshTarget, cueAngle, grainPreview);
}

extern "C" JNIEXPORT jshortArray JNICALL
Java_com_s3g_nout_NoutNative_nativeRenderLoop(JNIEnv* env, jclass, jobjectArray pcmArrays,
                                               jintArray rates, jintArray channels,
                                               jint frameCount) {
    if (pcmArrays == nullptr || rates == nullptr || channels == nullptr
            || env->GetArrayLength(pcmArrays) != 4 || env->GetArrayLength(rates) != 4
            || env->GetArrayLength(channels) != 4 || frameCount <= 0) {
        return nullptr;
    }
    std::array<jint, 4> sampleRates{};
    std::array<jint, 4> sampleChannels{};
    env->GetIntArrayRegion(rates, 0, 4, sampleRates.data());
    env->GetIntArrayRegion(channels, 0, 4, sampleChannels.data());
    if (env->ExceptionCheck()) return nullptr;

    std::array<nout::ReferenceSample, 4> samples;
    for (jsize ring = 0; ring < 4; ++ring) {
        auto pcm = static_cast<jshortArray>(env->GetObjectArrayElement(pcmArrays, ring));
        if (pcm == nullptr || sampleChannels[ring] < 1 || sampleChannels[ring] > 2
                || sampleRates[ring] < 8000) {
            if (pcm != nullptr) env->DeleteLocalRef(pcm);
            return nullptr;
        }
        auto& sample = samples[ring];
        const jsize length = env->GetArrayLength(pcm);
        if (length < sampleChannels[ring] * 2 || length % sampleChannels[ring] != 0) {
            env->DeleteLocalRef(pcm);
            return nullptr;
        }
        sample.pcm.resize(static_cast<std::size_t>(length));
        env->GetShortArrayRegion(pcm, 0, length,
                                 reinterpret_cast<jshort*>(sample.pcm.data()));
        env->DeleteLocalRef(pcm);
        if (env->ExceptionCheck()) return nullptr;
        sample.rate = sampleRates[ring];
        sample.channels = sampleChannels[ring];
        sample.frames = length / sample.channels;
    }

    jshortArray result = env->NewShortArray(frameCount * 2);
    if (result == nullptr) return nullptr;
    std::vector<int16_t> output(static_cast<std::size_t>(frameCount) * 2);
    nout::renderLoopFixture(samples, frameCount, output.data());
    env->SetShortArrayRegion(result, 0, frameCount * 2,
                             reinterpret_cast<const jshort*>(output.data()));
    return result;
}

extern "C" JNIEXPORT jshortArray JNICALL
Java_com_s3g_nout_NoutNative_nativeRenderGrains(JNIEnv* env, jclass, jobjectArray pcmArrays,
                                                 jintArray rates, jintArray channels,
                                                 jint frameCount) {
    if (pcmArrays == nullptr || rates == nullptr || channels == nullptr
            || env->GetArrayLength(pcmArrays) != 4 || env->GetArrayLength(rates) != 4
            || env->GetArrayLength(channels) != 4 || frameCount <= 0) {
        return nullptr;
    }
    std::array<jint, 4> sampleRates{};
    std::array<jint, 4> sampleChannels{};
    env->GetIntArrayRegion(rates, 0, 4, sampleRates.data());
    env->GetIntArrayRegion(channels, 0, 4, sampleChannels.data());
    if (env->ExceptionCheck()) return nullptr;

    std::array<nout::ReferenceSample, 4> samples;
    for (jsize ring = 0; ring < 4; ++ring) {
        auto pcm = static_cast<jshortArray>(env->GetObjectArrayElement(pcmArrays, ring));
        if (pcm == nullptr || sampleChannels[ring] < 1 || sampleChannels[ring] > 2
                || sampleRates[ring] < 8000) {
            if (pcm != nullptr) env->DeleteLocalRef(pcm);
            return nullptr;
        }
        auto& sample = samples[ring];
        const jsize length = env->GetArrayLength(pcm);
        if (length < sampleChannels[ring] * 2 || length % sampleChannels[ring] != 0) {
            env->DeleteLocalRef(pcm);
            return nullptr;
        }
        sample.pcm.resize(static_cast<std::size_t>(length));
        env->GetShortArrayRegion(pcm, 0, length,
                                 reinterpret_cast<jshort*>(sample.pcm.data()));
        env->DeleteLocalRef(pcm);
        if (env->ExceptionCheck()) return nullptr;
        sample.rate = sampleRates[ring];
        sample.channels = sampleChannels[ring];
        sample.frames = length / sample.channels;
    }

    jshortArray result = env->NewShortArray(frameCount * 2);
    if (result == nullptr) return nullptr;
    std::vector<int16_t> output(static_cast<std::size_t>(frameCount) * 2);
    nout::renderGrainFixture(samples, frameCount, output.data());
    env->SetShortArrayRegion(result, 0, frameCount * 2,
                             reinterpret_cast<const jshort*>(output.data()));
    return result;
}

