#pragma once

#include <atomic>
#include <cstdint>

namespace synthpiano {

/**
 * One decoded track: 16-bit interleaved PCM kept at the file's own sample
 * rate. malloc'd on the loading (IO) thread; the audio thread only ever
 * reads it. Sample-rate conversion to the output stream happens implicitly
 * through the deck's playback ratio, so no resample pass exists anywhere.
 */
struct DjTrackBuffer {
    int16_t* pcm = nullptr;
    int64_t frames = 0;          // valid frames (set by finishLoad)
    int64_t capacityFrames = 0;  // malloc'd frames
    int32_t channels = 2;
    int32_t sampleRate = 48000;
};

/**
 * One DJ deck: a variable-rate playhead over a DjTrackBuffer with vinyl
 * semantics — the pitch fader changes speed AND pitch (rate), the jog wheel
 * nudges the rate while playing and drags the playhead while scratching.
 * Per-deck 3-band EQ, fader, loop, and peak metering live here too.
 *
 * Threading:
 *  - beginLoad/appendPcm/finishLoad run on ONE loading thread (Dispatchers.IO).
 *  - Control setters run on the UI thread (plain atomics).
 *  - renderAdd runs on the DJ engine's Oboe callback. It resolves the
 *    active slot ONCE per block, so a retired slot is guaranteed unread
 *    two callbacks after it was retired — beginLoad enforces that
 *    quarantine before freeing (cheap RCU without locks on audio).
 */
class DjDeck {
public:
    ~DjDeck();

    /** Output-stream sample rate; called before the stream starts. */
    void prepare(float outSampleRate);

    // --- Loading (single IO thread) -------------------------------------
    bool beginLoad(int32_t sampleRate, int32_t channels, int64_t totalFrames);
    bool appendPcm(const int16_t* interleaved, int64_t frames);
    /** Publish the loaded slot; stops playback and resets the playhead. */
    bool finishLoad();

    // --- Control (UI thread) --------------------------------------------
    void setPlaying(bool p) { playing_.store(p, std::memory_order_relaxed); }
    void seekFrames(double frames) { pendingSeek_.store(frames, std::memory_order_relaxed); }
    /** Vinyl pitch: percent speed deviation, changes tempo AND pitch. */
    void setPitchPercent(float pct) { pitchPercent_.store(pct, std::memory_order_relaxed); }
    /** Momentary rate multiplier from the jog wheel; decays back to 1. */
    void setNudge(float mult) { nudgeMult_.store(mult, std::memory_order_relaxed); }
    void setScratching(bool on) { scratching_.store(on, std::memory_order_relaxed); }
    void setScratchTarget(double frames) { scratchTarget_.store(frames, std::memory_order_relaxed); }
    void setVolume(float v) { volume_.store(v, std::memory_order_relaxed); }
    void setEq(float lowDb, float midDb, float highDb) {
        eqLowDb_.store(lowDb, std::memory_order_relaxed);
        eqMidDb_.store(midDb, std::memory_order_relaxed);
        eqHighDb_.store(highDb, std::memory_order_relaxed);
    }
    /**
     * One-knob DJ filter in [-1, +1]: negative sweeps a low-pass down from
     * 20 kHz to 200 Hz, positive sweeps a high-pass up from 20 Hz to 8 kHz,
     * and a small dead zone around 0 is a true bypass.
     */
    void setFilter(float v) { filter_.store(v, std::memory_order_relaxed); }
    void setLoop(int64_t startFrame, int64_t endFrame, bool on) {
        loopStart_.store(startFrame, std::memory_order_relaxed);
        loopEnd_.store(endFrame, std::memory_order_relaxed);
        loopOn_.store(on, std::memory_order_relaxed);
    }

