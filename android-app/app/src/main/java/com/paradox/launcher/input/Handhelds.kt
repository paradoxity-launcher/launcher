// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.input

import com.paradox.launcher.model.ButtonGlyphStyle
import com.paradox.launcher.model.ButtonGlyphStyle.NINTENDO
import com.paradox.launcher.model.ButtonGlyphStyle.PLAYSTATION
import com.paradox.launcher.model.ButtonGlyphStyle.XBOX

/**
 * What is printed on the buttons of known Android handhelds, read from pictures of each device
 * (2026-12-28). A maker's name is not enough: the Odin 2 has A on the right, the Odin 2 Mini has it
 * at the bottom. Null: not known, or its letters could not be read. The controller check asks then.
 */
object Handhelds {
    private val ANBERNIC = Regex("^rg(35[13]|405|406|47\\d|505|55[267]|cube|slide|rotate|vita|dds|ds|47g1|55g1)")
    private val PLAIN = listOf("magicx", "ktpocket", "gamemt", "trimui", "gameforce")

    fun labels(manufacturer: String, brand: String, model: String): ButtonGlyphStyle? {
        val maker = plain("$manufacturer $brand")
        val m = plain(model)
        fun by(name: String) = name in maker || m.startsWith(name)
        return when {
            by("retroid") || by("moorechip") -> NINTENDO
            by("ayaneo") || by("konkr") -> when {
                "pocketds" in m -> null
                "fit" in m || "evo" in m -> XBOX
                "mini" in m -> NINTENDO
                "pocketair" in m || "pockets" in m -> XBOX
                "pocket" in m -> NINTENDO
                else -> null
            }
            by("ayn") || m.startsWith("odin") -> if ("mini" in m || ("odin3" in m && "portal" in m)) XBOX else NINTENDO
            "rgarc" in m -> null
            by("anbernic") || ANBERNIC.containsMatchIn(m) -> NINTENDO
            by("mangmi") -> if ("max" in m) XBOX else NINTENDO
            by("powkiddy") -> when {
                listOf("x15", "x17", "x18", "x28").any { it in m } -> XBOX
                "rgb" in m -> NINTENDO
                else -> null
            }
            by("onexsugar") -> PLAYSTATION
            m.startsWith("gpdx") || by("abxylute") || "razeredge" in m || m == "gr0006" || by("pimax") -> XBOX
            PLAIN.any { by(it) } || m.startsWith("ktr1") || m.startsWith("ktr2") -> NINTENDO
            else -> null
        }
    }

    /**
     * Handhelds that print a triangle pointing right on Start and a small square on Select, where
     * Nintendo has + and -. Only what somebody read off the device: a Retroid Pocket 5.
     */
    fun printsShapes(manufacturer: String, brand: String, model: String): Boolean {
        val maker = plain("$manufacturer $brand")
        return "retroid" in maker || "moorechip" in maker || plain(model).startsWith("retroid")
    }

    private fun plain(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
}
