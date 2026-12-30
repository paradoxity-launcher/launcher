// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.skin

import android.util.Log
import com.paradox.launcher.model.LookSource
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream

/**
 * The looks that came with the app itself. So a known game is dressed from the first second on, whatever its pack brings, and a launcher without any
 * game is no empty room. `tools/skin/inside.py` puts them there. They are the last choice: a look file or the game's own look wins.
 *
 * [open]: one of the app's own files. Null: there is none of that name.
 */
internal class AppLooks(private val open: (String) -> InputStream?) {
    /** [games]: the ids and groups that wear it. The first one stands for the game when none of them is on this device. [files]: all it consists of. */
    class One(val name: String, val title: String, val games: List<String>, val build: String, val files: List<String>) {
        val source: LookSource get() = LookSource(HERE + name, build)
    }

    val all: List<One> by lazy {
        val text = open("$FOLDER/index.json")?.use { it.readBytes().decodeToString() } ?: return@lazy emptyList()
        runCatching {
            JSONObject(text).getJSONArray("looks").run { (0 until length()).map(::getJSONObject) }
                .map { One(it.getString("name"), it.getString("title"), it.getJSONArray("games").words(), it.getString("build"), it.getJSONArray("files").words()) }
        }.onFailure { Log.w("Paradox", "The app's own looks can't be read", it) }.getOrDefault(emptyList())
    }

    fun of(id: String, group: String = ""): LookSource? = all.firstOrNull { id in it.games || group in it.games }?.source

    /** Copies look [pack] into the folder [into]. Null: done. Otherwise the reason why not. */
    fun copy(pack: String, into: String): String? {
        val one = all.firstOrNull { HERE + it.name == pack } ?: return "the app has no such look"
        File(into).mkdirs()
        for (name in one.files) (open("$FOLDER/${one.name}/$name") ?: return "$name is missing").use { from -> File(into, name).outputStream().use { from.copyTo(it) } }
        return null
    }

    private fun JSONArray.words(): List<String> = (0 until length()).map(::getString)

    companion object {
        const val FOLDER = "looks"
        private const val HERE = "app:"
        fun isHere(pack: String): Boolean = pack.startsWith(HERE)
    }
}
