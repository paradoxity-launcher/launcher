// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.keyboard

import android.content.SharedPreferences

/** Remembers in [store]. The place is kept per [owner]: the launcher, or one game. */
class PrefsKeyboardMemory(private val store: SharedPreferences, private val owner: String, private val first: KeyLayout = KeyLayout.QWERTY) : KeyboardMemory {
    override var layout: KeyLayout
        get() = runCatching { KeyLayout.valueOf(store.getString("layout", first.name)!!) }.getOrDefault(first)
        set(v) = store.edit().putString("layout", v.name).apply()
    override var place: Pair<Float, Float>
        get() = store.getFloat("x:$owner", 0.5f) to store.getFloat("y:$owner", 1f)
        set(v) = store.edit().putFloat("x:$owner", v.first).putFloat("y:$owner", v.second).apply()
}
