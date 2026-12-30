// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.input

import android.view.KeyEvent
import android.view.MotionEvent
import com.paradox.launcher.keyboard.KeyboardController

/** The left stick or a D-pad that reports itself as one: the direction key it stands for, or 0. */
fun stickKey(event: MotionEvent): Int {
    val x = event.getAxisValue(MotionEvent.AXIS_X)
    val y = event.getAxisValue(MotionEvent.AXIS_Y)
    val hx = event.getAxisValue(MotionEvent.AXIS_HAT_X)
    val hy = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
    return when {
        x < -0.55f || hx < -0.5f -> KeyEvent.KEYCODE_DPAD_LEFT
        x > 0.55f || hx > 0.5f -> KeyEvent.KEYCODE_DPAD_RIGHT
        y < -0.55f || hy < -0.5f -> KeyEvent.KEYCODE_DPAD_UP
        y > 0.55f || hy > 0.5f -> KeyEvent.KEYCODE_DPAD_DOWN
        else -> 0
    }
}

/** What buttons don't tell: the right stick for the floating keyboard, and triggers that only report how far they are pulled. */
class KeyboardSticks(private val keyboard: () -> KeyboardController, private val layers: Layers) {
    private var left = false
    private var right = false

    fun feed(event: MotionEvent) {
        val k = keyboard()
        val open = k.state.value != null
        k.stick = if (open) event.getAxisValue(MotionEvent.AXIS_Z) to event.getAxisValue(MotionEvent.AXIS_RZ) else 0f to 0f
        fun pull(was: Boolean, code: Int, a: Int, b: Int): Boolean {
            val now = maxOf(event.getAxisValue(a), event.getAxisValue(b)) > if (was) 0.3f else 0.6f
            if (now && !was && layers.any) layers.down(code)
            if (!now && was) layers.up(code)
            return now
        }
        left = pull(left, KeyEvent.KEYCODE_BUTTON_L2, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE)
        right = pull(right, KeyEvent.KEYCODE_BUTTON_R2, MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS)
    }
}
