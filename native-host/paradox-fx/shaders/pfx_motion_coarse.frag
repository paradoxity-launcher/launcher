// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
#version 450
// Coarse motion, one fragment per 8x8 block of the 1/8 luma: grid search (step 2,
// radius pc.params.z) then a one-pixel refinement, on a 4x4 subsample of the block.
// Output: xy motion from the previous frame to this one in output pixels, z error.
#extension GL_GOOGLE_include_directive : require
#include "pfx_common.glsl"
layout(set = 0, binding = 0) uniform sampler2D cur;   // 1/8 luma, this frame
layout(set = 0, binding = 1) uniform sampler2D prev;  // 1/8 luma, previous frame
layout(location = 0) out vec4 outMotion;

float block[16];
ivec2 base, lim;

float cost(ivec2 v) {
    float s = 0.0;
    for (int i = 0; i < 16; ++i) {
        ivec2 q = clamp(base + ivec2((i & 3) * 2, (i >> 2) * 2) - v, ivec2(0), lim);
        s += abs(block[i] - texelFetch(prev, q, 0).r);
    }
    return s + 0.004 * float(abs(v.x) + abs(v.y));  // prefer small motion when equal
}

void main() {
    lim = ivec2(pc.size.xy) - 1;
    base = ivec2(gl_FragCoord.xy) * 8;
    for (int i = 0; i < 16; ++i)
        block[i] = texelFetch(cur, clamp(base + ivec2((i & 3) * 2, (i >> 2) * 2), ivec2(0), lim), 0).r;
    int radius = int(pc.params.z);
    ivec2 best = ivec2(0);
    float bestCost = cost(best);
    for (int y = -radius; y <= radius; y += 2)
        for (int x = -radius; x <= radius; x += 2) {
            float c = cost(ivec2(x, y));
            if (c < bestCost) { bestCost = c; best = ivec2(x, y); }
        }
    ivec2 centre = best;
    for (int i = 0; i < 9; ++i) {
        ivec2 v = centre + ivec2(i % 3 - 1, i / 3 - 1);
        float c = cost(v);
        if (c < bestCost) { bestCost = c; best = v; }
    }
    outMotion = vec4(vec2(best) * 8.0, bestCost / 16.0, 1.0);
}
