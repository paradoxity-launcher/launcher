// SPDX-License-Identifier: MIT
// Copyright 2026 Paradoxity and contributors
// Coin Run: a tiny game that uses everything the launcher offers a port, to try the launcher
// with and to copy from. It draws into the window without a GPU, so it runs on any device.
#include "paradox_port.h"

#include <android/log.h>
#include <android/native_window.h>
#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <thread>
#include <vector>

namespace {

const ParadoxHostApi* host = nullptr;

constexpr int W = 320, H = 180;   // the game's own dots
constexpr int Z = 4;               // each is this many dots of the window: room for sharp button pictures
constexpr uint32_t rgb(uint32_t c) { return 0xff000000u | (c & 0xff) << 16 | (c & 0xff00) | (c >> 16 & 0xff); }
constexpr uint32_t kBack = rgb(0x06140c), kGrid = rgb(0x0d2718), kPlayer = rgb(0x50fa7b), kShine = rgb(0xc8ffd6),
                   kCoin = rgb(0xffe27a), kCoinDark = rgb(0xc79a2c), kText = rgb(0xe8fff0), kDim = rgb(0x5f8f72);

std::vector<uint32_t> screen(W * H);

void box(int x, int y, int w, int h, uint32_t c) {
    for (int j = std::max(y, 0); j < std::min(y + h, H); ++j)
        for (int i = std::max(x, 0); i < std::min(x + w, W); ++i) screen[j * W + i] = c;
}

// 3x5 letters: A-Z, 0-9 and a few signs, one octal digit per row.
const char* const kLetters = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789:-.!?/";
const uint16_t kShapes[] = {025755, 065656, 034443, 065556, 074647, 074644, 034553, 055755, 072227, 011152, 055655, 044447,
    057755, 065555, 025552, 065644, 025563, 065655, 034216, 072222, 055557, 055552, 055775, 055255, 055222, 071247,
    075557, 026227, 071747, 071717, 055711, 074717, 074757, 071122, 075757, 075717, 002020, 000700, 000002, 022202, 071202, 011244};

void text(int x, int y, const std::string& s, uint32_t c, int size = 1) {
    for (char ch : s) {
        const char* at = std::strchr(kLetters, std::toupper(static_cast<unsigned char>(ch)));
        if (at && *at)
            for (int row = 0; row < 5; ++row)
                for (int col = 0; col < 3; ++col)
                    if (kShapes[at - kLetters] >> ((4 - row) * 3 + (2 - col)) & 1) box(x + col * size, y + row * size, size, size, c);
        x += 4 * size;
    }
}

/** A button as the launcher draws it for this player (SDK v6). Kept until they pick up another pad. */
struct Icon {
    uint32_t button;
    int x = 0, y = 0, width = 0;
    int32_t layout = -1, swapped = -1;
    std::vector<uint32_t> dots{};
    static constexpr int kHeight = 44;

    void look() {
        if (layout == host->button_layout && swapped == host->confirm_swapped) return;
        layout = host->button_layout;
        swapped = host->confirm_swapped;
        int32_t wide = 0;
        dots.resize(host->button_icon(button, kHeight, nullptr, 0, &wide) / 4);
        width = wide;
        if (!dots.empty()) host->button_icon(button, kHeight, reinterpret_cast<uint8_t*>(dots.data()), dots.size() * 4, nullptr);
    }

    void draw(uint32_t* out, int stride, int w, int h) const {
        for (int j = 0; j < kHeight && y + j < h; ++j)
            for (int i = 0; i < width && x + i < w; ++i) {
                const uint32_t c = dots[j * width + i], a = c >> 24;
                uint32_t& d = out[(y + j) * stride + x + i];
                auto mix = [&](int s) { return ((c >> s & 0xff) * a + (d >> s & 0xff) * (255 - a)) / 255 << s; };
                d = 0xff000000u | mix(0) | mix(8) | mix(16);
            }
    }
};

struct Game {
    float x = 150, y = 90, coin_x = 60, coin_y = 60, still = 0;
    int coins = 0;
    uint32_t last = 0;
    unsigned seed = 7;
    std::string speed = "normal", name, name_file;
    const bool v6 = host->sdk_version >= 6;
    bool typing = false;
    std::vector<Icon> icons;
    const bool v8 = host->sdk_version >= 8;
    struct Finger { bool down = false; float x = 0, y = 0; };
    std::array<Finger, 16> fingers{};
    int leads = -1;   // the finger the player follows
    std::string viewport;

    Game() {
        speed = host->get_tweak("speed", "normal");
        name_file = std::string(host->cow_save_dir) + "/name.txt";
        if (FILE* f = std::fopen(name_file.c_str(), "rb")) {
            char b[64] = {};
            std::fread(b, 1, sizeof b - 1, f);
            std::fclose(f);
            name = b;
        }
        if (v6) icons = {{PARADOX_BTN_A}, {PARADOX_BTN_X}, {PARADOX_BTN_Y}, {PARADOX_BTN_LB}};
    }

