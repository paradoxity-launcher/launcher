// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.home.LogoSize
import com.paradox.launcher.home.Row
import com.paradox.launcher.home.RowMotion
import com.paradox.launcher.shell.Units
import com.paradox.launcher.skin.Sides
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToInt

/** The row walks through every number there is: no logo twice, none outside its place, nothing jumps. */
class RowTest {
    private val shapes = listOf(3.4f, 1f, 2.2f, 6f, 0.8f, 2.9f, 4.4f)
    private val screens = listOf(1280 to 720, 915 to 412, 800 to 360, 640 to 360, 480 to 360).map { (w, h) -> Units.fit(w.toFloat(), h.toFloat(), true) } + Units.fit(1280f, 720f, false)

    private fun row(units: Units, count: Int, lines: Int = 4) = Row(units, List(count) { LogoSize.of(units, shapes[it % shapes.size], lines - it % 3) })
    private fun Row.left(i: Int) = x[i] - logos[i].wide * scale[i] / 2
    private fun Row.right(i: Int) = x[i] + logos[i].wide * scale[i] / 2
    private fun Row.seen(i: Int, wide: Int) = see[i] > 0.02f && right(i) > 0 && left(i) < wide

    @Test fun atRestThereIsOneLogoAndTheNextOne() {
        for (u in screens) for (n in 1..50) {
            val row = row(u, n)
            for (at in 0 until n) {
                row.place(at.toFloat(), 0f)
                val there = (0 until n).filter { row.seen(it, u.wide) }
                assertEquals("$n games at $at on $u", if (n == 1) listOf(0) else listOf(at, (at + 1) % n).sorted(), there)
                val open = row.logos[at]
                assertEquals(1f, row.scale[at], 1e-4f)
                assertEquals(u.left + 204f, row.x[at], 1e-3f)
                assertTrue("over its buttons, inside the screen", row.left(at) >= 0 && row.y[at] - open.high / 2 >= 13.9f)
                if (n > 1) { val next = (at + 1) % n; assertEquals("ends 64 before the right side", u.wide - 64f, row.right(next), 0.01f) }
                assertEquals("exactly, or everything is mixed and cut", 1f, row.menuSee(at), 0f); assertEquals(0f, row.menuShift(at), 1e-3f)
                for (i in 0 until n) if (i != at) assertEquals(0f, row.menuSee(i), 0f)
            }
        }
    }

    /** In steps of 0.01 through the whole row and around its end. */
    @Test fun nothingJumpsAndNothingIsThereTwice() {
        for (u in screens) for (n in listOf(2, 3, 4, 9, 50)) for (run in listOf(0f, 0.5f, 1f)) {
            val row = row(u, n)
            val (px, py, ps) = List(3) { FloatArray(n) }
            for (step in 0..(minOf(n, 9) + 1) * 100) {
                row.place(step / 100f, run)
                for (i in 0 until n) {
                    val here = row.seen(i, u.wide)
                    if (step > 0 && here && row.see[i] > 0.05f && ps[i] > 0.05f)
                        assertTrue("$n games, step $step, logo $i on $u: ${px[i]} to ${row.x[i]}", abs(row.x[i] - px[i]) < 60 && abs(row.y[i] - py[i]) < 16)
                    px[i] = row.x[i]; py[i] = row.y[i]; ps[i] = if (here) row.see[i] else 0f
                }
                // Two menus are never seen at once.
                assertTrue((0 until n).count { row.menuSee(it) > 0 } <= 1)
            }
        }
    }

    @Test fun logosThatWaitNeverLieOnEachOther() {
        for (u in screens) for (n in listOf(3, 5, 12)) for (run in listOf(0f, 1f)) {
            val row = row(u, n)
            for (step in 0..n * 20) {
                row.place(step / 20f, run)
                val waiting = (0 until n).filter { !row.front[it] && row.seen(it, u.wide) }.sortedBy { row.x[it] }
                for ((a, b) in waiting.zipWithNext()) assertTrue("$n games, step $step on $u", row.right(a) < row.left(b))
            }
        }
    }

    @Test fun aLogoThatIsPaintedAlreadyLandsExactlyThere() {
        val u = Units.fit(1280f, 720f, false)
        val z = LogoSize.of(u, 2.5f, 4, Sides(100f, 60f, 500f, 200f))
        assertEquals(350f, z.openX, 0.01f); assertEquals(160f, z.openY, 0.01f)
        val row = Row(u, listOf(z, LogoSize.of(u, 3f, 4)))
        row.place(0f, 0f)
        assertEquals("nothing stands over the picture's own", 0f, row.see[0], 1e-4f)
        row.place(0.2f, 0f)
        assertEquals(1f, row.see[0], 0.01f)
    }

    private class Ears : RowMotion.Hear {
        val all = ArrayList<String>()
        override fun pass(n: Int, side: Int, more: Float) { all += "pass $n${if (side < 0) " left" else ""}" }
        override fun land(n: Int, more: Float) { all += "land $n" }
        override fun chosen(n: Int) { all += "at $n" }
        fun take() = all.toList().also { all.clear() }
    }

