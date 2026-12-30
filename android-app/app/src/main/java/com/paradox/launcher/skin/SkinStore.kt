// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.skin

import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** A game that wants its look, and which build of it: every build brings its own. */
data class Wearer(val id: String, val build: String)

/**
 * The looks of the games on this device. They lie in the launcher's own folder, `skins/<game>/<build>/`, where no other app can write.
 *
 * Of every game only what its page needs is known from the start: where its logo and its picture are. Everything else is read when the page
 * comes near, and leaves the memory again when nobody looked at it for long. The pictures as big as the screen are only in memory for the game in
 * front, once the row has come to rest. Used on the main thread, read on another one.
 */
class SkinStore(
    private val root: File, reader: () -> SkinFolder, private val scope: CoroutineScope, private val worker: CoroutineDispatcher,
    /** Also reads `skins/<game>/dev/`, where a look in the making is pushed to. */
    private val making: Boolean,
    private val hear: Hear
) {
    interface Hear {
        /** A look is in memory now. */
        fun came(look: Look)
        fun left(look: String)
        /** Something is known that wasn't before, so Home has to look again. */
        fun changed()
    }

    private class Kept(val folder: File?, val short: Look) { var whole: Look? = null; var broken = false; var used = 0L }
    private val kept = HashMap<Wearer, Kept>()
    private val reader by lazy(reader)
    private var all = emptyList<Wearer>()
    private var near = emptyList<Wearer>()
    private var job: Job? = null
    private var rest: Job? = null
    private var clock = 0L

    /** So many whole looks stay in memory: the one in front, the two beside it, and one more. */
    var most = 4

    fun of(game: Wearer): Look = kept[game]?.let { if (it.broken) null else it.whole ?: it.short } ?: Look.HOUSE

    /** False as long as its look is still on the way. */
    fun ready(game: Wearer): Boolean = kept[game]?.let { it.folder == null || it.broken || it.whole != null } ?: false

    val whole: List<Look> get() = kept.values.mapNotNull { it.whole }
    /** Something is still being read. */
    val busy: Boolean get() = job?.isActive == true || rest?.isActive == true

    /** [near]: the pages in front and beside it, the most important one first. */
    fun want(all: List<Wearer>, near: List<Wearer>) {
        this.all = all; this.near = near
        near.forEach { kept[it]?.used = ++clock }
        rest?.cancel()
        if (job?.isActive != true) job = scope.launch { read(); rest = scope.launch { walls() } }
    }

    private suspend fun read() {
        while (true) {
            val new = all.filter { it !in kept }.distinct()
            if (new.isNotEmpty()) {
                kept += withContext(worker) { new.associateWith(::look) }
                hear.changed()
                continue
            }
            val next = near.firstOrNull { !ready(it) } ?: return
            val k = kept.getValue(next)
            val look = withContext(worker) { k.folder?.let { reader.read(next.id, it) } }
            k.whole = look; k.broken = look == null; k.used = ++clock
            if (look == null) Log.w("Paradox", "The look of ${next.id} can't be read. It gets the one of the launcher.") else hear.came(look)
            tidy()
            hear.changed()
        }
    }

    /** The big pictures of the game in front come last, and only when nobody turns on right away. */
    private suspend fun walls() {
        val front = near.firstOrNull()?.let { kept[it]?.whole }
        kept.values.forEach { k -> k.whole?.let { if (it !== front) it.walls = null } }
        if (front == null || front.walls != null) return
        delay(REST)
        front.walls = withContext(worker) { reader.walls(front) }
    }

    /** Memory is short: only the looks of the pages near the front stay. [front]: of these only the first one, while somebody plays. */
    fun trim(front: Boolean = false) { rest?.cancel(); if (front) near = near.take(1); tidy(near.size); kept.values.forEach { it.whole?.walls = null } }

    private fun tidy(most: Int = this.most) {
        val there = kept.entries.filter { it.value.whole != null }
        there.filter { it.key !in near }.sortedBy { it.value.used }.take((there.size - most).coerceAtLeast(0)).forEach { (game, k) -> k.whole = null; hear.left(game.id) }
    }

    /** Only its few lines, no picture. */
    private fun look(game: Wearer): Kept {
        val folder = SkinPlace.of(root, game.id, game.build, making)
        val skin = folder?.let { f -> runCatching { SkinReader.read(game.id, File(f, SkinPlace.FILE).takeIf { it.length() in 1..SkinFolder.TEXT }!!.readText()) }.getOrNull() }
        if (skin == null) return Kept(null, Look.HOUSE)
        return Kept(folder, Look(HouseSkin.skin.copy(id = skin.id, word = skin.word, home = SkinFolder.there(skin.home, folder)), folder = folder))
    }

    private companion object {
        const val REST = 250L
    }
}

/** Where the look of a game lies: `skins/<game>/<version>/`, and `skins/<game>/dev/` for one in the making. */
internal object SkinPlace {
    const val FILE = "skin.json"

    fun of(root: File, id: String, build: String, making: Boolean): File? {
        val place = File(root, safe(id))
        return listOfNotNull(if (making) File(place, "dev") else null, if (build.isBlank()) null else File(place, safe(build))).firstOrNull { File(it, FILE).isFile }
    }

    /** A name that is only a name, whatever a game calls itself. */
    fun safe(name: String): String = name.replace(Regex("[^A-Za-z0-9._-]"), "_").let { if (it.all { c -> c == '.' }) "_" else it }
}
