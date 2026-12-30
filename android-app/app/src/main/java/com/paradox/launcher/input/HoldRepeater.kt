// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.input

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.paradox.launcher.ui.theme.ParadoxTokens.Motion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Hold-to-fast-forward. The first press steps once; holding repeats after [initialMs], then every
 * repeat comes sooner (×0.8) down to 70 ms. System key repeats are ignored, so the cadence is
 * the same on every pad. [speed] (steps/s) drives the FF/REW OSD, cover lean and tape band.
 */
@Stable
class HoldRepeater(private val scope: CoroutineScope) {
    var speed by mutableFloatStateOf(0f)
        private set
    var dir by mutableIntStateOf(0)
        private set
    private var job: Job? = null
    private var heldKey = -1

    val fast: Boolean get() = speed >= 1000f / Motion.holdFastBelowMs

    fun press(keyCode: Int, initialMs: Int = Motion.holdInitialMs, direction: Int = 0, pace: (Long) -> Long = ::nextInterval, step: () -> Unit) {
        if (heldKey == keyCode && job?.isActive == true) return
        release()
        heldKey = keyCode
        dir = direction
        step()
        job = scope.launch {
            var interval = initialMs.toLong()
            delay(interval)
            // [pace] says how long the next wait is, from the last one.
            while (isActive) {
                step()
                speed = 1000f / interval
                interval = pace(interval)
                delay(interval)
            }
        }
    }

    fun release(keyCode: Int? = null) {
        if (keyCode != null && keyCode != heldKey) return
        job?.cancel()
        job = null
        heldKey = -1
        speed = 0f
        dir = 0
    }

    companion object {
        fun nextInterval(ms: Long): Long = maxOf(Motion.holdMinMs.toLong(), (ms * Motion.holdFactor).toLong())
    }
}
