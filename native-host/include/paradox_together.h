// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Paradoxity. This file may go into any game for the launcher, whatever its licence is.

// Two players, two devices, one game. For every port whose game does exactly the same when it gets
// the same presses. C++17, header only; it is compiled into the port, so both sides always speak the
// same version of it.
//
// Both devices run the whole game. For every frame they agree on the presses of both players, and
// only those travel. The host's game is the real one:
//
//   - A friend gets one MOMENT of the running game, then every frame since, and runs after the host
//     until they are level. From an announced frame on their own presses count too.
//   - Whatever goes wrong (a slow or lost connection, a phone call, two games that differ), the host
//     plays on alone and the friend catches up, or gets a fresh moment. There is no other repair.
//
// This class knows no network, no clock and no thread. The port calls it from its game thread:
//
//   each frame `f`, before the game reads its controllers:
//       t.local(f, my pad, now);
//       while (!t.ready(f, now)) { give it what the network has: t.hear(...); t.pump(now); sleep 1 ms }
//       Both pads = t.take(f, hash of the game's state, now);
//       pace the frame by t.pace(f, now): milliseconds to add; below 0: don't wait at all
//   host:   if (t.wantsMoment()) take one as it is after frame f, t.momentTaken(f), and when it is
//           packed t.momentPacked(f, bytes)
//   friend: if (t.momentHere()) unpack and load t.momentBytes(), then t.momentLoaded(good)
//
// Everything that arrives comes from somebody else's device. A message that can't be right ends it.
#pragma once
#include <algorithm>
#include <array>
#include <cstdint>
#include <cstring>
#include <deque>
#include <functional>
#include <utility>
#include <vector>

namespace paradox {

struct TogetherLimits {
    int frameMs1000 = 33367;            // one frame of the game, in microseconds
    int64_t notice = 500, patience = 2000;   // waiting: when to say so, when the host plays on alone
    int64_t stay = 60000;                    // so long the friend's hero stands there without them
    int64_t hostGone = 300000;               // the friend waits so long for a host who is away
    int64_t silence = 15000;                 // and so long for one who says nothing at all
    int follow = 600;                   // frames the friend may fall back further before a new moment is quicker
    int mostDelay = 10;                 // frames
    size_t mostMoment = 48u << 20;
};

class Together {
public:
    using Bytes = std::vector<uint8_t>;
    using Ms = int64_t;

    enum class Role : uint8_t { HOST, FRIEND };
    // A controller as the port got it from the launcher. `here`: this player is in the game.
    struct Pad {
        uint32_t buttons = 0;
        int16_t lx = 0, ly = 0, rx = 0, ry = 0;
        uint8_t lt = 0, rt = 0, here = 0;
        bool operator==(const Pad& o) const {
            return buttons == o.buttons && lx == o.lx && ly == o.ly && rx == o.rx && ry == o.ry && lt == o.lt && rt == o.rt && here == o.here;
        }
        bool operator!=(const Pad& o) const { return !(*this == o); }
    };
    struct Both { Pad host, guest; };

    enum class Now : uint8_t {
        ALONE,      // host: nobody is here. Friend: not connected (yet, or again)
        JOINING,    // the moment is under way: percent()
        CATCHING,   // the friend runs after the host
        TOGETHER,
        WAITING,    // for the other one's presses, longer than one would notice
        AWAY,       // the other one said so: their screen is off, or the host's Paradox menu is open
        ENDED,      // for good: ending()
    };
    enum class End : uint8_t { NONE, LEFT, VERSION, DIFFERENT, BROKEN, REFUSED, GONE };

    using Limits = TogetherLimits;

    // `send` puts one message on its way, whole and in order. With `bulk` it may answer false: enough
    // is waiting already. Without, false means the connection is gone.
    Together(Role role, std::function<bool(const uint8_t*, size_t, bool bulk)> send, Limits limits = Limits())
        : role(role), send(std::move(send)), limit(limits) {}

    // What this side tells about its game (version, settings); the other's lands in `greet`, which
    // answers 0 when they fit. Host and friend both hear the other's.
    Bytes hello;
    std::function<uint8_t(const uint8_t*, size_t)> greet;

    // ---- the connection ----

