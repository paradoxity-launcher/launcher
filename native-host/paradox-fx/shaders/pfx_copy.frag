// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
#version 450
#extension GL_GOOGLE_include_directive : require
#include "pfx_common.glsl"
layout(set = 0, binding = 0) uniform sampler2D src;
layout(location = 0) in vec2 vPic;
layout(location = 0) out vec4 outColor;
void main() { outColor = vec4(texture(src, vPic).rgb, 1.0); }
