// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.home

import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.os.SystemClock
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.paradox.launcher.parts.Behind
import com.paradox.launcher.parts.BigButton
import com.paradox.launcher.parts.GoalPicture
import com.paradox.launcher.parts.GoalState
import com.paradox.launcher.parts.Hints
import com.paradox.launcher.parts.LocalHands
import com.paradox.launcher.parts.SIGN_SIDE
import com.paradox.launcher.parts.SignButton
import com.paradox.launcher.parts.TwoWords
import com.paradox.launcher.parts.Words
import com.paradox.launcher.parts.fading
import com.paradox.launcher.saves.CloudMark
import com.paradox.launcher.shell.LocalCalm
import com.paradox.launcher.shell.LocalUnits
import com.paradox.launcher.shell.Units
import com.paradox.launcher.skin.LocalSkin
import com.paradox.launcher.skin.SignNames
import com.paradox.launcher.ui.theme.ParadoxTokens.House
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first

private fun now() = SystemClock.uptimeMillis()

/** The whole screen: the picture of the game in front, its menu, and the next game's logo in the corner. */
@Composable
fun Home(home: HomePlace) {
    val units = LocalUnits.current
    val density = LocalDensity.current.density
    val calm = LocalCalm.current
    SideEffect { home.calm = calm }
    LaunchedEffect(home) { snapshotFlow { home.art.reshaped }.drop(1).collect { home.dress() } }
    // Pictures are only counted while something moves. At rest nothing runs. It is one loop that waits, not a new one for each movement:
    // a press in the moment in which the row comes to rest would otherwise fall between the two, and the row would stand still for good.
    LaunchedEffect(home) {
        while (true) {
            snapshotFlow { home.moving }.first { it }
            var last = 0L
            do {
                val t = withFrameNanos { it }
                val dt = if (last == 0L) 1 / 60f else (t - last) / 1e9f
                last = t
            } while (home.step(dt, t / 1_000_000))
        }
    }
    Box(Modifier.fillMaxSize().onSizeChanged { home.fit(units, it, density) }.rowTouch(home).rowMouse(home)) {
        Box(Modifier.fillMaxSize().drawBehind { scenes(home) })
        val pages = home.pages
        val n = pages.size
        val still = home.still
        val at = home.at
        // The page in front and the two beside it are always made, so a press never has to wait for them.
        val made = remember(n, still, at) { if (n == 0) emptyList() else listOf(still, still + 1, still - 1, at).map { it.mod(n) }.distinct().sorted() }
        Ready(home, made) { i, p -> PageWords(home, i, p) }
        Box(Modifier.fillMaxSize().drawBehind { logos(home) })
        Shine(home)
        Ready(home, made) { i, p -> Menu(home, i, p) }
        ForReaders(home, units)
    }
}

/** The same piece of every page that is [made], each in its game's look. Only the one in front can be pressed. */
@Composable
private fun Ready(home: HomePlace, made: List<Int>, piece: @Composable (Int, HomePage) -> Unit) = Box(Modifier.fillMaxSize()) {
    for (i in made) home.pages.getOrNull(i)?.let { p ->
        key(p.id) {
            // Its own look is still on the way after a fast run: then its buttons come a moment later, and never change under somebody's eyes.
            val there = fading(home.dressedYet(p), 120)
            Behind(i != home.at, Modifier.fillMaxSize().graphicsLayer { alpha = there.value; compositingStrategy = CompositingStrategy.ModulateAlpha }) { CompositionLocalProvider(LocalSkin provides home.lookOf(p)) { piece(i, p) } }
        }
    }
}

// ---------- drawing what moves

private fun DrawScope.scenes(home: HomePlace) {
    home.frame; home.art.news
    val m = home.motion
    val pages = home.pages
    fun picture(i: Int) = pages.getOrNull(i)?.let { home.art.scene(it.id) ?: home.art.tiny(it.id) }
    val under = picture(m.under)
    if (under == null) drawRect(House.room) else scene(under, m.shift(m.under), 1f)
    if (m.mix > 0) picture(m.over)?.let { scene(it, m.shift(m.over), m.cover(m.over)) }
}

private val Bright = ColorFilter.colorMatrix(ColorMatrix().apply { setToScale(1.3f, 1.3f, 1.3f, 1f) })

private fun DrawScope.logos(home: HomePlace) {
    home.frame; home.art.news
    val row = home.row ?: return
    // First the ones that wait, then the ones on their way over them.
    for (front in 0..1) for (i in 0 until row.count) if (row.front[i] == (front == 1)) logo(home, row, i)
}

