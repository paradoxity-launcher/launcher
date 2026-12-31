// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.look

import android.app.Application
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.paradox.launcher.debug.ScreenCheck
import com.paradox.launcher.home.Row
import com.paradox.launcher.parts.BigButton
import com.paradox.launcher.shell.Stage
import com.paradox.launcher.skin.LocalSkin
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What comes to stand beside the words of a button never moves them. With the launcher's own look, the sample, and the looks of real games where they lie beside the project.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class ButtonLook {
    @get:Rule val temp = TemporaryFolder()

    private class Said(val words: String, val note: String, val brief: String = "")
    private val said = listOf(
        Said("Continue", "1,204 h 59 m"), Said("Play together", "1 playing", "1"), Said("Play together", "12 playing", "12"), Said("Achievements", "118 / 120"),
        Said("Download", "1.94 GB"), Said("Save another copy", "Saved"), Said("Update the launcher first", "2 waiting", "2")
    )

    @Test fun aNoteNeverMovesTheWords() {
        val wrong = ArrayList<String>(); var whole = 0; var brief = 0
        for (look in Studio.looks(File(temp.root, "letters"))) for (screen in Screen.all + Screen.BIG_LETTERS) for (b in said) {
            // Alone, and below with the note.
            val shown = Studio.show(screen) { Stage(touch = screen.touch) { CompositionLocalProvider(LocalSkin provides look) {
                Column(Modifier.padding(60.dp).width(Row.MENU.dp), Arrangement.spacedBy(12.dp)) { BigButton(b.words, true, {}); BigButton(b.words, true, {}, note = b.note, brief = b.brief) }
            } } }
            shown.picture()
            val name = "${look.skin.id} ${screen.name} \"${b.words}\" + \"${b.note}\""; val unit = screen.density * screen.units.scale
            val texts = ScreenCheck(shown.view, unit, screen.units.tap).texts; val (alone, beside) = texts.filter { it.words == b.words }.also { assertEquals(name, 2, it.size) }
            if (alone.layout!!.lineCount != beside.layout!!.lineCount) wrong += "$name: the words have ${beside.layout.lineCount} lines instead of ${alone.layout.lineCount}"
            val note = texts.filter { it.words == b.note || it.words == b.brief }; if (note.size > 1) wrong += "$name: both notes at once"
            note.firstOrNull()?.let { n ->
                if (n.words == b.note) whole++ else brief++
                if (beside.layout.lineCount != 1) wrong += "$name: a note beside two lines"
                if (n.whole.left - beside.whole.right < 8 * unit) wrong += "$name: the note stands ${(n.whole.left - beside.whole.right) / unit} units beside the words"
                if (abs(n.box.center.y - beside.box.center.y) > 6 * unit) wrong += "$name: not on one line"
            }
        }
        assertEquals("", wrong.joinToString("\n")); assertTrue("all of it $whole times, short $brief times", whole > 20 && brief > 0)
    }
}