    /** Runs it at [hz] pictures a second until it stands still. Returns how long that took in ms. */
    private fun RowMotion.rest(from: Long, hz: Int = 60): Long {
        var t = from
        while (moving && t < from + 5000) { t += 1000 / hz; step(1f / hz, t) }
        assertFalse("it never stands still", moving)
        return t - from
    }

    @Test fun onePressIsOneTickAndOneClick() {
        for (hz in listOf(30, 60, 120)) {
            val ears = Ears()
            val m = RowMotion(5, 0, ears)
            assertTrue(m.turn(1, 1000))
            assertEquals("in the moment of the press", listOf("pass 1", "at 1"), ears.take())
            var t = 1000L
            while ("land 1" !in ears.all && t < 2000) { t += 1000 / hz; m.step(1f / hz, t) }
            assertTrue("clicks after ${t - 1000} ms at $hz pictures", t - 1000 in 120..300)
            m.rest(t, hz)
            assertEquals(listOf("land 1"), ears.take())
            assertEquals(1f, m.place, 0f)
        }
    }

    @Test fun theRowHasNoEnd() {
        val ears = Ears()
        val m = RowMotion(3, 0, ears)
        m.turn(-1, 1000); m.rest(1000)
        assertEquals(listOf("pass 2 left", "at 2", "land 2"), ears.take())
        assertEquals(2, m.at); assertEquals(2f, m.place, 0f)
        m.turn(1, 3000); m.rest(3000)
        assertEquals(0, m.at)
        assertFalse(RowMotion(1, 0, ears).turn(1, 0))
    }

    @Test fun manyPressesGiveManyTicksAndOneClick() {
        val ears = Ears()
        val m = RowMotion(9, 0, ears)
        var t = 1000L
        m.held = true
        repeat(6) { m.turn(1, t); repeat(9) { t += 16; m.step(0.016f, t) } }
        m.held = false
        assertTrue("the row has come closer", m.run > 0.9f)
        assertEquals("the first press still brings its picture, then the picture waits", 1, m.under)
        m.rest(t)
        val all = ears.take()
        assertEquals(listOf(1, 2, 3, 4, 5, 6).map { "pass $it" }, all.filter { it.startsWith("pass") })
        assertEquals(listOf("land 6"), all.filter { it.startsWith("land") })
        assertEquals(6, m.under); assertEquals(0f, m.run, 0f)
    }

    @Test fun aFingerHoldsTheRowAndAPushGoesOneGameFurther() {
        val ears = Ears()
        val m = RowMotion(6, 2, ears)
        fun drag(games: Float, ms: Int, at: Long): Long {
            var t = at
            m.grab(0f, t)
            val pictures = ms / 16
            for (i in 1..pictures) { t += 16; m.push(games * i / pictures, t); m.step(0.016f, t) }
            m.release(t); m.rest(t)
            return t + 1000
        }
        // To the left with the finger is to the next game.
        var t = drag(-0.3f, 100, 1000); assertEquals("a quick push", 3, m.at)
        t = drag(-0.3f, 2000, t); assertEquals("too slow and too short: back again", 3, m.at)
        t = drag(0.7f, 2000, t); assertEquals("past the middle", 2, m.at)
        ears.take()
        drag(-1.2f, 90, t); assertEquals("never more than one further", 4, m.at)
        assertEquals("one click", 1, ears.take().count { it.startsWith("land") })
    }

    @Test fun behindTheStartPictureNobodyHearsIt() {
        val ears = Ears()
        val m = RowMotion(5, 0, ears)
        for (quarter in -4..4) { m.rehearse(quarter / 4f); assertEquals(quarter / 4f, m.place, 0f); assertFalse(m.moving) }
        m.rehearse(0.5f)
        assertEquals("between two games both pictures are drawn", listOf(0, 1), listOf(m.under, m.over)); assertEquals(0.5f, m.mix, 1e-4f)
        m.show(m.at)
        assertEquals(listOf(0, 0), listOf(m.at, m.under)); assertEquals(0f, m.place, 0f); assertEquals(0f, m.mix, 0f)
        assertEquals(emptyList<String>(), ears.take())
    }

    @Test fun calmMeansThereAtOnce() {
        val ears = Ears()
        val m = RowMotion(5, 0, ears).apply { calm = true }
        m.turn(1, 1000)
        assertEquals(1f, m.place, 0f); assertEquals(1, m.under)
        m.rest(1000)
        m.turn(1, 1200); m.turn(1, 1230)
        m.rest(1230)
        assertEquals(listOf("pass 1", "at 1", "land 1", "pass 2", "at 2", "pass 3", "at 3", "land 3"), ears.take())
    }

    @Test fun aNewPressTakesOverInTheMiddle() {
        val m = RowMotion(7, 0, Ears())
        var t = 0L
        m.turn(1, t)
        repeat(5) { t += 16; m.step(0.016f, t) }
        val before = m.place
        m.turn(-1, t + 400)
        t += 416; m.step(0.016f, t)
        assertTrue("no jump: $before to ${m.place}", abs(m.place - before) < 0.2f)
        m.rest(t)
        assertEquals(0, m.at); assertEquals(0, m.place.roundToInt())
    }
}
