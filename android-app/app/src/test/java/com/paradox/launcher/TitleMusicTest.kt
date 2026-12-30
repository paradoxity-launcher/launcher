// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.feel.TitleMusic
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** When the title music of a game starts, how it goes, and when it stays silent. */
@OptIn(ExperimentalCoroutinesApi::class)
class TitleMusicTest {
    private val a = File("a.mp3"); private val b = File("b.mp3")

    private class Tune(val file: File, val over: () -> Unit, val say: (String) -> Unit) : TitleMusic.Tune {
        var loud = 0f; var steps = ArrayList<Float>()
        override fun play(): Boolean { say("play ${file.name}"); return true }
        override fun pause() = say("pause ${file.name} at $loud")
        override fun rewind() = say("rewind ${file.name}")
        override fun loud(v: Float) { loud = v; steps += v }
        override fun close() = say("close ${file.name}")
    }
    private val said = ArrayList<String>()
    private val tunes = ArrayList<Tune>()
    private var free = true
    private fun TestScope.music() = TitleMusic(backgroundScope, object : TitleMusic.Instrument {
        override fun free() = free
        override suspend fun open(file: File, over: () -> Unit): TitleMusic.Tune? = if (file.name == "bad.mp3") null else Tune(file, over) { said += "$currentTime $it" }.also { tunes += it }
    }) { currentTime }

    @Test fun itStartsWhenSomebodyStays() = runTest {
        val m = music()
        m.want(a); advanceTimeBy(590); assertEquals(emptyList<String>(), said)
        advanceTimeBy(20); assertEquals(listOf("600 play a.mp3"), said); assertTrue(tunes[0].loud < 0.02f)
        advanceTimeBy(550); assertEquals(0.25f, tunes[0].loud, 0.02f)
        advanceTimeBy(600); assertEquals(0.5f, tunes[0].loud, 0f)
        assertTrue("it only gets louder", tunes[0].steps.zipWithNext().all { (x, y) -> y >= x })
        // Asked again and again, as with every per cent of a download: nothing changes.
        repeat(50) { m.want(a); advanceTimeBy(100) }; assertEquals(1, said.size)
    }

    @Test fun quickTurningIsSilent() = runTest {
        val m = music()
        repeat(12) { m.want(if (it % 2 == 0) a else b); advanceTimeBy(400); m.want(null); advanceTimeBy(150) }
        advanceTimeBy(20_000); assertEquals(emptyList<String>(), said)
    }

    @Test fun itGoesInHalfASecondAndTheNextOneComes() = runTest {
        val m = music()
        m.want(a); advanceTimeBy(5000); said.clear()
        m.want(b); advanceTimeBy(440); assertTrue(tunes[0].loud in 0.0001f..0.03f); assertEquals(emptyList<String>(), said)
        advanceTimeBy(30); assertEquals(listOf("5450 pause a.mp3 at 0.0"), said)
        advanceTimeBy(200); assertEquals("600 after the turn", listOf("5450 pause a.mp3 at 0.0", "5600 close a.mp3", "5600 play b.mp3"), said)
    }

    /** A call, or the player's own music: then it is silent until somebody was on another page and comes back. */
    @Test fun somebodyElseWantsToBeHeard() = runTest {
        val m = music()
        m.want(a); advanceTimeBy(5000); tunes[0].over(); said.clear()
        m.want(a); m.want(a, TitleMusic.PAGE); m.want(a); advanceTimeBy(30_000); assertEquals("it stays silent", emptyList<String>(), said)
        m.want(b); advanceTimeBy(100); m.want(a); advanceTimeBy(1000); assertEquals(1, said.count { it.endsWith("play a.mp3") })
    }

    /** Only looked at the next game for a moment: it goes on. Longer away: from the beginning. */
    @Test fun backAfterAMoment() = runTest {
        val m = music()
        m.want(a); advanceTimeBy(5000); m.want(null); advanceTimeBy(1000); m.want(a); advanceTimeBy(2000)
        assertEquals("the same one goes on", 1, tunes.size); assertTrue(said.none { "rewind" in it }); assertEquals(0.5f, tunes[0].loud, 0f)
        m.want(null); advanceTimeBy(7000); m.want(a); advanceTimeBy(2000); assertEquals(1, said.count { "rewind" in it })
        m.want(null); advanceTimeBy(9000); assertTrue("and then its memory is given back", said.last().endsWith("close a.mp3"))
    }

    @Test fun quieterOnAPage() = runTest {
        val m = music()
        m.want(a); advanceTimeBy(3000); m.want(a, TitleMusic.PAGE); advanceTimeBy(600); assertEquals(0.28f, tunes[0].loud, 0f)
        m.want(a); advanceTimeBy(600); assertEquals(0.5f, tunes[0].loud, 0f)
        // Before it began, and in the middle of coming in.
        val n = music(); n.want(b); advanceTimeBy(300); n.want(b, TitleMusic.PAGE); advanceTimeBy(5000); assertEquals(0.28f, tunes[1].loud, 0f)
        val o = music(); o.want(a); advanceTimeBy(900); o.want(a, TitleMusic.PAGE); advanceTimeBy(5000); assertEquals(0.28f, tunes[2].loud, 0f)
        assertEquals("one start each", 3, said.count { "play" in it })
    }

    @Test fun silentWhenItShouldBe() = runTest {
        val m = music()
        free = false; m.want(a); advanceTimeBy(5000); assertEquals("the player's own music plays", emptyList<String>(), said)
        free = true; m.want(File("bad.mp3")); advanceTimeBy(5000); assertEquals("a file that can't be played", emptyList<String>(), said)
        m.want(b); advanceTimeBy(5000); assertEquals(1, said.size)
    }
}
