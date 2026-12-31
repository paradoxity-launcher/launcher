// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
// Paradox FX: upscaling and frame generation. Original work for the Paradoxity Launcher SDK.
#include "paradox_fx.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <vector>

namespace {

const uint32_t kQuadVert[] =
#include "pfx_quad.vert.inc"
;
const uint32_t kUpscaleFrag[] =
#include "pfx_upscale.frag.inc"
;
const uint32_t kCopyFrag[] =
#include "pfx_copy.frag.inc"
;
const uint32_t kLumaFrag[] =
#include "pfx_luma.frag.inc"
;
const uint32_t kCoarseFrag[] =
#include "pfx_motion_coarse.frag.inc"
;
const uint32_t kFineFrag[] =
#include "pfx_motion_fine.frag.inc"
;
const uint32_t kSelectFrag[] =
#include "pfx_select.frag.inc"
;
const uint32_t kInterpolateFrag[] =
#include "pfx_interpolate.frag.inc"
;

#define PFX_DEVICE_FUNCS(X) \
    X(vkCreateShaderModule) X(vkDestroyShaderModule) X(vkCreatePipelineLayout) X(vkDestroyPipelineLayout) \
    X(vkCreateGraphicsPipelines) X(vkDestroyPipeline) X(vkCreateDescriptorSetLayout) \
    X(vkDestroyDescriptorSetLayout) X(vkCreateDescriptorPool) X(vkDestroyDescriptorPool) \
    X(vkResetDescriptorPool) X(vkAllocateDescriptorSets) X(vkUpdateDescriptorSets) X(vkCreateSampler) \
    X(vkDestroySampler) X(vkCreateImage) X(vkDestroyImage) X(vkCreateImageView) X(vkDestroyImageView) \
    X(vkGetImageMemoryRequirements) X(vkAllocateMemory) X(vkFreeMemory) X(vkBindImageMemory) \
    X(vkCreateRenderPass) X(vkDestroyRenderPass) X(vkCreateFramebuffer) X(vkDestroyFramebuffer) \
    X(vkCmdBeginRenderPass) X(vkCmdEndRenderPass) X(vkCmdBindPipeline) X(vkCmdBindDescriptorSets) \
    X(vkCmdPushConstants) X(vkCmdSetViewport) X(vkCmdSetScissor) X(vkCmdDraw) X(vkDeviceWaitIdle)

struct Fn {
#define PFX_DECLARE(name) PFN_##name name = nullptr;
    PFX_DEVICE_FUNCS(PFX_DECLARE)
#undef PFX_DECLARE
};

struct Push {
    float rect[4];
    float turn[4];
    float source[4];
    float size[4];
    float params[4];
};
static_assert(sizeof(Push) == 80, "push block matches pfx_common.glsl");

struct Target {
    VkImage image = VK_NULL_HANDLE;
    VkDeviceMemory memory = VK_NULL_HANDLE;
    VkImageView view = VK_NULL_HANDLE;
    VkFramebuffer framebuffer = VK_NULL_HANDLE;
    uint32_t width = 0, height = 0;
};

enum Format { kColor, kLuma, kMotion, kFormats };
const VkFormat kFormat[kFormats] = {VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_R8_UNORM, VK_FORMAT_R16G16B16A16_SFLOAT};

constexpr uint32_t kBindings = 5;
constexpr uint32_t kSetsPerSlot = 32;

uint32_t ceilDiv(uint32_t a, uint32_t b) { return (a + b - 1) / b; }

} // namespace

