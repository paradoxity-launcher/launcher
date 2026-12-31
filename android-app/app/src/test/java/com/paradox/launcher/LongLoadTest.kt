// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import android.content.Context
import com.paradox.launcher.runner.LongLoad
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** The bar of what takes long: it follows the last time, gets slower near the end and never arrives by itself. */
@RunWith(RobolectricTestRunner::class)
class LongLoadTest {
    private val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("starts_test", Context.MODE_PRIVATE).also { it.edit().clear().commit() }

    @Test fun theBarNeverStandsStillAndNeverArrives() {
        var last = -1f
        for (s in 0..600 step 5) {
            val now = LongLoad.guess(s * 1000L, 100_000)
            assertTrue("$s s: $last, then $now", now > last || now > 0.985f); assertTrue(now < 1f); last = now
        }
        assertEquals(0.5f, LongLoad.guess(50_000, 100_000), 0.001f)
        assertEquals(0f, LongLoad.guess(-5, 100_000), 0f)
    }

    @Test fun everythingHasItsOwnTime() {
        val times = LongLoad.Times(prefs, "g", first = 200)
        val start = LongLoad("", -1, 1_000)
        assertEquals("the first start: what the pack says", 0.25f, times.part(start, 51_000), 0.001f)
        times.done(start, 101_000)
        assertEquals("then what it really took", 0.5f, times.part(start, 51_000), 0.001f)
        val world = LongLoad("Opening your world", -1, 1_000)
        times.done(world, 41_000)
        assertEquals(0.5f, times.part(world, 21_000), 0.001f); assertEquals("the start keeps its own", 0.5f, times.part(start, 51_000), 0.001f)
    }

    @Test fun aGameThatKnowsSaysSo() {
        val times = LongLoad.Times(prefs, "g", first = 0)
        assertEquals(0.37f, times.part(LongLoad("x", 370, 1_000), 900_000), 0.0001f)
        assertEquals("nobody knows when it was pressed", 0f, times.part(LongLoad("", -1, 0), 900_000), 0f)
    }
}
