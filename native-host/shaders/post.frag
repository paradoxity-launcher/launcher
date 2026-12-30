// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
#version 450
// What games do with the finished scene: a soft glow around it, then its colours.
layout(set = 0, binding = 0) uniform sampler2D scene;
layout(location = 0) in vec2 uv;
layout(location = 0) out vec4 pixel;
void main() {
    vec2 one = 1.0 / vec2(textureSize(scene, 0));
    vec3 c = texture(scene, uv).rgb * 0.46;
    for (int i = 0; i < 12; i++) {
        float a = float(i) * 2.399963, far = 1.5 + float(i) * 1.1;
        c += texture(scene, uv + one * far * vec2(cos(a), sin(a))).rgb * 0.045;
    }
    pixel = vec4(pow(c * 1.3 / (0.3 + c), vec3(0.95)), 1.0);
}
