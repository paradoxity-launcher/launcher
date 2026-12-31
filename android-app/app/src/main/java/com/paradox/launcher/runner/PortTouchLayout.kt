// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.runner

import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.paradox.launcher.parts.Letter
import com.paradox.launcher.parts.Words
import com.paradox.launcher.shell.LocalUnits
import com.paradox.launcher.shell.Stage
import com.paradox.launcher.skin.HouseLetters
import com.paradox.launcher.skin.LocalSkin
import org.json.JSONObject

/**
 * A port's own on-screen controls for the screen its game shows now (SDK v5
 * `set_touch_layout`). The port decides what is shown and where; the launcher only draws the
 * pictures of the pack's touch skin (or a plain button) and reports touches. Positions are dp.
 */
internal data class PortTouchLayout(
    val controls: List<Control>,
    val stick: Stick?,
    /** A second stick driving the right stick (aiming), used when [pointer] is absent. */
    val aim: Stick?,
    val cue: Cue?,
    /** A full-screen page the port shows in place of a game screen (for example a controls guide). */
    val page: Page? = null,
    /** Direct finger-drag pointer tracking on open game screen space (mapped to the 4:3 picture). */
    val pointer: Pointer? = null,
    /** The game reads the fingers on the open screen itself (SDK v8, [OpenScreen]). */
    val touch: Boolean = false,
    /** The game draws its buttons and moves them itself: nothing is drawn here, no place of ours counts. */
    val own: Boolean = false,
    /** Where the pictures per second may stand, when the game has something else in the corner its look names. */
    val speed: Speed? = null
) {
    /** The middle of its left edge, in dp. [hidden]: this page of the game is full. */
    data class Speed(val x: Float, val y: Float, val hidden: Boolean = false)

    /** Whether a finger here lands on something of the game's own buttons. */
    fun covers(x: Float, y: Float): Boolean = page != null || pointer != null ||
        controls.any { x >= it.x && x < it.x + it.w && y >= it.y && y < it.y + it.h } ||
        listOfNotNull(stick, aim).any { x >= it.x && x < it.x + it.w && y >= it.y && y < it.y + it.h }

    data class Control(
        val x: Float, val y: Float, val w: Float, val h: Float,
        /** PARADOX_BTN_* bits the port receives, plus [TouchBits.L2] / [TouchBits.R2]. */
        val bits: Int,
        val picture: String?,
        val label: String,
        /** Opens the launcher's menu instead of pressing anything. */
        val guide: Boolean,
        /** The player hid it, and is about to move the buttons: it is shown, but pale. */
        val pale: Boolean = false
    )

    data class Stick(val x: Float, val y: Float, val w: Float, val h: Float, val knob: Float, val pale: Boolean = false)
    /** Direct touch-to-pointer surface mapping: [aspect] is the rendered picture aspect, [scale] is the axis range (0.5 for QTE). */
    data class Pointer(val aspect: Float, val scale: Float)
    /** [padText] is shown instead while a real pad is in use (when the port gives one). */
    data class Cue(val x: Float, val y: Float, val w: Float, val h: Float, val text: String, val padText: String)

    /**
     * A reading page: [tabs] and [done] press their `bits` like controls (the port decides what
     * they do), each row has a touch [Row.text] and a [Row.padText] wording. [tab] -1 shows the
     * wording for the input in use, 0 / 1 picks one; [focus] is the row a pad has moved to.
     */
    data class Page(
        val title: String,
        val tabs: List<Button>,
        val tab: Int,
        val done: Button?,
        val sections: List<Section>,
        val footer: String,
        val focus: Int
    )
    data class Button(val label: String, val bits: Int, val picture: String?)
    data class Section(val title: String, val rows: List<Row>)
    data class Row(val picture: String?, val title: String, val text: String, val padText: String)

    companion object {
        private fun pageOf(p: JSONObject): Page? {
            fun button(b: JSONObject?) = b?.let {
                Button(it.optString("label"), it.optInt("bits", 0), it.optString("picture").ifBlank { null })
            }
            val tabs = p.optJSONArray("tabs")
            val sections = p.optJSONArray("sections") ?: return null
            return Page(
                title = p.optString("title"),
                tabs = (0 until (tabs?.length() ?: 0)).mapNotNull { button(tabs!!.optJSONObject(it)) },
                tab = p.optInt("tab", -1),
                done = button(p.optJSONObject("done")),
                sections = (0 until sections.length()).mapNotNull { i ->
                    val sec = sections.optJSONObject(i) ?: return@mapNotNull null
                    val rows = sec.optJSONArray("rows")
                    Section(sec.optString("title"), (0 until (rows?.length() ?: 0)).mapNotNull { r ->
                        val row = rows!!.optJSONObject(r) ?: return@mapNotNull null
                        val text = row.optString("text")
                        Row(row.optString("picture").ifBlank { null }, row.optString("title"), text,
                            row.optString("pad_text").ifBlank { text })
                    })
                },
                footer = p.optString("footer"),
                focus = p.optInt("focus", -1)
            )
        }

        /** The port's JSON, or null for "" (none) and anything unreadable. */
        fun parse(json: String): PortTouchLayout? {
            if (json.isBlank()) return null
            return runCatching {
                val o = JSONObject(json)
                val list = o.optJSONArray("controls")
                val controls = (0 until (list?.length() ?: 0)).mapNotNull { i ->
                    val c = list!!.optJSONObject(i) ?: return@mapNotNull null
                    val w = c.optDouble("w", 0.0).toFloat()
                    val h = c.optDouble("h", 0.0).toFloat()
                    if (w <= 0f || h <= 0f) return@mapNotNull null
                    Control(
                        c.optDouble("x", 0.0).toFloat(), c.optDouble("y", 0.0).toFloat(), w, h,
                        c.optInt("bits", 0), c.optString("picture").ifBlank { null },
                        c.optString("label"), c.optBoolean("guide", false)
                    )
                }
                fun stickOf(s: JSONObject): Stick? {
                    val w = s.optDouble("w", 0.0).toFloat()
                    return if (w <= 0f) null
                    else Stick(
                        s.optDouble("x", 0.0).toFloat(), s.optDouble("y", 0.0).toFloat(), w,
                        s.optDouble("h", w.toDouble()).toFloat(), s.optDouble("knob", w * 0.42).toFloat()
                    )
                }
                val stick = o.optJSONObject("stick")?.let(::stickOf)
                val aim = o.optJSONObject("aim")?.let(::stickOf)
                val cue = o.optJSONObject("cue")?.let { c ->
                    val text = c.optString("text")
                    if (text.isBlank()) null
                    else Cue(
                        c.optDouble("x", 0.0).toFloat(), c.optDouble("y", 0.0).toFloat(),
                        c.optDouble("w", 0.0).toFloat(), c.optDouble("h", 0.0).toFloat(), text,
                        c.optString("pad_text").ifBlank { text }
                    )
                }
                val pointer = o.optJSONObject("pointer")?.let { p ->
                    val scale = p.optDouble("scale", 1.0).toFloat()
                    if (scale <= 0f) null
                    else Pointer(p.optDouble("aspect", 4.0 / 3.0).toFloat(), scale)
                }
                val speed = o.optJSONObject("speed")?.let { s -> Speed(s.optDouble("x", 0.0).toFloat(), s.optDouble("y", 0.0).toFloat()) }
                    ?: Speed(0f, 0f, hidden = true).takeIf { o.opt("speed") == false }
                PortTouchLayout(controls, stick, aim, cue, o.optJSONObject("page")?.let(::pageOf), pointer, o.optBoolean("touch", false), o.optBoolean("own", false), speed)
            }.onFailure { Log.w("PortTouchLayout", "unreadable touch layout: ${it.message}") }.getOrNull()
        }
    }
}

