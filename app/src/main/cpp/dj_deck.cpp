#include "dj_deck.h"

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <cstring>

#include <unistd.h>  // usleep, loading thread only

namespace synthpiano {

namespace {
constexpr float kPi = 3.14159265358979323846f;
constexpr float kInv32768 = 1.0f / 32768.0f;

// Catmull-Rom interpolation over four points; t in [0, 1).
inline float catmullRom(float p0, float p1, float p2, float p3, float t) {
    const float a = -0.5f * p0 + 1.5f * p1 - 1.5f * p2 + 0.5f * p3;
    const float b = p0 - 2.5f * p1 + 2.0f * p2 - 0.5f * p3;
    const float c = -0.5f * p0 + 0.5f * p2;
    return ((a * t + b) * t + c) * t + p1;
}

inline float dbToGain(float db) { return std::pow(10.0f, db / 20.0f); }
} // namespace

DjDeck::~DjDeck() {
    // Destruction only happens after the Oboe stream is stopped, so the
    // audio thread can no longer touch the slots.
    for (auto& s : slots_) {
        std::free(s.pcm);
        s.pcm = nullptr;
    }
}

void DjDeck::prepare(float outSampleRate) {
    outSampleRate_ = outSampleRate > 0 ? outSampleRate : 48000.0f;
}

bool DjDeck::beginLoad(int32_t sampleRate, int32_t channels, int64_t totalFrames) {
    if (sampleRate < 4000 || sampleRate > 384000) return false;
    if (channels < 1 || channels > 2) return false;
    if (totalFrames <= 0) return false;

    const int32_t active = activeSlot_.load(std::memory_order_acquire);
    const int32_t target = (active == 0) ? 1 : 0;

    // Quarantine: the audio thread resolves the active slot once per block,
    // so once two callbacks have elapsed since this slot was retired no
    // reader can exist. Wait it out here (IO thread, sleeping is fine).
    if (slots_[target].pcm != nullptr) {
        const uint64_t safeAt = retiredAt_[target] + 2;
        for (int spin = 0; spin < 100 && callbackCount_.load(std::memory_order_acquire) < safeAt;
             ++spin) {
            usleep(5000);
        }
        std::free(slots_[target].pcm);
        slots_[target] = DjTrackBuffer{};
    }

    // 5% slack over the caller's estimate: container duration metadata
    // (especially VBR mp3) routinely under-reports by a little.
    const int64_t capacity = totalFrames + totalFrames / 20 + 4096;
    const size_t bytes = static_cast<size_t>(capacity) * channels * sizeof(int16_t);
    auto* pcm = static_cast<int16_t*>(std::malloc(bytes));
    if (!pcm) return false;

    slots_[target].pcm = pcm;
    slots_[target].capacityFrames = capacity;
    slots_[target].frames = 0;
    slots_[target].channels = channels;
    slots_[target].sampleRate = sampleRate;
    loadSlot_ = target;
    loadFrames_ = 0;
    return true;
}

bool DjDeck::appendPcm(const int16_t* interleaved, int64_t frames) {
    if (loadSlot_ < 0 || !interleaved || frames <= 0) return false;
    DjTrackBuffer& slot = slots_[loadSlot_];
    // Drop overflow beyond the pre-sized capacity instead of reallocating —
    // bounded and predictable; the tail loss is at most the metadata error.
    const int64_t room = slot.capacityFrames - loadFrames_;
    const int64_t n = std::min(frames, room);
    if (n <= 0) return true;
    std::memcpy(slot.pcm + loadFrames_ * slot.channels, interleaved,
                static_cast<size_t>(n) * slot.channels * sizeof(int16_t));
    loadFrames_ += n;
    return true;
}

bool DjDeck::finishLoad() {
    if (loadSlot_ < 0) return false;
    DjTrackBuffer& slot = slots_[loadSlot_];
    if (loadFrames_ <= 0) {
        std::free(slot.pcm);
        slot = DjTrackBuffer{};
        loadSlot_ = -1;
        return false;
    }
    slot.frames = loadFrames_;

    // Stop the deck and neutralize transport state before switching so the
    // audio thread starts the new track from a clean slate.
    playing_.store(false, std::memory_order_relaxed);
    scratching_.store(false, std::memory_order_relaxed);
    loopOn_.store(false, std::memory_order_relaxed);
    pendingSeek_.store(0.0, std::memory_order_relaxed);
    position_.store(0.0, std::memory_order_relaxed);
    trackSampleRate_.store(slot.sampleRate, std::memory_order_relaxed);
    trackFrames_.store(slot.frames, std::memory_order_relaxed);

    const int32_t old = activeSlot_.exchange(loadSlot_, std::memory_order_release);
    if (old >= 0) retiredAt_[old] = callbackCount_.load(std::memory_order_acquire);
    loadSlot_ = -1;
    return true;
}

void DjDeck::updateEqCoeffs(float lowDb, float midDb, float highDb) {
    // RBJ cookbook shelves/peak. Recomputed only when a dB value changes.
    const float sr = outSampleRate_;
    auto shelf = [&](Biquad& l, Biquad& r, float freq, float gainDb, bool high) {
        const float A = std::pow(10.0f, gainDb / 40.0f);
        const float w0 = 2.0f * kPi * freq / sr;
        const float cw = std::cos(w0);
        const float sw = std::sin(w0);
        const float S = 1.0f;
        const float alpha =
            sw / 2.0f * std::sqrt((A + 1.0f / A) * (1.0f / S - 1.0f) + 2.0f);
        const float twoRootAAlpha = 2.0f * std::sqrt(A) * alpha;
        float b0, b1, b2, a0, a1, a2;
        if (!high) {
            b0 = A * ((A + 1) - (A - 1) * cw + twoRootAAlpha);
            b1 = 2 * A * ((A - 1) - (A + 1) * cw);
            b2 = A * ((A + 1) - (A - 1) * cw - twoRootAAlpha);
            a0 = (A + 1) + (A - 1) * cw + twoRootAAlpha;
            a1 = -2 * ((A - 1) + (A + 1) * cw);
            a2 = (A + 1) + (A - 1) * cw - twoRootAAlpha;
        } else {
            b0 = A * ((A + 1) + (A - 1) * cw + twoRootAAlpha);
            b1 = -2 * A * ((A - 1) + (A + 1) * cw);
            b2 = A * ((A + 1) + (A - 1) * cw - twoRootAAlpha);
            a0 = (A + 1) - (A - 1) * cw + twoRootAAlpha;
            a1 = 2 * ((A - 1) - (A + 1) * cw);
            a2 = (A + 1) - (A - 1) * cw - twoRootAAlpha;
        }
        const float inv = 1.0f / a0;
        l.b0 = r.b0 = b0 * inv;
        l.b1 = r.b1 = b1 * inv;
        l.b2 = r.b2 = b2 * inv;
        l.a1 = r.a1 = a1 * inv;
        l.a2 = r.a2 = a2 * inv;
    };
    auto peakEq = [&](Biquad& l, Biquad& r, float freq, float gainDb, float q) {
        const float A = std::pow(10.0f, gainDb / 40.0f);
        const float w0 = 2.0f * kPi * freq / sr;
        const float cw = std::cos(w0);
        const float alpha = std::sin(w0) / (2.0f * q);
        const float b0 = 1 + alpha * A;
        const float b1 = -2 * cw;
        const float b2 = 1 - alpha * A;
        const float a0 = 1 + alpha / A;
        const float a1 = -2 * cw;
        const float a2 = 1 - alpha / A;
        const float inv = 1.0f / a0;
        l.b0 = r.b0 = b0 * inv;
        l.b1 = r.b1 = b1 * inv;
        l.b2 = r.b2 = b2 * inv;
        l.a1 = r.a1 = a1 * inv;
        l.a2 = r.a2 = a2 * inv;
    };
    shelf(eqLowL_, eqLowR_, 250.0f, lowDb, /*high=*/false);
    peakEq(eqMidL_, eqMidR_, 1000.0f, midDb, 0.7f);
    shelf(eqHighL_, eqHighR_, 2500.0f, highDb, /*high=*/true);
}

void DjDeck::updateFilterCoeffs(float v) {
    // Dead zone around center = true bypass.
    constexpr float kDeadZone = 0.03f;
    if (v > -kDeadZone && v < kDeadZone) {
        filterActive_ = false;
        filterL_.reset();
        filterR_.reset();
        return;
    }
    filterActive_ = true;
    const float sr = outSampleRate_;
    const bool highpass = v > 0.0f;
    // Exponential sweeps: LP 20 kHz → 200 Hz on the left half,
    // HP 20 Hz → 8 kHz on the right half.
    const float cutoff = highpass
        ? 20.0f * std::pow(400.0f, v)          // 20 * (8000/20)^v
        : 20000.0f * std::pow(100.0f, v);      // 20000 * (200/20000)^(-v)
    const float fc = std::clamp(cutoff, 20.0f, sr * 0.45f);
    // Slight resonance gives the sweep the classic DJ-filter character
    // without ringing at rest.
    const float q = 0.9f;
    const float w0 = 2.0f * kPi * fc / sr;
    const float cw = std::cos(w0);
    const float alpha = std::sin(w0) / (2.0f * q);
    float b0, b1, b2;
    if (highpass) {
        b0 = (1.0f + cw) * 0.5f;
        b1 = -(1.0f + cw);
        b2 = (1.0f + cw) * 0.5f;
    } else {
        b0 = (1.0f - cw) * 0.5f;
        b1 = 1.0f - cw;
        b2 = (1.0f - cw) * 0.5f;
    }
    const float a0 = 1.0f + alpha;
    const float a1 = -2.0f * cw;
    const float a2 = 1.0f - alpha;
    const float inv = 1.0f / a0;
    filterL_.b0 = filterR_.b0 = b0 * inv;
    filterL_.b1 = filterR_.b1 = b1 * inv;
    filterL_.b2 = filterR_.b2 = b2 * inv;
    filterL_.a1 = filterR_.a1 = a1 * inv;
    filterL_.a2 = filterR_.a2 = a2 * inv;
}

void DjDeck::readFrame(const DjTrackBuffer& t, double pos, float& l, float& r) const {
    const int64_t last = t.frames - 1;
    const auto i1 = static_cast<int64_t>(pos);
    const float frac = static_cast<float>(pos - static_cast<double>(i1));
    const int64_t i0 = std::max<int64_t>(i1 - 1, 0);
    const int64_t i2 = std::min<int64_t>(i1 + 1, last);
    const int64_t i3 = std::min<int64_t>(i1 + 2, last);
    const int32_t ch = t.channels;
    const int16_t* p = t.pcm;
    l = catmullRom(p[i0 * ch], p[i1 * ch], p[i2 * ch], p[i3 * ch], frac) * kInv32768;
    if (ch == 2) {
        r = catmullRom(p[i0 * ch + 1], p[i1 * ch + 1], p[i2 * ch + 1], p[i3 * ch + 1], frac) *
            kInv32768;
    } else {
        r = l;
    }
}

void DjDeck::renderAdd(float* outL, float* outR, int32_t numFrames, float externalGain) {
    // The quarantine counter must advance every callback, playing or not.
    callbackCount_.fetch_add(1, std::memory_order_release);

    const int32_t slotIdx = activeSlot_.load(std::memory_order_acquire);
    if (slotIdx < 0) return;
    const DjTrackBuffer& track = slots_[slotIdx];
    if (!track.pcm || track.frames < 4) return;

    // Consume a pending seek (sentinel -1 = none).
    const double seek = pendingSeek_.exchange(-1.0, std::memory_order_relaxed);
    if (seek >= 0.0) {
        playhead_ = std::clamp(seek, 0.0, static_cast<double>(track.frames - 1));
        xfadeRemaining_ = 0;
    }

    const bool playing = playing_.load(std::memory_order_relaxed);
    const bool scratching = scratching_.load(std::memory_order_relaxed);

    // Declick ramp target: audible while playing or scratching.
    const float gainTarget = (playing || scratching) ? 1.0f : 0.0f;
    const float gainStep = 1.0f / (0.005f * outSampleRate_);  // 5 ms

    if (playGain_ <= 0.0f && gainTarget <= 0.0f) {
        position_.store(playhead_, std::memory_order_relaxed);
        return;  // fully silent and staying silent
    }

    // EQ coefficients: recompute only when a band's dB moved.
    const float lowDb = eqLowDb_.load(std::memory_order_relaxed);
    const float midDb = eqMidDb_.load(std::memory_order_relaxed);
    const float highDb = eqHighDb_.load(std::memory_order_relaxed);
    if (eqDirty_ || lowDb != cachedLowDb_ || midDb != cachedMidDb_ || highDb != cachedHighDb_) {
        updateEqCoeffs(lowDb, midDb, highDb);
        cachedLowDb_ = lowDb;
        cachedMidDb_ = midDb;
        cachedHighDb_ = highDb;
        eqDirty_ = false;
    }
    const bool eqActive = lowDb != 0.0f || midDb != 0.0f || highDb != 0.0f;

    // One-knob filter: recompute only when the knob moved.
    const float filterVal = filter_.load(std::memory_order_relaxed);
    if (filterDirty_ || filterVal != cachedFilter_) {
        updateFilterCoeffs(filterVal);
        cachedFilter_ = filterVal;
        filterDirty_ = false;
    }

    // Vinyl rate: file-rate ratio × pitch fader × jog nudge, slewed ~15 ms
    // against zipper. The nudge multiplier decays back to 1 over ~250 ms.
    const float baseRatio = static_cast<float>(track.sampleRate) / outSampleRate_;
    const float pitch = 1.0f + pitchPercent_.load(std::memory_order_relaxed) / 100.0f;
    float nudge = nudgeMult_.load(std::memory_order_relaxed);
    const float targetRate = playing ? baseRatio * pitch * nudge : 0.0f;
    const float rateSlew = 1.0f / (0.015f * outSampleRate_);
    // Per-block nudge decay toward neutral (~250 ms time constant).
    const float nudgeDecay = std::exp(-static_cast<float>(numFrames) / (0.25f * outSampleRate_));
    nudgeMult_.store(1.0f + (nudge - 1.0f) * nudgeDecay, std::memory_order_relaxed);

    // Scratch chase coefficient: playhead approaches the platter-implied
    // target exponentially (~20 ms), and the changing increment IS the
    // varispeed the interpolated read turns into the scratch sound.
    const double chaseK = 1.0 - std::exp(-1.0 / (0.020 * outSampleRate_));

    const float volume = volume_.load(std::memory_order_relaxed);
    const bool loopOn = loopOn_.load(std::memory_order_relaxed);
    const auto loopStart = static_cast<double>(loopStart_.load(std::memory_order_relaxed));
    const auto loopEnd = static_cast<double>(loopEnd_.load(std::memory_order_relaxed));
    const bool loopValid = loopOn && loopEnd > loopStart + 32 &&
                           loopEnd <= static_cast<double>(track.frames);
    const auto xfadeFrames = static_cast<int32_t>(0.003f * outSampleRate_);  // 3 ms

    const double lastFrame = static_cast<double>(track.frames - 1);
    float localPeak = 0.0f;
    bool reachedEnd = false;

    for (int32_t i = 0; i < numFrames; ++i) {
        if (scratching) {
            const double target = scratchTarget_.load(std::memory_order_relaxed);
            playhead_ += (std::clamp(target, 0.0, lastFrame) - playhead_) * chaseK;
        } else {
            rateSmoothed_ += rateSlew * (targetRate - rateSmoothed_);
            playhead_ += rateSmoothed_;
            if (loopValid && rateSmoothed_ > 0.0f && playhead_ >= loopEnd) {
                // Wrap with a short ghost crossfade to hide the seam.
                xfadeGhostPos_ = playhead_;
                xfadeRemaining_ = xfadeFrames;
                xfadeTotal_ = xfadeFrames;
                playhead_ -= (loopEnd - loopStart);
            }
        }
        if (playhead_ <= 0.0) {
            playhead_ = 0.0;
        } else if (playhead_ >= lastFrame) {
            playhead_ = lastFrame;
            reachedEnd = !scratching && rateSmoothed_ > 0.0f;
        }

        playGain_ += gainStep * ((gainTarget > playGain_) ? 1.0f : -1.0f);
        playGain_ = std::clamp(playGain_, 0.0f, 1.0f);

        float l, r;
        readFrame(track, playhead_, l, r);
        if (xfadeRemaining_ > 0) {
            float gl, gr;
            readFrame(track, std::min(xfadeGhostPos_, lastFrame), gl, gr);
            const float w =
                static_cast<float>(xfadeRemaining_) / static_cast<float>(xfadeTotal_);
            l = l * (1.0f - w) + gl * w;
            r = r * (1.0f - w) + gr * w;
            xfadeGhostPos_ += rateSmoothed_;
            --xfadeRemaining_;
        }

        if (eqActive) {
            l = eqHighL_.tick(eqMidL_.tick(eqLowL_.tick(l)));
            r = eqHighR_.tick(eqMidR_.tick(eqLowR_.tick(r)));
        }
        if (filterActive_) {
            l = filterL_.tick(l);
            r = filterR_.tick(r);
        }

        const float g = playGain_ * volume;
        l *= g;
        r *= g;
        const float mag = std::max(std::fabs(l), std::fabs(r));
        if (mag > localPeak) localPeak = mag;

        outL[i] += l * externalGain;
        outR[i] += r * externalGain;

        if (reachedEnd) break;
    }

    if (reachedEnd) playing_.store(false, std::memory_order_relaxed);
    position_.store(playhead_, std::memory_order_relaxed);

    float prev = peak_.load(std::memory_order_relaxed);
    while (localPeak > prev &&
           !peak_.compare_exchange_weak(prev, localPeak, std::memory_order_relaxed)) {
    }
}

} // namespace synthpiano
