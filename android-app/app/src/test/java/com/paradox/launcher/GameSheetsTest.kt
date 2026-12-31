// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.home.HomeButton
import com.paradox.launcher.home.HomeDo
import com.paradox.launcher.library.ArtSlot
import com.paradox.launcher.library.GameActions
import com.paradox.launcher.library.aboutSheet
import com.paradox.launcher.library.brief
import com.paradox.launcher.library.moreSheet
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.GpackProfileKind
import com.paradox.launcher.model.MultiplayerInfo
import com.paradox.launcher.sheet.Sheet
import com.paradox.launcher.update.FeedLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A game's options: which lines there are in which state, and what they do. */
class GameSheetsTest {
    private val base = GameEntry("g", "Lighthouse", "", "", "", "a", "b", "", "g.paradox", GpackProfileKind.LOSSLESS, 0, 432_013_312, 0, 0, 0, 0, "Keep the lamp burning.", "Somebody", 2026, 125, 0, false, false, 0, 0, version = "1.2")

    private class Actions(var game: GameEntry, val button: HomeButton = HomeButton(HomeDo.PLAY, "Continue", "2 h 05 m"), val bytes: Long? = null, val runs: Boolean = false, val last: Boolean = false, val others: List<GameEntry> = emptyList(), val pages: List<FeedLink> = emptyList()) : GameActions {
        val asked = ArrayList<String>()
        override fun game(id: String) = game.takeIf { it.id == id }
        override fun versions(g: GameEntry) = listOf(game) + others
        override fun links(g: GameEntry) = pages
        override fun waiting(g: GameEntry) = bytes
        override fun loading(g: GameEntry) = runs
        override fun savesText(g: GameEntry) = "2 backups"
        var made: Int? = null
        override fun madeOf(g: GameEntry) = made
        override fun hasOwnArt(g: GameEntry) = false
        override fun usesOwnArt(g: GameEntry, slot: ArtSlot) = false
        override fun first(g: GameEntry) = button
        override fun does(g: GameEntry, what: HomeDo) { asked += "$what" }
        override fun installing(g: GameEntry) = last
        override fun size(g: GameEntry) = g.packedBytes
        override fun inside(g: GameEntry) = emptyList<Pair<String, String>>()
        override fun openNews(g: GameEntry) { asked += "news" }
        override fun favorite(g: GameEntry) { asked += "favorite" }
        override fun update(g: GameEntry) { asked += "update" }
        override fun pickVersion(g: GameEntry) { asked += "version ${g.id}" }
        override fun openSettings(g: GameEntry) { asked += "settings" }
        override fun openMods(g: GameEntry) { asked += "mods" }
        override fun openSaves(g: GameEntry) { asked += "saves" }
        override fun openLink(l: FeedLink) { asked += "link" }
        override fun pickArt(g: GameEntry, slot: ArtSlot) { asked += "art" }
        override fun clearArt(g: GameEntry) { asked += "no art" }
        override fun remove(g: GameEntry) { asked += "remove" }
        override fun drop(g: GameEntry) { asked += "drop" }
        override fun open(sheet: () -> Sheet?) { asked += "opens ${sheet()?.title}" }
    }
    private fun Sheet?.ids() = this!!.rows.map { it.id }

    /** A modpack said "None on" with 500 mods in it. */
    @Test fun aGameMadeOfModsSaysHowMany() {
        fun row(made: Int?) = moreSheet("g", Actions(base).also { it.made = made })!!.rows.first { it.id == "mods" }
        assertEquals("None on", row(null).value)
        assertEquals("503 inside", row(503).value)
        assertEquals("their list is still being read", "", row(0).value)
    }

    @Test fun fromItsOwnPageAndFromItsCover() {
        val a = Actions(base)
        assertEquals(listOf("favorite", "mods", "saves", "art", "about", "remove"), moreSheet("g", a).ids())
        val cover = moreSheet("g", a, cover = true)!!
        assertEquals("its first button and its settings can't be seen from there", listOf("main", "settings", "favorite"), cover.ids().take(3))
        assertEquals("Continue" to "2 h 05 m", cover.rows[0].label to cover.rows[0].value)
        cover.rows[0].run(); cover.rows[1].run(); assertEquals(listOf("PLAY", "settings"), a.asked)
        assertTrue("removing asks once more", cover.rows.last().sure != null && cover.rows.last().danger)
        assertNull("a game that is gone", moreSheet("x", a))
    }

