// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.ui.buttons

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.content.res.ResourcesCompat
import com.paradox.launcher.R
import com.paradox.launcher.model.ButtonGlyphStyle
import com.paradox.launcher.model.NintendoColors
import com.paradox.launcher.ui.theme.ParadoxTokens
import kotlin.math.roundToInt

/** A button by its place on the pad, never by its letter. */
enum class PadButton { BOTTOM, RIGHT, LEFT, TOP, L1, R1, L2, R2, SELECT, START, L3, R3;
    val isFace: Boolean get() = ordinal <= TOP.ordinal
}

/**
 * What is printed on [button] of a pad of this [style]. PlayStation's four shapes are named by their word.
 * [shapes]: this pad has a triangle and a small square where Nintendo has + and -.
 */
fun padLabel(style: ButtonGlyphStyle, button: PadButton, shapes: Boolean = false): String = if (shapes && style == ButtonGlyphStyle.NINTENDO && button == PadButton.START) "Start"
else if (shapes && style == ButtonGlyphStyle.NINTENDO && button == PadButton.SELECT) "Select"
else when (style) {
    ButtonGlyphStyle.XBOX -> listOf("A", "B", "X", "Y", "LB", "RB", "LT", "RT", "View", "Menu", "LS", "RS")
    ButtonGlyphStyle.PLAYSTATION -> listOf("cross", "circle", "square", "triangle", "L1", "R1", "L2", "R2", "Create", "Options", "L3", "R3")
    ButtonGlyphStyle.NINTENDO -> listOf("B", "A", "Y", "X", "L", "R", "ZL", "ZR", "-", "+", "LS", "RS")
}[button.ordinal]

/** Drawn on a grid of 48 units, but only the part with something in it is used: a small button must stay readable. */
private const val ROUND = 41f
private const val FLAT = 36f

/** Long labels make a button wider. */
private fun widthUnits(button: PadButton, style: ButtonGlyphStyle, shapes: Boolean): Float = when {
    button.isFace -> ROUND
    drawsShape(button, style, shapes) -> 48f
    else -> maxOf(48f, 22f + padLabel(style, button).length * 10.5f)
}

private fun drawsShape(button: PadButton, style: ButtonGlyphStyle, shapes: Boolean) =
    shapes && style == ButtonGlyphStyle.NINTENDO && (button == PadButton.START || button == PadButton.SELECT)

/** How much wider than high a button is. */
private fun padWidth(button: PadButton, style: ButtonGlyphStyle, shapes: Boolean): Float =
    widthUnits(button, style, shapes) / if (button.isFace) ROUND else FLAT

private fun DrawScope.padButton(button: PadButton, style: ButtonGlyphStyle, shapes: Boolean, nintendo: NintendoColors, pen: Paint) {
    val label = padLabel(style, button)
    val u = size.height / if (button.isFace) ROUND else FLAT
    translate(left = if (button.isFace) -3.5f * u else 0f, top = if (button.isFace) -4 * u else -6 * u) {
        when {
            button.isFace -> face(button, style, label, nintendo, pen, u)
            else -> shoulder(button, label, drawsShape(button, style, shapes), pen, u)
        }
    }
}

private fun buttonPen(context: Context) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    typeface = ResourcesCompat.getFont(context, R.font.archivo_semibold) ?: Typeface.DEFAULT_BOLD
    textAlign = Paint.Align.CENTER
}

/** The directions of a D-pad: one or more of them lit, the rest quiet. */
data class PadDirections(val up: Boolean, val down: Boolean, val left: Boolean, val right: Boolean)

/** The same pictures for a game, which draws them itself (SDK v6). Works on any thread. */
class PadButtonPainter(private val context: Context, private val nintendo: NintendoColors) {
    fun button(button: PadButton, style: ButtonGlyphStyle, height: Int, shapes: Boolean): Bitmap =
        picture((height * padWidth(button, style, shapes)).roundToInt(), height) { padButton(button, style, shapes, nintendo, buttonPen(context)) }

    fun directions(lit: PadDirections, height: Int): Bitmap = picture(height, height) {
        val w = size.width
        val t = (w * 0.32f).roundToInt().toFloat()
        val mid = ((w - t) / 2).roundToInt().toFloat()
        drawRect(ParadoxTokens.CapRim, Offset(mid, 0f), Size(t, w))
        drawRect(ParadoxTokens.CapRim, Offset(0f, mid), Size(w, t))
        fun arm(on: Boolean, x: Float, y: Float) { if (on) drawRect(ParadoxTokens.CapInk, Offset(x, y), Size(t, t)) }
        arm(lit.up, mid, 0f); arm(lit.down, mid, w - t); arm(lit.left, 0f, mid); arm(lit.right, w - t, mid)
    }

    private fun picture(width: Int, height: Int, draw: DrawScope.() -> Unit): Bitmap {
        val image = ImageBitmap(width, height)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(image), Size(width.toFloat(), height.toFloat()), draw)
        return image.asAndroidBitmap()
    }
}

