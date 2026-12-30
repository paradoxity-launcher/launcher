// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
// paradox_together.h over connections that behave badly. The "game" is a number that every press
// changes: if one press differs in one frame, it never matches again. Time is simulated, so an hour
// of play takes a second.
//   clang-cl /std:c++17 /O2 /EHsc /I ../include together_tests.cpp && together_tests.exe [seeds]
#include "paradox_together.h"
#include <cstdio>
#include <cstdlib>
#include <map>
#include <memory>
#include <random>

using paradox::Together;
using Pad = Together::Pad;
using Bytes = Together::Bytes;
using Ms = int64_t;

static int failed = 0;
#define CHECK(x, ...) do { if (!(x)) { ++failed; std::printf("FAILED %s:%d %s ", __FILE__, __LINE__, #x); std::printf(__VA_ARGS__); std::printf("\n"); } } while (0)

struct Net {   // one connection: whole messages, in order, late, sometimes stuck (what TCP makes of a lost packet)
    std::mt19937& rng;
    Ms base = 30, jitter = 10, stall = 400;
    double stallChance = 0.002;
    size_t bytesPerMs = 600;
    struct Way { std::deque<std::pair<Ms, Bytes>> on; Ms last = 0; double busy = 0; size_t queued = 0; } way[2];
    bool up = false;
    bool give(int dir, const uint8_t* p, size_t n, bool bulk, Ms now) {
        Way& w = way[dir];
        if (!up) return false;
        if (bulk && w.queued > 128 * 1024) return false;
        w.busy = std::max(w.busy, (double)now) + (double)n / bytesPerMs;
        Ms at = (Ms)w.busy + base + (jitter ? (Ms)(rng() % jitter) : 0);
        if ((rng() % 100000) < stallChance * 100000) at += stall;
        w.last = std::max(w.last, at);
        w.on.push_back({w.last, Bytes(p, p + n)});
        w.queued += n;
        return true;
    }
};

struct Game {   // both devices: state, frames, a pacer at 30 per second that can run faster when behind
    Together::Role role;
    std::unique_ptr<Together> t;
    uint64_t state = 1;
    uint32_t f = 0;
    Ms nextAt = 0;
    double speed = 3;   // how much faster than the game this device could run it
    bool inFrame = false, away = false, alive = true;
    std::map<uint32_t, uint64_t> seen;        // state before each frame
    std::map<uint32_t, uint64_t> moments;     // host: state after that frame
    int packing = 0; uint32_t packedFrame = 0; Bytes packBytes;
    long waited = 0, longest = 0, thisWait = 0;
    uint64_t bothPlayed = 0;
    uint32_t lastPressed = 0;
};

