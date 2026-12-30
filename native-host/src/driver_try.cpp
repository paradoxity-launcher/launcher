// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
#include "driver_try.h"
#include "driver_try_shaders.h"

#include <algorithm>
#include <array>
#include <chrono>
#include <cstdio>
#include <cstring>
#include <dlfcn.h>
#include <vector>
#include <vulkan/vulkan.h>

namespace aurora {
namespace {

constexpr uint32_t W = 1920, H = 1056, SQUARE = 32, COLS = W / SQUARE, ROWS = H / SQUARE, LAYERS = 4;
constexpr uint32_t DRAWS = 900, COPIES = 3, MIXED = 211, SIDE = 256, LEVELS = 9;
constexpr uint32_t GRID_X = 16, GRID_Y = 11;
constexpr uint64_t PATIENCE = 4'000'000'000ull;   // a picture that takes longer never comes

struct Fail { const char* why; int code; };
void must(VkResult r, const char* why) { if (r != VK_SUCCESS) throw Fail{r == VK_TIMEOUT ? "stuck" : why, int(r)}; }

#define OF_INSTANCE(X) X(vkEnumeratePhysicalDevices) X(vkGetPhysicalDeviceProperties) X(vkGetPhysicalDeviceQueueFamilyProperties) \
    X(vkGetPhysicalDeviceMemoryProperties) X(vkGetPhysicalDeviceFormatProperties) X(vkCreateDevice) X(vkGetDeviceProcAddr)
#define OF_DEVICE(X) X(vkGetDeviceQueue) X(vkAllocateMemory) X(vkMapMemory) X(vkCreateBuffer) X(vkGetBufferMemoryRequirements) X(vkBindBufferMemory) \
    X(vkCreateImage) X(vkGetImageMemoryRequirements) X(vkBindImageMemory) X(vkCreateImageView) X(vkCreateSampler) X(vkCreateRenderPass) \
    X(vkCreateFramebuffer) X(vkCreateShaderModule) X(vkCreateDescriptorSetLayout) X(vkCreatePipelineLayout) X(vkCreateGraphicsPipelines) \
    X(vkCreateDescriptorPool) X(vkAllocateDescriptorSets) X(vkUpdateDescriptorSets) X(vkCreateCommandPool) X(vkAllocateCommandBuffers) \
    X(vkBeginCommandBuffer) X(vkEndCommandBuffer) X(vkCmdPipelineBarrier) X(vkCmdCopyBufferToImage) X(vkCmdCopyImageToBuffer) \
    X(vkCmdBeginRenderPass) X(vkCmdEndRenderPass) X(vkCmdBindPipeline) X(vkCmdBindVertexBuffers) X(vkCmdBindDescriptorSets) \
    X(vkCmdPushConstants) X(vkCmdDraw) X(vkCreateFence) X(vkResetFences) X(vkWaitForFences) X(vkQueueSubmit) X(vkInvalidateMappedMemoryRanges)

struct Colour { uint8_t r, g, b; };
/** The colours of the picture, 16 x 16 fields. The first row is what the squares use. */
Colour field(uint32_t x, uint32_t y) {
    const uint32_t i = x + y * 16;
    return {uint8_t(i * 97 + 31), uint8_t(i * 57 + 101), uint8_t(i * 151 + 17)};
}
uint32_t seed(uint32_t c, uint32_t r) { return c * 7 + r * 13; }

/** Text for JSON: names come out of the driver. */
std::string quoted(const char* s) {
    std::string out = "\"";
    for (; *s; ++s) if (static_cast<unsigned char>(*s) >= 32) { if (*s == '"' || *s == '\\') out += '\\'; out += *s; }
    return out + "\"";
}

class Trial {
public:
    explicit Trial(PFN_vkGetInstanceProcAddr find) : find_(find) {}

    std::string run(float seconds) {
        open();
        make();
        uint32_t wrong = known();
        const auto speed = work(seconds);
        const std::string grid = seen();
        wrong += known();                                  // once more, now that it was hot
        char out[256];
        std::snprintf(out, sizeof out, "{\"ok\":true,\"right\":%s,\"wrong\":%u,\"fps\":%.2f,\"low\":%.2f,\"api\":\"%u.%u.%u\",",
                      wrong == 0 ? "true" : "false", wrong, speed[0], speed[1],
                      VK_API_VERSION_MAJOR(about_.apiVersion), VK_API_VERSION_MINOR(about_.apiVersion), VK_API_VERSION_PATCH(about_.apiVersion));
        return std::string(out) + "\"gpu\":" + quoted(about_.deviceName) + ",\"driver\":" + quoted(maker_.driverName) + ",\"info\":" + quoted(maker_.driverInfo) + ",\"grid\":\"" + grid + "\"}";
    }

private:
    struct Held { VkBuffer it = VK_NULL_HANDLE; VkDeviceMemory memory = VK_NULL_HANDLE; uint8_t* at = nullptr; };
    struct Frame { VkCommandBuffer commands; VkFence done; };