    void opened(Ms now) {
        if (over()) return;
        open = true;
        lastHeard = now;
        if (role == Role::FRIEND) { forget(); greetThem(); }
    }
    void closed(Ms now) {
        if (!open) return;
        open = false;
        if (role == Role::HOST) apart(now);
        else forget();
        greeted = false;
    }
    void leave() {
        if (open && !over()) { Bytes m{BYE}; say(m); }
        if (!over()) why = End::LEFT;
    }
    // My screen is off, or my menu holds the game.
    void aside(bool on) {
        if (on == iAmAside) return;
        iAmAside = on;
        if (open && !over()) { Bytes m{ASIDE, (uint8_t)on}; say(m); }
    }

    void hear(const uint8_t* p, size_t n, Ms now) {
        if (!open || over()) return;
        lastHeard = now;
        In in{p, n};
        const uint8_t kind = in.u8();
        const bool good = role == Role::HOST ? hostHears(kind, in, now) : friendHears(kind, in, now);
        if (!good || in.bad) end(End::BROKEN);
    }

    // As often as you like, also while waiting: sends what is due.
    void pump(Ms now) {
        if (!open || over()) return;
        while (sent < packed.size()) {
            const size_t part = std::min<size_t>(PART, packed.size() - sent);
            Bytes m{PIECE, id};
            put32(m, (uint32_t)sent);
            m.insert(m.end(), packed.begin() + (long)sent, packed.begin() + (long)(sent + part));
            if (!send(m.data(), m.size(), true)) break;
            sent += part;
            if (sent == packed.size()) { Bytes().swap(packed); sent = 0; }
        }
        if (now - lastPulse >= PULSE) pulse(now);
        if (role == Role::HOST && now - lastHeard > limit.stay) end(End::GONE);
    }

    // ---- one frame ----

    void local(uint32_t f, Pad pad, Ms now) {
        frame = f;
        pad.here = 1;
        (void)now;
        if (role == Role::HOST && !linked()) delay = 0;   // what was sent ahead stays true
        if (role == Role::FRIEND && (!linked() || f + (uint32_t)delay < from)) { held = Pad{}; return; }
        if (next < f) next = f;
        // A press during a frame that gets no place of its own still counts.
        pad.buttons |= std::exchange(held.buttons, 0);
        const uint32_t until = f + (uint32_t)delay;
        if (next > until) { held.buttons = pad.buttons; return; }
        Bytes m{PADS, turn};
        put32(m, next);
        const size_t at = m.size();
        m.push_back(0);
        for (; next <= until; ++next) { mine.push(next, pad); putPad(m, pad); ++m[at]; }
        if (role == Role::FRIEND || linked()) { put32(m, frame); say(m); }
    }

    bool ready(uint32_t f, Ms now) {
        if (over()) return true;
        if (role == Role::HOST) {
            if (!linked() || f < from || theirs.has(f)) { waiting = 0; return true; }
            if (!waiting) waiting = now;
            if (!open || theyAreAside || now - waiting >= limit.patience) {
                if (open && !theyAreAside) (void)tooOften(breaks, 0, now);
                apart(now); waiting = 0; return true; }
            return false;
        }
        const bool good = !loaded ? false : f < from ? agreed.has(f) : theirs.has(f) && mine.has(f);
        if (good) { waiting = 0; return true; }
        if (!waiting) waiting = now;
        // A host who is there says something four times a second.
        const Ms since = now - (theyAreAside ? asideAt : open ? std::max(waiting, lastHeard) : waiting);
        if (since >= (theyAreAside || !open ? limit.hostGone : limit.silence)) end(End::GONE);
        return false;
    }