    float pace() const { return speed == "slow" ? 60.f : speed == "fast" ? 180.f : 110.f; }

    /** The launcher's keyboard asks for the player's name. */
    void ask_name() {
        ParadoxTextRequest r{};
        r.size = sizeof r;
        r.title = "Your name";
        r.text = name.c_str();
        r.hint = "Shown next to your coins";
        r.max_length = 12;
        typing = host->text_begin(&r) != 0;
    }

    /** What changed outside the game since the last frame. True while the game should stand still. */
    bool outside() {
        if (!v6) return false;
        char key[64], value[64];
        while (host->next_setting(key, sizeof key, value, sizeof value))
            if (std::strcmp(key, "speed") == 0) speed = value;
        char typed[64];
        switch (typing ? host->text_poll(typed, sizeof typed) : PARADOX_TEXT_IDLE) {
            case PARADOX_TEXT_OPEN: break;
            case PARADOX_TEXT_DONE:
                name = typed;
                if (FILE* f = std::fopen(name_file.c_str(), "wb")) { std::fwrite(name.data(), 1, name.size(), f); std::fclose(f); }
                [[fallthrough]];
            default: typing = false;
        }
        for (auto& i : icons) i.look();
        return typing || host->menu_open;
    }

    /** Its own touch buttons, and the fingers beside them: whoever taps the field walks there. */
    void touch() {
        if (!v8) return;
        const std::string now = host->get_setting("touch_viewport", "");
        float w = 0, h = 0, top = 0, left = 0, bottom = 0, right = 0;
        std::sscanf(now.c_str(), "%f %f %f %f %f %f", &w, &h, &top, &left, &bottom, &right);
        if (w > 0 && h > 0 && now != viewport) {
            viewport = now;
            char json[512];
            std::snprintf(json, sizeof json,
                R"({"touch":true,"stick":{"x":%.0f,"y":%.0f,"w":120},"controls":[{"x":%.0f,"y":%.0f,"w":72,"h":72,"bits":%u,"label":"Run"},)"
                R"({"x":%.0f,"y":%.0f,"w":72,"h":48,"label":"Menu","guide":true}]})",
                left + 24, h - bottom - 164, w - right - 100, h - bottom - 120, PARADOX_BTN_A, w / 2 - 36, top + 8);
            host->set_touch_layout(json);
        }
        ParadoxTouch t;
        while (host->next_touch(&t)) {
            if (t.what == PARADOX_TOUCH_DOWN) leads = t.finger;
            else if (t.what >= PARADOX_TOUCH_UP && t.finger == leads) leads = -1;
            fingers[t.finger] = {t.what < PARADOX_TOUCH_UP, t.x / w * W, t.y / h * H};
        }
    }

    void unlock(const char* id, const char* title, int points) { host->unlock_achievement(id, title, points); }

    void step(float dt) {
        AuroraGamepadState pad{};
        host->poll_gamepad(0, &pad);
        float dx = pad.left_x / 32768.f, dy = -pad.left_y / 32768.f;
        if (std::hypot(dx, dy) < 0.2f) dx = dy = 0;
        if (pad.buttons & PARADOX_BTN_DPAD_LEFT) dx = -1;
        if (pad.buttons & PARADOX_BTN_DPAD_RIGHT) dx = 1;
        if (pad.buttons & PARADOX_BTN_DPAD_UP) dy = -1;
        if (pad.buttons & PARADOX_BTN_DPAD_DOWN) dy = 1;
        if (leads >= 0 && dx == 0 && dy == 0) {
            const float to_x = fingers[leads].x - x - 6, to_y = fingers[leads].y - y - 6, far = std::hypot(to_x, to_y);
            if (far > 2) { dx = to_x / far; dy = to_y / far; }
        }
        const float v = pace() * (pad.buttons & PARADOX_BTN_A ? 1.7f : 1.f);
        x = std::clamp(x + dx * v * dt, 4.f, W - 16.f);
        y = std::clamp(y + dy * v * dt, 20.f, H - 16.f);
        still = dx == 0 && dy == 0 ? still + dt : 0;
        if (still > 10) unlock("patience", "Patience", 15);   // the launcher counts it only once
        if (std::abs(x - coin_x) < 11 && std::abs(y - coin_y) < 11) {
            ++coins;
            seed = seed * 1103515245u + 12345u;
            coin_x = 12.f + (seed >> 8) % (W - 32);
            coin_y = 26.f + (seed >> 18) % (H - 48);
            if (coins == 1) unlock("first_coin", "First coin", 10);
            if (coins == 10) unlock("ten_coins", "Ten coins", 25);
        }
        const uint32_t pressed = pad.buttons & ~last;
        last = pad.buttons;
        if (pressed & PARADOX_BTN_X) coins = 0;
        if (v6 && pressed & PARADOX_BTN_Y) ask_name();
        if (v6 && pressed & PARADOX_BTN_LB) {
            // The game's own way to change it: the launcher is told, so its list says the same.
            speed = speed == "slow" ? "normal" : speed == "normal" ? "fast" : "slow";
            host->report_setting("speed", speed.c_str());
        }
    }

