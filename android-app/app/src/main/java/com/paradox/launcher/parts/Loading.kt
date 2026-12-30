// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.parts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.paradox.launcher.shell.LocalCalm
import com.paradox.launcher.skin.LocalSkin
import kotlin.math.floor

/**
 * What the screen shows while a game starts: the game's own picture and what moves in it. A game without one shows our mark, whose three
 * bars light up one after the other. It costs next to nothing, because everything goes to the game now.
 *
 * [part]: how far it is, for a look with a bar. [name]: the game, where nothing else says it.
 */
@Composable
fun Loading(name: String, part: () -> Float, modifier: Modifier = Modifier) {
    val look = LocalSkin.current
    val art = look.skin.loading
    val back = look.picture(art.back)
    Box(modifier.fillMaxSize().semantics { contentDescription = "Loading $name" }.drawBehind {
        drawRect(Color.Black)
        back?.let { covering(it, size.toRect()) }
        if (back != null) art.shade?.let { drawRect(it) }
    }) {
        val strip = art.strip?.takeIf { look.picture(it.file) != null }
        val turn = art.turn?.takeIf { look.picture(it.file) != null }
        when {
            strip != null -> {
                val at by turning((strip.seconds * 1000).toInt())
                Box(Modifier.align(Alignment.BottomEnd).padding(end = 60.dp, bottom = 100.dp).size(strip.size.dp).drawBehind {
                    val sheet = look.picture(strip.file)!!
                    val w = sheet.width / strip.pictures
                    val n = floor(at * strip.pictures).toInt().coerceIn(0, strip.pictures - 1)
                    drawImage(sheet, IntOffset(n * w, 0), IntSize(w, sheet.height), dstSize = IntSize(size.width.toInt(), size.height.toInt()), filterQuality = if (look.skin.pixel) FilterQuality.None else FilterQuality.Low)
                })
            }
            turn != null -> {
                val at by turning((turn.seconds * 1000).toInt())
                Box(Modifier.align(Alignment.Center).size(turn.size.dp).drawBehind {
                    val a = if (turn.steps > 0) floor(at * turn.steps) / turn.steps else at
                    rotate(a * 360) { whole(look.picture(turn.file)!!, size.toRect()) }
                })
            }
            art.bar != null -> LoadingBar(part)
            else -> PlainLoading(name)
        }
    }
}

@Composable
private fun BoxScope.LoadingBar(part: () -> Float) {
    val look = LocalSkin.current
    val bar = look.skin.loading.bar ?: return
    Box(Modifier.align(Alignment.BottomEnd).padding(end = 74.dp, bottom = 84.dp).size(560.dp, 40.dp).drawBehind {
        piece(look, bar, look.skin.colours.ink)
        val room = 10 * density
        val b = Rect(room, room, size.width - room, size.height - room)
        drawRect(look.skin.colours.mark, b.topLeft, Size(b.width * part().coerceIn(0f, 1f), b.height))
    })
}

@Composable
private fun BoxScope.PlainLoading(name: String) {
    val at by turning(TURN)
    Column(Modifier.align(Alignment.Center).padding(horizontal = 64.dp), Arrangement.spacedBy(40.dp), Alignment.CenterHorizontally) {
        Box(Modifier.size((96 / ParadoxMark.SHAPE * ParadoxMark.SHAPE).dp, (96 / ParadoxMark.SHAPE).dp).drawBehind {
            paradoxMark(Offset.Zero, size.height, ParadoxMark.light) { lit(at, it) }
        })
        Words(name, letter = Letter.GAME, align = TextAlign.Center)
    }
}

/** So long the three bars of our mark take to light up once. */
internal const val TURN = 1350

/** From 0 to 1 and again, once in [ms]. It follows the phone's own clock: what the launcher shows and what the game's window shows after it is one movement. */
@Composable
internal fun turning(ms: Int): State<Float> {
    val at = remember { mutableFloatStateOf(0f) }
    val round = ms.coerceAtLeast(200)
    if (!LocalCalm.current) LaunchedEffect(round) { while (true) withFrameMillis { at.floatValue = (it % round) / round.toFloat() } }
    return at
}
