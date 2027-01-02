// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.input.Handhelds
import com.paradox.launcher.model.ButtonGlyphStyle
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.GpackProfileKind
import com.paradox.launcher.runner.GameButtons
import com.paradox.launcher.update.AutoUpdate
import com.paradox.launcher.update.Behind
import com.paradox.launcher.update.Catalog
import com.paradox.launcher.update.CatalogEntry
import com.paradox.launcher.update.FeedClient
import com.paradox.launcher.update.GameUpdate
import com.paradox.launcher.update.LauncherOffer
import com.paradox.launcher.update.News
import com.paradox.launcher.update.Release
import com.paradox.launcher.update.UpdateNews
import com.paradox.launcher.update.UpdatesState
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a player sees who missed one, several or all versions, and the buttons drawn as on their handheld. */
class UpdateNewsTest {
    private fun entry(id: String, kind: String = "game", history: String = "") = FeedClient.parseCatalog(JSONObject(
        """{"format":1,"serial":3,"games":[{"id":"$id","kind":"$kind","title":"T","version":"3","build":"cccccccccccccccccccc","size":100,"sha256":"00",
        "pack":"a","index":"b","index_size":1,"index_sha256":"00","notes":"newest","version_code":3,"updates_from":{"aaaaaaaaaaaaaaaa":40}$history}]}""")).entries.single()

    private val history = ""","history":[{"build":"cccccccccccccccc","version":"3","version_code":3,"notes":"- faster\n- fixed a crash"},
        {"build":"bbbbbbbbbbbbbbbb","version":"2","version_code":2,"notes":"new menu"},{"build":"aaaaaaaaaaaaaaaa","version":"1","version_code":1,"notes":"first"}]"""

    private fun versions(r: List<Release>) = r.map { it.version }

    @Test fun everyMissedVersionIsThere() {
        val e = entry("g", history = history)
        assertEquals(listOf("3"), versions(UpdateNews.missed(e, "bbbbbbbbbbbbbbbbffff")))
        assertEquals(listOf("3", "2"), versions(UpdateNews.missed(e, "aaaaaaaaaaaaaaaaffff")))
        assertEquals(listOf("faster", "fixed a crash"), e.history.first().points)
        // One download from any of them, however many lie between.
        assertEquals(40L, e.downloadFrom("aaaaaaaaaaaaaaaaffff"))
    }

    @Test fun anUnknownBuildOrAnOldFeedShowsTheNewestOnly() {
        assertEquals(listOf("3"), versions(UpdateNews.missed(entry("g", history = history), "ffff")))
        assertEquals(listOf("3"), versions(UpdateNews.missed(entry("g", history = history), "")))
        val old = UpdateNews.missed(entry("g"), "aaaaaaaaaaaaaaaa").single()
        assertEquals("newest", old.notes)
    }

    /** "1.2 to 1.1" stood there as an update while a version was tried before it went out (seen on 2026-12-31). */
    @Test fun anUpdateNeverLeadsBack() {
        fun offered(build: String, version: String, now: String = "3", of: String = history): Boolean {
            val list = FeedClient.parseCatalog(JSONObject("""{"format":1,"serial":3,"games":[{"id":"g","kind":"game","title":"T","version":"$now","build":"cccccccccccccccccccc","size":100,"sha256":"00",
                "pack":"a","index":"b","index_size":1,"index_sha256":"00","notes":"newest"$of}]}"""))
            return UpdatesState.offers(list, listOf(game("g").copy(archivePath = "g.paradox", build = build, version = version))).isNotEmpty()
        }
        assertFalse("the newest is here", offered("cccccccccccccccccccc", "3")); assertTrue("an older one that the list knows", offered("bbbbbbbbbbbbbbbbffff", "2"))
        assertFalse("tried before it is out", offered("ffffffffffffffffffff", "4")); assertFalse(offered("ffffffffffffffffffff", "3.0.1"))
        assertTrue("older than everything in the list", offered("ffffffffffffffffffff", "0.9")); assertTrue("the same number, built anew", offered("ffffffffffffffffffff", "3"))
        assertTrue("a version that was taken back is replaced, whatever its number", offered("bbbbbbbbbbbbbbbbffff", "4"))
        assertFalse(offered("ffffffffffffffffffff", "1.37.0-android.18", now = "1.37.0-android.17", of = "")); assertTrue(offered("ffffffffffffffffffff", "1.9", now = "1.10", of = ""))
        assertTrue("without a number nobody can say", offered("ffffffffffffffffffff", "new"))
    }

