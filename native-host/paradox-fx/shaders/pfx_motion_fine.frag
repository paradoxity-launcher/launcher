// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
#version 450
// Fine motion, one fragment per 4x4 block of the 1/4 luma (16 output pixels): the best
// of the 3x3 neighbouring coarse vectors, zero and last frame's vector here, then a
// one-pixel refinement, on all 16 pixels.
#extension GL_GOOGLE_include_directive : require
#include "pfx_common.glsl"
layout(set = 0, binding = 0) uniform sampler2D cur;     // 1/4 luma, this frame
layout(set = 0, binding = 1) uniform sampler2D prev;    // 1/4 luma, previous frame
layout(set = 0, binding = 2) uniform sampler2D coarse;  // coarse motion (output pixels)
layout(set = 0, binding = 3) uniform sampler2D last;    // previous fine motion (output pixels)
layout(location = 0) out vec4 outMotion;

float block[16];
ivec2 base, lim;

float cost(ivec2 v) {
    float s = 0.0;
    for (int i = 0; i < 16; ++i) {
        ivec2 q = clamp(base + ivec2(i & 3, i >> 2) - v, ivec2(0), lim);
        s += abs(block[i] - texelFetch(prev, q, 0).r);
    }
    return s + 0.004 * float(abs(v.x) + abs(v.y));
}

void main() {
    lim = ivec2(pc.size.xy) - 1;
    ivec2 cell = ivec2(gl_FragCoord.xy);
    base = cell * 4;
    for (int i = 0; i < 16; ++i) block[i] = texelFetch(cur, clamp(base + ivec2(i & 3, i >> 2), ivec2(0), lim), 0).r;
    ivec2 coarseLim = textureSize(coarse, 0) - 1;
    ivec2 coarseCell = cell / 4;  // a coarse block (64 output px) covers 4x4 fine blocks (16 px)
    ivec2 best = ivec2(0);
    float bestCost = cost(best);
    for (int i = 0; i < 10; ++i) {
        vec2 m = i < 9 ? texelFetch(coarse, clamp(coarseCell + ivec2(i % 3 - 1, i / 3 - 1), ivec2(0), coarseLim), 0).xy
                       : texelFetch(last, clamp(cell, ivec2(0), textureSize(last, 0) - 1), 0).xy;
        ivec2 v = ivec2(round(m * 0.25));  // output pixels -> 1/4 luma pixels
        float c = cost(v);
        if (c < bestCost) { bestCost = c; best = v; }
    }
    ivec2 centre = best;
    for (int i = 0; i < 9; ++i) {
        ivec2 v = centre + ivec2(i % 3 - 1, i / 3 - 1);
        float c = cost(v);
        if (c < bestCost) { bestCost = c; best = v; }
    }
    outMotion = vec4(vec2(best) * 4.0, bestCost / 16.0, 1.0);
}
