// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.runner

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build

/**
 * To save power Wi-Fi sleeps for a moment again and again, and whatever arrives meanwhile waits, up to a tenth of a second and more.
 * While two play together it stays awake: every press of the friend is needed at once. Android gives it back by itself when the game isn't in front.
 */
class QuickWifi(context: Context) {
    private val lock by lazy {
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else @Suppress("DEPRECATION") WifiManager.WIFI_MODE_FULL_HIGH_PERF
        runCatching { context.applicationContext.getSystemService(WifiManager::class.java)?.createWifiLock(mode, "paradox:together")?.apply { setReferenceCounted(false) } }.getOrNull()
    }
    private var on = false

    fun hold(now: Boolean) {
        if (now == on) return
        on = now
        runCatching { lock?.run { if (now) acquire() else release() } }
    }
}
