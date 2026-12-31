// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.runner

import android.content.SharedPreferences
import kotlin.math.exp

/**
 * What the player waits for: the start of the game, or something in it that takes long, such as opening a world (SDK v9, `report_loading`).
 * [words]: what the game calls it, empty for the start. [part]: 0 to 1000 when the game knows how far it is, else -1. [since]: when it began.
 */
internal data class LongLoad(val words: String, val part: Int, val since: Long) {

    /** How long everything took the last time, on this device. */
    class Times(private val prefs: SharedPreferences, private val game: String, /** What the pack says about the very first start, in seconds. */ private val first: Int) {
        private fun key(l: LongLoad) = if (l.words.isEmpty()) game else "$game ${l.words}"
        private fun usual(l: LongLoad) = prefs.getInt(key(l), if (l.words.isEmpty()) if (first > 0) first * 1000 else START else MIDDLE)

        fun part(l: LongLoad, now: Long): Float = if (l.part >= 0) l.part / 1000f else if (l.since == 0L) 0f else guess(now - l.since, usual(l))
        fun done(l: LongLoad, now: Long) { val took = now - l.since; if (l.since > 0 && took in 500..LONGEST) prefs.edit().putInt(key(l), took.toInt()).apply() }
    }

    companion object {
        private const val START = 12_000
        private const val MIDDLE = 60_000
        private const val LONGEST = 1_200_000L

        /** Nobody knows when it is really done. So the bar gets slower near the end, never stands still, and never says that it has arrived. */
        fun guess(ms: Long, usual: Int): Float {
            val x = ms.coerceAtLeast(0) / usual.coerceAtLeast(1).toFloat()
            return if (x < 0.9f) x else 0.9f + 0.09f * (1 - exp(-(x - 0.9f) / 0.35f))
        }
    }
}
