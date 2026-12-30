// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.feel

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs
import kotlin.math.min

/**
 * The title music of the game somebody stays on: quietly, and again and again as long as they stay. Who turns the row quickly hears none of it.
 * All its rules are here. What it plays on is an [Instrument], so they can be tested. Used on the main thread only.
 */
class TitleMusic(private val scope: CoroutineScope, private val on: Instrument, private val now: () -> Long = SystemClock::elapsedRealtime) {
    interface Instrument {
        /** False while the player's own music plays. */
        fun free(): Boolean
        /** Null when it can't be played. [over]: somebody else wants to be heard, or the file broke. */
        suspend fun open(file: File, over: () -> Unit): Tune?
    }

    interface Tune {
        /** At its end it begins again by itself. False: Android says no. */
        fun play(): Boolean
        fun pause()
        fun rewind()
        /** 0 to 1. */
        fun loud(v: Float)
        fun close()
    }

    private var wanted: File? = null
    private var level = 0f
    private var job: Job? = null
    private var fading: Job? = null

    private var tune: Tune? = null
    private var file: File? = null
    private var plays = false
    private var loud = 0f
    private var left = 0L

    /** What belongs to the page in front, or null: silence. Says the same as long as nothing changes, and may be asked as often as one likes. */
    fun want(next: File?, level: Float = HOME) {
        val same = next == wanted
        if (same && level == this.level) return
        this.level = level
        // The same music on another page: only its loudness changes. Before it began, or after somebody else took over, there is nothing to do.
        if (same) { if (plays) turn(500); return }
        wanted = next
        job?.cancel(); fading?.cancel()
        job = scope.launch {
            val since = now()
            if (plays) { fade(0f, OUT); hush() }
            if (next == null) { delay(KEEP); close(); return@launch }
            delay((STAY - (now() - since)).coerceAtLeast(0))
            if (!on.free()) return@launch
            // Somebody who only looked at the next game for a moment hears it go on.
            if (file != next || tune == null) { close(); tune = on.open(next, ::over)?.also { file = next } } else if (now() - left > BACK) tune?.rewind()
            val t = tune ?: return@launch
            loud = 0f; t.loud(0f)
            plays = t.play()
            if (plays) turn(IN)
        }
    }

    /** Then it stays silent, until somebody was on another page and comes back. */
    private fun over() { job?.cancel(); fading?.cancel(); hush(); close() }

    /** On its way to [level], whatever was going on before. */
    private fun turn(ms: Long) { fading?.cancel(); fading = scope.launch { fade(level, ms) } }

    private fun hush() { if (plays) { plays = false; left = now(); tune?.pause() } }
    private fun close() { tune?.close(); tune = null; file = null; plays = false }

    /** From where it is to [to]. The whole way takes [ms], a part of it less. */
    private suspend fun fade(to: Float, ms: Long) {
        val from = loud
        val whole = if (to == 0f) level.coerceAtLeast(from) else to
        val time = if (whole <= 0f) 0L else (ms * abs(to - from) / whole).toLong().coerceAtMost(ms)
        val begin = now()
        while (true) {
            val gone = now() - begin
            if (gone >= time) break
            loud = from + (to - from) * gone / time
            tune?.loud(loud)
            delay(min(16, time - gone))
        }
        loud = to; tune?.loud(to)
    }

    companion object {
        /** Its files are at -23 LUFS (the kit's docs/SKINS.md section 6). */
        const val HOME = 0.5f
        const val PAGE = 0.28f
        private const val STAY = 600L
        private const val IN = 1100L
        private const val OUT = 450L
        /** Back within this time: it goes on where it was. */
        private const val BACK = 6000L
        /** Silent for so long: its memory is given back. */
        private const val KEEP = 8000L
    }
}