private fun DrawScope.logo(home: HomePlace, row: com.paradox.launcher.home.Row, i: Int) {
    val see = row.see[i]
    val id = home.pages.getOrNull(i)?.id ?: return
    val wide = row.logos[i].wide * row.scale[i] * density
    if (see < 0.01f || (row.x[i] * density) !in -wide..size.width + wide) return
    val small = home.art.small(id)
    val big = home.art.big(id)
    val art = (if (small != null && (big == null || wide <= small.wide * 1.15f)) small else big) ?: return
    val k = wide / art.wide
    // At rest a logo lies exactly on the dots of the screen.
    val sharp = abs(k - 1) < 0.012f
    val (w, h) = (if (sharp) art.picture.width.toFloat() else art.picture.width * k) to (if (sharp) art.picture.height.toFloat() else art.picture.height * k)
    drawImage(art.picture, dstOffset = IntOffset((row.x[i] * density - w / 2).roundToInt(), (row.y[i] * density - h / 2).roundToInt()), dstSize = IntSize(w.roundToInt(), h.roundToInt()),
        alpha = see, colorFilter = if (home.touched == i) Bright else null, filterQuality = if (sharp) FilterQuality.None else if (k < 0.6f) FilterQuality.Medium else FilterQuality.Low)
}

/** When a logo has landed, a light runs over it once. */
@Composable
private fun Shine(home: HomePlace) {
    val calm = LocalCalm.current
    val way = remember { Animatable(1f) }
    LaunchedEffect(home, home.landed) { if (home.landed > 0 && !calm) { way.snapTo(0f); way.animateTo(1f, tween(560, easing = CubicBezierEasing(0.35f, 0f, 0.45f, 1f))) } }
    val pen = remember { Paint(Paint.FILTER_BITMAP_FLAG) }
    val move = remember { Matrix() }
    val band = remember { arrayOfNulls<LinearGradient>(1) }
    Box(Modifier.fillMaxSize().drawBehind {
        val part = way.value
        if (part <= 0f || part >= 1f || home.moving) return@drawBehind
        val row = home.row ?: return@drawBehind
        val i = home.at
        val art = home.pages.getOrNull(i)?.let { home.art.big(it.id) } ?: return@drawBehind
        val light = art.light ?: return@drawBehind
        val z = row.logos[i]
        val (w, h) = art.wide.toFloat() to art.high.toFloat()
        // A slanted band, as wide as the logo: clear, white, clear.
        val shader = band[0] ?: LinearGradient(0f, 0f, 1f, 0.25f, intArrayOf(0, 0x9EFFFFFF.toInt(), 0), floatArrayOf(0.36f, 0.5f, 0.64f), Shader.TileMode.CLAMP).also { band[0] = it }
        move.setScale(w, w); move.postTranslate((part * 2 - 1) * w, 0f)
        shader.setLocalMatrix(move); pen.shader = shader
        drawContext.canvas.nativeCanvas.drawBitmap(light, (z.openX * density - w / 2).roundToInt().toFloat(), (z.openY * density - h / 2).roundToInt().toFloat(), pen)
    })
}

// ---------- what belongs to one page

/** Corner and bottom line. They leave first and come last while the row turns. */
@Composable
private fun PageWords(home: HomePlace, i: Int, page: HomePage) {
    val units = LocalUnits.current
    val hands = LocalHands.current
    Box(Modifier.fillMaxSize().graphicsLayer { home.frame; alpha = home.motion.words(i); compositingStrategy = CompositingStrategy.ModulateAlpha }) {
        // A message or a list stands in its place. A narrow one would leave half a name beside it.
        val away = home.message || home.covered
        val there = fading(!away, 120)
        Behind(away, Modifier.align(Alignment.TopEnd).graphicsLayer { alpha = there.value; compositingStrategy = CompositingStrategy.ModulateAlpha }) { Corner(home.corner, home::me, home::updates, Modifier.padding(top = 18.dp, end = 64.dp)) }
        val front = i == home.at
        val n = page.buttons.indexOfLast { it.cloud != null }
        BottomLine(units, hands.touch, Modifier.fillMaxSize(),
            cloud = {
                page.buttons.getOrNull(n)?.let { b ->
                    SignButton(SignNames.cloud(b.cloud!!), "${b.words}. ${b.line?.first.orEmpty()}", front && n == home.item, { home.tap(page.id, n) }, down = front && n == home.down, around = FINGER, hold = { if (front && !home.moving) home.options() })
                }
            },
            next = {
                val line = page.buttons.getOrNull(n)?.let { b -> cloudWords(b, page.id, front && n == home.item) } ?: page.next.takeIf { page.why == null }
                Crossfade(line, animationSpec = if (LocalCalm.current) snap() else tween(260), label = "line") { l -> if (l != null) Next(l) }
            },
            // A list over the page says itself what the buttons do. The words here keep their room, so nothing beside them moves.
            hints = { Behind(home.covered, Modifier.graphicsLayer { alpha = if (home.covered) 0f else 1f }) { Hints(home.hintsOf(page, units, hands), { act -> home.press(act, false) }) } })
    }
}

