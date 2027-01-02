// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.library

import kotlinx.coroutines.delay
import java.io.File
import kotlin.time.TimeSource

/**
 * Sees by itself that games were put into the folders or taken out of them while the launcher is open, for example from a PC. Nobody has to know
 * that there is something to press for it.
 *
 * [files]: the packs that are there now. Only their names, sizes and times are looked at, which takes a few milliseconds. On a memory card full of
 * small files it may take seconds: then it looks less often, once a minute at the least.
 */
class FolderWatch(private val clock: TimeSource = TimeSource.Monotonic, private val files: () -> List<File>) {
    @Volatile private var read: Set<String>? = null

    /** The launcher reads the games now, and these are their files. */
    fun reads(now: List<File>) { read = marks(now) }

    /** The same files may mean something else now: [news] comes back once more. */
    fun again() { read = null }

    /** Comes back when something else is there than what was read. A file that still grows is on its way: it is waited for. */
    suspend fun news() {
        var before = read
        while (true) {
            val began = clock.markNow()
            val now = marks(files())
            if (now != read && now == before) return
            before = now
            val took = began.elapsedNow().inWholeMilliseconds
            delay(if (now == read) (took * 100).coerceIn(EVERY, SELDOM) else maxOf(SETTLED, took))
        }
    }

    private fun marks(of: List<File>): Set<String> = of.mapTo(HashSet()) { "${it.path}|${it.length()}|${it.lastModified()}" }

    companion object {
        const val EVERY = 8_000L
        const val SELDOM = 60_000L
        const val SETTLED = 2_000L
    }
}