namespace pfx {

struct Context::Impl {
    Device dev;
    Fn fn;
    Settings settings;
    VkRenderPass presentPass = VK_NULL_HANDLE;
    VkRenderPass passes[kFormats] = {};
    VkDescriptorSetLayout setLayout = VK_NULL_HANDLE;
    VkPipelineLayout layout = VK_NULL_HANDLE;
    VkSampler linear = VK_NULL_HANDLE;
    VkShaderModule quad = VK_NULL_HANDLE, upscaleFs = VK_NULL_HANDLE, copyFs = VK_NULL_HANDLE, lumaFs = VK_NULL_HANDLE,
                   coarseFs = VK_NULL_HANDLE, fineFs = VK_NULL_HANDLE, selectFs = VK_NULL_HANDLE, interpFs = VK_NULL_HANDLE;
    // Offscreen pipelines.
    VkPipeline upscaleToHistory[2] = {}, luma = VK_NULL_HANDLE, half = VK_NULL_HANDLE, coarse = VK_NULL_HANDLE,
               fine = VK_NULL_HANDLE, select = VK_NULL_HANDLE;
    // Present-pass pipelines.
    VkPipeline upscaleOut[2] = {}, copyOut = VK_NULL_HANDLE, interpOut = VK_NULL_HANDLE;
    std::vector<VkDescriptorPool> pools;

    // History: output-sized colour, 1/4 and 1/8 luma, per parity; motion fields.
    Target color[2], luma4[2], luma8[2], coarseMotion, fineMotion[2];
    Target choice[8];  // select pass output per generated frame (1/4 luma resolution)
    uint32_t outW = 0, outH = 0;
    bool targetsValid = false;
    uint32_t cur = 0;
    bool havePrevious = false;
    bool generatingNow = false;
    uint32_t outputs = 1;
    uint64_t generated = 0;
    double displayHz = 0.0;
    double frameInterval = 0.0;
    uint32_t slot = 0;
    Picture picture;

    bool fail(std::string* error, const char* what) { if (error) *error = what; return false; }

    VkShaderModule module(const uint32_t* code, size_t bytes) {
        VkShaderModuleCreateInfo ci{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};
        ci.codeSize = bytes; ci.pCode = code;
        VkShaderModule m = VK_NULL_HANDLE;
        fn.vkCreateShaderModule(dev.device, &ci, nullptr, &m);
        return m;
    }

    VkRenderPass makePass(VkFormat format) {
        VkAttachmentDescription a{};
        a.format = format; a.samples = VK_SAMPLE_COUNT_1_BIT;
        a.loadOp = VK_ATTACHMENT_LOAD_OP_DONT_CARE; a.storeOp = VK_ATTACHMENT_STORE_OP_STORE;
        a.stencilLoadOp = VK_ATTACHMENT_LOAD_OP_DONT_CARE; a.stencilStoreOp = VK_ATTACHMENT_STORE_OP_DONT_CARE;
        a.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED; a.finalLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        VkAttachmentReference ref{0, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL};
        VkSubpassDescription sub{};
        sub.pipelineBindPoint = VK_PIPELINE_BIND_POINT_GRAPHICS;
        sub.colorAttachmentCount = 1; sub.pColorAttachments = &ref;
        // Wait for earlier reads of this image (last frame's passes and outputs), and
        // make the result visible to the fragment shaders that sample it next.
        VkSubpassDependency deps[2] = {};
        deps[0].srcSubpass = VK_SUBPASS_EXTERNAL; deps[0].dstSubpass = 0;
        deps[0].srcStageMask = VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
        deps[0].dstStageMask = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
        deps[0].dstAccessMask = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
        deps[1].srcSubpass = 0; deps[1].dstSubpass = VK_SUBPASS_EXTERNAL;
        deps[1].srcStageMask = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
        deps[1].dstStageMask = VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
        deps[1].srcAccessMask = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
        deps[1].dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
        VkRenderPassCreateInfo ci{VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO};
        ci.attachmentCount = 1; ci.pAttachments = &a; ci.subpassCount = 1; ci.pSubpasses = &sub;
        ci.dependencyCount = 2; ci.pDependencies = deps;
        VkRenderPass pass = VK_NULL_HANDLE;
        fn.vkCreateRenderPass(dev.device, &ci, nullptr, &pass);
        return pass;
    }

