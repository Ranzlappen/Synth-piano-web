#pragma once

#include "dj_deck.h"

#include <oboe/Oboe.h>

#include <atomic>
#include <cstdint>
#include <memory>

namespace synthpiano {

/**
 * Two-deck DJ engine with its OWN Oboe stream and callback — a fully
 * separate object from SynthEngine (the decoupling convention survives the
 * MediaPlayer removal; only the transport changed). The DJ path tolerates
 * ~20 ms latency, so the stream trades LowLatency for underrun robustness:
 * PerformanceMode::None with a 4-burst buffer.
 *
 * The audio-thread rules are the same as the synth callback: no
 * allocation, no locks, no JNI.
 */
class DjEngine : public oboe::AudioStreamCallback {
public:
    ~DjEngine() override;

    bool start();
    void stop();

    DjDeck& deck(int32_t which) { return which == 0 ? deckA_ : deckB_; }

    /** 0 = full A, 1 = full B; equal-power (cos/sin) blend. */
    void setCrossfader(float x) { crossfader_.store(x, std::memory_order_relaxed); }
    void setMaster(float m) { master_.store(m, std::memory_order_relaxed); }

    int32_t sampleRate() const { return sampleRate_.load(std::memory_order_relaxed); }
    float masterPeak() { return peak_.exchange(0.0f, std::memory_order_relaxed); }

    oboe::DataCallbackResult onAudioReady(oboe::AudioStream* stream, void* audioData,
                                          int32_t numFrames) override;
    void onErrorAfterClose(oboe::AudioStream* stream, oboe::Result error) override;

private:
    std::shared_ptr<oboe::AudioStream> stream_;
    DjDeck deckA_{};
    DjDeck deckB_{};
    std::atomic<float> crossfader_{0.5f};
    std::atomic<float> master_{1.0f};
    std::atomic<int32_t> sampleRate_{48000};
    std::atomic<float> peak_{0.0f};
};

} // namespace synthpiano
