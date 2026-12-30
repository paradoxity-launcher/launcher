// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
// The fingers between the screen's thread and the game's (src/touch_queue.h), with fingers and games that behave badly.
//   cl /std:c++17 /O2 /EHsc touch_tests.cpp && touch_tests.exe [seeds]
#include "../src/touch_queue.h"

#include <array>
#include <atomic>
#include <cstdio>
#include <cstdlib>
#include <random>
#include <thread>
#include <vector>

using aurora::TouchQueue;

static int wrong = 0;
#define CHECK(what) do { if (!(what)) { std::printf("line %d: %s\n", __LINE__, #what); ++wrong; } } while (0)

static ParadoxTouch touch(int finger, int what, float x, float y, int64_t t) { return {finger, what, x, y, t}; }

/** What a game knows from what it was told. Says when it was told nonsense. */
struct Game {
    struct Finger { bool down = false; float x = 0, y = 0; int touches = 0; };
    std::array<Finger, 16> fingers{};
    int64_t last = 0;

    void hears(const ParadoxTouch& t) {
        Finger& f = fingers[static_cast<size_t>(t.finger)];
        CHECK(t.time_ns >= last);
        last = t.time_ns;
        if (t.what == PARADOX_TOUCH_DOWN) { CHECK(!f.down); f.down = true; ++f.touches; }
        else { CHECK(f.down); if (t.what >= PARADOX_TOUCH_UP) f.down = false; }
        f.x = t.x; f.y = t.y;
    }
    void look(TouchQueue& q) { ParadoxTouch t; while (q.next(t)) hears(t); }
};

static void moves_become_one() {
    TouchQueue q;
    q.push(touch(0, PARADOX_TOUCH_DOWN, 1, 1, 1));
    q.push(touch(0, PARADOX_TOUCH_MOVED, 2, 2, 2));
    q.push(touch(1, PARADOX_TOUCH_DOWN, 9, 9, 3));
    q.push(touch(0, PARADOX_TOUCH_MOVED, 3, 3, 4));   // not merged with the one before the second finger
    q.push(touch(1, PARADOX_TOUCH_MOVED, 8, 8, 5));
    q.push(touch(0, PARADOX_TOUCH_MOVED, 4, 4, 6));
    CHECK(q.size() == 5);
    const float x[] = {1, 2, 9, 8, 4};
    ParadoxTouch t;
    for (float want : x) { CHECK(q.next(t)); CHECK(t.x == want); }
    CHECK(!q.next(t));
}

/** Fingers at random, a game that sometimes doesn't look for a long time. */
static void any_fingers(unsigned seed) {
    std::mt19937 dice(seed);
    auto roll = [&](int n) { return static_cast<int>(dice() % static_cast<unsigned>(n)); };
    TouchQueue q;
    Game game;
    std::array<Game::Finger, 16> real{};
    const int most = 1 + roll(16), looks = 1 + roll(400);
    int64_t t = 0;
    for (int i = 0; i < 4000; ++i) {
        auto& f = real[static_cast<size_t>(roll(most))];
        const int n = static_cast<int>(&f - real.data());
        f.x = static_cast<float>(roll(900)); f.y = static_cast<float>(roll(400));
        int what = PARADOX_TOUCH_DOWN;
        if (f.down) what = roll(6) ? PARADOX_TOUCH_MOVED : roll(4) ? PARADOX_TOUCH_UP : PARADOX_TOUCH_CANCELLED;
        f.down = what < PARADOX_TOUCH_UP;
        q.push(touch(n, what, f.x, f.y, ++t));
        CHECK(q.size() <= TouchQueue::kMost);
        if (roll(looks) == 0) game.look(q);
    }
    game.look(q);
    for (size_t n = 0; n < real.size(); ++n) {
        CHECK(game.fingers[n].down == real[n].down);
        if (real[n].down) { CHECK(game.fingers[n].x == real[n].x); CHECK(game.fingers[n].y == real[n].y); }
    }
}

/** Two threads. Whoever looks in every frame misses no touch. */
static void two_threads() {
    TouchQueue q;
    Game game;
    std::atomic<bool> over{false};
    std::thread hand([&] {
        for (int i = 0; i < 20000; ++i) {
            q.push(touch(i % 3, PARADOX_TOUCH_DOWN, 0, 0, i));
            q.push(touch(i % 3, PARADOX_TOUCH_MOVED, 1, 1, i));
            q.push(touch(i % 3, PARADOX_TOUCH_UP, 2, 2, i));
            while (q.size() > 100) std::this_thread::yield();
        }
        over = true;
    });
    while (!over) game.look(q);
    hand.join();
    game.look(q);
    CHECK(game.fingers[0].touches + game.fingers[1].touches + game.fingers[2].touches == 20000);
}

int main(int argc, char** argv) {
    const int seeds = argc > 1 ? std::atoi(argv[1]) : 2000;
    moves_become_one();
    for (int s = 0; s < seeds && wrong < 20; ++s) any_fingers(static_cast<unsigned>(s));
    two_threads();
    std::printf(wrong ? "%d wrong\n" : "all fine, %d kinds of hands\n", wrong ? wrong : seeds);
    return wrong != 0;
}
