// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.feel.Feel
import com.paradox.launcher.feel.Speaker
import com.paradox.launcher.feel.Tick
import com.paradox.launcher.input.Layers
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.GpackProfileKind
import com.paradox.launcher.parts.Act
import com.paradox.launcher.places.Around
import com.paradox.launcher.places.Banner
import com.paradox.launcher.places.Standing
import com.paradox.launcher.places.UpdateStep
import com.paradox.launcher.places.UpdateWindow
import com.paradox.launcher.places.UpdateWork
import com.paradox.launcher.sheet.SheetController
import com.paradox.launcher.update.News
import com.paradox.launcher.update.Release
import com.paradox.launcher.update.UpdateNews
import com.paradox.launcher.update.UpdatePhase
import com.paradox.launcher.update.UpdateProgress
import com.paradox.launcher.update.UpdatesState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The window for everything that is new: what its button says and does in every state, and how somebody moves around in it. */
class UpdateWindowTest {
    private val heard = ArrayList<String>()
    private var closed = 0
    private val feel = Feel(object : Speaker { override fun say(sound: String, left: Float, right: Float) { heard += sound }; override fun tick(how: Tick) {} })
    private val around = Around(feel, SheetController(feel, Layers()) { 0 }, {}, { closed++ })

    private val game = News("g", "Lighthouse", "1.0", "1.1", 45L shl 20, listOf(Release("c", "1.1", 2, "- faster")), launcher = false)
    private val other = game.copy(id = "h", title = "Harbour", bytes = 5L shl 20)
    private val launcher = News("l", "Paradoxity Launcher", "0.2", "0.3", 10L shl 20, listOf(Release("c", "0.3", 3, "new menu")), launcher = true)
    private val fresh = News("n", "New Game", "", "1.0", 400L shl 20, emptyList(), launcher = false, fresh = true)

    private inner class Work(override var things: List<News>, override var state: UpdatesState = UpdatesState()) : UpdateWork {
        val asked = ArrayList<String>()
        override fun start(ids: List<String>) { asked += "start $ids" }
        override fun pause() { asked += "pause" }
        override fun cover(n: News): String? = null
        override fun banner(n: News) = Banner()
        override fun seen() { asked += "seen" }
    }
    private fun open(work: Work) = UpdateWindow(around, work)
    private fun UpdateWindow.go(vararg acts: Act) = acts.forEach { press(it, false); released(it) }
    private fun UpdateWindow.button() = words().let { (says, size) -> if (size.isEmpty()) says else "$says, $size" }.replace('\u00a0', ' ')

    @Test fun whatTheButtonSays() {
        fun says(things: List<News>, u: UpdatesState = UpdatesState()) = open(Work(things, u)).let { it.title() to it.button() }
        assertEquals("Update ready" to "Update, 45 MB", says(listOf(game)))
        assertEquals("3 updates ready" to "Update all, 60 MB", says(listOf(game, other, launcher)))
        assertEquals("what is downloaded already costs nothing more", "2 updates ready" to "Update all, 45 MB", says(listOf(game, launcher), UpdatesState(launcherReady = true)))
        assertEquals("Update ready" to "Install", says(listOf(launcher), UpdatesState(launcherReady = true)))
        assertEquals("Update ready" to "Continue", says(listOf(game), UpdatesState(resumable = setOf("g"))))
        assertEquals("Updating" to "Pause", says(listOf(game), UpdatesState(running = "g")))
        assertEquals("the last step can't be stopped", "Updating" to "Installing", says(listOf(game), UpdatesState(running = "g", progress = UpdateProgress(UpdatePhase.FINISHING, 1, 1))))
        assertEquals("Android has it", "Update ready" to "Installing", says(listOf(launcher), UpdatesState(installing = true, launcherReady = true)))
        assertEquals("Ready to download" to "Download, 400 MB", says(listOf(fresh), UpdatesState(troubles = mapOf("n" to "No room."))))
        assertEquals("Downloading" to "Pause", says(listOf(fresh), UpdatesState(running = "n")))
        assertEquals("Everything is up to date" to "Close", says(emptyList()))
    }

    @Test fun oneButtonDoesItAll() {
        val work = Work(listOf(launcher, game, other)); val w = open(work); w.go(Act.YES)
        assertEquals("the launcher goes last: installing it closes the app", "start [g, h, l]", work.asked.last())
        work.state = UpdatesState(running = "g", waiting = listOf("h", "l")); w.go(Act.YES); assertEquals("pause", work.asked.last())
        // Everything is done while it is open: it stays in the list, and the button closes the window.
        work.state = UpdatesState(); work.things = emptyList()
        assertEquals("Done", Standing.of(game, work.state, open = false).words); assertEquals(UpdateStep.CLOSE, w.step); assertEquals(0, closed); w.go(Act.YES); assertEquals(1, closed)
    }