    VkPipeline makePipeline(VkShaderModule fs, VkRenderPass pass, int mode) {
        VkSpecializationMapEntry entry{0, 0, sizeof(int)};
        VkSpecializationInfo spec{1, &entry, sizeof(int), &mode};
        VkPipelineShaderStageCreateInfo stages[2] = {{VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO},
                                                     {VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO}};
        stages[0].stage = VK_SHADER_STAGE_VERTEX_BIT; stages[0].module = quad; stages[0].pName = "main";
        stages[1].stage = VK_SHADER_STAGE_FRAGMENT_BIT; stages[1].module = fs; stages[1].pName = "main";
        stages[1].pSpecializationInfo = &spec;
        VkPipelineVertexInputStateCreateInfo vi{VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO};
        VkPipelineInputAssemblyStateCreateInfo ia{VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO};
        ia.topology = VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP;
        VkPipelineViewportStateCreateInfo vp{VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO};
        vp.viewportCount = 1; vp.scissorCount = 1;
        VkPipelineRasterizationStateCreateInfo rs{VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO};
        rs.polygonMode = VK_POLYGON_MODE_FILL; rs.cullMode = VK_CULL_MODE_NONE; rs.lineWidth = 1.0f;
        VkPipelineMultisampleStateCreateInfo ms{VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO};
        ms.rasterizationSamples = VK_SAMPLE_COUNT_1_BIT;
        VkPipelineDepthStencilStateCreateInfo ds{VK_STRUCTURE_TYPE_PIPELINE_DEPTH_STENCIL_STATE_CREATE_INFO};
        VkPipelineColorBlendAttachmentState blend{};
        blend.colorWriteMask = VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT | VK_COLOR_COMPONENT_B_BIT |
                               VK_COLOR_COMPONENT_A_BIT;
        VkPipelineColorBlendStateCreateInfo cb{VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO};
        cb.attachmentCount = 1; cb.pAttachments = &blend;
        const VkDynamicState dynamic[2] = {VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR};
        VkPipelineDynamicStateCreateInfo dy{VK_STRUCTURE_TYPE_PIPELINE_DYNAMIC_STATE_CREATE_INFO};
        dy.dynamicStateCount = 2; dy.pDynamicStates = dynamic;
        VkGraphicsPipelineCreateInfo ci{VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO};
        ci.stageCount = 2; ci.pStages = stages;
        ci.pVertexInputState = &vi; ci.pInputAssemblyState = &ia; ci.pViewportState = &vp;
        ci.pRasterizationState = &rs; ci.pMultisampleState = &ms; ci.pDepthStencilState = &ds;
        ci.pColorBlendState = &cb; ci.pDynamicState = &dy; ci.layout = layout; ci.renderPass = pass;
        VkPipeline pipeline = VK_NULL_HANDLE;
        fn.vkCreateGraphicsPipelines(dev.device, dev.pipelineCache, 1, &ci, nullptr, &pipeline);
        return pipeline;
    }

    void destroyPresentPipelines() {
        for (VkPipeline& p : upscaleOut) { if (p) fn.vkDestroyPipeline(dev.device, p, nullptr); p = VK_NULL_HANDLE; }
        for (VkPipeline* p : {&copyOut, &interpOut}) { if (*p) fn.vkDestroyPipeline(dev.device, *p, nullptr); *p = VK_NULL_HANDLE; }
    }

    bool buildPresentPipelines() {
        destroyPresentPipelines();
        if (!presentPass) return false;
        upscaleOut[0] = makePipeline(upscaleFs, presentPass, 0);
        upscaleOut[1] = makePipeline(upscaleFs, presentPass, 1);
        copyOut = makePipeline(copyFs, presentPass, 0);
        interpOut = makePipeline(interpFs, presentPass, 0);
        return upscaleOut[0] && upscaleOut[1] && copyOut && interpOut;
    }

    uint32_t memoryType(uint32_t bits, VkMemoryPropertyFlags flags) const {
        for (uint32_t i = 0; i < dev.memory.memoryTypeCount; ++i)
            if ((bits & (1u << i)) && (dev.memory.memoryTypes[i].propertyFlags & flags) == flags) return i;
        return UINT32_MAX;
    }