    PFN_vkGetInstanceProcAddr find_;
#define DECLARE(name) PFN_##name name = nullptr;
    OF_INSTANCE(DECLARE)
    OF_DEVICE(DECLARE)
#undef DECLARE
    VkPhysicalDevice phone_ = VK_NULL_HANDLE;
    VkPhysicalDeviceProperties about_{};
    VkPhysicalDeviceDriverProperties maker_{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DRIVER_PROPERTIES};
    VkPhysicalDeviceMemoryProperties memory_{};
    VkDevice dev_ = VK_NULL_HANDLE;
    VkQueue queue_ = VK_NULL_HANDLE;
    uint32_t family_ = 0;
    Held shapes_, back_;
    VkImage picture_ = VK_NULL_HANDLE, after_ = VK_NULL_HANDLE;
    VkRenderPass pass_ = VK_NULL_HANDLE, scene_ = VK_NULL_HANDLE, post_ = VK_NULL_HANDLE;   // to look at it, to go on with it, over it
    VkFramebuffer target_ = VK_NULL_HANDLE, over_target_ = VK_NULL_HANDLE;
    VkPipelineLayout layout_ = VK_NULL_HANDLE;
    VkDescriptorSet colours_ = VK_NULL_HANDLE, drawn_ = VK_NULL_HANDLE;
    VkPipeline solid_ = VK_NULL_HANDLE, see_ = VK_NULL_HANDLE, busy_ = VK_NULL_HANDLE, glow_ = VK_NULL_HANDLE;
    std::array<Frame, 2> frames_{};
    uint32_t squares_ = 0, over_ = 0;
    static constexpr VkDeviceSize CUBE_AT = 256, SQUARES_AT = 4096;

    void open() {
        auto create = reinterpret_cast<PFN_vkCreateInstance>(find_(nullptr, "vkCreateInstance"));
        if (!create) throw Fail{"instance", 0};
        VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};
        app.pApplicationName = "Driver test"; app.apiVersion = VK_API_VERSION_1_1;
        VkInstanceCreateInfo ici{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};
        ici.pApplicationInfo = &app;
        VkInstance inst = VK_NULL_HANDLE;
        must(create(&ici, nullptr, &inst), "instance");
#define LOAD(name) name = reinterpret_cast<PFN_##name>(find_(inst, #name)); if (!name) throw Fail{"instance", 0};
        OF_INSTANCE(LOAD)
#undef LOAD
        uint32_t n = 1;
        const VkResult found = vkEnumeratePhysicalDevices(inst, &n, &phone_);
        if ((found != VK_SUCCESS && found != VK_INCOMPLETE) || n == 0) throw Fail{"device", int(found)};
        vkGetPhysicalDeviceProperties(phone_, &about_);
        if (about_.apiVersion >= VK_API_VERSION_1_2) {
            if (auto more = reinterpret_cast<PFN_vkGetPhysicalDeviceProperties2>(find_(inst, "vkGetPhysicalDeviceProperties2"))) {
                VkPhysicalDeviceProperties2 all{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2};
                all.pNext = &maker_;
                more(phone_, &all);
            }
        }
        vkGetPhysicalDeviceMemoryProperties(phone_, &memory_);
        std::vector<VkQueueFamilyProperties> families(16);
        n = 16; vkGetPhysicalDeviceQueueFamilyProperties(phone_, &n, families.data());
        for (family_ = 0; family_ < n && !(families[family_].queueFlags & VK_QUEUE_GRAPHICS_BIT);) ++family_;
        if (family_ >= n) throw Fail{"device", 0};
        const float one = 1.f;
        VkDeviceQueueCreateInfo q{VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO};
        q.queueFamilyIndex = family_; q.queueCount = 1; q.pQueuePriorities = &one;
        VkDeviceCreateInfo dci{VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO};
        dci.queueCreateInfoCount = 1; dci.pQueueCreateInfos = &q;
        must(vkCreateDevice(phone_, &dci, nullptr, &dev_), "device");
#define LOAD(name) name = reinterpret_cast<PFN_##name>(vkGetDeviceProcAddr(dev_, #name)); if (!name) throw Fail{"device", 0};
        OF_DEVICE(LOAD)
#undef LOAD
        vkGetDeviceQueue(dev_, family_, 0, &queue_);
    }

    uint32_t kind(uint32_t fits, VkMemoryPropertyFlags want, VkMemoryPropertyFlags nice = 0) {
        for (const VkMemoryPropertyFlags flags : {want | nice, want})
            for (uint32_t i = 0; i < memory_.memoryTypeCount; ++i)
                if ((fits >> i & 1) && (memory_.memoryTypes[i].propertyFlags & flags) == flags) return i;
        throw Fail{"memory", 0};
    }

