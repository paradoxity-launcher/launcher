// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
#version 450
// About what a surface in a game costs: textures that depend on each other, noise, four lights with shine.
layout(set = 0, binding = 0) uniform sampler2D colours;
layout(push_constant) uniform Push { vec4 more; } push;
layout(location = 0) in vec3 normal;
layout(location = 1) in vec3 world;
layout(location = 2) in vec2 uv;
layout(location = 0) out vec4 pixel;
float speck(vec2 p) { return fract(sin(dot(p, vec2(12.9898, 78.233))) * 43758.5453); }
float cloud(vec2 p) {
    vec2 i = floor(p), f = fract(p); f = f * f * (3.0 - 2.0 * f);
    return mix(mix(speck(i), speck(i + vec2(1, 0)), f.x), mix(speck(i + vec2(0, 1)), speck(i + vec2(1, 1)), f.x), f.y);
}
void main() {
    vec3 base = texture(colours, uv * 1.7).rgb;
    base *= 0.5 + texture(colours, uv.yx * 3.1 + base.rg * 0.15).rgb;
    float rough = 0.0, part = 0.5; vec2 q = uv * 5.0;
    for (int i = 0; i < 5; i++) { rough += part * cloud(q); q = q * 2.03 + vec2(1.7, 9.2); part *= 0.5; }
    vec3 n = normalize(normal + 0.35 * vec3(rough - 0.5)), eye = normalize(-world), light = vec3(0.08);
    for (int i = 0; i < 4; i++) {
        float a = push.more.x * 0.5 + float(i) * 1.57;
        vec3 to = vec3(cos(a) * 9.0, 5.0 - float(i) * 3.0, sin(a) * 5.0 - 7.0) - world;
        float far = dot(to, to); vec3 l = to * inversesqrt(far);
        float shine = pow(max(dot(reflect(-l, n), eye), 0.0), 8.0 + 24.0 * rough);
        light += (base * max(dot(n, l), 0.0) + shine) * 14.0 / (4.0 + far);
    }
    pixel = vec4(light / (1.0 + light), 1.0);
}
