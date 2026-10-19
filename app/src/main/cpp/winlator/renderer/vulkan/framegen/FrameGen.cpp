#include "FrameGen.h"
#include "VulkanRendererContext.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>
#include <stdexcept>
#include <thread>

#include "fg_down_comp.h"
#include "fg_me_comp.h"
#include "fg_select_comp.h"
#include "fg_interp_comp.h"
#include "fg_scd_comp.h"
#include "fg_copy_comp.h"

#define FG_TAG "Winlator_FrameGen"
#define FG_LOGI(...) __android_log_print(ANDROID_LOG_INFO, FG_TAG, __VA_ARGS__)
#define FG_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, FG_TAG, __VA_ARGS__)

namespace {

using Clock = std::chrono::steady_clock;

// prev / cur plus two spares, so a real frame still queued for display is not
// overwritten by the next capture when Performance holds content for long.
constexpr int      kRing        = 4;
constexpr int      kMaxLevels   = 6;
// A 30 fps source on a 120 Hz display needs three; one more absorbs a late frame.
constexpr int      kMaxGen      = 4;
// Frames of the next pair are written while the previous pair still has presents queued.
constexpr int      kGenImages   = 10;
constexpr uint32_t kMinLevelDim = 24;  // coarsest pyramid level is at least this large
constexpr uint32_t kBlock       = 8;   // motion block size in pixels of each level
constexpr uint32_t kStamps      = 5;   // start, pyramid, motion, select, end
// A buffer must be queued this long before a vsync to be shown on it.
constexpr double   kLatchMs     = 2.0;
// Performance: CPU time from planning a frame to having its work submitted.
constexpr double   kQueueMs     = 1.0;
// A real frame this close (share of the source interval) to its exact time is
// shown instead of an interpolated one: sharper, at a small timing error.
constexpr double   kSnap        = 0.2;
constexpr double   kMaxHoldMs   = 100.0;
// Performance content clock: share of the phase error corrected per frame, and
// of it fed into the interval. Low values keep paired arrivals from bending motion.
constexpr double   kClockPhase  = 0.2;
constexpr double   kClockRate   = 0.02;
// The delay covers this share of the frames of the last kLateWindowMs. A frame
// later than kHitchIntervals clock intervals is a hitch of the game itself:
// covering it would add its whole length as latency to every frame.
constexpr int      kLateSamples = 64;
constexpr double   kLateWindowMs = 2000.0;
constexpr double   kLateShare   = 0.9;
constexpr double   kHitchIntervals = 2.0;

// Minimum share of the screen a window must cover to count as "the game".
constexpr float kContentAreaShare = 0.10f;

std::atomic<int64_t> gVsyncNs{0};

struct DownPC   { float ratio; int32_t fromColor; };
struct MePC     { int32_t size[2]; int32_t mode, flags; float coarseScale[2]; float tempScale, lambda; };
struct SelPC    { int32_t size[2]; float lambda, zeroBias, coherentTh; float pad[3]; };
struct InterpPC { float outSize[2]; float fieldSize[2]; float t, confLo, confHi, staticTh; };
struct ScdPC    { int32_t size[2]; float cutTh, cutRatio; float pad[4]; };
struct CopyPC   { int32_t unused[2]; };
constexpr uint32_t kPushSize = 32;
static_assert(sizeof(MePC) == kPushSize && sizeof(SelPC) == kPushSize &&
              sizeof(InterpPC) == kPushSize && sizeof(ScdPC) == kPushSize, "push constant size");

enum MeFlags : int32_t { kMeCoarse = 1, kMeTemporal = 2, kMeHalfPel = 4, kMeWide = 8 };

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
    std::atomic<int>      mode{0};      // 0 power saver, 1 performance
    std::atomic<int>      quality{1};   // motion estimation detail: 0 low, 1 medium, 2 high
    std::atomic<float>    targetHz{60.f};  // display refresh rate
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
        PFN_vkCmdClearColorImage     CmdClearColorImage     = nullptr;
    } fvk;
    float tsPeriodNs = 0.f;
    bool  tsValid = false;

    // Geometry
    uint32_t W = 0, H = 0;
    int      levels = 0;
    uint32_t lw[kMaxLevels] = {}, lh[kMaxLevels] = {};
    uint32_t bw[kMaxLevels] = {}, bh[kMaxLevels] = {};  // block field size per level
    int      appliedQuality = -1;

    // FIFO keeps every presented frame on screen for whole refreshes, in order.
    // MAILBOX may replace a generated frame with the next real one.
    bool             forcedFifo = false;
    VkPresentModeKHR userPresentMode = VK_PRESENT_MODE_FIFO_KHR;

    // GPU objects
    VkRenderPass          scenePass = VK_NULL_HANDLE;
    VkDescriptorSetLayout compLayout = VK_NULL_HANDLE;
    VkPipelineLayout      compPipeLayout = VK_NULL_HANDLE;
    VkDescriptorPool      pool = VK_NULL_HANDLE;
    VkSampler             linearSampler = VK_NULL_HANDLE;
    VkSampler             nearestSampler = VK_NULL_HANDLE;
    VkPipeline            pipeDown = VK_NULL_HANDLE, pipeMe = VK_NULL_HANDLE,
                          pipeSelect = VK_NULL_HANDLE, pipeInterp = VK_NULL_HANDLE,
                          pipeScd = VK_NULL_HANDLE, pipeCopy = VK_NULL_HANDLE;
    VkQueryPool           queryPool = VK_NULL_HANDLE;
    VkSemaphore           sceneDone = VK_NULL_HANDLE;
    VkSemaphore           computeDone = VK_NULL_HANDLE;

    FgImage      scene[kRing];
    VkFramebuffer sceneFb[kRing] = {};
    FgImage      pyr[kRing][kMaxLevels];  // luma pyramid
    FgImage      fieldA[kMaxLevels];      // block vectors after the search
    FgImage      fieldB[kMaxLevels];      // block vectors after propagation
    FgImage      fieldPrev;               // finest field of the previous pair
    FgImage      vecField;                // per-pixel vectors, finest level
    FgImage      scd;
    FgImage      scdPrev;
    FgImage      dummy;
    FgImage      gen[kGenImages];
    int          genHead = 0;  // first image the next generated batch writes
    bool         haveFieldPrev = false;

    VkDescriptorSet dsDown0[kRing] = {};
    VkDescriptorSet dsDownN[kRing][kMaxLevels] = {};
    VkDescriptorSet dsSearch[kRing][kRing][kMaxLevels] = {};
    VkDescriptorSet dsProp[kRing][kRing][kMaxLevels] = {};   // A -> B
    VkDescriptorSet dsSelect[kRing][kRing] = {};
    VkDescriptorSet dsScd = VK_NULL_HANDLE;
    VkDescriptorSet dsKeepField = VK_NULL_HANDLE;
    VkDescriptorSet dsKeepScd = VK_NULL_HANDLE;
    VkDescriptorSet dsInterp[kRing][kRing][kGenImages] = {};
    VkDescriptorSet composeScene[kRing] = {};
    VkDescriptorSet composeGen[kGenImages] = {};

    VkCommandBuffer sceneCb[kRing] = {};
    VkCommandBuffer fgCb[kRing] = {};
    VkCommandBuffer barrierCb = VK_NULL_HANDLE;
    VkFence         sceneFence[kRing] = {};
    VkFence         fgFence[kRing] = {};
    bool            fgUsed[kRing] = {};
    uint64_t        slotSerial[kRing] = {};

    // Ring and timing
    int  prevSlot = -1, curSlot = -1;
    uint64_t slotUse[kRing] = {}, slotClock = 0;
    bool pyrValid[kRing] = {};
    uint64_t lastSerial = 0;
    bool haveArrival = false;
    Clock::time_point lastArrival;
    double intervalMs = 0.0, intervalDev = 0.0;
    // Performance: games often deliver frames in uneven bursts while their
    // content advances evenly, so each frame gets a content time on a smoothed
    // clock instead of its arrival time. A frame's lateness is the gap between
    // its arrival and the content time of the frame before it, i.e. how far
    // behind the display has to run for it to be in time; lateMs is the
    // kLateShare quantile of recent ones.
    Clock::time_point contentTime{}, prevContentTime{};
    double clockIvMs = 0.0, lateMs = 0.0;
    bool   haveClock = false, hitchFrame = false;
    int    hitchRun = 0;
    double lateHist[kLateSamples] = {};
    Clock::time_point lateAt[kLateSamples] = {};
    int    lateCount = 0, lateHead = 0;
    int    intervalSamples = 0;
    int    kApplied = -1, kVotes = 0;
    // Performance: each vsync shows the content of holdMs before it. vsLast is
    // the vsync the last queued present lands on; outQueue holds the planned
    // presents not queued yet, in vsync order, and survives the next arrival.
    struct VsOut { Clock::time_point slot; VkDescriptorSet ds; int genImg; };
    std::vector<VsOut> outQueue, plan;
    Clock::time_point vsLast{};
    bool   haveVsLast = false, vsyncPlanned = false, haveHold = false;
    double holdMs = 0.0;
    uint32_t perfPlans = 0, perfGens = 0, perfReals = 0, perfDrops = 0, perfHoles = 0;
    uint32_t perfEvicts = 0, perfBlocks = 0, perfHitches = 0;
    double   perfIvMin = 1e9, perfIvMax = 0.0;
    double gpuMsEma = 0.0;
    double stageMs[kStamps - 1] = {};  // pyramid, motion + scene cut, select, interp + copies
    bool   overloaded = false;
    int    overloadVotes = 0;
    int    qualityCap = 2;        // lowered when the GPU cannot keep up
    int    userQuality = -1;      // last requested quality; a change lifts the cap
    int    effectiveQuality() const { return std::min(quality.load(), qualityCap); }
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
                      VkImageView cc, VkImageLayout lc, VkImageView out,
                      VkImageView extra = VK_NULL_HANDLE);
    void writeCompose(VulkanRendererContext* c, VkDescriptorSet ds, VkImageView view,
                      VkImageLayout layout);

    // ---- per frame ----
    bool renderFrame(VulkanRendererContext* c);
    void prepare(VulkanRendererContext* c, FrameBuild& fb);
    void retireTextures(VulkanRendererContext* c, int slot);
    bool presentCompose(VulkanRendererContext* c, VkDescriptorSet ds, const FrameBuild& fb,
                        bool withCursorUpload, VkSemaphore extraWait = VK_NULL_HANDLE);
    void recordCompute(VulkanRendererContext* c, VkCommandBuffer cb, int slot, int prev, int cur,
                       const float* phases, int k, int genBase, bool needPrevPyr);
    void buildPyramid(VulkanRendererContext* c, VkCommandBuffer cb, int slot);
    void dispatch(VulkanRendererContext* c, VkCommandBuffer cb, VkPipeline pipe, VkDescriptorSet ds,
                  const void* pc, uint32_t pcSize, uint32_t w, uint32_t h);
    void memBarrier(VulkanRendererContext* c, VkCommandBuffer cb, VkPipelineStageFlags src,
                    VkPipelineStageFlags dst, VkAccessFlags srcA, VkAccessFlags dstA);
    void waitFence(VulkanRendererContext* c, VkFence fence);
    void collectGpuTime(VulkanRendererContext* c, int slot);
    int  planPhases(double intervalNow, Clock::time_point arrival, float* phases);
    int  planVsync(float* phases);
    void updateContentClock(Clock::time_point arrival);
    double lateQuantile(Clock::time_point now) const;
    double vsyncPeriodMs() const { return 1000.0 / std::max(10.0f, targetHz.load()); }
    // Presents go out right after the latch of the vsync before their own: the
    // game keeps the GPU busy, and the compose pass queues behind its work.
    double presentLeadMs() const { return vsyncPeriodMs() + kLatchMs - 0.5; }
    void resetVsyncPlan() {
        outQueue.clear();
        haveVsLast = haveHold = false;
    }
    bool vsyncBase(Clock::time_point& base) const {
        const int64_t ns = gVsyncNs.load(std::memory_order_relaxed);
        if (ns <= 0) return false;
        base = Clock::time_point(std::chrono::duration_cast<Clock::duration>(std::chrono::nanoseconds(ns)));
        return msBetween(base, Clock::now()) < 500.0;
    }
    // First vsync a buffer ready at `ready` can be shown on.
    Clock::time_point slotFor(Clock::time_point base, Clock::time_point ready) const {
        const double p = vsyncPeriodMs();
        const double n = std::ceil((msBetween(base, ready) + kLatchMs) / p);
        return base + std::chrono::duration_cast<Clock::duration>(std::chrono::duration<double, std::milli>(n * p));
    }
    void noteQueued(Clock::time_point planned);
    // A spare no queued present still shows, else the least recently written one.
    int  pickSlot() const {
        int best = 0;
        bool bestQueued = true;
        for (int i = 0; i < kRing; ++i) {
            if (i == prevSlot || i == curSlot) continue;
            const bool queued = std::any_of(outQueue.begin(), outQueue.end(),
                                            [&](const VsOut& o) { return o.ds == composeScene[i]; });
            if (best == prevSlot || best == curSlot || (bestQueued && !queued) ||
                (queued == bestQueued && slotUse[i] < slotUse[best])) {
                best = i;
                bestQueued = queued;
            }
        }
        return best;
    }
    // Window textures alias the game's buffers, which it reuses soon after the
    // next present; pacing must not hold off sampling a newer frame. Returns false
    // once one has arrived.
    bool paceUntil(Clock::time_point t) {
        const auto limit = Clock::now() + std::chrono::milliseconds(60);
        for (;;) {
            if (contentSerial.load(std::memory_order_relaxed) != lastSerial) return false;
            const auto now = Clock::now();
            if (now >= t || now >= limit) return true;
            std::this_thread::sleep_until(std::min(t, now + std::chrono::milliseconds(1)));
        }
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
    FG_LOAD(CmdClearColorImage);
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

    VkDescriptorSetLayoutBinding b[5]{};
    for (int i = 0; i < 5; ++i) {
        b[i].binding = (uint32_t)i;
        b[i].descriptorCount = 1;
        b[i].stageFlags = VK_SHADER_STAGE_COMPUTE_BIT;
        b[i].descriptorType = (i == 3) ? VK_DESCRIPTOR_TYPE_STORAGE_IMAGE
                                       : VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
    }
    VkDescriptorSetLayoutCreateInfo lci{};
    lci.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO;
    lci.bindingCount = 5;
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
    pipeMe     = makeComputePipeline(c, fg_me_comp_code,     sizeof(fg_me_comp_code));
    pipeSelect = makeComputePipeline(c, fg_select_comp_code, sizeof(fg_select_comp_code));
    pipeInterp = makeComputePipeline(c, fg_interp_comp_code, sizeof(fg_interp_comp_code));
    pipeScd    = makeComputePipeline(c, fg_scd_comp_code,    sizeof(fg_scd_comp_code));
    pipeCopy   = makeComputePipeline(c, fg_copy_comp_code,   sizeof(fg_copy_comp_code));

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
        qi.queryCount = kRing * kStamps;
        if (fvk.CreateQueryPool(c->device, &qi, nullptr, &queryPool) != VK_SUCCESS)
            tsValid = false;
    }
    VkSemaphoreCreateInfo semInfo{};
    semInfo.sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO;
    if (vk.CreateSemaphore(c->device, &semInfo, nullptr, &sceneDone) != VK_SUCCESS ||
        vk.CreateSemaphore(c->device, &semInfo, nullptr, &computeDone) != VK_SUCCESS)
        return false;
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
                                 VkImageView cc, VkImageLayout lc, VkImageView out,
                                 VkImageView extra) {
    if (!extra) extra = dummy.view;
    VkDescriptorImageInfo infos[5]{};
    infos[0] = {linearSampler, a, la};
    infos[1] = {linearSampler, b, lb};
    infos[2] = {nearestSampler, cc, lc};
    infos[3] = {VK_NULL_HANDLE, out, VK_IMAGE_LAYOUT_GENERAL};
    infos[4] = {nearestSampler, extra, VK_IMAGE_LAYOUT_GENERAL};
    VkWriteDescriptorSet w[5]{};
    for (int i = 0; i < 5; ++i) {
        w[i].sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
        w[i].dstSet = ds;
        w[i].dstBinding = (uint32_t)i;
        w[i].descriptorCount = 1;
        w[i].descriptorType = (i == 3) ? VK_DESCRIPTOR_TYPE_STORAGE_IMAGE
                                       : VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
        w[i].pImageInfo = &infos[i];
    }
    c->vk_.UpdateDescriptorSets(c->device, 5, w, 0, nullptr);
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
    appliedQuality = effectiveQuality();

    // Finest estimation level, sized by its short side so a quality level costs the
    // same on any output; per-pixel vectors live at this resolution.
    static const float kShortSide[3] = {216.f, 270.f, 360.f};
    const float shortSide = (float)std::max(1u, std::min(W, H));
    const float scale = std::min(1.0f, kShortSide[std::clamp(appliedQuality, 0, 2)] / shortSide);
    lw[0] = std::max<uint32_t>(48, (uint32_t)std::lround((float)W * scale));
    lh[0] = std::max<uint32_t>(48, (uint32_t)std::lround((float)H * scale));
    levels = 1;
    while (levels < kMaxLevels && std::min(lw[levels - 1], lh[levels - 1]) >= 2 * kMinLevelDim) {
        lw[levels] = (lw[levels - 1] + 1) / 2;
        lh[levels] = (lh[levels - 1] + 1) / 2;
        ++levels;
    }
    for (int l = 0; l < levels; ++l) {
        bw[l] = (lw[l] + kBlock - 1) / kBlock;
        bh[l] = (lh[l] + kBlock - 1) / kBlock;
    }

    const VkImageUsageFlags sceneUse = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
    const VkImageUsageFlags computeUse = VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
    const VkImageUsageFlags histUse = computeUse | VK_IMAGE_USAGE_TRANSFER_DST_BIT;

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
    const VkFormat F16 = VK_FORMAT_R16G16B16A16_SFLOAT;
    for (int l = 0; l < levels; ++l) {
        if (!makeImage(c, fieldA[l], bw[l], bh[l], F16, computeUse)) return false;
        if (!makeImage(c, fieldB[l], bw[l], bh[l], F16, computeUse)) return false;
    }
    if (!makeImage(c, fieldPrev, bw[0], bh[0], F16, histUse)) return false;
    if (!makeImage(c, vecField, lw[0], lh[0], F16, computeUse)) return false;
    if (!makeImage(c, dummy, 1, 1, F16, computeUse)) return false;
    if (!makeImage(c, scd, 1, 1, VK_FORMAT_R16G16B16A16_SFLOAT, computeUse)) return false;
    if (!makeImage(c, scdPrev, 1, 1, VK_FORMAT_R16G16B16A16_SFLOAT, histUse)) return false;
    for (int j = 0; j < kGenImages; ++j)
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
    for (int l = 0; l < levels; ++l) { toGeneral(fieldA[l]); toGeneral(fieldB[l]); }
    toGeneral(fieldPrev);
    toGeneral(vecField);
    toGeneral(dummy);
    toGeneral(scd);
    toGeneral(scdPrev);
    for (int j = 0; j < kGenImages; ++j) toGeneral(gen[j]);
    vk.CmdPipelineBarrier(cb, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                          0, 0, nullptr, 0, nullptr, (uint32_t)bars.size(), bars.data());
    if (fvk.CmdClearColorImage) {
        FgImage* clr[] = {&fieldPrev, &scdPrev};
        VkImageMemoryBarrier tb[2]{};
        for (int i = 0; i < 2; ++i) {
            tb[i].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
            tb[i].oldLayout = tb[i].newLayout = VK_IMAGE_LAYOUT_GENERAL;
            tb[i].srcQueueFamilyIndex = tb[i].dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
            tb[i].image = clr[i]->image;
            tb[i].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
            tb[i].srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
            tb[i].dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
        }
        vk.CmdPipelineBarrier(cb, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                              VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 0, nullptr, 0, nullptr, 2, tb);
        VkClearColorValue z{};
        VkImageSubresourceRange range{VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
        for (int i = 0; i < 2; ++i)
            fvk.CmdClearColorImage(cb, clr[i]->image, VK_IMAGE_LAYOUT_GENERAL, &z, 1, &range);
        for (int i = 0; i < 2; ++i) {
            tb[i].srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
            tb[i].dstAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT;
        }
        vk.CmdPipelineBarrier(cb, VK_PIPELINE_STAGE_TRANSFER_BIT,
                              VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, 0, nullptr, 0, nullptr, 2, tb);
    }
    c->endOneTime(cb);

    // Per slot: pyramid + compose; per ordered pair: search/prop per level, select, interp per gen image.
    constexpr uint32_t kSets = kRing * (kMaxLevels + 1) +
                               kRing * (kRing - 1) * (2 * kMaxLevels + 1 + kGenImages) +
                               kGenImages + 16;
    VkDescriptorPoolSize sizes[2] = {
        {VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, kSets * 4},
        {VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, kSets * 2},
    };
    VkDescriptorPoolCreateInfo pci{};
    pci.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO;
    pci.maxSets = kSets;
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
                VkImageView coarse = (l < levels - 1) ? fieldB[l + 1].view : dv;
                dsSearch[p][q][l] = allocSet(c, compLayout);
                writeCompute(c, dsSearch[p][q][l], pyr[p][l].view, GEN, pyr[q][l].view, GEN,
                             coarse, GEN, fieldA[l].view, fieldPrev.view);
                dsProp[p][q][l] = allocSet(c, compLayout);
                writeCompute(c, dsProp[p][q][l], pyr[p][l].view, GEN, pyr[q][l].view, GEN,
                             fieldA[l].view, GEN, fieldB[l].view);
            }
            dsSelect[p][q] = allocSet(c, compLayout);
            writeCompute(c, dsSelect[p][q], pyr[p][0].view, GEN, pyr[q][0].view, GEN,
                         fieldB[0].view, GEN, vecField.view);
            for (int j = 0; j < kGenImages; ++j) {
                dsInterp[p][q][j] = allocSet(c, compLayout);
                writeCompute(c, dsInterp[p][q][j], scene[p].view, RO, scene[q].view, RO,
                             vecField.view, GEN, gen[j].view, scd.view);
            }
        }
    }
    dsScd = allocSet(c, compLayout);
    writeCompute(c, dsScd, fieldB[0].view, GEN, dv, GEN, scdPrev.view, GEN, scd.view);
    dsKeepField = allocSet(c, compLayout);
    writeCompute(c, dsKeepField, fieldB[0].view, GEN, dv, GEN, dv, GEN, fieldPrev.view);
    dsKeepScd = allocSet(c, compLayout);
    writeCompute(c, dsKeepScd, scd.view, GEN, dv, GEN, dv, GEN, scdPrev.view);
    for (int j = 0; j < kGenImages; ++j) {
        composeGen[j] = allocSet(c, c->dsLayout);
        writeCompose(c, composeGen[j], gen[j].view, GEN);
    }

    haveFieldPrev = false;
    genHead = 0;
    resetVsyncPlan();
    FG_LOGI("resources ready: %ux%u me=%ux%u blocks=%ux%u levels=%d quality=%d timestamps=%d",
            W, H, lw[0], lh[0], bw[0], bh[0], levels, appliedQuality, (int)tsValid);
    return true;
}

