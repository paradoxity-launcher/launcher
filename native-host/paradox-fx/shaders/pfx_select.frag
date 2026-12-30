// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
#version 450
// Per 1/4-luma pixel, for one phase t: which motion explains this spot best. Tries the
// 3x3 neighbouring block vectors and zero, scoring each on a 3x3 luma patch at both
// endpoints (prev at p - t*v, this frame at p + (1-t)*v). A patch, not a pixel, keeps
// flat or noisy areas from picking stray vectors; zero lets static overlays stay put.
#extension GL_GOOGLE_include_directive : require
#include "pfx_common.glsl"
layout(set = 0, binding = 0) uniform sampler2D prevLuma;
layout(set = 0, binding = 1) uniform sampler2D curLuma;
layout(set = 0, binding = 2) uniform sampler2D motion;  // fine motion, 4x4 luma blocks
layout(location = 0) out vec4 outChoice;

float t;
vec2 lumaSize;

float patchError(vec2 p, vec2 v) {  // p, v in luma pixels
    vec2 a = (p - t * v) / lumaSize, b = (p + (1.0 - t) * v) / lumaSize, texel = 1.0 / lumaSize;
    float e = 0.0;
    for (int i = 0; i < 9; ++i) {
        vec2 o = vec2(float(i % 3 - 1), float(i / 3 - 1)) * texel;
        e += abs(texture(prevLuma, a + o).r - texture(curLuma, b + o).r);
    }
    return e / 9.0;
}

void main() {
    t = pc.params.y;
    lumaSize = pc.size.xy;
    vec2 p = gl_FragCoord.xy;
    ivec2 cell = ivec2(p) / 4;
    ivec2 lim = textureSize(motion, 0) - 1;
    vec2 own = texelFetch(motion, clamp(cell, ivec2(0), lim), 0).xy;
    vec2 best = own;
    float bestErr = patchError(p, own * 0.25) - 0.002;
    for (int i = 0; i < 10; ++i) {
        vec2 v = i < 9 ? texelFetch(motion, clamp(cell + ivec2(i % 3 - 1, i / 3 - 1), ivec2(0), lim), 0).xy : vec2(0.0);
        if (i == 4) continue;  // own block, done
        float e = patchError(p, v * 0.25);
        if (e < bestErr) { bestErr = e; best = v; }
    }
    outChoice = vec4(best, max(bestErr, 0.0), 1.0);
}