/**
 * @param onButtons the held bits (exactly as the port asked for them) whenever they change.
 * @param showControls false while a real pad is in use: only the [PortTouchLayout.cue] shows.
 */
@Composable
internal fun PortTouchControls(
    layout: PortTouchLayout,
    skin: TouchSkin?,
    showControls: Boolean,
    fading: Boolean,
    onButtons: (Int) -> Unit,
    onStick: (Float, Float) -> Unit,
    onAim: (Float, Float) -> Unit,
    onGuide: () -> Unit,
    /** The host decides on this screen: the buttons are grey. Not the one that opens our menu. */
    watching: Boolean = false
) {
    Box(Modifier.fillMaxSize()) {
        layout.cue?.let { cue -> CueText(cue, if (showControls) cue.text else cue.padText) }
        if (showControls) {
            val menu = if (watching) layout.controls.filter { it.guide } else emptyList()
            Box(Modifier.fillMaxSize().greyed(watching)) { PortControls(if (menu.isEmpty()) layout else layout.copy(controls = layout.controls - menu.toSet()), skin, fading, onButtons, onStick, onAim, onGuide) }
            ExactTouch { menu.forEach { PortButton(it, skin, { _, _ -> }, onGuide, layout.own) } }
        }
        // A page stays while a real pad is in use: the port moves it with the pad.
        layout.page?.let { PortPage(it, layout, skin, showControls, onButtons) }
    }
}

