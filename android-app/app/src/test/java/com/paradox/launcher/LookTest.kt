// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.account.PictureColor
import com.paradox.launcher.runner.LaunchConfig
import com.paradox.launcher.settings.ChoiceRow
import com.paradox.launcher.settings.Option
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LookTest {
    private fun row(vararg labels: String) = ChoiceRow("id", "Name", "", labels.map { Option(it, it) }, 0, pick = {})

    @Test fun `off and on is a switch, more choices open a list`() {
        assertTrue(row("Off", "On").isSwitch)
        assertFalse(row("Off", "On").opensList)
        assertFalse(row("New", "Original").isSwitch)
        assertFalse(row("New", "Original").opensList)
        assertTrue(row("Low", "Medium", "High").opensList)
    }

    @Test fun `a player without a chosen colour always has the same one`() {
        assertEquals(PictureColor.PINK, PictureColor.of("pink", "mika"))
        assertEquals(PictureColor.of("", "Mika"), PictureColor.of("HOUR", "mika"))
        assertTrue("not everybody the same", listOf("mika", "rook", "juno", "sol", "luna", "alex", "tarek", "zed").map { PictureColor.of("", it) }.toSet().size >= 4)
    }

    @Test fun `sounds and motion reach the running game, old configs still load`() {
        val c = LaunchConfig.fromJson(LaunchConfig(sounds = false, reduceMotion = true).toJson())
        assertFalse(c.sounds)
        assertTrue(c.reduceMotion)
        val old = LaunchConfig.fromJson("""{"fps_cap": 30}""")
        assertTrue(old.sounds)
        assertEquals(30, old.fpsCap)
    }
}
