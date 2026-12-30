// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.shell

import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.paradox.launcher.BuildConfig

/** How long the start takes, piece by piece, as one line in Android's log. Only in developer builds and in trial builds, which can be as fast as the players'. */
object StartClock {
    private const val TAG = "ParadoxStart"
    private val ON = BuildConfig.DEBUG || BuildConfig.TRIAL
    private val said = StringBuilder()

    /** [what] is done now. From any thread. */
    fun note(what: String) {
        if (ON) synchronized(said) { said.append(what).append(' ').append(SystemClock.uptimeMillis() - Process.getStartUptimeMillis()).append(", ") }
    }

    fun tell(more: String) {
        if (ON) Log.d(TAG, synchronized(said) { "Milliseconds since the app began: $said$more".also { said.clear() } })
    }
}
