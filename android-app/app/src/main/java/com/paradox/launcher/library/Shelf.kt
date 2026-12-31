// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.library

import androidx.compose.runtime.Immutable
import com.paradox.launcher.ParadoxUiState
import com.paradox.launcher.home.HomePages
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.parts.CoverScene

/** One game in a page of covers. */
@Immutable
data class Tile(
    val id: String, val title: String, val cover: String?,
    /** One word below the cover, only when something is not as usual. */
    val word: String = "",
    /** It can't be played yet, so its cover is paler. */
    val pale: Boolean = false,
    /** How far it is, 0 to 1. */
    val part: Float? = null,
    /** What there is to say about it: the sentence that counts, and the rest, quieter. */
    val says: String = "", val more: List<String> = emptyList(),
    /** What a press does. */
    val verb: String = "Go to game",
    /** What stands there when it has no cover. */
    val scene: CoverScene? = null
)

/** What All games and the games list show. No drawing and no Android, so it can be tested. */
object Shelf {
    /** The games of the row, as the player sorted them. [goals]: what a game calls its achievements. */
    fun library(st: ParadoxUiState, row: List<GameEntry>, scene: (GameEntry) -> CoverScene? = { null }, goals: (GameEntry) -> String): List<Tile> {
        val there = row.mapTo(HashSet()) { it.id }
        return st.filteredGames.filter { it.id in there }.map { g ->
            val why = HomePages.why(g, st)
            val done = g.achievements.count { it.unlocked }
            val offer = st.updates.forGame(g.id)?.takeIf { it.installed != null }
            Tile(g.id, g.title, g.coverImagePath, word(g, st), why != null, part(g, st),
                says = why?.let { "${it.first} ${it.then}".trim() } ?: HomePages.played(g.playtimeMinutes).let { if (it.isNotEmpty()) "$it played" else if (g.lastPlayedEpochMs > 0) "Played" else "Not played yet" },
                more = if (why != null) emptyList() else listOfNotNull(
                    if (g.achievements.isEmpty()) null else "${goals(g)}: $done of ${g.achievements.size}",
                    if (g.isFavorite) "Favorite" else null,
                    offer?.let { "Update ready: ${HomePages.size(it.downloadBytes)}" }), scene = if (g.coverImagePath == null) scene(g) else null)
        }
    }

    /** Everything that can be had, what is missing here first, and at the end what is only announced. */
    fun catalog(st: ParadoxUiState, games: List<GameEntry>, row: List<GameEntry>, scene: (GameEntry) -> CoverScene? = { null }): List<Tile> {
        val here = row.mapTo(HashSet()) { it.groupKey }
        val listed = st.updates.catalog?.entries.orEmpty().mapTo(HashSet()) { it.id }
        return games.filter { it.remote || it.id in listed }.sortedWith(compareBy<GameEntry> { it.soon }.thenBy { it.groupKey in here }).map { g ->
            val mine = g.groupKey in here
            if (g.soon) return@map Tile(g.id, g.title, g.coverImagePath, SOON, pale = true, says = g.synopsis.ifBlank { SOON_LONG }, scene = scene(g))
            Tile(g.id, g.title, g.coverImagePath, if (mine) "You have it" else HomePages.size(g.packedBytes),
                says = g.synopsis, more = listOf(listOf(g.developer, if (g.releaseYear > 0) "${g.releaseYear}" else "").filter { it.isNotBlank() }.joinToString(", "),
                    if (mine) "On this device" else "Download: ${HomePages.size(g.packedBytes)}", if (mine) "" else g.alsoNeeds).filter { it.isNotEmpty() },
                verb = if (mine) "Go to game" else "Download", scene = if (g.coverImagePath == null) scene(g) else null)
        }
    }

    const val SOON = "Coming soon"
    const val SOON_LONG = "We are still working on it. It shows up here by itself."

    fun missing(tiles: List<Tile>): Int = tiles.count { it.verb == "Download" }

    /** The word below a cover. */
    private fun word(g: GameEntry, st: ParadoxUiState): String {
        val u = st.updates
        return when {
            part(g, st) != null -> HomePages.percent(part(g, st) ?: 0f)
            g.id in u.waiting -> "Waiting"
            g.id in u.troubles -> "Failed"
            g.soon -> SOON
            g.remote -> if (g.id in u.resumable) "Paused" else "Download"
            g.refusal.isNotBlank() -> "Can't start"
            g.archiveOnly -> "Incomplete"
            g.needsDisc -> "Add disc"
            g.needsCopy -> "Add your copy"
            u.forGame(g.id)?.installed != null -> "Update"
            else -> ""
        }
    }

    private fun part(g: GameEntry, st: ParadoxUiState): Float? = when (g.id) { st.updates.running -> st.updates.progress?.fraction ?: 0f; st.discBuild?.gameId -> st.discBuild?.fraction; else -> null }
}
