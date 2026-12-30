// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import android.view.KeyEvent
import com.paradox.launcher.audio.Sfx
import com.paradox.launcher.audio.UiSounds
import com.paradox.launcher.input.Layers
import com.paradox.launcher.model.AchievementItem
import com.paradox.launcher.play.AchievementList
import com.paradox.launcher.play.Expect
import com.paradox.launcher.play.Measurement
import com.paradox.launcher.play.Pace
import com.paradox.launcher.play.PlayRecord
import com.paradox.launcher.sheet.Sheet
import com.paradox.launcher.sheet.SheetController
import com.paradox.launcher.sheet.SheetRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SheetTest {
    private object Quiet : UiSounds {
        override fun play(sfx: Sfx) = Unit
        override fun playNavigate() = Unit
        override fun playConfirm() = Unit
        override fun playBack() = Unit
        override fun playToggle(on: Boolean) = Unit
    }
    private var clock = 1000L
    private val layers = Layers()
    private val sheets = SheetController(Quiet, layers) { clock }
    private val did = mutableListOf<String>()
    private val a = KeyEvent.KEYCODE_BUTTON_A
    private val b = KeyEvent.KEYCODE_BUTTON_B
    private val down = KeyEvent.KEYCODE_DPAD_DOWN
    private val up = KeyEvent.KEYCODE_DPAD_UP

    @Test fun removingAsksTwiceAndMovingAwayForgets() {
        sheets.open { Sheet("Game", rows = listOf(SheetRow("x", "Remove", sure = "Press again") { did += "removed" }, SheetRow("y", "Other") { did += "other" })) }
        sheets.press(a)
        assertEquals("x", sheets.state.value.last().sure)
        sheets.press(down); sheets.press(up)
        sheets.press(a)
        assertEquals(emptyList<String>(), did)
        sheets.press(a)
        assertEquals(listOf("removed"), did)
        assertFalse(layers.any)
    }

    @Test fun aSwitchStaysOpenAndShowsTheNewState() {
        var on = false
        sheets.open { Sheet("Game", rows = listOf(SheetRow("f", "Favorite", on = on) { on = !on })) }
        sheets.press(a)
        assertTrue(on)
        assertEquals(true, sheets.top!!.rows[0].on)
        assertTrue(layers.any)
    }

    @Test fun oneSheetOverAnotherAndBack() {
        sheets.open { Sheet("One", rows = listOf(SheetRow("a", "Two", stays = true) { sheets.open { Sheet("Two", rows = listOf(SheetRow("p", "Pick") { did += "picked" })) } })) }
        sheets.press(a)
        assertEquals("Two", sheets.top!!.title)
        sheets.press(b)
        assertEquals("One", sheets.top!!.title)
        sheets.press(a); sheets.press(a)
        assertEquals(listOf("picked"), did)
        assertNull(sheets.top)
        assertFalse(layers.any)
    }

    @Test fun tooEarlyPressesDoNotAgree() {
        sheets.open { Sheet("Join?", rows = listOf(SheetRow("join", "Join") { did += "joined" }), guardMs = 400) }
        clock += 399; sheets.press(a)
        assertEquals(emptyList<String>(), did)
        clock += 1; sheets.press(a)
        assertEquals(listOf("joined"), did)
    }

    @Test fun aSheetWhoseGameIsGoneCloses() {
        var there = true
        sheets.open { if (there) Sheet("Game", rows = listOf(SheetRow("a", "A") { did += "a" })) else null }
        there = false
        assertTrue(sheets.press(a))
        assertEquals(emptyList<String>(), did)
        assertFalse(layers.any)
    }

    @Test fun hiddenAchievementsTellNothing() {
        val l = AchievementList(listOf(
            AchievementItem("a", "First", "Do it", 10),
            AchievementItem("b", "The butler", "Find out who did it", 40, hidden = true, icon = "skull"),
            AchievementItem("c", "Old", "", 5, unlockedAtMs = 100),
            AchievementItem("d", "New", "", 5, hidden = true, unlockedAtMs = 200)))
        assertEquals(listOf("New", "Old", "First", "Hidden achievement"), l.all.map { it.title })
        assertFalse(l.all.any { "butler" in it.title + it.text || it.icon == "skull" })
        assertEquals("2 of 4, 10 of 60 points", l.summary)
    }

    @Test fun speedIsMeasuredEstimatedOrUnknown() {
        val rec = PlayRecord(measured = listOf(Measurement("k", "1", Pace(5760.0, 100.0, 40)), Measurement("short", "1", Pace(300.0, 10.0, 20))))
        assertEquals(Expect(58, true), Expect.of(rec, "k", 60, chosenForPhone = true))
        assertEquals(Expect(60, false), Expect.of(rec, "short", 60, chosenForPhone = true))
        assertNull(Expect.of(rec, "other", 60, chosenForPhone = false))
    }
}
