// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.runner.NetReport
import com.paradox.launcher.runner.OnlineGame
import com.paradox.launcher.runner.OnlineNews
import com.paradox.launcher.social.NetAddress
import com.paradox.launcher.social.NetPipe
import com.paradox.launcher.social.NetRoom
import com.paradox.launcher.social.PlayLink
import com.paradox.launcher.social.PlayPort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class OnlineGameTest {
    private val news = mutableListOf<OnlineNews>()
    private val at = NetAddress("127.0.0.1", 1, "ab".repeat(32))
    private fun room(with: String, host: Boolean) = NetRoom(with, host, "0".repeat(48), at)
    private fun say(state: String, more: String = "") = NetReport.of("""{"state":"$state"$more}""")!!

    /** Dying ends nothing and says nothing, in every game: they watch, and come back by the game's own rule. */
    @Test fun dyingSaysNothing() {
        for (visit in listOf(true, false)) {
            news.clear(); val g = OnlineGame(if (visit) "mika" else "") { news += it }
            g.network(true); g.seat(room("mika", host = !visit)); g.heard(say("together", ""","screen":"level"""")); assertEquals(1, news.size)
            // One has fallen: the game goes on. Then both have, and the game shows its own page for that, and loads.
            for (now in listOf("level", "page", "loading", "level")) {
                g.heard(say("together", ""","watching":${visit && now != "level"},"screen":"$now""""))
                assertEquals("$visit $now", "", g.view.line); assertNull(g.view.cover); assertNull(g.view.over); assertTrue(g.view.together); assertEquals("nothing is told", 1, news.size)
            }
        }
    }

    /** Both said yes to playing together, and the friend's game is still loading: that is said instead of a line that something doesn't connect. */
    @Test fun theFriendsGameIsStillLoading() {
        val g = OnlineGame("mika") { news += it }
        g.waits("Their game is starting"); assertEquals("first the network itself", "Connecting to ParadoxNet", g.view.cover)
        g.network(true); assertEquals("Their game is starting", g.view.cover); assertNull(g.view.over); assertEquals(2, g.role)
        g.waits(""); assertEquals("Connecting", g.view.cover)
        g.waits("Their game is starting"); g.seat(room("mika", host = false)); g.waits(""); g.heard(say("joining")); assertEquals("Connecting", g.view.cover)
        g.heard(say("together")); assertNull(g.view.cover)
        // A game that goes over while it runs: the player goes on in their own until then.
        val own = OnlineGame("", live = true) { news += it }
        own.waits("Waiting for @mika"); assertEquals("Waiting for @mika", own.view.line); assertNull(own.view.cover); assertEquals("still their own game", 0, own.role); assertFalse(own.view.watching)
        own.waits(""); assertEquals("", own.view.line)
    }

    @Test fun aVisitFromStartToEnd() {
        val g = OnlineGame("mika") { news += it }
        assertEquals("a visit before anything else happens", 2, g.role)
        assertNotNull(g.view.cover); assertTrue(g.view.visit); assertTrue(g.view.watching || g.view.cover != null)
        g.network(true)
        assertEquals("Connecting", g.view.cover)
        g.seat(room("mika", host = false))
        g.heard(say("joining", ""","percent":40"""))
        assertEquals(40, g.view.percent); assertEquals("Getting the game", g.view.cover)
        g.heard(say("catching")); assertEquals("Almost there", g.view.cover); assertEquals(-1, g.view.percent)
        g.heard(say("together", ""","screen":"level""""))
        assertNull(g.view.cover); assertTrue(g.view.together); assertFalse(g.view.watching); assertEquals("", g.view.line)
        assertEquals(1, news.size); assertTrue(news[0].good)
        // The host opens the map: this player only watches.
        g.heard(say("together", ""","watching":true,"screen":"menu"""")); assertTrue(g.view.watching); assertEquals("@mika is choosing", g.view.line); assertTrue(g.view.later)
        g.heard(say("together", ""","watching":true,"screen":"movie"""")); assertEquals("@mika can skip this", g.view.line); assertFalse(g.view.later)
        g.heard(say("together", ""","watching":true,"screen":"loading"""")); assertEquals("", g.view.line); assertTrue(g.view.watching)
        // A break is only a line: the picture stays.
        g.heard(say("waiting")); assertNull(g.view.cover); assertEquals("Waiting for @mika", g.view.line); assertTrue(g.view.watching)
        g.heard(say("joining", ""","percent":10""")); assertNull(g.view.cover); assertEquals("Connecting to @mika again", g.view.line)
        g.heard(say("alone")); assertEquals("the same line all the way back", "Connecting to @mika again", g.view.line)
        g.heard(say("away")); assertEquals("@mika paused the game", g.view.line)
        g.heard(say("together")); assertEquals("said once only", 1, news.size)
        g.seat(null)
        assertEquals("@mika stopped playing.", g.view.over); assertEquals(0, g.role)
        // Nothing after the end brings it back.
        g.heard(say("together")); g.seat(room("mika", host = false)); assertEquals(0, g.role); assertNotNull(g.view.over)
    }

    /** A game that goes over by itself shows its own page on the way, and is the player's own again afterwards. */
    @Test fun aVisitOfARunningGame() {
        val g = OnlineGame("mika", live = true) { news += it }
        assertNull(g.view.cover); assertEquals(2, g.role)
        g.network(true); g.seat(room("mika", host = false)); g.heard(say("joining")); assertNull(g.view.cover); assertEquals("", g.view.line)
        g.heard(say("together", ""","screen":"level"""")); assertTrue(g.view.together); assertEquals("You are in", news.single().title)
        g.heard(say("waiting", ""","screen":"level"""")); assertEquals("Waiting for @mika", g.view.line); assertNull(g.view.cover)
        g.heard(say("ended", ""","why":"removed"""")); assertEquals("@mika ended your visit.", g.view.over); assertEquals(0, g.role)
        // Left on purpose: nobody has to be told why.
        val own = OnlineGame("mika", live = true) { news += it }.apply { network(true); seat(room("mika", host = false)); heard(say("ended", ""","why":"self"""")) }
        assertEquals("", own.view.over)
        val host = OnlineGame("", live = true) { news += it }.apply { seat(room("mika", host = true)); heard(say("together", ""","screen":"level"""")) }
        news.clear(); host.heard(say("ended", ""","why":"self"""")); assertTrue(news.isEmpty())
    }

    @Test fun whyAVisitCannotWork() {
        fun over(json: String) = OnlineGame("mika") {}.apply { seat(room("mika", false)); heard(NetReport.of(json)!!) }.view.over!!
        assertTrue(over("""{"state":"ended","why":"refused","reason":2}""").contains("game files"))
        assertTrue(over("""{"state":"ended","why":"refused","reason":1}""").contains("versions"))
        assertTrue(over("""{"state":"ended","why":"refused","reason":3}""").contains("setting"))
        assertTrue(over("""{"state":"ended","why":"gone"}""").contains("connection"))
        assertEquals("@mika stopped playing.", over("""{"state":"ended","why":"left"}"""))
        assertEquals("No", OnlineGame("mika") {}.apply { refused("") ; refused("No") }.view.over)
        assertNotNull(OnlineGame("mika") {}.apply { gameOver() }.view.over)
        // Nobody sat down yet: no seat is not an end.
        assertNull(OnlineGame("mika") {}.apply { seat(null) }.view.over)
        assertNull(NetReport.of("nonsense")); assertNull(NetReport.of("{}"))
    }

    @Test fun theHostPlaysOn() {
        val g = OnlineGame("") { news += it }
        assertEquals(0, g.role); assertNull(g.view.cover)
        g.refused("x"); g.gameOver(); assertNull("a player's own game is never over because of the network", g.view.over)
        g.seat(room("zed", host = true)); assertEquals(1, g.role); assertEquals("zed", g.view.with)
        g.heard(say("joining", ""","percent":5""")); assertEquals("@zed is joining", g.view.line); assertNull(g.view.cover); assertFalse(g.view.watching)
        g.heard(say("together", ""","watching":false,"screen":"menu"""")); assertEquals("", g.view.line)
        assertEquals("@zed is here", news.last().title)
        g.heard(say("away")); assertEquals("@zed is away", g.view.line)
        g.seat(null)
        assertEquals("@zed left", news.last().title); assertEquals(0, g.role); assertEquals("", g.view.with); assertEquals("", g.view.line); assertEquals(2, news.size)
        // The next one is greeted again. Leaving is said once, whoever hears of it first.
        g.seat(room("zed", host = true)); g.heard(say("together")); g.heard(say("ended", ""","why":"left"""")); g.seat(null)
        assertEquals(4, news.size)
        // Someone who never got in didn't leave.
        g.seat(room("pest", host = true)); g.heard(say("ended", ""","why":"refused","reason":2""")); g.seat(null)
        assertEquals(5, news.size); assertEquals("@pest could not join", news.last().title)
    }

    /** No server there: it keeps trying without a storm, waits for the game first, and stops at once. */
    @Test fun aWayThatDoesNotWork() {
        val tries = CopyOnWriteArrayList<Long>()
        var listens = false
        val port = object : PlayPort {
            override fun listens() = listens
            override fun link(number: Int) = error("never")
            override fun unlink(number: Int) = error("never")
            override fun take(link: Int, into: ByteArray) = -1
            override fun heard(link: Int, from: ByteArray, size: Int) = false
        }
        val way = PlayLink(room("mika", true), port, pipe = { tries += System.nanoTime(); NetPipe(NetAddress("127.0.0.1", 1, "ab".repeat(32))) })
        Thread.sleep(200); assertEquals("the game doesn't listen yet", 0, tries.size)
        listens = true
        Thread.sleep(3_000)
        way.close()
        val n = tries.size
        assertTrue("$n", n in 1..4)
        Thread.sleep(700); assertTrue(tries.size <= n + 1)
    }
}
