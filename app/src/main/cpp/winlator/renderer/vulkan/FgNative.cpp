#include "FgNative.h"

#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>

#include <atomic>
#include <cstring>
#include <mutex>
#include <string>

#ifdef WINLATOR_RELEASE
#define FG_LOGI(...) do {} while (0)
#define FG_LOGW(...) do {} while (0)
#else
#define FG_LOGI(...) __android_log_print(ANDROID_LOG_INFO, "WinlatorFg", __VA_ARGS__)
#define FG_LOGW(...) __android_log_print(ANDROID_LOG_WARN, "WinlatorFg", __VA_ARGS__)
#endif

namespace {

std::mutex g_mu;
void* g_lsfgHandle = nullptr;
void* g_dxbcHandle = nullptr;
void* g_wfgHandle = nullptr;
void* g_tuningHandle = nullptr;

using LsfgBindFn = bool (*)(PFN_vkGetInstanceProcAddr, VkInstance);
using LsfgCreateFn = VkrLsfg* (*)(VkDevice, VkPhysicalDevice, const char*, bool);
using LsfgDestroyFn = void (*)(VkrLsfg*);
using LsfgConfigureFn = void (*)(VkrLsfg*, uint32_t, uint32_t, float, float);
using LsfgSetRefreshFn = void (*)(VkrLsfg*, float);
using LsfgSetGuestFn = void (*)(VkrLsfg*, uint32_t, uint32_t);
using LsfgPrepareFn = bool (*)(VkrLsfg*, uint32_t, uint32_t, VkFormat);
using LsfgPlanFn = uint32_t (*)(VkrLsfg*, uint32_t, uint64_t);
using LsfgProcessFn = void (*)(VkrLsfg*, VkCommandBuffer, VkImage, uint32_t, uint32_t, uint32_t);
using LsfgGenerateFn = void (*)(VkrLsfg*, VkCommandBuffer, uint32_t, uint32_t, VkImage, VkImageView,
                                uint32_t, uint32_t);
using LsfgForgetFn = void (*)(VkrLsfg*);

using WfgBindFn = bool (*)(PFN_vkGetInstanceProcAddr, VkInstance);
using WfgCreateFn = VkrWfg* (*)(VkDevice, VkPhysicalDevice);
using WfgDestroyFn = void (*)(VkrWfg*);
using WfgConfigureFn = void (*)(VkrWfg*, uint32_t, uint32_t, uint32_t, float);
using WfgPrepareFn = bool (*)(VkrWfg*, uint32_t, uint32_t, VkFormat);
using WfgPlanFn = uint32_t (*)(VkrWfg*, uint32_t, uint64_t, float);
using WfgNeedsFn = bool (*)(const VkrWfg*);
using WfgProcessFn = void (*)(VkrWfg*, VkCommandBuffer, VkImage, uint32_t, uint32_t, uint32_t);
using WfgGenerateFn = void (*)(VkrWfg*, VkCommandBuffer, uint32_t, VkImage, VkImageView, uint32_t,
                               uint32_t);
using WfgForgetFn = void (*)(VkrWfg*);

using TuningRenderFn = bool (*)(VulkanRendererContext*);
using TuningNoteFn = void (*)(VulkanRendererContext*, int, int);
using TuningConfigFn = void (*)(VulkanRendererContext*, bool, int, int, int, float);
using TuningStatsFn = FrameGenStats (*)(VulkanRendererContext*);
using TuningVsyncFn = void (*)(int64_t);
using TuningUncappedFn = bool (*)();
using TuningCapFn = int (*)();
using TuningDestroyFn = void (*)(VulkanRendererContext*);
using TuningTargetFn = void (*)(float);

// Kept here so a plugin loaded later starts with the user's target.
std::atomic<float> g_dynTarget{0.f};

struct LsfgOps {
    LsfgBindFn bind = nullptr;
    LsfgCreateFn create = nullptr;
    LsfgDestroyFn destroy = nullptr;
    LsfgConfigureFn configure = nullptr;
    LsfgSetRefreshFn setRefresh = nullptr;
    LsfgSetGuestFn setGuest = nullptr;
    LsfgPrepareFn prepare = nullptr;
    LsfgPlanFn plan = nullptr;
    LsfgProcessFn process = nullptr;
    LsfgGenerateFn generate = nullptr;
    LsfgForgetFn forget = nullptr;
} g_lsfg;

// The DLL importer lives in libfg_lsfg.so (JNIEXPORT). The host calls it from
// fg_loader so settings never System.load vulkan_renderer next to X++.
using LsfgJniBuildFn = jint (*)(JNIEnv*, jclass, jstring, jstring, jboolean);
LsfgJniBuildFn g_lsfgImport = nullptr;

struct WfgOps {
    WfgBindFn bind = nullptr;
    WfgCreateFn create = nullptr;
    WfgDestroyFn destroy = nullptr;
    WfgConfigureFn configure = nullptr;
    WfgPrepareFn prepare = nullptr;
    WfgPlanFn plan = nullptr;
    WfgNeedsFn needs = nullptr;
    WfgProcessFn process = nullptr;
    WfgGenerateFn generate = nullptr;
    WfgForgetFn forget = nullptr;
} g_wfg;

struct TuningOps {
    TuningRenderFn render = nullptr;
    TuningNoteFn note = nullptr;
    TuningConfigFn configure = nullptr;
    TuningStatsFn stats = nullptr;
    TuningVsyncFn vsync = nullptr;
    TuningUncappedFn uncapped = nullptr;
    TuningCapFn cap = nullptr;
    TuningDestroyFn destroy = nullptr;
    TuningTargetFn target = nullptr;
} g_tuning;

template <typename T>
T loadSym(void* handle, const char* name) {
    if (!handle) return nullptr;
    return reinterpret_cast<T>(dlsym(handle, name));
}

void clearLsfg() {
    g_lsfg = {};
    g_lsfgImport = nullptr;
    if (g_lsfgHandle) {
        dlclose(g_lsfgHandle);
        g_lsfgHandle = nullptr;
    }
    if (g_dxbcHandle) {
        dlclose(g_dxbcHandle);
        g_dxbcHandle = nullptr;
    }
}

void clearWfg() {
    g_wfg = {};
    if (g_wfgHandle) {
        dlclose(g_wfgHandle);
        g_wfgHandle = nullptr;
    }
}

void clearTuning() {
    g_tuning = {};
    if (g_tuningHandle) {
        dlclose(g_tuningHandle);
        g_tuningHandle = nullptr;
    }
}

std::string joinPath(const char* dir, const char* file) {
    std::string out = dir ? dir : "";
    if (!out.empty() && out.back() != '/') out.push_back('/');
    out += file;
    return out;
}

bool loadLsfg(const char* libDir) {
    clearLsfg();
    const std::string dxbcPath = joinPath(libDir, "liblsfg_dxbc.so");
    const std::string lsfgPath = joinPath(libDir, "libfg_lsfg.so");
    g_dxbcHandle = dlopen(dxbcPath.c_str(), RTLD_NOW | RTLD_GLOBAL);
    if (!g_dxbcHandle) {
        FG_LOGW("dlopen dxbc failed: %s", dlerror());
    }
    g_lsfgHandle = dlopen(lsfgPath.c_str(), RTLD_NOW);
    if (!g_lsfgHandle) {
        FG_LOGW("dlopen fg_lsfg failed: %s", dlerror());
        clearLsfg();
        return false;
    }
    g_lsfg.bind = loadSym<LsfgBindFn>(g_lsfgHandle, "vkr_lsfg_bind_dispatch");
    g_lsfg.create = loadSym<LsfgCreateFn>(g_lsfgHandle, "vkr_lsfg_create");
    g_lsfg.destroy = loadSym<LsfgDestroyFn>(g_lsfgHandle, "vkr_lsfg_destroy");
    g_lsfg.configure = loadSym<LsfgConfigureFn>(g_lsfgHandle, "vkr_lsfg_configure");
    g_lsfg.setRefresh = loadSym<LsfgSetRefreshFn>(g_lsfgHandle, "vkr_lsfg_set_refresh_rate");
    g_lsfg.setGuest = loadSym<LsfgSetGuestFn>(g_lsfgHandle, "vkr_lsfg_set_guest_extent");
    g_lsfg.prepare = loadSym<LsfgPrepareFn>(g_lsfgHandle, "vkr_lsfg_prepare");
    g_lsfg.plan = loadSym<LsfgPlanFn>(g_lsfgHandle, "vkr_lsfg_plan");
    g_lsfg.process = loadSym<LsfgProcessFn>(g_lsfgHandle, "vkr_lsfg_process");
    g_lsfg.generate = loadSym<LsfgGenerateFn>(g_lsfgHandle, "vkr_lsfg_generate_into");
    g_lsfg.forget = loadSym<LsfgForgetFn>(g_lsfgHandle, "vkr_lsfg_forget_targets");
    if (!g_lsfg.create || !g_lsfg.destroy || !g_lsfg.prepare || !g_lsfg.process) {
        FG_LOGW("fg_lsfg missing symbols");
        clearLsfg();
        return false;
    }
    g_lsfgImport = loadSym<LsfgJniBuildFn>(
        g_lsfgHandle, "Java_com_winlator_cmod_lsfg_LosslessScaling_nativeBuildCache");
    if (!g_lsfgImport) FG_LOGW("fg_lsfg has no DLL importer");
    FG_LOGI("LSFG module loaded from %s", libDir);
    return true;
}

int callLsfgImport(JNIEnv* env, jclass clazz, jstring dll, jstring cache, jboolean preferFp16) {
    // Hold the loader lock so an uninstall cannot dlclose the module mid-import.
    // Rendering does not take this lock.
    std::lock_guard<std::mutex> lock(g_mu);
    if (!g_lsfgImport) return -1;
    return g_lsfgImport(env, clazz, dll, cache, preferFp16);
}

bool lsfgImporterReady() {
    std::lock_guard<std::mutex> lock(g_mu);
    return g_lsfgImport != nullptr;
}

bool loadWfg(const char* libDir) {
    clearWfg();
    const std::string path = joinPath(libDir, "libfg_wfg.so");
    g_wfgHandle = dlopen(path.c_str(), RTLD_NOW);
    if (!g_wfgHandle) {
        FG_LOGW("dlopen fg_wfg failed: %s", dlerror());
        return false;
    }
    g_wfg.bind = loadSym<WfgBindFn>(g_wfgHandle, "vkr_wfg_bind_dispatch");
    g_wfg.create = loadSym<WfgCreateFn>(g_wfgHandle, "vkr_wfg_create");
    g_wfg.destroy = loadSym<WfgDestroyFn>(g_wfgHandle, "vkr_wfg_destroy");
    g_wfg.configure = loadSym<WfgConfigureFn>(g_wfgHandle, "vkr_wfg_configure");
    g_wfg.prepare = loadSym<WfgPrepareFn>(g_wfgHandle, "vkr_wfg_prepare");
    g_wfg.plan = loadSym<WfgPlanFn>(g_wfgHandle, "vkr_wfg_plan");
    g_wfg.needs = loadSym<WfgNeedsFn>(g_wfgHandle, "vkr_wfg_needs_history");
    g_wfg.process = loadSym<WfgProcessFn>(g_wfgHandle, "vkr_wfg_process");
    g_wfg.generate = loadSym<WfgGenerateFn>(g_wfgHandle, "vkr_wfg_generate_into");
    g_wfg.forget = loadSym<WfgForgetFn>(g_wfgHandle, "vkr_wfg_forget_targets");
    if (!g_wfg.create || !g_wfg.destroy || !g_wfg.prepare || !g_wfg.process) {
        FG_LOGW("fg_wfg missing symbols create=%p destroy=%p prepare=%p process=%p",
                (void*)g_wfg.create, (void*)g_wfg.destroy, (void*)g_wfg.prepare,
                (void*)g_wfg.process);
        clearWfg();
        return false;
    }
    FG_LOGI("WFG module loaded from %s", libDir);
    return true;
}

bool probeXppLoaded() {
    void* xppProbe = dlopen("libludashix11.so", RTLD_NOW | RTLD_NOLOAD);
    const bool xpp = xppProbe != nullptr;
    if (xppProbe) dlclose(xppProbe);
    return xpp;
}

bool loadTuning(const char* libDir, int preferXpp) {
    clearTuning();
    // X++ (ludashix11) uses a different VulkanRendererContext layout (LUDASHI_NATIVE_X11).
    // The module ships both plugins; pick the one that matches the active presenter.
    // Never preload both hosts before this — that made the probe always pick X++.
    bool xpp;
    if (preferXpp > 0) xpp = true;
    else if (preferXpp == 0) xpp = false;
    else xpp = probeXppLoaded();
    const char* soName = xpp ? "libfg_tuning_xpp.so" : "libfg_tuning.so";
    const std::string path = joinPath(libDir, soName);
    // LOCAL avoids exporting FgTuning_* into the global namespace; the loader
    // stubs keep the VulkanRendererFrameGen* names the renderer already binds.
    g_tuningHandle = dlopen(path.c_str(), RTLD_NOW | RTLD_LOCAL);
    if (!g_tuningHandle) {
        FG_LOGW("dlopen %s failed: %s (xpp=%d)", soName, dlerror(), xpp ? 1 : 0);
        const char* alt = xpp ? "libfg_tuning.so" : "libfg_tuning_xpp.so";
        const std::string altPath = joinPath(libDir, alt);
        g_tuningHandle = dlopen(altPath.c_str(), RTLD_NOW | RTLD_LOCAL);
        if (!g_tuningHandle) {
            FG_LOGW("dlopen fallback %s failed: %s", alt, dlerror());
            return false;
        }
        FG_LOGW("Using fallback Tuning plugin %s", alt);
    }
    g_tuning.render = loadSym<TuningRenderFn>(g_tuningHandle, "FgTuning_Render");
    g_tuning.note = loadSym<TuningNoteFn>(g_tuningHandle, "FgTuning_NoteContent");
    g_tuning.configure = loadSym<TuningConfigFn>(g_tuningHandle, "FgTuning_Configure");
    g_tuning.stats = loadSym<TuningStatsFn>(g_tuningHandle, "FgTuning_GetStats");
    g_tuning.vsync = loadSym<TuningVsyncFn>(g_tuningHandle, "FgTuning_NoteVsync");
    g_tuning.uncapped = loadSym<TuningUncappedFn>(g_tuningHandle, "FgTuning_SourceUncapped");
    g_tuning.cap = loadSym<TuningCapFn>(g_tuningHandle, "FgTuning_SourceCap");
    g_tuning.destroy = loadSym<TuningDestroyFn>(g_tuningHandle, "FgTuning_Destroy");
    if (!g_tuning.render || !g_tuning.configure || !g_tuning.destroy) {
        FG_LOGW("fg_tuning missing FgTuning_* symbols (old zip?)");
        clearTuning();
        return false;
    }
    // Older plugins have no target; Dynamic then follows the panel refresh.
    g_tuning.target = loadSym<TuningTargetFn>(g_tuningHandle, "FgTuning_SetDynamicTarget");
    if (g_tuning.target) g_tuning.target(g_dynTarget.load());
    FG_LOGI("Tuning FG module loaded %s from %s (xpp=%d prefer=%d)", soName, libDir, xpp ? 1 : 0,
            preferXpp);
    return true;
}

}  // namespace