    // The presses of frame `f`. `hash`: anything that differs when the two games do.
    Both take(uint32_t f, uint64_t hash, Ms now) {
        Both b;
        if (role == Role::HOST) {
            b.host = mine.has(f) ? mine.at(f) : Pad{};
            b.host.here = 1;
            if (linked() && f >= from && theirs.has(f)) { b.guest = theirs.at(f); lastGuest = now; b.guest.here = 1; }
            else if (guestIn) b.guest.here = 1;   // stands still
            guestIn = b.guest.here && !over();
            if (!guestIn) b.guest = Pad{};
            if (guestIn && (!linked() || f < from) && now - lastGuest > limit.stay) { guestIn = false; b.guest = Pad{}; }
            if (following && f > moment) {
                Bytes m{FRAME, id};
                put32(m, f); putPad(m, b.host); putPad(m, b.guest);
                // A friend's presses for frames nobody waits for any more are not news.
                if (!linked() || f < from) say(m);
            }
        } else {
            if (f < from) b = agreed.has(f) ? agreed.at(f) : Both{};
            else { b.host = theirs.has(f) ? theirs.at(f) : Pad{}; b.guest = mine.has(f) ? mine.at(f) : Pad{}; b.guest.here = 1; }
        }
        used.push(f, b);
        used.keep(f, 256);
        mine.dropBelow(f + 1); theirs.dropBelow(f + 1); agreed.dropBelow(f + 1);
        check(f, hash, now);
        if (role == Role::HOST) lookAtFriend(f, now);
        done = f;
        return b;
    }

    // Milliseconds this frame should take longer, so the two games stay side by side.
    double pace(uint32_t f, Ms now) const {
        if (role == Role::FRIEND && f < from) return agreed.last() > f + 2 && agreed.any() ? -1 : 0;
        if (!linked() || f < from || !heardFrameAt) return 0;
        const double theirsNow = theirFrame + (now - heardFrameAt + rtt / 2.0) * 1000.0 / limit.frameMs1000;
        const double ahead = (double)f - theirsNow;
        return ahead > 0.75 ? std::min(5.0, ahead * 2.0) : 0;
    }

    // ---- the moment ----

    bool wantsMoment() const { return role == Role::HOST && open && !over() && greeted && wanted; }
    void momentTaken(uint32_t f) {
        wanted = false; following = true; moment = f; from = NEVER; id = id == 255 ? 1 : id + 1;
        checks.clear(); theirChecks.clear(); theirs.clear(); nearest = 1 << 30;
        Bytes().swap(packed); sent = 0;
        loaded = false;
    }
    void momentPacked(uint32_t f, Bytes bytes) {
        if (!open || over() || !following || loaded || f != moment || bytes.empty() || bytes.size() > limit.mostMoment) return;
        packed = std::move(bytes);
        sent = 0;
        Bytes m{MOMENT, id};
        put32(m, moment); put32(m, (uint32_t)packed.size());
        say(m);
    }

    bool momentHere() const { return role == Role::FRIEND && !over() && incoming && got == bytesIn.size(); }
    const Bytes& momentBytes() const { return bytesIn; }
    uint32_t momentFrame() const { return moment; }
    void momentLoaded(bool good) {
        Bytes().swap(bytesIn);
        incoming = false; got = 0;
        if (!good) { end(End::BROKEN); return; }
        frame = done = moment;
        used.clear();
        sum = 0; windowFrom = moment + 1;
        loaded = true;
        Bytes m{LOADED, id};
        say(m);
    }

    // ---- what is going on ----

    bool over() const { return why != End::NONE; }
    End ending() const { return why; }
    // The reason `greet` gave, on either side.
    uint8_t refusal() const { return reason; }
    Now state(Ms now) const {
        if (over()) return Now::ENDED;
        if (theyAreAside && (open || role == Role::FRIEND)) return Now::AWAY;
        if (waiting && now - waiting >= limit.notice && (role == Role::HOST || loaded)) return Now::WAITING;
        if (role == Role::HOST) {
            if (!open || !greeted) return Now::ALONE;
            if (!linked()) return loaded ? Now::CATCHING : Now::JOINING;
            return frame >= from ? Now::TOGETHER : Now::CATCHING;
        }
        if (!open) return Now::ALONE;
        if (!loaded) return Now::JOINING;
        return frame >= from ? Now::TOGETHER : Now::CATCHING;
    }
    int percent() const {
        const size_t all = role == Role::HOST ? packed.size() : bytesIn.size(), have = role == Role::HOST ? sent : got;
        return all ? (int)(have * 100 / all) : 0;
    }
    // Both play, and what happens in this frame happens to both.
    bool together() const { return role == Role::HOST ? linked() && frame >= from : loaded && frame >= from; }
    int delayFrames() const { return delay; }
    int roundTrip() const { return (int)rtt; }
    unsigned freshMoments() const { return repairs; }

private:
    enum : uint8_t { HELLO = 1, WELCOME, REFUSE, MOMENT, PIECE, FRAME, LOADED, FROM, PADS, APART, AGAIN, PULSE_, CHECK, ASIDE, BYE };
    static constexpr uint8_t VERSION = 1;
    static constexpr uint32_t NEVER = 0xFFFFFFFFu;
    static constexpr size_t PART = 12 * 1024, PAD_SIZE = 15, MOST_HELLO = 256;
    static constexpr uint32_t MOST_AHEAD = 4096;     // frames that may wait here
    static constexpr Ms PULSE = 250;
    static constexpr uint32_t WINDOW = 16;           // frames one check covers

