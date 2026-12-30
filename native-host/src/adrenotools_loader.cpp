// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
#include "adrenotools_loader.h"
#include "gpu_power.h"

#include <cstdlib>
#include <dlfcn.h>
#include <filesystem>

#ifdef AURORA_HAS_ADRENOTOOLS
#include <adrenotools/driver.h>
#endif

namespace aurora {

static void set_env_var(const char* key, const std::string& val) {
#if defined(_WIN32)
    _putenv_s(key, val.c_str());
#else
    setenv(key, val.c_str(), 1);
#endif
}

DriverLoadResult initialize_gpu_driver(const DriverLaunchConfig& cfg) {
    DriverLoadResult result;

    // 1. Isolate shader caches per (game_id, driver_version) to prevent black-screen crashes on driver swap.
    if (!cfg.shader_cache_dir.empty()) {
        std::error_code ec;
        std::filesystem::create_directories(cfg.shader_cache_dir, ec);
        set_env_var("MESA_SHADER_CACHE_DIR", cfg.shader_cache_dir);
        set_env_var("MESA_SHADER_CACHE_DISABLE", "false");
        set_env_var("DXVK_STATE_CACHE_PATH", cfg.shader_cache_dir);
    }

    // 2. Apply WSI present mode & optional HUD settings before vkCreateInstance.
    if (!cfg.present_mode.empty()) {
        set_env_var("MESA_VK_WSI_PRESENT_MODE", cfg.present_mode);
    }
    if (cfg.enable_hud_layer) {
        set_env_var("AURORA_HUD_ENABLED", "1");
    }

    // 3. GPU clocks, for the system driver as well as custom ones. Turbo (DCVS off) is device-wide
    //    and sticky, so it is set explicitly either way: off restores the kernel governor, which
    //    an earlier turbo run or another app may have left disabled (see gpu_power.h).
    gpu_power_set_turbo(cfg.enable_gpu_turbo);

    // 4. System driver fast-path.
    if (cfg.driver_dir.empty() || cfg.driver_lib_name.empty()) {
        result.vulkan_handle = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
        result.loaded_custom = false;
        result.status_message = "Using stock system Vulkan driver";
        return result;
    }

    std::string reason;
#ifdef AURORA_HAS_ADRENOTOOLS
    // adrenotools builds the driver path as customDriverDir + customDriverName, so the directory
    // needs its trailing slash.
    std::string driver_dir = cfg.driver_dir;
    if (driver_dir.back() != '/') driver_dir += '/';

    // adrenotools returns nullptr without saying why; check the usual causes first so the log does.
    std::error_code ec;
    if (!std::filesystem::is_regular_file(driver_dir + cfg.driver_lib_name, ec)) {
        reason = "driver library missing: " + driver_dir + cfg.driver_lib_name;
    } else if (cfg.hook_lib_dir.empty() ||
               !std::filesystem::is_regular_file(cfg.hook_lib_dir + "/libmain_hook.so", ec) ||
               !std::filesystem::is_regular_file(cfg.hook_lib_dir + "/libhook_impl.so", ec)) {
        reason = "adrenotools hooks missing from nativeLibraryDir '" + cfg.hook_lib_dir +
                 "' (the APK needs jniLibs useLegacyPackaging)";
    } else {
        void* custom_vk = adrenotools_open_libvulkan(
            RTLD_NOW | RTLD_LOCAL,
            ADRENOTOOLS_DRIVER_CUSTOM,
            cfg.temp_dir.empty() ? nullptr : cfg.temp_dir.c_str(),  // only used below API 29
            cfg.hook_lib_dir.c_str(),
            driver_dir.c_str(),
            cfg.driver_lib_name.c_str(),
            nullptr,
            nullptr
        );
        if (custom_vk != nullptr && dlsym(custom_vk, "vkGetInstanceProcAddr") != nullptr) {
            result.loaded_custom = true;
            result.vulkan_handle = custom_vk;
            result.status_message = "Injected custom driver via libadrenotools: " + cfg.driver_name +
                                    " (" + cfg.driver_lib_name + ")";
            return result;
        }
        if (custom_vk != nullptr) dlclose(custom_vk);
        const char* dl_err = dlerror();
        reason = std::string("adrenotools_open_libvulkan failed: ") + (dl_err ? dl_err : "no dlerror");
    }
#else
    reason = "native host built without libadrenotools";
#endif

    // Safe fallback to stock system Vulkan driver if custom driver failed to open.
    result.vulkan_handle = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    result.loaded_custom = false;
    result.status_message = "Custom driver " + cfg.driver_name + " unavailable (" + reason +
                            "); fell back to stock Vulkan";
    return result;
}

}  // namespace aurora
