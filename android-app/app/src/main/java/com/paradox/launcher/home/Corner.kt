// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.home

import android.graphics.BitmapFactory
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.paradox.launcher.parts.Face
import com.paradox.launcher.parts.Letter
import com.paradox.launcher.parts.Words
import com.paradox.launcher.parts.rememberFinger
import com.paradox.launcher.parts.tap
import com.paradox.launcher.shell.LocalUnits
import com.paradox.launcher.skin.LocalSkin
import com.paradox.launcher.ui.theme.ParadoxTokens.House
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Date

/** You, what waits, the time, the battery. */
@Composable
fun Corner(info: CornerInfo, me: () -> Unit, updates: () -> Unit, modifier: Modifier = Modifier) {
    val high = LocalUnits.current.tall(80)
    val ink = LocalSkin.current.skin.colours.ink
    Row(modifier.height(high.dp), Arrangement.spacedBy(24.dp), Alignment.CenterVertically) {
        val you = rememberFinger()
        Row(Modifier.height(high.dp).widthIn(min = LocalUnits.current.tap.dp).tap(you, me), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Box {
                Face(info.me.mark, 44, photo = photo(info.me.photo))
                if (info.waiting > 0) Count(info.waiting, Modifier.align(Alignment.TopEnd).offset(14.dp, (-12).dp))
            }
            Words(info.me.shown, ink = if (you.down) LocalSkin.current.skin.colours.mark else ink, lines = 1)
        }
        if (info.updates.isNotEmpty()) {
            val new = rememberFinger()
            Row(Modifier.height(high.dp).widthIn(min = LocalUnits.current.tap.dp).tap(new, updates).semantics { contentDescription = "Updates" }, Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
                Box(Modifier.size(24.dp).drawBehind { arrow(ink) })
                Words(info.updates, ink = if (new.down) LocalSkin.current.skin.colours.mark else ink, lines = 1, even = true)
            }
        }
        Words(clock(), ink = ink, lines = 1, even = true)
        Battery(info.battery, info.charging, ink)
    }
}

/** How many people wait for an answer. */
@Composable
private fun Count(n: Int, modifier: Modifier) =
    Box(modifier.height(32.dp).widthIn(min = 32.dp).clip(CircleShape).drawBehind { drawRect(House.count) }.padding(horizontal = 6.dp), Alignment.Center) { Words("$n", letter = Letter.STRONG, ink = Color.White, lines = 1, house = true) }

/** Something new to load. */
private fun DrawScope.arrow(ink: Color) {
    val u = size.width / 24
    val line = Stroke(2.6f * u)
    drawLine(ink, Offset(12 * u, 3 * u), Offset(12 * u, 15 * u), 2.6f * u)
    drawPath(Path().apply { moveTo(6 * u, 9.5f * u); lineTo(12 * u, 15.5f * u); lineTo(18 * u, 9.5f * u) }, ink, style = line)
    drawLine(ink, Offset(4 * u, 20.5f * u), Offset(20 * u, 20.5f * u), 2.6f * u)
}

/** How full it is, one sees. A number stands there only when it is nearly empty, and a bolt while it charges. */
@Composable
private fun Battery(level: Int, charging: Boolean, ink: Color) {
    val low = level <= 15 && !charging
    Row(Modifier.semantics { contentDescription = "Battery $level %" + if (charging) ", charging" else "" }, Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        if (low) Words("$level\u00a0%", ink = ink, lines = 1, even = true)
        if (charging) Box(Modifier.size(13.dp, 22.dp).drawBehind {
            val u = size.height / 20
            drawPath(Path().apply { moveTo(7.5f * u, 0f); lineTo(0f, 11.5f * u); lineTo(5 * u, 11.5f * u); lineTo(3.5f * u, 20 * u); lineTo(12 * u, 7.5f * u); lineTo(6.5f * u, 7.5f * u); close() }, ink)
        })
        Box(Modifier.size(39.dp, 17.dp).drawBehind {
            val u = density
            drawRect(ink, Offset(u, u), Size(32 * u, 15 * u), style = Stroke(2 * u))
            drawRect(if (low) House.low else ink, Offset(4 * u, 4 * u), Size(26 * u * level.coerceIn(4, 100) / 100, 9 * u))
            drawRect(ink, Offset(35 * u, 5 * u), Size(3 * u, 7 * u))
        })
    }
}

/** The time as this phone writes it. It is looked at once a minute. */
@Composable
internal fun clock(): String {
    val context = LocalContext.current
    val format = remember(context) { android.text.format.DateFormat.getTimeFormat(context) }
    var time by remember(format) { mutableStateOf(format.format(Date())) }
    LaunchedEffect(format) { while (true) { delay(60_000 - System.currentTimeMillis() % 60_000 + 20); time = format.format(Date()) } }
    return time
}

/** The player's own picture. */
@Composable
internal fun photo(path: String?): ImageBitmap? {
    val picture by produceState<ImageBitmap?>(null, path) {
        value = if (path == null) null else withContext(Dispatchers.IO) { runCatching { BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = 2 })?.asImageBitmap() }.getOrNull() }
    }
    return picture
}
