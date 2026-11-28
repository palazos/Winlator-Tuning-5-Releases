#include "lsfg/lsfg_dll.h"

#include <jni.h>

// DLL import and cache inspection stay in fg_loader. The DXBC translator is
// inside the LSFG module; loading vulkan_renderer here crashes X++.

extern "C" int fg_lsfg_call_build(JNIEnv* env, jclass clazz, jstring dll, jstring cache,
                                  jboolean preferFp16);
extern "C" int fg_lsfg_importer_ready(void);

extern "C" JNIEXPORT jint JNICALL
Java_com_winlator_cmod_lsfg_LosslessScaling_nativeBuildCache(JNIEnv* env, jclass clazz,
                                                             jstring dllPath, jstring cachePath,
                                                             jboolean preferFp16) {
    const int viaModule = fg_lsfg_call_build(env, clazz, dllPath, cachePath, preferFp16);
    if (viaModule >= 0) return viaModule;

    const char* dll = dllPath ? env->GetStringUTFChars(dllPath, nullptr) : nullptr;
    const char* cache = cachePath ? env->GetStringUTFChars(cachePath, nullptr) : nullptr;
    LsfgStatus status = LSFG_NOT_INSTALLED;
    if (dll && cache) status = lsfg_build_cache(dll, cache, preferFp16 == JNI_TRUE);
    if (dll) env->ReleaseStringUTFChars(dllPath, dll);
    if (cache) env->ReleaseStringUTFChars(cachePath, cache);
    return static_cast<jint>(status);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_winlator_cmod_lsfg_LosslessScaling_nativeInspectCache(JNIEnv* env, jclass, jstring cachePath) {
    if (!cachePath) return static_cast<jint>(LSFG_NOT_INSTALLED);
    const char* cache = env->GetStringUTFChars(cachePath, nullptr);
    if (!cache) return static_cast<jint>(LSFG_NOT_INSTALLED);
    LsfgModuleSet set;
    const LsfgStatus status = lsfg_load_modules(cache, &set);
    if (status == LSFG_OK) lsfg_release_modules(&set);
    env->ReleaseStringUTFChars(cachePath, cache);
    return static_cast<jint>(status);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_winlator_cmod_lsfg_LosslessScaling_nativeCacheVariant(JNIEnv* env, jclass, jstring cachePath) {
    if (!cachePath) return static_cast<jint>(LSFG_VARIANT_NONE);
    const char* cache = env->GetStringUTFChars(cachePath, nullptr);
    if (!cache) return static_cast<jint>(LSFG_VARIANT_NONE);
    LsfgModuleSet set;
    LsfgVariant variant = LSFG_VARIANT_NONE;
    if (lsfg_load_modules(cache, &set) == LSFG_OK) {
        variant = set.variant;
        lsfg_release_modules(&set);
    }
    env->ReleaseStringUTFChars(cachePath, cache);
    return static_cast<jint>(variant);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_winlator_cmod_lsfg_LosslessScaling_nativeImporterReady(JNIEnv*, jclass) {
    return fg_lsfg_importer_ready() ? JNI_TRUE : JNI_FALSE;
}