    /** The list has the small version that asks for a disc, and the player has one file with everything in it. */
    @Test fun aCompleteGameKeepsItsGameWhenOursGetsNewer() {
        val small = entry("g", history = history).copy(disc = "RB9E52", version = "3"); val list = Catalog(3, emptyList(), listOf(small))
        fun here(build: String = "ffffffffffffffffffff", version: String = "1", why: String = "", disc: String = "") =
            game("g").copy(archivePath = "g.paradox", build = build, version = version, refusal = why, requiresDisc = disc)
        fun state(g: GameEntry, of: Catalog = list) = UpdatesState(catalog = of, available = UpdatesState.offers(of, listOf(g)))

        for (g in listOf(here(), here(build = ""), here(version = "3"), here(why = "nobody signed it"), here(version = "4", why = "nobody signed it"))) state(g).run {
            assertTrue("its file is not overwritten", available.single().part); assertEquals("nothing of it is known, so all of ours loads", small.size, available.single().downloadBytes)
            val waits = g.refusal.isBlank() && g.version == "3"
            assertEquals("it comes by itself when the file is an earlier version or can't be played", if (waits) emptyList() else listOf("g"), AutoUpdate.of(this, emptySet()))
            assertEquals("not again when the game in that file didn't fit", emptyList<String>(), AutoUpdate.of(this, setOf(AutoUpdate.mark(available.single())))); assertEquals(Behind("g", small.title), behind("g")); assertEquals(1, gameUpdateCount)
        }
        assertEquals("a damaged file has no game to take", emptyList<String>(), AutoUpdate.of(state(here(why = "it is damaged").copy(broken = com.paradox.launcher.model.Broken.GAME)), emptySet()))
        assertEquals("tried before it is out", 0, state(here(version = "4")).available.size)

        // Everybody else gets what they always got.
        assertFalse(state(here(disc = "{\"id\":\"RB9E52\"}")).available.single().part)
        assertFalse("one of ours, whatever it says about itself", state(here(build = "bbbbbbbbbbbbbbbbffff")).available.single().part)
        assertFalse("the new one is complete, too", state(here(), list.copy(entries = listOf(small.copy(disc = "")))).available.single().part)
    }

    /** A game that runs never stops because of an update nobody asked for. */
    @Test fun whatNeedsAnotherDiscOrCopyWaitsForThePlayer() {
        val e = entry("g", history = history); val old = game("g").copy(archivePath = "g.paradox", build = "bbbbbbbbbbbbbbbbffff")
        fun alone(e: CatalogEntry, mine: GameEntry) = AutoUpdate.of(UpdatesState(available = listOf(GameUpdate(e, mine, 5))), emptySet()) == listOf("g")
        val disc = old.copy(requiresDisc = "{\"id\":\"RB9E52\",\"title\":\"T\"}"); val copy = old.copy(requiresCopy = "{\"title\":\"Craft 1\",\"of\":\"aa\"}")
        assertTrue(alone(e, old)); assertTrue(alone(e.copy(disc = "RB9E52"), disc)); assertTrue(alone(e.copy(copy = "Craft 1"), copy)); assertTrue("it needs nothing any more", alone(e, disc))
        assertFalse(alone(e.copy(disc = "RB9P52"), disc)); assertFalse(alone(e.copy(copy = "Craft 2"), copy)); assertFalse(alone(e.copy(copy = "Craft 1"), disc)); assertFalse(alone(e.copy(disc = "RB9E52"), old))
    }

    /** The makers of the game offer what the new version has more than the player's copy, so nobody brings a copy again. */
    @Test fun aNewVersionOfTheGameItselfComesByItself() {
        val list = FeedClient.parseCatalog(JSONObject("""{"format":1,"serial":3,"games":[{"id":"g","kind":"game","title":"T","version":"3","build":"cccccccccccccccccccc","size":100,"sha256":"00","copy":"Craft 3",
            "copy_from":{"Craft 2":7000},"pack":"a","index":"b","index_size":1,"index_sha256":"00","notes":"newest","updates_from":{"bbbbbbbbbbbbbbbb":40}$history}]}"""))
        fun offer(has: String) = UpdatesState(catalog = list, available = UpdatesState.offers(list, listOf(game("g").copy(archivePath = "g.paradox", build = "bbbbbbbbbbbbbbbbffff", requiresCopy = "{\"title\":\"$has\",\"of\":\"aa\"}"))))
        for ((has, bytes, alone) in listOf(Triple("Craft 2", 7040L, true), Triple("Craft 3", 40L, true), Triple("Craft 1", 40L, false))) offer(has).run {
            assertEquals(has, bytes, available.single().downloadBytes); assertEquals(has, alone, AutoUpdate.of(this, emptySet()) == listOf("g"))
        }
    }

