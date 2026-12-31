// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
// Paradox FX: upscaling and frame generation for Paradoxity Launcher ports.
//
// Original work for the Paradoxity Launcher SDK. Any Vulkan 1.1 port can link it: it
// loads its own device entry points, owns its images and pipelines, and draws into
// the port's own present render pass.
//
// Per game frame, with the port's picture finished in a sampled image:
//   fx.beginFrame(cmd, slot, picture, interval)  // outside a render pass
//   for (k = 0; k < fx.outputCount(); ++k) {
//       acquire a swapchain image, begin the present pass,
//       fx.drawOutput(cmd_k, k, placement)    // inside it
//       end the pass, submit, present
//   }
// outputCount() is 1 unless frame generation is on: then the frames before the last
// are generated between the previous game frame and this one, and the last is this
// game frame. Presenting them back to back with FIFO paces them at the display rate.
//
// Upscaler ("Crisp"): Catmull-Rom reconstruction from five bilinear taps, an
// edge-coherence pass that smooths stair-steps along straight edges, clamping to the
// nearest four texels (no halos) and an unsharp term against bilinear. A tent filter
// replaces it when the picture is larger than the output (supersampling).
//
// Frame generation ("Motion"): block motion is estimated on the GPU between the last
// two game frames on a luma pyramid (1/4 and 1/8 of the output): a coarse grid search,
// then per 16-pixel block a choice among neighbouring coarse vectors, zero and the
// previous frame's vector, refined by a pixel. Each generated pixel picks, among its
// four nearest block vectors and zero, the one whose two endpoints agree best, and
// blends the two frames along it. Where no vector agrees (occlusions, cuts) it shows
// the nearer real frame instead of a double image. Static pixels (HUD) keep zero
// motion, so overlays stay sharp.
#pragma once
#include <cstdint>
#include <string>
#ifndef VK_NO_PROTOTYPES
#define VK_NO_PROTOTYPES  // ports load Vulkan at run time (the launcher picks the driver)
#endif
#include <vulkan/vulkan.h>

namespace pfx {

enum class Upscaler : uint32_t {
    Bilinear = 0,  // cheapest: one tap
    Crisp = 1,     // reconstruction + edge smoothing + sharpening (11 taps)
};

struct Settings {
    Upscaler upscaler = Upscaler::Crisp;
    float sharpness = 0.35f;      // 0..1, Crisp only
    // Frame generation: 0 off; 1 match the display (outputs = display Hz / game fps,
    // rounded); N >= 2 a fixed N outputs per game frame.
    uint32_t frameGeneration = 0;
    uint32_t maxOutputs = 4;      // cap on outputs per game frame
    float compareSplit = 0.0f;    // debug: 0..1 of the picture's width shown bilinear
    bool showGeneratedOnly = false; // debug: the game frame's own output is a generated one too
};

struct Device {
    VkPhysicalDevice gpu = VK_NULL_HANDLE;
    VkDevice device = VK_NULL_HANDLE;
    PFN_vkGetDeviceProcAddr getDeviceProcAddr = nullptr;
    VkPhysicalDeviceMemoryProperties memory{};
    VkPipelineCache pipelineCache = VK_NULL_HANDLE;
    uint32_t framesInFlight = 2;  // beginFrame slots; each slot's previous use must be complete
};

// The picture to present: an image in SHADER_READ_ONLY_OPTIMAL.
struct Picture {
    VkImageView view = VK_NULL_HANDLE;
    uint32_t width = 0, height = 0;          // texture size in texels
    float uv[4] = {0.0f, 0.0f, 1.0f, 1.0f};  // region shown: u0, v0, u1, v1
};

// Where the picture goes in the present pass: an NDC rectangle in display orientation,
// then turned by (cos, sin) for swapchain pre-rotation.
struct Placement {
    float rect[4] = {-1.0f, -1.0f, 1.0f, 1.0f};
    float turnCos = 1.0f, turnSin = 0.0f;
};

class Context {
public:
    Context();
    ~Context();
    Context(const Context&) = delete;
    Context& operator=(const Context&) = delete;

    // presentPass: the port's present render pass (one color attachment); drawOutput
    // pipelines are built against it. Call again after recreating that pass.
    bool init(const Device& device, VkRenderPass presentPass, std::string* error);
    void setPresentPass(VkRenderPass presentPass);
    void shutdown();

    void configure(const Settings& settings);
    const Settings& settings() const;
    // Size, in pixels, the picture covers in the present pass (rect in pixels). Frame
    // generation keeps its history at this size; call when it changes.
    void setOutputSize(uint32_t width, uint32_t height);
    // Display refresh rate in Hz, if the port knows it (0 = assume 60).
    void setDisplayRate(double hz);

    // Records this game frame's work, outside any render pass. gameFrameInterval: the
    // game's average seconds per frame as it produces them (not as they are shown),
    // used by frameGeneration == 1; 0 keeps the last value.
    void beginFrame(VkCommandBuffer cmd, uint32_t slot, const Picture& picture, double gameFrameInterval);
    uint32_t outputCount() const;
    // Inside the present pass, viewport and scissor covering the framebuffer.
    void drawOutput(VkCommandBuffer cmd, uint32_t index, const Placement& placement);

    // Generated frames presented so far, and the GPU-side mode in use.
    uint64_t generatedFrames() const;
    bool generating() const;

private:
    struct Impl;
    Impl* impl;
};

} // namespace pfx