extern "C" int fg_lsfg_call_build(JNIEnv* env, jclass clazz, jstring dll, jstring cache,
                                  jboolean preferFp16) {
    return callLsfgImport(env, clazz, dll, cache, preferFp16);
}

extern "C" int fg_lsfg_importer_ready(void) {
    return lsfgImporterReady() ? 1 : 0;
}

bool FgNativeLoadModule(const char* moduleId, const char* libDir, int preferXpp) {
    if (!moduleId || !libDir) return false;
    std::lock_guard<std::mutex> lock(g_mu);
    if (std::strcmp(moduleId, "fg-lsfg") == 0) return loadLsfg(libDir);
    if (std::strcmp(moduleId, "fg-wfg") == 0) return loadWfg(libDir);
    if (std::strcmp(moduleId, "fg-tuning") == 0) return loadTuning(libDir, preferXpp);
    FG_LOGW("Unknown FG module id: %s", moduleId);
    return false;
}

void FgNativeUnloadAll(void) {
    std::lock_guard<std::mutex> lock(g_mu);
    clearTuning();
    clearWfg();
    clearLsfg();
}

bool FgNativeHasLsfg(void) {
    std::lock_guard<std::mutex> lock(g_mu);
    return g_lsfg.create != nullptr;
}

bool FgNativeHasWfg(void) {
    std::lock_guard<std::mutex> lock(g_mu);
    return g_wfg.create != nullptr;
}

