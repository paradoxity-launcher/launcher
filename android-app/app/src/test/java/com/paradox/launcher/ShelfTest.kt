// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.home.HomePages
import com.paradox.launcher.library.Shelf
import com.paradox.launcher.model.AchievementItem
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.GpackProfileKind
import com.paradox.launcher.update.FeedClient
import com.paradox.launcher.update.GameUpdate
import com.paradox.launcher.update.UpdatePhase
import com.paradox.launcher.update.UpdateProgress
import com.paradox.launcher.update.UpdatesState
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** All games and the games list: which games, which one word below a cover, and what is said beside it. */
class ShelfTest {
    private val game = GameEntry("g", "Lighthouse", "", "", "", "a", "b", "", "g.paradox", GpackProfileKind.LOSSLESS, 0, 432_013_312, 0, 0, 0, 0, "Keep the lamp burning.", "Somebody", 2026, 0, 0, false, false, 0, 0)
    private fun g(id: String, title: String = id) = game.copy(id = id, title = title)
    private fun away(id: String) = g(id).copy(remote = true, archivePath = null, entryLib = "", entrySymbol = "")
    private fun offer(id: String, installed: GameEntry? = null, bytes: Long = 45L shl 20) = GameUpdate(FeedClient.parseCatalog(JSONObject(
        """{"format":1,"serial":3,"games":[{"id":"$id","kind":"game","title":"$id","version":"3","build":"cccccccccccccccccccc","size":100,"sha256":"00","pack":"a","index":"b","index_size":1,"index_sha256":"00","notes":"n"}]}""")).entries.single(), installed, bytes)
    private fun library(games: List<GameEntry>, u: UpdatesState = UpdatesState(), disc: DiscBuild? = null) =
        ParadoxUiState(allGames = games, filteredGames = games, updates = u, discBuild = disc).let { st -> Shelf.library(st, HomePages.inRow(games, u)) { "Trophies" } }
    private fun String.plain() = replace('\u00a0', ' ')

    @Test fun oneWordOnlyWhenSomethingIsNotAsUsual() {
        val u = UpdatesState(running = "loads", progress = UpdateProgress(UpdatePhase.DOWNLOADING, 42, 100), waiting = listOf("waits"), resumable = setOf("paused"), troubles = mapOf("failed" to "No room."), available = listOf(offer("old", g("old"))))
        val all = library(listOf(g("plain"), g("old"), g("disc").copy(requiresDisc = "x"), g("data").copy(entryLib = "", entrySymbol = ""), g("changed").copy(refusal = "this pack was changed"),
            away("loads"), away("waits"), away("paused"), away("failed"), away("only in the list")), u)
        assertEquals(mapOf("plain" to "", "old" to "Update", "disc" to "Add disc", "data" to "Incomplete", "changed" to "Can't start", "loads" to "42 %", "waits" to "Waiting", "paused" to "Paused", "failed" to "Failed"),
            all.associate { it.id to it.word.plain() })
        assertEquals("pale is what can't be played", listOf("disc", "data", "changed", "loads", "waits", "paused", "failed"), all.filter { it.pale }.map { it.id })
        assertEquals(0.42f, all.single { it.part != null }.part!!, 0.001f)
        assertEquals("a disc that is read", "50 %", library(listOf(g("disc").copy(requiresDisc = "x")), disc = DiscBuild("disc", "x", 50, 100)).single().word.plain())
    }

    @Test fun whatIsSaidBesideIt() {
        val goals = listOf(AchievementItem("a", "One", "", 5, unlockedAtMs = 1), AchievementItem("b", "Two", "", 5), AchievementItem("c", "Three", "", 5))
        val t = library(listOf(g("old").copy(playtimeMinutes = 125, lastPlayedEpochMs = 9, achievements = goals, isFavorite = true)), UpdatesState(available = listOf(offer("old", g("old"))))).single()
        assertEquals("2 h 05 m played", t.says.plain()); assertEquals(listOf("Trophies: 1 of 3", "Favorite", "Update ready: 45 MB"), t.more.map { it.plain() })
        assertEquals("Not played yet", library(listOf(g("new"))).single().says); assertEquals("under a minute", "Played", library(listOf(g("x").copy(lastPlayedEpochMs = 9))).single().says)
        // One that can't be played says why, and nothing else.
        val waits = library(listOf(away("w").copy(achievements = goals)), UpdatesState(running = "x", waiting = listOf("w"))).single()
        assertEquals("Another download goes first. This one follows by itself.", waits.says); assertEquals(emptyList<String>(), waits.more)
    }

    @Test fun theListOfAllThereIs() {
        val here = g("here"); val away = away("away")
        val st = ParadoxUiState(allGames = listOf(here, away, g("mine")), updates = UpdatesState(catalog = FeedClient.parseCatalog(JSONObject("""{"format":1,"serial":3,"games":[]}""")).copy(entries = listOf(offer("here").entry, offer("away").entry))))
        val tiles = Shelf.catalog(st, st.allGames, HomePages.inRow(st.allGames, st.updates))
        assertEquals("what is missing comes first, and a game that isn't in the list isn't here", listOf("away" to "Download", "here" to "Go to game"), tiles.map { it.id to it.verb })
        assertEquals(1, Shelf.missing(tiles)); assertEquals("412 MB", tiles[0].word.plain()); assertEquals("You have it", tiles[1].word)
        assertEquals("Keep the lamp burning.", tiles[0].says); assertEquals(listOf("Somebody, 2026", "Download: 412 MB"), tiles[0].more.map { it.plain() })
        assertTrue(Shelf.catalog(st, listOf(away.copy(requiresDisc = "x")), emptyList()).single().more.last().contains("disc"))
    }

    /** Only announced: it says so, stands behind the others, and there is nothing to load. */
    @Test fun oneThatComesSoon() {
        val soon = away("soon").copy(soon = true, synopsis = "")
        val st = ParadoxUiState(allGames = listOf(soon, away("zoo"), g("here")))
        val tiles = Shelf.catalog(st, st.allGames, HomePages.inRow(st.allGames, st.updates))
        assertEquals("the announced one stands at the end", listOf("zoo", "soon"), tiles.map { it.id })
        val t = tiles.last()
        assertEquals("Coming soon", t.word); assertTrue(t.pale); assertEquals("We are still working on it. It shows up here by itself.", t.says); assertEquals(emptyList<String>(), t.more)
        assertEquals("it isn't missing", 1, Shelf.missing(tiles))
        assertEquals("only what is on this device", listOf("here"), library(st.allGames).map { it.id })
    }

    /** Another version of the same game is that game. */
    @Test fun oneGameWithTwoVersions() {
        val a = g("a").copy(group = "one"); val b = away("b").copy(group = "one")
        val st = ParadoxUiState(allGames = listOf(a, b))
        assertEquals("Go to game", Shelf.catalog(st, listOf(b), listOf(a)).single().verb)
    }
}