/** A page the game shows instead of one of its screens, for example how it is played. It looks like the launcher's own pages of this game. */
@Composable
private fun PortPage(page: PortTouchLayout.Page, layout: PortTouchLayout, skin: TouchSkin?, touching: Boolean, onButtons: (Int) -> Unit) {
    val padWording = if (page.tab >= 0) page.tab == 1 else !touching
    val list = rememberLazyListState()
    // Every section is its title, then its rows.
    val rowItem = remember(page.sections) {
        val map = mutableListOf<Int>()
        var item = 0
        page.sections.forEach { sec -> item++; sec.rows.forEach { _ -> map += item++ } }
        map
    }
    LaunchedEffect(page.focus, rowItem) { rowItem.getOrNull(page.focus)?.let { list.animateScrollToItem(maxOf(0, it - 1)) } }
    key(layout) {
        var held by remember { mutableStateOf(0) }
        DisposableEffect(Unit) { onDispose { if (held != 0) onButtons(0) } }
        val set: (Int, Boolean) -> Unit = { bits, down ->
            val next = if (down) held or bits else held and bits.inv()
            if (next != held) { held = next; onButtons(next) }
        }
        // It covers the game: a finger never falls through to it.
        Stage(Modifier.background(Color.Black).pointerInput(Unit) { awaitEachGesture { awaitFirstDown(requireUnconsumed = false) } }) {
            val units = LocalUnits.current
            val look = LocalSkin.current
            val colours = look.skin.colours
            Column(Modifier.fillMaxSize().padding(start = units.left.dp, end = 64.dp)) {
                Row(Modifier.padding(top = 24.dp).fillMaxWidth().height(units.tall(72).dp), Arrangement.spacedBy(28.dp), Alignment.CenterVertically) {
                    Words(page.title, Modifier.weight(1f), Letter.PAGE, lines = 1)
                    page.tabs.forEachIndexed { i, tab -> PageButton(tab, null, set, on = (i == 1) == padWording) }
                    page.done?.let { PageButton(it, skin, set, on = false) }
                }
                LazyColumn(Modifier.fillMaxWidth().weight(1f), list, PaddingValues(top = 12.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    var index = 0
                    page.sections.forEach { sec ->
                        item { Words(sec.title, Modifier.padding(top = 14.dp), Letter.HEAD, lines = 2) }
                        sec.rows.forEach { row ->
                            val focused = index++ == page.focus
                            item {
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = 100.dp).drawBehind { drawRect(look.skin.colours.floor); if (focused) drawRect(colours.mark, style = Stroke(2 * density)) }.padding(horizontal = 28.dp, vertical = 14.dp),
                                    Arrangement.spacedBy(20.dp), Alignment.CenterVertically
                                ) {
                                    val picture = row.picture?.takeIf { skin?.has(it) == true }
                                    if (skin != null && picture != null) Box(skin.draw(Modifier.size(58.dp), picture) { false })
                                    Column(Modifier.weight(1f)) {
                                        Words(row.title, letter = Letter.STRONG, lines = 2)
                                        Words(if (padWording) row.padText else row.text)
                                    }
                                }
                            }
                        }
                    }
                    if (page.footer.isNotBlank()) item { Words(page.footer, Modifier.padding(top = 6.dp), ink = colours.dim) }
                }
            }
        }
    }
}

