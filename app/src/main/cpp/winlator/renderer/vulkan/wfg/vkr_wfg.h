#pragma once

#include <vulkan/vulkan.h>
#include <cstdint>

#ifdef __cplusplus
extern "C" {
#endif

// Must stay default-visible: fg_wfg is built with -fvisibility=hidden and
// --export-dynamic-symbol does not promote hidden static-lib symbols.
#ifndef VKR_WFG_API
#define VKR_WFG_API __attribute__((visibility("default")))
#endif

typedef struct VkrWfg VkrWfg;

VKR_WFG_API bool vkr_wfg_bind_dispatch(PFN_vkGetInstanceProcAddr gipa, VkInstance instance);
VKR_WFG_API VkrWfg* vkr_wfg_create(VkDevice device, VkPhysicalDevice physicalDevice);
VKR_WFG_API void vkr_wfg_destroy(VkrWfg* engine);
VKR_WFG_API void vkr_wfg_configure(VkrWfg* engine, uint32_t multiplier, uint32_t targetRate,
                                   uint32_t quality, float refreshRate);
VKR_WFG_API bool vkr_wfg_prepare(VkrWfg* engine, uint32_t width, uint32_t height, VkFormat format);
VKR_WFG_API uint32_t vkr_wfg_plan(VkrWfg* engine, uint32_t capacity, uint64_t sourceFrames,
                                  float refreshRate);
VKR_WFG_API bool vkr_wfg_needs_history(const VkrWfg* engine);
VKR_WFG_API void vkr_wfg_process(VkrWfg* engine, VkCommandBuffer cmd, VkImage source,
                                 uint32_t width, uint32_t height, uint32_t generations);
VKR_WFG_API void vkr_wfg_generate_into(VkrWfg* engine, VkCommandBuffer cmd, uint32_t generation,
                                       VkImage target, VkImageView view, uint32_t width,
                                       uint32_t height);
VKR_WFG_API void vkr_wfg_forget_targets(VkrWfg* engine);

#ifdef __cplusplus
}
#endif
