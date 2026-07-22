#include "synth_engine.h"

#include <android/log.h>

#include <algorithm>
#include <cmath>
#include <cstring>

#define LOG_TAG "SynthEngine"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace synthpiano {

SynthEngine::SynthEngine() = default;

void SynthEngine::setEnvelopeShape(const float* vertices, int32_t numVertices, int32_t sustainIndex) {
    if (!vertices || numVertices < 1) return;
    EnvelopeParams::Snapshot s{};
    s.numVertices = std::min(static_cast<int32_t>(EnvelopeParams::kMaxVertices), numVertices);
    s.sustainIndex = std::max(0, std::min(s.numVertices - 1, sustainIndex));
    for (int32_t i = 0; i < s.numVertices; ++i) {
        s.timeSec[i] = vertices[i * 3 + 0];
        s.level[i]   = vertices[i * 3 + 1];
        s.curve[i]   = vertices[i * 3 + 2];
    }
    envelope_.writeShape(s);
}

SynthEngine::~SynthEngine() {
    stop();
}

bool SynthEngine::start() {
    oboe::AudioStreamBuilder builder;
    builder.setDirection(oboe::Direction::Output)
        ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
        ->setSharingMode(oboe::SharingMode::Exclusive)
        ->setFormat(oboe::AudioFormat::Float)
        ->setChannelCount(oboe::ChannelCount::Stereo)
        ->setSampleRate(48000)
        ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
        ->setCallback(this);

    oboe::Result result = builder.openStream(stream_);
    if (result != oboe::Result::OK) {
        LOGE("openStream failed: %s", oboe::convertToText(result));
        return false;
    }

    sampleRate_.store(stream_->getSampleRate(), std::memory_order_release);

    // Pin the buffer to 2 bursts. The default Oboe burst alone underruns on
    // some devices when the audio thread is briefly preempted (Android
    // scheduler hiccup, GC, large UI redraw), and underruns produce the
    // "crackle" the user is hearing. Two bursts gives ~3-10 ms headroom
    // depending on device while still well inside LowLatency territory.
    const int32_t targetBuffer = stream_->getFramesPerBurst() * 2;
    const auto bufResult = stream_->setBufferSizeInFrames(targetBuffer);
    if (bufResult) {
        LOGI("Stream opened: rate=%d framesPerBurst=%d bufferSize=%d perf=%d",
             stream_->getSampleRate(),
             stream_->getFramesPerBurst(),
             bufResult.value(),
             static_cast<int>(stream_->getPerformanceMode()));
    } else {
        LOGW("setBufferSizeInFrames(%d) rejected: %s (continuing with default)",
             targetBuffer, oboe::convertToText(bufResult.error()));
    }

    for (auto& v : voices_) {
        v.prepare(static_cast<float>(stream_->getSampleRate()));
    }
    const float sr = static_cast<float>(stream_->getSampleRate());
    chorus_.prepare(sr);
    delay_.prepare(sr);
    reverb_.prepare(sr);

    result = stream_->requestStart();
    if (result != oboe::Result::OK) {
        LOGE("requestStart failed: %s", oboe::convertToText(result));
        stream_->close();
        stream_.reset();
        return false;
    }
    return true;
}

void SynthEngine::stop() {
    if (!stream_) return;
    stream_->requestStop();
    stream_->close();
    stream_.reset();
}

bool SynthEngine::tryPost(const NoteEvent& e) {
    const int32_t w = writeIdx_.load(std::memory_order_relaxed);
    const int32_t r = readIdx_.load(std::memory_order_acquire);
    if (((w + 1) & kEventQueueMask) == (r & kEventQueueMask)) {
        eventDropCount_.fetch_add(1, std::memory_order_relaxed);
        return false;  // full
    }
    events_[w & kEventQueueMask] = e;
    writeIdx_.store(w + 1, std::memory_order_release);
    return true;
}

