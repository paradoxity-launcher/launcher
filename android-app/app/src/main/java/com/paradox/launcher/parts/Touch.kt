// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.parts

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.invisibleToUser
import com.paradox.launcher.shell.LocalCalm

/** A finger on a part: it shows at once that it is pressed, and lifting the finger does it. A long press asks for its options. */
class Finger internal constructor(val source: MutableInteractionSource, held: State<Boolean>, internal val awake: Boolean) {
    val down: Boolean by held
}

/** False around something that is kept ready behind the screen, or that just leaves: no finger can press it. */
val LocalAwake = compositionLocalOf { true }

@Composable
fun rememberFinger(): Finger {
    val source = remember { MutableInteractionSource() }
    val held = source.collectIsPressedAsState()
    val awake = LocalAwake.current
    return remember(source, awake) { Finger(source, held, awake) }
}

@OptIn(ExperimentalFoundationApi::class)
fun Modifier.tap(finger: Finger, press: (() -> Unit)?, hold: (() -> Unit)? = null, role: Role = Role.Button): Modifier =
    if (press == null || !finger.awake) this else combinedClickable(finger.source, indication = null, role = role, onLongClick = hold, onClick = press)

/** Something that stands [behind] is drawn, but it can't be pressed, and nobody who listens to the screen hears it. Nothing in it wakes up again by itself. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun Behind(behind: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) =
    Box(if (behind) modifier.clearAndSetSemantics { invisibleToUser() } else modifier) { CompositionLocalProvider(LocalAwake provides (LocalAwake.current && !behind), content = content) }

/** How everything arrives: quickly, and softly at the end. */
internal val Arrive = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)

/** 0 to 1 while [on] is true. It is read when the part is drawn, so nothing is laid out again. */
@Composable
internal fun fading(on: Boolean, ms: Int): State<Float> =
    animateFloatAsState(if (on) 1f else 0f, if (LocalCalm.current) snap() else tween(ms, easing = Arrive), label = "on")

/** The keys of a keyboard are smaller than a finger, as on every phone held sideways. The checking tool asks less of them. */
val SmallOnPurpose = SemanticsPropertyKey<Boolean>("SmallOnPurpose")
internal var SemanticsPropertyReceiver.smallOnPurpose by SmallOnPurpose
