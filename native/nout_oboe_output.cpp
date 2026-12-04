#include <jni.h>

#include <android/log.h>
#include <oboe/Oboe.h>

#include <algorithm>
#include <array>
#include <atomic>
#include <cstdint>
#include <memory>

#include "spsc_queue.h"

namespace {

constexpr char kTag[] = "NOUT-audio";
constexpr int32_t kFrames = 256;
constexpr int32_t kChannels = 2;
constexpr int32_t kMaxQueuedBlocks = 15;
using Block = std::array<jshort, kFrames * kChannels>;

// The stream holds shared references to this object even during asynchronous errors.
class OutputCallback final : public oboe::AudioStreamDataCallback,
                             public oboe::AudioStreamErrorCallback {
public:
    bool enqueue(const Block& block, int32_t limit) noexcept {
        return blocks_.queuedByProducer() < static_cast<std::size_t>(limit) && blocks_.push(block);
    }

    oboe::DataCallbackResult onAudioReady(oboe::AudioStream*, void* destination,
                                         int32_t frames) noexcept override {
        auto* output = static_cast<jshort*>(destination);
        int32_t filled = 0;
        while (filled < frames) {
            if (offset_ == kFrames) {
                if (!blocks_.pop(current_)) {
                    std::fill_n(output + filled * kChannels, (frames - filled) * kChannels, 0);
                    if (underruns.fetch_add(1, std::memory_order_relaxed) == 0) {
                        firstUnderrunFrame.store(delivered.load(std::memory_order_relaxed) + filled,
                                                std::memory_order_relaxed);
                    }
                    break;
                }
                offset_ = 0;
            }
            const int32_t count = std::min(frames - filled, kFrames - offset_);
            std::copy_n(current_.data() + offset_ * kChannels, count * kChannels,
                        output + filled * kChannels);
            filled += count;
            offset_ += count;
        }
        delivered.fetch_add(filled, std::memory_order_relaxed);
        return oboe::DataCallbackResult::Continue;
    }

    bool onError(oboe::AudioStream*, oboe::Result result) noexcept override {
        error.store(static_cast<int32_t>(result), std::memory_order_release);
        return false; // Oboe stops and closes the disconnected stream.
    }

    std::atomic<int32_t> error{0};
    std::atomic<int32_t> underruns{0};
    std::atomic<int64_t> delivered{0};
    std::atomic<int64_t> firstUnderrunFrame{-1};

private:
    nout::SpscQueue<Block, kMaxQueuedBlocks + 1> blocks_;
    Block current_{};
    int32_t offset_ = kFrames;
};

struct Output final {
    std::shared_ptr<OutputCallback> callback = std::make_shared<OutputCallback>();
    std::shared_ptr<oboe::AudioStream> stream;
    int32_t queueLimit = kMaxQueuedBlocks;
    int32_t playbackQueueLimit = kMaxQueuedBlocks;
    int32_t routeId = 0;

