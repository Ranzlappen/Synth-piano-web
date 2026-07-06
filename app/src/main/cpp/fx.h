#pragma once

#include <array>
#include <atomic>
#include <cstdint>

namespace synthpiano {

/**
 * Master-bus effect parameters. Atomics so the UI thread updates them
 * lock-free; each effect reads its params once per block. All wet levels
 * default to 0 so the bus is a bit-exact passthrough until the user turns
 * something up.
 */
struct FxParams {
    std::atomic<float> chorusRateHz{0.8f};   // 0.05..3
    std::atomic<float> chorusDepth{0.35f};   // 0..1
    std::atomic<float> chorusWet{0.0f};      // 0..1

    std::atomic<float> delayTimeSec{0.3f};   // 0.05..1
    std::atomic<float> delayFeedback{0.35f}; // 0..0.9
    std::atomic<float> delayWet{0.0f};       // 0..1
    std::atomic<int32_t> delayPingPong{1};   // bool

    std::atomic<float> reverbSize{0.5f};     // 0..1
    std::atomic<float> reverbDamp{0.5f};     // 0..1
    std::atomic<float> reverbWet{0.0f};      // 0..1
};

/**
 * Two-voice stereo chorus: one modulated tap per channel, LFOs in
 * quadrature for width. No feedback, so its tail is the tap length —
 * processing is skipped entirely at wet == 0 (bit-exact passthrough).
 */
class StereoChorus {
public:
    void prepare(float sampleRate);
    void process(float* l, float* r, int32_t numFrames, const FxParams& params);

private:
    // 50 ms at 96 kHz, rounded up to a power of two for cheap wrapping.
    static constexpr int32_t kSize = 8192;
    static constexpr int32_t kMask = kSize - 1;
    std::array<float, kSize> bufL_{};
    std::array<float, kSize> bufR_{};
    int32_t writeIdx_ = 0;
    float lfoPhase_ = 0.0f; // 0..1
    float sampleRate_ = 48000.0f;
};

/**
 * Stereo delay with optional ping-pong cross-feedback. The delay time is
 * slewed with a ~50 ms one-pole toward its target and read with linear
 * interpolation, so time changes glide tape-style instead of clicking.
 * Runs every block (feedback tails must ring out after the input stops);
 * output is exactly the input when wet == 0.
 */
class PingPongDelay {
public:
    void prepare(float sampleRate);
    void process(float* l, float* r, int32_t numFrames, const FxParams& params);

private:
    // 1.0 s at 96 kHz, power of two.
    static constexpr int32_t kSize = 131072;
    static constexpr int32_t kMask = kSize - 1;
    std::array<float, kSize> bufL_{};
    std::array<float, kSize> bufR_{};
    int32_t writeIdx_ = 0;
    float delaySmooth_ = 14400.0f; // samples; slewed toward the target
    float sampleRate_ = 48000.0f;
};

/**
 * Freeverb (Schroeder/Moorer): 8 lowpass-feedback combs + 4 allpasses per
 * channel, right channel detuned by the classic 23-sample spread. Comb and
 * allpass lengths are scaled from the 44.1 kHz tunings to the actual
 * stream rate in [prepare]. Runs every block so the tail rings out;
 * output is exactly the input when wet == 0.
 */
class FreeverbReverb {
public:
    void prepare(float sampleRate);
    void process(float* l, float* r, int32_t numFrames, const FxParams& params);

private:
    static constexpr int32_t kNumCombs = 8;
    static constexpr int32_t kNumAllpasses = 4;
    // Longest 44.1 kHz comb (1617) + stereo spread, scaled to 96 kHz ≈ 3570.
    static constexpr int32_t kMaxCombSize = 4096;
    static constexpr int32_t kMaxAllpassSize = 2048;

    struct Comb {
        std::array<float, kMaxCombSize> buf{};
        int32_t size = 1;
        int32_t idx = 0;
        float filterStore = 0.0f;
        float tick(float input, float feedback, float damp);
    };

    struct Allpass {
        std::array<float, kMaxAllpassSize> buf{};
        int32_t size = 1;
        int32_t idx = 0;
        float tick(float input);
    };

    std::array<Comb, kNumCombs> combL_{};
    std::array<Comb, kNumCombs> combR_{};
    std::array<Allpass, kNumAllpasses> allpassL_{};
    std::array<Allpass, kNumAllpasses> allpassR_{};
};

} // namespace synthpiano
