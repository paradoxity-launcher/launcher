// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.runner.JoinOffer
import com.paradox.launcher.runner.PadPlayers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PadPlayersTest {
    private val seen = HashMap<Int, Pair<Long, Long>>()
    private val who = PadPlayers { port, axes, controls -> seen[port] = axes to controls }
    private fun buttons(port: Int) = (seen.getValue(port).second and 0xFFFF).toInt()
    private fun connected(port: Int) = (seen[port]?.second ?: 0L) ushr 48 and 1L == 1L
    private fun hold(id: Int, bits: Int) { who.pad(id).buttons = bits; who.publish(who.playerOf(id)) }

    @Test fun everyControllerIsPlayerOne() {
        hold(1, 0x1000); hold(2, 0x2000)
        assertEquals(0x3000, buttons(0))
        assertFalse(connected(1))
        who.pad(1).axes = 0x0100L; who.pad(2).axes = 0x4000L; who.publish(0)
        assertEquals("the stick that is pushed further counts", 0x4000L, seen.getValue(0).first)
        who.pad(2).axes = 0x8000L; who.publish(0)
        assertEquals("full left is further than a little right", 0x8000L, seen.getValue(0).first)
    }

    private fun controls(player: Int, vararg ids: Int) = ids.filter { who.playerOf(it) == player }

    @Test fun joinsAndLeaves() {
        who.players = 2
        hold(1, 0); hold(2, 0x10)
        who.sit(2, 1)
        assertEquals(0, buttons(0)); assertEquals("nothing is held in the new place", 0, buttons(1)); assertTrue(connected(1))
        hold(2, 0x300); hold(1, 0x1000)
        assertEquals(0x1000, buttons(0)); assertEquals(0x300, buttons(1))
        who.leave(1)
        assertFalse(connected(1)); assertEquals(0, buttons(0))
        hold(2, 0x20); assertEquals("player 1's again", 0x20, buttons(0))
    }

    @Test fun onlyWhenItMakesSense() {
        hold(1, 0); hold(2, 0)
        assertFalse("a game for one", who.couldJoin(2)); who.sit(2, 1); assertEquals(0, who.playerOf(2))
        who.players = 2
        who.remove(2)
        assertFalse("nobody would be player 1", who.couldJoin(1))
        hold(2, 0); hold(3, 0)
        assertTrue(who.couldJoin(2)); who.sit(2, 1)
        assertFalse("all places are taken", who.couldJoin(3)); assertNull(who.free())
        assertEquals(1, who.remove(2))
        assertFalse(connected(1)); assertTrue(who.couldJoin(3))
    }

    @Test fun fourCanPlay() {
        who.players = 4
        (1..5).forEach { hold(it, 0) }
        (2..4).forEach { who.sit(it, who.free()!!) }
        assertNull(who.free())
        (1..4).forEach { hold(it, 1 shl it) }
        (1..4).forEach { assertEquals(1 shl it, buttons(it - 1)) }
        who.sit(5, 2); assertEquals("a seat has one controller", listOf(5), controls(2, 1, 2, 3, 4, 5)); assertEquals(0, who.playerOf(3))
    }

    @Test fun touchBelongsToWhoeverTookIt() {
        who.players = 2
        hold(1, 0)
        who.touch(1); assertTrue(connected(1))
        who.touchButtons = 0x4000; who.publish(who.touchPlayer)
        assertEquals(0, buttons(0)); assertEquals(0x4000, buttons(1))
        who.leave(1); assertEquals(0, who.touchPlayer); assertFalse(connected(1)); assertEquals(0, buttons(0))
    }

    @Test fun playerOneTakingSomethingLeavesNobodyWithoutControls() {
        who.players = 2
        hold(1, 0); hold(2, 0); who.sit(2, 1)
        who.sit(2, 0)
        assertEquals("touch for the controller", 1, who.touchPlayer); assertEquals(0, who.playerOf(2))
        who.touch(0)
        assertEquals("and a controller for touch", listOf(1), controls(1, 1, 2)); assertEquals(0, who.touchPlayer)
        assertTrue(connected(0)); assertTrue(connected(1))
    }

    @Test fun touchIsPlayerOneAndNothingSticks() {
        who.players = 2
        hold(1, 0); hold(2, 0); who.sit(2, 1); hold(2, 0x300)
        who.touchButtons = 0x4000; who.touchStick = 0x7FFFL; who.publish(0)
        assertEquals(0x4000, buttons(0)); assertEquals(0x7FFFL, seen.getValue(0).first)
        who.letGo()
        assertEquals(0, buttons(0)); assertEquals(0, buttons(1)); assertTrue(connected(0)); assertTrue(connected(1))
        who.remove(1)
        assertTrue("player 1 stays connected without a pad", connected(0))
    }

    // ---- Start joins -------------------------------------------------------------------------

    private val offer = JoinOffer()

    @Test fun startOnAnotherControllerJoins() {
        assertEquals(JoinOffer.Answer.PASS, offer.press(1, false, true, 0))
        assertEquals("told at the first press", JoinOffer.Answer.ASK, offer.press(2, false, true, 1_000))
        assertEquals(JoinOffer.Answer.PASS, offer.press(2, false, true, 1_100))
        assertEquals(JoinOffer.Answer.JOIN, offer.press(2, true, true, 5_000))
    }

    @Test fun startFirstAsksAndThenJoins() {
        offer.press(1, false, true, 0)
        assertEquals("the game does not pause for it", JoinOffer.Answer.ASK_ONLY, offer.press(2, true, true, 1_000))
        assertEquals(JoinOffer.Answer.JOIN, offer.press(2, true, true, 2_000))
    }

    @Test fun playerOneCanPickUpTheOtherController() {
        offer.press(1, true, true, 0)
        offer.press(2, false, true, 1_000)
        assertEquals("the question is gone, and the first one lies there unused", JoinOffer.Answer.PASS, offer.press(2, true, true, 1_000 + JoinOffer.BUSY_MS))
        offer.press(1, false, true, 60_000)
        assertEquals("now both are used", JoinOffer.Answer.ASK_ONLY, offer.press(2, true, true, 61_000))
        assertEquals("player 1's own Start always pauses once nobody else plays", JoinOffer.Answer.PASS, offer.press(1, true, true, 200_000))
    }

    @Test fun aFullTableAsksNobody() {
        offer.press(1, false, false, 0)
        assertEquals(JoinOffer.Answer.PASS, offer.press(2, true, false, 1_000))
        assertEquals("a place got free", JoinOffer.Answer.ASK_ONLY, offer.press(2, true, true, 2_000))
        offer.gone(2); assertEquals(JoinOffer.Answer.ASK, offer.press(2, false, true, 3_000))
    }

    @Test fun whoLeftIsAskedAgainAndCanJoinAgain() {
        offer.press(1, false, true, 0); offer.press(2, false, true, 1_000)
        assertEquals(JoinOffer.Answer.JOIN, offer.press(2, true, true, 2_000))
        offer.press(2, false, false, 3_000)             // plays as player 2, then leaves in the menu
        assertEquals(JoinOffer.Answer.ASK, offer.press(2, false, true, 90_000))
        assertEquals(JoinOffer.Answer.JOIN, offer.press(2, true, true, 91_000))
        assertEquals("also with Start first", JoinOffer.Answer.ASK_ONLY, offer.press(2, true, true, 200_000))
    }

    @Test fun theMenuCountsAsPlaying() {
        offer.press(1, false, true, 0); offer.press(2, false, true, 1_000)
        offer.used(1, 60_000)
        assertEquals(JoinOffer.Answer.ASK_ONLY, offer.press(2, true, true, 61_000))
    }

    // ---- seats that move on ------------------------------------------------------------------

    @Test fun aControllerComesBackToItsSeat() {
        who.players = 4; who.came(1, "own"); who.came(2, "xbox"); who.sit(2, 1)
        assertEquals(1, who.went(2)); assertFalse(who.taken(1))
        assertEquals("another number, the same controller", 1, who.came(7, "xbox")); assertEquals(1, who.playerOf(7))
        who.went(7); who.came(3, "other"); who.sit(3, 1)
        assertNull("somebody else sits there", who.came(7, "xbox")); assertEquals(0, who.playerOf(7))
    }

    @Test fun seatsTakenInTheLauncherCloseUpInTheGame() {
        who.players = 4; listOf("own", "a", "b").forEachIndexed { i, n -> who.came(i + 1, n) }
        who.sit(2, 1); who.sit(3, 3); who.leave(1)
        assertEquals(mapOf("b" to 1), who.seating())
        val game = PadPlayers { _, _, _ -> }.also { it.players = 2; it.expect(mapOf("b" to 1, "x" to 2)) }
        assertNull(game.came(1, "own")); assertEquals(1, game.came(9, "b")); assertNull("no place for a third", game.came(8, "x"))
    }
}
