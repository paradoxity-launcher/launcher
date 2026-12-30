// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.runner

import android.app.Activity
import android.os.Build
import android.os.PerformanceHintManager
import com.paradox.launcher.model.PowerProfile

/** What one power mode asks of the phone. */
data class Power(val turbo: Boolean, val steady: Boolean, val hints: Boolean, val saving: Boolean) {
    companion object {
        fun of(p: PowerProfile) = Power(p.gpuTurbo, p.sustained, p.adpf, p.preferEfficiency)
    }
}

/**
 * Clocks and frame pacing for the running game: the GPU's top clock, Android's steady-speed mode
 * and a performance-hint session (API 31+) for the game's thread. The mode can change while the
 * game runs. All calls come from the main thread, except [gameThread].
 */
class PowerControl(private val activity: Activity, private val fps: Int, private var mode: Power) {
    /** The game is mounted: before that there is nothing to speed up. */
    var running = false
    private var front = false
    private var thread = 0
    private var session: Any? = null

    /** Picks the screen's refresh rate and the steady-speed mode. */
    fun prepare() {
        runCatching { activity.window.setSustainedPerformanceMode(mode.steady) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) runCatching {
            val lp = activity.window.attributes
            lp.preferredDisplayModeId = activity.display?.supportedModes?.minByOrNull { kotlin.math.abs(it.refreshRate - fps) }?.modeId ?: 0
            activity.window.attributes = lp
        }
    }

    fun use(next: Power) {
        if (next == mode) return
        mode = next
        runCatching { activity.window.setSustainedPerformanceMode(mode.steady) }
        if (running && front) NativePortBridge.setGpuTurbo(mode.turbo)
        if (thread != 0) openSession()
    }

    /** The thread the game draws from. */
    fun gameThread(tid: Int) { thread = tid; openSession() }

    @Synchronized private fun openSession() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        runCatching { (session as? PerformanceHintManager.Session)?.close() }
        session = null
        if (!mode.hints) return
        runCatching {
            val manager = activity.getSystemService(PerformanceHintManager::class.java) ?: return
            session = manager.createHintSession(intArrayOf(thread), 1_000_000_000L / fps.coerceIn(15, 240))
            // Session.setPreferPowerEfficiency (API 35), looked up at runtime so the app still compiles against SDK 34.
            if (mode.saving && Build.VERSION.SDK_INT >= 35) session?.let { s ->
                runCatching { s.javaClass.getMethod("setPreferPowerEfficiency", Boolean::class.javaPrimitiveType).invoke(s, true) }
            }
        }
    }

    /** Average frame time over the last look. [workNs]: what the game says it needed itself (SDK v6), which is the better number. */
    fun worked(frames: Long, windowMs: Long, workNs: Long) {
        if (frames <= 0 || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val s = session as? PerformanceHintManager.Session ?: return
        runCatching { s.reportActualWorkDuration(if (workNs > 0) workNs else windowMs * 1_000_000L / frames) }
    }

    fun resume() {
        front = true
        // Mounting already turned turbo on for the first resume; this restores it after a pause.
        if (running && mode.turbo) NativePortBridge.setGpuTurbo(true)
    }

    /** The GPU's top clock is device-wide and outlives this process: never leave it on behind the game. */
    fun pause() {
        front = false
        if (running) NativePortBridge.setGpuTurbo(false)
    }
}