    @Test fun movingAround() {
        val work = Work(listOf(game, other)); val w = open(work)
        assertEquals("the big button is chosen", UpdateWindow.MAIN, w.at)
        w.go(Act.RIGHT); assertEquals(UpdateWindow.LATER, w.at); w.go(Act.RIGHT); assertEquals("then the text", UpdateWindow.TEXT, w.at)
        w.go(Act.LEFT); assertEquals("back to where it came from", UpdateWindow.LATER, w.at); w.go(Act.LEFT, Act.UP); assertEquals("the last thing", 1, w.at); w.go(Act.UP); assertEquals(0, w.at)
        heard.clear(); w.go(Act.UP); assertEquals("the end", listOf("wall"), heard); assertEquals(0, w.at)
        w.go(Act.YES); assertEquals("a thing shows its news", UpdateWindow.TEXT, w.at); w.go(Act.LEFT); assertEquals(0, w.at)
        w.go(Act.DOWN, Act.DOWN); assertEquals(UpdateWindow.MAIN, w.at)
        // Another one comes while it is open: whoever stands on the button stays there.
        work.things = listOf(game, other, fresh); assertEquals(UpdateWindow.MAIN, w.at); w.go(Act.UP); assertEquals(2, w.at)
        // Later is gone when all is done.
        w.go(Act.DOWN, Act.RIGHT); assertEquals(UpdateWindow.LATER, w.at); work.things = emptyList(); assertEquals(UpdateWindow.MAIN, w.at)
        w.go(Act.RIGHT); assertEquals("nothing stands beside Close, so the text is next", UpdateWindow.TEXT, w.at)
    }

    @Test fun howItStands() {
        fun of(n: News, u: UpdatesState = UpdatesState(), open: Boolean = true) = Standing.of(n, u, open).let { listOf(it.words, it.value).joinToString(" | ").replace('\u00a0', ' ') }
        assertEquals("1.0 to 1.1 | 45 MB", of(game)); assertEquals("Not on this device yet | 400 MB", of(fresh)); assertEquals("Done | 1.1", of(game, open = false))
        assertEquals("Waits for its turn | 45 MB", of(game, UpdatesState(running = "h", waiting = listOf("g")))); assertEquals("Paused | 45 MB", of(game, UpdatesState(resumable = setOf("g"))))
        assertEquals("Not updated. No connection. | 45 MB", of(game, UpdatesState(resumable = setOf("g"), troubles = mapOf("g" to "No connection."))))
        assertEquals("Starting | ", of(game, UpdatesState(running = "g")))
        assertEquals("20 MB of 45 MB, 5 MB/\u2060s, 6 s | 44 %", of(game, UpdatesState(running = "g", progress = UpdateProgress(UpdatePhase.DOWNLOADING, 20L shl 20, 45L shl 20, 5L shl 20))))
        assertEquals("Downloaded, not installed yet | 0.3", of(launcher, UpdatesState(launcherReady = true))); assertEquals("Android installs it | 0.3", of(launcher, UpdatesState(launcherReady = true, installing = true)))
        assertEquals("nobody knows which version is here", "Version 1.1 | 45 MB", of(game.copy(from = "")))
    }

    /** What the player has seen here doesn't come again by itself. */
    @Test fun itIsSeen() {
        val work = Work(listOf(game)); val w = open(work); w.enter(false); assertEquals(listOf("seen"), work.asked); w.close(); assertEquals(listOf("seen", "seen"), work.asked)
    }

    /** Games on their way here for the first time belong to it as well. */
    @Test fun whatIsOnItsWay() {
        val g = GameEntry("n", "New Game", "", "", "", "", "", "", null, GpackProfileKind.LOSSLESS, 0, 400L shl 20, 0, 0, 0, 0, "About it.", "", 0, 0, 0, false, false, 0, 0, remote = true)
        fun ids(u: UpdatesState) = UpdateNews.loads(listOf(g, g.copy(id = "here", remote = false)), u).map { it.id }
        assertEquals("only in the list of games", emptyList<String>(), ids(UpdatesState()))
        for (u in listOf(UpdatesState(running = "n"), UpdatesState(waiting = listOf("n")), UpdatesState(resumable = setOf("n")), UpdatesState(troubles = mapOf("n" to "x")))) assertEquals(listOf("n"), ids(u))
        assertEquals("an update of a game that is here isn't new", emptyList<String>(), ids(UpdatesState(running = "here")))
        assertTrue(UpdateNews.loads(listOf(g), UpdatesState(running = "n")).single().run { fresh && about == "About it." && bytes == 400L shl 20 })
    }
}
