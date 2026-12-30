// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
#version 450
// The colour comes out of a texture. With see > 0 the square lets half of what is behind it through.
layout(set = 0, binding = 0) uniform sampler2D colours;
layout(push_constant) uniform Push { vec4 more; } push;
layout(location = 0) flat in uint colour;
layout(location = 0) out vec4 pixel;
void main() {
    pixel = vec4(texelFetch(colours, ivec2(int(colour) * 16 + 8, 8), 0).rgb, push.more.x);
}
