// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.parts

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import com.paradox.launcher.saves.CloudMark

/**
 * The cloud under a game's menu says how it stands with its saves, without reading. A tick: they are in the cloud. An arrow: on their way.
 * Dots: they wait. Crossed out: only on this device. A call: both devices went on, and somebody has to choose. Empty: nothing saved yet.
 *
 * It is one of the signs of a game, made of the same material as those of the controller (`tools/skin/make_clouds.py`), because it stands in
 * the same line. This is the one of the house, for games without: a thin line, and what is good or asks for something is filled.
 */
internal fun DrawScope.plainCloud(mark: CloudMark, ink: Color, paper: Color) = scale(size.height / 48, Offset.Zero) {
    val line = Stroke(2.6f, join = StrokeJoin.Round)
    val full = mark == CloudMark.SAVED || mark == CloudMark.ASKS
    val pen = Stroke(if (mark == CloudMark.WAITS || mark == CloudMark.ASKS) 4.6f else 3.6f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    if (mark == CloudMark.HERE) clipPath(BESIDE, ClipOp.Difference) { drawPath(CLOUD, ink, style = line) }
    else {
        if (full) drawPath(CLOUD, ink)
        drawPath(CLOUD, ink, alpha = if (mark == CloudMark.NOTHING) 0.6f else 1f, style = line)
    }
    SIGNS[mark]?.let { drawPath(it, if (full) paper else ink, style = pen) }
}

/** How wide it is on a grid of 48. */
internal const val PLAIN_CLOUD = 65f

private fun round(x: Float, y: Float, r: Float) = Path().apply { addOval(Rect(Offset(x, y), r)) }
/** The same shape as in make_clouds.py: flat below, one big top and a small one before it. */
private val CLOUD by lazy {
    listOf(round(33.8f, 20.2f, 16.2f), round(19f, 24f, 9f), round(14f, 33f, 11f), round(49.6f, 31.6f, 12.4f), Path().apply { addRect(Rect(14f, 28f, 49.6f, 44f)) })
        .reduce { a, b -> Path.combine(PathOperation.Union, a, b) }
}
private fun path(d: String): Path = PathParser().parsePathString(d).toPath()
/** Room on both sides of the line through it. */
private val BESIDE by lazy { path("M10.4 1L61.4 43.8L55.6 50.6L4.6 7.8Z") }
private val SIGNS by lazy {
    mapOf(
        CloudMark.SAVED to path("M25 28L31.2 34L42.6 21.2"), CloudMark.MOVING to path("M33.6 36V20.8M26.6 27.6L33.6 20.6L40.6 27.6"),
        CloudMark.WAITS to path("M25.2 30V30.1M33.6 30V30.1M42 30V30.1"), CloudMark.ASKS to path("M33.6 16.5V27.5M33.6 35.6V35.7"), CloudMark.HERE to path("M8.5 5L57.5 46")
    )
}