    ~Output() {
        if (!stream) return;
        stream->requestStop();
        stream->close();
        __android_log_print(ANDROID_LOG_INFO, kTag,
                            "Oboe closed delivered=%lld queueUnderruns=%d firstUnderrunFrame=%lld error=%d",
                            static_cast<long long>(callback->delivered.load(std::memory_order_relaxed)),
                            callback->underruns.load(std::memory_order_relaxed),
                            static_cast<long long>(callback->firstUnderrunFrame.load(std::memory_order_relaxed)),
                            callback->error.load(std::memory_order_acquire));
    }
};

Output* fromHandle(jlong handle) noexcept {
    return reinterpret_cast<Output*>(static_cast<uintptr_t>(handle));
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_s3g_nout_NoutNative_nativeOpenOutput(JNIEnv* env, jclass, jintArray config) {
    if (config == nullptr || env->GetArrayLength(config) != 4) return 0;
    auto output = std::make_unique<Output>();
    oboe::AudioStreamBuilder builder;
    builder.setAudioApi(oboe::AudioApi::AAudio)
            ->setDirection(oboe::Direction::Output)
            ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
            ->setSharingMode(oboe::SharingMode::Shared)
            ->setUsage(oboe::Usage::Media)
            ->setContentType(oboe::ContentType::Music)
            ->setChannelCount(kChannels)
            ->setFormat(oboe::AudioFormat::I16)
            ->setPackageName("com.s3g.nout.thor")
            ->setDataCallback(output->callback)
            ->setErrorCallback(output->callback);
    const auto result = builder.openStream(output->stream);
    if (result != oboe::Result::OK || output->stream->getFormat() != oboe::AudioFormat::I16
            || output->stream->getChannelCount() != kChannels) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "Oboe open failed: %s",
                            oboe::convertToText(result));
        return 0;
    }
    const auto& stream = output->stream;
    const int32_t burst = stream->getFramesPerBurst();
    if (burst > 0) stream->setBufferSizeInFrames(2 * burst);
    const int32_t bufferFrames = stream->getBufferSizeInFrames();
    output->queueLimit = std::clamp((bufferFrames + burst + kFrames - 1) / kFrames,
                                    3, kMaxQueuedBlocks);
    output->playbackQueueLimit = std::clamp((burst + kFrames - 1) / kFrames + 2,
                                            3, output->queueLimit);
    output->routeId = stream->getDeviceId();
    const jint info[] = {stream->getSampleRate(), bufferFrames,
                         stream->getPerformanceMode() == oboe::PerformanceMode::LowLatency,
                         output->queueLimit};
    env->SetIntArrayRegion(config, 0, 4, info);
    if (env->ExceptionCheck()) return 0;
    __android_log_print(ANDROID_LOG_INFO, kTag,
                        "Oboe opened device=%d rate=%d burst=%d buffer=%d prime=%d queue=%d",
                        output->routeId, info[0], burst, info[1],
                        output->queueLimit, output->playbackQueueLimit);
    return static_cast<jlong>(reinterpret_cast<uintptr_t>(output.release()));
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_s3g_nout_NoutNative_nativeStartOutput(JNIEnv*, jclass, jlong handle) {
    auto* output = fromHandle(handle);
    const auto result = output->stream->requestStart();
    if (result == oboe::Result::OK) {
        output->queueLimit = output->playbackQueueLimit;
        return true;
    }
    __android_log_print(ANDROID_LOG_WARN, kTag, "Oboe start failed: %s",
                        oboe::convertToText(result));
    return false;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_s3g_nout_NoutNative_nativeEnqueueOutput(JNIEnv* env, jclass, jlong handle,
                                               jshortArray pcm) {
    auto* output = fromHandle(handle);
    if (output->callback->error.load(std::memory_order_acquire) != 0
            || pcm == nullptr || env->GetArrayLength(pcm) != kFrames * kChannels) return -1;
    Block block;
    env->GetShortArrayRegion(pcm, 0, block.size(), block.data());
    if (env->ExceptionCheck()) return -1;
    return output->callback->enqueue(block, output->queueLimit) ? 1 : 0;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_s3g_nout_NoutNative_nativeOutputUnderruns(JNIEnv*, jclass, jlong handle) {
    auto* output = fromHandle(handle);
    const int32_t route = output->stream->getDeviceId();
    if (route != output->routeId) {
        output->routeId = route;
        __android_log_print(ANDROID_LOG_INFO, kTag, "Oboe output route device=%d", route);
    }
    const auto xruns = output->stream->getXRunCount();
    return (xruns ? xruns.value() : 0) + output->callback->underruns.load(std::memory_order_relaxed);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_s3g_nout_NoutNative_nativeRecoverOutputStart(JNIEnv*, jclass, jlong handle) {
    const auto* output = fromHandle(handle);
    if (output->callback->error.load(std::memory_order_acquire) != 0) return 0;
    const auto state = output->stream->getState();
    if (state != oboe::StreamState::Starting) return 0;
    const int32_t before = output->stream->getBufferSizeInFrames();
    const auto resized = output->stream->setBufferSizeInFrames(
            output->stream->getBufferCapacityInFrames());
    if (!resized || resized.value() <= before) return 0;
    __android_log_print(ANDROID_LOG_INFO, kTag, "Oboe startup buffer grew from %d to %d frames",
                        before, resized.value());
    return resized.value();
}

extern "C" JNIEXPORT void JNICALL
Java_com_s3g_nout_NoutNative_nativeCloseOutput(JNIEnv*, jclass, jlong handle) {
    delete fromHandle(handle);
}
