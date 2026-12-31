// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.skin

import android.util.Log
import com.paradox.launcher.model.LookSource
import java.io.File

/**
 * Puts the looks that came with the games where the launcher reads them: `skins/<game>/<version>/` ([SkinPlace]). Each version is copied once.
 * [take] copies the files of a look out of a pack into an empty folder and checks the signature. It says why not, or nothing.
 */
internal class LookFiles(private val root: File, private val take: (pack: String, into: String) -> String?) {
    private val refused = HashSet<String>()

    /**
     * [games]: every game that is there, and where its look can come from, the best first. Says what each one wears: the first that is signed and whole.
     * So a file that is not takes nothing away from a game that brings a look itself. One that is only [Skin.partial] stands back behind every whole one.
     * [tidy]: what belongs to no game, or is no longer worn, goes.
     * Not for the main thread.
     */
    @Synchronized
    fun bring(games: Map<String, List<LookSource>>, tidy: Boolean = true): Map<String, LookSource> {
        val names = games.keys.map(SkinPlace::safe)
        if (tidy) root.listFiles()?.filter { it.name !in names && !File(it, DEV).exists() }?.forEach { it.deleteRecursively() }
        return buildMap { for ((id, from) in games) choose(id, from, tidy)?.let { put(id, it) } }
    }

    private fun choose(id: String, from: List<LookSource>, tidy: Boolean): LookSource? {
        val home = File(root, SkinPlace.safe(id))
        fun place(one: LookSource) = File(home, SkinPlace.safe(one.build))
        var copied = false
        var partly: LookSource? = null
        val whole = from.firstOrNull { one ->
            val there = one.build.isNotBlank() && (File(place(one), SkinPlace.FILE).isFile || copy(id, one, place(one)).also { if (it) copied = true })
            if (there && partial(id, place(one))) { if (partly == null) partly = one; false } else there
        }
        val worn = whole ?: partly
        // The version before stays until the next time: the page that is open may still read from it. A partial one stays too: whether it is one can only be read in it.
        // What the game made itself stays as well, or it would be made again and again behind a look file.
        val kept = (listOfNotNull(whole, partly) + from.filter(MadeLooks::isMade)).map(::place)
        if (tidy && !copied) home.listFiles()?.filter { it !in kept && it.name != DEV }?.forEach { it.deleteRecursively() }
        return worn
    }

    private fun partial(id: String, place: File): Boolean = runCatching { SkinReader.read(id, File(place, SkinPlace.FILE).readText())?.partial }.getOrNull() == true

    private fun copy(id: String, from: LookSource, place: File): Boolean {
        val file = File(from.pack)
        // Refused once, not asked again, unless the file changed: it may have been only half there.
        val mark = "${from.pack} ${from.build} ${file.length()} ${file.lastModified()}"
        if (mark in refused) return false
        val new = File(place.parentFile, NEW).also { it.deleteRecursively() }
        val why = runCatching {
            take(from.pack, new.path)
                ?: if (File(new, SkinPlace.FILE).let { it.length() in 1..SkinFolder.TEXT && SkinReader.read(id, it.readText()) != null }) null else "its description can't be read"
        }.getOrElse { it.toString() }
        if (why == null) { place.deleteRecursively(); return new.renameTo(place) }
        refused += mark
        new.deleteRecursively()
        Log.w("Paradox", "A look of $id did not come (${file.name}): $why")
        return false
    }

    private companion object {
        /** A look in the making, which somebody pushed there by hand. */
        const val DEV = "dev"
        const val NEW = ".new"
    }
}