/**
 * The words beside the cloud, or null while its picture says enough. They are there when somebody goes to it, while a save is on its way, and when
 * they have to choose between two. When a save has arrived it says so for a moment, and then only the tick stays.
 */
@Composable
private fun cloudWords(b: HomeButton, id: String, chosen: Boolean): HomeLine? {
    val before = remember(id) { arrayOfNulls<CloudMark>(1) }
    val arrived = remember(id, b.cloud) { (before[0] == CloudMark.MOVING && b.cloud == CloudMark.SAVED).also { before[0] = b.cloud } }
    var said by remember(id, b.cloud) { mutableStateOf(false) }
    if (arrived) LaunchedEffect(id, b.cloud) { delay(ARRIVED_MS); said = true }
    return b.line.takeIf { chosen || b.cloud == CloudMark.MOVING || b.cloud == CloudMark.ASKS || arrived && !said }
}

/** So long the words stay after a save has arrived. */
private const val ARRIVED_MS = 2_600L
/** The cloud is small. A finger finds it this far around it. */
private const val FINGER = 26

/** What the buttons do, on the right. On the left, under the menu, the cloud. Beside it what comes next, in the room that is left: whole or not at all. */
@Composable
private fun BottomLine(units: Units, touch: Boolean, modifier: Modifier, cloud: @Composable () -> Unit, next: @Composable () -> Unit, hints: @Composable () -> Unit) =
    Layout(contents = listOf(cloud, next, hints), modifier) { (clouds, nexts, all), limits ->
        val hint = all.firstOrNull()?.measure(Constraints())
        val sign = clouds.firstOrNull()?.measure(Constraints())
        val left = units.left.dp.roundToPx()
        // The sign itself begins where the menu begins. Its ground and the room for a finger lie around it.
        val around = (FINGER + SIGN_SIDE).dp.roundToPx()
        val from = left + if (sign == null) 0 else sign.width - 2 * around + 18.dp.roundToPx()
        val right = (if (touch) 34 else 64).dp.roundToPx()
        val room = limits.maxWidth - from - (if (hint == null) 0 else hint.width + right) - 40.dp.roundToPx()
        val line = if (room > 0) nexts.firstOrNull()?.measure(Constraints(maxWidth = room)) else null
        layout(limits.maxWidth, limits.maxHeight) {
            val middle = limits.maxHeight - 52.dp.roundToPx()
            hint?.place(limits.maxWidth - right - hint.width, limits.maxHeight - (if (touch) 6 else 12).dp.roundToPx() - hint.height)
            sign?.place(left - around, middle - sign.height / 2)
            line?.place(from, middle - line.height / 2)
        }
    }

/** First its explanation leaves, then the whole line. A word is never cut. */
@Composable
private fun Next(line: HomeLine) = Layout(contents = listOf<@Composable () -> Unit>({
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        line.goal?.let { GoalPicture(it, GoalState.MISSING, Modifier.size(48.dp)) }
        Words(line.first, lines = 1)
    }
}, { if (line.then.isNotEmpty()) Words(line.then, ink = LocalSkin.current.skin.colours.dim, lines = 1) })) { (firsts, thens), limits ->
    val first = firsts.first().measure(Constraints())
    val then = thens.firstOrNull()?.measure(Constraints())
    val gap = 10.dp.roundToPx()
    val both = then != null && first.width + gap + then.width <= limits.maxWidth
    val some = first.width <= limits.maxWidth
    val high = maxOf(first.height, 48.dp.roundToPx())
    layout(if (both) first.width + gap + then.width else if (some) first.width else 0, high) {
        if (some) first.place(0, (high - first.height) / 2)
        if (both) then.place(first.width + gap, (high - then.height) / 2)
    }
}

/** The big buttons of a page, and over them why a game isn't ready. */
@Composable
private fun Menu(home: HomePlace, i: Int, page: HomePage) = Box(Modifier.fillMaxSize()) {
    val units = LocalUnits.current
    val front = i == home.at
    val more = if (page.own || !page.here) null else ({ if (front && !home.moving) home.options() })
    Column(
        Modifier.align(Alignment.BottomStart).padding(start = units.left.dp, bottom = com.paradox.launcher.home.Row.FLOOR.dp).width(com.paradox.launcher.home.Row.MENU.dp)
            .graphicsLayer { home.frame; val r = home.row; alpha = r?.takeIf { i < it.count }?.menuSee(i) ?: 0f; translationX = (r?.takeIf { i < it.count }?.menuShift(i) ?: 0f) * density; compositingStrategy = CompositingStrategy.ModulateAlpha }
    ) {
        // A long reason grows upwards, into the empty room under the logo. That is three lines; the window behind the button has all of it.
        page.why?.let { w -> Box(Modifier.fillMaxWidth().height(units.tall(80).dp).padding(horizontal = 4.dp).wrapContentHeight(Alignment.Bottom, unbounded = true).padding(bottom = 16.dp)) { TwoWords(w.first, w.then, lines = 3) } }
        // The one with the cloud stands in the line under them, and Down from the last one leads to it.
        page.buttons.forEachIndexed { n, b ->
            if (b.cloud == null) BigButton(b.words, front && n == home.item || !front && n == 0, { home.tap(page.id, n) }, note = b.note, down = front && n == home.down, part = b.part, hold = more, brief = b.brief)
        }
    }
}