    // Frames in a row, by number.
    template <class T> struct Row {
        std::deque<T> all;
        uint32_t base = 0;
        bool any() const { return !all.empty(); }
        bool has(uint32_t f) const { return !all.empty() && f >= base && f - base < all.size(); }
        const T& at(uint32_t f) const { return all[f - base]; }
        uint32_t last() const { return all.empty() ? 0 : base + (uint32_t)all.size() - 1; }
        void push(uint32_t f, const T& v) {
            if (!all.empty() && f != base + all.size()) all.clear();
            if (all.empty()) base = f;
            all.push_back(v);
        }
        void dropBelow(uint32_t f) { while (!all.empty() && base < f) { all.pop_front(); ++base; } }
        void keep(uint32_t f, uint32_t n) { if (f > n) dropBelow(f - n); }
        void clear() { all.clear(); }
    };

    struct In {
        const uint8_t* p; size_t n; bool bad = false;
        uint8_t u8() { if (!n) { bad = true; return 0; } --n; return *p++; }
        uint32_t u32() { uint32_t v = 0; for (int i = 0; i < 4; ++i) v |= (uint32_t)u8() << (8 * i); return v; }
        uint64_t u64() { const uint64_t a = u32(); return a | (uint64_t)u32() << 32; }
        Pad pad() {
            Pad q;
            q.buttons = u32();
            for (int16_t* a : {&q.lx, &q.ly, &q.rx, &q.ry}) { const uint16_t v = u8(); *a = (int16_t)(v | (uint16_t)(u8() << 8)); }
            q.lt = u8(); q.rt = u8(); q.here = u8();
            if (q.here > 1) bad = true;
            return q;
        }
    };
    static void put32(Bytes& b, uint32_t v) { for (int i = 0; i < 4; ++i) b.push_back((uint8_t)(v >> (8 * i))); }
    static void put64(Bytes& b, uint64_t v) { put32(b, (uint32_t)v); put32(b, (uint32_t)(v >> 32)); }
    static void putPad(Bytes& b, const Pad& q) {
        put32(b, q.buttons);
        for (int16_t a : {q.lx, q.ly, q.rx, q.ry}) { b.push_back((uint8_t)a); b.push_back((uint8_t)((uint16_t)a >> 8)); }
        b.push_back(q.lt); b.push_back(q.rt); b.push_back(q.here);
    }

    bool linked() const { return from != NEVER && !over(); }
    void say(const Bytes& m) { if (open) send(m.data(), m.size(), false); }
    void end(End e) {
        if (over()) return;
        if (open) { Bytes m{BYE, (uint8_t)e}; say(m); }
        why = e;
    }

    void greetThem() {
        Bytes m{HELLO, VERSION};
        m.insert(m.end(), hello.begin(), hello.end());
        say(m);
    }
    void forget() {   // friend: nothing of an old connection may be mixed with a new one
        from = NEVER; loaded = incoming = false; got = 0; id = agreedId = turn = 0;
        Bytes().swap(bytesIn);
        agreed.clear(); theirs.clear(); mine.clear(); used.clear(); theirChecks.clear();
        waiting = 0; heardFrameAt = 0; theyAreAside = false; held = Pad{}; rtt = 0; slack = 99; delay = 0;
    }

