// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import android.app.Application
import java.util.Locale

/**
 * Runs in both processes (launcher and :port_runner). The app is English-only, so numbers,
 * sizes and times are formatted in English too: on a phone set to Arabic, String.format
 * would otherwise mix Arabic-Indic digits into English text ("MB ١٤"). The layout is kept
 * left-to-right by android:supportsRtl="false": a mirrored layout put the game's touch
 * controls on the wrong sides of the screen.
 */
class ParadoxApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Locale.setDefault(Locale.Category.FORMAT, Locale.US)
    }
}
