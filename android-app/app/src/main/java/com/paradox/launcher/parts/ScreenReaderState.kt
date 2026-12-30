// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.parts

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.mutableStateOf

/**
 * Whether a screen reader (spoken or braille feedback, or touch exploration) is running.
 *
 * Many handhelds keep a vendor accessibility service on at all times (Retroid's game assistant,
 * for one) only to watch which app is in front. Compose then builds and sends accessibility
 * events for every focus move, which cost about a fifth of the UI thread on a Snapdragon 865. The launcher
 * keeps its full semantics tree only while a real screen reader needs it.
 */
class ScreenReaderState(context: Context) {
    private val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
    val active = mutableStateOf(compute())

    private val stateListener = AccessibilityManager.AccessibilityStateChangeListener { refresh() }
    private val touchListener = AccessibilityManager.TouchExplorationStateChangeListener { refresh() }

    init {
        am.addAccessibilityStateChangeListener(stateListener)
        am.addTouchExplorationStateChangeListener(touchListener)
    }

    fun refresh() { active.value = compute() }

    fun release() {
        am.removeAccessibilityStateChangeListener(stateListener)
        am.removeTouchExplorationStateChangeListener(touchListener)
    }

    private fun compute(): Boolean {
        if (!am.isEnabled) return false
        if (am.isTouchExplorationEnabled) return true
        val readers = AccessibilityServiceInfo.FEEDBACK_SPOKEN or AccessibilityServiceInfo.FEEDBACK_BRAILLE
        return am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { it.feedbackType and readers != 0 }
    }
}