bool FgNativeHasTuning(void) {
    std::lock_guard<std::mutex> lock(g_mu);
    return g_tuning.render != nullptr;
}

bool FgLsfgBindDispatch(PFN_vkGetInstanceProcAddr gipa, VkInstance instance) {
    return g_lsfg.bind ? g_lsfg.bind(gipa, instance) : false;
}
VkrLsfg* FgLsfgCreate(VkDevice device, VkPhysicalDevice physical_device, const char* cache_path,
                      bool allow_fp16) {
    return g_lsfg.create ? g_lsfg.create(device, physical_device, cache_path, allow_fp16) : nullptr;
}
void FgLsfgDestroy(VkrLsfg* lsfg) {
    if (g_lsfg.destroy) g_lsfg.destroy(lsfg);
}
void FgLsfgConfigure(VkrLsfg* lsfg, uint32_t multiplier, uint32_t target_rate, float flow_scale,
                     float refresh_rate) {
    if (g_lsfg.configure) g_lsfg.configure(lsfg, multiplier, target_rate, flow_scale, refresh_rate);
}
void FgLsfgSetRefreshRate(VkrLsfg* lsfg, float refresh_rate) {
    if (g_lsfg.setRefresh) g_lsfg.setRefresh(lsfg, refresh_rate);
}
void FgLsfgSetGuestExtent(VkrLsfg* lsfg, uint32_t width, uint32_t height) {
    if (g_lsfg.setGuest) g_lsfg.setGuest(lsfg, width, height);
}
bool FgLsfgPrepare(VkrLsfg* lsfg, uint32_t width, uint32_t height, VkFormat format) {
    return g_lsfg.prepare ? g_lsfg.prepare(lsfg, width, height, format) : false;
}
uint32_t FgLsfgPlan(VkrLsfg* lsfg, uint32_t capacity, uint64_t source_frames) {
    return g_lsfg.plan ? g_lsfg.plan(lsfg, capacity, source_frames) : 0;
}
void FgLsfgProcess(VkrLsfg* lsfg, VkCommandBuffer cmd, VkImage source, uint32_t width,
                   uint32_t height, uint32_t generations) {
    if (g_lsfg.process) g_lsfg.process(lsfg, cmd, source, width, height, generations);
}
void FgLsfgGenerateInto(VkrLsfg* lsfg, VkCommandBuffer cmd, uint32_t generation,
                        uint32_t target_index, VkImage target_image, VkImageView target_view,
                        uint32_t width, uint32_t height) {
    if (g_lsfg.generate)
        g_lsfg.generate(lsfg, cmd, generation, target_index, target_image, target_view, width, height);
}
void FgLsfgForgetTargets(VkrLsfg* lsfg) {
    if (g_lsfg.forget) g_lsfg.forget(lsfg);
}