struct World {
    std::mt19937 rng;
    Net net{rng};
    Ms now = 1000;
    Game host, guest;
    size_t momentSize = 9 << 20;
    bool corrupt = false;   // the guest's game goes wrong by itself
    int compared = 0;
    explicit World(unsigned seed) : rng(seed) {
        host.role = Together::Role::HOST; guest.role = Together::Role::FRIEND;
        make(host, 0); make(guest, 1);
    }
    void make(Game& g, int dir) {
        g.t = std::make_unique<Together>(g.role, [this, dir](const uint8_t* p, size_t n, bool bulk) { return net.give(dir, p, n, bulk, now); });
        g.t->hello = {1, 2, 3};
        g.t->greet = [](const uint8_t* p, size_t n) -> uint8_t { return n == 3 && p[0] == 1 ? 0 : 7; };
    }
    void connect() { net.up = true; host.t->opened(now); guest.t->opened(now); }
    void drop() { net.up = false; for (auto& w : net.way) { w.on.clear(); w.queued = 0; } host.t->closed(now); guest.t->closed(now); }
    void deliver() {
        for (int d = 0; d < 2; ++d) {
            Game& to = d ? host : guest;
            auto& w = net.way[d];
            while (!w.on.empty() && w.on.front().first <= now) {
                Bytes b = std::move(w.on.front().second); w.on.pop_front(); w.queued -= b.size();
                to.t->hear(b.data(), b.size(), now);
            }
        }
    }
    static uint64_t mix(uint64_t s, const Together::Both& b) {
        for (const Pad* p : {&b.host, &b.guest}) {
            const uint64_t v = p->buttons | (uint64_t)(uint16_t)p->lx << 32 | (uint64_t)p->here << 48 | (uint64_t)p->lt << 56;
            s = (s ^ v) * 0x9E3779B97F4A7C15ull; s ^= s >> 31;
        }
        return s;
    }
    void step(Game& g) {   // one millisecond of one device
        if (!g.alive) return;
        g.t->pump(now);
        if (g.packing && --g.packing == 0) g.t->momentPacked(g.packedFrame, g.packBytes);
        if (g.away) return;
        if (!g.inFrame) {
            if (now < g.nextAt) return;
            if (g.role == Together::Role::FRIEND && g.f == 0 && !g.t->momentHere()) return;   // boots, then waits
            ++g.f; g.inFrame = true; g.thisWait = 0;
            Pad p; p.buttons = g.lastPressed = (rng() % 4 == 0) ? 1u << (rng() % 16) : g.lastPressed; p.lx = (int16_t)rng(); p.lt = (uint8_t)(rng() & 1);
            g.t->local(g.f, p, now);
        }
        const bool here = g.t->momentHere();
        if (!here && !g.t->ready(g.f, now)) { ++g.waited; g.longest = std::max(g.longest, ++g.thisWait); return; }
        if (g.t->over() && g.role == Together::Role::FRIEND) { g.alive = false; return; }
        if (!here) {
            if (corrupt && g.role == Together::Role::FRIEND && rng() % 400 == 0) g.state ^= 1;
            g.seen[g.f] = g.state;
            const auto b = g.t->take(g.f, g.state, now);
            g.state = mix(g.state, b);
            if (g.t->together()) ++g.bothPlayed;
        }
        const double pace = g.t->pace(g.f, now);
        const Ms work = (Ms)(33.4 / g.speed);
        g.nextAt = pace < 0 ? now + work : std::max(now + work, std::max(g.nextAt, now - 100) + 33 + (now % 3 == 0) + (Ms)pace);
        g.inFrame = false;
        if (here) {   // between two steps
            Bytes b = g.t->momentBytes();
            uint64_t s = 0; std::memcpy(&s, b.data(), 8);
            g.state = s; g.f = g.t->momentFrame(); g.seen.clear(); wrongSince = 0; wrongFrames = 0;
            g.t->momentLoaded(true);
            g.nextAt = now + 60;
        } else if (g.t->wantsMoment()) {
            g.t->momentTaken(g.f); g.packedFrame = g.f; g.packing = 200;
            g.packBytes.assign(momentSize, 0); std::memcpy(g.packBytes.data(), &g.state, 8);
        }
    }
    // Every frame both have computed must have started from the same state.
    Ms wrongSince = 0;
    int wrongFrames = 0, mostWrong = 0;   // frames a friend saw that never happened, until the repair
    void compare(bool mayDiffer = false) {
        while (!guest.seen.empty() && !host.seen.empty()) {
            const auto it = guest.seen.begin();
            const auto h = host.seen.find(it->first);
            if (h == host.seen.end()) { if (it->first < host.seen.begin()->first) { guest.seen.erase(it); continue; } break; }
            // A friend who played on with presses that never arrived is wrong until the next moment.
            if (h->second != it->second) {
                if (!wrongSince) wrongSince = now;
                mostWrong = std::max(mostWrong, ++wrongFrames);
                if (!mayDiffer) CHECK(wrongFrames != 91, "the friend saw 3 seconds that never happened");
            }
            ++compared;
            const uint32_t f = it->first;
            guest.seen.erase(it);
            host.seen.erase(host.seen.begin(), host.seen.lower_bound(f > 3000 ? f - 3000 : 0));
        }
    }
    void run(Ms time, bool mayDiffer = false) {
        for (const Ms end = now + time; now < end; ++now) {
            deliver(); step(host); step(guest);
            if (now % 256 == 0) compare(mayDiffer);
        }
        compare(mayDiffer);
    }
    bool together() { return host.t->state(now) == Together::Now::TOGETHER && guest.t->state(now) == Together::Now::TOGETHER; }
};

