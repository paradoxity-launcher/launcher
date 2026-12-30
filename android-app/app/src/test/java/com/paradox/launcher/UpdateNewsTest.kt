// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.input.Handhelds
import com.paradox.launcher.model.ButtonGlyphStyle
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.GpackProfileKind
import com.paradox.launcher.runner.GameButtons
import com.paradox.launcher.update.Behind
import com.paradox.launcher.update.CatalogEntry
import com.paradox.launcher.update.FeedClient
import com.paradox.launcher.update.GameUpdate
import com.paradox.launcher.update.LauncherOffer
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