/** A button on such a page: pressed while the finger is down, like every button of the game. */
@Composable
private fun PageButton(b: PortTouchLayout.Button, skin: TouchSkin?, set: (Int, Boolean) -> Unit, on: Boolean) {
    var pressed by remember { mutableStateOf(false) }
    val picture = b.picture?.takeIf { skin?.has(it) == true }
    val high = LocalUnits.current.tall(72)
    val colours = LocalSkin.current.skin.colours
    Box(
        Modifier.height(high.dp).let { m -> if (picture != null) skin!!.draw(m.width((high * 88 / 48).dp), picture) { pressed } else m.widthIn(min = high.dp) }
            .drawBehind { if (picture == null && (on || pressed)) drawRect(colours.mark, Offset(0f, size.height - 3 * density), Size(size.width, 3 * density)) }
            .control(b, LocalTouchOff.current) {
                awaitEachGesture {
                    awaitFirstDown().consume()
                    pressed = true
                    set(b.bits, true)
                    try {
                        do {
                            val e = awaitPointerEvent()
                            e.changes.forEach { it.consume() }
                        } while (e.changes.any { it.pressed })
                    } finally {
                        pressed = false
                        set(b.bits, false)
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) { if (picture == null) Words(b.label, letter = if (on) Letter.TAB_ON else Letter.TAB, ink = if (on) colours.ink else colours.dim, lines = 1) }
}

@Composable
private fun PortControls(
    layout: PortTouchLayout,
    skin: TouchSkin?,
    fading: Boolean,
    onButtons: (Int) -> Unit,
    onStick: (Float, Float) -> Unit,
    onAim: (Float, Float) -> Unit,
    onGuide: () -> Unit
) {
    run {
        // A new layout starts with nothing held: a control that disappears under a finger
        // must not stay pressed in the game.
        key(layout) {
            var held by remember { mutableStateOf(0) }
            DisposableEffect(Unit) { onDispose { onButtons(0); onStick(0f, 0f); onAim(0f, 0f) } }
            val set: (Int, Boolean) -> Unit = { bits, down ->
                val next = if (down) held or bits else held and bits.inv()
                if (next != held) { held = next; onButtons(next) }
            }
            ExactTouch { Box(Modifier.fillMaxSize().alpha(if (fading) 0.35f else 1f)) {
                layout.pointer?.let { ptr ->
                    Box(
                        Modifier.fillMaxSize().control(ptr, LocalTouchOff.current) {
                            fun mapPoint(px: Float, py: Float): Pair<Float, Float> {
                                val w = size.width.toFloat().coerceAtLeast(1f)
                                val h = size.height.toFloat().coerceAtLeast(1f)
                                val aspect = ptr.aspect.coerceIn(4f / 3f, 3f)
                                val gameH = minOf(h, w / aspect)
                                val gameW = gameH * (4f / 3f)
                                val left = (w - gameW) * 0.5f
                                val top = (h - gameH) * 0.5f
                                val mx = ((px - left) / gameW * 2f - 1f).coerceIn(-1f, 1f) * ptr.scale
                                val my = ((py - top) / gameH * 2f - 1f).coerceIn(-1f, 1f) * ptr.scale
                                return mx to -my
                            }
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = true)
                                down.consume()
                                val id = down.id
                                val (sx, sy) = mapPoint(down.position.x, down.position.y)
                                set(TouchBits.R1, true)
                                onAim(sx, sy)
                                try {
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == id } ?: break
                                        change.consume()
                                        if (!change.pressed) break
                                        val (mx, my) = mapPoint(change.position.x, change.position.y)
                                        onAim(mx, my)
                                    }
                                } finally {
                                    set(TouchBits.R1, false)
                                    onAim(0f, 0f)
                                }
                            }
                        }
                    )
                }
                layout.stick?.let { s ->
                    TouchStick(onStick, s.w.dp, s.knob.dp, Modifier.offset(s.x.dp, s.y.dp).alpha(if (s.pale) PALE else 1f), skin)
                }
                if (layout.pointer == null) {
                    layout.aim?.let { s ->
                        TouchStick(onAim, s.w.dp, s.knob.dp, Modifier.offset(s.x.dp, s.y.dp).alpha(if (s.pale) PALE else 1f), skin)
                    }
                }
                layout.controls.forEach { c -> PortButton(c, skin, set, onGuide, layout.own) }
            } }
        }
    }
}

