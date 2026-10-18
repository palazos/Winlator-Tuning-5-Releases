#include "FrameGen.h"
#include "VulkanRendererContext.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>
#include <stdexcept>
#include <thread>

#include "fg_down_comp.h"
#include "fg_flow_comp.h"
#include "fg_filter_comp.h"
#include "fg_interp_comp.h"

#define FG_TAG "Winlator_FrameGen"
#define FG_LOGI(...) __android_log_print(ANDROID_LOG_INFO, FG_TAG, __VA_ARGS__)
#define FG_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, FG_TAG, __VA_ARGS__)

namespace {

using Clock = std::chrono::steady_clock;

constexpr int      kRing        = 3;   // prev / cur / spare scene images
constexpr int      kMaxLevels   = 6;
constexpr int      kMaxGen      = 3;
constexpr uint32_t kMinLevelDim = 24;  // coarsest pyramid level is at least this large

// Minimum share of the screen a window must cover to count as "the game".
constexpr float kContentAreaShare = 0.10f;

struct DownPC   { float ratio; };
struct FlowPC   { int32_t size[2]; int32_t radius, hasPrior, patchMode, subpel; float lambda, pad; };
struct FilterPC { int32_t size[2]; int32_t mode; };
struct InterpPC { float outSize[2]; float flowSize[2]; float t, occLo, occHi, diffLo; };
constexpr uint32_t kPushSize = 32;
static_assert(sizeof(FlowPC) == kPushSize && sizeof(InterpPC) == kPushSize, "push constant size");

double msBetween(Clock::time_point a, Clock::time_point b) {
    return std::chrono::duration<double, std::milli>(b - a).count();
}

}  // namespace

struct FgImage {
    VkImage        image  = VK_NULL_HANDLE;
    VkDeviceMemory memory = VK_NULL_HANDLE;
    VkImageView    view   = VK_NULL_HANDLE;
};

struct FrameGenState {
    // Configuration, written from any thread.
    std::atomic<bool>     enabled{false};
    std::atomic<int>      mode{0};      // 0..2 fixed 2x..4x, 3 adaptive
    std::atomic<int>      quality{1};   // flow resolution: 0 low, 1 balanced, 2 high
    std::atomic<int>      latency{1};   // 0 low latency, 1 balanced, 2 smooth
    std::atomic<float>    targetHz{60.f};
    std::atomic<uint64_t> contentSerial{0};
    std::atomic<bool>     reconfigure{false};

    std::mutex    statsMutex;
    FrameGenStats stats;

    // Everything below is touched by the render thread only.
    bool active = false;
    std::atomic<bool> failed{false};  // also cleared by the configuring thread

    struct {
        PFN_vkCreateComputePipelines CreateComputePipelines = nullptr;
        PFN_vkCmdDispatch            CmdDispatch            = nullptr;
        PFN_vkCreateQueryPool        CreateQueryPool        = nullptr;
        PFN_vkDestroyQueryPool       DestroyQueryPool       = nullptr;
        PFN_vkCmdResetQueryPool      CmdResetQueryPool      = nullptr;
        PFN_vkCmdWriteTimestamp      CmdWriteTimestamp      = nullptr;
        PFN_vkGetQueryPoolResults    GetQueryPoolResults    = nullptr;
    } fvk;
    float tsPeriodNs = 0.f;
    bool  tsValid = false;

    // Geometry
    uint32_t W = 0, H = 0;
    int      levels = 0;
    uint32_t lw[kMaxLevels] = {}, lh[kMaxLevels] = {};
    int      appliedQuality = -1;

    // GPU objects
    VkRenderPass          scenePass = VK_NULL_HANDLE;
    VkDescriptorSetLayout compLayout = VK_NULL_HANDLE;
    VkPipelineLayout      compPipeLayout = VK_NULL_HANDLE;
    VkDescriptorPool      pool = VK_NULL_HANDLE;
    VkSampler             linearSampler = VK_NULL_HANDLE;
    VkSampler             nearestSampler = VK_NULL_HANDLE;
    VkPipeline            pipeDown = VK_NULL_HANDLE, pipeFlow = VK_NULL_HANDLE,
                          pipeFilter = VK_NULL_HANDLE, pipeInterp = VK_NULL_HANDLE;
    VkQueryPool           queryPool = VK_NULL_HANDLE;

    FgImage      scene[kRing];
    VkFramebuffer sceneFb[kRing] = {};
    FgImage      pyr[kRing][kMaxLevels];
    FgImage      flow[kMaxLevels];
    FgImage      flowFinal;
    FgImage      dummy;
    FgImage      gen[kMaxGen];

    VkDescriptorSet dsDown0[kRing] = {};
    VkDescriptorSet dsDownN[kRing][kMaxLevels] = {};
    VkDescriptorSet dsFlow[kRing][kRing][kMaxLevels] = {};
    VkDescriptorSet dsFilter = VK_NULL_HANDLE;
    VkDescriptorSet dsInterp[kRing][kRing][kMaxGen] = {};
    VkDescriptorSet composeScene[kRing] = {};
    VkDescriptorSet composeGen[kMaxGen] = {};

    VkCommandBuffer sceneCb[kRing] = {};
    VkCommandBuffer fgCb[kRing] = {};
    VkCommandBuffer barrierCb = VK_NULL_HANDLE;
    VkFence         sceneFence[kRing] = {};
    VkFence         fgFence[kRing] = {};
    bool            fgUsed[kRing] = {};
    uint64_t        slotSerial[kRing] = {};

    // Ring and timing
    int  prevSlot = -1, curSlot = -1;
    bool pyrValid[kRing] = {};
    uint64_t lastSerial = 0;
    bool haveArrival = false;
    Clock::time_point lastArrival;
    double intervalMs = 0.0;
    int    intervalSamples = 0;
    int    kApplied = -1, kVotes = 0;
    double gpuMsEma = 0.0;
    bool   overloaded = false;
    uint32_t newFrameCount = 0;
    std::vector<VulkanRendererContext::DrawEntry> composeDraws;

    // Statistics window
    Clock::time_point statsStart;
    uint32_t srcCount = 0, outCount = 0;
    double   latencyEma = 0.0;
    int      lastK = 0;

    struct FrameBuild {
        float ox = 0, oy = 0, sx = 1, sy = 1, cw = 1, ch = 1;
        short ptrX = 0, ptrY = 0, curHotX = 0, curHotY = 0, curW = 0, curH = 0;
        bool  curVis = false;
        VkBuffer curUpload = VK_NULL_HANDLE;
        bool  hasCurUpload = false;
        VkRect2D scissor{};
        struct PendingAHB { AHardwareBuffer* ahb; VkImage image; };
        struct PendingTex { int64_t id; VkImage image; };
        std::vector<PendingAHB> pendingAHB;
        std::vector<PendingTex> pendingTex;
    };

    // ---- lifecycle ----
    bool loadFunctions(VulkanRendererContext* c);
    bool activate(VulkanRendererContext* c);
    void deactivate(VulkanRendererContext* c);
    bool createPipelines(VulkanRendererContext* c);
    bool createResources(VulkanRendererContext* c);
    void destroyResources(VulkanRendererContext* c);
    void destroyPipelines(VulkanRendererContext* c);
    bool makeImage(VulkanRendererContext* c, FgImage& img, uint32_t w, uint32_t h,
                   VkFormat fmt, VkImageUsageFlags usage);
    void destroyImage(VulkanRendererContext* c, FgImage& img);
    VkPipeline makeComputePipeline(VulkanRendererContext* c, const uint32_t* code, size_t size);
    VkDescriptorSet allocSet(VulkanRendererContext* c, VkDescriptorSetLayout layout);
    void writeCompute(VulkanRendererContext* c, VkDescriptorSet ds,
                      VkImageView a, VkImageLayout la, VkImageView b, VkImageLayout lb,
                      VkImageView cc, VkImageLayout lc, VkImageView out);
    void writeCompose(VulkanRendererContext* c, VkDescriptorSet ds, VkImageView view,
                      VkImageLayout layout);

