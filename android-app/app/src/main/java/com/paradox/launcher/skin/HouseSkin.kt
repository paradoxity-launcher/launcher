// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.skin

import androidx.compose.ui.graphics.Color
import com.paradox.launcher.ui.theme.ParadoxTokens.House

/**
 * The look of the launcher itself. A game without a look of its own has it, and so has every part a skin says nothing about.
 * Quiet on purpose: dark ground, thin lines, white for what is chosen.
 */
object HouseSkin {
    const val ID = "px"

    private fun flat(colour: Color) = listOf(Shade(colour))
    private val inner = Sides(-4f, 0f, -4f, 0f)

    val skin = Skin(
        id = ID, word = Word.ACHIEVEMENTS, pixel = false,
        colours = Colours(House.ink, House.dim, House.mark, House.floor),
        letters = Letters(size = House.textSize.toFloat(), big = House.buttonSize.toFloat()),
        home = HomeArt(), pages = PageArt(),
        button = Pieces(
            Piece(fill = flat(House.plate), line = House.plateLine, out = inner),
            Piece(fill = flat(House.chosen), out = inner, ink = House.chosenInk, note = House.chosenNote), left = true),
        row = Pieces(Piece(fill = flat(House.row)), Piece(fill = flat(House.chosen), ink = House.chosenInk)),
        tab = Pieces(null, Piece(under = House.mark)),
        panel = Piece(fill = flat(House.panel), line = House.panelLine),
        cell = Pieces(Piece(fill = flat(House.cell)), Piece(outline = House.mark, out = Sides(7f))),
        photo = Photo(),
        slider = SliderArt(Piece(fill = flat(House.track), high = 4f), Piece(fill = listOf(Shade(null))), Piece(fill = listOf(Shade(null)), wide = 8f, tall = 20f)),
        popup = PopupArt(Piece(fill = flat(House.chosen), ink = House.chosenInk, note = House.popupNote, padLeft = 14f, padRight = 28f), gap = 18f),
        loading = LoadingArt(), goals = null, signs = null, sounds = emptyMap(), counter = null
    )
}
