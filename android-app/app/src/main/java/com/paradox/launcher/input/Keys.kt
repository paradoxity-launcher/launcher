// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.input

import android.view.KeyEvent

/** Which key codes mean what in our own screens (after the Nintendo swap). The launcher and the menu over a game share them. */
object Keys {
    fun isConfirm(c: Int) = c == KeyEvent.KEYCODE_BUTTON_A || c == KeyEvent.KEYCODE_DPAD_CENTER || c == KeyEvent.KEYCODE_ENTER
    fun isBack(c: Int) = c == KeyEvent.KEYCODE_BUTTON_B || c == KeyEvent.KEYCODE_BACK || c == KeyEvent.KEYCODE_ESCAPE
    fun isStart(c: Int) = c == KeyEvent.KEYCODE_BUTTON_START || c == KeyEvent.KEYCODE_MENU
}
