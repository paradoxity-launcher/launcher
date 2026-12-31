// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.runner

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.paradox.launcher.account.PlayerProfile
import com.paradox.launcher.feel.Feel
import com.paradox.launcher.ingame.GameMenu
import com.paradox.launcher.keyboard.KeyboardController
import com.paradox.launcher.keyboard.KeyboardWindow
import com.paradox.launcher.parts.Act
import com.paradox.launcher.parts.Behind
import com.paradox.launcher.parts.Hands
import com.paradox.launcher.parts.Hint
import com.paradox.launcher.parts.Letter
import com.paradox.launcher.parts.Loading
import com.paradox.launcher.parts.LocalHands
import com.paradox.launcher.parts.Sign
import com.paradox.launcher.parts.Words
import com.paradox.launcher.parts.rememberFinger
import com.paradox.launcher.parts.signOf
import com.paradox.launcher.parts.tap
import com.paradox.launcher.places.Lists
import com.paradox.launcher.sheet.SheetController
import com.paradox.launcher.shell.Hailing
import com.paradox.launcher.shell.LocalCalm
import com.paradox.launcher.shell.LocalUnits
import com.paradox.launcher.shell.Message
import com.paradox.launcher.shell.NewsAt
import com.paradox.launcher.shell.Said
import com.paradox.launcher.shell.Stage
import com.paradox.launcher.shell.WhatButtonsDo
import com.paradox.launcher.shell.besides
import com.paradox.launcher.skin.LocalSkin
import com.paradox.launcher.skin.Look
import com.paradox.launcher.social.Hailed
import com.paradox.launcher.ui.theme.ParadoxTokens.House
import kotlinx.coroutines.delay

/** What stands over a running game, for its picture. The game's activity writes it, nothing in here decides anything. */
@Stable
class OverGame(val title: String, val feel: Feel, val lists: SheetController, val keyboard: KeyboardController) {
    /** What the game wears. */
    var look: Look by mutableStateOf(Look.HOUSE)
    /** Null until the pack's own settings are read, a few milliseconds after the start. */
    var menu: GameMenu? by mutableStateOf(null)
    /** The game has shown a picture, and a visitor is in it. Until then its loading picture stands here. */
    var playing: Boolean by mutableStateOf(false)
    var online: OnlineView by mutableStateOf(OnlineView())
    /** The player wants to see the pictures per second. */
    var counter: Boolean by mutableStateOf(false)
    var fps: Int by mutableIntStateOf(0)
    /** Fingers play, and none of the game's own buttons opens the menu. */
    var handle: Boolean by mutableStateOf(false)
    /** How a finger opens the menu, and whether a controller needs four buttons for it. */
    var way: Way by mutableStateOf(Way.HANDLE)
    var four: Boolean by mutableStateOf(false)
    /** An answer to the last press. */
    var said: Said? by mutableStateOf(null)
    /** How far the loading is, 0 to 1. It is asked while the loading picture stands there. */
    var loads: () -> Float = { 0f }
    /** What is loading, in the game's own words. Empty while it starts. */
    var words: String by mutableStateOf("")
    /** Somebody could play already: what loads now is something in the game. */
    var began: Boolean by mutableStateOf(false)
    /** Where the running game has room for the number, when it says so. */
    internal var speed: PortTouchLayout.Speed? by mutableStateOf(null)
    /** Back on the loading picture. */
    var stop: () -> Unit = {}

    enum class Way(val words: String) {
        HANDLE("The handle at the edge opens the menu"), BUTTON("The menu button is among the touch buttons"), BACK("Android's Back opens the menu")
    }
}

/** [now] once it has stayed the same for a moment: what is only there for a blink doesn't flicker. */
@Composable
internal fun <T> settled(now: T, first: T, wait: Long = 250): T {
    var shown by remember { mutableStateOf(first) }
    LaunchedEffect(now) { delay(250); if (wait > 250) { shown = first; delay(wait - 250) }; shown = now }
    return shown
}

/** Everything of ours over the game's picture, from below: loading, the counter, the menu and its lists, the keyboard, and what comes in. */
@Composable
fun OverGameView(o: OverGame, hands: Hands, calm: Boolean) = CompositionLocalProvider(LocalHands provides hands, LocalCalm provides calm, LocalSkin provides o.look) {
    Stage(bars = false) {
        val menu = o.menu
        val open = menu?.open == true
        val lists = o.lists.state.collectAsState().value.isNotEmpty()
        val typing = o.keyboard.open
        val screen = settled(o.online.screen, false)
        val line = settled(o.online.line, "", if (o.online.later) 4_000 else 250)
        var inTheWay by remember { mutableStateOf(false) }

        LoadingPicture(o, lists)
        if (o.playing && !open) {
            if (o.counter && o.speed?.hidden != true && !(inTheWay || o.said != null && o.look.skin.counter == null)) Counter(o.fps, o.speed)
            if (o.handle && !typing) Handle(Modifier.align(Alignment.CenterEnd)) { menu?.open() }
        }
        if (menu != null && open) Behind(lists || typing, Modifier.fillMaxSize()) {
            for (place in menu.places.seen) key(place.name) {
                val top = place === menu.places.top
                Behind(!top, Modifier.fillMaxSize()) { place.Draw() }
                if (top && !lists && !typing) Box(Modifier.fillMaxSize(), Alignment.BottomEnd) { WhatButtonsDo(place.hints, bright = place.bright, release = place::released, press = menu::act) }
            }
        }
        Behind(typing, Modifier.fillMaxSize()) { Box(Modifier.fillMaxSize()) { Lists(o.lists, o.look, menu?.players?.shown, quiet = typing) } }
        if (typing) KeyboardWindow(o.keyboard)

        LaunchedEffect(o.said) { o.said?.let { delay(it.showMs); o.said = null } }
        Message(o.said, besides(o.lists), middle = !open, dismiss = if (open) ({ o.said = null }) else null)
        if (menu == null) return@Stage
        val cover = o.online.cover
        val stays = when {
            open -> null
            cover != null -> Hailed(o.online.with, title = "Joining @${o.online.with}", text = if (o.online.percent < 0) cover else "$cover, ${o.online.percent}%")
            !o.playing || line.isEmpty() -> null
            else -> Hailed(o.online.with, title = line)
        }
        LaunchedEffect(menu, stays) { menu.hails.stay(stays) }
        Hailing(
            menu.hails, o.feel, if (open) NewsAt.RIGHT else if (screen && o.playing) NewsAt.LEFT else NewsAt.MIDDLE, besides(o.lists),
            may = o.playing || cover != null, lower = o.said != null, look = { o.look }, mark = { who -> menu.network.state.value.person(who)?.mark ?: PlayerProfile(who).mark },
            press = if (open && !lists && !typing) menu::friends else null, asked = { menu.asked = it }, inTheWay = { inTheWay = it }
        )
    }
}

