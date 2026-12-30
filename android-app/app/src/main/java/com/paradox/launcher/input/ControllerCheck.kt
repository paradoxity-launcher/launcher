// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.input

import android.view.KeyEvent
import com.paradox.launcher.model.ButtonGlyphStyle

/** The one-screen controller check: [pick] indexes [ButtonGlyphStyle.entries]; [osSwapped] is set once A was pressed. */
data class ControllerCheckState(
    val descriptor: String,
    val name: String,
    val pick: Int,
    val osSwapped: Boolean? = null,
    val hint: String? = null
) {
    val style: ButtonGlyphStyle get() = ButtonGlyphStyle.entries[pick.coerceIn(0, ButtonGlyphStyle.entries.lastIndex)]
    val done: Boolean get() = osSwapped != null
}

/**
 * Android key codes are positional (BUTTON_A = bottom), but some systems swap A/B by label
 * (Retroid's A/B swap setting, 8BitDo modes). Once the user says which picture matches their pad,
 * one press of the button labelled A (✕) shows which kind of system this is, so Paradox never
 * swaps the buttons a second time.
 */
object ControllerCheck {
    /** The key code the button labelled A (✕) sends on a positional system. */
    fun expectedKey(style: ButtonGlyphStyle): Int =
        if (style == ButtonGlyphStyle.NINTENDO) KeyEvent.KEYCODE_BUTTON_B else KeyEvent.KEYCODE_BUTTON_A

    /** true: the system already swaps by label; false: positional; null: not an A/B press. */
    fun osSwapped(style: ButtonGlyphStyle, keyCode: Int): Boolean? = when (keyCode) {
        expectedKey(style) -> false
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B -> true
        else -> null
    }

    /** Undoes a system label swap so the code is positional again (A/B and X/Y). */
    fun positional(keyCode: Int, osSwapped: Boolean): Int =
        if (osSwapped) ButtonGlyphStyle.swapFace(keyCode) else keyCode
}
