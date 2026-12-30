// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.play

import com.paradox.launcher.model.AchievementItem

/** An achievement as the player may see it: a hidden one tells nothing before it is unlocked. */
data class AchievementView(val id: String, val title: String, val text: String, val icon: String, val points: Int, val unlocked: Boolean, val atMs: Long)

/** The list of one game, ready to show: what the player has comes first, the newest on top. */
class AchievementList(items: List<AchievementItem>) {
    val all: List<AchievementView> = items.sortedWith(compareByDescending<AchievementItem> { it.unlocked }.thenByDescending { it.unlockedAtMs }).map {
        if (it.secret) AchievementView(it.id, "Hidden achievement", "Keep playing to find it.", "lock", it.gamerscore, false, 0)
        else AchievementView(it.id, it.title, it.description, it.icon, it.gamerscore, it.unlocked, it.unlockedAtMs)
    }
    val done = items.count { it.unlocked }
    val total = items.size
    val points = items.filter { it.unlocked }.sumOf { it.gamerscore }
    val allPoints = items.sumOf { it.gamerscore }
    val part: Float get() = if (total == 0) 0f else done / total.toFloat()
    val summary: String get() = "$done of $total" + if (allPoints > 0) ", $points of $allPoints points" else ""
}

/** How fast a game will run: measured here, or expected. Never a guess dressed up as a fact. */
data class Expect(val fps: Int, val measured: Boolean) {
    val text: String get() = "About $fps FPS"
    val source: String get() = if (measured) "Measured" else "Estimate"

    companion object {
        /**
         * [chosenForPhone]: the settings are the ones picked for exactly this phone and nothing was
         * changed, so the game should reach its [limit]. For anything else nobody knows yet.
         */
        fun of(record: PlayRecord, key: String, limit: Int, chosenForPhone: Boolean): Expect? =
            record.paceFor(key)?.let { Expect(it.fps.coerceAtLeast(1), true) }
                ?: if (chosenForPhone && limit > 0) Expect(limit, false) else null
    }
}