    bool makeTarget(Format format, uint32_t w, uint32_t h, Target* t) {
        VkImageCreateInfo ii{VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO};
        ii.imageType = VK_IMAGE_TYPE_2D; ii.format = kFormat[format]; ii.extent = {w, h, 1};
        ii.mipLevels = 1; ii.arrayLayers = 1; ii.samples = VK_SAMPLE_COUNT_1_BIT; ii.tiling = VK_IMAGE_TILING_OPTIMAL;
        ii.usage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
        if (fn.vkCreateImage(dev.device, &ii, nullptr, &t->image) != VK_SUCCESS) return false;
        VkMemoryRequirements req;
        fn.vkGetImageMemoryRequirements(dev.device, t->image, &req);
        VkMemoryAllocateInfo ai{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
        ai.allocationSize = req.size;
        ai.memoryTypeIndex = memoryType(req.memoryTypeBits, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
        if (ai.memoryTypeIndex == UINT32_MAX) ai.memoryTypeIndex = memoryType(req.memoryTypeBits, 0);
        if (fn.vkAllocateMemory(dev.device, &ai, nullptr, &t->memory) != VK_SUCCESS) return false;
        fn.vkBindImageMemory(dev.device, t->image, t->memory, 0);
        VkImageViewCreateInfo vi{VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};
        vi.image = t->image; vi.viewType = VK_IMAGE_VIEW_TYPE_2D; vi.format = kFormat[format];
        vi.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
        if (fn.vkCreateImageView(dev.device, &vi, nullptr, &t->view) != VK_SUCCESS) return false;
        VkFramebufferCreateInfo fi{VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO};
        fi.renderPass = passes[format]; fi.attachmentCount = 1; fi.pAttachments = &t->view;
        fi.width = w; fi.height = h; fi.layers = 1;
        if (fn.vkCreateFramebuffer(dev.device, &fi, nullptr, &t->framebuffer) != VK_SUCCESS) return false;
        t->width = w; t->height = h;
        return true;
    }

    void destroyTarget(Target& t) {
        if (t.framebuffer) fn.vkDestroyFramebuffer(dev.device, t.framebuffer, nullptr);
        if (t.view) fn.vkDestroyImageView(dev.device, t.view, nullptr);
        if (t.image) fn.vkDestroyImage(dev.device, t.image, nullptr);
        if (t.memory) fn.vkFreeMemory(dev.device, t.memory, nullptr);
        t = Target{};
    }

    void destroyTargets() {
        for (int i = 0; i < 2; ++i) { destroyTarget(color[i]); destroyTarget(luma4[i]); destroyTarget(luma8[i]); destroyTarget(fineMotion[i]); }
        destroyTarget(coarseMotion);
        for (Target& c : choice) destroyTarget(c);
        targetsValid = false;
        havePrevious = false;
    }

    bool makeTargets() {
        destroyTargets();
        if (!outW || !outH) return false;
        const uint32_t w4 = ceilDiv(outW, 4), h4 = ceilDiv(outH, 4), w8 = ceilDiv(w4, 2), h8 = ceilDiv(h4, 2);
        bool ok = true;
        for (int i = 0; i < 2 && ok; ++i)
            ok = makeTarget(kColor, outW, outH, &color[i]) && makeTarget(kLuma, w4, h4, &luma4[i]) &&
                 makeTarget(kLuma, w8, h8, &luma8[i]) && makeTarget(kMotion, ceilDiv(w4, 4), ceilDiv(h4, 4), &fineMotion[i]);
        ok = ok && makeTarget(kMotion, ceilDiv(w8, 8), ceilDiv(h8, 8), &coarseMotion);
        for (uint32_t i = 0; i < settings.maxOutputs && ok; ++i) ok = makeTarget(kMotion, w4, h4, &choice[i]);
        if (!ok) { destroyTargets(); return false; }
        targetsValid = true;
        return true;
    }

    VkDescriptorSet bind(VkCommandBuffer cmd, std::initializer_list<VkImageView> views) {
        VkDescriptorSetAllocateInfo ai{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};
        ai.descriptorPool = pools[slot]; ai.descriptorSetCount = 1; ai.pSetLayouts = &setLayout;
        VkDescriptorSet set = VK_NULL_HANDLE;
        if (fn.vkAllocateDescriptorSets(dev.device, &ai, &set) != VK_SUCCESS) return VK_NULL_HANDLE;
        VkDescriptorImageInfo images[kBindings];
        VkImageView last = *views.begin();
        size_t i = 0;
        for (VkImageView v : views) { if (i < kBindings) images[i++] = {linear, v, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL}; last = v; }
        for (; i < kBindings; ++i) images[i] = {linear, last, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
        VkWriteDescriptorSet w{VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET};
        w.dstSet = set; w.dstBinding = 0; w.descriptorCount = kBindings;
        w.descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER; w.pImageInfo = images;
        fn.vkUpdateDescriptorSets(dev.device, 1, &w, 0, nullptr);
        fn.vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, layout, 0, 1, &set, 0, nullptr);
        return set;
    }

    void push(VkCommandBuffer cmd, const Push& p) {
        fn.vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, sizeof(Push), &p);
    }

    // One full-target pass: pipeline, inputs, push block.
    void pass(VkCommandBuffer cmd, Format format, const Target& target, VkPipeline pipeline,
              std::initializer_list<VkImageView> inputs, Push p) {
        VkRenderPassBeginInfo rp{VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO};
        rp.renderPass = passes[format]; rp.framebuffer = target.framebuffer;
        rp.renderArea = {{0, 0}, {target.width, target.height}};
        fn.vkCmdBeginRenderPass(cmd, &rp, VK_SUBPASS_CONTENTS_INLINE);
        fn.vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
        VkViewport vp{0, 0, (float)target.width, (float)target.height, 0, 1};
        VkRect2D sc{{0, 0}, {target.width, target.height}};
        fn.vkCmdSetViewport(cmd, 0, 1, &vp);
        fn.vkCmdSetScissor(cmd, 0, 1, &sc);
        if (bind(cmd, inputs)) {
            const float full[4] = {-1.0f, -1.0f, 1.0f, 1.0f};
            std::memcpy(p.rect, full, sizeof(full));
            p.turn[0] = 1.0f; p.turn[1] = 0.0f;
            push(cmd, p);
            fn.vkCmdDraw(cmd, 4, 1, 0, 0);
        }
        fn.vkCmdEndRenderPass(cmd);
    }
};

Context::Context() : impl(new Impl) {}
Context::~Context() { shutdown(); delete impl; }

bool Context::init(const Device& device, VkRenderPass presentPass, std::string* error) {
    Impl& m = *impl;
    m.dev = device;
    if (!device.device || !device.getDeviceProcAddr) return m.fail(error, "Paradox FX: no device");
#define PFX_LOAD(name) m.fn.name = (PFN_##name)device.getDeviceProcAddr(device.device, #name); \
    if (!m.fn.name) return m.fail(error, "Paradox FX: missing " #name);
    PFX_DEVICE_FUNCS(PFX_LOAD)
#undef PFX_LOAD
    m.quad = m.module(kQuadVert, sizeof(kQuadVert));
    m.upscaleFs = m.module(kUpscaleFrag, sizeof(kUpscaleFrag));
    m.copyFs = m.module(kCopyFrag, sizeof(kCopyFrag));
    m.lumaFs = m.module(kLumaFrag, sizeof(kLumaFrag));
    m.coarseFs = m.module(kCoarseFrag, sizeof(kCoarseFrag));
    m.fineFs = m.module(kFineFrag, sizeof(kFineFrag));
    m.selectFs = m.module(kSelectFrag, sizeof(kSelectFrag));
    m.interpFs = m.module(kInterpolateFrag, sizeof(kInterpolateFrag));
    if (!m.quad || !m.upscaleFs || !m.copyFs || !m.lumaFs || !m.coarseFs || !m.fineFs || !m.selectFs || !m.interpFs)
        return m.fail(error, "Paradox FX: shader modules failed");

    VkDescriptorSetLayoutBinding bindings[kBindings] = {};
    for (uint32_t i = 0; i < kBindings; ++i) {
        bindings[i].binding = i; bindings[i].descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
        bindings[i].descriptorCount = 1; bindings[i].stageFlags = VK_SHADER_STAGE_FRAGMENT_BIT;
    }
    VkDescriptorSetLayoutCreateInfo li{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};
    li.bindingCount = kBindings; li.pBindings = bindings;
    if (m.fn.vkCreateDescriptorSetLayout(device.device, &li, nullptr, &m.setLayout) != VK_SUCCESS)
        return m.fail(error, "Paradox FX: set layout");
    VkPushConstantRange range{VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, sizeof(Push)};
    VkPipelineLayoutCreateInfo pl{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
    pl.setLayoutCount = 1; pl.pSetLayouts = &m.setLayout; pl.pushConstantRangeCount = 1; pl.pPushConstantRanges = &range;
    if (m.fn.vkCreatePipelineLayout(device.device, &pl, nullptr, &m.layout) != VK_SUCCESS)
        return m.fail(error, "Paradox FX: pipeline layout");
    VkSamplerCreateInfo sc{VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO};
    sc.magFilter = sc.minFilter = VK_FILTER_LINEAR;
    sc.addressModeU = sc.addressModeV = sc.addressModeW = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
    sc.maxLod = 0.0f;
    if (m.fn.vkCreateSampler(device.device, &sc, nullptr, &m.linear) != VK_SUCCESS) return m.fail(error, "Paradox FX: sampler");
    for (int f = 0; f < kFormats; ++f)
        if (!(m.passes[f] = m.makePass(kFormat[f]))) return m.fail(error, "Paradox FX: render passes");
    m.upscaleToHistory[0] = m.makePipeline(m.upscaleFs, m.passes[kColor], 0);
    m.upscaleToHistory[1] = m.makePipeline(m.upscaleFs, m.passes[kColor], 1);
    m.luma = m.makePipeline(m.lumaFs, m.passes[kLuma], 0);
    m.half = m.makePipeline(m.lumaFs, m.passes[kLuma], 1);
    m.coarse = m.makePipeline(m.coarseFs, m.passes[kMotion], 0);
    m.fine = m.makePipeline(m.fineFs, m.passes[kMotion], 0);
    m.select = m.makePipeline(m.selectFs, m.passes[kMotion], 0);
    if (!m.upscaleToHistory[0] || !m.upscaleToHistory[1] || !m.luma || !m.half || !m.coarse || !m.fine || !m.select)
        return m.fail(error, "Paradox FX: offscreen pipelines");
    const uint32_t slots = std::max(1u, device.framesInFlight);
    const VkDescriptorPoolSize size{VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, kSetsPerSlot * kBindings};
    for (uint32_t i = 0; i < slots; ++i) {
        VkDescriptorPoolCreateInfo pi{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};
        pi.maxSets = kSetsPerSlot; pi.poolSizeCount = 1; pi.pPoolSizes = &size;
        VkDescriptorPool pool = VK_NULL_HANDLE;
        if (m.fn.vkCreateDescriptorPool(device.device, &pi, nullptr, &pool) != VK_SUCCESS)
            return m.fail(error, "Paradox FX: descriptor pool");
        m.pools.push_back(pool);
    }
    // The port may not have a present pass yet (a minimized window has no swapchain);
    // setPresentPass builds these once it does.
    m.presentPass = presentPass;
    if (presentPass && !m.buildPresentPipelines()) return m.fail(error, "Paradox FX: present pipelines");
    return true;
}

void Context::setPresentPass(VkRenderPass presentPass) {
    if (presentPass == impl->presentPass) return;
    // Before init() the device functions are not loaded: init() builds them from this pass.
    if (!impl->quad) { impl->presentPass = presentPass; return; }
    impl->presentPass = presentPass;
    impl->buildPresentPipelines();
}

void Context::shutdown() {
    Impl& m = *impl;
    if (!m.dev.device || !m.fn.vkDeviceWaitIdle) return;
    m.fn.vkDeviceWaitIdle(m.dev.device);
    m.destroyTargets();
    m.destroyPresentPipelines();
    for (VkPipeline* p : {&m.upscaleToHistory[0], &m.upscaleToHistory[1], &m.luma, &m.half, &m.coarse, &m.fine, &m.select})
        if (*p) { m.fn.vkDestroyPipeline(m.dev.device, *p, nullptr); *p = VK_NULL_HANDLE; }
    for (VkDescriptorPool pool : m.pools) m.fn.vkDestroyDescriptorPool(m.dev.device, pool, nullptr);
    m.pools.clear();
    for (VkRenderPass& p : m.passes) if (p) { m.fn.vkDestroyRenderPass(m.dev.device, p, nullptr); p = VK_NULL_HANDLE; }
    for (VkShaderModule* s : {&m.quad, &m.upscaleFs, &m.copyFs, &m.lumaFs, &m.coarseFs, &m.fineFs, &m.selectFs, &m.interpFs})
        if (*s) { m.fn.vkDestroyShaderModule(m.dev.device, *s, nullptr); *s = VK_NULL_HANDLE; }
    if (m.linear) m.fn.vkDestroySampler(m.dev.device, m.linear, nullptr);
    if (m.layout) m.fn.vkDestroyPipelineLayout(m.dev.device, m.layout, nullptr);
    if (m.setLayout) m.fn.vkDestroyDescriptorSetLayout(m.dev.device, m.setLayout, nullptr);
    m.linear = VK_NULL_HANDLE; m.layout = VK_NULL_HANDLE; m.setLayout = VK_NULL_HANDLE;
    m.dev.device = VK_NULL_HANDLE;
}

void Context::configure(const Settings& settings) {
    Impl& m = *impl;
    const bool wasOn = m.settings.frameGeneration != 0;
    m.settings = settings;
    m.settings.sharpness = std::clamp(settings.sharpness, 0.0f, 1.0f);
    m.settings.maxOutputs = std::clamp(settings.maxOutputs, 1u, 8u);
    if (wasOn != (settings.frameGeneration != 0)) m.havePrevious = false;
    if (m.targetsValid) { m.fn.vkDeviceWaitIdle(m.dev.device); m.destroyTargets(); }  // choice targets follow maxOutputs
}

const Settings& Context::settings() const { return impl->settings; }

void Context::setOutputSize(uint32_t width, uint32_t height) {
    Impl& m = *impl;
    if (width == m.outW && height == m.outH) return;
    m.outW = width; m.outH = height;
    if (m.targetsValid || m.settings.frameGeneration) {
        m.fn.vkDeviceWaitIdle(m.dev.device);
        m.destroyTargets();
    }
}

void Context::setDisplayRate(double hz) { impl->displayHz = hz; }

void Context::beginFrame(VkCommandBuffer cmd, uint32_t slot, const Picture& picture, double gameFrameInterval) {
    Impl& m = *impl;
    m.slot = slot % (uint32_t)m.pools.size();
    m.fn.vkResetDescriptorPool(m.dev.device, m.pools[m.slot], 0);
    m.picture = picture;
    m.outputs = 1;
    m.generatingNow = false;
    if (gameFrameInterval > 0.0) m.frameInterval = gameFrameInterval;
    if (!m.settings.frameGeneration || !m.outW || !m.outH) return;
    if (!m.targetsValid && !m.makeTargets()) return;

    // How many outputs this game frame gets.
    uint32_t want = m.settings.frameGeneration;
    if (want == 1) {
        const double hz = m.displayHz > 1.0 ? m.displayHz : 60.0;
        want = m.frameInterval > 0.0 ? (uint32_t)std::lround(m.frameInterval * hz) : 1u;
    }
    want = std::clamp(want, 1u, m.settings.maxOutputs);

    m.cur ^= 1u;
    const uint32_t cur = m.cur, prev = cur ^ 1u;
    const uint32_t mode = (uint32_t)m.settings.upscaler & 1u;
    Push p{};
    std::memcpy(p.source, picture.uv, sizeof(p.source));
    p.size[0] = (float)picture.width; p.size[1] = (float)picture.height;
    p.size[2] = (float)m.outW; p.size[3] = (float)m.outH;
    p.params[0] = m.settings.sharpness;
    p.params[3] = m.settings.compareSplit;
    m.pass(cmd, kColor, m.color[cur], m.upscaleToHistory[mode], {picture.view}, p);

    Push q{};
    q.source[2] = q.source[3] = 1.0f;
    q.size[0] = (float)m.outW; q.size[1] = (float)m.outH;
    m.pass(cmd, kLuma, m.luma4[cur], m.luma, {m.color[cur].view}, q);
    q.size[0] = (float)m.luma4[cur].width; q.size[1] = (float)m.luma4[cur].height;
    m.pass(cmd, kLuma, m.luma8[cur], m.half, {m.luma4[cur].view}, q);

    // With no previous frame yet, match the frame against itself: zero motion, and a
    // defined field for the next frame's temporal candidate.
    const uint32_t before = m.havePrevious ? prev : cur;
    Push c{};
    c.size[0] = (float)m.luma8[cur].width; c.size[1] = (float)m.luma8[cur].height;
    c.params[2] = 8.0f;  // +-8 px of 1/8 luma = +-64 output px per game frame
    m.pass(cmd, kMotion, m.coarseMotion, m.coarse, {m.luma8[cur].view, m.luma8[before].view}, c);
    Push d{};
    d.size[0] = (float)m.luma4[cur].width; d.size[1] = (float)m.luma4[cur].height;
    const VkImageView lastMotion = m.havePrevious ? m.fineMotion[prev].view : m.coarseMotion.view;
    m.pass(cmd, kMotion, m.fineMotion[cur], m.fine,
           {m.luma4[cur].view, m.luma4[before].view, m.coarseMotion.view, lastMotion}, d);
    m.generatingNow = m.havePrevious && want > 1;
    m.outputs = m.generatingNow ? want : 1u;
    if (m.generatingNow) {
        const uint32_t phases = m.settings.showGeneratedOnly ? m.outputs : m.outputs - 1;
        for (uint32_t k = 0; k < phases; ++k) {
            Push e{};
            e.size[0] = (float)m.luma4[cur].width; e.size[1] = (float)m.luma4[cur].height;
            e.params[1] = k + 1 < m.outputs ? (float)(k + 1) / (float)m.outputs : 0.5f;
            m.pass(cmd, kMotion, m.choice[k], m.select, {m.luma4[prev].view, m.luma4[cur].view, m.fineMotion[cur].view}, e);
        }
    }
    m.havePrevious = true;
}

uint32_t Context::outputCount() const { return impl->outputs; }

void Context::drawOutput(VkCommandBuffer cmd, uint32_t index, const Placement& placement) {
    Impl& m = *impl;
    if (!m.copyOut) return;
    Push p{};
    std::memcpy(p.rect, placement.rect, sizeof(p.rect));
    p.turn[0] = placement.turnCos; p.turn[1] = placement.turnSin;
    p.size[2] = (float)std::max(1u, m.outW); p.size[3] = (float)std::max(1u, m.outH);
    p.params[0] = m.settings.sharpness;
    p.params[3] = m.settings.compareSplit;
    if (!m.settings.frameGeneration || !m.targetsValid) {
        // Direct: upscale the picture straight into the present pass.
        std::memcpy(p.source, m.picture.uv, sizeof(p.source));
        p.size[0] = (float)m.picture.width; p.size[1] = (float)m.picture.height;
        if (!m.outW) { p.size[2] = p.size[0]; p.size[3] = p.size[1]; }
        m.fn.vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, m.upscaleOut[(uint32_t)m.settings.upscaler & 1u]);
        if (!m.bind(cmd, {m.picture.view})) return;
        m.push(cmd, p);
        m.fn.vkCmdDraw(cmd, 4, 1, 0, 0);
        return;
    }
    const uint32_t cur = m.cur, prev = cur ^ 1u;
    p.source[2] = p.source[3] = 1.0f;
    if (m.generatingNow && (index + 1 < m.outputs || m.settings.showGeneratedOnly)) {
        p.params[1] = index + 1 < m.outputs ? (float)(index + 1) / (float)m.outputs : 0.5f;
        m.fn.vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, m.interpOut);
        if (!m.bind(cmd, {m.color[prev].view, m.color[cur].view, m.luma4[prev].view, m.luma4[cur].view, m.choice[index].view}))
            return;
        ++m.generated;
    } else {
        m.fn.vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, m.copyOut);
        if (!m.bind(cmd, {m.color[cur].view})) return;
    }
    m.push(cmd, p);
    m.fn.vkCmdDraw(cmd, 4, 1, 0, 0);
}

uint64_t Context::generatedFrames() const { return impl->generated; }
bool Context::generating() const { return impl->generatingNow; }

} // namespace pfx