    VkDeviceMemory give(const VkMemoryRequirements& need, uint32_t type) {
        VkMemoryAllocateInfo mai{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
        mai.allocationSize = need.size; mai.memoryTypeIndex = type;
        VkDeviceMemory m = VK_NULL_HANDLE;
        must(vkAllocateMemory(dev_, &mai, nullptr, &m), "memory");
        return m;
    }

    Held buffer(VkDeviceSize size, VkBufferUsageFlags use, VkMemoryPropertyFlags nice = 0) {
        Held b;
        VkBufferCreateInfo bci{VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO};
        bci.size = size; bci.usage = use;
        must(vkCreateBuffer(dev_, &bci, nullptr, &b.it), "memory");
        VkMemoryRequirements need; vkGetBufferMemoryRequirements(dev_, b.it, &need);
        b.memory = give(need, kind(need.memoryTypeBits, VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT, nice));
        must(vkBindBufferMemory(dev_, b.it, b.memory, 0), "memory");
        must(vkMapMemory(dev_, b.memory, 0, VK_WHOLE_SIZE, 0, reinterpret_cast<void**>(&b.at)), "memory");
        return b;
    }

    VkImage image(uint32_t w, uint32_t h, uint32_t levels, VkFormat format, VkImageUsageFlags use) {
        VkImageCreateInfo ici{VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO};
        ici.imageType = VK_IMAGE_TYPE_2D; ici.format = format; ici.extent = {w, h, 1}; ici.mipLevels = levels; ici.arrayLayers = 1;
        ici.samples = VK_SAMPLE_COUNT_1_BIT; ici.tiling = VK_IMAGE_TILING_OPTIMAL; ici.usage = use;
        VkImage img = VK_NULL_HANDLE;
        must(vkCreateImage(dev_, &ici, nullptr, &img), "memory");
        VkMemoryRequirements need; vkGetImageMemoryRequirements(dev_, img, &need);
        must(vkBindImageMemory(dev_, img, give(need, kind(need.memoryTypeBits, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT)), 0), "memory");
        return img;
    }

    VkImageView view(VkImage img, VkFormat format, VkImageAspectFlags part, uint32_t levels = 1) {
        VkImageViewCreateInfo vci{VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};
        vci.image = img; vci.viewType = VK_IMAGE_VIEW_TYPE_2D; vci.format = format; vci.subresourceRange = {part, 0, levels, 0, 1};
        VkImageView v = VK_NULL_HANDLE;
        must(vkCreateImageView(dev_, &vci, nullptr, &v), "memory");
        return v;
    }

    VkCommandBuffer begin(Frame& f) {
        must(vkWaitForFences(dev_, 1, &f.done, VK_TRUE, PATIENCE), "draw");
        must(vkResetFences(dev_, 1, &f.done), "draw");
        VkCommandBufferBeginInfo cbi{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
        cbi.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
        must(vkBeginCommandBuffer(f.commands, &cbi), "draw");
        return f.commands;
    }

    void send(Frame& f, bool wait) {
        must(vkEndCommandBuffer(f.commands), "draw");
        VkSubmitInfo si{VK_STRUCTURE_TYPE_SUBMIT_INFO};
        si.commandBufferCount = 1; si.pCommandBuffers = &f.commands;
        must(vkQueueSubmit(queue_, 1, &si, f.done), "draw");
        if (wait) must(vkWaitForFences(dev_, 1, &f.done, VK_TRUE, PATIENCE), "draw");
    }

    VkPipeline pipeline(const uint32_t* vert, size_t vert_size, const uint32_t* frag, size_t frag_size, bool cubes, bool see, bool whole = false) {
        std::array<VkPipelineShaderStageCreateInfo, 2> stages{};
        const std::pair<const uint32_t*, size_t> code[2] = {{vert, vert_size}, {frag, frag_size}};
        for (int i = 0; i < 2; ++i) {
            VkShaderModuleCreateInfo smi{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};
            smi.pCode = code[i].first; smi.codeSize = code[i].second;
            stages[i].sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO;
            stages[i].stage = i == 0 ? VK_SHADER_STAGE_VERTEX_BIT : VK_SHADER_STAGE_FRAGMENT_BIT;
            stages[i].pName = "main";
            must(vkCreateShaderModule(dev_, &smi, nullptr, &stages[i].module), "pipeline");
        }
        const VkVertexInputBindingDescription flat_in[2] = {{0, 8, VK_VERTEX_INPUT_RATE_VERTEX}, {1, 16, VK_VERTEX_INPUT_RATE_INSTANCE}};
        const VkVertexInputAttributeDescription flat_at[2] = {{0, 0, VK_FORMAT_R32G32_SFLOAT, 0}, {1, 1, VK_FORMAT_R32G32B32A32_UINT, 0}};
        const VkVertexInputBindingDescription cube_in[1] = {{0, 24, VK_VERTEX_INPUT_RATE_VERTEX}};
        const VkVertexInputAttributeDescription cube_at[2] = {{0, 0, VK_FORMAT_R32G32B32_SFLOAT, 0}, {1, 0, VK_FORMAT_R32G32B32_SFLOAT, 12}};
        VkPipelineVertexInputStateCreateInfo vi{VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO};
        vi.vertexBindingDescriptionCount = cubes ? 1 : 2; vi.pVertexBindingDescriptions = cubes ? cube_in : flat_in;
        vi.vertexAttributeDescriptionCount = 2; vi.pVertexAttributeDescriptions = cubes ? cube_at : flat_at;
        if (whole) vi.vertexBindingDescriptionCount = vi.vertexAttributeDescriptionCount = 0;
        VkPipelineInputAssemblyStateCreateInfo ia{VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO};
        ia.topology = VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;
        const VkViewport vp{0, 0, float(W), float(H), 0, 1}; const VkRect2D all{{0, 0}, {W, H}};
        VkPipelineViewportStateCreateInfo vs{VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO};
        vs.viewportCount = 1; vs.pViewports = &vp; vs.scissorCount = 1; vs.pScissors = &all;
        VkPipelineRasterizationStateCreateInfo rs{VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO};
        rs.polygonMode = VK_POLYGON_MODE_FILL; rs.cullMode = VK_CULL_MODE_NONE; rs.lineWidth = 1.f;
        VkPipelineMultisampleStateCreateInfo ms{VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO};
        ms.rasterizationSamples = VK_SAMPLE_COUNT_1_BIT;
        VkPipelineDepthStencilStateCreateInfo ds{VK_STRUCTURE_TYPE_PIPELINE_DEPTH_STENCIL_STATE_CREATE_INFO};
        ds.depthTestEnable = VK_TRUE; ds.depthWriteEnable = !see; ds.depthCompareOp = see ? VK_COMPARE_OP_ALWAYS : VK_COMPARE_OP_LESS;
        VkPipelineColorBlendAttachmentState mix{};
        mix.colorWriteMask = 0xf; mix.blendEnable = see;
        mix.srcColorBlendFactor = VK_BLEND_FACTOR_SRC_ALPHA; mix.dstColorBlendFactor = VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
        mix.srcAlphaBlendFactor = VK_BLEND_FACTOR_ONE; mix.dstAlphaBlendFactor = VK_BLEND_FACTOR_ZERO;
        VkPipelineColorBlendStateCreateInfo cb{VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO};
        cb.attachmentCount = 1; cb.pAttachments = &mix;
        VkGraphicsPipelineCreateInfo gpi{VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO};
        gpi.stageCount = 2; gpi.pStages = stages.data(); gpi.pVertexInputState = &vi; gpi.pInputAssemblyState = &ia; gpi.pViewportState = &vs;
        gpi.pRasterizationState = &rs; gpi.pMultisampleState = &ms; gpi.pDepthStencilState = &ds; gpi.pColorBlendState = &cb;
        gpi.layout = layout_; gpi.renderPass = whole ? post_ : pass_;
        if (whole) gpi.pDepthStencilState = nullptr;
        VkPipeline p = VK_NULL_HANDLE;
        must(vkCreateGraphicsPipelines(dev_, VK_NULL_HANDLE, 1, &gpi, nullptr, &p), "pipeline");
        return p;
    }

    void make() {
        VkCommandPoolCreateInfo cpi{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
        cpi.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT; cpi.queueFamilyIndex = family_;
        VkCommandPool pool = VK_NULL_HANDLE;
        must(vkCreateCommandPool(dev_, &cpi, nullptr, &pool), "device");
        for (auto& f : frames_) {
            VkCommandBufferAllocateInfo cai{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
            cai.commandPool = pool; cai.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY; cai.commandBufferCount = 1;
            must(vkAllocateCommandBuffers(dev_, &cai, &f.commands), "device");
            VkFenceCreateInfo fi{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
            fi.flags = VK_FENCE_CREATE_SIGNALED_BIT;
            must(vkCreateFence(dev_, &fi, nullptr, &f.done), "device");
        }
        shape();
        const VkImageView colours = paint();

        // Where it draws: a picture and its depth.
        VkFormat depth = VK_FORMAT_D16_UNORM;
        for (const VkFormat f : {VK_FORMAT_D32_SFLOAT, VK_FORMAT_X8_D24_UNORM_PACK32}) {
            VkFormatProperties fp; vkGetPhysicalDeviceFormatProperties(phone_, f, &fp);
            if (fp.optimalTilingFeatures & VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT) { depth = f; break; }
        }
        const VkImageUsageFlags use = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
        picture_ = image(W, H, 1, VK_FORMAT_R8G8B8A8_UNORM, use | VK_IMAGE_USAGE_SAMPLED_BIT);
        after_ = image(W, H, 1, VK_FORMAT_R8G8B8A8_UNORM, use);
        const VkImageView after = view(after_, VK_FORMAT_R8G8B8A8_UNORM, VK_IMAGE_ASPECT_COLOR_BIT);
        const VkImageView views[2] = {view(picture_, VK_FORMAT_R8G8B8A8_UNORM, VK_IMAGE_ASPECT_COLOR_BIT),
            view(image(W, H, 1, depth, VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT), depth, VK_IMAGE_ASPECT_DEPTH_BIT)};
        VkAttachmentDescription at[2]{};
        for (auto& a : at) {
            a.samples = VK_SAMPLE_COUNT_1_BIT; a.loadOp = VK_ATTACHMENT_LOAD_OP_CLEAR; a.storeOp = VK_ATTACHMENT_STORE_OP_DONT_CARE;
            a.stencilLoadOp = VK_ATTACHMENT_LOAD_OP_DONT_CARE; a.stencilStoreOp = VK_ATTACHMENT_STORE_OP_DONT_CARE; a.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        }
        at[0].format = VK_FORMAT_R8G8B8A8_UNORM; at[0].storeOp = VK_ATTACHMENT_STORE_OP_STORE; at[0].finalLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
        at[1].format = depth; at[1].finalLayout = VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
        const VkAttachmentReference colour_ref{0, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL}, depth_ref{1, VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL};
        VkSubpassDescription sub{};
        sub.pipelineBindPoint = VK_PIPELINE_BIND_POINT_GRAPHICS; sub.colorAttachmentCount = 1; sub.pColorAttachments = &colour_ref; sub.pDepthStencilAttachment = &depth_ref;
        const VkPipelineStageFlags drawing = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
        const VkAccessFlags written = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
        VkSubpassDependency deps[2] = {
            {VK_SUBPASS_EXTERNAL, 0, drawing | VK_PIPELINE_STAGE_TRANSFER_BIT, drawing, written, written | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT, 0},
            {0, VK_SUBPASS_EXTERNAL, VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT, VK_ACCESS_TRANSFER_READ_BIT, 0}};
        VkRenderPassCreateInfo rpi{VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO};
        rpi.attachmentCount = 2; rpi.pAttachments = at; rpi.subpassCount = 1; rpi.pSubpasses = &sub; rpi.dependencyCount = 2; rpi.pDependencies = deps;
        must(vkCreateRenderPass(dev_, &rpi, nullptr, &pass_), "pipeline");
        VkFramebufferCreateInfo fbi{VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO};
        fbi.renderPass = pass_; fbi.attachmentCount = 2; fbi.pAttachments = views; fbi.width = W; fbi.height = H; fbi.layers = 1;
        must(vkCreateFramebuffer(dev_, &fbi, nullptr, &target_), "pipeline");
        // The same again, but the next pass reads the picture. Both fit the same target.
        at[0].finalLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        deps[1].dstStageMask = VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT; deps[1].dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
        must(vkCreateRenderPass(dev_, &rpi, nullptr, &scene_), "pipeline");
        // The pass over the whole picture has no depth.
        at[0].finalLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL; at[0].loadOp = VK_ATTACHMENT_LOAD_OP_DONT_CARE;
        deps[0].srcStageMask = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT; deps[0].dstStageMask = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
        deps[0].srcAccessMask = deps[0].dstAccessMask = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
        deps[1].dstStageMask = VK_PIPELINE_STAGE_TRANSFER_BIT; deps[1].dstAccessMask = VK_ACCESS_TRANSFER_READ_BIT;
        sub.pDepthStencilAttachment = nullptr; rpi.attachmentCount = 1;
        must(vkCreateRenderPass(dev_, &rpi, nullptr, &post_), "pipeline");
        fbi.renderPass = post_; fbi.attachmentCount = 1; fbi.pAttachments = &after;
        must(vkCreateFramebuffer(dev_, &fbi, nullptr, &over_target_), "pipeline");

        // What the shaders see: one texture and a few numbers.
        VkDescriptorSetLayoutBinding slot{0, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK_SHADER_STAGE_FRAGMENT_BIT, nullptr};
        VkDescriptorSetLayoutCreateInfo sli{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};
        sli.bindingCount = 1; sli.pBindings = &slot;
        VkDescriptorSetLayout set = VK_NULL_HANDLE;
        must(vkCreateDescriptorSetLayout(dev_, &sli, nullptr, &set), "pipeline");
        const VkPushConstantRange push{VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, 16};
        VkPipelineLayoutCreateInfo pli{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
        pli.setLayoutCount = 1; pli.pSetLayouts = &set; pli.pushConstantRangeCount = 1; pli.pPushConstantRanges = &push;
        must(vkCreatePipelineLayout(dev_, &pli, nullptr, &layout_), "pipeline");
        const VkDescriptorPoolSize size{VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 2};
        VkDescriptorPoolCreateInfo dpi{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};
        dpi.maxSets = 2; dpi.poolSizeCount = 1; dpi.pPoolSizes = &size;
        VkDescriptorPool sets = VK_NULL_HANDLE;
        must(vkCreateDescriptorPool(dev_, &dpi, nullptr, &sets), "pipeline");
        VkDescriptorSetAllocateInfo dai{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};
        dai.descriptorPool = sets; dai.descriptorSetCount = 1; dai.pSetLayouts = &set;
        must(vkAllocateDescriptorSets(dev_, &dai, &colours_), "pipeline");
        must(vkAllocateDescriptorSets(dev_, &dai, &drawn_), "pipeline");
        VkSamplerCreateInfo sai{VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO};
        sai.magFilter = sai.minFilter = VK_FILTER_LINEAR; sai.mipmapMode = VK_SAMPLER_MIPMAP_MODE_LINEAR; sai.maxLod = float(LEVELS);
        VkDescriptorImageInfo dii{VK_NULL_HANDLE, colours, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
        must(vkCreateSampler(dev_, &sai, nullptr, &dii.sampler), "pipeline");
        VkWriteDescriptorSet put{VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET};
        put.dstSet = colours_; put.descriptorCount = 1; put.descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER; put.pImageInfo = &dii;
        vkUpdateDescriptorSets(dev_, 1, &put, 0, nullptr);
        dii.imageView = views[0]; put.dstSet = drawn_;
        vkUpdateDescriptorSets(dev_, 1, &put, 0, nullptr);

        solid_ = pipeline(k_known_vert, sizeof k_known_vert, k_known_frag, sizeof k_known_frag, false, false);
        see_ = pipeline(k_known_vert, sizeof k_known_vert, k_known_frag, sizeof k_known_frag, false, true);
        busy_ = pipeline(k_work_vert, sizeof k_work_vert, k_work_frag, sizeof k_work_frag, true, false);
        glow_ = pipeline(k_post_vert, sizeof k_post_vert, k_post_frag, sizeof k_post_frag, false, false, true);
    }

    /** The corners of a square and of a cube, and where every square of the known picture is. */
    void shape() {
        shapes_ = buffer(SQUARES_AT + VkDeviceSize(COLS) * ROWS * (LAYERS + 1) * 16, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
        const float corners[12] = {0, 0, 1, 0, 0, 1, 0, 1, 1, 0, 1, 1};
        std::memcpy(shapes_.at, corners, sizeof corners);
        auto* cube = reinterpret_cast<float*>(shapes_.at + CUBE_AT);
        for (int side = 0; side < 6; ++side) {
            const int along = side / 2; const float way = side % 2 ? 1.f : -1.f;
            for (int c = 0; c < 6; ++c) {
                float p[3], n[3] = {0, 0, 0};
                p[along] = way * 0.5f; p[(along + 1) % 3] = corners[c * 2] - 0.5f; p[(along + 2) % 3] = corners[c * 2 + 1] - 0.5f; n[along] = way;
                std::memcpy(cube, p, 12); std::memcpy(cube + 3, n, 12); cube += 6;
            }
        }
        auto* square = reinterpret_cast<uint32_t*>(shapes_.at + SQUARES_AT);
        const auto put = [&](uint32_t c, uint32_t r, uint32_t layer, uint32_t colour) { const uint32_t v[4] = {c, r, layer, colour}; std::memcpy(square, v, 16); square += 4; };
        for (uint32_t turn = 0; turn < LAYERS; ++turn)
            for (uint32_t r = 0; r < ROWS; ++r)
                for (uint32_t c = 0; c < COLS; ++c) { const uint32_t layer = (turn + seed(c, r)) % LAYERS; put(c, r, layer, (seed(c, r) + layer * 5) % 16); ++squares_; }
        for (uint32_t r = 0; r < ROWS; ++r)
            for (uint32_t c = 0; c < COLS; ++c) if ((c + r) % 2) { put(c, r, 0, (seed(c, r) + 3) % 16); ++over_; }
    }

    /** The texture, with all its smaller versions. */
    VkImageView paint() {
        VkDeviceSize size = 0;
        for (uint32_t l = 0; l < LEVELS; ++l) size += VkDeviceSize(SIDE >> l) * (SIDE >> l) * 4;
        const Held up = buffer(size, VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
        const VkImage img = image(SIDE, SIDE, LEVELS, VK_FORMAT_R8G8B8A8_UNORM, VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT);
        std::vector<VkBufferImageCopy> parts;
        std::vector<uint8_t> above, now(size_t(SIDE) * SIDE * 4);
        for (uint32_t y = 0; y < SIDE; ++y) for (uint32_t x = 0; x < SIDE; ++x) {
            const Colour c = field(x / 16, y / 16); const uint8_t v[4] = {c.r, c.g, c.b, 255};
            std::memcpy(&now[(size_t(y) * SIDE + x) * 4], v, 4);
        }
        VkDeviceSize at = 0;
        for (uint32_t l = 0, s = SIDE; l < LEVELS; ++l, s /= 2) {
            if (l > 0) {
                above.swap(now); now.assign(size_t(s) * s * 4, 0);
                for (uint32_t y = 0; y < s; ++y) for (uint32_t x = 0; x < s; ++x) for (uint32_t k = 0; k < 4; ++k) {
                    const size_t from = (size_t(y) * 2 * s * 2 + x * 2) * 4 + k, line = size_t(s) * 2 * 4;
                    now[(size_t(y) * s + x) * 4 + k] = uint8_t((above[from] + above[from + 4] + above[from + line] + above[from + line + 4] + 2) / 4);
                }
            }
            std::memcpy(up.at + at, now.data(), now.size());
            VkBufferImageCopy p{}; p.bufferOffset = at; p.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, l, 0, 1}; p.imageExtent = {s, s, 1};
            parts.push_back(p); at += now.size();
        }
        const VkCommandBuffer cmd = begin(frames_[0]);
        VkImageMemoryBarrier b{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};
        b.image = img; b.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, LEVELS, 0, 1}; b.srcQueueFamilyIndex = b.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        b.oldLayout = VK_IMAGE_LAYOUT_UNDEFINED; b.newLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL; b.dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 0, nullptr, 0, nullptr, 1, &b);
        vkCmdCopyBufferToImage(cmd, up.it, img, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, uint32_t(parts.size()), parts.data());
        b.oldLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL; b.newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        b.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT; b.dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, 0, 0, nullptr, 0, nullptr, 1, &b);
        send(frames_[0], true);
        back_ = buffer(VkDeviceSize(W) * H * 4, VK_BUFFER_USAGE_TRANSFER_DST_BIT, VK_MEMORY_PROPERTY_HOST_CACHED_BIT);
        return view(img, VK_FORMAT_R8G8B8A8_UNORM, VK_IMAGE_ASPECT_COLOR_BIT, LEVELS);
    }

    void start(VkCommandBuffer cmd, VkRenderPass pass) {
        VkClearValue clear[2]{}; clear[0].color = {{0.02f, 0.03f, 0.05f, 1.f}}; clear[1].depthStencil = {1.f, 0};
        VkRenderPassBeginInfo rbi{VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO};
        rbi.renderPass = pass; rbi.framebuffer = pass == post_ ? over_target_ : target_; rbi.renderArea = {{0, 0}, {W, H}}; rbi.clearValueCount = 2; rbi.pClearValues = clear;
        vkCmdBeginRenderPass(cmd, &rbi, VK_SUBPASS_CONTENTS_INLINE);
        vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, layout_, 0, 1, pass == post_ ? &drawn_ : &colours_, 0, nullptr);
    }

    void say(VkCommandBuffer cmd, float a, float b) {
        const float v[4] = {a, b, 0, 0};
        vkCmdPushConstants(cmd, layout_, VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, 16, v);
    }

    /** Ends the picture and brings it back to where the processor can look at it. */
    void fetch(Frame& f, VkImage from) {
        vkCmdEndRenderPass(f.commands);
        VkBufferImageCopy p{}; p.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1}; p.imageExtent = {W, H, 1};
        vkCmdCopyImageToBuffer(f.commands, from, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, back_.it, 1, &p);
        VkBufferMemoryBarrier b{VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER};
        b.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT; b.dstAccessMask = VK_ACCESS_HOST_READ_BIT; b.srcQueueFamilyIndex = b.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        b.buffer = back_.it; b.size = VK_WHOLE_SIZE;
        vkCmdPipelineBarrier(f.commands, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_HOST_BIT, 0, 0, nullptr, 1, &b, 0, nullptr);
        send(f, true);
        VkMappedMemoryRange r{VK_STRUCTURE_TYPE_MAPPED_MEMORY_RANGE}; r.memory = back_.memory; r.size = VK_WHOLE_SIZE;
        must(vkInvalidateMappedMemoryRanges(dev_, 1, &r), "draw");
    }

    /** Draws the picture everybody knows. Returns how many of its squares came out wrong. */
    uint32_t known() {
        Frame& f = frames_[0];
        must(vkWaitForFences(dev_, 1, &frames_[1].done, VK_TRUE, PATIENCE), "draw");
        const VkCommandBuffer cmd = begin(f);
        start(cmd, pass_);
        const VkBuffer from[2] = {shapes_.it, shapes_.it}; const VkDeviceSize at[2] = {0, SQUARES_AT};
        vkCmdBindVertexBuffers(cmd, 0, 2, from, at);
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, solid_); say(cmd, 1.f, 0); vkCmdDraw(cmd, 6, squares_, 0, 0);
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, see_); say(cmd, 0.5f, 0); vkCmdDraw(cmd, 6, over_, 0, squares_);
        fetch(f, picture_);
        uint32_t wrong = 0;
        for (uint32_t r = 0; r < ROWS; ++r) for (uint32_t c = 0; c < COLS; ++c) {
            const Colour under = field(seed(c, r) % 16, 0), over = field((seed(c, r) + 3) % 16, 0);
            int want[3] = {under.r, under.g, under.b};
            if ((c + r) % 2) { want[0] = (want[0] + over.r) / 2; want[1] = (want[1] + over.g) / 2; want[2] = (want[2] + over.b) / 2; }
            bool right = true;
            for (uint32_t y = 3; right && y < SQUARE - 3; ++y) for (uint32_t x = 3; right && x < SQUARE - 3; ++x) {
                const uint8_t* p = back_.at + (size_t(r * SQUARE + y) * W + c * SQUARE + x) * 4;
                for (int k = 0; k < 3; ++k) if (std::abs(int(p[k]) - want[k]) > 3) right = false;
            }
            if (!right) ++wrong;
        }
        return wrong;
    }

    /** The scene and the pass over it, which stays open. */
    void scene(VkCommandBuffer cmd, float time) {
        start(cmd, scene_);
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, busy_);
        const VkDeviceSize at = CUBE_AT;
        vkCmdBindVertexBuffers(cmd, 0, 1, &shapes_.it, &at);
        for (uint32_t d = 0; d < DRAWS; ++d) { say(cmd, time, float(d * MIXED % DRAWS)); vkCmdDraw(cmd, 36, COPIES, 0, 0); }
        vkCmdEndRenderPass(cmd);
        start(cmd, post_);
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, glow_);
        vkCmdDraw(cmd, 3, 1, 0, 0);
    }