bool SynthEngine::postNoteOn(int32_t midiNote, float velocity) {
    NoteEvent e{};
    e.kind = NoteEvent::Kind::NoteOn;
    e.midiNote = static_cast<int8_t>(midiNote);
    e.velocity = velocity;
    return tryPost(e);
}

bool SynthEngine::postNoteOff(int32_t midiNote) {
    NoteEvent e{};
    e.kind = NoteEvent::Kind::NoteOff;
    e.midiNote = static_cast<int8_t>(midiNote);
    return tryPost(e);
}

bool SynthEngine::postAllNotesOff() {
    NoteEvent e{};
    e.kind = NoteEvent::Kind::AllNotesOff;
    return tryPost(e);
}

bool SynthEngine::postSustain(bool down) {
    NoteEvent e{};
    e.kind = NoteEvent::Kind::Sustain;
    e.velocity = down ? 1.0f : 0.0f;
    return tryPost(e);
}

bool SynthEngine::postExpression(float value) {
    NoteEvent e{};
    e.kind = NoteEvent::Kind::Expression;
    e.velocity = value;
    return tryPost(e);
}

bool SynthEngine::postChannelPressure(float value) {
    NoteEvent e{};
    e.kind = NoteEvent::Kind::ChannelPressure;
    e.velocity = value;
    return tryPost(e);
}

bool SynthEngine::postPitchBend(float value) {
    NoteEvent e{};
    e.kind = NoteEvent::Kind::PitchBend;
    e.velocity = value;
    return tryPost(e);
}

bool SynthEngine::postModWheel(float value) {
    NoteEvent e{};
    e.kind = NoteEvent::Kind::ModWheel;
    e.velocity = value;
    return tryPost(e);
}

void SynthEngine::drainEvents() {
    const int32_t r = readIdx_.load(std::memory_order_relaxed);
    const int32_t w = writeIdx_.load(std::memory_order_acquire);
    int32_t i = r;
    while (i != w) {
        applyEvent(events_[i & kEventQueueMask]);
        ++i;
    }
    readIdx_.store(i, std::memory_order_release);
}

Voice* SynthEngine::findFreeVoice(int32_t midiNote) {
    // Honor the user-configured polyphony cap: voices at indices >= cap are
    // off-limits even if idle. Reading the atomic once keeps the cap stable
    // across the four search passes.
    int32_t cap = maxActiveVoices_.load(std::memory_order_relaxed);
    if (cap < 1) cap = 1;
    if (cap > kMaxVoices) cap = kMaxVoices;

    // 1. Idle voice.
    for (int32_t i = 0; i < cap; ++i) {
        if (!voices_[i].isActive()) return &voices_[i];
    }
    // 2. Same-note retrigger (avoid stacking duplicate-pitch voices).
    for (int32_t i = 0; i < cap; ++i) {
        if (voices_[i].midiNote() == midiNote) return &voices_[i];
    }
    // 3. Releasing voice with the lowest age.
    Voice* best = nullptr;
    uint64_t bestAge = UINT64_MAX;
    for (int32_t i = 0; i < cap; ++i) {
        Voice& v = voices_[i];
        if (v.isReleasing() && v.age() < bestAge) {
            bestAge = v.age();
            best = &v;
        }
    }
    if (best) return best;
    // 4. Steal the oldest voice outright.
    bestAge = UINT64_MAX;
    best = &voices_[0];
    for (int32_t i = 0; i < cap; ++i) {
        Voice& v = voices_[i];
        if (v.age() < bestAge) {
            bestAge = v.age();
            best = &v;
        }
    }
    return best;
}

