#pragma once

#include "envelope.h"
#include "filter.h"
#include "oscillator.h"

#include <atomic>
#include <cstdint>

namespace synthpiano {

/**
 * Engine-wide voice modifiers shared across all voices. Atomic so the
 * UI thread can update values lock-free; voices read once per block in
 * their render loop. Defaults make the modifiers no-ops so existing
 * presets sound identical until the user touches a slider.
 */
struct VoiceModParams {
    std::atomic<float> drive{0.0f};         // 0..1 — pre-filter tanh saturation
    // CC#11 expression: continuous gain multiplier, 0..1. Default 1.0 = neutral.
    std::atomic<float> expression{1.0f};
    // Channel aftertouch: 0..1. Adds 0..pressureSensitivity gain on top of velocity.
    std::atomic<float> channelPressure{0.0f};
    // Pitch-bend wheel: -1..+1. The engine converts this to the
    // pitchBendMult frequency multiplier once per block using the
    // user-configurable bend range. Does not re-pitch the Karplus-Strong
    // (Piano) delay line, which is fixed at excite time.
    std::atomic<float> pitchBend{0.0f};

    // Per-block modulation outputs, written by the engine at the top of each
    // audio callback (before voice rendering) and read by voices inside the
    // same callback. Plain non-atomic floats: they never cross threads.
    // Defaults are exact no-ops.
    float pitchBendMult = 1.0f;  // bend wheel as a frequency multiplier
    float lfoPitchMult = 1.0f;   // LFO frequency multiplier (vibrato)
    float lfoCutoffMult = 1.0f;  // LFO filter-cutoff multiplier (wobble)
    float lfoAmpGain = 1.0f;     // LFO gain multiplier in (0, 1] (tremolo)
};

class Voice {
public:
    void prepare(float sampleRate);

    // [stereoSpread] in [0, 1] places the voice on a note-based constant-
    // power pan (low notes left, high notes right, MIDI 64 centered). The
    // pan position is fixed at noteOn; live spread changes affect the next
    // note, not sounding ones.
    void noteOn(int32_t midiNote, float velocity, Waveform wf, const AdsrParams& adsr,
                float glideSec, float velocitySensitivity, float prevHz, float stereoSpread);
    void noteOff(const AdsrParams& adsr);
    void hardKill();  // immediate cutoff for voice stealing

    // Sustain pedal: while the pedal is held, the engine calls
    // markSustained() in place of noteOff(). When the pedal lifts, the
    // engine walks all voices and calls releaseIfSustained() to release
    // those marked.
    void markSustained() { sustained_ = true; }
    bool isSustained() const { return sustained_; }
    void releaseIfSustained(const AdsrParams& adsr) {
        if (sustained_) {
            sustained_ = false;
            envelope_.noteOff(adsr);
        }
    }

    // Render N samples into outL[]/outR[], summing (so callers can mix many
    // voices). Mono synthesis panned by the constant-power gains fixed at
    // noteOn.
    void renderAdd(float* outL, float* outR, int32_t numFrames, const AdsrParams& adsr,
                   FilterParams& filter, VoiceModParams& mod);

    bool isActive() const { return envelope_.isActive(); }
    int32_t midiNote() const { return midiNote_; }

    // For voice stealing: monotonically increasing tag set at noteOn.
    uint64_t age() const { return age_; }
    void setAge(uint64_t a) { age_ = a; }

    // True if the envelope is in the Releasing or Killing stage (preferred
    // steal target — note-off has already been triggered, so cutting in
    // doesn't truncate a still-attacking voice).
    bool isReleasing() const {
        const auto s = envelope_.stage();
        return s == Envelope::Stage::Releasing || s == Envelope::Stage::Killing;
    }

private:
    Oscillator osc_;
    Envelope envelope_;
    SvfLowpass filter_;
    float velocity_ = 1.0f;
    float velocitySensitivity_ = 1.0f;
    int32_t midiNote_ = -1;
    uint64_t age_ = 0;
    // True between noteOff-while-pedal-held and the pedal lifting.
    // Audio-thread-only state — flipped by the engine's event drain.
    bool sustained_ = false;

    // Glide / portamento (audio-thread only; no atomics).
    float sampleRate_ = 48000.0f;
    float currentFreq_ = 440.0f;
    float targetFreq_ = 440.0f;
    float freqDelta_ = 0.0f;  // per-sample increment toward targetFreq_; 0 when settled
    float bendMult_ = 1.0f;   // last-applied pitch-bend frequency multiplier

    // Constant-power pan gains, fixed at noteOn from the engine's spread.
    float gainL_ = 0.70710678f;
    float gainR_ = 0.70710678f;
};

} // namespace synthpiano