    // ---- per frame ----
    bool renderFrame(VulkanRendererContext* c);
    void prepare(VulkanRendererContext* c, FrameBuild& fb);
    void retireTextures(VulkanRendererContext* c, int slot);
    bool presentCompose(VulkanRendererContext* c, VkDescriptorSet ds, const FrameBuild& fb,
                        bool withCursorUpload);
    void recordCompute(VulkanRendererContext* c, VkCommandBuffer cb, int slot, int prev, int cur,
                       int k, bool needPrevPyr);
    void buildPyramid(VulkanRendererContext* c, VkCommandBuffer cb, int slot);
    void dispatch(VulkanRendererContext* c, VkCommandBuffer cb, VkPipeline pipe, VkDescriptorSet ds,
                  const void* pc, uint32_t pcSize, uint32_t w, uint32_t h);
    void memBarrier(VulkanRendererContext* c, VkCommandBuffer cb, VkPipelineStageFlags src,
                    VkPipelineStageFlags dst, VkAccessFlags srcA, VkAccessFlags dstA);
    void waitFence(VulkanRendererContext* c, VkFence fence);
    void collectGpuTime(VulkanRendererContext* c, int slot);
    int  decideK(double intervalNow);
    int  pickSlot() const {
        for (int i = 0; i < kRing; ++i) if (i != prevSlot && i != curSlot) return i;
        return 0;
    }
    void sleepUntil(Clock::time_point t) {
        auto now = Clock::now();
        if (t <= now) return;
        std::this_thread::sleep_until(std::min(t, now + std::chrono::milliseconds(60)));
    }
    void publishStats(bool force, int state);
};

// ---------------------------------------------------------------------------
// Lifecycle
// ---------------------------------------------------------------------------

bool FrameGenState::loadFunctions(VulkanRendererContext* c) {
    if (fvk.CmdDispatch) return true;
    auto get = [&](const char* name) -> PFN_vkVoidFunction {
        return c->vk_.GetDeviceProcAddr ? c->vk_.GetDeviceProcAddr(c->device, name) : nullptr;
    };
#define FG_LOAD(fn) fvk.fn = reinterpret_cast<PFN_vk##fn>(get("vk" #fn))
    FG_LOAD(CreateComputePipelines);
    FG_LOAD(CmdDispatch);
    FG_LOAD(CreateQueryPool);
    FG_LOAD(DestroyQueryPool);
    FG_LOAD(CmdResetQueryPool);
    FG_LOAD(CmdWriteTimestamp);
    FG_LOAD(GetQueryPoolResults);
#undef FG_LOAD
    if (!fvk.CreateComputePipelines || !fvk.CmdDispatch) {
        fvk.CmdDispatch = nullptr;
        return false;
    }

    VkPhysicalDeviceProperties props{};
    c->vk_.GetPhysicalDeviceProperties(c->physicalDevice, &props);
    tsPeriodNs = props.limits.timestampPeriod;
    uint32_t qCount = 0;
    c->vk_.GetPhysicalDeviceQueueFamilyProperties(c->physicalDevice, &qCount, nullptr);
    std::vector<VkQueueFamilyProperties> qProps(qCount);
    c->vk_.GetPhysicalDeviceQueueFamilyProperties(c->physicalDevice, &qCount, qProps.data());
    tsValid = fvk.CreateQueryPool && fvk.CmdResetQueryPool && fvk.CmdWriteTimestamp &&
              fvk.GetQueryPoolResults && tsPeriodNs > 0.f &&
              c->graphicsQueueFamilyIndex < qCount &&
              qProps[c->graphicsQueueFamilyIndex].timestampValidBits > 0;
    return true;
}

