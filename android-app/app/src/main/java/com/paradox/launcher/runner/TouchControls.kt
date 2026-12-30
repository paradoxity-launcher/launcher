// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.runner

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * What the touch buttons of a game have in common. There is no pad of the launcher's own: every game brings the buttons it was given
 * ([PortTouchLayout]), and a game without any gets none. They feed the player who has the touch screen, with the same bits as a real
 * controller (by the place of the button: south, east, west, north are 0x1000, 0x2000, 0x4000, 0x8000).
 */
internal object TouchBits {
    const val UP = 0x0001
    const val DOWN = 0x0002
    const val LEFT = 0x0004
    const val RIGHT = 0x0008
    const val START = 0x0010
    const val SELECT = 0x0020
    const val L3 = 0x0040
    const val R3 = 0x0080
    const val L1 = 0x0100
    const val R1 = 0x0200
    const val SOUTH = 0x1000
    const val EAST = 0x2000
    const val WEST = 0x4000
    const val NORTH = 0x8000
    /** Not real button bits: the triggers travel as analog values. */
    const val L2 = 0x1_0000
    const val R2 = 0x2_0000
}

/** The host decides on this screen: the buttons are there, but grey, and a finger does nothing. */
internal val LocalTouchOff = androidx.compose.runtime.compositionLocalOf { false }

internal fun Modifier.control(key: Any?, off: Boolean, block: suspend androidx.compose.ui.input.pointer.PointerInputScope.() -> Unit): Modifier =
    if (off) this else pointerInput(key, block = block)

/** Everything in it without its colours, and paler. */
internal fun Modifier.greyed(on: Boolean): Modifier = if (!on) this else drawWithCache {
    val paint = androidx.compose.ui.graphics.Paint().apply {
        colorFilter = androidx.compose.ui.graphics.ColorFilter.colorMatrix(androidx.compose.ui.graphics.ColorMatrix().apply { setToSaturation(0f) })
        alpha = 0.4f
    }
    onDrawWithContent {
        drawContext.canvas.saveLayer(androidx.compose.ui.geometry.Rect(androidx.compose.ui.geometry.Offset.Zero, size), paint)
        drawContent()
        drawContext.canvas.restore()
    }
}

/** Fixed-centre analog stick: the knob follows the finger up to the rim. */
@Composable
internal fun TouchStick(
    onStick: (Float, Float) -> Unit, base: Dp, knob: Dp, modifier: Modifier, skin: TouchSkin?,
    fill: Color = Color(0x66000000), knobFill: Color = Color(0x70FFFFFF), edge: Color = Color(0x80FFFFFF)
) {
    val basePic = skin?.resolve("stick_base", null)
    val knobPic = skin?.resolve("stick_knob", null)
    var kx by remember { mutableFloatStateOf(0f) }
    var ky by remember { mutableFloatStateOf(0f) }
    var active by remember { mutableStateOf(false) }
    Box(
        modifier.size(base)
            .let { m ->
                if (skin != null && basePic != null) skin.draw(m, basePic) { active }
                else m.background(fill, CircleShape).border(1.5.dp, edge, CircleShape)
            }
            .control(Unit, LocalTouchOff.current) {
                val radius = size.width / 2f
                fun update(px: Float, py: Float) {
                    var dx = (px - radius) / radius
                    var dy = (py - radius) / radius
                    val len = hypot(dx, dy)
                    if (len > 1f) { dx /= len; dy /= len }
                    kx = dx; ky = dy
                    onStick(dx, -dy)   // screen y grows downwards; stick y is up
                }
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val id = down.id
                    active = true
                    update(down.position.x, down.position.y)
                    try {
                        while (true) {
                            val e = awaitPointerEvent()
                            val c = e.changes.firstOrNull { it.id == id } ?: break
                            if (!c.pressed) break
                            c.consume()
                            update(c.position.x, c.position.y)
                        }
                    } finally {
                        active = false
                        kx = 0f; ky = 0f
                        onStick(0f, 0f)
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        val travel = (base - knob) / 2
        Box(
            Modifier
                .offset { IntOffset((kx * travel.toPx()).roundToInt(), (ky * travel.toPx()).roundToInt()) }
                .size(knob)
                .let { m ->
                    if (skin != null && knobPic != null) skin.draw(m, knobPic) { active }
                    else m.background(knobFill, CircleShape).border(1.5.dp, edge, CircleShape)
                }
        )
    }
}