    // Host: from this frame on the friend's presses don't count. They follow the frames until they are level again.
    void apart(Ms now) {
        if (linked() && open && !over()) { Bytes m{APART}; put32(m, std::max(from, done + 1)); say(m); }
        from = NEVER; theirs.clear();   // my own for this frame are still needed
        if (!open) { following = wanted = loaded = greeted = false; Bytes().swap(packed); sent = 0; theyAreAside = false; }
        levelSince = 0;
        (void)now;
    }

    bool hostHears(uint8_t kind, In& in, Ms now) {
        switch (kind) {
        case HELLO: {
            if (in.n > MOST_HELLO + 1) return false;
            if (in.u8() != VERSION) { why = End::VERSION; return true; }
            if (const uint8_t r = greet ? greet(in.p, in.n) : 0) {
                Bytes m{REFUSE, r}; say(m);
                reason = r; why = End::REFUSED;
                return true;
            }
            in.n = 0;
            Bytes m{WELCOME, VERSION};
            m.insert(m.end(), hello.begin(), hello.end());
            say(m);
            if (iAmAside) { Bytes a{ASIDE, 1}; say(a); }
            apart(now);
            following = loaded = false; greeted = wanted = true; rtt = 0;
            return true;
        }
        case LOADED:
            if (in.u8() != id) return true;   // an older one
            if (!following || loaded) return false;
            loaded = true;
            theirFrame = moment; heardFrameAt = now;   // what they said before was about another game
            return true;
        case PADS: return hearPads(in, now);
        case AGAIN:
            if (wanted || (following && !loaded)) return true;   // one is on its way
            if (tooOften(asked, 12, now)) { end(End::BROKEN); return true; }
            ask(now);
            return true;
        case CHECK: {
            const uint32_t f = in.u32(); const uint64_t h = in.u64();
            if (in.u8() != id) return true;
            for (const auto& c : checks) if (c.first == f) { if (c.second != h) differ(now); return true; }
            if (theirChecks.size() < 64) theirChecks.push_back({f, h});
            return true;
        }
        default: return common(kind, in, now);
        }
    }

    bool friendHears(uint8_t kind, In& in, Ms now) {
        switch (kind) {
        case WELCOME:
            if (in.n > MOST_HELLO + 1) return false;
            if (in.u8() != VERSION) { why = End::VERSION; return true; }
            if (const uint8_t r = greet ? greet(in.p, in.n) : 0) { reason = r; end(End::REFUSED); }
            in.n = 0;
            return true;
        case REFUSE: reason = in.u8(); why = End::REFUSED; return true;
        case MOMENT: {
            const uint8_t n = in.u8(); const uint32_t f = in.u32(), size = in.u32();
            if (!size || size > limit.mostMoment || f >= NEVER - 1) return false;
            id = n; moment = f; got = 0; incoming = true; loaded = false; from = NEVER;
            bytesIn.assign(size, 0);
            // Frames since the moment may be here already: they were sent while it was being packed.
            theirs.clear(); mine.clear(); held = Pad{}; waiting = 0;
            if (agreedId != n) agreed.clear();
            agreed.dropBelow(f + 1);
            return true;
        }
        case PIECE: {
            const uint8_t n = in.u8(); const uint32_t at = in.u32();
            if (n != id || !incoming) return n != id || loaded;
            if (at != got || !in.n || in.n > PART || in.n > bytesIn.size() - got) return false;
            std::memcpy(bytesIn.data() + got, in.p, in.n);
            got += in.n; in.n = 0;
            return true;
        }
        case FRAME: {
            const uint8_t n = in.u8(); const uint32_t f = in.u32(); Both b; b.host = in.pad(); b.guest = in.pad();
            if (in.bad || f >= NEVER - 1) return false;
            if (n != agreedId) {   // the first after a moment that is still being packed: mine is out of date
                agreed.clear(); agreedId = n;
                if (n != id) { loaded = false; from = NEVER; }
            }
            if (loaded && f <= done) {   // I was there already, with my own presses
                if (used.has(f) && (used.at(f).guest != b.guest || used.at(f).host != b.host)) askAgain();
                return true;
            }
            if (agreed.all.size() >= 60000) return false;
            if (loaded && from == NEVER && f != (agreed.any() ? agreed.last() : done) + 1) askAgain();
            agreed.push(f, b);   // a gap starts it anew
            return true;
        }
        case FROM: {
            const uint8_t n = in.u8(), t = in.u8(); const uint32_t f = in.u32(); const uint8_t d = in.u8();
            if (n != id || !loaded) return true;
            if (f <= done || f - done > MOST_AHEAD || d > limit.mostDelay) return false;
            turn = t; from = f; next = f; mine.clear(); theirs.clear();
            delay = std::max<int>(1, d);
            slackWindows = 0; slack = 99;
            return true;
        }
        case PADS: return hearPads(in, now);
        case APART: {
            const uint32_t f = in.u32();
            if (!loaded || from == NEVER) return true;
            // Up to there both have the same presses: mine that were used, theirs that came.
            for (uint32_t k = std::max(done + 1, from); k < f && theirs.has(k) && mine.has(k); ++k) { Both b; b.host = theirs.at(k); b.guest = mine.at(k); b.guest.here = 1; agreed.push(k, b); }
            from = NEVER; mine.clear(); theirs.clear(); held = Pad{}; waiting = 0;
            return true;
        }
        default: return common(kind, in, now);
        }
    }

