#pragma once

#include <array>
#include <atomic>
#include <cstdint>
#include <memory>
#include <vector>

#include "spsc_queue.h"

namespace nout {

constexpr int32_t kNativeRingCount = 4;
constexpr int32_t kNativeHeadCount = 4;
constexpr int32_t kGrainVoiceCount = 32;
constexpr int32_t kHeadStateFields = kNativeRingCount + 5;
constexpr int32_t kGrainStateHeader = kHeadStateFields + 3;
constexpr int32_t kGrainVoiceFields = 14;
constexpr int32_t kGrainWindows = 5;
using HeadState = std::array<double, kGrainStateHeader + kGrainVoiceCount * kGrainVoiceFields>;

/** PCM storage is constructed off the real-time thread and never mutated. */
struct WaveMap {
    std::vector<float> crossing;
    std::vector<int16_t> peak;

    int find(double frame) const noexcept;
};

struct FormantBank {
    std::vector<float> periods, confidence, marks;
    double hopScale = 0;

    float periodAt(double position) const noexcept;
    float confidenceAt(double position) const noexcept;
    double markAt(double position, float period) const noexcept;
};

struct ImmutableSample final {
    ImmutableSample(std::vector<int16_t>&& data, int32_t sampleRate, int32_t channelCount);

    const std::vector<int16_t> pcm;
    const int32_t rate;
    const int32_t channels;
    const int32_t frames;
    const uint64_t serial;
    std::array<WaveMap, 5> wavesets{};
    FormantBank formant;
    mutable std::atomic<int32_t> readers{0};
};

enum class EngineCommandType : uint8_t {
    InstallSample,
    OutputRate,
    OutputGain,
    SourceGain,
    LoopSeam,
    HeadMixer,
    HeadPosition,
    HeadCuePosition,
    HeadRate,
    HeadMode,
    HeadGrains,
    HeadScrub,
    PreparedHead
};

struct GrainSettings final {
    int32_t size = 70, density = 20, spray = 5, spread = 0, scatter = 0, reverse = 0;
    float pitchRatio = 1.0f;
    bool freeze = false;
    int32_t window = 0;
};

/** Plain command payload suitable for the bounded Java/control-to-callback queue. */
struct EngineCommand final {
    EngineCommandType type{};
    uint8_t index = 0;
    uint16_t flags = 0;
    int32_t integer = 0;
    float first = 0.0f;
    float second = 0.0f;
    float third = 0.0f;
    float cueAngle = 0.0f;
    uint32_t grainRandom = 0;
    GrainSettings grains{};
    std::array<double, kNativeRingCount * 2 + 1> preparedClock{};
    ImmutableSample* sample = nullptr;
};

struct EngineLifecycleResult final {
    int32_t dropped = 0;
    int32_t retired = 0;
    int32_t retirementOverflow = 0;
    int64_t callbacks = 0;
    int64_t frames = 0;
    uint64_t checksum = 0;
    bool audible = false;
};

class PersistentEngine final {
public:
    explicit PersistentEngine(int32_t outputRate) noexcept;
    ~PersistentEngine();

    PersistentEngine(const PersistentEngine&) = delete;
    PersistentEngine& operator=(const PersistentEngine&) = delete;

    bool installSample(int32_t ring, std::unique_ptr<ImmutableSample> sample) noexcept;
    bool setOutputRate(int32_t rate) noexcept;
    bool setOutputGain(float gain) noexcept;
    bool setSourceGain(int32_t ring, float gain) noexcept;
    bool setLoopSeam(int32_t milliseconds, float duck) noexcept;
    bool setHeadMixer(int32_t head, float level, float pan, bool muted, bool solo) noexcept;
    bool setHeadPosition(int32_t head, float radius, float phase) noexcept;
    bool setHeadCuePosition(int32_t head, float phase) noexcept;
    bool setHeadRate(int32_t head, float rate) noexcept;
    bool setHeadMode(int32_t head, int32_t mode, int32_t flags) noexcept;
    bool setHeadGrains(int32_t head, const GrainSettings& settings) noexcept;
    bool setHeadScrub(int32_t head, float radius, float phase,
                      float velocity, bool held, bool velocityDriven,
                      bool positionServo, bool radialHeld, bool snapRadius,
                      bool refreshTarget, float cueAngle = -1.0f, bool grainPreview = false) noexcept;
    bool setPreparedHead(int32_t head, float radius, float speed,
                         const std::array<double, kNativeRingCount * 2 + 1>& clock,
                         uint32_t grainRandom) noexcept;

    /** Consumer entry point. No allocation, locks, I/O, or JNI work. */
    void render(float* output, int32_t frameCount, bool transport, int32_t touchedHeads,
                const float* motion = nullptr, uint32_t motionMask = 0,
                int32_t grainLimit = 96000, float* headTaps = nullptr) noexcept;

    /** Block-boundary state for resuming the Java head renderer. */
    int32_t copyHeadState(int32_t index, HeadState& state) const noexcept;

    /** Control-thread reclamation for samples retired by render(). */
    int32_t collectRetired() noexcept;

    int32_t droppedCommands() const noexcept;
    int32_t retirementOverflow() const noexcept;
    int64_t callbackCount() const noexcept;
    int64_t frameCount() const noexcept;
    const std::array<ImmutableSample*, kNativeRingCount>& samples() const noexcept { return samples_; }

private:
    struct GrainVoice final {
        int32_t inner = 0, outer = 0, age = 0, length = 0, window = 0;
        float innerGain = 0.0f, outerGain = 0.0f, windowScale = 0.0f;
        float left = 1.0f, right = 1.0f;
        double a = 0.0, b = 0.0, advanceA = 0.0, advanceB = 0.0;
        bool active() const noexcept { return age < length; }
    };

