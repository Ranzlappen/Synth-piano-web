#include "dj_engine.h"

#include <jni.h>

#include <new>

using synthpiano::DjEngine;

namespace {
inline DjEngine* asDj(jlong handle) {
    return reinterpret_cast<DjEngine*>(handle);
}
} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_io_github_ranzlappen_synthpiano_audio_dj_NativeDj_nativeCreate(JNIEnv*, jobject) {
    return reinterpret_cast<jlong>(new (std::nothrow) DjEngine());
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_dj_NativeDj_nativeDestroy(JNIEnv*, jobject, jlong h) {
    delete asDj(h);
}

JNIEXPORT jboolean JNICALL
Java_io_github_ranzlappen_synthpiano_audio_dj_NativeDj_nativeStart(JNIEnv*, jobject, jlong h) {
    DjEngine* e = asDj(h);
    return (e && e->start()) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_dj_NativeDj_nativeStop(JNIEnv*, jobject, jlong h) {
    if (auto* e = asDj(h)) e->stop();
}

JNIEXPORT jboolean JNICALL
Java_io_github_ranzlappen_synthpiano_audio_dj_NativeDj_nativeBeginLoad(JNIEnv*, jobject, jlong h,
                                                                        jint deck, jint sampleRate,
                                                                        jint channels,
                                                                        jlong totalFrames) {
    DjEngine* e = asDj(h);
    if (!e) return JNI_FALSE;
    return e->deck(deck).beginLoad(sampleRate, channels, totalFrames) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_io_github_ranzlappen_synthpiano_audio_dj_NativeDj_nativeAppendPcm(JNIEnv* env, jobject,
                                                                        jlong h, jint deck,
                                                                        jshortArray data,
                                                                        jint frames) {
    DjEngine* e = asDj(h);
    if (!e || data == nullptr || frames <= 0) return JNI_FALSE;
    jboolean isCopy = JNI_FALSE;
    jshort* buf = env->GetShortArrayElements(data, &isCopy);
    if (!buf) return JNI_FALSE;
    const bool ok = e->deck(deck).appendPcm(reinterpret_cast<int16_t*>(buf), frames);
    env->ReleaseShortArrayElements(data, buf, JNI_ABORT);  // read-only
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_io_github_ranzlappen_synthpiano_audio_dj_NativeDj_nativeFinishLoad(JNIEnv*, jobject, jlong h,
                                                                         jint deck) {
    DjEngine* e = asDj(h);
    if (!e) return JNI_FALSE;
    return e->deck(deck).finishLoad() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_dj_NativeDj_nativeSetPlaying(JNIEnv*, jobject, jlong h,
                                                                         jint deck, jboolean p) {
    if (auto* e = asDj(h)) e->deck(deck).setPlaying(p == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_dj_NativeDj_nativeSeekFrames(JNIEnv*, jobject, jlong h,
                                                                         jint deck, jdouble frames) {
    if (auto* e = asDj(h)) e->deck(deck).seekFrames(frames);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_dj_NativeDj_nativeSetPitchPercent(JNIEnv*, jobject,
                                                                              jlong h, jint deck,
                                                                              jfloat pct) {
    if (auto* e = asDj(h)) e->deck(deck).setPitchPercent(pct);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_dj_NativeDj_nativeSetNudge(JNIEnv*, jobject, jlong h,
                                                                       jint deck, jfloat mult) {
    if (auto* e = asDj(h)) e->deck(deck).setNudge(mult);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_dj_NativeDj_nativeSetScratching(JNIEnv*, jobject,
                                                                            jlong h, jint deck,
                                                                            jboolean on) {
    if (auto* e = asDj(h)) e->deck(deck).setScratching(on == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_dj_NativeDj_nativeSetScratchTarget(JNIEnv*, jobject,
                                                                               jlong h, jint deck,
                                                                               jdouble frames) {
    if (auto* e = asDj(h)) e->deck(deck).setScratchTarget(frames);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_dj_NativeDj_nativeSetVolume(JNIEnv*, jobject, jlong h,
                                                                        jint deck, jfloat v) {
    if (auto* e = asDj(h)) e->deck(deck).setVolume(v);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_dj_NativeDj_nativeSetEq(JNIEnv*, jobject, jlong h,
                                                                    jint deck, jfloat lowDb,
                                                                    jfloat midDb, jfloat highDb) {
    if (auto* e = asDj(h)) e->deck(deck).setEq(lowDb, midDb, highDb);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_dj_NativeDj_nativeSetFilter(JNIEnv*, jobject, jlong h,
                                                                        jint deck, jfloat v) {
    if (auto* e = asDj(h)) e->deck(deck).setFilter(v);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_dj_NativeDj_nativeSetLoop(JNIEnv*, jobject, jlong h,
                                                                      jint deck, jlong startFrame,
                                                                      jlong endFrame, jboolean on) {
    if (auto* e = asDj(h)) e->deck(deck).setLoop(startFrame, endFrame, on == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_dj_NativeDj_nativeSetCrossfader(JNIEnv*, jobject,
                                                                            jlong h, jfloat x) {
    if (auto* e = asDj(h)) e->setCrossfader(x);
}

JNIEXPORT void JNICALL
Java_io_github_ranzlappen_synthpiano_audio_dj_NativeDj_nativeSetMaster(JNIEnv*, jobject, jlong h,
                                                                        jfloat m) {
    if (auto* e = asDj(h)) e->setMaster(m);
}

JNIEXPORT jdouble JNICALL
Java_io_github_ranzlappen_synthpiano_audio_dj_NativeDj_nativeGetPositionFrames(JNIEnv*, jobject,
                                                                                jlong h, jint deck) {
    DjEngine* e = asDj(h);
    return e ? e->deck(deck).positionFrames() : 0.0;
}

JNIEXPORT jboolean JNICALL
Java_io_github_ranzlappen_synthpiano_audio_dj_NativeDj_nativeIsPlaying(JNIEnv*, jobject, jlong h,
                                                                        jint deck) {
    DjEngine* e = asDj(h);
    return (e && e->deck(deck).isPlaying()) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jfloat JNICALL
Java_io_github_ranzlappen_synthpiano_audio_dj_NativeDj_nativeGetDeckPeak(JNIEnv*, jobject, jlong h,
                                                                          jint deck) {
    DjEngine* e = asDj(h);
    return e ? e->deck(deck).peak() : 0.0f;
}

JNIEXPORT jfloat JNICALL
Java_io_github_ranzlappen_synthpiano_audio_dj_NativeDj_nativeGetMasterPeak(JNIEnv*, jobject,
                                                                            jlong h) {
    DjEngine* e = asDj(h);
    return e ? e->masterPeak() : 0.0f;
}

JNIEXPORT jint JNICALL
Java_io_github_ranzlappen_synthpiano_audio_dj_NativeDj_nativeGetSampleRate(JNIEnv*, jobject,
                                                                            jlong h) {
    DjEngine* e = asDj(h);
    return e ? e->sampleRate() : 0;
}

} // extern "C"
