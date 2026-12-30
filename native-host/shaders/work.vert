// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
#version 450
// Turning cubes, each a draw call of its own with several copies, like the things in a game.
layout(location = 0) in vec3 place;
layout(location = 1) in vec3 side;
layout(push_constant) uniform Push { vec4 more; } push;   // time, number of the draw call
layout(location = 0) out vec3 normal;
layout(location = 1) out vec3 world;
layout(location = 2) out vec2 uv;
void main() {
    float n = push.more.y * 3.0 + float(gl_InstanceIndex);
    float a = push.more.x * 0.7 + n * 0.37;
    mat3 turn = mat3(cos(a), 0.0, -sin(a), 0.0, 1.0, 0.0, sin(a), 0.0, cos(a));
    vec3 p = turn * place * (0.55 + 0.35 * fract(n * 0.618));
    p += vec3(mod(n, 24.0) - 11.5, mod(floor(n / 24.0), 14.0) - 6.5, -9.0 - 1.4 * floor(n / 336.0));
    normal = turn * side; world = p;
    uv = place.xy + place.zz * 0.5;
    float near = 0.5, far = 60.0;
    gl_Position = vec4(p.x * 0.75, -p.y * 1.333, (-p.z * far - far * near) / (far - near), -p.z);
}
