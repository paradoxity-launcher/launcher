// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.skin

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.paradox.launcher.R
import java.io.File

/** The house letters: Archivo (SIL OFL, brand/fonts). */
val HouseLetters = FontFamily(
    Font(R.font.archivo_regular, FontWeight.Normal),
    Font(R.font.archivo_medium, FontWeight.Medium),
    Font(R.font.archivo_semibold, FontWeight.SemiBold),
    Font(R.font.archivo_semibold, FontWeight.Bold)
)

/**
 * A skin that is ready: its pictures and letters are in memory, and the parts can draw with them. Whoever makes one
 * has already put the house look in the place of everything that couldn't be read (SkinStore).
 */
@Stable
class Look(
    val skin: Skin,
    private val pictures: Map<String, ImageBitmap> = emptyMap(),
    /** The game's own letters. Null: the house letters. */
    val text: FontFamily? = null,
    val title: FontFamily? = text,
    /** Where its other files lie: the big pictures, the sounds, the music. */
    val folder: File? = null,
    /** How tall its small letters look beside those of the house in the same size. */
    val tall: Float = 1f,
    /** The same for the letters of its titles and buttons. */
    val tallTitle: Float = tall,
    private val behind: Walls = Walls(),
    /** Has the game a sign for every one of these letters? */
    private val has: (String) -> Boolean = { true }
) {
    val id: String get() = skin.id

    /** Null as well for a big one that isn't in memory yet ([walls]). Whoever draws it draws it again when it comes. */
    fun picture(file: String?): ImageBitmap? = file?.let { pictures[it] ?: behind.all?.get(it) }

    /** The pictures as big as the screen. Null: they aren't in memory now. */
    var walls: Map<String, ImageBitmap>? by behind::all

    /** One of its files that isn't kept in memory. */
    fun file(name: String?): File? = if (name == null || folder == null) null else File(folder, name)

    /** A text with a letter the game doesn't have is drawn in house letters as a whole, never half of it. */
    fun canWrite(words: String): Boolean = has(words)

    /** The same look for what stands on its panel: a bright panel has dark letters. */
    val onPanel: Look by lazy {
        val p = skin.panel
        if (p.ink == null && p.note == null) this
        else with(skin.copy(colours = skin.colours.copy(ink = p.ink ?: skin.colours.ink, dim = p.note ?: skin.colours.dim)))
    }

    /** The same pictures and letters, put together in another way. */
    fun with(skin: Skin) = Look(skin, pictures, text, title, folder, tall, tallTitle, behind, has)

    /** One for all the looks that are made from the same folder. */
    class Walls { var all by mutableStateOf<Map<String, ImageBitmap>?>(null) }

    companion object {
        val HOUSE = Look(HouseSkin.skin)
    }
}

/** The look everything below it wears. */
val LocalSkin = staticCompositionLocalOf { Look.HOUSE }