    /** Pictures a second on average, and what the slowest twentieth of them would make. */
    std::array<double, 2> work(float seconds) {
        using clock = std::chrono::steady_clock;
        const auto since = [](clock::time_point t) { return std::chrono::duration<double>(clock::now() - t).count(); };
        std::vector<double> took;
        const auto began = clock::now(); auto counted = began, last = began; bool warm = false;
        for (uint32_t n = 0;; ++n) {
            Frame& f = frames_[n % 2];
            const VkCommandBuffer cmd = begin(f);           // waits for the picture before the last one
            const double all = since(began);
            if (warm) took.push_back(since(last));
            last = clock::now();
            if (!warm && all > 0.6 && n > 6) { warm = true; counted = clock::now(); }   // the chip needs a moment to speed up
            scene(cmd, float(n) * 0.016f);
            vkCmdEndRenderPass(cmd);
            send(f, false);
            if (warm && since(counted) > seconds && took.size() >= 8) break;
        }
        for (auto& f : frames_) must(vkWaitForFences(dev_, 1, &f.done, VK_TRUE, PATIENCE), "draw");
        double sum = 0; for (const double t : took) sum += t;
        std::sort(took.begin(), took.end());
        return {double(took.size()) / sum, 1.0 / std::max(took[took.size() * 95 / 100], 1e-6)};
    }