bool FgWfgBindDispatch(PFN_vkGetInstanceProcAddr gipa, VkInstance instance) {
    return g_wfg.bind ? g_wfg.bind(gipa, instance) : false;
}
VkrWfg* FgWfgCreate(VkDevice device, VkPhysicalDevice physicalDevice) {
    return g_wfg.create ? g_wfg.create(device, physicalDevice) : nullptr;
}
void FgWfgDestroy(VkrWfg* engine) {
    if (g_wfg.destroy) g_wfg.destroy(engine);
}
void FgWfgConfigure(VkrWfg* engine, uint32_t multiplier, uint32_t targetRate, uint32_t quality,
                    float refreshRate) {
    if (g_wfg.configure) g_wfg.configure(engine, multiplier, targetRate, quality, refreshRate);
}
bool FgWfgPrepare(VkrWfg* engine, uint32_t width, uint32_t height, VkFormat format) {
    return g_wfg.prepare ? g_wfg.prepare(engine, width, height, format) : false;
}
uint32_t FgWfgPlan(VkrWfg* engine, uint32_t capacity, uint64_t sourceFrames, float refreshRate) {
    return g_wfg.plan ? g_wfg.plan(engine, capacity, sourceFrames, refreshRate) : 0;
}
bool FgWfgNeedsHistory(const VkrWfg* engine) {
    return g_wfg.needs ? g_wfg.needs(engine) : false;
}
void FgWfgProcess(VkrWfg* engine, VkCommandBuffer cmd, VkImage source, uint32_t width,
                  uint32_t height, uint32_t generations) {
    if (g_wfg.process) g_wfg.process(engine, cmd, source, width, height, generations);
}
void FgWfgGenerateInto(VkrWfg* engine, VkCommandBuffer cmd, uint32_t generation, VkImage target,
                       VkImageView view, uint32_t width, uint32_t height) {
    if (g_wfg.generate) g_wfg.generate(engine, cmd, generation, target, view, width, height);
}
void FgWfgForgetTargets(VkrWfg* engine) {
    if (g_wfg.forget) g_wfg.forget(engine);
}

