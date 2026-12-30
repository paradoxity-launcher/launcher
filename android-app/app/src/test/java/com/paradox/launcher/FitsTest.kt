// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.play.Fits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FitsTest {
    @Test fun aDeviceCountsAsWhatItWasSoldWith() {
        for (has in listOf(11.0, 11.4, 12.0, 15.2)) assertTrue("$has", Fits.memory(12, has))
        for (has in listOf(3.6, 7.5, 9.4)) assertFalse("$has", Fits.memory(12, has))
        assertTrue("the game says nothing", Fits.memory(0, 2.0))
        assertTrue("the device says nothing", Fits.memory(12, 0.0))
        assertEquals(listOf(4, 6, 8, 12, 16), listOf(3.6, 5.5, 7.4, 11.3, 15.1).map(Fits::named))
    }

    @Test fun whatIsUnpackedAlreadyNeedsNoRoom() {
        assertEquals(0, Fits.roomMissing(0, 5) { error("not counted") })
        assertEquals(0, Fits.roomMissing(100, 100) { error("not counted") })
        assertEquals(60, Fits.roomMissing(100, 40) { 0 })
        assertEquals(10, Fits.roomMissing(100, 40) { 50 })
        assertEquals(0, Fits.roomMissing(100, 40) { 90 })
    }
}