    /** One fixed moment of the scene as 16 x 11 average colours: drivers can be compared with each other. */
    std::string seen() {
        Frame& f = frames_[0];
        scene(begin(f), 1.f);
        fetch(f, after_);
        std::string out;
        const uint32_t w = W / GRID_X, h = H / GRID_Y;
        for (uint32_t gy = 0; gy < GRID_Y; ++gy) for (uint32_t gx = 0; gx < GRID_X; ++gx) {
            uint64_t sum[3] = {0, 0, 0};
            for (uint32_t y = gy * h; y < (gy + 1) * h; ++y) for (uint32_t x = gx * w; x < (gx + 1) * w; ++x)
                for (int k = 0; k < 3; ++k) sum[k] += back_.at[(size_t(y) * W + x) * 4 + k];
            char hex[8]; std::snprintf(hex, sizeof hex, "%02x%02x%02x", unsigned(sum[0] / (w * h)), unsigned(sum[1] / (w * h)), unsigned(sum[2] / (w * h)));
            out += hex;
        }
        return out;
    }
};

}  // namespace

std::string try_driver(const DriverLaunchConfig& cfg, float seconds) {
    const DriverLoadResult got = initialize_gpu_driver(cfg);
    const auto fail = [](const char* why, int code) { return std::string("{\"ok\":false,\"why\":\"") + why + "\",\"code\":" + std::to_string(code) + "}"; };
    if (!got.vulkan_handle || (!cfg.driver_dir.empty() && !got.loaded_custom)) return fail("load", 0);
    const auto find = reinterpret_cast<PFN_vkGetInstanceProcAddr>(dlsym(got.vulkan_handle, "vkGetInstanceProcAddr"));
    if (!find) return fail("load", 0);
    try { return Trial(find).run(std::clamp(seconds, 0.2f, 20.f)); } catch (const Fail& f) { return fail(f.why, f.code); }
}

}  // namespace aurora
