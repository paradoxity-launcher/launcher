// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.play

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Real pictures per second. The game only tells how often it put something on the screen, and some
 * games put the same picture there several times (a 30 FPS game on a 120 Hz screen: four times).
 * No game shows more new pictures than its own limit, so a steady multiple of the limit is that.
 */
class PaceMeter(private val limit: Int) {
    private var repeats = 1
    private var candidate = 0
    private var seen = 0
    private val buckets = IntArray(MAX + 1)
    private var pictures = 0.0
    private var seconds = 0.0

    /** Call about every half second. Returns the pictures per second to show. */
    fun add(shown: Long, windowMs: Long, counts: Boolean = true): Int {
        if (windowMs <= 0) return 0
        val rate = shown * 1000.0 / windowMs
        val times = rate / limit.coerceAtLeast(1)
        val whole = times.roundToInt()
        if (whole > repeats && whole in 2..8 && abs(times - whole) < 0.08 * whole) {
            if (whole == candidate) seen++ else { candidate = whole; seen = 1 }
            if (seen >= STEADY) { repeats = whole; clear() }   // what was counted before was wrong
        } else seen = 0
        val fps = rate / repeats
        if (counts && shown > 0 && seen == 0) {
            buckets[fps.roundToInt().coerceIn(0, MAX)]++
            pictures += shown.toDouble() / repeats
            seconds += windowMs / 1000.0
        }
        return fps.roundToInt()
    }

    /** What was measured since the last call, or null when it is too little to say anything. */
    fun take(atLeastSeconds: Int = 20): Pace? {
        if (seconds < atLeastSeconds) return null
        val n = buckets.sum()
        var i = 0
        var below = 0
        while (i < MAX && below + buckets[i] <= n / 10) below += buckets[i++]
        return Pace(pictures, seconds, i).also { clear() }
    }

    private fun clear() { buckets.fill(0); pictures = 0.0; seconds = 0.0 }

    private companion object { const val MAX = 240; const val STEADY = 4 }
}

/** [low]: nine of ten moments were at least this fast. */
data class Pace(val pictures: Double, val seconds: Double, val low: Int) {
    val fps: Int get() = if (seconds > 0) (pictures / seconds).roundToInt() else 0
    operator fun plus(o: Pace): Pace {
        val s = seconds + o.seconds
        return Pace(pictures + o.pictures, s, if (s > 0) ((low * seconds + o.low * o.seconds) / s).roundToInt() else 0)
    }
}
