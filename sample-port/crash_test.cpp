// SPDX-License-Identifier: MIT
// Copyright 2026 Paradoxity and contributors
// Crash test port: crashes on purpose so the launcher's crash path, and reading its report on the PC,
// can be checked end to end.
#include "paradox_port.h"

#include <android/log.h>

static const ParadoxHostApi* host = nullptr;

extern "C" void paradox_port_bind(const ParadoxHostApi* api) {
    host = api;
}

struct Player {
    int health;
    Player* next;
};

// noinline keeps each function as its own frame in the backtrace.
extern "C" __attribute__((noinline)) int Player_Update(Player* p) {
    return p->next->health + 1;          // p->next is null: SIGSEGV here
}

extern "C" __attribute__((noinline)) int Game_Tick(Player* p) {
    return Player_Update(p) * 2;
}

extern "C" int aurora_main(int, char**) {
    if (host) host->log(ANDROID_LOG_WARN, "Crash test: dereferencing a null pointer in Player_Update on purpose.");
    static Player player{100, nullptr};
    volatile int r = Game_Tick(&player);
    return r;
}
