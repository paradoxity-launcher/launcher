// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.look

import android.view.KeyEvent.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.paradox.launcher.home.HomePages
import com.paradox.launcher.home.HomePlace
import com.paradox.launcher.places.PartsSheet
import com.paradox.launcher.shell.LocalCalm
import com.paradox.launcher.shell.Stage
import com.paradox.launcher.shell.Start
import com.paradox.launcher.shell.StartPicture
import com.paradox.launcher.skin.Look
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The start picture, and what happens behind it. */
class StartLook : HomeLookBase() {
    private inner class Begun(screen: Screen, calm: Boolean = false, val home: HomePlace = home()) {
        var over by mutableStateOf(false)
        val start = Start(home, { home.near.map(home::lookOf) }) { over = true }
        val shown = Studio.show(screen) {
            Stage(touch = screen.touch) { CompositionLocalProvider(LocalCalm provides calm) { home.Draw(); if (!over) StartPicture(start) } }
        }
        /** Picture by picture until it is over. Returns how long that took. */
        fun end(each: () -> Unit = {}): Long {
            var ms = 0L
            while (!over) { each(); shown.pass(16, whole = false); ms += 16; assertTrue("it never ends", ms < 6000) }
            shown.play(400)
            return ms
        }
    }

    @Test fun theBarsBecomeTheMark() {
        for (screen in listOf(Screen.TV, Screen.PHONE, Screen.SQUARE)) {
            val a = Begun(screen)
            for ((n, ms) in listOf(80L, 160L, 240L, 200L, 240L).withIndex()) { a.shown.play(ms); if (!a.start.leaving) a.shown.save("start_${screen.name}_$n") }
            a.end(); a.shown.save("start_${screen.name}_over")
        }
    }

    /** Everything the player can meet is drawn once, and nobody hears or sees anything of it. */
    @Test fun everythingIsDrawnOnce() {
        val a = Begun(Screen.TV)
        val parts = HashSet<Pair<String, PartsSheet>>(); val places = HashSet<Float>()
        val ms = a.end { a.start.sample?.let { parts += it.look.id to it.sheet }; places += a.home.motion.place }
        for (look in listOf("lighthouse", Look.HOUSE.id)) assertEquals(look, PartsSheet.entries.toSet(), parts.filter { it.first == look }.map { it.second }.toSet())
        assertTrue("one turn to each side: $places", places.containsAll((-4..4).map { it / 4f }))
        assertTrue("$ms ms", ms < 2600)
        assertEquals("nothing is heard", emptyList<String>(), heard)
        assertEquals("nothing happens", emptyList<String>(), work.asked)
        assertEquals("lighthouse", a.home.page?.id); assertEquals(0f, a.home.motion.place, 0f); assertFalse(a.home.moving)

        val plain = show(home(), Screen.TV)
        plain.play(800)
        assertTrue("Home looks as if there had been no start", a.shown.save("start_then_home").below(60).sameAs(plain.picture().below(60)))
    }

    /** Whoever presses something wants to get in. */
    @Test fun aFingerLeavesOutTheRest() {
        val a = Begun(Screen.PHONE)
        a.shown.play(48)
        a.shown.tap(200f, a.shown.screen.units.high - 200f)
        a.end()
        assertTrue("${a.start.drawn} pictures", a.start.drawn < 4)
        assertEquals("it pressed nothing behind the picture", emptyList<String>(), work.asked)
        a.shown.tap(200f, a.shown.screen.units.high - 80 - a.shown.screen.units.tall(80) * 0.5f)
        assertEquals("the next press counts", 1, work.asked.size)
    }

    /** Big files after an update: whoever waits sees that something happens, and what. */
    @Test fun aLongWaitSaysSo() {
        for (calm in listOf(false, true)) {
            val a = Begun(Screen.TV, calm, home(emptyList()))
            fun says() = a.shown.said("Getting your games ready")
            a.shown.play(1700)
            assertFalse("not at every start", says())
            a.shown.play(700)
            assertTrue(says())
            val (one, two) = a.shown.save("start_waits_${if (calm) "calm" else "one"}") to a.shown.run { play(450); picture() }
            assertEquals("the bars light up in turn, unless it should be calm", calm, one.sameAs(two))
            assertFalse(a.start.leaving)
            a.home.show(HomePages.of(state))
            a.end()
            assertFalse(says())
            assertEquals("lighthouse", a.home.page?.id)
        }
    }

    @Test fun nothingSlidesWhenNothingShould() {
        val a = Begun(Screen.TV, calm = true)
        a.shown.play(32)
        a.shown.save("start_calm")
        assertTrue(a.start.joined)
        a.end()
    }

    /** The whole launcher: the start picture is the very first thing, and only when the app itself begins. */
    @Test fun onlyWhenTheAppBegins() {
        val a = Studio.app(Screen.TV, wait = false) { putBoolean("developer_options", true) }
        assertNotNull("with the very first picture", a.vm.shell.start)
        val first = a.save("start_app")
        val dots = IntArray(first.width * first.height).also { first.getPixels(it, 0, first.width, 0, 0, first.width, first.height) }
        assertTrue("black from edge to edge: nothing of what is behind it", dots.all { d -> maxOf(d shr 16 and 255, d shr 8 and 255, d and 255) <= 1 })
        a.key(KEYCODE_DPAD_RIGHT, KEYCODE_BUTTON_A)
        a.until("the start is over") { a.vm.shell.start == null }
        assertTrue(a.vm.uiState.value.loaded)
        assertFalse("the second press was meant for the picture as well", a.vm.layers.any)
        assertEquals("paradox", a.vm.shell.home.page?.id)
        a.still()
        a.key(KEYCODE_BUTTON_START)
        a.play(300); assertTrue("now a press counts", a.vm.layers.any || a.vm.shell.places.top.name != "home")
        a.key(KEYCODE_BUTTON_B); a.play(300); a.key(KEYCODE_BUTTON_B); a.play(300)
        assertEquals("home", a.vm.shell.places.top.name); assertNull("and the start doesn't come back", a.vm.shell.start)
    }
}
