// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.runner

import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.viewinterop.AndroidView
import com.paradox.launcher.model.DisplayFit
import kotlin.math.roundToInt

/** The game's picture. The view takes the shape the player chose; the buffer follows it, times [scale]. */
@Composable
fun GamePicture(fit: DisplayFit, nativeWidth: Int, nativeHeight: Int, scale: Float, onSurface: (Surface?) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        val view = SurfaceFit.view(constraints.maxWidth, constraints.maxHeight, nativeWidth, nativeHeight, fit)
        AndroidView(
            modifier = with(LocalDensity.current) { Modifier.size(view.width.toDp(), view.height.toDp()) },
            factory = { context ->
                SurfaceView(context).apply {
                    addOnLayoutChangeListener { v, l, t, r, b, ol, ot, or, ob ->
                        if (r - l != or - ol || b - t != ob - ot) {
                            val buf = SurfaceFit.buffer(SurfaceFit.Size(r - l, b - t), scale)
                            val holder = (v as SurfaceView).holder
                            if (buf.width == r - l && buf.height == b - t) holder.setSizeFromLayout() else holder.setFixedSize(buf.width, buf.height)
                        }
                    }
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) = onSurface(holder.surface)
                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                        override fun surfaceDestroyed(holder: SurfaceHolder) = onSurface(null)
                    })
                }
            }
        )
    }
}

/**
 * The overlay's size in dp, for ports that lay out their own touch controls (SDK v5). Insets are the
 * camera hole and any visible system bars (top left bottom right), so a port never puts a control
 * under the hole: the window is drawn edge to edge.
 */
@Composable
fun TouchViewport(onChange: (String) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val dir = LocalLayoutDirection.current
        val safe = WindowInsets.safeDrawing
        fun dp(px: Int) = (px / density.density).roundToInt()
        val viewport = "${maxWidth.value.roundToInt()} ${maxHeight.value.roundToInt()} " +
            "${dp(safe.getTop(density))} ${dp(safe.getLeft(density, dir))} ${dp(safe.getBottom(density))} ${dp(safe.getRight(density, dir))}"
        LaunchedEffect(viewport) { onChange(viewport) }
    }
}
