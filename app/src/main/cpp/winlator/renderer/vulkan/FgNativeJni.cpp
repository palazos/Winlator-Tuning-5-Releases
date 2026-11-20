#include "FgNative.h"

#include <cstring>
#include <jni.h>

extern "C" JNIEXPORT jboolean JNICALL
Java_com_winlator_cmod_modules_runtime_FgNativeBridge_nativeLoadModule(JNIEnv* env, jclass,
                                                                        jstring moduleId,
                                                                        jstring libDir,
                                                                        jint preferXpp) {
    if (!moduleId || !libDir) return JNI_FALSE;
    const char* id = env->GetStringUTFChars(moduleId, nullptr);
    const char* dir = env->GetStringUTFChars(libDir, nullptr);
    const bool ok = FgNativeLoadModule(id, dir, preferXpp);
    env->ReleaseStringUTFChars(moduleId, id);
    env->ReleaseStringUTFChars(libDir, dir);
    return ok ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_modules_runtime_FgNativeBridge_nativeUnloadAll(JNIEnv*, jclass) {
    FgNativeUnloadAll();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_winlator_cmod_modules_runtime_FgNativeBridge_nativeHasEngine(JNIEnv* env, jclass,
                                                                      jstring moduleId) {
    if (!moduleId) return JNI_FALSE;
    const char* id = env->GetStringUTFChars(moduleId, nullptr);
    bool ok = false;
    if (id) {
        if (std::strcmp(id, "fg-lsfg") == 0) ok = FgNativeHasLsfg();
        else if (std::strcmp(id, "fg-wfg") == 0) ok = FgNativeHasWfg();
        else if (std::strcmp(id, "fg-tuning") == 0) ok = FgNativeHasTuning();
    }
    env->ReleaseStringUTFChars(moduleId, id);
    return ok ? JNI_TRUE : JNI_FALSE;
}