/** The logos are pictures. For somebody who listens to the screen they have a name and a press. */
@Composable
private fun ForReaders(home: HomePlace, units: Units) {
    if (home.moving) return
    home.frame
    val row = home.row ?: return
    val pages = home.pages
    val at = home.at
    val open = row.logos.getOrNull(at) ?: return
    Box(Modifier.offset((open.openX - open.wide / 2).dp, (open.openY - open.high / 2).dp).size(open.wide.dp, open.high.dp).semantics { contentDescription = pages.getOrNull(at)?.title.orEmpty(); heading() })
    if (pages.size < 2) return
    val i = (at + 1) % pages.size
    val next = row.logos[i]
    val (w, h) = next.smallWide + 80 to units.tall((next.high * next.small + 44).roundToInt()).toFloat()
    Box(Modifier.offset((row.x[i] - w / 2).coerceAtMost(units.wide - w).dp, (next.smallY - h / 2).dp).size(w.dp, h.dp).semantics { contentDescription = "Next: ${pages[i].title}"; onClick { home.reach(i, now()); true } })
}

// ---------- finger and mouse

/** A push sideways takes the row along, wherever it begins. A tap on a small logo goes there, holding the title opens the options. */
private fun Modifier.rowTouch(home: HomePlace): Modifier = pointerInput(home) {
    awaitEachGesture {
        val first = awaitFirstDown(requireUnconsumed = false)
        val start = first.position
        // Somebody's button lies there: only a push is ours then.
        val free = !first.isConsumed
        val hit = if (free) home.logoAt(start.x / density, start.y / density) else -1
        val still = !home.moving
        home.touched = if (hit != home.at) hit else -1
        var holding = false
        try {
            while (true) {
                val waits = free && !holding && still && hit == home.at && hit >= 0
                val event = try {
                    if (waits) withTimeout((viewConfiguration.longPressTimeoutMillis - (now() - first.uptimeMillis)).coerceAtLeast(1)) { awaitPointerEvent() } else awaitPointerEvent()
                } catch (_: PointerEventTimeoutCancellationException) {
                    home.options()
                    do { val e = awaitPointerEvent(); e.changes.forEach { it.consume() } } while (e.changes.any { it.pressed })
                    return@awaitEachGesture
                }
                val c = event.changes.firstOrNull { it.id == first.id } ?: break
                if (!c.pressed) {
                    if (holding) { c.consume(); home.release(now()) } else if (free && hit >= 0 && hit != home.at && !c.isConsumed) home.reach(hit, now())
                    holding = false
                    break
                }
                if (!holding && c.isConsumed) break
                val moved = c.position - start
                if (!holding && abs(moved.x) > 14 * density && abs(moved.x) > 1.3f * abs(moved.y)) { holding = true; home.touched = -1; home.grab(moved.x / density, now()) }
                if (holding) { home.push(moved.x / density, now()); c.consume() }
            }
        } finally {
            home.touched = -1
            if (holding) home.release(now())
        }
    }
}

/** The wheel turns the row. A mouse only has to rest on a logo, and has to leave it before the next one opens: otherwise the games run away. */
private fun Modifier.rowMouse(home: HomePlace): Modifier = pointerInput(home) {
    awaitPointerEventScope {
        var armed = true
        var turned = 0L
        while (true) {
            val e = awaitPointerEvent()
            val c = e.changes.firstOrNull() ?: continue
            if (e.type == PointerEventType.Scroll) {
                val v = if (abs(c.scrollDelta.x) > abs(c.scrollDelta.y)) c.scrollDelta.x else c.scrollDelta.y
                if (abs(v) > 0.1f && now() - turned >= 150) { turned = now(); home.turn(if (v > 0) 1 else -1, turned) }
                continue
            }
            if (c.type != PointerType.Mouse || c.pressed || home.moving) continue
            val hit = home.logoAt(c.position.x / density, c.position.y / density)
            if (hit < 0 || hit == home.at) { armed = true; continue }
            if (armed && withTimeoutOrNull(240) { awaitPointerEvent() } == null && !home.moving) { armed = false; home.reach(hit, now()) }
        }
    }
}