void FrameGenState::destroyResources(VulkanRendererContext* c) {
    auto& vk = c->vk_;
    if (pool) vk.DestroyDescriptorPool(c->device, pool, nullptr);
    pool = VK_NULL_HANDLE;
    std::memset(dsDown0, 0, sizeof(dsDown0));
    std::memset(dsDownN, 0, sizeof(dsDownN));
    std::memset(dsSearch, 0, sizeof(dsSearch));
    std::memset(dsProp, 0, sizeof(dsProp));
    std::memset(dsSelect, 0, sizeof(dsSelect));
    std::memset(dsInterp, 0, sizeof(dsInterp));
    std::memset(composeScene, 0, sizeof(composeScene));
    std::memset(composeGen, 0, sizeof(composeGen));
    dsScd = dsKeepField = dsKeepScd = VK_NULL_HANDLE;

    for (int s = 0; s < kRing; ++s) {
        if (sceneFb[s]) vk.DestroyFramebuffer(c->device, sceneFb[s], nullptr);
        sceneFb[s] = VK_NULL_HANDLE;
        destroyImage(c, scene[s]);
        for (int l = 0; l < kMaxLevels; ++l) destroyImage(c, pyr[s][l]);
    }
    for (int l = 0; l < kMaxLevels; ++l) {
        destroyImage(c, fieldA[l]);
        destroyImage(c, fieldB[l]);
    }
    destroyImage(c, fieldPrev);
    destroyImage(c, vecField);
    destroyImage(c, dummy);
    destroyImage(c, scd);
    destroyImage(c, scdPrev);
    haveFieldPrev = false;
    for (int j = 0; j < kGenImages; ++j) destroyImage(c, gen[j]);
    outQueue.clear();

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
    if (sceneDone) vk.DestroySemaphore(c->device, sceneDone, nullptr);
    if (computeDone) vk.DestroySemaphore(c->device, computeDone, nullptr);
    sceneDone = computeDone = VK_NULL_HANDLE;
    if (scenePass) vk.DestroyRenderPass(c->device, scenePass, nullptr);
    scenePass = VK_NULL_HANDLE;
    VkPipeline* pipes[] = {&pipeDown, &pipeMe, &pipeSelect, &pipeInterp, &pipeScd, &pipeCopy};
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
    userQuality = quality.load();
    qualityCap = 2;
    overloadVotes = 0;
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
    haveClock = false;
    intervalMs = 0.0;
    intervalSamples = 0;
    kApplied = -1;
    kVotes = 0;
    intervalDev = 0.0;
    resetVsyncPlan();
    gpuMsEma = 0.0;
    overloaded = false;
    newFrameCount = 0;
    statsStart = Clock::now();
    srcCount = outCount = 0;
    latencyEma = 0.0;
    haveFieldPrev = false;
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
    if (forcedFifo) {
        forcedFifo = false;
        if (c->requestedPresentMode == VK_PRESENT_MODE_FIFO_KHR) c->setPresentMode(userPresentMode);
    }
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
    DownPC d0{(float)W / (float)lw[0], 1};
    dispatch(c, cb, pipeDown, dsDown0[slot], &d0, sizeof(d0), lw[0], lh[0]);
    memBarrier(c, cb, cs, cs, VK_ACCESS_SHADER_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT);
    for (int l = 1; l < levels; ++l) {
        DownPC d{(float)lw[l - 1] / (float)lw[l], 0};
        dispatch(c, cb, pipeDown, dsDownN[slot][l], &d, sizeof(d), lw[l], lh[l]);
        memBarrier(c, cb, cs, cs, VK_ACCESS_SHADER_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT);
    }
}