    void draw(double t, bool waits) {
        std::fill(screen.begin(), screen.end(), kBack);
        for (int i = 0; i < W; i += 20) box(i, 16, 1, H, kGrid);
        for (int j = 16; j < H; j += 20) box(0, j, W, 1, kGrid);
        const int wide = 2 + static_cast<int>(std::abs(std::sin(t * 4)) * 6);
        box(static_cast<int>(coin_x) + 5 - wide / 2, static_cast<int>(coin_y), wide, 10, kCoin);
        box(static_cast<int>(coin_x) + 5 + wide / 2, static_cast<int>(coin_y) + 1, 1, 8, kCoinDark);
        box(static_cast<int>(x), static_cast<int>(y), 12, 12, kPlayer);
        box(static_cast<int>(x) + 1, static_cast<int>(y) + 1, 8, 2, kShine);
        box(static_cast<int>(x) + 7, static_cast<int>(y) + 4, 2, 4, kBack);
        text(6, 6, (name.empty() ? "COINS " : name + ": ") + std::to_string(coins), kText);
        text(W - 38, 6, "COIN RUN", kDim);
        for (const Finger& f : fingers) {
            if (!f.down) continue;
            const int fx = static_cast<int>(f.x), fy = static_cast<int>(f.y);
            box(fx - 9, fy - 9, 18, 1, kText); box(fx - 9, fy + 8, 18, 1, kText);
            box(fx - 9, fy - 9, 1, 18, kText); box(fx + 8, fy - 9, 1, 18, kText);
        }
        if (waits) text(W / 2 - 23, 80, "PAUSED", kText, 2);
        const std::string words[] = {"RUN", "AGAIN", "NAME", "SPEED: " + speed};
        int at = 8;
        for (size_t i = 0; i < icons.size(); ++i) {
            icons[i].x = at * Z;
            icons[i].y = (H - 14) * Z;
            at += icons[i].width / Z + 3;
            text(at, H - 11, words[i], kDim);
            at += static_cast<int>(words[i].size()) * 4 + 8;
        }
    }
};

bool present(ANativeWindow* window, const Game& game) {
    ANativeWindow_Buffer b{};
    if (ANativeWindow_lock(window, &b, nullptr) != 0) return false;
    auto* out = static_cast<uint32_t*>(b.bits);
    const int w = std::min<int>(b.width, W * Z), h = std::min<int>(b.height, H * Z);
    for (int j = 0; j < h; ++j) {
        uint32_t* row = out + static_cast<size_t>(j) * b.stride;
        if (j % Z) { std::memcpy(row, row - b.stride, sizeof(uint32_t) * w); continue; }
        for (int i = 0; i < w; ++i) row[i] = screen[j / Z * W + i / Z];
    }
    for (const auto& i : game.icons) i.draw(out, b.stride, w, h);
    return ANativeWindow_unlockAndPost(window) == 0;
}

}  // namespace

extern "C" void paradox_port_bind(const ParadoxHostApi* api) { host = api; }

extern "C" int demo_main(int, char**) {
    using clock = std::chrono::steady_clock;
    if (!host || host->sdk_version < 3) return 1;
    host->unlock_achievement("first_start", "First start", 5);
    Game game;
    ANativeWindow* window = nullptr;
    const auto start = clock::now();
    auto next = start;
    for (;;) {
        auto* now = static_cast<ANativeWindow*>(host->get_native_window());
        if (now != window) {
            if (window) ANativeWindow_release(window);
            window = now;
            if (window) ANativeWindow_setBuffersGeometry(window, W * Z, H * Z, WINDOW_FORMAT_RGBA_8888);
        } else if (now) {
            ANativeWindow_release(now);
        }
        const int fps = std::clamp(std::atoi(host->get_setting("fps_cap", "60")), 15, 240);
        const auto began = clock::now();
        const bool waits = game.outside();
        game.touch();
        if (!waits) game.step(1.f / fps);
        game.draw(std::chrono::duration<double>(began - start).count(), waits);
        const auto worked = clock::now() - began;
        if (window && present(window, game)) host->report_frame();
        if (game.v6) host->report_work(std::chrono::duration_cast<std::chrono::nanoseconds>(worked).count());
        next = std::max(next + std::chrono::nanoseconds(1'000'000'000 / fps), clock::now() - std::chrono::milliseconds(50));
        std::this_thread::sleep_until(next);
    }
}
