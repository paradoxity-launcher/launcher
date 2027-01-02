// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.gpack

import org.json.JSONObject
import java.io.File

/**
 * Remembers the disc data packs this device built, by the hash that stands for the whole pack.
 * They are made from the player's own disc, so no publisher can sign them; instead the launcher
 * insists on getting back exactly what it wrote. [file] is in the app's private storage, which
 * other apps cannot reach, unlike the pack itself. Disc data can never bring native code.
 */
class DataPins(private val file: File, private val rootOfPack: (path: String) -> String?) {

    private companion object { const val BEFORE = "#before"; const val LIST = "#list" }

    private var pins: JSONObject? = null

    /**
     * Packs built before pins existed, or before a reinstall, are taken as they are: once, on the
     * first library scan with no pin file. Everything after that has to be built here.
     */
    @Synchronized
    fun adoptExisting(packs: List<Pair<String, String>>) {
        if (file.exists()) return
        val found = JSONObject()
        for ((id, path) in packs) rootOfPack(path)?.let { found.put(id, it) }
        save(found)
    }

    @Synchronized
    fun pin(gameId: String, path: String) {
        val root = rootOfPack(path) ?: return
        save(load().put(gameId, root))
    }

    /**
     * Puts the finished pack [made] where the game looks for it, in place of the one there now.
     * Both are on record while the file is being swapped, so a phone that dies in between still
     * has a pack that starts ([settle]).
     */
    @Synchronized
    fun replace(gameId: String, made: File, final: File, known: String? = null): Boolean {
        val root = known ?: rootOfPack(made.path) ?: return false
        val before = rootOf(gameId)
        save(load().put(gameId, root).put(gameId + BEFORE, before))
        // From another storage nothing can be moved, and then what is here stays: nobody knows yet whether a copy of the new one has room.
        val moved = made.renameTo(final) || (made.parentFile == final.parentFile && final.delete() && made.renameTo(final))
        if (!moved) load().put(gameId, before)
        load().remove(gameId + BEFORE)
        save(load())
        return moved
    }

    /** A copy brought from a PC fits one list of files ([list]: its hash). A game that needs other files has to look again. */
    @Synchronized
    fun fits(gameId: String, path: String, list: String): Boolean { settle(gameId, path); return load().optString(gameId + LIST) == list && matches(gameId, path) }

    /** Disc data: only what this device made of a disc itself. */
    @Synchronized
    fun fits(gameId: String, path: String): Boolean { settle(gameId, path); return matches(gameId, path) }

    /** [root] was compared with [list], file by file. */
    @Synchronized
    fun proven(gameId: String, root: String, list: String) = save(load().put(gameId, root).put(gameId + LIST, list))

    /** After a stop in the middle of [replace]: keeps the record of the pack that is there. */
    @Synchronized
    fun settle(gameId: String, path: String) {
        val before = load().optString(gameId + BEFORE, "")
        if (before.isEmpty()) return
        if (rootOfPack(path) == before) load().put(gameId, before)
        load().remove(gameId + BEFORE)
        save(load())
    }

    /** The recorded hash, or "" (which the host refuses). */
    @Synchronized
    fun rootOf(gameId: String): String = load().optString(gameId, "")

    fun matches(gameId: String, path: String): Boolean {
        val want = rootOf(gameId)
        return want.isNotEmpty() && want == rootOfPack(path)
    }

    /** An unreadable file counts as "nothing was built here", never as a reason to adopt again. */
    private fun load(): JSONObject =
        pins ?: runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject()).also { pins = it }

    private fun save(json: JSONObject) {
        pins = json
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".partial")
        tmp.writeText(json.toString())
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }
}
