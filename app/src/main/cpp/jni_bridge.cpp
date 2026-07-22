#include "synth_engine.h"

#include <jni.h>

#include <memory>
#include <new>

using synthpiano::SynthEngine;
using synthpiano::Waveform;

namespace {
inline SynthEngine* asEngine(jlong handle) {
    return reinterpret_cast<SynthEngine*>(handle);
}
} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeCreate(JNIEnv*, jobject) {
    return reinterpret_cast<jlong>(new (std::nothrow) SynthEngine());
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeDestroy(JNIEnv*, jobject, jlong h) {
    delete asEngine(h);
}

JNIEXPORT jboolean JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeStart(JNIEnv*, jobject, jlong h) {
    SynthEngine* e = asEngine(h);
    return (e && e->start()) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeStop(JNIEnv*, jobject, jlong h) {
    if (auto* e = asEngine(h)) e->stop();
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeNoteOn(JNIEnv*, jobject, jlong h,
                                                                     jint midiNote, jfloat velocity) {
    if (auto* e = asEngine(h)) e->postNoteOn(midiNote, velocity);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeNoteOff(JNIEnv*, jobject, jlong h,
                                                                      jint midiNote) {
    if (auto* e = asEngine(h)) e->postNoteOff(midiNote);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeAllNotesOff(JNIEnv*, jobject, jlong h) {
    if (auto* e = asEngine(h)) e->postAllNotesOff();
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativePostSustain(JNIEnv*, jobject, jlong h,
                                                                          jboolean down) {
    if (auto* e = asEngine(h)) e->postSustain(down == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativePostExpression(JNIEnv*, jobject, jlong h,
                                                                             jfloat v) {
    if (auto* e = asEngine(h)) e->postExpression(v);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativePostChannelPressure(JNIEnv*, jobject,
                                                                                  jlong h, jfloat v) {
    if (auto* e = asEngine(h)) e->postChannelPressure(v);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativePostPitchBend(JNIEnv*, jobject,
                                                                            jlong h, jfloat v) {
    if (auto* e = asEngine(h)) e->postPitchBend(v);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativePostModWheel(JNIEnv*, jobject,
                                                                           jlong h, jfloat v) {
    if (auto* e = asEngine(h)) e->postModWheel(v);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeSetLfo(JNIEnv*, jobject, jlong h,
                                                                     jfloat rateHz, jfloat vibratoSemis,
                                                                     jfloat filterDepth, jfloat tremoloDepth) {
    if (auto* e = asEngine(h)) e->setLfo(rateHz, vibratoSemis, filterDepth, tremoloDepth);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeSetPitchBendRange(JNIEnv*, jobject,
                                                                                jlong h, jfloat semis) {
    if (auto* e = asEngine(h)) e->setPitchBendRange(semis);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeSetWaveform(JNIEnv*, jobject, jlong h,
                                                                          jint wf) {
    if (auto* e = asEngine(h)) e->setWaveform(static_cast<Waveform>(wf));
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeSetAdsr(JNIEnv*, jobject, jlong h,
                                                                      jfloat a, jfloat d, jfloat s, jfloat r) {
    if (auto* e = asEngine(h)) e->setAdsr(a, d, s, r);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeSetMasterAmp(JNIEnv*, jobject, jlong h,
                                                                           jfloat amp) {
    if (auto* e = asEngine(h)) e->setMasterAmp(amp);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeSetEnvelopeCurve(JNIEnv*, jobject, jlong h,
                                                                                jfloat curve) {
    if (auto* e = asEngine(h)) e->setEnvelopeCurve(curve);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeSetEnvelopeShape(JNIEnv* env, jobject,
                                                                               jlong h,
                                                                               jfloatArray vertices,
                                                                               jint sustainIndex) {
    SynthEngine* e = asEngine(h);
    if (!e || vertices == nullptr) return;
    const jsize len = env->GetArrayLength(vertices);
    if (len < 3) return;            // need at least one (t, l, c) triple
    jboolean isCopy = JNI_FALSE;
    jfloat* buf = env->GetFloatArrayElements(vertices, &isCopy);
    if (!buf) return;
    e->setEnvelopeShape(buf, len / 3, sustainIndex);
    // No mutation: pass JNI_ABORT so the JVM doesn't waste a copy-back.
    env->ReleaseFloatArrayElements(vertices, buf, JNI_ABORT);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeSetFilter(JNIEnv*, jobject, jlong h,
                                                                        jfloat cutoffHz, jfloat resonance) {
    if (auto* e = asEngine(h)) e->setFilter(cutoffHz, resonance);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeSetVelocitySensitivity(JNIEnv*, jobject,
                                                                                      jlong h, jfloat v) {
    if (auto* e = asEngine(h)) e->setVelocitySensitivity(v);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeSetGlideSec(JNIEnv*, jobject, jlong h,
                                                                          jfloat s) {
    if (auto* e = asEngine(h)) e->setGlideSec(s);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeSetStereoSpread(JNIEnv*, jobject,
                                                                              jlong h, jfloat s) {
    if (auto* e = asEngine(h)) e->setStereoSpread(s);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeSetChorus(JNIEnv*, jobject, jlong h,
                                                                        jfloat rateHz, jfloat depth,
                                                                        jfloat wet) {
    if (auto* e = asEngine(h)) e->setChorus(rateHz, depth, wet);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeSetDelay(JNIEnv*, jobject, jlong h,
                                                                       jfloat timeSec, jfloat feedback,
                                                                       jfloat wet, jboolean pingPong) {
    if (auto* e = asEngine(h)) e->setDelay(timeSec, feedback, wet, pingPong == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeSetReverb(JNIEnv*, jobject, jlong h,
                                                                        jfloat size, jfloat damp,
                                                                        jfloat wet) {
    if (auto* e = asEngine(h)) e->setReverb(size, damp, wet);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeSetDrive(JNIEnv*, jobject, jlong h,
                                                                       jfloat d) {
    if (auto* e = asEngine(h)) e->setDrive(d);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeSetPolyCompensation(JNIEnv*, jobject,
                                                                                  jlong h, jfloat v) {
    if (auto* e = asEngine(h)) e->setPolyCompensation(v);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeSetHeadroom(JNIEnv*, jobject,
                                                                          jlong h, jfloat v) {
    if (auto* e = asEngine(h)) e->setHeadroom(v);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeSetMaxPolyphony(JNIEnv*, jobject,
                                                                              jlong h, jint n) {
    if (auto* e = asEngine(h)) e->setMaxPolyphony(n);
}

JNIEXPORT jint JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeGetEventDropCount(JNIEnv*, jobject,
                                                                                jlong h) {
    return asEngine(h) ? static_cast<jint>(asEngine(h)->eventDropCount()) : 0;
}

JNIEXPORT jint JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeGetSampleRate(JNIEnv*, jobject, jlong h) {
    return asEngine(h) ? asEngine(h)->sampleRate() : 0;
}

JNIEXPORT jfloat JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeGetMasterPeak(JNIEnv*, jobject, jlong h) {
    return asEngine(h) ? asEngine(h)->masterPeak() : 0.0f;
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeSetRecordingEnabled(JNIEnv*, jobject, jlong h,
                                                                                   jboolean on) {
    if (auto* e = asEngine(h)) e->setRecordingEnabled(on == JNI_TRUE);
}

JNIEXPORT jint JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeDrainRecording(JNIEnv* env, jobject,
                                                                             jlong h,
                                                                             jfloatArray out,
                                                                             jint maxFrames) {
    SynthEngine* e = asEngine(h);
    if (!e || out == nullptr) return 0;
    jboolean isCopy = JNI_FALSE;
    jfloat* buf = env->GetFloatArrayElements(out, &isCopy);
    if (!buf) return 0;
    const jsize len = env->GetArrayLength(out);
    int32_t cap = static_cast<int32_t>(len) / 2;
    if (maxFrames > 0 && maxFrames < cap) cap = maxFrames;
    int32_t written = e->drainRecordingFrames(buf, cap);
    env->ReleaseFloatArrayElements(out, buf, 0);
    return written;
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeSetScopeEnabled(JNIEnv*, jobject,
                                                                              jlong h,
                                                                              jboolean on) {
    if (auto* e = asEngine(h)) e->setScopeEnabled(on == JNI_TRUE);
}

JNIEXPORT jint JNICALL
Java_io_github_ranzlappen_synthpiano_audio_NativeSynth_nativeDrainScope(JNIEnv* env, jobject,
                                                                         jlong h,
                                                                         jfloatArray out,
                                                                         jint maxFrames) {
    SynthEngine* e = asEngine(h);
    if (!e || out == nullptr) return 0;
    jboolean isCopy = JNI_FALSE;
    jfloat* buf = env->GetFloatArrayElements(out, &isCopy);
    if (!buf) return 0;
    const jsize len = env->GetArrayLength(out);
    int32_t cap = static_cast<int32_t>(len);
    if (maxFrames > 0 && maxFrames < cap) cap = maxFrames;
    int32_t written = e->drainScopeFrames(buf, cap);
    env->ReleaseFloatArrayElements(out, buf, 0);
    return written;
}

} // extern "C"