void FrameGenState::recordCompute(VulkanRendererContext* c, VkCommandBuffer cb, int slot, int prev,
                                  int cur, const float* phases, int k, int genBase,
                                  bool needPrevPyr) {
    auto& vk = c->vk_;
    VkCommandBufferBeginInfo bi{};
    bi.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
    bi.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    if (vk.BeginCommandBuffer(cb, &bi) != VK_SUCCESS) throw std::runtime_error("begin fg cb");

    const VkPipelineStageFlags cs = VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
    memBarrier(c, cb, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, cs, VK_ACCESS_MEMORY_WRITE_BIT,
               VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT);

    auto stamp = [&](uint32_t i, VkPipelineStageFlagBits stage) {
        if (tsValid) fvk.CmdWriteTimestamp(cb, stage, queryPool, (uint32_t)slot * kStamps + i);
    };
    if (tsValid) fvk.CmdResetQueryPool(cb, queryPool, (uint32_t)slot * kStamps, kStamps);
    stamp(0, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);

    if (needPrevPyr) buildPyramid(c, cb, prev);
    buildPyramid(c, cb, cur);
    stamp(1, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);

    auto rw = [&]() {
        memBarrier(c, cb, cs, cs, VK_ACCESS_SHADER_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT);
    };
    const int q = std::clamp(appliedQuality, 0, 2);

    for (int l = levels - 1; l >= 0; --l) {
        const bool coarsest = (l == levels - 1);
        MePC pc{};
        pc.size[0] = (int32_t)lw[l];
        pc.size[1] = (int32_t)lh[l];
        pc.mode = 0;
        pc.flags = (coarsest ? kMeWide : kMeCoarse) | (haveFieldPrev ? kMeTemporal : 0);
        if (!coarsest) {
            pc.coarseScale[0] = (float)lw[l] / (float)lw[l + 1];
            pc.coarseScale[1] = (float)lh[l] / (float)lh[l + 1];
        } else {
            pc.coarseScale[0] = pc.coarseScale[1] = 1.0f;
        }
        pc.tempScale = (float)lw[l] / (float)lw[0];
        pc.lambda = 0.0015f;
        dispatch(c, cb, pipeMe, dsSearch[prev][cur][l], &pc, sizeof(pc), bw[l], bh[l]);
        rw();
        pc.mode = 1;
        dispatch(c, cb, pipeMe, dsProp[prev][cur][l], &pc, sizeof(pc), bw[l], bh[l]);
        rw();
    }

    ScdPC spc{};
    spc.size[0] = (int32_t)bw[0];
    spc.size[1] = (int32_t)bh[0];
    spc.cutTh = 0.14f;
    spc.cutRatio = 3.0f;
    dispatch(c, cb, pipeScd, dsScd, &spc, sizeof(spc), 1, 1);
    stamp(2, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);

    SelPC sel{};
    sel.size[0] = (int32_t)lw[0];
    sel.size[1] = (int32_t)lh[0];
    sel.lambda = 0.0015f;
    sel.zeroBias = 0.008f;
    // Shortcuts trade edge precision inside coherent or static regions for GPU time.
    static const float kCoherentTh[3] = {1.0f, 0.75f, 0.5f};
    static const float kStaticTh[3] = {0.5f, 0.25f, 0.25f};
    sel.coherentTh = kCoherentTh[q];
    dispatch(c, cb, pipeSelect, dsSelect[prev][cur], &sel, sizeof(sel), lw[0], lh[0]);
    rw();
    stamp(3, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);

    for (int j = 0; j < k; ++j) {
        InterpPC ipc{};
        ipc.outSize[0] = (float)W;
        ipc.outSize[1] = (float)H;
        ipc.fieldSize[0] = (float)lw[0];
        ipc.fieldSize[1] = (float)lh[0];
        ipc.t = phases[j];
        ipc.confLo = 0.04f;
        ipc.confHi = 0.12f;
        ipc.staticTh = kStaticTh[q];
        dispatch(c, cb, pipeInterp, dsInterp[prev][cur][(genBase + j) % kGenImages], &ipc,
                 sizeof(ipc), W, H);
    }

    // The next pair starts its search from this field.
    rw();
    CopyPC cp{};
    dispatch(c, cb, pipeCopy, dsKeepField, &cp, sizeof(cp), bw[0], bh[0]);
    dispatch(c, cb, pipeCopy, dsKeepScd, &cp, sizeof(cp), 1, 1);
    haveFieldPrev = true;

    memBarrier(c, cb, cs, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT,
               VK_ACCESS_SHADER_READ_BIT);
    stamp(kStamps - 1, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT);
    if (vk.EndCommandBuffer(cb) != VK_SUCCESS) throw std::runtime_error("end fg cb");
}

