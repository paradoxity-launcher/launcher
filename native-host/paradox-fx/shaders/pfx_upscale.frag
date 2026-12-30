// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
#version 450
// Paradox FX upscaler. MODE 0: bilinear. MODE 1 ("Crisp"): Catmull-Rom from five
// bilinear taps, edge-coherent smoothing of stair-steps, clamp to the four nearest
// texels and an unsharp term against bilinear. Downscaling uses a tent filter.
#extension GL_GOOGLE_include_directive : require
#include "pfx_common.glsl"
layout(constant_id = 0) const int MODE = 1;
layout(set = 0, binding = 0) uniform sampler2D src;
layout(location = 0) in vec2 vPic;
layout(location = 0) out vec4 outColor;

void main() {
    vec2 uv = mix(pc.source.xy, pc.source.zw, vPic);
    // params.w: comparison split; the left part of the picture stays bilinear.
    if (MODE == 0 || vPic.x < pc.params.w) { outColor = vec4(texture(src, uv).rgb, 1.0); return; }
    vec2 texel = 1.0 / pc.size.xy;
    vec2 ratio = (pc.source.zw - pc.source.xy) * pc.size.xy / pc.size.zw;  // input texels per output pixel
    if (max(ratio.x, ratio.y) > 1.05) {
        vec2 h = max(ratio * 0.25, vec2(0.25)) * texel;
        vec3 c = texture(src, uv + vec2(-h.x, -h.y)).rgb + texture(src, uv + vec2(h.x, -h.y)).rgb +
                 texture(src, uv + vec2(-h.x, h.y)).rgb + texture(src, uv + vec2(h.x, h.y)).rgb;
        outColor = vec4(c * 0.25, 1.0);
        return;
    }
    vec2 pos = uv * pc.size.xy;
    vec2 t1 = floor(pos - 0.5) + 0.5;  // centre of the texel at or before pos
    vec2 f = pos - t1;
    vec2 w0 = f * (-0.5 + f * (1.0 - 0.5 * f));
    vec2 w1 = 1.0 + f * f * (-2.5 + 1.5 * f);
    vec2 w2 = f * (0.5 + f * (2.0 - 1.5 * f));
    vec2 w3 = f * f * (-0.5 + 0.5 * f);
    vec2 w12 = w1 + w2;
    vec2 p0 = (t1 - 1.0) * texel, p3 = (t1 + 2.0) * texel, p12 = (t1 + w2 / w12) * texel;
    float k0 = w12.x * w0.y, k1 = w0.x * w12.y, k2 = w12.x * w12.y, k3 = w3.x * w12.y, k4 = w12.x * w3.y;
    vec3 c = (texture(src, vec2(p12.x, p0.y)).rgb * k0 + texture(src, vec2(p0.x, p12.y)).rgb * k1 +
              texture(src, p12).rgb * k2 + texture(src, vec2(p3.x, p12.y)).rgb * k3 +
              texture(src, vec2(p12.x, p3.y)).rgb * k4) / (k0 + k1 + k2 + k3 + k4);

    vec3 a = texture(src, t1 * texel).rgb;
    vec3 b = texture(src, (t1 + vec2(1.0, 0.0)) * texel).rgb;
    vec3 d = texture(src, (t1 + vec2(0.0, 1.0)) * texel).rgb;
    vec3 e = texture(src, (t1 + vec2(1.0, 1.0)) * texel).rgb;
    vec3 lo = min(min(a, b), min(d, e)), hi = max(max(a, b), max(d, e));
    vec3 lin = mix(mix(a, b, f.x), mix(d, e, f.x), f.y);

    // A straight edge through the 2x2 has a gradient as large as its total variation;
    // texture noise and checkerboards do not. Smooth only along coherent edges.
    float la = pfxLuma(a), lb = pfxLuma(b), ld = pfxLuma(d), le = pfxLuma(e);
    vec2 g = vec2((lb + le) - (la + ld), (ld + le) - (la + lb));
    float variation = abs(la - lb) + abs(ld - le) + abs(la - ld) + abs(lb - le);
    float glen = length(g);
    float coherence = glen / (variation + 1e-4);
    float contrast = max(max(la, lb), max(ld, le)) - min(min(la, lb), min(ld, le));
    float edge = smoothstep(0.55, 0.9, coherence) * smoothstep(0.04, 0.16, contrast);
    if (edge > 0.0) {
        vec2 along = vec2(-g.y, g.x) / max(glen, 1e-4) * texel * 0.75;
        vec3 s = texture(src, uv + along).rgb + texture(src, uv - along).rgb;
        c = mix(c, (c * 2.0 + s) * 0.25, edge * 0.75);
    }
    c += (c - lin) * pc.params.x;
    outColor = vec4(clamp(c, lo, hi), 1.0);
}