    bool common(uint8_t kind, In& in, Ms now) {
        switch (kind) {
        case PULSE_: {
            const uint32_t f = in.u32(), stamp = in.u32(), echo = in.u32(), kept = in.u32();
            const uint8_t s = in.u8();
            if (in.bad) return false;
            theirFrame = f; heardFrameAt = now;
            stampIn = stamp; stampAt = now;
            if (echo) {
                const uint32_t trip = (uint32_t)now - echo - kept;
                if (trip < 10000) rtt = rtt ? (rtt * 7 + trip) / 8 : trip;
            }
            if (s != 255) tune(s);
            return true;
        }
        case ASIDE: {
            const uint8_t on = in.u8();
            if (on > 1) return false;
            theyAreAside = on != 0; asideAt = now; waiting = 0;
            return true;
        }
        // Why the other side ended it: nobody should read "stopped playing" when the two games came apart.
        case BYE: why = in.n && in.u8() == (uint8_t)End::DIFFERENT ? End::DIFFERENT : End::LEFT; return true;
        default: return false;
        }
    }

    bool hearPads(In& in, Ms now) {
        const uint8_t t = in.u8();
        uint32_t f = in.u32();
        const uint8_t n = in.u8();
        if (!n || in.n != n * PAD_SIZE + 4) return false;
        const bool wantedNow = linked() && loaded && t == turn;   // not from before the last break
        for (unsigned i = 0; i < n; ++i, ++f) {
            const Pad q = in.pad();
            if (in.bad) return false;
            if (!wantedNow || f < from) continue;
            if (f != (theirs.any() ? theirs.last() + 1 : std::max(from, done + 1))) return false;
            if (f - done > MOST_AHEAD) return false;
            theirs.push(f, q);
            slack = std::min(slack, (int)std::min<uint32_t>(99, f - std::min(f, frame)));
        }
        theirFrame = in.u32(); heardFrameAt = now;
        return true;
    }

    // How many frames ahead my presses go out: as few as this connection allows. The other side says
    // how early the latest of them came.
    void tune(int s) {
        if (!linked() || frame < from + 30) return;
        if (s < 1) { delay = std::min(limit.mostDelay, delay + 1); calm = 0; }
        else if (s >= 3) { if (++calm >= 16) { delay = std::max(1, delay - 1); calm = 0; } }
        else calm = 0;
    }

    void pulse(Ms now) {
        lastPulse = now;
        Bytes m{PULSE_};
        put32(m, frame); put32(m, (uint32_t)now ? (uint32_t)now : 1); put32(m, stampIn); put32(m, stampIn ? (uint32_t)(now - stampAt) : 0);
        const bool say4 = ++slackWindows >= 4;   // once per second
        m.push_back(say4 && linked() && slack != 99 ? (uint8_t)std::max(0, slack) : 255);
        if (say4) { slack = 99; slackWindows = 0; }
        say(m);
    }

