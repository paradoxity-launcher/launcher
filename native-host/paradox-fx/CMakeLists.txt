# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
# Paradox FX: upscaling and frame generation for Paradoxity Launcher ports.
# add_subdirectory() this folder, then link `paradox_fx`. The port supplies the Vulkan
# headers (target_include_directories on paradox_fx, or the platform's own).
cmake_minimum_required(VERSION 3.16)
project(paradox_fx CXX)

find_program(PARADOX_FX_GLSLC glslc HINTS "$ENV{VULKAN_SDK}/Bin" "$ENV{VULKAN_SDK}/bin" REQUIRED)
set(PFX_SHADER_OUT "${CMAKE_CURRENT_BINARY_DIR}/shaders")
set(PFX_SHADER_INCS)
foreach(shader pfx_quad.vert pfx_upscale.frag pfx_copy.frag pfx_luma.frag pfx_motion_coarse.frag
               pfx_motion_fine.frag pfx_select.frag pfx_interpolate.frag)
  add_custom_command(OUTPUT "${PFX_SHADER_OUT}/${shader}.inc"
    COMMAND "${CMAKE_COMMAND}" -E make_directory "${PFX_SHADER_OUT}"
    COMMAND "${PARADOX_FX_GLSLC}" --target-env=vulkan1.1 -O -mfmt=c
            "${CMAKE_CURRENT_SOURCE_DIR}/shaders/${shader}" -o "${PFX_SHADER_OUT}/${shader}.inc"
    DEPENDS "${CMAKE_CURRENT_SOURCE_DIR}/shaders/${shader}" "${CMAKE_CURRENT_SOURCE_DIR}/shaders/pfx_common.glsl"
    VERBATIM)
  list(APPEND PFX_SHADER_INCS "${PFX_SHADER_OUT}/${shader}.inc")
endforeach()

add_library(paradox_fx STATIC src/paradox_fx.cpp ${PFX_SHADER_INCS})
target_compile_features(paradox_fx PUBLIC cxx_std_17)
target_include_directories(paradox_fx PUBLIC include PRIVATE "${PFX_SHADER_OUT}")
if(PARADOX_FX_VULKAN_INCLUDE)
  target_include_directories(paradox_fx PUBLIC "${PARADOX_FX_VULKAN_INCLUDE}")
endif()
