// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
#version 450
// Squares of 32 pixels in four layers. Which layer is in front is only decided by the depth test.
layout(location = 0) in vec2 corner;
layout(location = 1) in uvec4 square;   // column, row, layer, colour
layout(location = 0) flat out uint colour;
void main() {
    colour = square.w;
    vec2 at = (vec2(square.xy) + corner) * vec2(32.0 / 1920.0, 32.0 / 1056.0);
    gl_Position = vec4(at * 2.0 - 1.0, float(square.z) / 16.0 + 0.05, 1.0);
}