static void joins() {
    for (Ms base : {5, 30, 80, 150}) for (Ms jitter : {0, 15, 60}) {
        World w((unsigned)(base * 100 + jitter));
        w.net.base = base; w.net.jitter = jitter; w.net.stallChance = 0;
        w.run(20000);
        const long before = w.host.waited;
        w.connect();
        Ms took = 0;
        while (!w.together() && took < 60000) { w.run(100); took += 100; }
        CHECK(w.together(), "one way %d ms, jitter %d", (int)base, (int)jitter);
        CHECK(w.host.waited - before < 700, "the host's game stood still for %ld ms while a friend joined", w.host.waited - before);
        w.run(20000);   // the delay finds its place
        w.host.waited = w.guest.waited = w.host.longest = w.guest.longest = 0;
        const uint32_t f = w.host.f;
        w.run(60000);
        const double fps = (w.host.f - f) / 60.0;
        std::printf("one way %3d ms +%2d: joined in %4.1f s, delay %d and %d frames, %.1f fps, waited %ld and %ld ms in a minute, longest %ld\n",
            (int)base, (int)jitter, took / 1000.0, w.host.t->delayFrames(), w.guest.t->delayFrames(), fps, w.host.waited, w.guest.waited, std::max(w.host.longest, w.guest.longest));
        CHECK(w.together(), "after a minute"); CHECK(fps > 29.3, "%.1f", fps);
        CHECK(w.host.t->freshMoments() == 0, "needed %u fresh moments", w.host.t->freshMoments());
        CHECK(std::abs((int)w.host.f - (int)w.guest.f) <= 6, "%u and %u", w.host.f, w.guest.f);
        CHECK(w.compared > 2000, "%d", w.compared); CHECK(!w.wrongSince, "the games differed");
    }
}

static void slowFriend() {   // a phone that can only just keep up, on a slow line
    World w(5); w.guest.speed = 1.25; w.net.bytesPerMs = 150; w.net.base = 60;
    w.connect(); w.run(420000);
    CHECK(w.together(), "a slow friend never got level");
    w.net.bytesPerMs = 600;
}

static void away() {
    World w(6); w.connect(); w.run(30000); CHECK(w.together(), "");
    // The friend's screen goes off for 5 seconds, then for 40.
    for (Ms t : {5000, 40000}) {
        const uint32_t f = w.host.f; const long waited = w.host.waited;
        w.guest.t->aside(true); w.guest.away = true; w.run(t);
        CHECK(w.host.f - f > (uint32_t)(t / 34) * 9 / 10, "the host's game stood still: %u frames in %d ms", w.host.f - f, (int)t);
        CHECK(w.host.waited - waited < 400, "%ld", w.host.waited - waited);
        CHECK(w.host.t->state(w.now) == Together::Now::AWAY, "");
        w.guest.t->aside(false); w.guest.away = false; w.run(30000);
        CHECK(w.together(), "after %d ms away", (int)t);
    }
    // The host's goes off: the friend waits, nothing is lost.
    const unsigned fresh = w.host.t->freshMoments();
    w.host.t->aside(true); w.host.away = true; w.run(60000);
    CHECK(w.guest.t->state(w.now) == Together::Now::AWAY, "");
    CHECK(!w.guest.t->over(), "");
    w.host.t->aside(false); w.host.away = false; w.run(10000);
    CHECK(w.together(), "the host is back"); CHECK(w.host.t->freshMoments() == fresh, "");
    w.host.t->aside(true); w.host.away = true; w.run(301000);
    CHECK(w.guest.t->ending() == Together::End::GONE, "a friend may not wait for ever");
}

static void goes() {
    World w(7); w.connect(); w.run(30000);
    w.guest.t->leave(); w.guest.alive = false; w.run(500);
    CHECK(w.host.t->ending() == Together::End::LEFT, "");
    const uint32_t f = w.host.f; w.run(10000); CHECK(w.host.f - f > 290, "%u", w.host.f - f);
    World v(8); v.connect(); v.run(30000); v.host.t->leave(); v.host.alive = false; v.run(500);
    CHECK(v.guest.t->ending() == Together::End::LEFT, "");
    // Without a word: the app was killed.
    World k(9); k.connect(); k.run(30000); k.host.alive = false; k.run(16500);
    CHECK(k.guest.t->ending() == Together::End::GONE, "");
    World g(10); g.connect(); g.run(30000); g.guest.alive = false; g.run(3000);
    CHECK(!g.host.t->over(), ""); { const uint32_t a = g.host.f; g.run(10000); CHECK(g.host.f - a > 290, "%u", g.host.f - a); }
}

static void lost() {   // the connection goes and comes back
    World w(11); w.connect(); w.run(30000); CHECK(w.together(), "");
    for (Ms gap : {300, 5000, 70000}) {
        w.drop(); const uint32_t f = w.host.f; w.run(gap);
        CHECK(w.host.f - f + 8 > (uint32_t)(gap / 34), "%u frames in %d ms", w.host.f - f, (int)gap);
        w.connect(); w.run(40000); CHECK(w.together(), "after %d ms without a connection", (int)gap);
    }
}

