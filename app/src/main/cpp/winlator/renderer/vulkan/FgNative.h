#pragma once

#include <cstdint>

#include "lsfg/vkr_lsfg.h"
#include "wfg/vkr_wfg.h"
#include "tuningFG/FrameGen.h"

#define FG_LOADER_EXPORT __attribute__((visibility("default")))

/**
 * Load Frame Gen plugins from a module's lib/arm64-v8a directory.
 * preferXpp: for fg-tuning, 1 = libfg_tuning_xpp.so (X++), 0 = libfg_tuning.so (Java X11),
 *            -1 = probe which presenter .so is already loaded (do not preload both first).
 */
FG_LOADER_EXPORT bool FgNativeLoadModule(const char* moduleId, const char* libDir, int preferXpp);

/** Drop all dlopen handles and reset ops to no-ops. */
FG_LOADER_EXPORT void FgNativeUnloadAll(void);

FG_LOADER_EXPORT bool FgNativeHasLsfg(void);
FG_LOADER_EXPORT bool FgNativeHasWfg(void);
FG_LOADER_EXPORT bool FgNativeHasTuning(void);

FG_LOADER_EXPORT bool FgLsfgBindDispatch(PFN_vkGetInstanceProcAddr gipa, VkInstance instance);
FG_LOADER_EXPORT VkrLsfg* FgLsfgCreate(VkDevice device, VkPhysicalDevice physical_device,
                                       const char* cache_path, bool allow_fp16);
FG_LOADER_EXPORT void FgLsfgDestroy(VkrLsfg* lsfg);
FG_LOADER_EXPORT void FgLsfgConfigure(VkrLsfg* lsfg, uint32_t multiplier, uint32_t target_rate,
                                      float flow_scale, float refresh_rate);
FG_LOADER_EXPORT void FgLsfgSetRefreshRate(VkrLsfg* lsfg, float refresh_rate);
FG_LOADER_EXPORT void FgLsfgSetGuestExtent(VkrLsfg* lsfg, uint32_t width, uint32_t height);
FG_LOADER_EXPORT bool FgLsfgPrepare(VkrLsfg* lsfg, uint32_t width, uint32_t height, VkFormat format);
FG_LOADER_EXPORT uint32_t FgLsfgPlan(VkrLsfg* lsfg, uint32_t capacity, uint64_t source_frames);
FG_LOADER_EXPORT void FgLsfgProcess(VkrLsfg* lsfg, VkCommandBuffer cmd, VkImage source,
                                    uint32_t width, uint32_t height, uint32_t generations);
FG_LOADER_EXPORT void FgLsfgGenerateInto(VkrLsfg* lsfg, VkCommandBuffer cmd, uint32_t generation,
                                         uint32_t target_index, VkImage target_image,
                                         VkImageView target_view, uint32_t width, uint32_t height);
FG_LOADER_EXPORT void FgLsfgForgetTargets(VkrLsfg* lsfg);

FG_LOADER_EXPORT bool FgWfgBindDispatch(PFN_vkGetInstanceProcAddr gipa, VkInstance instance);
FG_LOADER_EXPORT VkrWfg* FgWfgCreate(VkDevice device, VkPhysicalDevice physicalDevice);
FG_LOADER_EXPORT void FgWfgDestroy(VkrWfg* engine);
FG_LOADER_EXPORT void FgWfgConfigure(VkrWfg* engine, uint32_t multiplier, uint32_t targetRate,
                                     uint32_t quality, float refreshRate);
FG_LOADER_EXPORT bool FgWfgPrepare(VkrWfg* engine, uint32_t width, uint32_t height, VkFormat format);
FG_LOADER_EXPORT uint32_t FgWfgPlan(VkrWfg* engine, uint32_t capacity, uint64_t sourceFrames,
                                    float refreshRate);
FG_LOADER_EXPORT bool FgWfgNeedsHistory(const VkrWfg* engine);
FG_LOADER_EXPORT void FgWfgProcess(VkrWfg* engine, VkCommandBuffer cmd, VkImage source,
                                   uint32_t width, uint32_t height, uint32_t generations);
FG_LOADER_EXPORT void FgWfgGenerateInto(VkrWfg* engine, VkCommandBuffer cmd, uint32_t generation,
                                        VkImage target, VkImageView view, uint32_t width,
                                        uint32_t height);
FG_LOADER_EXPORT void FgWfgForgetTargets(VkrWfg* engine);
