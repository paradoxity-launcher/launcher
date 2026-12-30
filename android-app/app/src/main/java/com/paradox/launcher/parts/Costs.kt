// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.parts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import com.paradox.launcher.settings.Impact
import com.paradox.launcher.settings.Level
import com.paradox.launcher.skin.LocalSkin

/**
 * What a setting costs: a few marks and a word, never an exact promise, so it says that it is an estimate.
 * Where there is little room only the marks stay. A name and its marks always stay together.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Costs(impact: Impact, modifier: Modifier = Modifier, short: Boolean = false) {
    val shown = listOf("GPU" to impact.gpu, "CPU" to impact.cpu, "Battery" to impact.battery, "Memory" to impact.ram).filter { it.second != Level.NONE }
    if (shown.isEmpty()) return
    val colours = LocalSkin.current.skin.colours
    FlowRow(modifier, Arrangement.spacedBy(14.dp), Arrangement.spacedBy(2.dp), maxItemsInEachRow = if (short) Int.MAX_VALUE else 1) {
        for ((name, level) in shown) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Words(name, lines = 1)
            Box(Modifier.size(62.dp, 10.dp).drawBehind {
                repeat(3) { drawRect(colours.ink, Offset(it * 22 * density, 0f), Size(18 * density, size.height), alpha = if (it < level.bars) 1f else 0.25f) }
            })
            if (!short) Words(level.label, lines = 1)
        }
        if (!short) Words("Estimate", ink = colours.dim, lines = 1)
    }
}
