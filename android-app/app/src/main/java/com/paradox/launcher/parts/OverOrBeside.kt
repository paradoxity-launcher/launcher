// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.parts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.paradox.launcher.shell.LocalUnits

/**
 * Words over buttons, or beside them where the screen is too low for both. It is measured and not guessed: every look has its own letters, and a
 * finger needs taller buttons than a controller. [words] is told how they stand: in the middle over the buttons, from the left beside them.
 */
@Composable
fun OverOrBeside(words: @Composable (TextAlign) -> Unit, buttons: @Composable () -> Unit) {
    val narrow = LocalUnits.current.narrow; val low = LocalUnits.current.short
    // How they stood last. The words are only written a second time when that changes.
    val last = remember { booleanArrayOf(low) }
    SubcomposeLayout(Modifier.fillMaxSize()) { room ->
        val top = (if (narrow) 6 else 24).dp.roundToPx(); val between = (if (narrow) 26 else 30).dp.roundToPx()
        val wide = minOf(760.dp.roundToPx(), room.maxWidth); val key = minOf(560.dp.roundToPx(), room.maxWidth)
        fun text(beside: Boolean) = subcompose(beside) {
            Column(verticalArrangement = Arrangement.spacedBy(if (narrow || low) 12.dp else 16.dp), horizontalAlignment = if (beside) Alignment.Start else Alignment.CenterHorizontally) {
                words(if (beside) TextAlign.Start else TextAlign.Center)
            }
        }.first()
        val keys = subcompose("buttons") { Column { buttons() } }.first()
        val was = text(last[0])
        val beside = low || top + was.maxIntrinsicHeight(wide) + between + keys.maxIntrinsicHeight(key) > room.maxHeight
        val now = if (beside == last[0]) was else text(beside).also { last[0] = beside }
        if (beside) {
            val down = 16.dp.roundToPx(); val half = (room.maxWidth - 48.dp.roundToPx()) / 2; val most = (room.maxHeight - down).coerceAtLeast(0)
            val t = now.measure(Constraints(maxWidth = half, maxHeight = most)); val k = keys.measure(Constraints(half, half, 0, most))
            layout(room.maxWidth, room.maxHeight) { t.place(0, down); k.place(room.maxWidth - half, down) }
        } else {
            val t = now.measure(Constraints(maxWidth = wide)); val k = keys.measure(Constraints.fixedWidth(key))
            layout(room.maxWidth, room.maxHeight) { t.place((room.maxWidth - t.width) / 2, top); k.place((room.maxWidth - key) / 2, top + t.height + between) }
        }
    }
}
