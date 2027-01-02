// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.runner

/** Why a game did not start: one sentence for the player, and the exact words for whoever fixes it. [memory]: it says itself that there is too little. */
class StartProblem(val text: String, val details: String, val memory: Boolean = false) {
    companion object {
        /** [status] is what the native host answered, with or without its "ERROR: ". */
        fun of(status: String): StartProblem {
            val all = status.removePrefix("ERROR:").trim()
            // A game says it in a sentence, and on the next line what exactly it was.
            val s = all.substringBefore('\n')
            val text = when {
                "disc data" in s -> "Its data was changed after it was read. Remove it in Settings, Advanced, then add your disc or your copy again."
                s.startsWith("Not started:") -> s.removePrefix("Not started:").trim().replaceFirstChar { it.uppercase() }.let { if (it.endsWith(".")) it else "$it." }
                "still mounted" in s -> "Another game is still closing. Wait a moment and start it again."
                "save directory" in s -> "There is no room for its saves. Free some storage and start it again."
                "whose games may run" in s -> "The launcher did not check this game. Start it from the launcher."
                "missing file" in s -> "A part of the game is missing. Get it again from Updates."
                "native host" in s -> "This launcher can't run games on this phone."
                else -> "The game itself could not start."
            }
            return StartProblem(text, all.removePrefix("$s\n"), "too little free memory" in s)
        }
    }
}