void SynthEngine::applyEvent(const NoteEvent& e) {
    switch (e.kind) {
        case NoteEvent::Kind::NoteOn: {
            Voice* v = findFreeVoice(e.midiNote);
            if (!v) return;
            const auto wf = static_cast<Waveform>(waveform_.load(std::memory_order_relaxed));
            const float glide = glideSec_.load(std::memory_order_relaxed);
            const float velSens = velocitySensitivity_.load(std::memory_order_relaxed);
            const float spread = stereoSpread_.load(std::memory_order_relaxed);
            if (v->isActive()) v->hardKill();
            v->noteOn(e.midiNote, e.velocity, wf, envelope_, glide, velSens, lastTargetHz_, spread);
            v->setAge(++voiceTickCount_);
            lastTargetHz_ = 440.0f * std::pow(2.0f,
                (static_cast<float>(e.midiNote) - 69.0f) / 12.0f);
            break;
        }
        case NoteEvent::Kind::NoteOff: {
            for (auto& v : voices_) {
                if (v.midiNote() == e.midiNote && v.isActive() && !v.isReleasing()) {
                    if (sustainHeld_) {
                        // Pedal is down: defer the release until the pedal lifts.
                        v.markSustained();
                    } else {
                        v.noteOff(envelope_);
                    }
                }
            }
            break;
        }
        case NoteEvent::Kind::AllNotesOff: {
            for (auto& v : voices_) {
                if (v.isActive()) v.noteOff(envelope_);
            }
            // Panic also clears the pedal latch so we don't strand the next
            // batch of voices in a sustained-but-never-released state.
            sustainHeld_ = false;
            break;
        }
        case NoteEvent::Kind::Sustain: {
            const bool down = e.velocity >= 0.5f;
            if (sustainHeld_ && !down) {
                // Pedal falling edge: release everything that was held.
                for (auto& v : voices_) {
                    v.releaseIfSustained(envelope_);
                }
            }
            sustainHeld_ = down;
            break;
        }
        case NoteEvent::Kind::Expression: {
            float v = e.velocity;
            if (v < 0.0f) v = 0.0f;
            if (v > 1.0f) v = 1.0f;
            mod_.expression.store(v, std::memory_order_relaxed);
            break;
        }
        case NoteEvent::Kind::ChannelPressure: {
            float v = e.velocity;
            if (v < 0.0f) v = 0.0f;
            if (v > 1.0f) v = 1.0f;
            mod_.channelPressure.store(v, std::memory_order_relaxed);
            break;
        }
        case NoteEvent::Kind::PitchBend: {
            float v = e.velocity;
            if (v < -1.0f) v = -1.0f;
            if (v > 1.0f) v = 1.0f;
            mod_.pitchBend.store(v, std::memory_order_relaxed);
            break;
        }
        case NoteEvent::Kind::ModWheel: {
            float v = e.velocity;
            if (v < 0.0f) v = 0.0f;
            if (v > 1.0f) v = 1.0f;
            modWheel_ = v;
            break;
        }
    }
}

