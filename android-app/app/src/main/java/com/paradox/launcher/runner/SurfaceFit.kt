// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.runner

import com.paradox.launcher.model.DisplayFit
import kotlin.math.roundToInt

/** Where the game's surface sits on screen, and the buffer size the port renders at. */
object SurfaceFit {
    data class Size(val width: Int, val height: Int)

    /**
     * FIT keeps the game's shape (letterbox or pillarbox), STRETCH fills the screen, INTEGER uses
     * the largest whole multiple of the native size (falls back to FIT when even 1x is too big).
     */
    fun view(screenW: Int, screenH: Int, nativeW: Int, nativeH: Int, fit: DisplayFit): Size {
        if (screenW <= 0 || screenH <= 0 || nativeW <= 0 || nativeH <= 0 || fit == DisplayFit.STRETCH) {
            return Size(screenW, screenH)
        }
        if (fit == DisplayFit.INTEGER) {
            val k = minOf(screenW / nativeW, screenH / nativeH)
            if (k >= 1) return Size(nativeW * k, nativeH * k)
        }
        return if (screenW.toLong() * nativeH > screenH.toLong() * nativeW) {
            Size((screenH.toLong() * nativeW / nativeH).toInt(), screenH)
        } else {
            Size(screenW, (screenW.toLong() * nativeH / nativeW).toInt())
        }
    }

    /** Resolution draws smaller or larger than the view; the display's own scaler fits it. */
    fun buffer(view: Size, scale: Float): Size =
        if (scale in 0.1f..0.99f || scale in 1.01f..4f) {
            Size((view.width * scale).roundToInt().coerceAtLeast(1), (view.height * scale).roundToInt().coerceAtLeast(1))
        } else view
}
