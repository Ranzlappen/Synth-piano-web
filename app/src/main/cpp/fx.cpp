#include "fx.h"

#include <algorithm>
#include <cmath>

namespace synthpiano {

namespace {
constexpr float kTwoPi = 6.28318530717958647692f;

// Linear-interpolated tap [delaySamps] behind [writeIdx] in a power-of-two
// ring. delaySamps must be < size - 2.
template <int32_t Size>
inline float readTap(const std::array<float, Size>& buf, int32_t writeIdx, float delaySamps) {
    constexpr int32_t mask = Size - 1;
    const float pos = static_cast<float>(writeIdx) + static_cast<float>(Size) - delaySamps;
    const int32_t i0 = static_cast<int32_t>(pos); // pos > 0 by construction
    const float frac = pos - static_cast<float>(i0);
    const float a = buf[i0 & mask];
    const float b = buf[(i0 + 1) & mask];
    return a + frac * (b - a);
}
} // namespace

// ---------------------------------------------------------------- chorus --

void StereoChorus::prepare(float sampleRate) {
    sampleRate_ = sampleRate;
    bufL_.fill(0.0f);
    bufR_.fill(0.0f);
    writeIdx_ = 0;
    lfoPhase_ = 0.0f;
}

void StereoChorus::process(float* l, float* r, int32_t numFrames, const FxParams& params) {
    const float wet = params.chorusWet.load(std::memory_order_relaxed);
    const float rate = params.chorusRateHz.load(std::memory_order_relaxed);
    const float depth = params.chorusDepth.load(std::memory_order_relaxed);

    const float lfoInc = rate / sampleRate_;
    // 15 ms center tap, modulated by up to ±8 ms — classic ensemble territory.
    const float baseSamps = 0.015f * sampleRate_;
    const float depthSamps = 0.008f * sampleRate_ * depth;
    const bool active = wet > 1e-4f;

    for (int32_t i = 0; i < numFrames; ++i) {
        // Always write, so the line is warm the instant wet comes up.
        bufL_[writeIdx_] = l[i];
        bufR_[writeIdx_] = r[i];
        if (active) {
            float phR = lfoPhase_ + 0.25f; // quadrature for stereo width
            if (phR >= 1.0f) phR -= 1.0f;
            const float dL = baseSamps + depthSamps * std::sin(lfoPhase_ * kTwoPi);
            const float dR = baseSamps + depthSamps * std::sin(phR * kTwoPi);
            l[i] += wet * readTap<kSize>(bufL_, writeIdx_, dL);
            r[i] += wet * readTap<kSize>(bufR_, writeIdx_, dR);
        }
        writeIdx_ = (writeIdx_ + 1) & kMask;
        lfoPhase_ += lfoInc;
        if (lfoPhase_ >= 1.0f) lfoPhase_ -= 1.0f;
    }
}

// ----------------------------------------------------------------- delay --

void PingPongDelay::prepare(float sampleRate) {
    sampleRate_ = sampleRate;
    bufL_.fill(0.0f);
    bufR_.fill(0.0f);
    writeIdx_ = 0;
    delaySmooth_ = 0.3f * sampleRate;
}

void PingPongDelay::process(float* l, float* r, int32_t numFrames, const FxParams& params) {
    const float wet = params.delayWet.load(std::memory_order_relaxed);
    const float feedback = params.delayFeedback.load(std::memory_order_relaxed);
    const float timeSec = params.delayTimeSec.load(std::memory_order_relaxed);
    const bool pingPong = params.delayPingPong.load(std::memory_order_relaxed) != 0;

    const float targetSamps = std::clamp(timeSec * sampleRate_, 16.0f,
                                         static_cast<float>(kSize - 4));
    // ~50 ms one-pole toward the target: time changes glide, tape-style.
    const float slew = 1.0f / (0.05f * sampleRate_);

    for (int32_t i = 0; i < numFrames; ++i) {
        delaySmooth_ += slew * (targetSamps - delaySmooth_);
        const float tapL = readTap<kSize>(bufL_, writeIdx_, delaySmooth_);
        const float tapR = readTap<kSize>(bufR_, writeIdx_, delaySmooth_);
        // Ping-pong crosses the feedback paths so each repeat swaps sides.
        const float fbIntoL = pingPong ? tapR : tapL;
        const float fbIntoR = pingPong ? tapL : tapR;
        // The line is always fed (even at wet 0) so echoes begin from the
        // notes just played, not from silence, when wet comes up.
        bufL_[writeIdx_] = l[i] + fbIntoL * feedback;
        bufR_[writeIdx_] = r[i] + fbIntoR * feedback;
        l[i] += wet * tapL;
        r[i] += wet * tapR;
        writeIdx_ = (writeIdx_ + 1) & kMask;
    }
}

// ---------------------------------------------------------------- reverb --

float FreeverbReverb::Comb::tick(float input, float feedback, float damp) {
    const float output = buf[idx];
    // One-pole lowpass in the feedback loop: higher damp = darker tail.
    filterStore = output * (1.0f - damp) + filterStore * damp;
    buf[idx] = input + filterStore * feedback;
    if (++idx >= size) idx = 0;
    return output;
}

float FreeverbReverb::Allpass::tick(float input) {
    const float bufout = buf[idx];
    const float output = bufout - input;
    buf[idx] = input + bufout * 0.5f;
    if (++idx >= size) idx = 0;
    return output;
}

void FreeverbReverb::prepare(float sampleRate) {
    // Canonical Freeverb tunings are for 44.1 kHz; scale to the stream rate
    // so the room dimensions (in seconds) stay put across devices.
    static constexpr int32_t kCombTuning[kNumCombs] = {
        1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617,
    };
    static constexpr int32_t kAllpassTuning[kNumAllpasses] = {556, 441, 341, 225};
    static constexpr int32_t kStereoSpread = 23;

    const float scale = sampleRate / 44100.0f;
    for (int32_t i = 0; i < kNumCombs; ++i) {
        const int32_t base = static_cast<int32_t>(kCombTuning[i] * scale);
        combL_[i].size = std::clamp(base, 8, kMaxCombSize);
        combR_[i].size = std::clamp(base + static_cast<int32_t>(kStereoSpread * scale),
                                    8, kMaxCombSize);
        combL_[i].buf.fill(0.0f);
        combR_[i].buf.fill(0.0f);
        combL_[i].idx = combR_[i].idx = 0;
        combL_[i].filterStore = combR_[i].filterStore = 0.0f;
    }
    for (int32_t i = 0; i < kNumAllpasses; ++i) {
        const int32_t base = static_cast<int32_t>(kAllpassTuning[i] * scale);
        allpassL_[i].size = std::clamp(base, 8, kMaxAllpassSize);
        allpassR_[i].size = std::clamp(base + static_cast<int32_t>(kStereoSpread * scale),
                                       8, kMaxAllpassSize);
        allpassL_[i].buf.fill(0.0f);
        allpassR_[i].buf.fill(0.0f);
        allpassL_[i].idx = allpassR_[i].idx = 0;
    }
}

void FreeverbReverb::process(float* l, float* r, int32_t numFrames, const FxParams& params) {
    const float wet = params.reverbWet.load(std::memory_order_relaxed);
    const float size = params.reverbSize.load(std::memory_order_relaxed);
    const float damp = params.reverbDamp.load(std::memory_order_relaxed);

    // Freeverb's canonical mappings.
    const float feedback = 0.7f + 0.28f * std::clamp(size, 0.0f, 1.0f);
    const float dampCoeff = 0.4f * std::clamp(damp, 0.0f, 1.0f);
    constexpr float kFixedGain = 0.015f; // input attenuation into the comb bank
    constexpr float kWetScale = 3.0f;    // canonical scalewet

    for (int32_t i = 0; i < numFrames; ++i) {
        const float input = (l[i] + r[i]) * 0.5f * kFixedGain;
        float outL = 0.0f;
        float outR = 0.0f;
        for (int32_t c = 0; c < kNumCombs; ++c) {
            outL += combL_[c].tick(input, feedback, dampCoeff);
            outR += combR_[c].tick(input, feedback, dampCoeff);
        }
        for (int32_t a = 0; a < kNumAllpasses; ++a) {
            outL = allpassL_[a].tick(outL);
            outR = allpassR_[a].tick(outR);
        }
        l[i] += wet * kWetScale * outL;
        r[i] += wet * kWetScale * outR;
    }
}

} // namespace synthpiano