void FrameGenState::waitFence(VulkanRendererContext* c, VkFence fence) {
    auto& vk = c->vk_;
    if (vk.GetFenceStatus(c->device, fence) == VK_NOT_READY)
        vk.WaitForFences(c->device, 1, &fence, VK_TRUE, UINT64_MAX);
}

void FrameGenState::collectGpuTime(VulkanRendererContext* c, int slot) {
    if (!tsValid || !fgUsed[slot]) return;
    uint64_t t[kStamps] = {};
    VkResult r = fvk.GetQueryPoolResults(c->device, queryPool, (uint32_t)slot * kStamps, kStamps,
                                         sizeof(t), t, sizeof(uint64_t), VK_QUERY_RESULT_64_BIT);
    fgUsed[slot] = false;
    if (r != VK_SUCCESS) return;
    for (uint32_t i = 1; i < kStamps; ++i) if (t[i] < t[i - 1]) return;
    auto toMs = [&](uint64_t d) { return (double)d * (double)tsPeriodNs * 1e-6; };
    double ms = toMs(t[kStamps - 1] - t[0]);
    if (ms > 200.0) return;
    gpuMsEma = gpuMsEma > 0.0 ? gpuMsEma * 0.8 + ms * 0.2 : ms;
    for (uint32_t i = 0; i + 1 < kStamps; ++i) {
        const double s = toMs(t[i + 1] - t[i]);
        stageMs[i] = stageMs[i] > 0.0 ? stageMs[i] * 0.8 + s * 0.2 : s;
    }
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
                                   const FrameBuild& fb, bool withCursorUpload,
                                   VkSemaphore extraWait) {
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

    VkSemaphore wSem[2] = {c->imgAvailSems[cf], extraWait};
    VkSemaphore sSem[] = {c->renderDoneSems[imgIdx]};
    VkPipelineStageFlags wStage[2] = {
        VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
        VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT};
    VkSubmitInfo si{};
    si.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
    si.waitSemaphoreCount = extraWait ? 2 : 1;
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

// Fills phases (0,1) of the generated frames to show for this source interval.
// Power saver doubles a source the Java side caps at half the refresh.
// Performance leaves the game alone and only fills the refreshes that would
// otherwise repeat a frame (see planVsync).
int FrameGenState::planPhases(double intervalNow, Clock::time_point arrival, float* phases) {
    const double src = 1000.0 / std::max(1.0, intervalNow);
    const double hz = std::max(10.0f, targetHz.load());
    const double ratio = hz / src;
    const int m = mode.load();

    int want = 0;
    if (m == 0) want = ratio >= 2.0 / 1.08 ? 1 : 0;
    else if (ratio > 1.01) want = 1;

    // Switching the multiplier is visible as a hitch, so require a stable vote.
    if (kApplied < 0) {
        kApplied = want;
    } else if (want != kApplied) {
        if (++kVotes >= 8) { kApplied = want; kVotes = 0; }
    } else {
        kVotes = 0;
    }

    const int plan = kApplied;
    if (plan <= 0) return 0;

    if (overloaded) {
        if (gpuMsEma < 0.45 * intervalNow) overloaded = false;
    } else if (gpuMsEma > 0.6 * intervalNow) {
        if (++overloadVotes >= 8) {
            overloadVotes = 0;
            // Cheaper motion estimation first; pausing generation is the last resort.
            if (appliedQuality > 0) {
                qualityCap = appliedQuality - 1;
                gpuMsEma = 0.0;
            } else {
                overloaded = true;
            }
        }
    } else {
        overloadVotes = 0;
    }
    // While paused, run one frame in a while to learn whether the GPU recovered.
    if (overloaded && (newFrameCount % 24) != 0) return 0;

    if (m == 1) return planVsync(phases);
    phases[0] = 0.5f;
    return 1;
}

// Every vsync shows the content of holdMs before it, interpolated between the
// last two real frames, so motion advances by exactly one refresh per vsync.
// A frame covers the vsyncs whose content time falls between the previous
// frame's content time and its own, so consecutive frames tile the timeline.
// holdMs follows the usual lateness against the content clock: a frame later
// than that leaves vsyncs on the previous image.
int FrameGenState::planVsync(float* phases) {
    plan.clear();
    Clock::time_point base;
    if (!haveClock || !vsyncBase(base)) return 0;
    const double span = msBetween(prevContentTime, contentTime);
    if (span < 0.5) return 0;
    const double p = vsyncPeriodMs();
    const double lead = presentLeadMs();
    auto ms = [](double v) {
        return std::chrono::duration_cast<Clock::duration>(std::chrono::duration<double, std::milli>(v));
    };

    const double late = std::min(lateMs, kHitchIntervals * clockIvMs);
    const double target = std::min(late + lead + kQueueMs, kMaxHoldMs);
    // Changing the delay changes the apparent speed; grow fast, shrink slowly.
    if (!haveHold) holdMs = target;
    else if (holdMs < target) holdMs = std::min(target, holdMs + 2.0);
    else holdMs = std::max(target, holdMs - 0.3);

    auto first = slotFor(base, Clock::now() + ms(kQueueMs + lead - kLatchMs));
    bool reachable = true;  // first is the earliest vsync this frame can still make
    const bool queued = !outQueue.empty();
    if (queued || haveVsLast) {
        const auto taken = queued ? outQueue.back().slot : vsLast;
        if (first < taken + ms(p * 0.5)) {
            first = taken + ms(p);
            reachable = false;
        }
    }
    // A frame too late for all its vsyncs leaves them on the previous image; the
    // delay only follows the quantile, so rare late frames do not raise it.
    if (reachable && !hitchFrame && msBetween(contentTime, first) > holdMs) ++perfHoles;
    haveHold = true;

    int k = 0;
    for (auto slot = first; (int)plan.size() <= kMaxGen; slot += ms(p)) {
        const double c = msBetween(contentTime, slot) - holdMs;  // <= 0 up to this frame
        if (c > 1e-3) break;
        const double t = std::clamp(1.0 + c / span, 0.05, 1.0);
        if (t >= 1.0 - kSnap) {
            plan.push_back({slot, VK_NULL_HANDLE, -1});
            break;
        }
        if (k == kMaxGen) break;
        const int img = (genHead + k) % kGenImages;
        phases[k++] = (float)t;
        plan.push_back({slot, composeGen[img], img});
    }
    vsyncPlanned = true;
    ++perfPlans;
    const double added = std::max(0.0, holdMs - 0.5 * p - kLatchMs);
    latencyEma = latencyEma > 0.0 ? latencyEma * 0.85 + added * 0.15 : added;
    return k;
}

// Phase-locked loop on arrivals: the clock runs at its own interval and is
// nudged toward each arrival, so bursts average out while a real change of
// frame rate is followed within a few frames. A hitch re-anchors the phase
// without being learned; several in a row mean the game slowed down for real.
void FrameGenState::updateContentClock(Clock::time_point arrival) {
    auto ms = [](double v) {
        return std::chrono::duration_cast<Clock::duration>(std::chrono::duration<double, std::milli>(v));
    };
    prevContentTime = contentTime;
    hitchFrame = false;
    if (intervalMs <= 0.0) {
        contentTime = arrival;
        haveClock = false;
        lateCount = 0;
        return;
    }
    if (!haveClock) {
        contentTime = arrival;
        clockIvMs = intervalMs;
        lateMs = intervalMs;
        hitchRun = 0;
        haveClock = true;
        return;
    }
    const auto predicted = contentTime + ms(clockIvMs);
    const double err = msBetween(predicted, arrival);
    if (err > (kHitchIntervals - 1.0) * clockIvMs) {
        contentTime = arrival;
        if (++hitchRun >= 3) {
            clockIvMs = intervalMs;
            hitchRun = 0;
        } else {
            hitchFrame = true;
            ++perfHitches;
        }
        lateMs = lateQuantile(arrival);
        return;
    }
    hitchRun = 0;
    if (err < -2.0 * clockIvMs) {
        contentTime = arrival;
        clockIvMs = intervalMs;
        lateMs = lateQuantile(arrival);
        return;
    }
    clockIvMs = std::clamp(clockIvMs + kClockRate * err, 0.5 * intervalMs, 2.0 * intervalMs);
    contentTime = predicted + ms(kClockPhase * err);
    if (msBetween(prevContentTime, contentTime) < 0.25 * clockIvMs)
        contentTime = prevContentTime + ms(0.25 * clockIvMs);

    lateHist[lateHead] = msBetween(prevContentTime, arrival);
    lateAt[lateHead] = arrival;
    lateHead = (lateHead + 1) % kLateSamples;
    lateCount = std::min(lateCount + 1, kLateSamples);
    lateMs = lateQuantile(arrival);
}

double FrameGenState::lateQuantile(Clock::time_point now) const {
    double v[kLateSamples];
    int n = 0;
    for (int i = 0; i < lateCount; ++i) {
        const int idx = (lateHead - 1 - i + kLateSamples) % kLateSamples;
        if (msBetween(lateAt[idx], now) > kLateWindowMs) break;
        v[n++] = lateHist[idx];
    }
    if (n == 0) return clockIvMs;
    const int k = std::clamp((int)std::ceil(kLateShare * n) - 1, 0, n - 1);
    std::nth_element(v, v + k, v + n);
    return v[k];
}

void FrameGenState::noteQueued(Clock::time_point planned) {
    Clock::time_point base;
    if (!vsyncBase(base)) { haveVsLast = false; return; }
    const double p = vsyncPeriodMs();
    auto ms = [](double v) {
        return std::chrono::duration_cast<Clock::duration>(std::chrono::duration<double, std::milli>(v));
    };
    const auto now = Clock::now();
    Clock::time_point slot = std::max(planned, slotFor(base, now + ms(0.5)));
    // FIFO shows one buffer per vsync, so a queued present goes after the last one.
    if (haveVsLast && slot < vsLast + ms(p * 0.5)) slot = vsLast + ms(p);
    // An estimate running ahead of the real queue would stop all generation.
    const auto cap = slotFor(base, now) + ms(p * 2.0);
    vsLast = std::min(slot, cap);
    haveVsLast = true;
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
    if (mode.load() == 1 && (state == 1 || state == 3 || state == 4)) {
        FG_LOGI("perf: state %d src %.1f out %.1f hz %.0f plans %u gen %u real %u drop %u "
                "evict %u block %u hole %u hitch %u hold %.1fms iv %.1f dev %.1f [%.1f..%.1f] clk %.1f "
                "late %.1f gpu %.1fms (pyr %.2f me %.2f sel %.2f int %.2f) lat %.1fms q %d",
                state, stats.srcFps, stats.outFps, (double)targetHz.load(), perfPlans, perfGens,
                perfReals, perfDrops, perfEvicts, perfBlocks, perfHoles, perfHitches, holdMs, intervalMs,
                intervalDev, perfIvMin < 1e8 ? perfIvMin : 0.0, perfIvMax, clockIvMs, lateMs, gpuMsEma,
                stageMs[0], stageMs[1], stageMs[2], stageMs[3], latencyEma, appliedQuality);
    }
    perfPlans = perfGens = perfReals = perfDrops = perfHoles = perfEvicts = perfBlocks = perfHitches = 0;
    perfIvMin = 1e9;
    perfIvMax = 0.0;
    stats.gpuMs = (float)gpuMsEma;
    stats.addedLatencyMs = (float)latencyEma;
    stats.generated = lastK;
    stats.state = state;
    stats.quality = appliedQuality;
    statsStart = now;
    srcCount = outCount = 0;
}

// ---------------------------------------------------------------------------
// Main frame path
// ---------------------------------------------------------------------------

bool FrameGenState::renderFrame(VulkanRendererContext* c) {
    auto& vk = c->vk_;

    if (quality.load() != userQuality) {
        userQuality = quality.load();
        qualityCap = 2;
    }
    if (W != c->swapchainExt.width || H != c->swapchainExt.height ||
        appliedQuality != effectiveQuality()) {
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
        haveClock = false;
        intervalSamples = 0;
    }

    if (c->requestedPresentMode != VK_PRESENT_MODE_FIFO_KHR) {
        userPresentMode = c->requestedPresentMode;
        forcedFifo = true;
        c->setPresentMode(VK_PRESENT_MODE_FIFO_KHR);
    }

    const auto arrival = Clock::now();
    // Redraws between real frames (cursor, small windows) would land in the
    // FIFO between a generated and a real frame and break the cadence. The
    // next real frame picks them up; a stalled game still gets redraws.
    if (contentSerial.load() == lastSerial && haveArrival && intervalMs > 0.0 &&
        msBetween(lastArrival, arrival) < intervalMs * 2.5)
        return true;

    const int slot = pickSlot();
    slotUse[slot] = ++slotClock;
    {
        const size_t before = outQueue.size();
        outQueue.erase(std::remove_if(outQueue.begin(), outQueue.end(),
                                      [&](const VsOut& o) { return o.ds == composeScene[slot]; }),
                       outQueue.end());
        perfEvicts += (uint32_t)(before - outQueue.size());
    }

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
    ssi.signalSemaphoreCount = 1;
    ssi.pSignalSemaphores = &sceneDone;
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
                intervalMs = intervalDev = 0.0;
                intervalSamples = 0;
                kApplied = -1;
                haveHold = false;
            } else {
                perfIvMin = std::min(perfIvMin, iv);
                perfIvMax = std::max(perfIvMax, iv);
                if (intervalMs > 0.0) {
                    const double dev = std::abs(iv - intervalMs);
                    intervalDev = intervalDev > 0.0 ? intervalDev * 0.9 + dev * 0.1 : dev;
                }
                intervalMs = intervalMs > 0.0 ? intervalMs * 0.85 + iv * 0.15 : iv;
                ++intervalSamples;
            }
        }
        lastArrival = arrival;
        haveArrival = true;
        updateContentClock(arrival);
        ++srcCount;
        ++newFrameCount;
    }

    int k = 0;
    float phases[kMaxGen] = {};
    vsyncPlanned = false;
    if (newContent && !gap && curSlot >= 0 && intervalSamples >= 3 && intervalMs > 0.0)
        k = planPhases(intervalMs, arrival, phases);
    const bool doGen = k > 0;
    if (newContent) lastK = k;
    // The temporal candidate is only meaningful for the pair right before this one.
    if (newContent && !doGen) haveFieldPrev = false;

    const bool vsyncMode = mode.load() == 1;
    const double vp = vsyncPeriodMs();
    const double lead = presentLeadMs();
    auto msDur = [](double v) {
        return std::chrono::duration_cast<Clock::duration>(std::chrono::duration<double, std::milli>(v));
    };

    bool cursorUpload = true;
    bool waitCompute = false;
    bool waitScene = false;
    auto present = [&](VkDescriptorSet ds) {
        VkSemaphore extra = VK_NULL_HANDLE;
        if (waitCompute) extra = computeDone;
        else if (waitScene) extra = sceneDone;
        bool ok = presentCompose(c, ds, fb, cursorUpload, extra);
        if (ok) {
            if (extra == computeDone) waitCompute = false;
            if (extra == sceneDone) waitScene = false;
            cursorUpload = false;
        }
        return ok;
    };
    auto drain = [&](VkSemaphore sem) {
        if (!sem) return;
        VkPipelineStageFlags stg = VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT;
        VkSubmitInfo si{};
        si.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
        si.waitSemaphoreCount = 1;
        si.pWaitSemaphores = &sem;
        si.pWaitDstStageMask = &stg;
        vk.QueueSubmit(c->graphicsQueue, 1, &si, VK_NULL_HANDLE);
    };
    auto presentVsync = [&](VkDescriptorSet ds, Clock::time_point planned) {
        const auto t0 = Clock::now();
        const bool ok = present(ds);
        const double took = msBetween(t0, Clock::now());
        if (took > 4.0) ++perfBlocks;
        // Blocking this long means the queue is not what the model thinks; resync.
        if (took > vp) haveVsLast = false;
        else if (ok) noteQueued(planned);
        return ok;
    };
    // Presents each queued item `lead` before its vsync, which keeps the FIFO at
    // most one deep. Without `wait` only the items due now are sent. Returns
    // false when a new frame arrived; the rest stays queued for the next call.
    auto runQueue = [&](bool wait) {
        while (!outQueue.empty()) {
            const VsOut o = outQueue.front();
            if (msBetween(Clock::now(), o.slot) < kLatchMs + 1.0) {
                outQueue.erase(outQueue.begin());
                ++perfDrops;
                continue;
            }
            const auto due = o.slot - msDur(lead);
            if (!wait) {
                if (msBetween(Clock::now(), due) > 0.5) return true;
            } else {
                bool fresh = true;
                while (Clock::now() < due && (fresh = paceUntil(due))) {}
                if (!fresh) return false;
            }
            outQueue.erase(outQueue.begin());
            if (presentVsync(o.ds, o.slot)) {
                if (o.genImg >= 0) ++perfGens;
                else ++perfReals;
            }
        }
        return true;
    };

    if (vsyncPlanned) {
        // Left over from the previous pair and due before this pair's compute
        // could finish: send them ahead of it, they do not depend on it.
        runQueue(false);
        if (doGen) {
            auto overwritten = [&](const VsOut& o) {
                return o.genImg >= 0 && (o.genImg - genHead + kGenImages) % kGenImages < k;
            };
            const size_t before = outQueue.size();
            outQueue.erase(std::remove_if(outQueue.begin(), outQueue.end(), overwritten),
                           outQueue.end());
            perfEvicts += (uint32_t)(before - outQueue.size());
        }
    } else if (vsyncMode) {
        outQueue.clear();
    }

    const int genBase = genHead;
    if (doGen) {
        const int prev = curSlot;
        recordCompute(c, fgCb[slot], slot, prev, slot, phases, k, genBase, !pyrValid[prev]);
        genHead = (genHead + k) % kGenImages;
        VkPipelineStageFlags waitScene = VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
        VkSubmitInfo fsi{};
        fsi.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
        fsi.waitSemaphoreCount = 1;
        fsi.pWaitSemaphores = &sceneDone;
        fsi.pWaitDstStageMask = &waitScene;
        fsi.commandBufferCount = 1;
        fsi.pCommandBuffers = &fgCb[slot];
        fsi.signalSemaphoreCount = 1;
        fsi.pSignalSemaphores = &computeDone;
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

    waitCompute = doGen;
    waitScene = !doGen;

    if (vsyncPlanned) {
        for (VsOut o : plan) {
            if (o.genImg < 0) o.ds = composeScene[slot];
            outQueue.push_back(o);
        }
        runQueue(true);
    } else if (!doGen) {
        if (vsyncMode) {
            presentVsync(composeScene[slot], Clock::now());
        } else {
            present(composeScene[slot]);
        }
        if (newContent) latencyEma = latencyEma > 0.0 ? latencyEma * 0.9 : 0.0;
    } else {
        // Even spacing across the source interval. The first generated frame
        // becomes visible once compute finishes, so later presents are timed
        // from that point; FIFO then snaps each one to its own refresh.
        const double slice = intervalMs / (double)(k + 1);
        const double gpuLead = std::min(gpuMsEma, slice * 0.6);
        Clock::time_point anchor{};
        bool anchored = false;
        bool onTime = true;
        for (int j = 0; j < k && onTime; ++j) {
            if (anchored) {
                const auto target = anchor + std::chrono::duration_cast<Clock::duration>(
                    std::chrono::duration<double, std::milli>(j * slice));
                if (!(onTime = paceUntil(target))) break;
                if (msBetween(target, Clock::now()) > std::max(slice * 0.5, 6.0)) continue;
            }
            if (!present(composeGen[(genBase + j) % kGenImages])) continue;
            if (!anchored) {
                anchor = Clock::now() + std::chrono::duration_cast<Clock::duration>(
                    std::chrono::duration<double, std::milli>(gpuLead));
                anchored = true;
            }
        }
        if (anchored && onTime) {
            paceUntil(anchor + std::chrono::duration_cast<Clock::duration>(
                std::chrono::duration<double, std::milli>(k * slice)));
        }
        present(composeScene[slot]);
        double added = msBetween(arrival, Clock::now());
        latencyEma = latencyEma > 0.0 ? latencyEma * 0.85 + added * 0.15 : added;
    }
    if (waitCompute) drain(computeDone);
    if (waitScene) drain(sceneDone);

    if (newContent || curSlot < 0) {
        prevSlot = curSlot;
        curSlot = slot;
        if (!doGen) pyrValid[slot] = false;
    } else {
        curSlot = slot;
        pyrValid[slot] = false;
    }

    publishStats(false, overloaded ? 3 : (appliedQuality < quality.load() ? 4 : 1));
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
                                     float targetHz) {
    if (!c) return;
    FrameGenState* st = ensureState(c);
    st->mode.store(std::clamp(mode, 0, 1));
    st->quality.store(std::clamp(quality, 0, 2));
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

void VulkanRendererFrameGenNoteVsync(int64_t frameTimeNs) {
    gVsyncNs.store(frameTimeNs, std::memory_order_relaxed);
}

void VulkanRendererFrameGenDestroy(VulkanRendererContext* c) {
    FrameGenState* st = c->frameGen.exchange(nullptr);
    if (!st) return;
    st->enabled.store(false);
    st->forcedFifo = false;  // the swapchain is going away with the context
    if (st->active || st->scenePass) st->deactivate(c);
    delete st;
}
