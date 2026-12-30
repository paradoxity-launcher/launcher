// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.credits

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.paradox.launcher.model.CreditsSource
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.skin.SkinPlace
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/** Somebody's part of a game: a mod of a modpack. [by] is empty when nobody is named. [pic] and [text], its licence: files beside the list, or empty. */
data class Credit(val id: String, val name: String, val by: String, val version: String = "", val link: String = "", val license: String = "", val pic: String = "", val text: String = "")

/** Everyone, in the order of the names. [says]: the words the game brings for it. */
class CreditList(val all: List<Credit>, private val folder: File, val says: CreditsSource) {
    fun picture(c: Credit): String? = if (c.pic.isEmpty()) null else File(folder, c.pic).path
}

/**
 * Who made what a game is made of. The list and its pictures are copied out of the pack once for each version of it, `credits/<game>/<build>/`
 * under [root]. [take] does that and checks whose pack it is. It says why not, or nothing.
 */
class CreditStore(private val root: File, private val scope: CoroutineScope, private val worker: CoroutineDispatcher, private val take: (game: String, from: CreditsSource, into: String) -> String?) {
    private var lists by mutableStateOf<Map<String, CreditList>>(emptyMap())
    private val asked = HashSet<String>()

    private var broken by mutableStateOf<Set<CreditsSource>>(emptySet())

    fun of(game: String): CreditList? = lists[game]
    /** [game] names its makers. True while they are still being read, so that the page is there from the start. */
    fun has(game: GameEntry): Boolean = game.credits.let { it != null && it !in broken }

    /** Reads the list of [game], when it brings one and it isn't there yet. Called when its settings open. */
    fun want(game: GameEntry) {
        val from = game.credits ?: return
        if (lists[game.id]?.says == from || !asked.add("${game.id} $from")) return
        scope.launch {
            val list = withContext(worker) { runCatching { bring(game.id, from) }.onFailure { Log.w("Paradox", "The credits of ${game.id} did not come: ${it.message}") }.getOrNull() }
            if (list != null) lists = lists + (game.id to list) else broken = broken + from
        }
    }

    private fun bring(game: String, from: CreditsSource): CreditList {
        val home = File(root, SkinPlace.safe(game))
        val place = File(home, SkinPlace.safe(from.build).ifEmpty { "0" })
        if (!File(place, LIST).isFile) {
            val new = File(home, NEW).also { it.deleteRecursively() }
            take(game, from, new.path)?.let { new.deleteRecursively(); error(it) }
            place.deleteRecursively()
            check(new.renameTo(place)) { "it can't be put in place" }
            home.listFiles()?.filter { it != place }?.forEach { it.deleteRecursively() }
        }
        return CreditList(read(File(place, LIST).readText()), place, from)
    }

    companion object {
        const val LIST = "list.json"
        private const val NEW = ".new"
        /** More than the largest modpack has. */
        private const val MOST = 2000

        fun read(text: String): List<Credit> {
            val things = JSONObject(text).getJSONArray("things")
            return (0 until minOf(things.length(), MOST)).mapNotNull { i ->
                val o = things.optJSONObject(i) ?: return@mapNotNull null
                fun say(what: String, most: Int = 200) = o.optString(what).trim().take(most)
                fun file(what: String) = say(what).takeIf { SkinPlace.safe(it) == it && !it.startsWith(".") }.orEmpty()
                Credit(say("id").ifEmpty { return@mapNotNull null }, say("name").ifEmpty { say("id") }, say("by"), say("version", 40),
                    say("link", 300).takeIf { it.startsWith("https://") }.orEmpty(), say("license", 80), file("pic"), file("text"))
            }.distinctBy { it.id }
        }
    }
}
