// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.library

import android.content.Context
import android.net.Uri
import com.paradox.launcher.media.Pictures
import com.paradox.launcher.model.GameEntry
import java.io.File

/** A picture of a game that the player can replace. The names are file names: never rename one. */
enum class ArtSlot(val label: String, val text: String, val maxW: Int, val maxH: Int) {
    BACKGROUND("Background", "The wide picture behind the game. Best at 1920x1080.", 2560, 1440),
    COVER("Cover", "The picture on the shelf. Any shape, it is never cut.", 1000, 1500),
    LOGO("Logo", "The game's name as a picture, best with a clear background.", 1000, 600)
}

/** The player's own pictures for a game, in the launcher's private folder. The game's file is never changed. */
class OwnArt(filesDir: File) {
    private val root = File(filesDir, FOLDER)
    private fun folder(id: String) = File(root, id.replace(Regex("[^A-Za-z0-9_-]"), "_").take(80) + "-" + Integer.toHexString(id.hashCode()))
    private fun files(id: String, slot: ArtSlot) = folder(id).listFiles { f -> f.name.startsWith(slot.name + ".") && f.name.endsWith(".webp") }.orEmpty()

    fun of(id: String, slot: ArtSlot): String? = files(id, slot).maxByOrNull { it.name }?.path
    fun any(id: String): Boolean = ArtSlot.entries.any { of(id, it) != null }

    /** Reads, shrinks and saves. The name changes each time, so no old copy is shown from memory. */
    fun set(context: Context, id: String, slot: ArtSlot, uri: Uri): Boolean {
        val picture = Pictures.read(context, uri, slot.maxW, slot.maxH) ?: return false
        val old = files(id, slot)
        val ok = Pictures.save(picture, File(folder(id), "${slot.name}.${System.currentTimeMillis()}.webp"))
        if (ok) old.forEach { it.delete() }
        return ok
    }

    fun clear(id: String) { folder(id).deleteRecursively() }

    fun apply(g: GameEntry): GameEntry = if (!folder(g.id).isDirectory) g else g.copy(
        fanartImagePath = of(g.id, ArtSlot.BACKGROUND) ?: g.fanartImagePath,
        coverImagePath = of(g.id, ArtSlot.COVER) ?: g.coverImagePath,
        logoImagePath = of(g.id, ArtSlot.LOGO) ?: g.logoImagePath
    )

    companion object {
        private const val FOLDER = "own_art"
        /** Did the player choose this picture? */
        fun isOwn(path: String?): Boolean = path?.replace('\\', '/')?.contains("/$FOLDER/") == true
    }
}
