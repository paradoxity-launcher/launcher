// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.look

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.foundation.background
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.paradox.launcher.input.ControllerCheckState
import com.paradox.launcher.library.Tile
import com.paradox.launcher.model.LibraryFilter
import com.paradox.launcher.model.LibrarySort
import com.paradox.launcher.parts.Act
import com.paradox.launcher.parts.CoverScene
import com.paradox.launcher.places.Banner
import com.paradox.launcher.places.CatalogPage
import com.paradox.launcher.places.CheckView
import com.paradox.launcher.places.LibraryPage
import com.paradox.launcher.places.ShelfWork
import com.paradox.launcher.places.UpdateWindow
import com.paradox.launcher.places.UpdateWork
import com.paradox.launcher.shell.Stage
import com.paradox.launcher.skin.Look
import com.paradox.launcher.update.News
import com.paradox.launcher.update.Release
import com.paradox.launcher.update.UpdatePhase
import com.paradox.launcher.update.UpdateProgress
import com.paradox.launcher.update.UpdatesState
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** All games and the games list: covers of every shape, names of every length, nothing at all. */
class LibraryLook : PagesLookBase() {
    /** A cover nobody has seen before: two colours and a line, so that a cut edge shows. */
    private fun cover(name: String, wide: Int, high: Int, a: Int, b: Int): String = File(temp.root, "$name.png").also { f ->
        val m = Bitmap.createBitmap(wide, high, Bitmap.Config.ARGB_8888)
        val c = Canvas(m); val p = Paint()
        p.color = a; c.drawRect(0f, 0f, wide.toFloat(), high.toFloat(), p); p.color = b; c.drawRect(0f, high * 0.6f, wide.toFloat(), high.toFloat(), p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 8f; p.color = 0xFFE8E0D0.toInt(); c.drawRect(4f, 4f, wide - 4f, high - 4f, p)
        f.outputStream().use { m.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }.path

    private val covers by lazy { listOf(cover("tall", 400, 600, 0xFF28465A.toInt(), 0xFF14222C.toInt()), cover("dvd", 420, 600, 0xFF6A3A2A.toInt(), 0xFF30180F.toInt()), cover("square", 500, 500, 0xFF3C5A32.toInt(), 0xFF1B2A16.toInt()), cover("wide", 800, 450, 0xFF55406E.toInt(), 0xFF261C33.toInt()), null) }
    private val names = listOf("Lighthouse", "Harbour", "The Extraordinarily Long Name of a Game Nobody Drew Anything for", "Fog", "A Pack with its own Pictures", "Supercalifragilisticexpialidocious")
    private val words = listOf("", "", "42\u00a0%", "", "Waiting", "Update", "", "Can't start", "Incomplete", "", "Add disc", "Failed")
    private fun tiles(n: Int) = (0 until n).map { i ->
        val word = words[i % words.size]
        Tile("g$i", names[i % names.size], covers[i % covers.size], word, word !in listOf("", "Update"), if (i % words.size == 2) 0.42f else null,
            says = if (word in listOf("", "Update")) "2\u00a0h\u00a005\u00a0m played" else "Almost ready. It needs your own disc image once: .iso, .rvz or .wbfs.", more = if (word in listOf("", "Update")) listOf("Achievements: 12 of 48", "Favorite", "Update ready: 45\u00a0MB") else emptyList())
    }

    private inner class Work(n: Int) : ShelfWork {
        override var tiles = tiles(n)
        override var games = n
        override var filter = LibraryFilter.ALL
        override var sort = LibrarySort.TITLE
        override var search = ""
        override var shut = false
        val asked = ArrayList<String>()
        override fun go(id: String) { asked += "go $id" }
        override fun options(id: String) { asked += "options $id" }
        override fun sorting() { asked += "sorting" }
        override fun add() { asked += "add" }
        override fun allow() { asked += "allow" }
        override fun showAll() { asked += "all"; search = ""; filter = LibraryFilter.ALL }
    }

    @Test fun manyGames() {
        val wrong = ArrayList<String>()
        for (screen in Screen.all + Screen.HANDHELD) {
            val page = LibraryPage(around(), Work(23), "g1")
            val shown = show(page, screen)
            assertEquals("the game that was in front is chosen", 1, page.at)
            wrong += shown.look("library", page)
            repeat(12) { page.press(Act.DOWN, false) }; shown.play(400); shown.settle()
            assertTrue("the last line: ${page.at}", page.at > 23 - 7)
            wrong += shown.look("library_end", page)
            page.choose(23); shown.play(300)
            wrong += shown.look("library_plus", page)
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    /** Every cover, chosen once: the text beside it always fits. */
    @Test fun everyWord() {
        val wrong = ArrayList<String>()
        for (screen in Screen.all) {
            val page = LibraryPage(around(), Work(12))
            val shown = show(page, screen)
            for (i in 0 until page.count) { page.choose(i); shown.play(260); wrong += shown.check(look = page.look).map { "${screen.name}_$i: $it" } }
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    /** Games without a cover: one from their own look, one in their own colour, and one that has neither. An announced one has nothing to choose. */
    @Test fun coversOfTheirOwn() {
        val wrong = ArrayList<String>()
        val own = requireNotNull(CoverScene.of(dressed))
        fun colour(c: Long) = CoverScene.of(Look.HOUSE, c.toInt())
        val made = listOf(Tile("own", "Lighthouse", null, "", says = "2\u00a0h played", scene = own), Tile("mine", "Harbour", null, "Download", true, scene = colour(0xFF6BD43A)),
            Tile("long", "The Extraordinarily Long Name of a Game", null, "42\u00a0%", true, 0.42f, scene = colour(0xFFE0823D)), Tile("soon", "Fog over the Bay", null, "Coming soon", true, says = "Three nights, then the storm.", scene = colour(0xFF7C97E0)),
            Tile("none", "A test program", null, ""))
        for (screen in listOf(Screen.HANDHELD, Screen.PHONE, Screen.SQUARE)) {
            val work = Work(5).apply { tiles = made }
            val page = LibraryPage(around(), work)
            val shown = show(page, screen)
            wrong += shown.look("library_own", page)
            page.choose(3); shown.play(260)
            assertFalse("nothing to choose for one that comes soon", page.hints.any { it.act == Act.OPTIONS })
            page.press(Act.OPTIONS, false); assertEquals(emptyList<String>(), work.asked)
            wrong += shown.look("library_own_soon", page)
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    @Test fun nothingThere() {
        val wrong = ArrayList<String>()
        for (screen in Screen.all) {
            fun of(name: String, work: Work, vararg says: String) {
                val page = LibraryPage(around(), work.apply { tiles = emptyList() })
                val shown = show(page, screen)
                for (s in says) assertTrue("$name: $s", shown.said(s))
                wrong += shown.look("library_$name", page)
            }
            of("search", Work(5).apply { search = "a word nobody would find" }, "Nothing here", "Show all games", "Sort and search")
            of("favorites", Work(5).apply { filter = LibraryFilter.FAVORITES }, "Nothing here", "Show all games")
            of("none", Work(0), "No games yet", "Add a game")
            of("shut", Work(0).apply { shut = true }, "Paradox can't see your games folder", "Allow")
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    @Test fun whatTheButtonsDo() {
        val work = Work(9); val page = LibraryPage(around(), work)
        fun go(vararg acts: Act) = acts.forEach { page.press(it, false); page.released(it) }
        val shown = show(page, Screen.PHONE)
        go(Act.YES, Act.OPTIONS, Act.MORE); assertEquals(listOf("go g0", "options g0", "sorting"), work.asked); work.asked.clear()
        page.choose(9); go(Act.YES, Act.OPTIONS); assertEquals("the plus has no options", listOf("add"), work.asked); work.asked.clear()
        assertFalse("Back leaves the page", page.back())
        work.search = "fog"; assertTrue("a search ends first", page.back()); assertEquals(listOf("all"), work.asked); assertFalse(page.back()); work.asked.clear()
        // A finger, on a cover and held on it.
        page.choose(0); shown.play(300)
        val columns = 4; val side = shown.screen.units.run { wide - side - 168 }
        shown.tap(64f + side / columns / 2f, 260f); assertEquals(listOf("go g0"), work.asked); work.asked.clear()
        shown.tap(64f + side / columns / 2f, 260f, held = 700); assertEquals(listOf("options g0"), work.asked)
    }

    @Test fun theGamesList() {
        val wrong = ArrayList<String>()
        for (screen in Screen.all) {
            val got = ArrayList<String>()
            val all = tiles(9).mapIndexed { i, t -> if (i < 4) t.copy(word = "412\u00a0MB", pale = false, part = null, says = "Keep the lamp burning through the long winter, and bring every boat home.", more = listOf("Somebody, 2026", "Download: 412\u00a0MB", "It also needs your own disc image, once."), verb = "Download") else t.copy(word = "You have it", pale = false, part = null, more = listOf("On this device")) }
            val page = CatalogPage(around(), { all }, { false }, { got += it }) {}
            val shown = show(page, screen)
            assertTrue(shown.said("4 to add"))
            wrong += shown.look("catalog", page)
            page.press(Act.YES, false); assertEquals(listOf("g0"), got)
            val none = CatalogPage(around(), { emptyList() }, { false }, {}) { got += "look" }
            wrong += show(none, screen).look("catalog_none", none); none.press(Act.YES, false); assertEquals("look", got.last())
        }
        assertEquals("", wrong.joinToString("\n"))
    }
}

/** The window for everything that is new. */
class UpdateLook : PagesLookBase() {
    private val notes = "- The lamp turns more smoothly.\n- The harbour no longer stays dark after a storm that lasts longer than three nights.\n- Fixed a crash when somebody rings the bell twice."
    private fun news(id: String, title: String, versions: Int, launcher: Boolean = false, fresh: Boolean = false) = News(id, title, if (fresh) "" else "1.0", "1.$versions", 45L shl 20,
        (versions downTo 1).map { Release("b$it", "1.$it", it.toLong(), if (it == 2) "" else notes) }, launcher, fresh, if (fresh) "Keep the lamp burning through the long winter, and bring every boat home." else "")
    private val game = news("g", "Lighthouse", 4)
    private val long = news("h", "The Extraordinarily Long Name of a Game Nobody Drew Anything for", 1)
    private val launcher = news("l", "Paradoxity Launcher", 2, launcher = true)
    private val fresh = news("n", "Still on its Way", 0, fresh = true)

    private inner class Work(override var things: List<News>, override var state: UpdatesState = UpdatesState()) : UpdateWork {
        override fun start(ids: List<String>) {}
        override fun pause() {}
        override fun cover(n: News) = if (n.id == "g") File(sample, "p1.webp").path else null
        override fun scene(n: News) = if (n.id == "h") CoverScene.of(dressed) else null
        override fun banner(n: News) = if (n.id == "g") Banner(File(sample, "back.webp").path, File(sample, "logo.webp").path) else if (n.id == "n") Banner(File(sample, "play.webp").path) else Banner()
        override fun seen() {}
    }

    @Test fun everyState() {
        val wrong = ArrayList<String>()
        for (screen in Screen.all + Screen.HANDHELD) {
            fun of(name: String, work: Work, first: String? = null, then: (UpdateWindow, Studio.Shown) -> Unit = { _, _ -> }) {
                val w = UpdateWindow(around(), work, first)
                val shown = show(w, screen); then(w, shown); shown.play(260); shown.settle()
                wrong += shown.look("update_$name", w)
            }
            of("one", Work(listOf(game)))
            of("three", Work(listOf(game, long, launcher)), "l")
            val loading = UpdateProgress(UpdatePhase.DOWNLOADING, 20L shl 20, 45L shl 20, 5L shl 20)
            of("running", Work(listOf(game, long, fresh, launcher), UpdatesState(running = "g", progress = loading, waiting = listOf("h", "n"))), "n") { w, _ -> w.press(Act.UP, false); w.press(Act.UP, false) }
            of("trouble", Work(listOf(game, long), UpdatesState(troubles = mapOf("g" to "There is no room for it: it needs 3,4\u00a0GB free."), resumable = setOf("h")))) { w, _ -> w.press(Act.UP, false); w.press(Act.UP, false); w.press(Act.YES, false) }
            of("done", Work(listOf(game, long))) { w, shown -> (w.press(Act.RIGHT, false)); shown.play(64); assertEquals("one button where there is no room for two", if (screen == Screen.SQUARE) UpdateWindow.TEXT else UpdateWindow.LATER, w.at) }
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    /** It wears the game in front like everything else of ours. */
    @Test fun inEveryLook() {
        val wrong = ArrayList<String>()
        for (look in Studio.looks(File(temp.root, "all"))) for (screen in listOf(Screen.HANDHELD, Screen.SQUARE)) {
            val busy = UpdatesState(running = "h", progress = UpdateProgress(UpdatePhase.DOWNLOADING, 20L shl 20, 45L shl 20, 5L shl 20))
            for ((name, state, ups) in listOf(Triple("news", UpdatesState(), 0), Triple("ours", UpdatesState(), 1), Triple("busy", busy, 2))) {
                val w = UpdateWindow(around(look), Work(listOf(game, long.copy(title = "The Long Winter of the Lighthouse Keeper"), launcher), state)); assertEquals(look.id, w.look.id)
                val shown = show(w, screen); repeat(ups) { w.press(Act.UP, false) }; shown.play(260); shown.settle()
                // How big a game's letters are, and its own colours, is not this test's business, as long as they can be read.
                wrong += shown.look("update_in_${look.id}_$name", w).filter { "small letters" !in it && "hard to read, 4" !in it }
            }
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    @Test fun allDone() {
        for (screen in Screen.all) {
            val work = Work(listOf(game, long)); val w = UpdateWindow(around(), work); val shown = show(w, screen)
            work.things = listOf(long); work.state = UpdatesState(running = "h"); w.press(Act.UP, false); shown.play(100)
            assertTrue("what is done stays in the list", shown.said("Done") && shown.said("Updating"))
            work.things = emptyList(); work.state = UpdatesState(); w.press(Act.DOWN, false); shown.play(300)
            assertTrue(shown.said("Everything is up to date") && shown.said("Close"))
            assertEquals("", shown.look("update_all_done", w).joinToString("\n"))
        }
    }

    /** The text is read with the stick, and with a finger. */
    @Test fun reading() {
        val w = UpdateWindow(around(), Work(listOf(game))); val shown = show(w, Screen.TV)
        w.press(Act.RIGHT, false); w.press(Act.RIGHT, false); assertEquals(UpdateWindow.TEXT, w.at); shown.play(100)
        val before = shown.picture(); w.press(Act.DOWN, false); shown.play(300); assertFalse("the text moved", shown.picture().sameAs(before))
        repeat(30) { w.press(Act.DOWN, false); shown.play(150) }; heard.clear(); w.press(Act.DOWN, false); shown.play(200); assertEquals("the end", listOf("wall"), heard)
        shown.look("update_read", w)
    }
}

/** The controller check, before anybody knows what the buttons do. */
class CheckLook : PagesLookBase() {
    @Test fun everyScreen() {
        val wrong = ArrayList<String>()
        for (screen in Screen.all + Screen.HANDHELD) for ((name, check) in listOf(
            "ask" to ControllerCheckState("pad", "Xbox Wireless Controller", 0), "wrong" to ControllerCheckState("pad", "Pro Controller with a Name Nobody Can Remember", 1, hint = "That was another one. Press the button shown above."),
            "swapped" to ControllerCheckState("pad", "Retroid Pocket Controller", 2, osSwapped = true), "done" to ControllerCheckState("pad", "DualSense", 2, osSwapped = false))) {
            val shown = Studio.show(screen) { Stage(Modifier.background(Color.Black), touch = screen.touch) { CheckView(check, {}, {}) } }.also { it.play(260) }
            "check_${name}_${screen.name}".let { n -> wrong += shown.check(shown.save(n)).map { "$n: $it" } }
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    @Test fun aFinger() {
        val got = ArrayList<String>()
        val shown = Studio.show(Screen.PHONE) { Stage(touch = true) { CheckView(ControllerCheckState("pad", "Pad", 0), { got += "pick $it" }, { got += "skip" }) } }.also { it.play(260) }
        shown.words("PlayStation").let { (x, y) -> shown.tap(x, y) }; shown.words("Skip").let { (x, y) -> shown.tap(x, y) }
        assertEquals(listOf("pick 2", "skip"), got)
    }
}
