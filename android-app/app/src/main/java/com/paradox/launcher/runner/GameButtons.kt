// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.runner

import com.paradox.launcher.model.ButtonGlyphStyle
import com.paradox.launcher.skin.Look
import com.paradox.launcher.skin.SignNames
import com.paradox.launcher.skin.SignSet
import com.paradox.launcher.skin.signPicture
import com.paradox.launcher.ui.buttons.PadButton
import com.paradox.launcher.ui.buttons.PadButtonPainter
import com.paradox.launcher.ui.buttons.PadDirections
import com.paradox.launcher.ui.buttons.padLabel

/** Which button a game means with its PARADOX_BTN_* bits, and what the player sees on it (SDK v6). */
object GameButtons {
    private const val UP = 1; private const val DOWN = 2; private const val LEFT = 4; private const val RIGHT = 8
    private const val ALL = UP or DOWN or LEFT or RIGHT

    /** [swapped]: the launcher swaps A with B and X with Y before the game sees them, so the picture follows. */
    fun button(bits: Int, swapped: Boolean): PadButton? = when (bits) {
        0x1000 -> if (swapped) PadButton.RIGHT else PadButton.BOTTOM
        0x2000 -> if (swapped) PadButton.BOTTOM else PadButton.RIGHT
        0x4000 -> if (swapped) PadButton.TOP else PadButton.LEFT
        0x8000 -> if (swapped) PadButton.LEFT else PadButton.TOP
        0x100 -> PadButton.L1
        0x200 -> PadButton.R1
        0x10000 -> PadButton.L2
        0x20000 -> PadButton.R2
        0x20 -> PadButton.SELECT
        0x10 -> PadButton.START
        0x40 -> PadButton.L3
        0x80 -> PadButton.R3
        else -> null
    }

    fun directions(bits: Int): PadDirections? = bits.takeIf { it != 0 && it and ALL.inv() == 0 }
        ?.let { PadDirections(it and UP != 0, it and DOWN != 0, it and LEFT != 0, it and RIGHT != 0) }

    fun name(bits: Int, style: ButtonGlyphStyle, swapped: Boolean, shapes: Boolean = false): String =
        button(bits, swapped)?.let { padLabel(style, it, shapes).replaceFirstChar { c -> c.uppercase() } } ?: when (bits) {
            UP -> "Up"; DOWN -> "Down"; LEFT -> "Left"; RIGHT -> "Right"
            else -> if (directions(bits) != null) "D-pad" else ""
        }

    /** The name of the sign for these bits. Null: no look has a sign for them (two directions at once, or no button). */
    fun sign(bits: Int, style: ButtonGlyphStyle, swapped: Boolean, shapes: Boolean): String? = when (bits) {
        UP -> "UP"; DOWN -> "DOWN"; LEFT -> "LEFT"; RIGHT -> "RIGHT"; ALL -> SignNames.CROSS
        LEFT or RIGHT -> SignNames.SIDE
        UP or DOWN -> SignNames.UPDOWN
        else -> button(bits, swapped)?.let { b -> SignNames.shape(b).takeIf { shapes } ?: SignNames.of(SignSet.of(style), b) }
    }

    /**
     * The width, then the picture's pixels (ARGB). Null for something that is no button. The game writes them into its own texts, so they are
     * the signs of its look, the same as around it in the launcher. A look without all of them: [painter], the buttons of the house.
     */
    fun icon(bits: Int, height: Int, style: ButtonGlyphStyle, swapped: Boolean, shapes: Boolean, look: Look, painter: PadButtonPainter): IntArray? {
        val image = sign(bits, style, swapped, shapes)?.let { look.signPicture(it, height) } ?: button(bits, swapped)?.let { painter.button(it, style, height, shapes) } ?: directions(bits)?.let { painter.directions(it, height) } ?: return null
        val out = IntArray(image.width * image.height + 1)
        out[0] = image.width
        image.getPixels(out, 1, image.width, 0, 0, image.width, image.height)
        return out
    }
}
