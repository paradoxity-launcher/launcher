// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.look

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.paradox.launcher.parts.piece
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** One picture out of a sheet of many: nothing of the ones beside it may come along. Seen on a real device as a thin light line, 2026-12-31. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PieceLook {
    /** Three by three cells of 16 dots, white, and the one in the middle black. */
    private val sheet = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888).apply {
        eraseColor(Color.WHITE)
        android.graphics.Canvas(this).drawRect(16f, 16f, 32f, 32f, Paint().apply { color = Color.BLACK })
    }.asImageBitmap()

    /** The lightest dot of what was drawn. */
    private fun lightest(side: Int, draw: DrawScope.() -> Unit): Int {
        val out = ImageBitmap(side, side)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(out), Size(side.toFloat(), side.toFloat()), draw)
        val b = out.asAndroidBitmap()
        return (0 until side).maxOf { y -> (0 until side).maxOf { x -> Color.red(b.getPixel(x, y)) } }
    }

    @Test fun nothingComesFromTheNeighbours() {
        for (side in listOf(95, 64, 23, 11)) assertEquals("at $side dots", 0, lightest(side) { piece(sheet, IntOffset(16, 16), IntSize(16, 16), IntOffset.Zero, IntSize(side, side), sharp = false) })
        assertEquals(0, lightest(64) { piece(sheet, IntOffset(16, 16), IntSize(16, 16), IntOffset.Zero, IntSize(64, 64), sharp = true) })
    }

    /** Without this the test above could not see anything. */
    @Test fun drawnPlainlyItDoes() = assertTrue(lightest(95) { drawImage(sheet, IntOffset(16, 16), IntSize(16, 16), IntOffset.Zero, IntSize(95, 95), filterQuality = FilterQuality.Low) } > 20)
}
