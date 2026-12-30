// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.skin

import com.paradox.launcher.model.ButtonGlyphStyle
import com.paradox.launcher.saves.CloudMark
import com.paradox.launcher.ui.buttons.PadButton

/** Whose buttons are on the screen: those of what is in the player's hands. */
enum class SignSet(val key: String, val style: ButtonGlyphStyle?) {
    XBOX("x", ButtonGlyphStyle.XBOX), PLAYSTATION("p", ButtonGlyphStyle.PLAYSTATION), NINTENDO("n", ButtonGlyphStyle.NINTENDO), KEYS("k", null);

    companion object {
        fun of(style: ButtonGlyphStyle): SignSet = entries.first { it.style == style }
    }
}

/** The names a skin gives its signs: by the place on the controller, never by the letter that is printed there. */
object SignNames {
    /** Both directions: left and right, up and down. */
    const val SIDE = "SIDE"
    const val UPDOWN = "UPDOWN"

    /** The keys of a keyboard the launcher shows. */
    val keys = listOf("Enter", "Back", "G", "E", "Q", "X", SIDE)

    fun of(set: SignSet, button: PadButton): String = "${set.key}_${button.name}"
    fun key(name: String): String = "${SignSet.KEYS.key}_$name"
    /** How it stands with the saves of a game. A sheet may lack them: then the house draws its own. */
    fun cloud(mark: CloudMark): String = "cloud_${mark.name}"

    /** A whole set: three controllers, the two directions, the keyboard. */
    val all: List<String> = SignSet.entries.filter { it.style != null }.flatMap { s -> PadButton.entries.map { of(s, it) } } + SIDE + UPDOWN + keys.map(::key)
}
