// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.parts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.paradox.launcher.shell.LocalUnits
import com.paradox.launcher.skin.LocalSkin

/** The name of a part of a page, and a number that belongs to it. */
data class TabName(val words: String, val number: String = "")

/** One tab. [tight]: there is little room. [side]: how much of it is beside the words. */
@Composable
fun Tab(name: TabName, on: Boolean, press: () -> Unit, modifier: Modifier = Modifier, tight: Boolean = false, side: Int = if (tight) 16 else if (LocalSkin.current.skin.tab.plain == null) 28 else 21) {
    val look = LocalSkin.current
    val art = look.skin.tab
    val colours = look.skin.colours
    val ink = if (on) art.on.ink ?: colours.ink else art.plain?.ink ?: colours.dim
    val finger = rememberFinger()
    val high = LocalUnits.current.tall(if (art.plain == null) 80 else 64)
    Row(
        modifier.height(high.dp).widthIn(min = LocalUnits.current.tap.dp).tap(finger, press, role = Role.Tab).semantics { selected = on }
            .drawBehind {
                val light = if (finger.down) pressedLight(art.on) else null
                art.plain?.takeIf { !on }?.let { piece(look, it, ink, light = light) }
                if (!on) return@drawBehind
                val line = art.on.under
                if (line != null) drawRect(line, Offset(side * density, size.height - 17 * density), Size(size.width - 2 * side * density, 3 * density))
                else piece(look, art.on, ink, light = light)
            }
            .padding(horizontal = side.dp),
        Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically
    ) {
        Words(name.words, letter = if (on) Letter.TAB_ON else Letter.TAB, ink = ink, lines = 1)
        if (name.number.isNotEmpty()) Words(name.number, ink = ink, lines = 1, even = true)
    }
}
