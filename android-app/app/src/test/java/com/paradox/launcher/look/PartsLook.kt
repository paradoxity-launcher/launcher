// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.look

import android.app.Application
import com.paradox.launcher.places.PartsPage
import com.paradox.launcher.places.PartsSheet
import com.paradox.launcher.shell.Stage
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Every part, plain, chosen and pressed, on three shapes of screen, with short words and with the widest ones. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class PartsLook {
    private fun look(screen: Screen, long: Boolean) {
        val wrong = PartsSheet.entries.flatMap { sheet ->
            val shown = Studio.show(screen) { Stage(touch = screen.touch) { PartsPage(sheet, long) } }
            val name = "parts_${screen.name}_${if (long) "long_" else ""}${sheet.name.lowercase()}"
            val picture = shown.save(name)
            shown.check(picture).map { "$name: $it" }
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    @Test fun onATelevision() = look(Screen.TV, false)
    @Test fun onAPhone() = look(Screen.PHONE, false)
    @Test fun onASquareScreen() = look(Screen.SQUARE, false)
    @Test fun withTheWidestWords() = look(Screen.TV, true)
    @Test fun withTheBiggestLettersOfAndroid() = look(Screen.BIG_LETTERS, true)
    @Test fun withTheWidestWordsOnASquareScreen() = look(Screen.SQUARE, true)
}
