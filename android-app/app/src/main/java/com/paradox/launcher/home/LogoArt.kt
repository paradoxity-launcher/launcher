// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.home

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.paradox.launcher.parts.ParadoxMark
import com.paradox.launcher.parts.Wordmark
import com.paradox.launcher.parts.paradoxMark
import com.paradox.launcher.ui.theme.ParadoxTokens.House
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A logo as it is drawn: one picture with its shadow already in it, so nothing is worked out while it flies.
 * [wide], [high]: the logo itself in it, in dots. [edge]: the room for the shadow on every side.
 */
class LogoArt(val picture: ImageBitmap, val wide: Int, val high: Int, val edge: Int, /** Only where the logo is, for the light that runs over it. */ val light: Bitmap?)

/** Makes logos: from a game's file, from a name, or our own. */
internal object LogoMaker {
    private const val EDGE = 40f
    private const val BLUR = 18f
    private const val DOWN = 3f
    private const val DARK = 0.72f

    /** Our own: the mark and the name beside it. */
    const val OWN_SHAPE = 3.4f
    /** Until the first lines of a file are read. */
    const val USUAL_SHAPE = 3f

    /** [unit]: dots per unit, as big as this one is drawn. [paint] fills a clear picture of this size. */
    fun make(wide: Int, high: Int, unit: Float, light: Boolean, paint: (Canvas) -> Unit): LogoArt {
        val bare = Bitmap.createBitmap(max(1, wide), max(1, high), Bitmap.Config.ARGB_8888)
        paint(Canvas(bare))
        val edge = ceil(EDGE * unit).toInt()
        val whole = Bitmap.createBitmap(bare.width + 2 * edge, bare.height + 2 * edge, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(whole)
        val at = IntArray(2)
        val shadow = bare.extractAlpha(Paint(Paint.ANTI_ALIAS_FLAG).apply { maskFilter = BlurMaskFilter(max(0.5f, BLUR * unit), BlurMaskFilter.Blur.NORMAL) }, at)
        canvas.drawBitmap(shadow, (edge + at[0]).toFloat(), edge + at[1] + DOWN * unit, Paint().apply { color = android.graphics.Color.argb((DARK * 255).roundToInt(), 0, 0, 0) })
        canvas.drawBitmap(bare, edge.toFloat(), edge.toFloat(), null)
        val only = if (light) bare.extractAlpha() else null
        shadow.recycle(); bare.recycle()
        // On its way the big one is drawn small: then it needs its smaller copies, or its edges flicker.
        whole.setHasMipMap(light); whole.prepareToDraw()
        return LogoArt(whole.asImageBitmap(), max(1, wide), max(1, high), edge, only)
    }

    /** Without the empty edge many files have: a logo is as big as what one sees of it. */
    fun trimmed(b: Bitmap): Bitmap {
        val row = IntArray(b.width)
        var (left, top, right, bottom) = listOf(b.width, b.height, -1, -1)
        for (y in 0 until b.height) {
            b.getPixels(row, 0, b.width, 0, y, b.width, 1)
            val first = row.indexOfFirst { it ushr 24 > 12 }
            if (first < 0) continue
            left = min(left, first); right = max(right, row.indexOfLast { it ushr 24 > 12 }); top = min(top, y); bottom = y
        }
        if (right < 0 || left == 0 && top == 0 && right == b.width - 1 && bottom == b.height - 1) return b
        return Bitmap.createBitmap(b, left, top, right - left + 1, bottom - top + 1)
    }

    fun file(canvas: Canvas, logo: Bitmap, wide: Int, high: Int, dots: Boolean) =
        canvas.drawBitmap(logo, Rect(0, 0, logo.width, logo.height), RectF(0f, 0f, wide.toFloat(), high.toFloat()), Paint(Paint.ANTI_ALIAS_FLAG).apply { isFilterBitmap = !dots })

    fun own(canvas: Canvas, wide: Int, high: Int) = draw(canvas, wide, high) {
        val m = size.height * 0.92f
        paradoxMark(Offset(0f, size.height * 0.04f), m, ParadoxMark.light)
        // The name fills what is left, in the middle of the height.
        val w = size.width * 0.69f
        val h = w / Wordmark.shape
        with(Wordmark) { wordmark(Offset(size.width - w, (size.height - h) / 2), h, House.ink) }
    }

    fun name(canvas: Canvas, name: NameLines, wide: Int, high: Int, letters: Typeface) {
        val size = min(wide / name.wide, high * name.letter)
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = letters; textSize = size; textAlign = Paint.Align.CENTER; color = android.graphics.Color.WHITE }
        val middle = (pen.fontMetrics.ascent + pen.fontMetrics.descent) / 2
        name.lines.forEachIndexed { i, line -> canvas.drawText(line, wide / 2f, high / 2f + (i - (name.lines.size - 1) / 2f) * size * NameLines.LINE - middle, pen) }
    }

    /** How a name is broken into lines with these letters. */
    fun lines(words: String, letters: Typeface): NameLines {
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = letters; textSize = 100f }
        return NameLines.of(words) { pen.measureText(it) / 100 }
    }

    /** Draws with the launcher's own strokes into a picture. */
    fun draw(canvas: Canvas, wide: Int, high: Int, paint: DrawScope.() -> Unit) =
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, androidx.compose.ui.graphics.Canvas(canvas), Size(wide.toFloat(), high.toFloat()), paint)
}

internal fun Color.argb(alpha: Float): Int = android.graphics.Color.argb((alpha * 255).roundToInt(), (red * 255).roundToInt(), (green * 255).roundToInt(), (blue * 255).roundToInt())