bool FrameGenState::makeImage(VulkanRendererContext* c, FgImage& img, uint32_t w, uint32_t h,
                              VkFormat fmt, VkImageUsageFlags usage) {
    auto& vk = c->vk_;
    VkImageCreateInfo ii{};
    ii.sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO;
    ii.imageType = VK_IMAGE_TYPE_2D;
    ii.format = fmt;
    ii.extent = {w, h, 1};
    ii.mipLevels = 1;
    ii.arrayLayers = 1;
    ii.samples = VK_SAMPLE_COUNT_1_BIT;
    ii.tiling = VK_IMAGE_TILING_OPTIMAL;
    ii.usage = usage;
    ii.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
    ii.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
    if (vk.CreateImage(c->device, &ii, nullptr, &img.image) != VK_SUCCESS) return false;

    VkMemoryRequirements req{};
    vk.GetImageMemoryRequirements(c->device, img.image, &req);
    VkMemoryAllocateInfo ai{};
    ai.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;
    ai.allocationSize = req.size;
    ai.memoryTypeIndex = c->findMemType(req.memoryTypeBits, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
    if (vk.AllocateMemory(c->device, &ai, nullptr, &img.memory) != VK_SUCCESS) return false;
    vk.BindImageMemory(c->device, img.image, img.memory, 0);

    VkImageViewCreateInfo vi{};
    vi.sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO;
    vi.image = img.image;
    vi.viewType = VK_IMAGE_VIEW_TYPE_2D;
    vi.format = fmt;
    vi.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    return vk.CreateImageView(c->device, &vi, nullptr, &img.view) == VK_SUCCESS;
}

void FrameGenState::destroyImage(VulkanRendererContext* c, FgImage& img) {
    auto& vk = c->vk_;
    if (img.view)   vk.DestroyImageView(c->device, img.view, nullptr);
    if (img.image)  vk.DestroyImage(c->device, img.image, nullptr);
    if (img.memory) vk.FreeMemory(c->device, img.memory, nullptr);
    img = {};
}

VkPipeline FrameGenState::makeComputePipeline(VulkanRendererContext* c, const uint32_t* code,
                                              size_t size) {
    VkShaderModule module = c->makeShader(code, size);
    VkComputePipelineCreateInfo ci{};
    ci.sType = VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO;
    ci.stage.sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO;
    ci.stage.stage = VK_SHADER_STAGE_COMPUTE_BIT;
    ci.stage.module = module;
    ci.stage.pName = "main";
    ci.layout = compPipeLayout;
    VkPipeline pipe = VK_NULL_HANDLE;
    VkResult r = fvk.CreateComputePipelines(c->device, VK_NULL_HANDLE, 1, &ci, nullptr, &pipe);
    c->vk_.DestroyShaderModule(c->device, module, nullptr);
    if (r != VK_SUCCESS) throw std::runtime_error("compute pipeline");
    return pipe;
}

bool FrameGenState::createPipelines(VulkanRendererContext* c) {
    auto& vk = c->vk_;

    VkDescriptorSetLayoutBinding b[4]{};
    for (int i = 0; i < 4; ++i) {
        b[i].binding = (uint32_t)i;
        b[i].descriptorCount = 1;
        b[i].stageFlags = VK_SHADER_STAGE_COMPUTE_BIT;
        b[i].descriptorType = i < 3 ? VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER
                                    : VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
    }
    VkDescriptorSetLayoutCreateInfo lci{};
    lci.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO;
    lci.bindingCount = 4;
    lci.pBindings = b;
    if (vk.CreateDescriptorSetLayout(c->device, &lci, nullptr, &compLayout) != VK_SUCCESS)
        return false;

    VkPushConstantRange pr{VK_SHADER_STAGE_COMPUTE_BIT, 0, kPushSize};
    VkPipelineLayoutCreateInfo pli{};
    pli.sType = VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO;
    pli.setLayoutCount = 1;
    pli.pSetLayouts = &compLayout;
    pli.pushConstantRangeCount = 1;
    pli.pPushConstantRanges = &pr;
    if (vk.CreatePipelineLayout(c->device, &pli, nullptr, &compPipeLayout) != VK_SUCCESS)
        return false;

    pipeDown   = makeComputePipeline(c, fg_down_comp_code,   sizeof(fg_down_comp_code));
    pipeFlow   = makeComputePipeline(c, fg_flow_comp_code,   sizeof(fg_flow_comp_code));
    pipeFilter = makeComputePipeline(c, fg_filter_comp_code, sizeof(fg_filter_comp_code));
    pipeInterp = makeComputePipeline(c, fg_interp_comp_code, sizeof(fg_interp_comp_code));

    VkSamplerCreateInfo sci{};
    sci.sType = VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO;
    sci.addressModeU = sci.addressModeV = sci.addressModeW = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
    sci.mipmapMode = VK_SAMPLER_MIPMAP_MODE_NEAREST;
    sci.magFilter = sci.minFilter = VK_FILTER_LINEAR;
    if (vk.CreateSampler(c->device, &sci, nullptr, &linearSampler) != VK_SUCCESS) return false;
    sci.magFilter = sci.minFilter = VK_FILTER_NEAREST;
    if (vk.CreateSampler(c->device, &sci, nullptr, &nearestSampler) != VK_SUCCESS) return false;

    // Same attachment setup as the swapchain pass so the existing pipelines stay
    // compatible; only the final layout differs because the result is sampled.
    VkAttachmentDescription att{};
    att.format = c->swapchainFmt;
    att.samples = VK_SAMPLE_COUNT_1_BIT;
    att.loadOp = VK_ATTACHMENT_LOAD_OP_CLEAR;
    att.storeOp = VK_ATTACHMENT_STORE_OP_STORE;
    att.stencilLoadOp = VK_ATTACHMENT_LOAD_OP_DONT_CARE;
    att.stencilStoreOp = VK_ATTACHMENT_STORE_OP_DONT_CARE;
    att.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
    att.finalLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
    VkAttachmentReference ref{0, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL};
    VkSubpassDescription sub{};
    sub.pipelineBindPoint = VK_PIPELINE_BIND_POINT_GRAPHICS;
    sub.colorAttachmentCount = 1;
    sub.pColorAttachments = &ref;
    VkSubpassDependency dep{};
    dep.srcSubpass = VK_SUBPASS_EXTERNAL;
    dep.dstSubpass = 0;
    dep.srcStageMask = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
    dep.dstStageMask = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
    dep.dstAccessMask = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
    VkRenderPassCreateInfo rci{};
    rci.sType = VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO;
    rci.attachmentCount = 1;
    rci.pAttachments = &att;
    rci.subpassCount = 1;
    rci.pSubpasses = &sub;
    rci.dependencyCount = 1;
    rci.pDependencies = &dep;
    if (vk.CreateRenderPass(c->device, &rci, nullptr, &scenePass) != VK_SUCCESS) return false;

    // Pre-recorded full barrier submitted ahead of each frame so scene images
    // are never rewritten while earlier passes still read them.
    VkCommandBufferAllocateInfo cai{};
    cai.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO;
    cai.commandPool = c->cmdPool;
    cai.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
    cai.commandBufferCount = 1;
    if (vk.AllocateCommandBuffers(c->device, &cai, &barrierCb) != VK_SUCCESS) return false;
    VkCommandBufferBeginInfo bi{};
    bi.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
    bi.flags = VK_COMMAND_BUFFER_USAGE_SIMULTANEOUS_USE_BIT;
    vk.BeginCommandBuffer(barrierCb, &bi);
    memBarrier(c, barrierCb, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
               VK_ACCESS_MEMORY_WRITE_BIT, VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT);
    vk.EndCommandBuffer(barrierCb);

    VkCommandBufferAllocateInfo cbs{};
    cbs.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO;
    cbs.commandPool = c->cmdPool;
    cbs.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
    cbs.commandBufferCount = kRing;
    if (vk.AllocateCommandBuffers(c->device, &cbs, sceneCb) != VK_SUCCESS) return false;
    if (vk.AllocateCommandBuffers(c->device, &cbs, fgCb) != VK_SUCCESS) return false;

    VkFenceCreateInfo fi{};
    fi.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO;
    fi.flags = VK_FENCE_CREATE_SIGNALED_BIT;
    for (int i = 0; i < kRing; ++i) {
        if (vk.CreateFence(c->device, &fi, nullptr, &sceneFence[i]) != VK_SUCCESS ||
            vk.CreateFence(c->device, &fi, nullptr, &fgFence[i]) != VK_SUCCESS) return false;
    }

    if (tsValid) {
        VkQueryPoolCreateInfo qi{};
        qi.sType = VK_STRUCTURE_TYPE_QUERY_POOL_CREATE_INFO;
        qi.queryType = VK_QUERY_TYPE_TIMESTAMP;
        qi.queryCount = kRing * 2;
        if (fvk.CreateQueryPool(c->device, &qi, nullptr, &queryPool) != VK_SUCCESS)
            tsValid = false;
    }
    return true;
}

VkDescriptorSet FrameGenState::allocSet(VulkanRendererContext* c, VkDescriptorSetLayout layout) {
    VkDescriptorSetAllocateInfo ai{};
    ai.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO;
    ai.descriptorPool = pool;
    ai.descriptorSetCount = 1;
    ai.pSetLayouts = &layout;
    VkDescriptorSet ds = VK_NULL_HANDLE;
    if (c->vk_.AllocateDescriptorSets(c->device, &ai, &ds) != VK_SUCCESS)
        throw std::runtime_error("descriptor set");
    return ds;
}

void FrameGenState::writeCompute(VulkanRendererContext* c, VkDescriptorSet ds,
                                 VkImageView a, VkImageLayout la, VkImageView b, VkImageLayout lb,
                                 VkImageView cc, VkImageLayout lc, VkImageView out) {
    VkDescriptorImageInfo infos[4]{};
    infos[0] = {linearSampler, a, la};
    infos[1] = {linearSampler, b, lb};
    infos[2] = {linearSampler, cc, lc};
    infos[3] = {VK_NULL_HANDLE, out, VK_IMAGE_LAYOUT_GENERAL};
    VkWriteDescriptorSet w[4]{};
    for (int i = 0; i < 4; ++i) {
        w[i].sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
        w[i].dstSet = ds;
        w[i].dstBinding = (uint32_t)i;
        w[i].descriptorCount = 1;
        w[i].descriptorType = i < 3 ? VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER
                                    : VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
        w[i].pImageInfo = &infos[i];
    }
    c->vk_.UpdateDescriptorSets(c->device, 4, w, 0, nullptr);
}

void FrameGenState::writeCompose(VulkanRendererContext* c, VkDescriptorSet ds, VkImageView view,
                                 VkImageLayout layout) {
    VkDescriptorImageInfo info{nearestSampler, view, layout};
    VkWriteDescriptorSet w{};
    w.sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
    w.dstSet = ds;
    w.dstBinding = 0;
    w.descriptorCount = 1;
    w.descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
    w.pImageInfo = &info;
    c->vk_.UpdateDescriptorSets(c->device, 1, &w, 0, nullptr);
}

bool FrameGenState::createResources(VulkanRendererContext* c) {
    auto& vk = c->vk_;
    W = c->swapchainExt.width;
    H = c->swapchainExt.height;
    appliedQuality = quality.load();

    static const float kScale[3] = {0.25f, 0.35f, 0.5f};
    const float scale = kScale[std::clamp(appliedQuality, 0, 2)];
    lw[0] = std::max<uint32_t>(32, (uint32_t)std::lround(W * scale));
    lh[0] = std::max<uint32_t>(32, (uint32_t)std::lround(H * scale));
    levels = 1;
    while (levels < kMaxLevels && std::min(lw[levels - 1], lh[levels - 1]) >= 2 * kMinLevelDim) {
        lw[levels] = (lw[levels - 1] + 1) / 2;
        lh[levels] = (lh[levels - 1] + 1) / 2;
        ++levels;
    }

    const VkImageUsageFlags sceneUse = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
    const VkImageUsageFlags computeUse = VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;

    for (int s = 0; s < kRing; ++s) {
        if (!makeImage(c, scene[s], W, H, c->swapchainFmt, sceneUse)) return false;
        VkFramebufferCreateInfo fi{};
        fi.sType = VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO;
        fi.renderPass = scenePass;
        fi.attachmentCount = 1;
        fi.pAttachments = &scene[s].view;
        fi.width = W;
        fi.height = H;
        fi.layers = 1;
        if (vk.CreateFramebuffer(c->device, &fi, nullptr, &sceneFb[s]) != VK_SUCCESS) return false;
        for (int l = 0; l < levels; ++l)
            if (!makeImage(c, pyr[s][l], lw[l], lh[l], VK_FORMAT_R8G8B8A8_UNORM, computeUse))
                return false;
    }
    for (int l = 0; l < levels; ++l)
        if (!makeImage(c, flow[l], lw[l], lh[l], VK_FORMAT_R16G16B16A16_SFLOAT, computeUse))
            return false;
    if (!makeImage(c, flowFinal, lw[0], lh[0], VK_FORMAT_R16G16B16A16_SFLOAT, computeUse)) return false;
    if (!makeImage(c, dummy, 1, 1, VK_FORMAT_R16G16B16A16_SFLOAT, computeUse)) return false;
    for (int j = 0; j < kMaxGen; ++j)
        if (!makeImage(c, gen[j], W, H, VK_FORMAT_R8G8B8A8_UNORM, computeUse)) return false;

    // Compute images stay in GENERAL for their whole life; barriers handle visibility.
    VkCommandBuffer cb = c->beginOneTime();
    std::vector<VkImageMemoryBarrier> bars;
    auto toGeneral = [&](FgImage& img) {
        VkImageMemoryBarrier b{};
        b.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        b.oldLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        b.newLayout = VK_IMAGE_LAYOUT_GENERAL;
        b.srcQueueFamilyIndex = b.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        b.image = img.image;
        b.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
        b.dstAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT;
        bars.push_back(b);
    };
    for (int s = 0; s < kRing; ++s) for (int l = 0; l < levels; ++l) toGeneral(pyr[s][l]);
    for (int l = 0; l < levels; ++l) toGeneral(flow[l]);
    toGeneral(flowFinal);
    toGeneral(dummy);
    for (int j = 0; j < kMaxGen; ++j) toGeneral(gen[j]);
    vk.CmdPipelineBarrier(cb, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                          0, 0, nullptr, 0, nullptr, (uint32_t)bars.size(), bars.data());
    c->endOneTime(cb);

    VkDescriptorPoolSize sizes[2] = {
        {VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 128 * 3},
        {VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, 128},
    };
    VkDescriptorPoolCreateInfo pci{};
    pci.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO;
    pci.maxSets = 128;
    pci.poolSizeCount = 2;
    pci.pPoolSizes = sizes;
    if (vk.CreateDescriptorPool(c->device, &pci, nullptr, &pool) != VK_SUCCESS) return false;

    const VkImageLayout RO = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
    const VkImageLayout GEN = VK_IMAGE_LAYOUT_GENERAL;
    VkImageView dv = dummy.view;

    for (int s = 0; s < kRing; ++s) {
        dsDown0[s] = allocSet(c, compLayout);
        writeCompute(c, dsDown0[s], scene[s].view, RO, dv, GEN, dv, GEN, pyr[s][0].view);
        for (int l = 1; l < levels; ++l) {
            dsDownN[s][l] = allocSet(c, compLayout);
            writeCompute(c, dsDownN[s][l], pyr[s][l - 1].view, GEN, dv, GEN, dv, GEN, pyr[s][l].view);
        }
        composeScene[s] = allocSet(c, c->dsLayout);
        writeCompose(c, composeScene[s], scene[s].view, RO);
    }
    for (int p = 0; p < kRing; ++p) {
        for (int q = 0; q < kRing; ++q) {
            if (p == q) continue;
            for (int l = 0; l < levels; ++l) {
                dsFlow[p][q][l] = allocSet(c, compLayout);
                VkImageView prior = (l < levels - 1) ? flow[l + 1].view : dv;
                writeCompute(c, dsFlow[p][q][l], pyr[p][l].view, GEN, pyr[q][l].view, GEN,
                             prior, GEN, flow[l].view);
            }
            for (int j = 0; j < kMaxGen; ++j) {
                dsInterp[p][q][j] = allocSet(c, compLayout);
                writeCompute(c, dsInterp[p][q][j], scene[p].view, RO, scene[q].view, RO,
                             flowFinal.view, GEN, gen[j].view);
            }
        }
    }
    dsFilter = allocSet(c, compLayout);
    writeCompute(c, dsFilter, flow[0].view, GEN, dv, GEN, dv, GEN, flowFinal.view);
    for (int j = 0; j < kMaxGen; ++j) {
        composeGen[j] = allocSet(c, c->dsLayout);
        writeCompose(c, composeGen[j], gen[j].view, GEN);
    }

    FG_LOGI("resources ready: %ux%u flow=%ux%u levels=%d quality=%d timestamps=%d",
            W, H, lw[0], lh[0], levels, appliedQuality, (int)tsValid);
    return true;
}

void FrameGenState::destroyResources(VulkanRendererContext* c) {
    auto& vk = c->vk_;
    if (pool) vk.DestroyDescriptorPool(c->device, pool, nullptr);
    pool = VK_NULL_HANDLE;
    std::memset(dsDown0, 0, sizeof(dsDown0));
    std::memset(dsDownN, 0, sizeof(dsDownN));
    std::memset(dsFlow, 0, sizeof(dsFlow));
    std::memset(dsInterp, 0, sizeof(dsInterp));
    std::memset(composeScene, 0, sizeof(composeScene));
    std::memset(composeGen, 0, sizeof(composeGen));
    dsFilter = VK_NULL_HANDLE;

    for (int s = 0; s < kRing; ++s) {
        if (sceneFb[s]) vk.DestroyFramebuffer(c->device, sceneFb[s], nullptr);
        sceneFb[s] = VK_NULL_HANDLE;
        destroyImage(c, scene[s]);
        for (int l = 0; l < kMaxLevels; ++l) destroyImage(c, pyr[s][l]);
    }
    for (int l = 0; l < kMaxLevels; ++l) destroyImage(c, flow[l]);
    destroyImage(c, flowFinal);
    destroyImage(c, dummy);
    for (int j = 0; j < kMaxGen; ++j) destroyImage(c, gen[j]);

    prevSlot = curSlot = -1;
    std::memset(pyrValid, 0, sizeof(pyrValid));
    std::memset(fgUsed, 0, sizeof(fgUsed));
}

void FrameGenState::destroyPipelines(VulkanRendererContext* c) {
    auto& vk = c->vk_;
    for (int i = 0; i < kRing; ++i) {
        if (sceneFence[i]) vk.DestroyFence(c->device, sceneFence[i], nullptr);
        if (fgFence[i])    vk.DestroyFence(c->device, fgFence[i], nullptr);
        sceneFence[i] = fgFence[i] = VK_NULL_HANDLE;
    }
    if (sceneCb[0]) vk.FreeCommandBuffers(c->device, c->cmdPool, kRing, sceneCb);
    if (fgCb[0])    vk.FreeCommandBuffers(c->device, c->cmdPool, kRing, fgCb);
    if (barrierCb)  vk.FreeCommandBuffers(c->device, c->cmdPool, 1, &barrierCb);
    std::memset(sceneCb, 0, sizeof(sceneCb));
    std::memset(fgCb, 0, sizeof(fgCb));
    barrierCb = VK_NULL_HANDLE;
    if (queryPool) fvk.DestroyQueryPool(c->device, queryPool, nullptr);
    queryPool = VK_NULL_HANDLE;
    if (scenePass) vk.DestroyRenderPass(c->device, scenePass, nullptr);
    scenePass = VK_NULL_HANDLE;
    VkPipeline* pipes[] = {&pipeDown, &pipeFlow, &pipeFilter, &pipeInterp};
    for (VkPipeline* p : pipes) {
        if (*p) vk.DestroyPipeline(c->device, *p, nullptr);
        *p = VK_NULL_HANDLE;
    }
    if (compPipeLayout) vk.DestroyPipelineLayout(c->device, compPipeLayout, nullptr);
    if (compLayout) vk.DestroyDescriptorSetLayout(c->device, compLayout, nullptr);
    compPipeLayout = VK_NULL_HANDLE;
    compLayout = VK_NULL_HANDLE;
    if (linearSampler) vk.DestroySampler(c->device, linearSampler, nullptr);
    if (nearestSampler) vk.DestroySampler(c->device, nearestSampler, nullptr);
    linearSampler = nearestSampler = VK_NULL_HANDLE;
}

bool FrameGenState::activate(VulkanRendererContext* c) {
    if (!loadFunctions(c)) {
        FG_LOGE("compute entry points unavailable");
        return false;
    }
    c->vk_.DeviceWaitIdle(c->device);
    {
        std::lock_guard<std::mutex> lk(c->renderMutex);
        c->completedSerial = c->submittedSerial;
    }
    try {
        if (!createPipelines(c) || !createResources(c)) throw std::runtime_error("setup");
    } catch (const std::exception& e) {
        FG_LOGE("activation failed: %s", e.what());
        c->vk_.DeviceWaitIdle(c->device);
        destroyResources(c);
        destroyPipelines(c);
        return false;
    }

    std::memset(slotSerial, 0, sizeof(slotSerial));
    lastSerial = contentSerial.load();
    haveArrival = false;
    intervalMs = 0.0;
    intervalSamples = 0;
    kApplied = -1;
    kVotes = 0;
    gpuMsEma = 0.0;
    overloaded = false;
    newFrameCount = 0;
    statsStart = Clock::now();
    srcCount = outCount = 0;
    latencyEma = 0.0;
    active = true;
    FG_LOGI("frame generation active");
    return true;
}

void FrameGenState::deactivate(VulkanRendererContext* c) {
    if (!active && !scenePass) return;
    c->vk_.DeviceWaitIdle(c->device);
    {
        std::lock_guard<std::mutex> lk(c->renderMutex);
        c->completedSerial = std::max(c->completedSerial, c->submittedSerial);
    }
    destroyResources(c);
    destroyPipelines(c);
    active = false;
    c->needsRender.store(true);
    c->dirtyCV.notify_one();
    publishStats(true, failed ? 2 : 0);
    FG_LOGI("frame generation stopped");
}

// ---------------------------------------------------------------------------
// Recording helpers
// ---------------------------------------------------------------------------

void FrameGenState::memBarrier(VulkanRendererContext* c, VkCommandBuffer cb,
                               VkPipelineStageFlags src, VkPipelineStageFlags dst,
                               VkAccessFlags srcA, VkAccessFlags dstA) {
    VkMemoryBarrier mb{};
    mb.sType = VK_STRUCTURE_TYPE_MEMORY_BARRIER;
    mb.srcAccessMask = srcA;
    mb.dstAccessMask = dstA;
    c->vk_.CmdPipelineBarrier(cb, src, dst, 0, 1, &mb, 0, nullptr, 0, nullptr);
}

void FrameGenState::dispatch(VulkanRendererContext* c, VkCommandBuffer cb, VkPipeline pipe,
                             VkDescriptorSet ds, const void* pc, uint32_t pcSize,
                             uint32_t w, uint32_t h) {
    auto& vk = c->vk_;
    vk.CmdBindPipeline(cb, VK_PIPELINE_BIND_POINT_COMPUTE, pipe);
    vk.CmdBindDescriptorSets(cb, VK_PIPELINE_BIND_POINT_COMPUTE, compPipeLayout, 0, 1, &ds, 0, nullptr);
    vk.CmdPushConstants(cb, compPipeLayout, VK_SHADER_STAGE_COMPUTE_BIT, 0, pcSize, pc);
    fvk.CmdDispatch(cb, (w + 7) / 8, (h + 7) / 8, 1);
}

void FrameGenState::buildPyramid(VulkanRendererContext* c, VkCommandBuffer cb, int slot) {
    const VkPipelineStageFlags cs = VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
    DownPC d0{(float)W / (float)lw[0]};
    dispatch(c, cb, pipeDown, dsDown0[slot], &d0, sizeof(d0), lw[0], lh[0]);
    memBarrier(c, cb, cs, cs, VK_ACCESS_SHADER_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT);
    for (int l = 1; l < levels; ++l) {
        DownPC d{(float)lw[l - 1] / (float)lw[l]};
        dispatch(c, cb, pipeDown, dsDownN[slot][l], &d, sizeof(d), lw[l], lh[l]);
        memBarrier(c, cb, cs, cs, VK_ACCESS_SHADER_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT);
    }
}

void FrameGenState::recordCompute(VulkanRendererContext* c, VkCommandBuffer cb, int slot, int prev,
                                  int cur, int k, bool needPrevPyr) {
    auto& vk = c->vk_;
    VkCommandBufferBeginInfo bi{};
    bi.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
    bi.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    if (vk.BeginCommandBuffer(cb, &bi) != VK_SUCCESS) throw std::runtime_error("begin fg cb");

    const VkPipelineStageFlags cs = VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
    memBarrier(c, cb, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, cs, VK_ACCESS_MEMORY_WRITE_BIT,
               VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT);

    if (tsValid) {
        fvk.CmdResetQueryPool(cb, queryPool, (uint32_t)slot * 2, 2);
        fvk.CmdWriteTimestamp(cb, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, queryPool, (uint32_t)slot * 2);
    }

    if (needPrevPyr) buildPyramid(c, cb, prev);
    buildPyramid(c, cb, cur);

    const int lat = latency.load();
    for (int l = levels - 1; l >= 0; --l) {
        FlowPC pc{};
        pc.size[0] = (int32_t)lw[l];
        pc.size[1] = (int32_t)lh[l];
        pc.hasPrior = l < levels - 1 ? 1 : 0;
        pc.radius = (l == levels - 1) ? 3 : 1;
        pc.patchMode = (l == 0 && lat != 2) ? 1 : 0;
        pc.subpel = (l == 0) ? 1 : 0;
        pc.lambda = (l == levels - 1) ? 0.01f : 0.02f;
        dispatch(c, cb, pipeFlow, dsFlow[prev][cur][l], &pc, sizeof(pc), lw[l], lh[l]);
        memBarrier(c, cb, cs, cs, VK_ACCESS_SHADER_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT);
    }

    FilterPC fpc{{(int32_t)lw[0], (int32_t)lh[0]}, lat == 0 ? 0 : 1};
    dispatch(c, cb, pipeFilter, dsFilter, &fpc, sizeof(fpc), lw[0], lh[0]);
    memBarrier(c, cb, cs, cs, VK_ACCESS_SHADER_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT);

    for (int j = 0; j < k; ++j) {
        InterpPC ipc{};
        ipc.outSize[0] = (float)W;
        ipc.outSize[1] = (float)H;
        ipc.flowSize[0] = (float)lw[0];
        ipc.flowSize[1] = (float)lh[0];
        ipc.t = (float)(j + 1) / (float)(k + 1);
        ipc.occLo = 0.06f;
        ipc.occHi = 0.22f;
        ipc.diffLo = 0.10f;
        dispatch(c, cb, pipeInterp, dsInterp[prev][cur][j], &ipc, sizeof(ipc), W, H);
    }

    memBarrier(c, cb, cs, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT,
               VK_ACCESS_SHADER_READ_BIT);
    if (tsValid)
        fvk.CmdWriteTimestamp(cb, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, queryPool,
                              (uint32_t)slot * 2 + 1);
    if (vk.EndCommandBuffer(cb) != VK_SUCCESS) throw std::runtime_error("end fg cb");
}

void FrameGenState::waitFence(VulkanRendererContext* c, VkFence fence) {
    auto& vk = c->vk_;
    if (vk.GetFenceStatus(c->device, fence) == VK_NOT_READY)
        vk.WaitForFences(c->device, 1, &fence, VK_TRUE, UINT64_MAX);
}

void FrameGenState::collectGpuTime(VulkanRendererContext* c, int slot) {
    if (!tsValid || !fgUsed[slot]) return;
    uint64_t t[2] = {0, 0};
    VkResult r = fvk.GetQueryPoolResults(c->device, queryPool, (uint32_t)slot * 2, 2, sizeof(t), t,
                                         sizeof(uint64_t), VK_QUERY_RESULT_64_BIT);
    fgUsed[slot] = false;
    if (r != VK_SUCCESS || t[1] < t[0]) return;
    double ms = (double)(t[1] - t[0]) * (double)tsPeriodNs * 1e-6;
    if (ms > 200.0) return;
    gpuMsEma = gpuMsEma > 0.0 ? gpuMsEma * 0.8 + ms * 0.2 : ms;
}

void FrameGenState::retireTextures(VulkanRendererContext* c, int slot) {
    c->completedSerial = std::max(c->completedSerial, slotSerial[slot]);
    if (!c->retirePending.load(std::memory_order_acquire)) return;
    std::lock_guard<std::mutex> lk(c->renderMutex);
    if (!c->deleteQueue.empty()) {
        size_t keep = 0;
        for (auto& retired : c->deleteQueue) {
            if (retired.serial <= c->completedSerial) c->destroyTexNow(retired);
            else c->deleteQueue[keep++] = std::move(retired);
        }
        c->deleteQueue.resize(keep);
    }
    c->retirePending.store(!c->deleteQueue.empty(), std::memory_order_release);
}

// Mirrors the draw-list snapshot taken by VulkanRendererContext::renderFrame.
void FrameGenState::prepare(VulkanRendererContext* c, FrameBuild& fb) {
    std::lock_guard<std::mutex> lk(c->renderMutex);
    auto& vk = c->vk_;

    c->pendingFrameSerial = ++c->submittedSerial;

    fb.ox = c->sceneOffsetX; fb.oy = c->sceneOffsetY;
    fb.sx = c->sceneScaleX;  fb.sy = c->sceneScaleY;
    fb.cw = (float)c->containerWidth; fb.ch = (float)c->containerHeight;
    fb.ptrX = (short)c->pointerX.load(); fb.ptrY = (short)c->pointerY.load();
    fb.curHotX = c->cursorHotX; fb.curHotY = c->cursorHotY;
    fb.curVis = c->cursorVisible.load();
    fb.scissor = {{0, 0}, c->swapchainExt};
    if (c->hasCustomScissor) fb.scissor = c->rotateRectLogicalToIdentity(c->customScissor);

    if (c->treeDirty) { c->rebuildRenderListFromTree(); c->treeDirty = false; }

    c->frameDraws.clear();
    for (auto& re : c->renderList) {
        auto it = c->texMap.find(re.id);
        if (it == c->texMap.end()) continue;
        VulkanRendererContext::WinTex& wt = it->second;
        if (wt.ds == VK_NULL_HANDLE) continue;
        VulkanRendererContext::DrawEntry de{wt.img, wt.ds, VK_NULL_HANDLE, re.x, re.y, wt.w, wt.h};
        de.isAHB = wt.isAHB;
        if (wt.isAHB) {
            auto cit = c->ahbImportCache.find(wt.ahb);
            if (cit != c->ahbImportCache.end() && cit->second.img == wt.img &&
                cit->second.needsTransition &&
                std::none_of(fb.pendingAHB.begin(), fb.pendingAHB.end(),
                             [&](const FrameBuild::PendingAHB& p) { return p.image == wt.img; })) {
                de.needsTransition = true;
                fb.pendingAHB.push_back({wt.ahb, wt.img});
            }
        } else if (wt.needsTransition &&
                   std::none_of(fb.pendingTex.begin(), fb.pendingTex.end(),
                                [&](const FrameBuild::PendingTex& p) { return p.image == wt.img; })) {
            de.needsTransition = true;
            fb.pendingTex.push_back({re.id, wt.img});
        }
        if (wt.dirty && !wt.isAHB && wt.stg != VK_NULL_HANDLE) { de.upload = wt.stg; wt.dirty = false; }
        else if (wt.isAHB) { wt.dirty = false; }
        c->frameDraws.push_back(de);
    }

    if (c->isCursorImageDirty.load() && !c->cursorPixels.empty()) {
        if (c->cursorImg == VK_NULL_HANDLE || c->cursorTexW != c->cursorPendingW ||
            c->cursorTexH != c->cursorPendingH) {
            if (c->cursorImg != VK_NULL_HANDLE)
                for (auto& fence : c->inFlightFences)
                    if (vk.WaitForFences(c->device, 1, &fence, VK_TRUE, UINT64_MAX) != VK_SUCCESS)
                        throw std::runtime_error("cursor resize fence wait");
            c->ensureCursorTex(c->cursorPendingW, c->cursorPendingH);
        }
        VkDeviceSize csz = (VkDeviceSize)c->cursorTexW * c->cursorTexH * 4;
        c->ensureCursorStaging(csz, c->currentFrame);
        memcpy(c->cursorStgP[c->currentFrame], c->cursorPixels.data(), (size_t)csz);
        c->isCursorImageDirty.store(false);
        fb.hasCurUpload = true;
        fb.curUpload = c->cursorStg[c->currentFrame];
    }
    fb.curW = c->cursorTexW;
    fb.curH = c->cursorTexH;
}

bool FrameGenState::presentCompose(VulkanRendererContext* c, VkDescriptorSet ds,
                                   const FrameBuild& fb, bool withCursorUpload) {
    auto& vk = c->vk_;
    auto fail = [&]() {
        c->fbResized.store(true);
        c->swapchainRetryPending.store(true);
        return false;
    };

    const uint32_t cf = c->currentFrame;
    if (c->swapchain == VK_NULL_HANDLE || cf >= c->cmdBufs.size() ||
        c->cmdBufs[cf] == VK_NULL_HANDLE)
        return fail();

    VkResult fs = vk.GetFenceStatus(c->device, c->inFlightFences[cf]);
    if (fs == VK_NOT_READY) {
        if (vk.WaitForFences(c->device, 1, &c->inFlightFences[cf], VK_TRUE, UINT64_MAX) != VK_SUCCESS)
            return fail();
    } else if (fs != VK_SUCCESS) {
        return fail();
    }

    uint32_t imgIdx = 0;
    VkResult res = vk.AcquireNextImageKHR(c->device, c->swapchain, UINT64_MAX,
                                          c->imgAvailSems[cf], VK_NULL_HANDLE, &imgIdx);
    if (res == VK_ERROR_OUT_OF_DATE_KHR || res == VK_ERROR_SURFACE_LOST_KHR) {
        c->fbResized.store(true);
        return false;
    }
    if (res != VK_SUCCESS && res != VK_SUBOPTIMAL_KHR) return false;
    if (imgIdx >= c->swapchainFBs.size() || imgIdx >= c->swapchainImages.size()) return fail();

    if (c->imgInFlight.size() != c->swapchainImages.size())
        c->imgInFlight.assign(c->swapchainImages.size(), VK_NULL_HANDLE);
    if (c->imgInFlight[imgIdx] != VK_NULL_HANDLE && c->imgInFlight[imgIdx] != c->inFlightFences[cf] &&
        vk.GetFenceStatus(c->device, c->imgInFlight[imgIdx]) == VK_NOT_READY)
        vk.WaitForFences(c->device, 1, &c->imgInFlight[imgIdx], VK_TRUE, UINT64_MAX);
    c->imgInFlight[imgIdx] = c->inFlightFences[cf];

    vk.ResetCommandBuffer(c->cmdBufs[cf], 0);

    composeDraws.resize(1);
    VulkanRendererContext::DrawEntry& de = composeDraws[0];
    de = {};
    de.ds = ds;
    de.w = (int)W;
    de.h = (int)H;

    FrameGenPass pass;
    pass.compose = true;
    try {
        c->recordCmdBuf(c->cmdBufs[cf], imgIdx, composeDraws, c->frameAhbTransitions,
                        c->framePreUpload, c->framePostUpload,
                        fb.curUpload, withCursorUpload && fb.hasCurUpload,
                        fb.ox, fb.oy, fb.sx, fb.sy, fb.cw, fb.ch,
                        fb.ptrX, fb.ptrY, fb.curHotX, fb.curHotY, fb.curW, fb.curH, fb.curVis,
                        VkRect2D{{0, 0}, c->swapchainExt}, &pass);
    } catch (const std::exception& e) {
        FG_LOGE("compose record failed: %s", e.what());
        return fail();
    }

    VkSemaphore wSem[] = {c->imgAvailSems[cf]};
    VkSemaphore sSem[] = {c->renderDoneSems[imgIdx]};
    VkPipelineStageFlags wStage[] = {VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT};
    VkSubmitInfo si{};
    si.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
    si.waitSemaphoreCount = 1;
    si.pWaitSemaphores = wSem;
    si.pWaitDstStageMask = wStage;
    si.commandBufferCount = 1;
    si.pCommandBuffers = &c->cmdBufs[cf];
    si.signalSemaphoreCount = 1;
    si.pSignalSemaphores = sSem;

    vk.ResetFences(c->device, 1, &c->inFlightFences[cf]);
    if (vk.QueueSubmit(c->graphicsQueue, 1, &si, c->inFlightFences[cf]) != VK_SUCCESS) {
        vk.DestroyFence(c->device, c->inFlightFences[cf], nullptr);
        VkFenceCreateInfo fi{};
        fi.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO;
        fi.flags = VK_FENCE_CREATE_SIGNALED_BIT;
        vk.CreateFence(c->device, &fi, nullptr, &c->inFlightFences[cf]);
        return fail();
    }

    VkSwapchainKHR scs[] = {c->swapchain};
    VkPresentInfoKHR pi{};
    pi.sType = VK_STRUCTURE_TYPE_PRESENT_INFO_KHR;
    pi.waitSemaphoreCount = 1;
    pi.pWaitSemaphores = sSem;
    pi.swapchainCount = 1;
    pi.pSwapchains = scs;
    pi.pImageIndices = &imgIdx;
    res = vk.QueuePresentKHR(c->graphicsQueue, &pi);
    if (res == VK_ERROR_OUT_OF_DATE_KHR || res == VK_ERROR_SURFACE_LOST_KHR ||
        res == VK_SUBOPTIMAL_KHR)
        c->fbResized.store(true);

    c->currentFrame = (cf + 1) % MAX_FRAMES_IN_FLIGHT;
    ++outCount;
    return true;
}

// ---------------------------------------------------------------------------
// Pacing policy
// ---------------------------------------------------------------------------

int FrameGenState::decideK(double intervalNow) {
    const double src = 1000.0 / std::max(1.0, intervalNow);
    const double hz = std::max(24.0f, targetHz.load());
    const int m = mode.load();

    int want;
    if (m >= 3) {
        want = std::clamp((int)std::floor(hz / src + 0.25) - 1, 0, kMaxGen);
    } else {
        want = std::clamp(m + 1, 1, kMaxGen);
        // The display cannot show more frames than its refresh rate; presenting
        // them anyway would only build up a queue and add latency.
        while (want > 0 && src * (want + 1) > hz * 1.08) --want;
    }

    // Switching the multiplier is visible as a hitch, so require a stable vote.
    if (kApplied < 0) {
        kApplied = want;
    } else if (want != kApplied) {
        if (++kVotes >= 8) { kApplied = want; kVotes = 0; }
    } else {
        kVotes = 0;
    }

    int k = kApplied;
    if (k > 0) {
        if (overloaded) {
            if (gpuMsEma < 0.45 * intervalNow) overloaded = false;
        } else if (gpuMsEma > 0.6 * intervalNow) {
            overloaded = true;
        }
        // While paused, run one frame in a while to learn whether the GPU recovered.
        if (overloaded && (newFrameCount % 24) != 0) k = 0;
    }
    return k;
}

void FrameGenState::publishStats(bool force, int state) {
    auto now = Clock::now();
    double dt = msBetween(statsStart, now);
    if (!force && dt < 500.0) return;
    std::lock_guard<std::mutex> lk(statsMutex);
    if (dt > 1.0) {
        stats.srcFps = (float)(srcCount * 1000.0 / dt);
        stats.outFps = (float)(outCount * 1000.0 / dt);
    }
    stats.gpuMs = (float)gpuMsEma;
    stats.addedLatencyMs = (float)latencyEma;
    stats.generated = lastK;
    stats.state = state;
    statsStart = now;
    srcCount = outCount = 0;
}

// ---------------------------------------------------------------------------
// Main frame path
// ---------------------------------------------------------------------------

bool FrameGenState::renderFrame(VulkanRendererContext* c) {
    auto& vk = c->vk_;

    if (W != c->swapchainExt.width || H != c->swapchainExt.height ||
        appliedQuality != quality.load()) {
        vk.DeviceWaitIdle(c->device);
        {
            std::lock_guard<std::mutex> lk(c->renderMutex);
            c->completedSerial = std::max(c->completedSerial, c->submittedSerial);
        }
        destroyResources(c);
        if (!createResources(c)) {
            FG_LOGE("resource rebuild failed");
            destroyResources(c);
            return false;
        }
        std::memset(slotSerial, 0, sizeof(slotSerial));
        haveArrival = false;
        intervalSamples = 0;
    }

    const auto arrival = Clock::now();
    const int slot = pickSlot();

    waitFence(c, sceneFence[slot]);
    waitFence(c, fgFence[slot]);
    collectGpuTime(c, slot);
    retireTextures(c, slot);
    // Cursor staging is indexed by currentFrame, so that slot must be idle too.
    waitFence(c, c->inFlightFences[c->currentFrame]);

    FrameBuild fb;
    prepare(c, fb);

    // Scene -> offscreen image (cursor excluded: it is added at present time).
    FrameGenPass scenePassInfo;
    scenePassInfo.renderPass = scenePass;
    scenePassInfo.framebuffer = sceneFb[slot];
    vk.ResetCommandBuffer(sceneCb[slot], 0);
    c->recordCmdBuf(sceneCb[slot], 0, c->frameDraws, c->frameAhbTransitions, c->framePreUpload,
                    c->framePostUpload, VK_NULL_HANDLE, false,
                    fb.ox, fb.oy, fb.sx, fb.sy, fb.cw, fb.ch,
                    fb.ptrX, fb.ptrY, fb.curHotX, fb.curHotY, fb.curW, fb.curH, false,
                    fb.scissor, &scenePassInfo);

    VkSubmitInfo bsi{};
    bsi.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
    bsi.commandBufferCount = 1;
    bsi.pCommandBuffers = &barrierCb;
    VkSubmitInfo ssi{};
    ssi.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
    ssi.commandBufferCount = 1;
    ssi.pCommandBuffers = &sceneCb[slot];
    vk.ResetFences(c->device, 1, &sceneFence[slot]);
    if (vk.QueueSubmit(c->graphicsQueue, 1, &bsi, VK_NULL_HANDLE) != VK_SUCCESS ||
        vk.QueueSubmit(c->graphicsQueue, 1, &ssi, sceneFence[slot]) != VK_SUCCESS) {
        {
            std::lock_guard<std::mutex> lk(c->renderMutex);
            c->pendingFrameSerial = 0;
            if (fb.hasCurUpload) c->isCursorImageDirty.store(true);
        }
        vk.DestroyFence(c->device, sceneFence[slot], nullptr);
        VkFenceCreateInfo fi{};
        fi.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO;
        fi.flags = VK_FENCE_CREATE_SIGNALED_BIT;
        vk.CreateFence(c->device, &fi, nullptr, &sceneFence[slot]);
        c->fbResized.store(true);
        c->swapchainRetryPending.store(true);
        return true;
    }
    {
        std::lock_guard<std::mutex> lk(c->renderMutex);
        slotSerial[slot] = c->pendingFrameSerial;
        c->pendingFrameSerial = 0;
        for (const auto& p : fb.pendingAHB) {
            auto it = c->ahbImportCache.find(p.ahb);
            if (it != c->ahbImportCache.end() && it->second.img == p.image)
                it->second.needsTransition = false;
        }
        for (const auto& p : fb.pendingTex) {
            auto it = c->texMap.find(p.id);
            if (it != c->texMap.end() && it->second.img == p.image)
                it->second.needsTransition = false;
        }
    }

    // Is this a new game frame or just a redraw (cursor, window changes)?
    const uint64_t serial = contentSerial.load();
    const bool newContent = serial != lastSerial;
    lastSerial = serial;

    bool gap = false;
    if (newContent) {
        if (haveArrival) {
            double iv = msBetween(lastArrival, arrival);
            if (iv > 250.0) {
                gap = true;
                intervalMs = 0.0;
                intervalSamples = 0;
                kApplied = -1;
            } else {
                intervalMs = intervalMs > 0.0 ? intervalMs * 0.85 + iv * 0.15 : iv;
                ++intervalSamples;
            }
        }
        lastArrival = arrival;
        haveArrival = true;
        ++srcCount;
        ++newFrameCount;
    }

    int k = 0;
    if (newContent && !gap && curSlot >= 0 && intervalSamples >= 3 && intervalMs > 0.0)
        k = decideK(intervalMs);
    const bool doGen = k > 0;
    if (newContent) lastK = k;

    if (doGen) {
        const int prev = curSlot;
        recordCompute(c, fgCb[slot], slot, prev, slot, k, !pyrValid[prev]);
        VkSubmitInfo fsi{};
        fsi.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
        fsi.commandBufferCount = 1;
        fsi.pCommandBuffers = &fgCb[slot];
        vk.ResetFences(c->device, 1, &fgFence[slot]);
        if (vk.QueueSubmit(c->graphicsQueue, 1, &fsi, fgFence[slot]) != VK_SUCCESS) {
            vk.DestroyFence(c->device, fgFence[slot], nullptr);
            VkFenceCreateInfo fi{};
            fi.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO;
            fi.flags = VK_FENCE_CREATE_SIGNALED_BIT;
            vk.CreateFence(c->device, &fi, nullptr, &fgFence[slot]);
            throw std::runtime_error("fg submit");
        }
        fgUsed[slot] = tsValid;
        pyrValid[prev] = true;
        pyrValid[slot] = true;
    }

    bool cursorUpload = true;
    auto present = [&](VkDescriptorSet ds) {
        bool ok = presentCompose(c, ds, fb, cursorUpload);
        if (ok) cursorUpload = false;
        return ok;
    };

    const auto t0 = Clock::now();
    if (!doGen) {
        present(composeScene[slot]);
        if (newContent) latencyEma = latencyEma > 0.0 ? latencyEma * 0.9 : 0.0;
    } else {
        static const double kPace[3] = {0.5, 0.75, 1.0};
        const double step = kPace[std::clamp(latency.load(), 0, 2)] * intervalMs / (k + 1);
        for (int j = 0; j < k; ++j) {
            const auto target = t0 + std::chrono::duration_cast<Clock::duration>(
                std::chrono::duration<double, std::milli>(j * step));
            sleepUntil(target);
            // Running late means the queue is backing up: drop generated frames
            // rather than stretching latency.
            if (msBetween(target, Clock::now()) > std::max(step, 8.0)) continue;
            present(composeGen[j]);
        }
        const auto realTarget = t0 + std::chrono::duration_cast<Clock::duration>(
            std::chrono::duration<double, std::milli>(k * step));
        sleepUntil(realTarget);
        present(composeScene[slot]);
        double added = msBetween(arrival, Clock::now());
        latencyEma = latencyEma > 0.0 ? latencyEma * 0.85 + added * 0.15 : added;
    }

    if (newContent || curSlot < 0) {
        prevSlot = curSlot;
        curSlot = slot;
        if (!doGen) pyrValid[slot] = false;
    } else {
        curSlot = slot;
        pyrValid[slot] = false;
    }

    publishStats(false, overloaded ? 3 : 1);
    return true;
}

// ---------------------------------------------------------------------------
// Hooks
// ---------------------------------------------------------------------------

static FrameGenState* stateOf(VulkanRendererContext* c) { return c->frameGen.load(); }

static FrameGenState* ensureState(VulkanRendererContext* c) {
    FrameGenState* st = c->frameGen.load();
    if (st) return st;
    auto* fresh = new FrameGenState();
    FrameGenState* expected = nullptr;
    if (c->frameGen.compare_exchange_strong(expected, fresh)) return fresh;
    delete fresh;
    return expected;
}

bool VulkanRendererFrameGenRender(VulkanRendererContext* c) {
    FrameGenState* st = stateOf(c);
    if (!st) return false;

    if (!st->enabled.load()) {
        if (st->active) st->deactivate(c);
        return false;
    }
    if (st->failed) return false;

    if (!st->active && !st->activate(c)) {
        st->failed = true;
        st->publishStats(true, 2);
        return false;
    }

    try {
        if (st->renderFrame(c)) return true;
    } catch (const std::exception& e) {
        FG_LOGE("frame failed, falling back to the normal path: %s", e.what());
        std::lock_guard<std::mutex> lk(c->renderMutex);
        c->pendingFrameSerial = 0;
    }
    st->failed = true;
    st->deactivate(c);
    st->publishStats(true, 2);
    return false;
}

void VulkanRendererFrameGenNoteContent(VulkanRendererContext* c, int w, int h) {
    FrameGenState* st = stateOf(c);
    if (!st || !st->enabled.load(std::memory_order_relaxed)) return;
    const float area = (float)w * (float)h;
    if (area >= kContentAreaShare * (float)c->containerWidth * (float)c->containerHeight)
        st->contentSerial.fetch_add(1, std::memory_order_relaxed);
}

void VulkanRendererFrameGenConfigure(VulkanRendererContext* c, bool enabled, int mode, int quality,
                                     int latency, float targetHz) {
    if (!c) return;
    FrameGenState* st = ensureState(c);
    st->mode.store(std::clamp(mode, 0, 3));
    st->quality.store(std::clamp(quality, 0, 2));
    st->latency.store(std::clamp(latency, 0, 2));
    st->targetHz.store(targetHz > 1.f ? targetHz : 60.f);
    if (enabled && !st->enabled.load()) st->failed = false;
    st->enabled.store(enabled);
    c->needsRender.store(true);
    c->dirtyCV.notify_one();
}

FrameGenStats VulkanRendererFrameGenGetStats(VulkanRendererContext* c) {
    FrameGenStats out;
    FrameGenState* st = c ? stateOf(c) : nullptr;
    if (!st) return out;
    std::lock_guard<std::mutex> lk(st->statsMutex);
    out = st->stats;
    if (!st->enabled.load()) out.state = 0;
    return out;
}

void VulkanRendererFrameGenDestroy(VulkanRendererContext* c) {
    FrameGenState* st = c->frameGen.exchange(nullptr);
    if (!st) return;
    st->enabled.store(false);
    if (st->active || st->scenePass) st->deactivate(c);
    delete st;
}
