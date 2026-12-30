// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.runner.PortTouchLayout
import com.paradox.launcher.runner.RawTouches
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The fingers of a game that reads them itself. */
class RawTouchesTest {
    private val got = ArrayList<String>()
    private val hand = RawTouches { finger, what, x, y, ms -> got += "$finger ${" dmuc"[what]} ${x.toInt()} ${y.toInt()} $ms" }
    private fun heard(vararg lines: String) { assertEquals(lines.toList(), got.toList()); got.clear() }

    @Test fun aFingerKeepsItsNumberUntilItLifts() {
        hand.down(70, 1f, 2f, 10); hand.down(71, 3f, 4f, 11); heard("0 d 1 2 10", "1 d 3 4 11")
        hand.up(70, 5f, 6f, 12); hand.move(71, 7f, 8f, 13); heard("0 u 5 6 12", "1 m 7 8 13")
        hand.down(72, 9f, 9f, 14); heard("0 d 9 9 14")
        hand.up(71, 7f, 8f, 15, cancelled = true); heard("1 c 7 8 15")
    }

    @Test fun nothingIsSaidTwiceOrOfAFingerNobodyKnows() {
        hand.move(5, 1f, 1f, 1); hand.up(5, 1f, 1f, 2); heard()
        hand.down(5, 1f, 1f, 3); hand.down(5, 2f, 2f, 4); hand.move(5, 1f, 1f, 5); heard("0 d 1 1 3")
    }

    @Test fun whenSomethingElseComesEveryFingerEnds() {
        hand.down(1, 1f, 1f, 1); hand.down(2, 2f, 2f, 2); hand.move(1, 3f, 3f, 3); got.clear()
        hand.stop(); heard("0 c 3 3 3", "1 c 2 2 2")
        hand.move(1, 4f, 4f, 4); hand.up(1, 4f, 4f, 5); hand.stop(); heard()
    }

    @Test fun moreFingersThanAndroidKnows() {
        for (i in 0L until 20L) hand.down(i, 0f, 0f, 0)
        assertEquals((0 until RawTouches.MOST).toList(), got.map { it.substringBefore(' ').toInt() })
    }

    @Test fun onAButtonOrNot() {
        val l = PortTouchLayout.parse("""{"touch":true,"stick":{"x":10,"y":200,"w":100},"controls":[{"x":300,"y":20,"w":60,"h":40,"label":"Go"}]}""")!!
        assertTrue(l.touch); assertTrue(l.covers(330f, 40f)); assertTrue(l.covers(60f, 250f)); assertFalse(l.covers(200f, 100f)); assertFalse(l.covers(361f, 40f))
        assertFalse("only a game that asks", PortTouchLayout.parse("""{"controls":[{"x":300,"y":20,"w":60,"h":40}]}""")!!.touch)
        assertTrue("without a button of its own it may ask too", PortTouchLayout.parse("""{"touch":true}""")!!.touch)
        assertTrue("a page takes the whole screen", l.copy(page = PortTouchLayout.Page("", emptyList(), -1, null, emptyList(), "", -1)).covers(200f, 100f))
    }
}
