// SPDX-License-Identifier: MIT
// Copyright 2026 Paradoxity and contributors
#include "paradox_port.h"

#include <android/log.h>
#include <android/native_window.h>
#include <algorithm>
#include <array>
#include <chrono>
#include <cstdio>
#include <thread>

static const ParadoxHostApi* host = nullptr;

extern "C" void paradox_port_bind(const ParadoxHostApi* api) {
    host = api;
}

static const char* layout_name(int32_t layout) {
    switch (layout) {
        case PARADOX_LAYOUT_PLAYSTATION: return "playstation";
        case PARADOX_LAYOUT_NINTENDO: return "nintendo";
        default: return "xbox";
    }
}

// Runs on a launcher thread when the player picks up a pad with other labels.
static void on_layout(int32_t layout, int32_t confirm_swapped, void*) {
    char message[96];
    std::snprintf(message, sizeof(message), "Layout changed: %s, confirm swapped %d", layout_name(layout),
                  static_cast<int>(confirm_swapped));
    host->log(ANDROID_LOG_INFO, message);
}

static bool present_green(ANativeWindow* window) {
    if (ANativeWindow_setBuffersGeometry(window, 0, 0, WINDOW_FORMAT_RGBA_8888) != 0) {
        return false;
    }
    ANativeWindow_Buffer buffer{};
    if (ANativeWindow_lock(window, &buffer, nullptr) != 0) return false;
    auto* pixels = static_cast<uint32_t*>(buffer.bits);
    for (int y = 0; y < buffer.height; ++y) {
        std::fill_n(pixels + static_cast<size_t>(y) * buffer.stride, buffer.width, 0xff00ff00u);
    }
    return ANativeWindow_unlockAndPost(window) == 0;
}

extern "C" int aurora_main(int, char**) {
    using namespace std::chrono_literals;
    if (!host || host->sdk_version < 2) return 1;
    const auto deadline = std::chrono::steady_clock::now() + 90s;
    ANativeWindow* displayed = nullptr;
    bool presented = false;
    std::array<uint32_t, 4> last_buttons{};
    host->log(ANDROID_LOG_INFO, "Surface test started. Press controller buttons to test input.");
    if (host->sdk_version >= 3) {
        char message[128];
        std::snprintf(message, sizeof(message), "SDK v%u, layout %s (setting %s), confirm swapped %d",
                      static_cast<unsigned>(host->sdk_version), layout_name(host->button_layout),
                      host->get_setting("button_layout", "?"), static_cast<int>(host->confirm_swapped));
        host->log(ANDROID_LOG_INFO, message);
        host->set_layout_listener(on_layout, nullptr);
    }

    while (std::chrono::steady_clock::now() < deadline) {
        auto* current = static_cast<ANativeWindow*>(host->get_native_window());
        if (current && current != displayed && present_green(current)) {
            if (displayed) ANativeWindow_release(displayed);
            displayed = current;
            current = nullptr;
            presented = true;
            host->report_frame();
            host->log(ANDROID_LOG_INFO, "Presented solid green frame");
        }
        if (current) ANativeWindow_release(current);

        for (int port = 0; port < static_cast<int>(last_buttons.size()); ++port) {
            AuroraGamepadState state{};
            if (host->poll_gamepad(port, &state) != 0 || !state.connected) {
                last_buttons[port] = 0;
                continue;
            }
            const auto pressed = state.buttons & ~last_buttons[port];
            last_buttons[port] = state.buttons;
            if (pressed) {
                char message[80];
                std::snprintf(message, sizeof(message), "Gamepad %d pressed 0x%04x", port,
                              static_cast<unsigned>(pressed));
                host->log(ANDROID_LOG_INFO, message);
            }
        }
        std::this_thread::sleep_for(16ms);
    }
    if (host->sdk_version >= 3) host->set_layout_listener(nullptr, nullptr);
    if (displayed) ANativeWindow_release(displayed);
    if (!presented) host->log(ANDROID_LOG_ERROR, "Surface test did not present a frame");
    return presented ? 0 : 1;
}
