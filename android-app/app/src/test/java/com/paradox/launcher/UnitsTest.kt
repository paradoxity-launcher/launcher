// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.shell.Units
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The stage every screen stands on (the kit's docs/SKINS.md, "Numbers are units"). */
class UnitsTest {
    @Test fun theTableInThePlan() {
        assertEquals(Triple(1280, 720, 48), Units.fit(1280f, 720f, true).let { Triple(it.wide, it.high, it.tap) })
        assertEquals(Triple(1568, 706, 83), Units.fit(915f, 412f, true).let { Triple(it.wide, it.high, it.tap) })
        assertEquals(Triple(1371, 617, 83), Units.fit(800f, 360f, true).let { Triple(it.wide, it.high, it.tap) })
        assertEquals(Triple(1097, 617, 83), Units.fit(640f, 360f, true).let { Triple(it.wide, it.high, it.tap) })
        assertEquals(Triple(960, 720, 96), Units.fit(480f, 360f, true).let { Triple(it.wide, it.high, it.tap) })
        assertEquals(0, Units.fit(1280f, 720f, false).tap)
    }

    @Test fun everyScreenIsReadableAndInsideItsLimits() {
        var w = 480f
        while (w <= 2200f) {
            var h = 320f
            while (h <= 1100f) {
                for (letters in listOf(0.85f, 1f, 1.3f, 2f)) {
                    val u = Units.fit(w, h, true, letters)
                    val say = "$w x $h, letters $letters: $u"
                    assertTrue(say, u.wide in 960..1720 && u.high in 600..720)
                    // Nothing sticks out of the screen, also after rounding.
                    assertTrue(say, u.wide * u.scale <= w + 0.51f && u.high * u.scale <= h + 0.51f)
                    assertTrue(say, u.tap * u.scale >= 48f)
                    // 14 sp, unless the screen is close to a square and small. Then a page needs its width first.
                    val shape = w / h
                    if (shape in 1.6f..2.33f && h >= 350) assertTrue(say, Units.TEXT * u.scale >= Units.LEAST - 0.02f)
                }
                h += 30
            }
            w += 40
        }
    }

    @Test fun biggerLettersInAndroidGetTheRoomThereIs() {
        val plain = Units.fit(915f, 412f, true)
        val big = Units.fit(915f, 412f, true, 1.3f)
        assertTrue(big.high < plain.high && big.scale > plain.scale)
        assertEquals(600, Units.fit(915f, 412f, true, 2f).high)
        // Smaller ones than ours nobody can read on a handheld.
        assertEquals(plain, Units.fit(915f, 412f, true, 0.8f))
    }
}
