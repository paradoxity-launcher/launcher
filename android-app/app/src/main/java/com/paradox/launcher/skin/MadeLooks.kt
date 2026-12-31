// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.skin

import com.paradox.launcher.model.LookSource
import org.json.JSONObject
import java.io.File

/**
 * The looks that games make themselves, on this device, out of the player's own copy (port.json `makes_skin`). They lie beside the others,
 * `skins/<game>/made-…/`, one for each version of the game. So a better look reaches everybody with the game's next update, and nobody has to do
 * anything for it.
 *
 * [notes]: how often each one was tried. [launcher]: its version. A new one counts from the beginning again, and so does another copy of the game
 * (`data`, the hash of the player's files): an older copy may lack the pictures, and the next one has them.
 */
internal class MadeLooks(private val root: File, private val notes: File, private val launcher: Long) {
    private fun name(build: String) = "$MADE$WAY-" + SkinPlace.safe(build.take(16))
    private fun place(id: String, build: String) = File(File(root, SkinPlace.safe(id)), name(build))
    private fun there(place: File) = File(place, SkinPlace.FILE).isFile

    /** What this game wears of its own making: the look of this version, else the newest one from before. Null: there is none yet. */
    fun worn(id: String, build: String): LookSource? {
        val all = File(root, SkinPlace.safe(id)).listFiles { f -> f.name.startsWith(MADE) && there(f) }.orEmpty()
        val one = all.firstOrNull { it.name == name(build) } ?: all.maxByOrNull { it.lastModified() } ?: return null
        return LookSource(HERE + id, one.name)
    }

    /** It has none for this version, and it is worth a try. */
    fun wants(id: String, build: String, data: String = ""): Boolean = build.isNotBlank() && !there(place(id, build)) && tries().optInt(key(id, build, data)) < MOST

    /** Counts a try before it begins, so that one which takes everything down with it counts, too. */
    @Synchronized
    fun begins(id: String, build: String, data: String = "") = key(id, build, data).let { k -> write(tries().apply { put(k, optInt(k) + 1) }) }

    /** It was taken away while it worked. That is no fault of the game. */
    @Synchronized
    fun stopped(id: String, build: String, data: String = "") = key(id, build, data).let { k -> write(tries().apply { put(k, (optInt(k) - 1).coerceAtLeast(0)) }) }

    /** Looks at what the game made in [from] and puts it in its place. Null: it is there, else why not. */
    @Synchronized
    fun take(id: String, build: String, from: File, data: String = ""): String? {
        val files = from.listFiles().orEmpty()
        val text = File(from, SkinPlace.FILE)
        when {
            !text.isFile -> return "it has no ${SkinPlace.FILE}"
            files.size > SkinFolder.FILES || files.sumOf { it.length() } > SkinFolder.BYTES -> return "it is too big: ${files.size} files, ${files.sumOf { it.length() } shr 20} MB"
            files.any { !it.isFile || !FILE.matches(it.name) } -> return "it holds something that is no part of a look"
            text.length() > SkinFolder.TEXT || SkinReader.read(id, text.readText()) == null -> return "its description can't be read"
        }
        val place = place(id, build).apply { parentFile?.mkdirs(); deleteRecursively() }
        if (!from.renameTo(place)) return "it can't be moved to its place"
        write(tries().apply { remove(key(id, build, data)) })
        return null
    }

    private fun key(id: String, build: String, data: String) = SkinPlace.safe(id) + "/" + name(build) + "/" + data.take(16)

    private fun tries(): JSONObject = runCatching { JSONObject(notes.readText()).takeIf { it.getLong(BY) == launcher } }.getOrNull() ?: JSONObject().put(BY, launcher)
    private fun write(all: JSONObject) { runCatching { notes.writeText(all.toString()) } }

    companion object {
        private const val HERE = "made:"
        private const val MADE = "made-"
        /** Goes up when the launcher does something else with what a game made. */
        private const val WAY = 1
        /** So often it is tried, once at each start of the launcher. */
        private const val MOST = 3
        private const val BY = "launcher"
        private val FILE = Regex("[A-Za-z0-9_-]+\\.[a-z0-9]{2,5}")
        fun isMade(one: LookSource): Boolean = one.pack.startsWith(HERE)
    }
}