oboe::DataCallbackResult SynthEngine::onAudioReady(oboe::AudioStream* /*stream*/,
                                                   void* audioData,
                                                   int32_t numFrames) {
    auto* out = static_cast<float*>(audioData);

    // Render the stereo mix into stack scratch buffers. numFrames is
    // bounded by Oboe's burst (typically 96..480), well within a stack
    // frame (2 × 4 KB).
    constexpr int32_t kMaxBurstFrames = 1024;
    float scratchL[kMaxBurstFrames];
    float scratchR[kMaxBurstFrames];
    if (numFrames > kMaxBurstFrames) numFrames = kMaxBurstFrames;
    std::memset(scratchL, 0, sizeof(float) * numFrames);
    std::memset(scratchR, 0, sizeof(float) * numFrames);

    drainEvents();

    // Per-block modulation. The bend wheel becomes a frequency multiplier
    // here (range is user-configurable), and the engine-wide LFO advances
    // once per block — smooth enough for sub-20 Hz modulation at typical
    // burst sizes (2-10 ms) without per-sample trig in every voice.
    const float bendRange = bendRangeSemis_.load(std::memory_order_relaxed);
    const float bend = mod_.pitchBend.load(std::memory_order_relaxed);
    mod_.pitchBendMult = std::exp2(bend * bendRange / 12.0f);

    // The mod wheel (CC#1) adds up to this much vibrato on top of the
    // slider-set depth, matching hardware-synth convention.
    constexpr float kModWheelVibratoSemis = 0.6f;
    const float vibratoSemis =
        lfoVibratoSemis_.load(std::memory_order_relaxed) + modWheel_ * kModWheelVibratoSemis;
    const float filterDepth = lfoFilterDepth_.load(std::memory_order_relaxed);
    const float tremoloDepth = lfoTremoloDepth_.load(std::memory_order_relaxed);
    if (vibratoSemis > 1e-4f || filterDepth > 1e-4f || tremoloDepth > 1e-4f) {
        const float sr = static_cast<float>(sampleRate_.load(std::memory_order_relaxed));
        const float rate = lfoRateHz_.load(std::memory_order_relaxed);
        lfoPhase_ += rate * static_cast<float>(numFrames) / (sr > 0.0f ? sr : 48000.0f);
        lfoPhase_ -= std::floor(lfoPhase_);
        constexpr float kTwoPi = 6.28318530717958647692f;
        const float lfoVal = std::sin(kTwoPi * lfoPhase_);
        mod_.lfoPitchMult = std::exp2(lfoVal * vibratoSemis / 12.0f);
        // Full filter depth sweeps the cutoff ±2 octaves around its set point.
        mod_.lfoCutoffMult = std::exp2(lfoVal * filterDepth * 2.0f);
        // Tremolo dips from unity down to (1 - depth) and back.
        mod_.lfoAmpGain = 1.0f - tremoloDepth * 0.5f * (1.0f - lfoVal);
    } else {
        lfoPhase_ = 0.0f;  // restart at a zero-crossing when re-enabled
        mod_.lfoPitchMult = 1.0f;
        mod_.lfoCutoffMult = 1.0f;
        mod_.lfoAmpGain = 1.0f;
    }

    int32_t activeVoices = 0;
    for (auto& v : voices_) {
        if (v.isActive()) ++activeVoices;
    }

    for (auto& v : voices_) {
        v.renderAdd(scratchL, scratchR, numFrames, envelope_, filter_, mod_);
    }

    // Master FX bus. Each effect runs every block (never gated on voice
    // activity) so delay/reverb tails ring out after the last release.
    chorus_.process(scratchL, scratchR, numFrames, fx_);
    delay_.process(scratchL, scratchR, numFrames, fx_);
    reverb_.process(scratchL, scratchR, numFrames, fx_);

    const float amp = masterAmp_.load(std::memory_order_relaxed);
    const float comp = polyComp_.load(std::memory_order_relaxed);
    const float headroom = headroom_.load(std::memory_order_relaxed);
    const float invSqrtN = (activeVoices > 1)
        ? 1.0f / std::sqrt(static_cast<float>(activeVoices))
        : 1.0f;
    // Blend 1.0 (no comp) with invSqrtN (full comp).
    const float voiceGainTarget = 1.0f + comp * (invSqrtN - 1.0f);
    // Per-block one-pole smoothing avoids zipper noise when voices come/go.
    polyGainSmoothed_ += 0.05f * (voiceGainTarget - polyGainSmoothed_);
    const float voiceGain = polyGainSmoothed_;
    float localPeak = 0.0f;

    const bool recording = recording_.load(std::memory_order_acquire);
    int32_t recWrite = recWriteIdx_.load(std::memory_order_relaxed);
    const int32_t recRead = recReadIdx_.load(std::memory_order_acquire);

    const bool scopeOn = scopeEnabled_.load(std::memory_order_acquire);
    int32_t scopeWrite = scopeWriteIdx_.load(std::memory_order_relaxed);
    const int32_t scopeRead = scopeReadIdx_.load(std::memory_order_acquire);

    for (int32_t i = 0; i < numFrames; ++i) {
        // tanh post-gain limiter. Smooth knee replaces the previous
        // piecewise soft+hard clip cascade, which folded high-frequency
        // aliases back into the audible band when chord pads stacked
        // voices past unity. tanh is bounded to (-1, 1) by construction
        // and is C^infty, so high polyphony saturates gracefully instead
        // of crackling. Applied per channel.
        const float postGain = amp * voiceGain * headroom;
        const float sl = std::tanh(scratchL[i] * postGain);
        const float sr = std::tanh(scratchR[i] * postGain);
        out[2 * i + 0] = sl;
        out[2 * i + 1] = sr;

        const float a = std::max(std::fabs(sl), std::fabs(sr));
        if (a > localPeak) localPeak = a;

        if (recording) {
            // Write true L/R into the ring; drop frames if the reader lags.
            const int32_t nextWrite = (recWrite + 1) & kRecordingRingMask;
            if (nextWrite != (recRead & kRecordingRingMask)) {
                recordingRing_[(recWrite & kRecordingRingMask) * 2 + 0] = sl;
                recordingRing_[(recWrite & kRecordingRingMask) * 2 + 1] = sr;
                recWrite = nextWrite;
            }
        }

        if (scopeOn) {
            const int32_t nextScope = (scopeWrite + 1) & kScopeRingMask;
            if (nextScope != (scopeRead & kScopeRingMask)) {
                // Mono fold-down keeps the scope display stable regardless
                // of spread/FX width.
                scopeRing_[scopeWrite & kScopeRingMask] = (sl + sr) * 0.5f;
                scopeWrite = nextScope;
            }
        }
    }

    if (recording) {
        recWriteIdx_.store(recWrite, std::memory_order_release);
    }
    if (scopeOn) {
        scopeWriteIdx_.store(scopeWrite, std::memory_order_release);
    }

    // Update peak meter (atomic max).
    float prev = peak_.load(std::memory_order_relaxed);
    while (localPeak > prev &&
           !peak_.compare_exchange_weak(prev, localPeak,
                                        std::memory_order_relaxed)) {
        // retry
    }

    return oboe::DataCallbackResult::Continue;
}

