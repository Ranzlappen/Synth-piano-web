#include "dj_engine.h"

#include <android/log.h>

#include <algorithm>
#include <cmath>
#include <cstring>

#define LOG_TAG "DjEngine"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace synthpiano {

namespace {
constexpr float kHalfPi = 1.57079632679489661923f;

// Transparent below the knee, then a tanh knee that saturates toward 1.
// Continuous in value and slope at the knee, unlike a bare tanh (which
// would already compress a single full-scale deck by ~24%).
inline float softClip(float x) {
    constexpr float kKnee = 0.95f;
    const float a = std::fabs(x);
    if (a <= kKnee) return x;
    const float over = (a - kKnee) / (1.0f - kKnee);
    const float shaped = kKnee + (1.0f - kKnee) * std::tanh(over);
    return x < 0 ? -shaped : shaped;
}
} // namespace

DjEngine::~DjEngine() {
    stop();
}

bool DjEngine::start() {
    if (stream_) return true;
    oboe::AudioStreamBuilder builder;
    builder.setDirection(oboe::Direction::Output)
        ->setPerformanceMode(oboe::PerformanceMode::None)
        ->setSharingMode(oboe::SharingMode::Shared)
        ->setFormat(oboe::AudioFormat::Float)
        ->setChannelCount(oboe::ChannelCount::Stereo)
        ->setSampleRate(48000)
        ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
        ->setUsage(oboe::Usage::Media)
        ->setCallback(this);

    oboe::Result result = builder.openStream(stream_);
    if (result != oboe::Result::OK) {
        LOGE("openStream failed: %s", oboe::convertToText(result));
        return false;
    }

    sampleRate_.store(stream_->getSampleRate(), std::memory_order_release);
    deckA_.prepare(static_cast<float>(stream_->getSampleRate()));
    deckB_.prepare(static_cast<float>(stream_->getSampleRate()));

    // 4 bursts of headroom: the DJ path prefers robustness over latency.
    const int32_t targetBuffer = stream_->getFramesPerBurst() * 4;
    const auto bufResult = stream_->setBufferSizeInFrames(targetBuffer);
    if (bufResult) {
        LOGI("DJ stream opened: rate=%d burst=%d buffer=%d", stream_->getSampleRate(),
             stream_->getFramesPerBurst(), bufResult.value());
    }

    result = stream_->requestStart();
    if (result != oboe::Result::OK) {
        LOGE("requestStart failed: %s", oboe::convertToText(result));
        stream_->close();
        stream_.reset();
        return false;
    }
    return true;
}

void DjEngine::stop() {
    if (!stream_) return;
    stream_->requestStop();
    stream_->close();
    stream_.reset();
}

oboe::DataCallbackResult DjEngine::onAudioReady(oboe::AudioStream* /*stream*/, void* audioData,
                                                int32_t numFrames) {
    auto* out = static_cast<float*>(audioData);

    constexpr int32_t kMaxBurstFrames = 2048;
    float scratchL[kMaxBurstFrames];
    float scratchR[kMaxBurstFrames];
    if (numFrames > kMaxBurstFrames) numFrames = kMaxBurstFrames;
    std::memset(scratchL, 0, sizeof(float) * numFrames);
    std::memset(scratchR, 0, sizeof(float) * numFrames);

    // Equal-power crossfade — same cos/sin math the Kotlin engine used.
    const float xf = std::clamp(crossfader_.load(std::memory_order_relaxed), 0.0f, 1.0f);
    const float gainA = std::cos(xf * kHalfPi);
    const float gainB = std::sin(xf * kHalfPi);

    deckA_.renderAdd(scratchL, scratchR, numFrames, gainA);
    deckB_.renderAdd(scratchL, scratchR, numFrames, gainB);

    const float master = master_.load(std::memory_order_relaxed);
    float localPeak = 0.0f;
    for (int32_t i = 0; i < numFrames; ++i) {
        const float l = softClip(scratchL[i] * master);
        const float r = softClip(scratchR[i] * master);
        out[2 * i + 0] = l;
        out[2 * i + 1] = r;
        const float mag = std::max(std::fabs(l), std::fabs(r));
        if (mag > localPeak) localPeak = mag;
    }

    float prev = peak_.load(std::memory_order_relaxed);
    while (localPeak > prev &&
           !peak_.compare_exchange_weak(prev, localPeak, std::memory_order_relaxed)) {
    }

    return oboe::DataCallbackResult::Continue;
}

void DjEngine::onErrorAfterClose(oboe::AudioStream* /*stream*/, oboe::Result error) {
    LOGW("DJ stream closed with error: %s", oboe::convertToText(error));
    sampleRate_.store(0, std::memory_order_release);
    stream_.reset();
}

} // namespace synthpiano