    // --- UI reads ---------------------------------------------------------
    double positionFrames() const { return position_.load(std::memory_order_relaxed); }
    bool isPlaying() const { return playing_.load(std::memory_order_relaxed); }
    int32_t trackSampleRate() const { return trackSampleRate_.load(std::memory_order_relaxed); }
    int64_t trackFrames() const { return trackFrames_.load(std::memory_order_relaxed); }
    /** Peak magnitude since last call (post-fader, pre-crossfade). */
    float peak() { return peak_.exchange(0.0f, std::memory_order_relaxed); }

    // --- Audio thread -----------------------------------------------------
    /**
     * Mix this deck into outL/outR with [externalGain] (crossfader) applied
     * on top of the deck fader. Must be called every callback even when
     * idle — it advances the callback counter that the slot quarantine
     * relies on.
     */
    void renderAdd(float* outL, float* outR, int32_t numFrames, float externalGain);

private:
    struct Biquad {
        float b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0;
        float z1 = 0, z2 = 0;
        inline float tick(float x) {
            const float y = b0 * x + z1;
            z1 = b1 * x - a1 * y + z2;
            z2 = b2 * x - a2 * y;
            return y;
        }
        void reset() { z1 = z2 = 0; }
    };

    void updateEqCoeffs(float lowDb, float midDb, float highDb);
    void updateFilterCoeffs(float v);
    void readFrame(const DjTrackBuffer& t, double pos, float& l, float& r) const;

    // Double-slot track publish (RCU-lite; see class comment).
    DjTrackBuffer slots_[2]{};
    std::atomic<int32_t> activeSlot_{-1};
    std::atomic<uint64_t> callbackCount_{0};
    uint64_t retiredAt_[2] = {0, 0};   // loading-thread bookkeeping
    int32_t loadSlot_ = -1;            // loading-thread only
    int64_t loadFrames_ = 0;           // loading-thread only

    // Mirrors of the active track's shape for lock-free UI reads.
    std::atomic<int32_t> trackSampleRate_{0};
    std::atomic<int64_t> trackFrames_{0};

    // Control atomics.
    std::atomic<bool> playing_{false};
    std::atomic<double> pendingSeek_{-1.0};
    std::atomic<float> pitchPercent_{0.0f};
    std::atomic<float> nudgeMult_{1.0f};
    std::atomic<bool> scratching_{false};
    std::atomic<double> scratchTarget_{0.0};
    std::atomic<float> volume_{1.0f};
    std::atomic<float> eqLowDb_{0.0f};
    std::atomic<float> eqMidDb_{0.0f};
    std::atomic<float> eqHighDb_{0.0f};
    std::atomic<float> filter_{0.0f};
    std::atomic<int64_t> loopStart_{0};
    std::atomic<int64_t> loopEnd_{0};
    std::atomic<bool> loopOn_{false};

    // Published state.
    std::atomic<double> position_{0.0};
    std::atomic<float> peak_{0.0f};

    // Audio-thread-only state.
    float outSampleRate_ = 48000.0f;
    double playhead_ = 0.0;
    float rateSmoothed_ = 0.0f;   // slewed effective rate
    float playGain_ = 0.0f;       // 5 ms play/pause declick ramp
    float cachedLowDb_ = 0.0f, cachedMidDb_ = 0.0f, cachedHighDb_ = 0.0f;
    bool eqDirty_ = true;
    Biquad eqLowL_, eqMidL_, eqHighL_, eqLowR_, eqMidR_, eqHighR_;
    // One-knob DJ filter (post-EQ). Coefficients recomputed only when the
    // knob moved; filterActive_ mirrors whether we're outside the dead zone.
    float cachedFilter_ = 0.0f;
    bool filterDirty_ = true;
    bool filterActive_ = false;
    Biquad filterL_, filterR_;
    // Short crossfade after a loop wrap to hide the discontinuity.
    double xfadeGhostPos_ = 0.0;
    int32_t xfadeRemaining_ = 0;
    int32_t xfadeTotal_ = 0;
};

} // namespace synthpiano
