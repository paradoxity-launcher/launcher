// SPDX-License-Identifier: MIT
// Copyright 2026 Paradoxity and contributors
/**
 * Minimal C++ Native Port Sample for AuroraPort (:port_runner + .gpack VFS)
 *
 * Demonstrates both:
 *  1. Standard POSIX file I/O against `/game/...` (transparently served from compressed .gpack via ByteHook)
 *  2. Optional direct `aurora_port.h` SDK integration (direct VFS reads, port tweaks, 360-style achievements)
 */

#include "../native-host/include/aurora_port.h"

#include <cstdio>
#include <cstring>
#include <string>
#include <android/log.h>

static const AuroraHostApi* g_aurora = nullptr;

static void sample_log(const std::string& message) {
    if (g_aurora && g_aurora->sdk_version >= 2 && g_aurora->log) {
        g_aurora->log(ANDROID_LOG_INFO, message.c_str());
    }
}

extern "C" void aurora_port_bind(const AuroraHostApi* api) {
    g_aurora = api;
    sample_log("Sample port bound");
}

extern "C" int SDL_main(int /*argc*/, char** /*argv*/) {
    if (g_aurora && g_aurora->sdk_version >= 1) {
        const char* fov = g_aurora->get_tweak ? g_aurora->get_tweak("r_fov", "85") : "85";
        sample_log(std::string("Sample port driver: ") +
                   (g_aurora->active_driver ? g_aurora->active_driver : "System") +
                   " | FOV: " + (fov ? fov : "85"));

        // Direct zero-overhead read straight from the mounted .gpack archive.
        if (g_aurora->vfs_open && g_aurora->vfs_read && g_aurora->vfs_close) {
            uint64_t h = g_aurora->vfs_open("data/config.ini", 0, 0);
            if (h != 0) {
                uint8_t buf[256] = {};
                ptrdiff_t n = g_aurora->vfs_read(h, buf, sizeof(buf) - 1);
                if (n > 0) {
                    sample_log("Read " + std::to_string(n) + " bytes from .gpack VFS");
                }
                g_aurora->vfs_close(h);
            }
        }

        // Write a save file transparently into the Copy-on-Write save overlay.
        if (g_aurora->vfs_open && g_aurora->vfs_write && g_aurora->vfs_close) {
            uint64_t wh = g_aurora->vfs_open("saves/profile.sav", 1, 1);
            if (wh != 0) {
                const char* save_data = "CHECKPOINT=SECTOR_0001\n";
                auto written = g_aurora->vfs_write(
                    wh, reinterpret_cast<const uint8_t*>(save_data), std::strlen(save_data));
                g_aurora->vfs_close(wh);
                if (written == static_cast<ptrdiff_t>(std::strlen(save_data))) {
                    sample_log("Wrote saves/profile.sav through the copy-on-write VFS");
                }
            }
        }

        // Trigger a classic 360-style achievement banner in the Aurora HUD overlay!
        if (g_aurora->unlock_achievement) {
            g_aurora->unlock_achievement("first_gpack_boot", "In Brightest Day", 25);
        }
    } else {
        // Fallback standard C++ POSIX I/O — works with zero Aurora SDK code via ByteHook VFS bridge!
        FILE* f = std::fopen("/game/data/config.ini", "rb");
        if (f) {
            std::fclose(f);
        }
    }
    return 0;
}
