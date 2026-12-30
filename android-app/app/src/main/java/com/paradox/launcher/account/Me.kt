// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.account

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import com.paradox.launcher.media.Pictures
import java.io.File

/** The square behind a player's first letter. The name travels to friends: never rename one, add new ones at the end. */
enum class PictureColor(val label: String, val argb: Long) {
    GREEN("Green", 0xFF50FA7B), ORANGE("Orange", 0xFFFFB86C), BLUE("Blue", 0xFF8BE9FD), PURPLE("Purple", 0xFFBD93F9),
    PINK("Pink", 0xFFFF79C6), YELLOW("Yellow", 0xFFF1FA8C), RED("Red", 0xFFFF5555), SILVER("Silver", 0xFFC7D6E6);

    companion object {
        /** What somebody chose, else one that always belongs to their name. */
        fun of(chosen: String, name: String): PictureColor = entries.firstOrNull { it.name.equals(chosen, ignoreCase = true) }
            ?: entries[name.lowercase().fold(7) { h, c -> (h * 31 + c.code) and 0xFFFF } % 8]
    }
}

/** A coloured square with a first letter. */
data class Mark(val name: String, val color: PictureColor)

/** The player on this device. Without an account there is a picture but no `@name`. */
data class PlayerProfile(
    val name: String = "Player", /** A [PictureColor], or blank: the one of the name. */ val face: String = "",
    /** Their own picture, a file on this device. */ val photo: String? = null, val account: Boolean = false
) {
    val mark: Mark get() = Mark(name, PictureColor.of(face, name))
    val shown: String get() = if (account) "@$name" else name
}

/** Reads and writes the player's name, picture and account. */
class MeStore(context: Context, private val prefs: SharedPreferences) {
    private val accounts = AccountStore(File(context.noBackupFilesDir, "account"))
    private val photos = File(context.filesDir, "me")

    var id: ParadoxId? = accounts.load()
        private set

    fun load(): PlayerProfile = PlayerProfile(
        name = id?.name ?: prefs.getString("player_name", null)?.takeIf { it.isNotBlank() } ?: "Player",
        face = color(),
        photo = photos.listFiles { f -> f.name.endsWith(".webp") }.orEmpty().maxByOrNull { it.name }?.path,
        account = id != null
    )

    /** What they chose, here or in the versions before; without an account the launcher's green. */
    private fun color(): String {
        val before = prefs.getLong("player_color", 0)
        return PictureColor.entries.firstOrNull { it.name == prefs.getString("player_face", null) }?.name
            ?: PictureColor.entries.firstOrNull { it.argb == before }?.name
            ?: if (id == null) PictureColor.GREEN.name else ""
    }

    fun use(new: ParadoxId): Boolean = accounts.save(new).also { if (it) id = new }
    fun signOut() { accounts.remove(); id = null }
    fun color(c: PictureColor) { prefs.edit().putString("player_face", c.name).apply(); clearPhoto() }
    private fun clearPhoto() { photos.listFiles().orEmpty().forEach { it.delete() } }

    /** Cut square and saved small. It goes nowhere: the server has to check photos before others see them. */
    fun photo(context: Context, uri: Uri): Boolean {
        val b = Pictures.read(context, uri, 384, 384, square = true) ?: return false
        val old = photos.listFiles().orEmpty()
        return Pictures.save(b, File(photos, "${System.currentTimeMillis()}.webp")).also { ok -> if (ok) old.forEach { it.delete() } }
    }
}
