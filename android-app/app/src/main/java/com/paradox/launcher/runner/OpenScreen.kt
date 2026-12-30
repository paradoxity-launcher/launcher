// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.runner

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput

/**
 * The fingers of a game that reads them itself: `"touch": true` in its layout (SDK v8), then `next_touch`.
 * Numbers them from 0, the lowest free one first, so that a game can keep them in a small list. [send] gets the places in dp, and the time as Android gives it.
 */
internal class RawTouches(private val send: (finger: Int, what: Int, x: Float, y: Float, ms: Long) -> Unit) {
    private class At(val finger: Int, var x: Float, var y: Float, var ms: Long)

    /** By the number Compose gives a touch. That one is never used twice. */
    private val down = LinkedHashMap<Long, At>()

    fun down(id: Long, x: Float, y: Float, ms: Long) {
        if (id in down) return
        val free = (0 until MOST).firstOrNull { n -> down.values.none { it.finger == n } } ?: return
        down[id] = At(free, x, y, ms)
        send(free, DOWN, x, y, ms)
    }

    fun move(id: Long, x: Float, y: Float, ms: Long) {
        val at = down[id] ?: return
        if (at.x == x && at.y == y) return
        at.x = x; at.y = y; at.ms = ms
        send(at.finger, MOVED, x, y, ms)
    }

    fun up(id: Long, x: Float, y: Float, ms: Long, cancelled: Boolean = false) {
        val at = down.remove(id) ?: return
        send(at.finger, if (cancelled) CANCELLED else UP, x, y, ms)
    }

    /** The menu, the keyboard or another app comes: nothing the fingers do now is meant for the game. One that stays on the screen begins again only after it lifted. */
    fun stop() {
        val all = down.values.toList()
        down.clear()
        all.forEach { send(it.finger, CANCELLED, it.x, it.y, it.ms) }
    }

    companion object {
        /** `PARADOX_TOUCH_…` in the game's header. */
        const val DOWN = 1
        const val MOVED = 2
        const val UP = 3
        const val CANCELLED = 4
        /** Android knows no more at once. */
        const val MOST = 16
    }
}

/**
 * The part of the screen where none of the game's buttons lies. It has to be **below** them: whoever lands on a button never comes here. A finger that began here stays here until it lifts,
 * also over a button, and also when the game shows other buttons.
 */
@Composable
internal fun OpenScreen(touches: RawTouches) {
    DisposableEffect(touches) { onDispose { touches.stop() } }
    Box(Modifier.fillMaxSize().systemGestureExclusion().pointerInput(touches) {
        awaitPointerEventScope {
            while (true) awaitPointerEvent().changes.forEach { c ->
                val x = c.position.x / density
                val y = c.position.y / density
                when {
                    c.pressed && !c.previousPressed -> touches.down(c.id.value, x, y, c.uptimeMillis)
                    c.pressed -> touches.move(c.id.value, x, y, c.uptimeMillis)
                    // Compose tells of a finger Android took away as one that lifted, and has used that up already.
                    c.previousPressed -> touches.up(c.id.value, x, y, c.uptimeMillis, cancelled = c.isConsumed)
                }
                c.consume()
            }
        }
    })
}