    struct GrainReader final {
        std::array<GrainVoice, kGrainVoiceCount> voices{};
        uint32_t rng = 0;
        int32_t remaining = 0, timingOffset = 0, previewRemaining = 0;
        float handAngle = 0.0f;
        bool cuePending = false, auditionCue = false;

        void cue() noexcept { remaining = timingOffset = 0; }
        void reset() noexcept;
        float random() noexcept;
    };

    struct Head final {
        std::array<double, kNativeRingCount> phase{};
        std::array<double, kNativeRingCount> beforeSeek{};
        std::array<double, kNativeRingCount> previewPhase{};
        float radius = 0.0f;
        float manualRadius = 0.0f;
        float previewRadius = 0.0f;
        float rate = 1.0f;
        float speed = 1.0f;
        float level = 0.0f;
        float gain = 0.0f;
        float panLeft = 1.0f;
        float panRight = 1.0f;
        float targetPanLeft = 1.0f;
        float targetPanRight = 1.0f;
        double scrubPhase = 0.0;
        float scrubTarget = 0.0f;
        float scrubVelocity = 0.0f;
        float scrubTargetVelocity = 0.0f;
        float touchMix = 0.0f;
        std::array<float, kNativeRingCount> scrubFilterLeft{};
        std::array<float, kNativeRingCount> scrubFilterRight{};
        int32_t scrubHoldFrames = 0;
        int32_t mode = 0;
        int32_t targetMode = 0;
        int32_t flags = 0;
        GrainSettings grains{};
        GrainReader grainReader{};
        bool muted = true;
        bool solo = false;
        bool radialHeld = false;
        bool angularHeld = false;
        bool auditioning = false;
        bool scrubbing = false;
        bool scrubVelocityDriven = false;
        bool scrubPositionServo = false;
        bool scrubTargetValid = false;
    };

    bool push(const EngineCommand& command) noexcept;
    void processCommands() noexcept;
    void apply(const EngineCommand& command) noexcept;
    void readRing(int32_t ring, double phase, float gain,
                  float left, float right, float& mixLeft, float& mixRight) const noexcept;
    void readScrubRing(Head& head, int32_t ring, float gain,
                       float& mixLeft, float& mixRight) const noexcept;
    void beginScrub(Head& head) noexcept;
    void targetMotionScrub(Head& head, float phase) const noexcept;
    void renderLoop(Head& head, const std::array<double, kNativeRingCount>& phase,
                    bool scratch, float& left, float& right) const noexcept;
    void launchGrain(Head& head, const std::array<double, kNativeRingCount>& phase,
                     int32_t length, float gain) const noexcept;
    void renderGrains(Head& head, const std::array<double, kNativeRingCount>& phase,
                      int32_t length, int32_t interval, float gain, bool running,
                      float& left, float& right) const noexcept;
    void updateScrub(Head& head, bool active) noexcept;
    static float cubicSample(const ImmutableSample& sample, double position,
                             int32_t channel, bool wrapEdge) noexcept;
    static float sampleAt(const ImmutableSample& sample, int32_t frame,
                          int32_t channel, bool wrapEdge) noexcept;
    static double wrap(double phase) noexcept;

    static constexpr std::size_t kCommandCapacity = 256;
    static constexpr std::size_t kRetiredCapacity = 1024;
    SpscQueue<EngineCommand, kCommandCapacity> commands_;
    // Reverse-direction SPSC: callback produces retired samples, control collects them.
    SpscQueue<ImmutableSample*, kRetiredCapacity> retired_;
    std::atomic<int32_t> retirementCredits_{static_cast<int32_t>(kRetiredCapacity - 1)};
    std::array<ImmutableSample*, kNativeRingCount> samples_{};
    std::array<float, kNativeRingCount> sourceGain_{1.0f, 1.0f, 1.0f, 1.0f};
    std::array<float, kNativeRingCount> sourceTarget_{1.0f, 1.0f, 1.0f, 1.0f};
    std::array<float, kNativeRingCount> sourceAtFrame_{};
    std::array<float, kNativeRingCount> join_{}, joinAtFrame_{};
    std::array<double, kNativeRingCount> advance_{};
    std::array<Head, kNativeHeadCount> heads_{};
    std::array<float, 513> fade_{};
    std::array<std::array<float, 512>, kGrainWindows> grainWindow_{};
    std::atomic<int32_t> droppedCommands_{0};
    std::atomic<int32_t> retirementOverflow_{0};
    std::atomic<int64_t> callbackCount_{0};
    std::atomic<int64_t> frameCount_{0};
    int32_t outputRate_ = 48000;
    int32_t joinMs_ = 3;
    float outputTarget_ = 1.0f;
    float outputGain_ = 1.0f;
    float clockSlew_ = 220.0f / 48000.0f;
    float spatialSlew_ = 160.0f / 48000.0f;
    float scrubVelocityAttack_ = 0.0f;
    float scrubVelocityBrake_ = 0.0f;
    float scrubMixAttack_ = 0.0f;
    float scrubMixRelease_ = 0.0f;
    float limiterGain_ = 1.0f;
    float limiterRelease_ = 0.0f;
    float seamDuck_ = 0.0f;
    float seamDuckTarget_ = 0.0f;
    float seamDuckAtFrame_ = 0.0f;
};

EngineLifecycleResult runEngineLifecycleProbe();

}  // namespace nout