    // Host: is the friend level enough to play?
    void lookAtFriend(uint32_t f, Ms now) {
        if (!open || !following || !loaded || linked() || theyAreAside || !heardFrameAt || now - lastHeard > 1000) { levelSince = 0; return; }
        const double at = theirFrame + (now - heardFrameAt) * 1000.0 / limit.frameMs1000;
        const int trip = (int)(rtt * 1000 / limit.frameMs1000) + 1, behind = std::max(0, (int)((double)f - at));
        nearest = std::min(nearest, behind);
        if (behind > trip + 4) {
            levelSince = 0;
            if (behind > nearest + limit.follow) ask(now);
            return;
        }
        if (!levelSince) { levelSince = now; return; }
        // After a break the connection has to prove itself, longer each time.
        while (!breaks.empty() && now - breaks.front() > 120000) breaks.pop_front();
        if (now - levelSince < 300 + 1000 * (Ms)std::min<size_t>(10, breaks.size())) return;
        delay = std::min(limit.mostDelay, trip / 2 + 1);
        from = f + (uint32_t)(behind + trip + delay + 4);
        next = f + 1; mine.clear(); theirs.clear(); slack = 99; slackWindows = 0; calm = 0;
        ++turn;
        Bytes m{FROM, id, turn};
        put32(m, from); m.push_back((uint8_t)delay);
        say(m);
        lastGuest = now; levelSince = 0;
    }

    void ask(Ms now) {
        if (!greeted || wanted) return;
        if (following && !loaded) return;   // one is on its way
        apart(now);
        following = loaded = false; wanted = true; ++repairs;
    }
    void differ(Ms now) {
        if (tooOften(differences, 3, now)) { end(End::DIFFERENT); return; }
        ask(now);
    }
    static bool tooOften(std::deque<Ms>& times, size_t most, Ms now) {   // in two minutes
        while (!times.empty() && now - times.front() > 120000) times.pop_front();
        times.push_back(now);
        return times.size() > most;
    }
    // Friend: my game is no longer the host's. It stands still until the new moment is here.
    void askAgain() { loaded = false; from = NEVER; Bytes m{AGAIN}; say(m); }

    void check(uint32_t f, uint64_t hash, Ms now) {
        sum = (sum ^ hash) * 0x9E3779B97F4A7C15ull; sum ^= sum >> 29;
        if (f % WINDOW != WINDOW - 1) return;
        const uint64_t h = std::exchange(sum, 0);
        const bool whole = windowFrom + WINDOW - 1 <= f && f - (WINDOW - 1) > moment;
        windowFrom = f + 1;
        if (!whole || !open) return;
        if (role == Role::FRIEND) { if (loaded) { Bytes m{CHECK}; put32(m, f); put64(m, h); m.push_back(id); say(m); } return; }
        if (!following) return;
        for (size_t i = 0; i < theirChecks.size(); ++i)
            if (theirChecks[i].first == f) {
                const bool same = theirChecks[i].second == h;
                theirChecks.erase(theirChecks.begin() + (long)i);
                if (!same) { differ(now); return; }
                break;
            }
        checks.push_back({f, h});
        if (checks.size() > 2048) checks.pop_front();
    }

    const Role role;
    std::function<bool(const uint8_t*, size_t, bool)> send;
    const Limits limit;

    bool open = false, greeted = false, wanted = false, following = false, loaded = false, incoming = false;
    bool iAmAside = false, theyAreAside = false, guestIn = false;
    End why = End::NONE;
    uint8_t reason = 0, id = 0, turn = 0, agreedId = 0;

    uint32_t frame = 0, done = 0, from = NEVER, next = 0, moment = 0;
    Row<Pad> mine, theirs;
    Row<Both> agreed, used;
    Pad held;
    int delay = 0, slack = 99, slackWindows = 0, calm = 0;

    Bytes packed, bytesIn;
    size_t sent = 0, got = 0;

    Ms asideAt = 0, lastHeard = 0, waiting = 0, lastPulse = 0, stampAt = 0, heardFrameAt = 0, levelSince = 0, lastGuest = 0;
    uint32_t stampIn = 0, theirFrame = 0;
    int64_t rtt = 0;

    uint64_t sum = 0;
    uint32_t windowFrom = 0;
    std::deque<std::pair<uint32_t, uint64_t>> checks, theirChecks;
    std::deque<Ms> differences, asked, breaks;
    unsigned repairs = 0;
    int nearest = 1 << 30;
};

} // namespace paradox
