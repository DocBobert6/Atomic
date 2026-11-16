// Atomic — JNI bridge stub (Phase 0 scaffolding).
//
// Every function in app.atomic.Bridge is implemented here as a safe
// no-op (false / 0 / empty). The real libretro implementation lands
// next, keeping these exact JNI symbol names:
//   Java_app_atomic_Bridge_nativeXxx
//
// The stub still links against the prebuilt core .so (IMPORTED),
// exactly like the real bridge will, so the CI pipeline — core
// build, bridge build, symbol verification, APK staging — goes
// green before any emulation runs.
// SPDX-License-Identifier: GPL-3.0-or-later

#include <jni.h>

namespace {

// Last error message, for Bridge.nativeLastError().
const char* kNoError = "";

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_app_atomic_Bridge_nativeInit(JNIEnv* env, jobject /* thiz */,
                                  jstring /* systemDir */, jstring /* saveDir */) {
    // STUB — Phase 0 scaffolding; real libretro implementation lands next.
    (void)env;
    return JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_app_atomic_Bridge_nativeLoadGame(JNIEnv* env, jobject /* thiz */,
                                      jstring /* path */) {
    // STUB — Phase 0 scaffolding; real libretro implementation lands next.
    (void)env;
    return JNI_FALSE;
}

JNIEXPORT jintArray JNICALL
Java_app_atomic_Bridge_nativeGetAvInfo(JNIEnv* env, jobject /* thiz */) {
    // STUB — Phase 0 scaffolding; real libretro implementation lands next.
    // A four-slot zero array keeps the [width, height, fpsMilli,
    // sampleRate] shape even before the core is wired up.
    jintArray info = env->NewIntArray(4);
    if (info == nullptr) return nullptr;
    jint zeros[4] = {0, 0, 0, 0};
    env->SetIntArrayRegion(info, 0, 4, zeros);
    return info;
}

JNIEXPORT void JNICALL
Java_app_atomic_Bridge_nativeRunFrame(JNIEnv* env, jobject /* thiz */) {
    // STUB — Phase 0 scaffolding; real libretro implementation lands next.
    (void)env;
}

JNIEXPORT jboolean JNICALL
Java_app_atomic_Bridge_nativeGetFrame(JNIEnv* env, jobject /* thiz */,
                                      jintArray /* pixels */, jintArray /* dims */) {
    // STUB — Phase 0 scaffolding; real libretro implementation lands next.
    (void)env;
    return JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_app_atomic_Bridge_nativeReadAudio(JNIEnv* env, jobject /* thiz */,
                                       jshortArray /* samples */, jint /* maxFrames */) {
    // STUB — Phase 0 scaffolding; real libretro implementation lands next.
    (void)env;
    return 0;
}

JNIEXPORT void JNICALL
Java_app_atomic_Bridge_nativeSetAudioDiscard(JNIEnv* env, jobject /* thiz */,
                                             jboolean /* discard */) {
    // STUB — Phase 0 scaffolding; real libretro implementation lands next.
    (void)env;
}

JNIEXPORT void JNICALL
Java_app_atomic_Bridge_nativeSetInput(JNIEnv* env, jobject /* thiz */,
                                      jint /* mask */) {
    // STUB — Phase 0 scaffolding; real libretro implementation lands next.
    (void)env;
}

JNIEXPORT jboolean JNICALL
Java_app_atomic_Bridge_nativeSetOption(JNIEnv* env, jobject /* thiz */,
                                       jstring /* key */, jstring /* value */) {
    // STUB — Phase 0 scaffolding; real libretro implementation lands next.
    (void)env;
    return JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_app_atomic_Bridge_nativeSerializeSize(JNIEnv* env, jobject /* thiz */) {
    // STUB — Phase 0 scaffolding; real libretro implementation lands next.
    (void)env;
    return 0;
}

JNIEXPORT jboolean JNICALL
Java_app_atomic_Bridge_nativeSerialize(JNIEnv* env, jobject /* thiz */,
                                       jbyteArray /* data */) {
    // STUB — Phase 0 scaffolding; real libretro implementation lands next.
    (void)env;
    return JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_app_atomic_Bridge_nativeUnserialize(JNIEnv* env, jobject /* thiz */,
                                         jbyteArray /* data */) {
    // STUB — Phase 0 scaffolding; real libretro implementation lands next.
    (void)env;
    return JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_app_atomic_Bridge_nativeSaveRamSize(JNIEnv* env, jobject /* thiz */) {
    // STUB — Phase 0 scaffolding; real libretro implementation lands next.
    (void)env;
    return 0;
}

JNIEXPORT jboolean JNICALL
Java_app_atomic_Bridge_nativeReadSaveRam(JNIEnv* env, jobject /* thiz */,
                                         jbyteArray /* data */) {
    // STUB — Phase 0 scaffolding; real libretro implementation lands next.
    (void)env;
    return JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_app_atomic_Bridge_nativeWriteSaveRam(JNIEnv* env, jobject /* thiz */,
                                          jbyteArray /* data */) {
    // STUB — Phase 0 scaffolding; real libretro implementation lands next.
    (void)env;
    return JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_app_atomic_Bridge_nativeRtcSize(JNIEnv* env, jobject /* thiz */) {
    // STUB — Phase 0 scaffolding; real libretro implementation lands next.
    (void)env;
    return 0;
}

JNIEXPORT jboolean JNICALL
Java_app_atomic_Bridge_nativeReadRtc(JNIEnv* env, jobject /* thiz */,
                                     jbyteArray /* data */) {
    // STUB — Phase 0 scaffolding; real libretro implementation lands next.
    (void)env;
    return JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_app_atomic_Bridge_nativeWriteRtc(JNIEnv* env, jobject /* thiz */,
                                      jbyteArray /* data */) {
    // STUB — Phase 0 scaffolding; real libretro implementation lands next.
    (void)env;
    return JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_app_atomic_Bridge_nativeUnloadGame(JNIEnv* env, jobject /* thiz */) {
    // STUB — Phase 0 scaffolding; real libretro implementation lands next.
    (void)env;
}

JNIEXPORT void JNICALL
Java_app_atomic_Bridge_nativeDeinit(JNIEnv* env, jobject /* thiz */) {
    // STUB — Phase 0 scaffolding; real libretro implementation lands next.
    (void)env;
}

JNIEXPORT jstring JNICALL
Java_app_atomic_Bridge_nativeLastError(JNIEnv* env, jobject /* thiz */) {
    // STUB — Phase 0 scaffolding; real libretro implementation lands next.
    return env->NewStringUTF(kNoError);
}

}  // extern "C"
