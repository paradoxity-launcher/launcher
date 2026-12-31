// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import com.paradox.launcher.ParadoxUiState
import com.paradox.launcher.ParadoxViewModel
import com.paradox.launcher.account.PlayerProfile
import com.paradox.launcher.keyboard.KeyboardWindow
import com.paradox.launcher.parts.Act
import com.paradox.launcher.parts.Behind
import com.paradox.launcher.parts.Hands
import com.paradox.launcher.parts.Hint
import com.paradox.launcher.parts.Hints
import com.paradox.launcher.parts.Loading
import com.paradox.launcher.parts.LocalHands
import com.paradox.launcher.parts.fading
import com.paradox.launcher.places.Lists
import com.paradox.launcher.skin.LocalSkin
import com.paradox.launcher.skin.Look
import com.paradox.launcher.skin.SignSet
import com.paradox.launcher.ui.theme.ParadoxTokens.House
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/** The launcher on the screen: the place that is open, the list over it, and what comes in from outside. */
@Composable
fun ShellView(shell: Shell, st: ParadoxUiState, vm: ParadoxViewModel) {
    val view = LocalView.current
    DisposableEffect(shell, view) { shell.hand(view); onDispose { shell.hand(null) } }
    val hands = remember(st.settings.glyphStyle, st.touchMode, st.padShapes) { Hands(SignSet.of(st.settings.glyphStyle), st.touchMode, st.padShapes) }
    val lists = vm.sheets.state.collectAsState().value.isNotEmpty()
    val typing = vm.keyboard.open
    SideEffect { shell.home.covered = lists || typing || shell.places.top !== shell.home; shell.home.message = (st.statusBanner ?: st.progressBanner) != null }
    // Something new is shown by itself once, on Home and never over something the player is doing.
    val quiet = shell.start == null && shell.places.top === shell.home && !lists && !typing && st.controllerCheck == null && st.discBuild == null
    val still = quiet && !shell.home.moving && vm.inFront
    LaunchedEffect(st.newsWaiting, still) { if (st.newsWaiting && still) { delay(NEWS_AFTER); shell.news(unasked = true) } }

    CompositionLocalProvider(LocalHands provides hands, LocalCalm provides vm.reduceMotion(st), LocalRoom provides if (st.settings.oledPureBlack) Color.Black else House.room) {
        Stage(Modifier.background(Color.Black)) {
            Behind(lists || typing, Modifier.fillMaxSize()) {
                for (place in shell.places.seen) key(place.name) {
                    // A window lies over a page. The page stays where it is, but the buttons and their words belong to the window.
                    val top = place === shell.places.top
                    CompositionLocalProvider(LocalSkin provides place.look) {
                        Behind(!top, Modifier.fillMaxSize()) { place.Draw() }
                        if (top && place.hints.isNotEmpty() && !lists && !typing) Box(Modifier.fillMaxSize(), Alignment.BottomEnd) { WhatButtonsDo(place.hints, bright = place.bright) { act -> shell.act(act) } }
                    }
                }
            }
            Behind(typing, Modifier.fillMaxSize()) { Box(Modifier.fillMaxSize()) { Lists(vm.sheets, shell.places.top.look, st, quiet = typing) } }
            if (typing) CompositionLocalProvider(LocalSkin provides shell.places.top.look) { KeyboardWindow(vm.keyboard) }
            CompositionLocalProvider(LocalSkin provides shell.places.top.look) { News(shell, st, vm) }
            shell.start?.let { StartPicture(it) }
            shell.going?.let { Going(it.title, shell.goesIn) }
        }
    }
}

/** From the press on Play until the game's own window is there: the same picture that window begins with. Nothing can be pressed meanwhile. */
@Composable
private fun Going(title: String, look: Look) {
    var on by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { on = true }
    val seen by fading(on, 220)
    CompositionLocalProvider(LocalSkin provides look) {
        Loading(title, { 0f }, Modifier.graphicsLayer { alpha = seen }.pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() } } })
    }
}

/** So long somebody has looked at Home before the window with the news opens by itself. */
private const val NEWS_AFTER = 1500L

/** The line at the lower right. [bright]: over a picture nobody knows, it brings a dark ground that reaches the corner of the screen. */
@Composable
internal fun WhatButtonsDo(hints: List<Hint>, modifier: Modifier = Modifier, bright: Boolean = false, release: (Act) -> Unit = {}, press: (Act) -> Unit) {
    val touch = LocalHands.current.touch
    Hints(hints, press, modifier, bright, end = if (touch) 34 else 64, low = if (touch) 6 else 12, release = release)
}

/** What comes in from outside, at the upper right: an answer to the last press, and news from people. It leaves by itself, and never stands where the buttons are or on an open list. */
@Composable
private fun BoxScope.News(shell: Shell, st: ParadoxUiState, vm: ParadoxViewModel) {
    val words = st.statusBanner ?: st.progressBanner
    val side = besides(vm.sheets)
    Message(words?.let { Said(it) }, side, dismiss = if (st.statusBanner != null) vm::dismissBanner else null)
    // Nobody can read it behind the start picture, and a question about the controller goes first. An open list and the keyboard have the buttons.
    Hailing(
        vm.people.hails, shell.feel, NewsAt.RIGHT, side, may = shell.start == null && !st.asleep && st.controllerCheck == null, lower = words != null,
        look = shell::lookOf, mark = { who -> st.social.person(who)?.mark ?: PlayerProfile(who).mark },
        press = if (vm.sheets.state.collectAsState().value.isNotEmpty() || vm.keyboard.open) null else shell::friends, asked = { shell.asked = it }
    )
}
