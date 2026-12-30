// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.audio.Sfx
import com.paradox.launcher.audio.UiSounds
import com.paradox.launcher.ingame.Control
import com.paradox.launcher.ingame.PlayersController
import com.paradox.launcher.ingame.Table
import com.paradox.launcher.input.Layers
import com.paradox.launcher.runner.PadPlayers
import com.paradox.launcher.sheet.SheetController
import com.paradox.launcher.social.Being
import com.paradox.launcher.social.Person
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The seats around the ring: choosing what a player plays with, names, leaving. */
class PlayersTest {
    private object Quiet : UiSounds { override fun play(s: Sfx) = Unit; override fun playNavigate() = Unit }
    private inner class T(override val seats: Int) : Table {
        override var last: Int? = null
        val who = PadPlayers { _, _, _ -> }.also { it.players = seats; it.pad(1); it.pad(2) }
        override fun controls() = listOf(Control(1, "Own", who.playerOf(1)), Control(2, "Xbox", who.playerOf(2)), Control(Control.TOUCH, "Touch", who.touchPlayer))
        override fun taken(player: Int) = who.taken(player)
        override fun give(control: Control, player: Int) { if (control.touch) who.touch(player) else who.sit(control.id, player) }
        override fun leave(player: Int) = who.leave(player)
    }
    private val layers = Layers()
    private val sheets = SheetController(Quiet, layers) { 0 }
    private val mika = Person("mika", "FOX", Being.ONLINE)
    private fun rig(seats: Int = 2) = T(seats).let { it to PlayersController(it, { listOf(mika) }, sheets, Quiet) }
    private fun PlayersController.lit() = (0 until seats).filter(::taken).toSet()
    private fun pick(id: String) = sheets.top!!.rows.indexOfFirst { it.id == id }.also { assertTrue(id, it >= 0) }.let(sheets::tap)

    @Test fun aSeatIsGivenAndLeft() {
        val (t, p) = rig()
        assertEquals(setOf(0), p.lit())
        p.tap(1); assertFalse("nobody there: nothing to leave", sheets.top!!.rows.any { it.id == "leave" })
        assertEquals("what is free comes first", "Xbox", sheets.top!!.rows[sheets.top!!.start].label)
        assertEquals("says who has it now", "Player 1", sheets.top!!.rows.first { it.id == "with:1" }.value)
        pick("with:2")
        assertEquals(setOf(0, 1), p.lit()); assertEquals("Xbox", p.plays(1)!!.label); assertEquals("Own", p.plays(0)!!.label)
        p.tap(1); assertTrue(sheets.top!!.rows.first { it.id == "with:2" }.inUse); assertTrue("the one in use is selected", sheets.top!!.rows[sheets.top!!.start].inUse)
        pick("leave"); assertEquals("it asks once more", setOf(0, 1), p.lit()); pick("leave"); assertEquals(setOf(0), p.lit()); assertEquals(0, t.who.playerOf(2))
    }

    @Test fun touchIsOnlyNamedWhenItIsAllThereIs() {
        val (_, p) = rig()
        assertEquals("Own", p.plays(0)!!.label)
        p.tap(1); pick("with:${Control.TOUCH}"); assertTrue(p.plays(1)!!.touch); assertEquals("Own", p.plays(0)!!.label)
    }

    /** A device without a controller and without a touch screen: a press still answers. */
    @Test fun nothingToPlayWith() {
        val bare = object : Table {
            override val seats = 2
            override val last: Int? = null
            override fun controls() = emptyList<Control>()
            override fun taken(player: Int) = player == 0
            override fun give(control: Control, player: Int) = Unit
            override fun leave(player: Int) = Unit
        }
        PlayersController(bare, { emptyList() }, sheets, Quiet).tap(1)
        assertEquals("Connect a controller, then it is in this list." to listOf("ok"), sheets.top!!.let { it.text to it.rows.map { r -> r.id } })
    }

    @Test fun aGuestCanHaveAFriendsName() {
        val (_, p) = rig()
        p.tap(1); pick("with:2"); p.tap(1); pick("who"); pick("mika")
        assertEquals(mika, p.friend(1))
        p.tap(1); pick("leave"); pick("leave"); p.look()
        assertNull("the next guest is somebody else", p.friend(1))
    }

    @Test fun playerOneIsShownWithTheControllerInTheirHands() {
        val (t, p) = rig()
        assertEquals("Own", p.plays(0)!!.label)
        t.last = 2; assertEquals("Xbox", p.plays(0)!!.label)
        p.tap(1); pick("with:2"); assertEquals("it belongs to someone else now", "Own", p.plays(0)!!.label)
    }
}
