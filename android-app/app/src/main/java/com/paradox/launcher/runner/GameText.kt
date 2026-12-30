// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.runner

import com.paradox.launcher.keyboard.TextKind
import com.paradox.launcher.keyboard.TextRequest

/** Turns what a game asks for into what the keyboard understands. A game can ask for nonsense; the player never sees it. */
object GameText {
    private const val LONGEST = 200

    fun request(kind: Int, max: Int, title: String, text: String, hint: String, done: String): TextRequest {
        val type = when (kind) { 1 -> TextKind.NAME; 2 -> TextKind.NUMBER; else -> TextKind.ANY }
        fun line(s: String, most: Int) = s.filter { !it.isISOControl() }.trim().take(most)
        return TextRequest(
            title = line(title, 40).ifEmpty { "Text" }, text = text.filter(type::allows), max = if (max in 1..LONGEST) max else if (max > LONGEST) LONGEST else 32,
            kind = type, hint = line(hint, 60), done = line(done, 14).ifEmpty { "Done" }
        )
    }
}