// Host stubs: real implementations live in libfg_tuning.so when loaded.
FG_LOADER_EXPORT bool VulkanRendererFrameGenRender(VulkanRendererContext* ctx) {
    return g_tuning.render ? g_tuning.render(ctx) : false;
}
FG_LOADER_EXPORT void VulkanRendererFrameGenNoteContent(VulkanRendererContext* ctx, int width, int height) {
    if (g_tuning.note) g_tuning.note(ctx, width, height);
}
FG_LOADER_EXPORT void VulkanRendererFrameGenConfigure(VulkanRendererContext* ctx, bool enabled, int mode,
                                                      int quality, int multiplier, float targetHz) {
    if (g_tuning.configure) g_tuning.configure(ctx, enabled, mode, quality, multiplier, targetHz);
}
FG_LOADER_EXPORT FrameGenStats VulkanRendererFrameGenGetStats(VulkanRendererContext* ctx) {
    return g_tuning.stats ? g_tuning.stats(ctx) : FrameGenStats{};
}
FG_LOADER_EXPORT void VulkanRendererFrameGenNoteVsync(int64_t frameTimeNs) {
    if (g_tuning.vsync) g_tuning.vsync(frameTimeNs);
}
FG_LOADER_EXPORT bool VulkanRendererFrameGenSourceUncapped() {
    return g_tuning.uncapped ? g_tuning.uncapped() : false;
}
FG_LOADER_EXPORT int VulkanRendererFrameGenSourceCap() {
    return g_tuning.cap ? g_tuning.cap() : 0;
}
FG_LOADER_EXPORT void VulkanRendererFrameGenDestroy(VulkanRendererContext* ctx) {
    if (g_tuning.destroy) g_tuning.destroy(ctx);
}
FG_LOADER_EXPORT void VulkanRendererFrameGenSetDynamicTarget(float fps) {
    g_dynTarget.store(fps);
    if (g_tuning.target) g_tuning.target(fps);
}