    @Test fun anUpdateAndItsNews() {
        fun rows(a: Actions) = moreSheet("g", a)!!.rows.filter { it.id in listOf("update", "news") }.map { it.label }
        assertEquals(listOf("Update", "What is new"), rows(Actions(base, bytes = 45)))
        assertEquals(listOf("Pause the update", "What is new"), rows(Actions(base, bytes = 45, runs = true)))
        val last = moreSheet("g", Actions(base, bytes = 45, runs = true, last = true))!!.rows.first { it.id == "update" }
        assertEquals("Installing the update", last.label); assertTrue("nothing can stop it any more", last.info)
        assertEquals(emptyList<String>(), rows(Actions(base)))
    }

    /** Nothing that needs the game itself, as long as it isn't here. */
    @Test fun oneThatIsStillOnItsWay() {
        val away = Actions(base.copy(remote = true), HomeButton(HomeDo.PAUSE, "Pause"))
        assertEquals(listOf("about", "drop"), moreSheet("g", away).ids()); assertEquals(listOf("main", "about", "drop"), moreSheet("g", away, cover = true).ids())
        assertTrue("a download that is no longer wanted: it asks once more", moreSheet("g", away)!!.rows.last().run { danger && sure != null })
        assertEquals("a button that does nothing isn't offered", listOf("about", "drop"), moreSheet("g", Actions(base.copy(remote = true), HomeButton(HomeDo.NOTHING, "Waiting")), cover = true).ids())
        assertFalse("mods" in moreSheet("g", Actions(base.copy(requiresDisc = "x"), HomeButton(HomeDo.DISC, "Add disc"))).ids())
    }

    @Test fun versionsAndLinksOnlyWhereThereAreSome() {
        val a = Actions(base, others = listOf(base.copy(id = "h", variant = "Extended")), pages = listOf(FeedLink("Guide", "https://example.org/x")))
        val s = moreSheet("g", a)!!
        s.rows.first { it.id == "version" }.run(); s.rows.first { it.id == "links" }.run(); s.rows.first { it.id == "about" }.run()
        assertEquals(listOf("opens Version", "opens Links", "opens About this game"), a.asked)
        assertTrue("the list stays below the new one", s.rows.filter { it.id in listOf("version", "links", "about", "art") }.all { it.stays })
    }

    @Test fun whatThereIsToKnow() {
        fun facts(g: GameEntry) = aboutSheet("g", Actions(g))!!.rows.associate { it.label to it.value.replace('\u00a0', ' ') }
        assertEquals(mapOf("Made by" to "Somebody", "Year" to "2026", "Version" to "1.2", "Played" to "2 h 05 m", "Size" to "412 MB"), facts(base))
        val more = facts(base.copy(variant = "Extended", playtimeMinutes = 0, lastPlayedEpochMs = 1, multiplayer = MultiplayerInfo(4, emptyList()), developer = "", releaseYear = 0))
        assertEquals("Extended, 1.2", more["Version"]); assertEquals("Less than a minute", more["Played"]); assertEquals("Up to 4", more["Players"]); assertNull(more["Made by"]); assertNull(more["Year"])
        assertEquals("Never", facts(base.copy(playtimeMinutes = 0))["Played"]); assertTrue("only facts", aboutSheet("g", Actions(base))!!.rows.all { it.info })
    }

    /** A sentence is never cut. */
    @Test fun aLongTextBecomesShort() {
        assertEquals("Short.", brief(" Short. ")); assertEquals("One. Two is longer.", brief("One. Two is longer. Three would be too much for it.", 24))
        val endless = brief("word ".repeat(60), 40); assertTrue(endless, endless.length <= 41 && endless.endsWith("word\u2026"))
        assertEquals("a point inside a number is no end", "Version 1.2 is here now.", brief("Version 1.2 is here now. It is better than the one before it in every way.", 40))
    }
}