int32_t SynthEngine::drainRecordingFrames(float* outFloats, int32_t maxFrames) {
    const int32_t w = recWriteIdx_.load(std::memory_order_acquire);
    int32_t r = recReadIdx_.load(std::memory_order_relaxed);
    int32_t written = 0;
    while (written < maxFrames && (r & kRecordingRingMask) != (w & kRecordingRingMask)) {
        outFloats[2 * written + 0] = recordingRing_[(r & kRecordingRingMask) * 2 + 0];
        outFloats[2 * written + 1] = recordingRing_[(r & kRecordingRingMask) * 2 + 1];
        r = (r + 1) & kRecordingRingMask;
        ++written;
    }
    recReadIdx_.store(r, std::memory_order_release);
    return written;
}

int32_t SynthEngine::drainScopeFrames(float* out, int32_t maxFrames) {
    const int32_t w = scopeWriteIdx_.load(std::memory_order_acquire);
    int32_t r = scopeReadIdx_.load(std::memory_order_relaxed);
    int32_t written = 0;
    while (written < maxFrames && (r & kScopeRingMask) != (w & kScopeRingMask)) {
        out[written] = scopeRing_[r & kScopeRingMask];
        r = (r + 1) & kScopeRingMask;
        ++written;
    }
    scopeReadIdx_.store(r, std::memory_order_release);
    return written;
}

void SynthEngine::onErrorAfterClose(oboe::AudioStream* /*stream*/, oboe::Result error) {
    LOGW("Stream closed with error: %s", oboe::convertToText(error));
    // Recovery: try to reopen at the next user interaction. Caller can
    // poll sampleRate() == 0 to detect this.
    sampleRate_.store(0, std::memory_order_release);
    stream_.reset();
}

} // namespace synthpiano
