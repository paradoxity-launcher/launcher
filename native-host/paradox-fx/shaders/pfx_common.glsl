// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
// Paradox FX shared declarations. Original work for the Paradoxity Launcher SDK.
layout(push_constant) uniform PFX {
    vec4 rect;    // output quad, NDC x0,y0,x1,y1 (display orientation)
    vec4 turn;    // xy: cos, sin of the swapchain pre-rotation
    vec4 source;  // uv region of the input: u0,v0,u1,v1
    vec4 size;    // xy: input texture size; zw: output size (pixels)
    vec4 params;  // x: sharpness, y: phase t, z: search radius, w: aux size
} pc;

float pfxLuma(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }
