// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.shell

import android.content.pm.PackageManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.paradox.launcher.ui.theme.ParadoxTokens.House

val LocalUnits = staticCompositionLocalOf { Units(1280, 720, 0, 1f) }

/** Nothing moves by itself (Settings, Animations). */
val LocalCalm = staticCompositionLocalOf { false }

/** What stands behind the pages of the launcher itself: nearly black, or black for screens whose dark dots are off. */
val LocalRoom = staticCompositionLocalOf { House.room }

/**
 * Everything of the new launcher stands on this stage. In it **one dp is one unit, and one sp too**: `80.dp` is 80 of
 * the 720 units a screen is high. So the numbers in the plan are the numbers in the code.
 *
 * A screen between 4:3 and 21:9 is filled. Beside any other shape stay black bars, or whatever is there when it lies over a game ([bars]).
 */
@Composable
fun Stage(modifier: Modifier = Modifier, touch: Boolean = canBeTouched(), bars: Boolean = true, content: @Composable BoxScope.(Units) -> Unit) {
    val real = LocalDensity.current
    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val (w, h) = constraints.maxWidth to constraints.maxHeight
        val units = remember(w, h, real, touch) { Units.fit(w / real.density, h / real.density, touch, real.fontScale) }
        val dot = real.density * units.scale
        // Rounding may lose a dot or two at an edge. Those belong to the stage as well.
        val fills = w - units.wide * dot < 3 * dot && h - units.high * dot < 3 * dot
        if (!fills && bars) Box(Modifier.fillMaxSize().background(Color.Black))
        CompositionLocalProvider(LocalDensity provides Density(dot, 1f), LocalUnits provides units) {
            Box(if (fills) Modifier.fillMaxSize() else Modifier.size(units.wide.dp, units.high.dp).clipToBounds()) { content(units) }
        }
    }
}

@Composable
private fun canBeTouched(): Boolean {
    val context = LocalContext.current
    return remember(context) { context.packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN) }
}
