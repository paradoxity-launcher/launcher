// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.saves

import com.paradox.launcher.account.ParadoxId
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * One file with the saves of some games, to keep or to take along. With an account in it, it is the whole move to another
 * device. Inside it is a zip: first a list, then one ordinary backup for each game.
 */
object SaveFile {
    const val SAVES = ".paradox-save"
    const val MOVE = ".paradox-move"
    private const val LIST = "paradox-saves.json"
    private const val FORMAT = 1
    private const val MOST_LIST = 4 shl 20

    /** The saves of one game. [at]: when it was last played. [goals]: its achievements. */
    class One(val game: String, val title: String, val at: Long, val minutes: Int, val bytes: Long, val goals: JSONObject)
    class Inside(val games: List<One>, val id: ParadoxId?)

    fun named(name: String): Boolean = name.endsWith(SAVES, true) || name.endsWith(MOVE, true)

    /** [backup] writes the backup of a game. */
    fun write(to: OutputStream, games: List<One>, id: ParadoxId?, backup: (One, OutputStream) -> Unit) {
        val zip = ZipOutputStream(to)
        val list = JSONArray()
        games.forEach { list.put(JSONObject().put("game", it.game).put("title", it.title).put("at", it.at).put("minutes", it.minutes).put("bytes", it.bytes).put("goals", it.goals)) }
        zip.putNextEntry(ZipEntry(LIST))
        zip.write(JSONObject().put("format", FORMAT).put("games", list).apply { if (id != null) put("id", id.toFile()) }.toString(1).toByteArray())
        zip.closeEntry()
        // The backups are packed already.
        zip.setLevel(0)
        games.forEachIndexed { i, g ->
            zip.putNextEntry(ZipEntry(place(i)))
            backup(g, object : FilterOutputStream(zip) {
                override fun write(b: ByteArray, off: Int, len: Int) = zip.write(b, off, len)
                override fun close() = Unit
            })
            zip.closeEntry()
        }
        zip.finish()
        to.flush()
    }

    /** It looks like one from the front. The list always comes first, so this works where nobody can see the whole file. */
    fun begins(from: InputStream): Boolean = ZipInputStream(from).use { runCatching { it.nextEntry?.name == LIST }.getOrDefault(false) }

    /** Null: it is something else. */
    fun look(file: File): Inside? = runCatching {
        ZipFile(file).use { zip ->
            val e = zip.getEntry(LIST)?.takeIf { it.size in 1..MOST_LIST } ?: return null
            val o = JSONObject(zip.getInputStream(e).use { String(it.readBytes()) })
            if (o.optInt("format") != FORMAT) throw IOException("made by a newer Paradox")
            val list = o.optJSONArray("games") ?: JSONArray()
            Inside((0 until list.length()).map(list::getJSONObject).map {
                One(it.getString("game"), it.optString("title"), it.optLong("at"), it.optInt("minutes"), it.optLong("bytes"), it.optJSONObject("goals") ?: JSONObject())
            }, o.optString("id").takeIf { it.isNotEmpty() }?.let(ParadoxId::of))
        }
    }.getOrNull()

    /** Takes the backup of game number [i] out of it. */
    fun take(file: File, i: Int, to: File) = ZipFile(file).use { zip ->
        val e = zip.getEntry(place(i)) ?: throw IOException("not in it")
        to.parentFile?.mkdirs()
        zip.getInputStream(e).use { from -> to.outputStream().use { from.copyTo(it) } }
    }

    private fun place(i: Int) = "saves/$i.zip"
}
