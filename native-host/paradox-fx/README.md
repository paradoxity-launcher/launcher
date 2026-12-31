# Paradox FX

Upscaling and frame generation for Paradoxity Launcher ports, written for phones and
handhelds first. It is one static library with its own shaders, and any Vulkan port can
link it. It is original work, not derived from FSR, DLSS or XeSS code.

## What it does

**Crisp upscaler.** It takes the game's picture to the swapchain size in one pass:
- A 5-tap bilinear Catmull-Rom filter.
- Edge-coherence smoothing, so stair-stepped edges do not ring.
- A clamp to the nearest 2x2 source texels, which removes halos.
- Unsharp masking against bilinear, controlled by `sharpness`.

When the picture shrinks it uses a tent filter. `Upscaler::Bilinear` is the cheapest
fallback.

**Frame generation.** It makes in-between frames from the last two game frames. It needs
no depth buffer and no motion vectors from the game, so it works for recompiled and
emulated titles:
1. Luma pyramids are built at 1/4 and 1/8 of the output size.
2. A coarse block search runs on the 1/8 luma, with radius 8 at step 2, then ±1.
3. A fine search runs on 4x4 blocks of the 1/4 luma. It is seeded from the neighbouring
   coarse vectors, zero and the previous frame's vector.
4. A select pass runs per generated frame. For each 1/4-luma pixel it picks the
   neighbouring vector, or zero, whose two endpoints agree best over a 3x3 patch. The
   zero choice keeps static HUDs still.
5. The output is blended along the chosen vector. Where no vector agrees (occlusion, a
   scene cut) it shows the nearer real frame instead of a double image.

The work runs at 1/4 and 1/8 resolution, so the cost stays small on low-end GPUs. The
library presents several outputs per game frame through the port's FIFO swapchain. With
`frameGeneration = 1` the count follows the display: refresh rate × measured game frame
interval, so 30 fps becomes 60 on a 60 Hz screen and 120 on a 120 Hz screen.

## Using it

```cmake
set(PARADOX_FX_VULKAN_INCLUDE "${VULKAN_HEADERS}")   # leave unset where the platform has them (NDK)
add_subdirectory(path/to/paradox-fx paradox-fx)
target_link_libraries(my_renderer PRIVATE paradox_fx)
```

The library uses only `vkGetDeviceProcAddr` from the port and loads everything else
itself. Shaders compile with `glslc` at build time.

```cpp
pfx::Context fx;
fx.init({gpu, device, vkGetDeviceProcAddr, memProps, pipelineCache, framesInFlight}, presentPass, &err);
fx.configure(settings);                  // any time; Upscaler, sharpness, frameGeneration, maxOutputs
fx.setDisplayRate(hz);                   // 0 = assume 60
// After a swapchain rebuild that changed the render pass:
fx.setPresentPass(presentPass);

// Each game frame (the picture is in SHADER_READ_ONLY_OPTIMAL):
fx.setOutputSize(w, h);
fx.beginFrame(cmd, slot, picture, gameFrameSeconds);
for (uint32_t k = 0; k < fx.outputCount(); ++k) {
    // acquire a swapchain image, begin the present pass ...
    fx.drawOutput(cmdK, k, placement);   // placement = where the picture goes, and rotation
    // ... end the pass, submit, present
}
```

`Picture.uv` selects the part of the source image to use (a crop of the EFB, for example).
`Placement.rect` is in pixels; `turnCos`/`turnSin` rotate the picture for portrait panels.

## Settings and debug switches

| Setting | Meaning |
|---|---|
| `upscaler` | `Crisp` (default) or `Bilinear` |
| `sharpness` | 0–1, default 0.35 |
| `frameGeneration` | 0 off, 1 match the display, N = N outputs per game frame |
| `maxOutputs` | cap on outputs per game frame (default 4) |
| `compareSplit` | debug: the left part of the picture stays bilinear |
| `showGeneratedOnly` | debug: every output is a generated frame, to judge interpolation quality |

## Measured (a game of 2007, Adreno 650, 1920x1080)

| Setting | Game | On screen |
|---|---|---|
| FG off | 29.5 fps | 29.5 fps |
| FG auto | 29.5 fps | 59.0 fps |
| FG auto + 2x scale + MSAA 4x + AF 16x | 29.5 fps | 59.0 fps |

The game thread and decode times were the same with FG on and off.

## Known limits

- Fast-moving thin limbs can tear slightly in generated frames, because block vectors
  cannot follow them. The real frame comes 16 ms later.
- No depth input, so the library cannot tell which surface is in front at an occlusion
  boundary. It falls back to the nearer real frame there.
- Presenting needs FIFO (vsync). In mailbox or immediate mode the outputs are not paced.
