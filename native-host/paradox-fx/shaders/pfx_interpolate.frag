// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
#version 450
// A frame at phase t between the previous game frame (0) and this one (1). The select
// pass chose a vector per 1/4-luma pixel; each output pixel weighs the four nearest
// choices by how well their endpoints agree here, and blends the two frames along the
// winner. Where nothing agrees (occlusion, a cut) it shows the nearer real frame
// rather than a double image.
#extension GL_GOOGLE_include_directive : require
#include "pfx_common.glsl"
layout(set = 0, binding = 0) uniform sampler2D prevColor;
layout(set = 0, binding = 1) uniform sampler2D curColor;
layout(set = 0, binding = 2) uniform sampler2D prevLuma;  // 1/4 luma
layout(set = 0, binding = 3) uniform sampler2D curLuma;
layout(set = 0, binding = 4) uniform sampler2D choice;    // select pass, 1/4 luma resolution
layout(location = 0) in vec2 vPic;
layout(location = 0) out vec4 outColor;

void main() {
    float t = pc.params.y;
    vec2 outSize = pc.size.zw;
    vec2 p = vPic * outSize;
    ivec2 lim = textureSize(choice, 0) - 1;
    vec2 q = p / 4.0 - 0.5;
    ivec2 c0 = ivec2(floor(q));
    vec2 best = vec2(0.0);
    float bestScore = 1e9, bestPatch = 1.0;
    for (int i = 0; i < 4; ++i) {
        vec4 c = texelFetch(choice, clamp(c0 + ivec2(i & 1, i >> 1), ivec2(0), lim), 0);
        vec2 a = (p - t * c.xy) / outSize, b = (p + (1.0 - t) * c.xy) / outSize;
        float e = abs(texture(prevLuma, a).r - texture(curLuma, b).r) + c.z;
        if (e < bestScore) { bestScore = e; best = c.xy; bestPatch = c.z; }
    }
    vec3 a = texture(prevColor, (p - t * best) / outSize).rgb;
    vec3 b = texture(curColor, (p + (1.0 - t) * best) / outSize).rgb;
    float trust = 1.0 - smoothstep(0.035, 0.12, bestPatch);
    vec3 nearer = t < 0.5 ? a : b;
    outColor = vec4(mix(nearer, mix(a, b, t), trust), 1.0);
}
