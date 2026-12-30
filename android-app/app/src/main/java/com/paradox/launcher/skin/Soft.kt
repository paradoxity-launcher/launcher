// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.skin

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import kotlin.math.max

/** Makes a small, soft copy of a picture. Drawn as big as the screen it looks out of focus, and it takes almost no memory. */
object Soft {
    /** [wide]: how many dots it gets. The fewer, the softer. [r]: how far a dot reaches, three times. */
    fun of(art: Bitmap, wide: Int, r: Int): Bitmap {
        val small = Bitmap.createBitmap(wide, max(8, wide * art.height / art.width), Bitmap.Config.ARGB_8888)
        Canvas(small).drawBitmap(art, null, Rect(0, 0, small.width, small.height), Paint(Paint.DITHER_FLAG).apply { isFilterBitmap = true })
        val dots = IntArray(small.width * small.height)
        small.getPixels(dots, 0, small.width, 0, 0, small.width, small.height)
        repeat(3) { blur(dots, small.width, small.height, r) }
        small.setPixels(dots, 0, small.width, 0, 0, small.width, small.height)
        return small
    }

    /** Each dot becomes the middle of those around it, first along the lines, then down the columns. */
    fun blur(dots: IntArray, wide: Int, high: Int, r: Int) {
        val line = IntArray(max(wide, high))
        fun run(n: Int, at: (Int) -> Int) {
            for (i in 0 until n) line[i] = dots[at(i)]
            for (i in 0 until n) {
                var a = 0; var b = 0; var c = 0
                for (j in i - r..i + r) { val p = line[j.coerceIn(0, n - 1)]; a += p shr 16 and 255; b += p shr 8 and 255; c += p and 255 }
                val m = 2 * r + 1
                dots[at(i)] = (255 shl 24) or (a / m shl 16) or (b / m shl 8) or (c / m)
            }
        }
        for (y in 0 until high) run(wide) { y * wide + it }
        for (x in 0 until wide) run(high) { it * wide + x }
    }
}