/** From the press on Play to the game's first picture, and whenever the game says that it loads something long: its own loading picture, and how to come to the menu later. */
@Composable
private fun BoxScope.LoadingPicture(o: OverGame, lists: Boolean) {
    val calm = LocalCalm.current
    val seen = remember { Animatable(if (o.playing) 0f else 1f) }
    var there by remember { mutableStateOf(!o.playing) }
    LaunchedEffect(o.playing) {
        if (!o.playing) { there = true; seen.snapTo(1f) } else { if (!calm) seen.animateTo(0f, tween(240)); there = false }
    }
    if (!there) return
    var part by remember { mutableFloatStateOf(o.loads()) }
    LaunchedEffect(o.playing) { while (!o.playing) { part = o.loads(); delay(120) } }
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = seen.value }) {
        Loading(o.title, { part }, Modifier.fillMaxSize())
        if (lists || o.playing) return@Box
        val hands = LocalHands.current
        Row(
            Modifier.align(Alignment.BottomStart).drawBehind {
                val soft = 120 * density
                drawRect(Brush.horizontalGradient(0f to Color.Black.copy(alpha = 0.72f), 1f - soft / size.width.coerceAtLeast(soft) to Color.Black.copy(alpha = 0.72f), 1f to Color.Transparent))
            }.padding(start = House.edgeSize.dp, end = 120.dp, bottom = 12.dp).height(LocalUnits.current.tall(80).dp),
            Arrangement.spacedBy(12.dp), Alignment.CenterVertically
        ) {
            if (o.began) Words(o.words.ifEmpty { "Loading" }, lines = 1)
            else if (hands.touch) Words(o.way.words, lines = 1) else {
                listOfNotNull(Act.TAB_LEFT.takeIf { o.four }, Act.TAB_RIGHT.takeIf { o.four }, Act.SELECT, Act.OPTIONS).mapNotNull { signOf(it, hands.set) }.forEachIndexed { i, sign ->
                    if (i > 0) Words("+", ink = LocalSkin.current.skin.colours.dim)
                    Sign(sign)
                }
                Words("Menu while you play", lines = 1)
            }
        }
        WhatButtonsDo(listOf(Hint(Act.BACK, "Back")), Modifier.align(Alignment.BottomEnd), bright = true) { o.stop() }
    }
}

/** Pictures per second, small and in the middle of the top edge: there games have the least. A look names a corner, and the running game a free place ([at]). */
@Composable
private fun BoxScope.Counter(fps: Int, at: PortTouchLayout.Speed?) {
    val corner = LocalSkin.current.skin.counter
    val scale = LocalUnits.current.scale
    val place = if (at != null) Modifier.align(Alignment.TopStart).layout { it, room ->
        val p = it.measure(room.copy(minWidth = 0, minHeight = 0))
        layout(p.width, p.height) { p.place((at.x / scale).dp.roundToPx(), (at.y / scale).dp.roundToPx() - p.height / 2) }
    } else Modifier.align(when (corner) { "left" -> Alignment.TopStart; "right" -> Alignment.TopEnd; else -> Alignment.TopCenter }).padding(horizontal = 24.dp, vertical = 10.dp)
    Words(if (fps > 0) "$fps" else "\u2013",
        place.background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 12.dp, vertical = 4.dp),
        Letter.STRONG, ink = Color.White, lines = 1)
}

/** Opens the menu where the game's own touch buttons have none for it. */
@Composable
private fun Handle(modifier: Modifier, press: () -> Unit) {
    val finger = rememberFinger()
    val units = LocalUnits.current
    Box(modifier.size(units.tall(84).dp, units.tall(120).dp).tap(finger, press).semantics { contentDescription = "Menu" }, Alignment.CenterEnd) {
        Box(Modifier.size(36.dp, 100.dp).drawBehind {
            drawRoundRect(Color.Black.copy(alpha = if (finger.down) 0.8f else 0.55f), size = size.copy(width = size.width + 12 * density), cornerRadius = CornerRadius(12 * density))
            for (i in -1..1) drawRect(Color.White.copy(alpha = 0.85f), Offset(size.width / 2 - 9 * density, size.height / 2 + (i * 8 - 1.5f) * density), Size(18 * density, 3 * density))
        })
    }
}