static void differ() {
    World w(12); w.connect(); w.run(30000);
    w.guest.state ^= 4;   // once: it is noticed and repaired
    w.run(40000, true); w.guest.seen.clear(); w.run(5000);
    CHECK(w.together(), ""); CHECK(w.host.t->freshMoments() == 1, "%u", w.host.t->freshMoments());
    CHECK(w.guest.state != 0 && w.host.t->ending() == Together::End::NONE, "");
    World v(13); v.corrupt = true; v.connect(); v.run(400000, true);   // always: it ends instead of repairing for ever
    CHECK(v.host.t->ending() == Together::End::DIFFERENT, "%d", (int)v.host.t->ending());
    CHECK(v.guest.t->ending() == Together::End::DIFFERENT, "the other side knows why: %d", (int)v.guest.t->ending());
    World u(14); u.guest.t->hello = {9, 9, 9}; u.connect(); u.run(2000);
    CHECK(u.host.t->ending() == Together::End::REFUSED && u.guest.t->ending() == Together::End::REFUSED && u.guest.t->refusal() == 7, "");
}

static int worst = 0;
static void storm(unsigned seed) {   // everything at once, at random
    World w(seed);
    w.momentSize = 1 << 20;
    w.net.base = 5 + w.rng() % 120; w.net.jitter = w.rng() % 60; w.net.stallChance = (w.rng() % 10) / 1000.0; w.net.stall = 100 + w.rng() % 3000;
    w.net.bytesPerMs = 100 + w.rng() % 1500; w.guest.speed = 1.3 + (w.rng() % 30) / 10.0;
    w.run(w.rng() % 5000); w.connect();
    for (int i = 0; i < 25; ++i) {
        switch (w.rng() % 6) {
        case 0: w.guest.away = !w.guest.away; w.guest.t->aside(w.guest.away); break;
        case 1: w.host.away = !w.host.away; w.host.t->aside(w.host.away); break;
        case 2: w.drop(); w.run(w.rng() % 4000); w.connect(); break;
        case 3: w.net.base = 5 + w.rng() % 200; break;
        case 4: w.drop(); w.connect(); break;
        default: break;
        }
        w.run(200 + w.rng() % 9000);
    }
    if (w.guest.away) { w.guest.away = false; w.guest.t->aside(false); }
    if (w.host.away) { w.host.away = false; w.host.t->aside(false); }
    w.net.stallChance = 0; w.net.base = 30; w.net.jitter = 10; w.net.bytesPerMs = 1000; w.guest.speed = 3;
    w.run(60000);
    CHECK(w.host.t->ending() == Together::End::NONE, "storm %u ended with %d", seed, (int)w.host.t->ending());
    worst = std::max(worst, w.mostWrong);
    CHECK(!w.wrongSince, "storm %u ends with two different games", seed);
    CHECK(w.together(), "storm %u: host %d, friend %d (%u and %u)", seed, (int)w.host.t->state(w.now), (int)w.guest.t->state(w.now), w.host.f, w.guest.f);
}

static void nonsense(unsigned seed) {   // the other side is a liar: changed, cut and invented messages
    World w(seed); w.momentSize = 200000; w.connect();
    for (int i = 0; i < 400; ++i) {
        w.run(w.rng() % 60, true);
        const int d = (int)(w.rng() % 2);
        auto& on = w.net.way[d].on;
        Bytes b;
        if (!on.empty() && w.rng() % 3) { b = on.back().second; const int n = 1 + (int)(w.rng() % 4); for (int k = 0; k < n && !b.empty(); ++k) b[w.rng() % b.size()] = (uint8_t)w.rng(); if (w.rng() % 4 == 0) b.resize(w.rng() % (b.size() + 1)); }
        else { b.resize(w.rng() % 64); for (auto& x : b) x = (uint8_t)w.rng(); if (!b.empty()) b[0] = (uint8_t)(w.rng() % 18); }
        (d ? w.host : w.guest).t->hear(b.data(), b.size(), w.now);
        if (w.host.t->over() || w.guest.t->over()) break;
    }
}

int main(int argc, char** argv) {   // [how many] [the first]
    const unsigned seeds = argc > 1 ? (unsigned)std::atoi(argv[1]) : 60, first = argc > 2 ? (unsigned)std::atoi(argv[2]) : 1;
    joins(); slowFriend(); away(); goes(); lost(); differ();
    for (unsigned s = first; s < first + seeds && failed < 20; ++s) storm(s);
    for (unsigned s = first; s < first + seeds * 10 && failed < 20; ++s) nonsense(s);
    std::printf("most frames a friend saw that never happened, in all storms: %d\n", worst);
    std::printf(failed ? "%d checks failed\n" : "all passed (%d failed)\n", failed);
    return failed != 0;
}
