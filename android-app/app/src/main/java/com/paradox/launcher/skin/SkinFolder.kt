// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.skin

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import java.io.File
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Reads the folder of a look into memory. Whatever way it came here, the same things are checked (the kit's docs/SKINS.md section 8):
 * how many files, how big, whether a frame has a middle, whether the signs lie on their sheet, whether every text can be read.
 * What fails is the house's, and nothing else of the skin.
 *
 * [letters]: where unpacked fonts are kept, because Android only reads them from a file. [house]: the letters of the house, to compare with.
 */
class SkinFolder(private val letters: File, private val house: Typeface) {

    /** Null: this folder is no look at all. Not for the main thread. */
    fun read(id: String, folder: File): Look? = runCatching {
        val files = folder.listFiles().orEmpty()
        if (files.size > FILES || files.sumOf { it.length() } > BYTES) return null
        val text = File(folder, "skin.json").takeIf { it.length() in 1..TEXT }?.readText() ?: return null
        val said = SkinReader.read(id, text) ?: return null
        val strip = said.loading.strip?.file
        val pictures = said.pictures().mapNotNull { f -> picture(File(folder, f), if (f == strip) 8192 else SIDE)?.let { f to it } }.toMap()
        val skin = SkinCheck.whole(said, pictures, said.walls().filterTo(HashSet()) { sound(File(folder, it), SIDE) }).let { it.copy(home = there(it.home, folder)) }
        val plain = skin.letters.text?.let { font(File(folder, it)) }
        val title = skin.letters.title?.let { font(File(folder, it)) } ?: plain
        val ours = tall(Typeface.create(house, 400, false))
        val tall = plain?.let { tall(it.second) / ours } ?: 1f
        val tallTitle = title?.let { tall(it.second) / ours } ?: tall
        val look = Look(skin.copy(letters = skin.letters.readable(tall, tallTitle)), pictures, plain?.let { FontFamily(it.second) }, title?.let { FontFamily(it.second) }, folder, tall, tallTitle) { words ->
            plain == null || plain.first.has(words) && (title == null || title.first.has(words))
        }
        SkinCheck.readable(look)
    }.getOrNull()

    /** The pictures as big as the screen. They are only needed when somebody opens a page of the game in front. Those of the pages are out of focus when the look wants it. */
    fun walls(look: Look, only: (String) -> Boolean = { true }): Map<String, ImageBitmap> {
        val folder = look.folder ?: return emptyMap()
        return look.skin.walls().filter(only).mapNotNull { f ->
            val soft = look.skin.pages.blur && f != look.skin.loading.back
            // First soft, then finished: nobody can read the dots of a finished one, and trying it takes the whole launcher down.
            runCatching { dots(File(folder, f), SIDE)?.let { if (soft) Soft.of(it, 160, 1).asImageBitmap() else Finished.picture(it) } }.getOrNull()?.let { f to it }
        }.toMap()
    }

    /** How high an x is, as a part of the size. A font says 21 and looks bigger than another one at 24. */
    private fun tall(font: Typeface): Float = Rect().also { Paint().apply { typeface = font; textSize = 1000f }.getTextBounds("x", 0, 1, it) }.height().coerceIn(200, 900) / 1000f

    /**
     * Whatever a skin says: its letters never look smaller than the smallest of the house. Text and titles can be two fonts, and in the same size
     * the letters of one are often much taller than those of the other. So each is measured by itself.
     */
    private fun Letters.readable(tall: Float, tallTitle: Float): Letters =
        copy(size = max(size, 24f / tall), big = max(big ?: (size * 1.25f).roundToInt().toFloat(), 30f / tallTitle))

    private fun font(file: File): Pair<FontFile, Typeface>? = runCatching {
        if (file.length() !in 1..FONT) return null
        val font = FontFile.read(file.readBytes()) ?: return null
        // Named by what is in it, so the same letters are written only once.
        val name = MessageDigest.getInstance("SHA-256").digest(font.bytes).take(12).joinToString("") { "%02x".format(it) }
        val open = File(letters, "$name.ttf")
        if (open.length() != font.bytes.size.toLong()) {
            letters.mkdirs()
            val half = File(letters, "$name.half").apply { writeBytes(font.bytes) }
            if (!half.renameTo(open)) { half.delete(); return null }
        }
        // Null when Android can't draw with it. Compose would only find out while drawing, and fall over.
        font to (Typeface.Builder(open).build() ?: return null)
    }.getOrNull()

    companion object {
        const val FILES = 64
        const val BYTES = 16L shl 20
        const val SIDE = 2048
        const val TEXT = 256L shl 10
        private const val FONT = 4L shl 20

        /** What Home needs, as far as the files are there. */
        fun there(home: HomeArt, folder: File): HomeArt {
            fun has(name: String?) = name?.takeIf { File(folder, it).isFile }
            val back = has(home.back)
            return home.copy(back = back, logo = has(home.logo), figure = home.figure?.takeIf { has(it.file) != null }, logoInBack = home.logoInBack?.takeIf { back != null })
        }

        /** Is this a picture, and not longer than [side]? Only its first lines are read. */
        private fun sound(file: File, side: Int): Boolean = BitmapFactory.Options().apply { inJustDecodeBounds = true; runCatching { BitmapFactory.decodeFile(file.path, this) } }.run { outWidth in 1..side && outHeight in 1..side }

        /** One picture as it is, or null. [side]: the longest it may be. It is on its way to the graphics memory before it is needed for the first time. */
        fun picture(file: File, side: Int = SIDE): ImageBitmap? = runCatching { dots(file, side)?.apply { prepareToDraw() }?.asImageBitmap() }.getOrNull()

        private fun dots(file: File, side: Int): Bitmap? =
            if (!sound(file, side)) null else BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888; inScaled = false })
    }
}