private fun DrawScope.word(text: String, x: Float, base: Float, height: Float, color: Color, pen: Paint, u: Float) {
    pen.color = color.toArgb()
    pen.textSize = height * u
    drawContext.canvas.nativeCanvas.drawText(text, x * u, base * u, pen)
}

private fun DrawScope.face(button: PadButton, style: ButtonGlyphStyle, label: String, nintendo: NintendoColors, pen: Paint, u: Float) {
    val mid = Offset(24 * u, 23 * u)
    drawCircle(ParadoxTokens.CapBase, 18 * u, Offset(24 * u, 27 * u))
    val filled = when (nintendo) {
        NintendoColors.BIT16 -> ParadoxTokens.Nintendo16bit
        NintendoColors.SNES_US -> ParadoxTokens.NintendoSnesUs
        NintendoColors.SWITCH -> ParadoxTokens.NintendoSwitch
    }.let { when (label) { "A" -> it.a; "B" -> it.b; "X" -> it.x; else -> it.y } }
    if (style == ButtonGlyphStyle.NINTENDO) drawCircle(filled.fill, 18 * u, mid)
    else { drawCircle(ParadoxTokens.CapRim, 18 * u, mid); drawCircle(ParadoxTokens.CapFace, 16 * u, mid) }
    drawArc(if (style == ButtonGlyphStyle.NINTENDO) ParadoxTokens.GlyphCapHighlight else ParadoxTokens.CapLight, 205f, 130f, false,
        Offset(8.5f * u, 7.5f * u), Size(31 * u, 31 * u), style = Stroke(2.2f * u, cap = StrokeCap.Round))
    when (style) {
        ButtonGlyphStyle.NINTENDO -> word(label, 24f, 31f, 23f, filled.ink, pen, u)
        ButtonGlyphStyle.XBOX -> word(label, 24f, 31f, 23f, when (label) {
            "A" -> ParadoxTokens.XboxA; "B" -> ParadoxTokens.XboxB; "X" -> ParadoxTokens.XboxX; else -> ParadoxTokens.XboxY }, pen, u)
        ButtonGlyphStyle.PLAYSTATION -> {
            val line = Stroke(3.4f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
            fun at(x: Float, y: Float) = Offset(x * u, y * u)
            when (button) {
                PadButton.BOTTOM -> {
                    drawLine(ParadoxTokens.PsCross, at(17f, 16f), at(31f, 30f), line.width, StrokeCap.Round)
                    drawLine(ParadoxTokens.PsCross, at(31f, 16f), at(17f, 30f), line.width, StrokeCap.Round)
                }
                PadButton.RIGHT -> drawCircle(ParadoxTokens.PsCircle, 8.5f * u, mid, style = line)
                PadButton.LEFT -> drawRect(ParadoxTokens.PsSquare, at(16.5f, 15.5f), Size(15 * u, 15 * u), style = line)
                else -> drawPath(Path().apply { at(24f, 14f).let { moveTo(it.x, it.y) }; at(33f, 29f).let { lineTo(it.x, it.y) }; at(15f, 29f).let { lineTo(it.x, it.y) }; close() },
                    ParadoxTokens.PsTriangle, style = line)
            }
        }
    }
}

private fun DrawScope.shoulder(button: PadButton, label: String, shape: Boolean, pen: Paint, u: Float) {
    val w = size.width / u
    val round = if (button == PadButton.L3 || button == PadButton.R3 || button == PadButton.SELECT || button == PadButton.START) 14f else 10f
    fun bar(color: Color, x: Float, y: Float, h: Float, r: Float) =
        drawRoundRect(color, Offset(x * u, y * u), Size((w - 2 * x) * u, h * u), CornerRadius(r * u))
    bar(ParadoxTokens.CapBase, 3f, 11f, 29f, round)
    bar(ParadoxTokens.CapRim, 3f, 8f, 28f, round)
    bar(ParadoxTokens.CapFace, 5f, 9.5f, 24f, round - 2)
    if (shape) { menuShape(button == PadButton.START, Offset(w / 2 * u, 21.5f * u), u, ParadoxTokens.CapInk); return }
    val sign = label == "+" || label == "-"
    word(label, w / 2, if (sign) 30f else 27.5f, if (sign) 26f else 16f, ParadoxTokens.CapInk, pen, u)
}

/** Start's triangle, pointing right, or Select's small square, around [mid]. [u]: a 48th of the button's box. */
fun DrawScope.menuShape(start: Boolean, mid: Offset, u: Float, color: Color) {
    if (!start) { drawRoundRect(color, Offset(mid.x - 6 * u, mid.y - 6 * u), Size(12 * u, 12 * u), CornerRadius(1.5f * u)); return }
    drawPath(Path().apply {
        moveTo(mid.x - 5.5f * u, mid.y - 8 * u); lineTo(mid.x + 8 * u, mid.y); lineTo(mid.x - 5.5f * u, mid.y + 8 * u); close()
    }, color)
}
