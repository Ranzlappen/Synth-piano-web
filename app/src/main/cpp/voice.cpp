#include "voice.h"

#include <algorithm>
#include <cmath>

namespace synthpiano {

namespace {
inline float midiNoteToHz(int32_t note) {
    // 440 * 2^((n - 69)/12)
    return 440.0f * std::pow(2.0f, (static_cast<float>(note) - 69.0f) / 12.0f);
}
} // namespace

void Voice::prepare(float sampleRate) {
    osc_.reset(sampleRate, 440.0f);
    envelope_.setSampleRate(sampleRate);
    filter_.setSampleRate(sampleRate);
    sampleRate_ = sampleRate;
    currentFreq_ = 440.0f;
    targetFreq_ = 440.0f;
    freqDelta_ = 0.0f;
}

void Voice::noteOn(int32_t midiNote, float velocity, Waveform wf, const AdsrParams& adsr,
                   float glideSec, float velocitySensitivity, float prevHz, float stereoSpread) {
    midiNote_ = midiNote;
    velocity_ = velocity;
    velocitySensitivity_ = velocitySensitivity;

    // Note-based constant-power pan: MIDI 64 dead-center, ±32 semitones to
    // the edges at full spread. Stable per pitch (no per-voice randomness).
    float panPos = stereoSpread * (static_cast<float>(midiNote) - 64.0f) / 32.0f;
    panPos = std::clamp(panPos, -1.0f, 1.0f);
    constexpr float kQuarterPi = 0.78539816339744830962f;
    gainL_ = std::cos((panPos + 1.0f) * kQuarterPi);
    gainR_ = std::sin((panPos + 1.0f) * kQuarterPi);
    sustained_ = false;  // retrigger clears any held-by-pedal state
    targetFreq_ = midiNoteToHz(midiNote);
    if (glideSec > 0.0001f && prevHz > 0.0f && prevHz != targetFreq_) {
        currentFreq_ = prevHz;
        const float frames = std::max(glideSec * sampleRate_, 1.0f);
        freqDelta_ = (targetFreq_ - currentFreq_) / frames;
    } else {
        currentFreq_ = targetFreq_;
        freqDelta_ = 0.0f;
    }
    osc_.setWaveform(wf);
    // The current wheel value is re-applied on the first render block
    // (bendMult_ mismatch check), so a held bend carries into new notes.
    bendMult_ = 1.0f;
    osc_.setFrequency(currentFreq_);
    if (wf == Waveform::Piano) osc_.excite(midiNote);
    envelope_.noteOn(adsr);
    filter_.reset();
}

void Voice::noteOff(const AdsrParams& adsr) {
    envelope_.noteOff(adsr);
}

void Voice::hardKill() {
    midiNote_ = -1;
    envelope_.hardKill();
}

void Voice::renderAdd(float* outL, float* outR, int32_t numFrames, const AdsrParams& adsr,
                      FilterParams& filter, VoiceModParams& mod) {
    if (!envelope_.isActive()) return;

    // Recompute filter coefficients once per audio block. Cheap, no
    // allocation. The LFO cutoff multiplier folds in here; updateCoeffs
    // clamps the product to a stable range.
    filter_.updateCoeffs(filter.cutoffHz.load(std::memory_order_relaxed) * mod.lfoCutoffMult,
                         filter.resonance.load(std::memory_order_relaxed));

    // Velocity-sensitivity gain: lerp(1.0, velocity, sensitivity).
    const float velocityGain = 1.0f + velocitySensitivity_ * (velocity_ - 1.0f);

    // Expression (CC#11) and channel aftertouch fold in here as continuous
    // gain modulators. Read once per block (no per-sample atomic ops). Fixed
    // aftertouch sensitivity of 0.5 — pressure 0 = neutral, pressure 1 = +50%.
    constexpr float kPressureSensitivity = 0.5f;
    const float expression = mod.expression.load(std::memory_order_relaxed);
    const float pressure = mod.channelPressure.load(std::memory_order_relaxed);
    const float gain = velocityGain * expression * (1.0f + kPressureSensitivity * pressure)
                       * mod.lfoAmpGain;

    // Drive: pre-filter tanh saturation. depth=0 is a true bypass (driveAmount==1.0
    // and tanh(x) ≈ x for small x); depth=1 yields a 5x pre-gain into tanh, giving
    // distinctly distorted character. Read once per block to avoid per-sample
    // atomic ops.
    const float drive = mod.drive.load(std::memory_order_relaxed);
    const float driveAmount = 1.0f + drive * 4.0f;
    const bool driveActive = drive > 1e-3f;

    // Pitch modulation: the shared bend wheel (range set by the engine's
    // pitchBendMult) combined with the per-block LFO vibrato multiplier.
    // Retune only when the combined multiplier changed so the steady-state
    // cost is zero; per-block granularity (~2-10 ms) is smooth enough for
    // both a wheel and a sub-20 Hz LFO.
    const float pitchMult = mod.pitchBendMult * mod.lfoPitchMult;
    if (pitchMult != bendMult_) {
        bendMult_ = pitchMult;
        osc_.setFrequency(currentFreq_ * bendMult_);
    }

    for (int32_t i = 0; i < numFrames; ++i) {
        if (freqDelta_ != 0.0f) {
            currentFreq_ += freqDelta_;
            if ((freqDelta_ > 0.0f && currentFreq_ >= targetFreq_) ||
                (freqDelta_ < 0.0f && currentFreq_ <= targetFreq_)) {
                currentFreq_ = targetFreq_;
                freqDelta_ = 0.0f;
            }
            osc_.setFrequency(currentFreq_ * bendMult_);
        }
        const float env = envelope_.tick(adsr);
        float oscSample = osc_.tick();
        if (driveActive) oscSample = std::tanh(oscSample * driveAmount);
        const float filtered = filter_.tick(oscSample);
        const float s = filtered * env * gain;
        outL[i] += s * gainL_;
        outR[i] += s * gainR_;
    }
}

} // namespace synthpiano
