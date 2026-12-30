// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.shell

import androidx.compose.runtime.Immutable
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * How big the stage is. One unit is 1/720 of a screen's height, and every length of the new launcher is given in units.
 *
 * A small phone gets fewer units, not smaller ones: the smallest letters are [TEXT] units high and never get under
 * 14 sp. So nothing shrinks there, only the empty room between things does. the kit's docs/SKINS.md, "Numbers are units".
 *
 * [tap]: how many units a finger needs, 48 dp. 0 on a screen that can't be touched. [scale]: dp in one unit.
 */
@Immutable
data class Units(val wide: Int, val high: Int, val tap: Int, val scale: Float) {
    /** Close to 4:3: less room on both sides. */
    val narrow: Boolean get() = wide < 1180

    /** A phone: explanations take one line instead of three. */
    val short: Boolean get() = high < 680

    /** Where the column of buttons begins. */
    val left: Int get() = if (narrow) 64 else 130

    /** How wide the text beside a list is. */
    val side: Int get() = if (narrow) 352 else 404

    /** The height of something to press: as drawn, but never too small for a finger. */
    fun tall(units: Int): Int = max(units, tap)

    companion object {
        /** The smallest letters, in units. */
        const val TEXT = 24

        /** The same in sp. */
        const val LEAST = 14

        /**
         * [width] and [height] in dp. [letters]: how much bigger Android's own setting wants all letters.
         * Bigger ones get as much room as there is, down to 600 units. Smaller ones than ours nobody can read here.
         */
        fun fit(width: Float, height: Float, touch: Boolean, letters: Float = 1f): Units {
            // Near 4:3 there are more, up to 720, so that a page is at least 960 wide.
            val least = min(720, (960 * height / width).roundToInt())
            val high = max((height * TEXT / LEAST / max(1f, letters)).roundToInt().coerceIn(600, 720), least)
            val wide = (width / height * high).roundToInt().coerceIn(960, 1720)
            val scale = min(width / wide, height / high)
            return Units(wide, high, if (touch) ceil(48 / scale).toInt() else 0, scale)
        }
    }
}
