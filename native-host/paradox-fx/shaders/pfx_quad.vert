// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
#version 450
// Quad over pc.rect, turned for pre-rotation; vPic runs 0..1 across the picture.
#extension GL_GOOGLE_include_directive : require
#include "pfx_common.glsl"
layout(location = 0) out vec2 vPic;
void main() {
    vec2 corner = vec2(float(gl_VertexIndex & 1), float(gl_VertexIndex >> 1));
    vec2 p = mix(pc.rect.xy, pc.rect.zw, corner);
    gl_Position = vec4(p.x * pc.turn.x - p.y * pc.turn.y, p.x * pc.turn.y + p.y * pc.turn.x, 0.0, 1.0);
    vPic = corner;
}
