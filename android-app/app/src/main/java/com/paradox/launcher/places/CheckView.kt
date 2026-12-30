// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.places

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.paradox.launcher.input.ControllerCheckState
import com.paradox.launcher.model.ButtonGlyphStyle
import com.paradox.launcher.parts.*
import com.paradox.launcher.parts.SignOn
import com.paradox.launcher.shell.LocalRoom
import com.paradox.launcher.shell.LocalUnits
import com.paradox.launcher.shell.WhatButtonsDo
import com.paradox.launcher.skin.LocalSkin
import com.paradox.launcher.skin.Look
import com.paradox.launcher.skin.SignNames
import com.paradox.launcher.skin.SignSet
import com.paradox.launcher.ui.buttons.PadButton
import com.paradox.launcher.ui.theme.ParadoxTokens.House

/**
 * The controller check, in one picture: which signs are on the buttons, and one press that shows how this device counts them.
 *
 * It belongs to the launcher and looks like it. Nobody knows yet what the buttons do, so every press is an answer here (input/ControllerCheck).
 */
@Composable
internal fun CheckView(check: ControllerCheckState, pick: (Int) -> Unit, skip: () -> Unit) {
    val units = LocalUnits.current
    val room = LocalRoom.current
    val set = SignSet.of(check.style)
    val style = check.style
    CompositionLocalProvider(LocalSkin provides Look.HOUSE, LocalHands provides Hands(set, LocalHands.current.touch)) {
        Box(Modifier.fillMaxSize().drawBehind { drawRect(room) }.pointerInput(Unit) { detectTapGestures { } }) {
            Row(Modifier.padding(start = 64.dp, end = 64.dp, top = 24.dp).fillMaxWidth().height(units.tall(80).dp), Arrangement.spacedBy(28.dp), Alignment.CenterVertically) {
                Words("Controller check", letter = Letter.PAGE, lines = 1)
                Words(check.name, Modifier.weight(1f), ink = House.dim, lines = 2, align = TextAlign.End)
            }
            Column(Modifier.align(Alignment.TopCenter).padding(top = if (units.short) 118.dp else 148.dp).width(760.dp), Arrangement.spacedBy(if (units.short) 14.dp else 22.dp)) {
                Words("1. Which picture matches the buttons on your controller?")
                Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                    ButtonGlyphStyle.entries.forEachIndexed { i, s ->
                        Seat(s.label, "", i == check.pick, { pick(i) }, Modifier.weight(1f), if (units.short) 188 else 216) { Diamond(SignSet.of(s), i == check.pick) }
                    }
                }
                Row(Modifier.heightIn(min = 72.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                    Words("2. Now press this button on it.")
                    signOf(Act.YES, set)?.let { Sign(it, high = 64) }
                }
                Words(when (check.osSwapped) {
                    true -> "Saved. Your system already swaps these two, so Paradox won't swap them again."
                    false -> "Saved. Your buttons report their place, as expected."
                    null -> check.hint.orEmpty()
                })
            }
            val out = if (check.done) "Close" else "Skip"
            WhatButtonsDo(if (LocalHands.current.touch) listOf(Hint(Act.BACK, out)) else listOf(Hint(Act.SIDE, "Picture"), Hint(Act.SELECT, out)), Modifier.align(Alignment.BottomEnd)) { act -> if (act != Act.SIDE) skip() }
        }
    }
}

/** The four buttons where they are on the controller. */
@Composable
private fun Diamond(set: SignSet, on: Boolean) = Box(Modifier.size(128.dp)) {
    for ((button, place) in listOf(PadButton.TOP to Alignment.TopCenter, PadButton.LEFT to Alignment.CenterStart, PadButton.RIGHT to Alignment.CenterEnd, PadButton.BOTTOM to Alignment.BottomCenter))
        SignOn(SignNames.of(set, button), on, Modifier.align(place), 46)
}