/**
 * A finger counts exactly where a button is drawn. By itself Compose makes everything under 48 dp bigger for fingers, which is right for a
 * menu. In a game the finger beside a button is meant for the game.
 */
@Composable
private fun ExactTouch(content: @Composable () -> Unit) {
    val usual = LocalViewConfiguration.current
    val exact = remember(usual) { object : ViewConfiguration by usual { override val minimumTouchTargetSize = DpSize.Zero } }
    CompositionLocalProvider(LocalViewConfiguration provides exact, content = content)
}

@Composable
private fun PortButton(c: PortTouchLayout.Control, skin: TouchSkin?, set: (Int, Boolean) -> Unit, onGuide: () -> Unit, /** The game has drawn it already. */ drawn: Boolean = false) {
    var pressed by remember { mutableStateOf(false) }
    val picture = c.picture?.takeIf { skin?.has(it) == true }
    val shape = RoundedCornerShape(minOf(c.w, c.h).dp * 0.3f)
    Box(
        Modifier.offset(c.x.dp, c.y.dp).size(c.w.dp, c.h.dp).alpha(if (c.pale) PALE else 1f)
            .let { m ->
                if (drawn) m
                else if (skin != null && picture != null) skin.draw(m, picture) { pressed }
                else m.background(if (pressed) Color(0x99FFFFFF) else Color(0x99000000), shape)
                    .border(1.5.dp, Color(0x80FFFFFF), shape)
            }
            // Beside a round one the finger is beside it, also inside the square around it.
            .clip(if (drawn) RectangleShape else if (picture == null) shape else if (skin!!.round(picture)) CircleShape else RectangleShape)
            .control(c, LocalTouchOff.current && !c.guide) {
                awaitEachGesture {
                    awaitFirstDown().consume()
                    pressed = true
                    if (!c.guide) set(c.bits, true)
                    try {
                        do {
                            val e = awaitPointerEvent()
                            e.changes.forEach { it.consume() }
                        } while (e.changes.any { it.pressed })
                    } finally {
                        pressed = false
                        if (!c.guide) set(c.bits, false)
                    }
                    if (c.guide) onGuide()
                }
            },
        contentAlignment = Alignment.Center
    ) {
        if (!drawn && picture == null && c.label.isNotBlank()) BasicText(c.label,
            style = TextStyle(Color.White, 13.sp, FontWeight.Bold, fontFamily = HouseLetters, textAlign = TextAlign.Center, shadow = Shadow(Color.Black, blurRadius = 4f)))
    }
}

/** A short instruction from the game, for example how to win a timed button prompt. The game says where, in dp. */
@Composable
private fun CueText(cue: PortTouchLayout.Cue, text: String) = Stage(bars = false) {
    val k = LocalUnits.current.scale
    val look = LocalSkin.current
    Box(Modifier.offset((cue.x / k).dp, (cue.y / k).dp).size((cue.w / k).dp, (cue.h / k).dp), contentAlignment = Alignment.Center) {
        Words(text, Modifier.drawBehind { drawRect(look.skin.colours.floor); drawRect(look.skin.colours.mark, style = Stroke(2 * density)) }.padding(horizontal = 30.dp, vertical = 14.dp), Letter.STRONG, align = TextAlign.Center)
    }
}

/** What the player hid, while they move the buttons. */
private const val PALE = 0.35f
