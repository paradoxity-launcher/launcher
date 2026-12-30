// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
#pragma once
// The fingers of a game that reads them itself (SDK v8). The screen's thread puts them in, the game's takes them out.
#include "../include/aurora_port.h"

#include <cstddef>
#include <cstdint>
#include <deque>
#include <mutex>

namespace aurora {

class TouchQueue {
public:
    static constexpr size_t kMost = 256;

    /** Of a finger that moves only the newest place counts. Everything else stays, in the order in which it happened. */
    void push(const ParadoxTouch& t) {
        std::lock_guard<std::mutex> lock(mutex_);
        if (t.what == PARADOX_TOUCH_MOVED) {
            for (size_t i = queue_.size(); i-- > 0 && queue_[i].what == PARADOX_TOUCH_MOVED;)
                if (queue_[i].finger == t.finger) { queue_.erase(queue_.begin() + static_cast<std::ptrdiff_t>(i)); break; }
        }
        if (queue_.size() >= kMost) forget();
        queue_.push_back(t);
    }

    bool next(ParadoxTouch& out) {
        std::lock_guard<std::mutex> lock(mutex_);
        if (queue_.empty()) return false;
        out = queue_.front();
        queue_.pop_front();
        return true;
    }

    void clear() {
        std::lock_guard<std::mutex> lock(mutex_);
        queue_.clear();
    }

    size_t size() {
        std::lock_guard<std::mutex> lock(mutex_);
        return queue_.size();
    }

private:
    /** The game has not looked for a long time, while it loads perhaps. The oldest touch that is already over goes, from
     *  its beginning to its end. One the game has heard of always comes to its end. */
    void forget() {
        for (size_t i = 0; i < queue_.size(); ++i) {
            if (queue_[i].what != PARADOX_TOUCH_DOWN) continue;
            const int32_t finger = queue_[i].finger;
            size_t end = i + 1;
            while (end < queue_.size() && !(queue_[end].finger == finger && queue_[end].what >= PARADOX_TOUCH_UP)) ++end;
            if (end == queue_.size()) continue;   // still on the screen
            for (size_t k = end + 1; k-- > i;)
                if (queue_[k].finger == finger) queue_.erase(queue_.begin() + static_cast<std::ptrdiff_t>(k));
            return;
        }
        for (size_t i = 0; i < queue_.size(); ++i)
            if (queue_[i].what == PARADOX_TOUCH_MOVED) { queue_.erase(queue_.begin() + static_cast<std::ptrdiff_t>(i)); return; }
    }

    std::mutex mutex_;
    std::deque<ParadoxTouch> queue_;
};

}  // namespace aurora
