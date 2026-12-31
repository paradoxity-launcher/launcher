// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.skin

import com.paradox.launcher.skin.SkinReader.isFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * What only the small look in the pack has, above all the signs of the buttons: they are our own drawings, so they travel with the game. The look that
 * the game makes on the device gets them, and is whole by itself from then on.
 */
internal object PackParts {
    /** Adds every part to the look in [made] that only the one in [ours] has, with its files. */
    fun add(ours: File, made: File) {
        val text = File(made, SkinPlace.FILE)
        val skin = JSONObject(text.readText())
        val own = JSONObject(File(ours, SkinPlace.FILE).readText())
        // Whether signs are pixel art is said for the whole look. The other look may say something else.
        own.optJSONObject("signs")?.put("pixel", own.optBoolean("pixel"))
        for (part in own.keys().asSequence().toList()) {
            if (part in ABOUT_ITSELF || skin.has(part)) continue
            val files = named(own.get(part))
            if (files.any { !File(ours, it).isFile || File(made, it).exists() }) continue
            files.forEach { File(ours, it).copyTo(File(made, it)) }
            skin.put(part, own.get(part))
        }
        text.writeText(skin.toString())
    }

    /** These say something about the small look, not about the game. */
    private val ABOUT_ITSELF = setOf("format", "partial", "pixel")

    /** The files that a part of a look speaks of. */
    private fun named(part: Any?): Set<String> = when (part) {
        is JSONObject -> part.keys().asSequence().flatMap { named(part.opt(it)) }.toSet()
        is JSONArray -> (0 until part.length()).flatMap { named(part.opt(it)) }.toSet()
        is String -> if (part.isFile()) setOf(part) else emptySet()
        else -> emptySet()
    }
}