    /** Small updates of installed games come by themselves, and nothing a player would have to think about. */
    @Test fun whatLoadsByItself() {
        val e = entry("g", history = history)
        val mine = game("g").copy(archivePath = "g.paradox", build = "bbbbbbbbbbbbbbbbffff")
        fun of(installed: GameEntry?, bytes: Long = 40, e2: CatalogEntry = e, stopped: Set<String> = emptySet(), troubles: Map<String, String> = emptyMap()) =
            AutoUpdate.of(UpdatesState(available = listOf(GameUpdate(e2, installed, bytes)), troubles = troubles), stopped)
        assertEquals(listOf("g"), of(mine)); assertEquals(listOf("g"), of(mine.copy(build = "aaaaaaaaaaaaaaaaffff")))
        assertEquals("a game nobody has yet", emptyList<String>(), of(null))
        assertEquals("a build the list doesn't know may be newer than it", emptyList<String>(), of(mine.copy(build = "ffffffffffffffff")))
        assertEquals("a list without a history knows no older one", emptyList<String>(), of(mine, e2 = entry("g")))
        assertEquals("a changed copy is never replaced behind somebody's back", emptyList<String>(), of(mine.copy(refusal = "it was changed")))
        assertEquals(emptyList<String>(), of(mine, bytes = AutoUpdate.MOST + 1)); assertEquals(emptyList<String>(), of(mine, troubles = mapOf("g" to "No room.")))
        val mark = AutoUpdate.mark(GameUpdate(e, mine, 40))
        assertEquals("paused by hand: this one waits, the next version doesn't", listOf(emptyList(), listOf("g")), listOf(of(mine, stopped = setOf(mark)), of(mine, stopped = setOf("g dddddddddddddddd"))))
    }

    @Test fun theLauncherGoesByItsVersionAndIsNeverOfferedWithAForeignKey() {
        val e: CatalogEntry = entry("l", "launcher", history)
        val state = UpdatesState(launcher = LauncherOffer(e, 7, foreignSigner = false))
        val news = UpdateNews.of(state, 1, "1").single()
        assertEquals(listOf("3", "2"), versions(news.missed))
        assertTrue(news.launcher)
        assertTrue(UpdateNews.of(state.copy(launcher = LauncherOffer(e, 7, foreignSigner = true)), 1, "1").isEmpty())
    }

    @Test fun playingWithOthersNeedsTheNewestOfBoth() {
        val game = GameUpdate(entry("g"), game("g"), 40)
        assertNull("nothing new", UpdatesState().behind("g"))
        assertEquals(Behind("g", "T"), UpdatesState(available = listOf(game)).behind("g"))
        assertNull("another game", UpdatesState(available = listOf(game)).behind("h"))
        assertNull("only the launcher is asked", UpdatesState(available = listOf(game)).behind())
        assertNull("not installed yet, so nothing is old", UpdatesState(available = listOf(GameUpdate(entry("g"), null, 100))).behind("g"))
        val both = UpdatesState(available = listOf(game), launcher = LauncherOffer(entry("l", "launcher"), 7, foreignSigner = false))
        assertEquals("the launcher comes first", Behind(null, "T"), both.behind("g"))
        assertEquals(Behind(null, "T"), both.behind())
        assertEquals(setOf("g", UpdatesState.LAUNCHER), both.allBehind)
        assertTrue(UpdatesState(available = listOf(GameUpdate(entry("g"), null, 100))).allBehind.isEmpty())
        assertEquals("one Android can't install counts too", Behind(null, "T"), UpdatesState(launcher = LauncherOffer(entry("l", "launcher"), 7, foreignSigner = true)).behind())
    }

    private fun game(id: String) = GameEntry(id, "T", "", "", "", "a", "b", "", null, GpackProfileKind.LOSSLESS, 0, 0, 0, 0, 0, 0, "", "", 2026, 0, 0, false, false, 0, 0)

    @Test fun startAndSelectAreCalledWhatTheHandheldPrints() {
        assertTrue(Handhelds.printsShapes("Moorechip", "Retroid", "Retroid Pocket 5"))
        assertFalse(Handhelds.printsShapes("samsung", "samsung", "SM-S911B"))
        assertEquals("Start", GameButtons.name(0x10, ButtonGlyphStyle.NINTENDO, false, shapes = true))
        assertEquals("Select", GameButtons.name(0x20, ButtonGlyphStyle.NINTENDO, false, shapes = true))
        assertEquals("+", GameButtons.name(0x10, ButtonGlyphStyle.NINTENDO, false))
        // An Xbox pad plugged into that handheld keeps its own names.
        assertEquals("Menu", GameButtons.name(0x10, ButtonGlyphStyle.XBOX, false, shapes = true))
    }
}
