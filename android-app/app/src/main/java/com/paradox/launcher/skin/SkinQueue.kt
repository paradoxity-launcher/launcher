// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.skin

import android.util.Log
import com.paradox.launcher.model.GameEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

/**
 * Looks at every installed game: is the look of its page there, for the version that is installed? A game that makes its own and has none makes it
 * now, one after the other. So nobody has to do anything for it, whether a game is new, has just read its disc or got an update.
 *
 *
 * [room]: a folder to work in, on the same storage as the looks. [data]: which copy of the game the player has, as its hash. [make]: asks the game
 * ([SkinMaker]). [end]: stops that at once.
 * [able]: it could be played now, so everything is there. [done]: a new look has arrived. [plain]: it was tried often enough
 * with this copy, so the page stays as it is.
 */
internal class SkinQueue(
    private val scope: CoroutineScope,
    private val made: MadeLooks,
    private val room: File,
    private val data: (GameEntry) -> String,
    private val make: suspend (GameEntry, File) -> SkinMaker.Made,
    private val end: () -> Unit,
    private val able: (GameEntry) -> Boolean,
    private val plain: (GameEntry, String) -> Unit = { _, _ -> },
    private val done: () -> Unit
) {
    private var games = emptyList<GameEntry>()
    /** Tried since the launcher started. */
    private val tried = HashSet<String>()
    private var job: Job? = null
    private var held = false

    /** These games are here now. */
    @Synchronized
    fun look(now: List<GameEntry>) {
        games = now.filter { it.makesSkin && !it.remote }
        next()
    }

    /** A game starts, and it gets everything the device has. What was being made begins again later. */
    @Synchronized
    fun hold() {
        held = true
        job?.cancel()
        end()
    }

    /** Nothing is played any more. */
    @Synchronized
    fun go() {
        held = false
        next()
    }

    @Synchronized
    private fun next() {
        if (held || job != null) return
        val (g, copy) = games.firstNotNullOfOrNull { g ->
            val copy = data(g)
            (g to copy).takeIf { "${g.id} ${g.build} $copy" !in tried && made.wants(g.id, g.build, copy) && able(g) }
        } ?: return
        job = scope.launch(Dispatchers.IO) {
            var answer: SkinMaker.Made? = null
            try {
                room.deleteRecursively()
                room.mkdirs()
                made.begins(g.id, g.build, copy)
                answer = make(g, room)
            } finally {
                ended(g, copy, answer)
            }
        }
    }

    /** [answer] is null when it was stopped. */
    private fun ended(g: GameEntry, copy: String, answer: SkinMaker.Made?) {
        val stopped = answer == null || answer == SkinMaker.Made.Gone && synchronized(this) { held }
        val why = when {
            stopped -> null.also { made.stopped(g.id, g.build, copy) }
            answer is SkinMaker.Made.No -> answer.why
            answer == SkinMaker.Made.Gone -> "it ended without an answer"
            else -> made.take(g.id, g.build, room, copy)
        }
        room.deleteRecursively()
        if (why != null) Log.w("Paradox", "${g.id} made no look: $why")
        synchronized(this) {
            if (!stopped) tried += "${g.id} ${g.build} $copy"
            job = null
        }
        if (!stopped && why == null) done()
        if (answer is SkinMaker.Made.No && !made.wants(g.id, g.build, copy)) plain(g, copy)
        next()
    }
}
