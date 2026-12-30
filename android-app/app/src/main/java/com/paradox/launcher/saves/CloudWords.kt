// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.saves

import com.paradox.launcher.home.HomeLine
import com.paradox.launcher.model.momentOf

/** What the launcher says about the saves of a game. The same sentence on its page, in its window and in its settings. */
object CloudWords {
    const val NAME = "Saves"

    /** The picture in two words. */
    fun short(s: CloudState): String = if (s.elsewhere > 0) "Open elsewhere" else when (s.mark) {
        CloudMark.NOTHING -> "None yet"
        CloudMark.HERE -> "On this device"
        CloudMark.SAVED -> "In the cloud"
        CloudMark.MOVING -> "On its way"
        CloudMark.WAITS -> "Waiting"
        CloudMark.ASKS -> "Choose one"
    }

    fun line(s: CloudState): HomeLine = if (s.elsewhere > 0) HomeLine("Still open on another device.", "Its last save isn't in the cloud yet.") else when (s.mark) {
        CloudMark.NOTHING -> HomeLine("Nothing saved yet.", s.why)
        CloudMark.HERE -> HomeLine("Saved on this device.", s.why)
        CloudMark.SAVED -> HomeLine("Saved in the cloud.", if (s.at > 0) momentOf(s.at) + "." else "")
        CloudMark.MOVING -> HomeLine(s.why.ifEmpty { "On its way." })
        CloudMark.WAITS -> HomeLine("Not in the cloud yet.", s.why.ifEmpty { "It goes up by itself when there is a connection." })
        CloudMark.ASKS -> HomeLine("There are two different saves.", "Choose the one you go on with.")
    }

    fun whole(s: CloudState): String = line(s).let { "${it.first} ${it.then}".trim() }
}
