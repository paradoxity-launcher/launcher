// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
#pragma once

#include <string>

namespace aurora {

struct DriverLaunchConfig {
    std::string driver_name;          // "System Vulkan" or custom Turnip/Adreno label
    std::string driver_dir;           // Extracted driver .zip directory (empty = system driver)
    std::string driver_lib_name;      // e.g. "vulkan.adreno.so" or "libvulkan_freedreno.so"
    std::string hook_lib_dir;         // App nativeLibraryDir containing libadrenotools hooks
    std::string temp_dir;             // App cache dir for file-redirect mappings
    std::string shader_cache_dir;     // Isolated per-game + per-driver shader cache folder
    std::string present_mode;         // "fifo", "mailbox", "immediate"
    bool enable_gpu_turbo = false;
    bool enable_hud_layer = false;
};

struct DriverLoadResult {
    bool loaded_custom = false;
    void* vulkan_handle = nullptr;
    std::string status_message;
};

/**
 * Configures Vulkan / Mesa Turnip environment variables, isolates shader caches
 * per driver version, and opens custom libvulkan via libadrenotools (if linked).
 */
DriverLoadResult initialize_gpu_driver(const DriverLaunchConfig& cfg);

}  // namespace aurora
