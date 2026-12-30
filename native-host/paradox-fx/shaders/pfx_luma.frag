// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
#version 450
// Luma at a quarter of the output size: four bilinear taps cover a 4x4 footprint.
// MODE 1 halves an existing luma image instead (one bilinear tap per 2x2).
#extension GL_GOOGLE_include_directive : require
#include "pfx_common.glsl"
layout(constant_id = 0) const int MODE = 0;
layout(set = 0, binding = 0) uniform sampler2D src;
layout(location = 0) in vec2 vPic;
layout(location = 0) out vec4 outColor;
void main() {
    if (MODE == 1) { outColor = vec4(texture(src, vPic).r); return; }
    vec2 h = 1.0 / pc.size.xy;
    vec3 c = texture(src, vPic + vec2(-h.x, -h.y)).rgb + texture(src, vPic + vec2(h.x, -h.y)).rgb +
             texture(src, vPic + vec2(-h.x, h.y)).rgb + texture(src, vPic + vec2(h.x, h.y)).rgb;
    outColor = vec4(pfxLuma(c * 0.25));
}
