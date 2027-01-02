// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.bring

import com.paradox.launcher.account.ParadoxId
import com.paradox.launcher.gpack.GpackReader
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.ModEntry
import com.paradox.launcher.saves.SaveFile
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/** A file from outside: picked in the launcher, opened in a file manager or a browser, or shared to Paradox. */
class Source(
    val name: String,
    /** 0: nobody says. */
    val size: Long,
    /** Where it lies, when the launcher can read it there. Null: it only comes as a stream. */
    val path: File?,
    val open: () -> InputStream
)

/** Says itself what is wrong with a file, in words for the player. [game]: the one in it, when that much can be read. */
class NotTaken(message: String, val game: Brought.Game? = null) : IOException(message)

/** What a file turned out to be. */
sealed interface Brought {
    /** A game. [has]: the one with the same name that is here already. */
    data class Game(val entry: GameEntry, val has: GameEntry?) : Brought {
        /** The one whose place it takes. Not that of a file with everything in it, when this one still needs something: see [joins]. */
        val over: GameEntry? get() = has?.takeUnless { it.whole && !entry.whole }
        /** That file, whose game then joins this one. */
        val joins: GameEntry? get() = has?.takeIf { it.whole && !entry.whole }
    }
    /** A file with everything in it, for [game], which is ours and here and only waits for what is in that file. [fine]: it could be played itself. */
    data class Part(val entry: GameEntry, val game: GameEntry, val fine: Boolean) : Brought
    data class Mod(val mod: ModEntry) : Brought
    /** A look or another pack that belongs into the folder for mods. */
    data class Extra(val title: String) : Brought
    /** A disc. [game]: the one on this device that wants it. */
    data class Disc(val id: String, val game: GameEntry?) : Brought
    /** The data of a game that is made of the player's own copy. [game]: it is on this device. */
    data class Copy(val id: String, val game: GameEntry?) : Brought
    /** Saves to put back, and maybe the account they belong to. */
    data class Saves(val inside: SaveFile.Inside) : Brought
    /** Somebody's ID file. */
    data class Account(val id: ParadoxId) : Brought
    /** A pack nobody could look into yet, because it only comes as a stream. */
    data object Unseen : Brought
    /** A zip with one of the above in it. */
    data class Zipped(val inside: String, val size: Long, val disc: Boolean) : Brought
}

/**
 * The one way in for everything a player brings. It looks before it takes: nothing is copied, moved or
 * replaced before the player saw what it is and said yes. What is on the same storage is moved, so that a game of
 * two gigabytes needs no four.
 */
class Bringer(
    private val games: () -> List<GameEntry>,
    /** The name printed on a disc image, or null when it is none. */
    private val discOf: (File) -> String?,
    /** Why a pack would not run here. Empty: it runs. */
    private val refusal: (File) -> String
) {
    fun look(s: Source): Brought {
        val ext = s.name.substringAfterLast('.', "").lowercase()
        if (ext in OTHER_ARCHIVES) throw NotTaken("Unpack this file first. Paradox can only look into zip files.")
        val file = s.path
        if (s.size in 1..MOST_ID) runCatching { s.open().use { String(it.readBytes()) } }.getOrNull()?.let(ParadoxId::of)?.let { return Brought.Account(it) }
        if (file == null) {
            if (GpackReader.isPackName(s.name)) return Brought.Unseen
            if (ext == "zip") return ZipInputStream(s.open()).use { z -> generateSequence { z.nextEntry }.firstOrNull { wanted(it.name) } }?.let { Brought.Zipped(it.name, it.size, !GpackReader.isPackName(it.name)) } ?: throw NotTaken(EMPTY_ZIP)
            if (ext in DISCS) throw NotTaken("Paradox can't read the file where it is. Copy it to Download first.")
            throw NotTaken(UNKNOWN)
        }
        pack(file)?.let { return it }
        val head = runCatching { file.inputStream().use { i -> ByteArray(4).also { i.read(it) } } }.getOrDefault(ByteArray(4))
        SaveFile.look(file)?.let { return Brought.Saves(it) }
        if (head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()) return runCatching { ZipFile(file).use { z ->
            z.entries().asSequence().filter { !it.isDirectory && wanted(it.name) }.maxByOrNull { it.size }?.let { Brought.Zipped(it.name, it.size, !GpackReader.isPackName(it.name)) }
        } }.getOrNull() ?: throw NotTaken(EMPTY_ZIP)
        discOf(file)?.let { id -> return Brought.Disc(id, games().firstOrNull { !it.remote && it.requiresDisc.contains("\"$id\"") }) }
        throw NotTaken(if (GpackReader.isPackName(s.name)) "This file is damaged or not complete. Get it again." else UNKNOWN)
    }

    /** What a pack is. Null: it is none. */
    fun pack(file: File): Brought? {
        val (_, json) = GpackReader.readQuickMeta(file) ?: return null
        if (json.optString("kind", "game") == "data") {
            // Nobody can sign what a player made on a PC. It is compared with the list of the signed game instead, before anything uses it.
            val id = json.optString("target_game"); val g = games().firstOrNull { it.id == id && !it.remote && it.archivePath != null }?.takeIf { it.sound || !it.whole }
            if (g?.whole == true) throw NotTaken("${g.title} has everything in its file already, so it doesn't need this one.")
            if (g != null && g.requiresCopy.isBlank() || json.optString("id").isEmpty()) throw NotTaken("This is what another device made from its disc. Add your disc here, too.")
            return Brought.Copy(id, g)
        }
        fun game() = GpackReader.inspectArchive(file)?.let { g -> Brought.Game(g, games().firstOrNull { it.id == g.id && !it.remote && it.archivePath != null }) }
        val no = refusal(file)
        game()?.let { b ->
            val has = b.has ?: return@let
            // Who made this file doesn't matter here: what is taken out of it is compared with what ours needs.
            if (b.entry.whole && has.sound && (has.needsDisc || has.needsCopy) && (no.isNotEmpty() || !Arrivals.newer(b.entry.version, has.version))) return Brought.Part(b.entry, has, no.isEmpty())
        }
        if (no.isNotEmpty()) throw NotTaken(no, game())
        GpackReader.inspectMod(file)?.let { return Brought.Mod(it) }
        game()?.let { return it }
        return Brought.Extra(json.optString("title").ifBlank { file.name })
    }

    /**
     * Puts [s] at [to]: moved when both are on one storage, else copied into a file beside it that takes the place
     * when it is complete. [inside]: only this file of a zip. [progress] gets 0 to 1 and says false to stop.
     */
    fun take(s: Source, to: File, inside: Brought.Zipped? = null, progress: (Float) -> Boolean): File {
        val dir = to.parentFile!!.apply { mkdirs() }
        if (s.path != null && inside == null) {
            if (s.path.canonicalPath == to.canonicalPath) return to
            if (swap(s.path, to)) return to
        }
        val size = inside?.size?.takeIf { it > 0 } ?: s.size
        if (size > 0 && dir.usableSpace < size + SPARE) throw NotTaken("${megabytes(size + SPARE - dir.usableSpace)} more free storage is needed.")
        val part = File(dir, "${to.name}.${System.nanoTime()}.part")
        try {
            stream(s, inside).use { from ->
                part.outputStream().use { out ->
                    val buf = ByteArray(1 shl 20); var done = 0L
                    while (true) {
                        val n = from.read(buf); if (n < 0) break
                        out.write(buf, 0, n); done += n
                        if (!progress(if (size > 0) (done / size.toFloat()).coerceAtMost(1f) else 0f)) throw NotTaken("Stopped. Nothing was changed.")
                    }
                    if (size in 1 until done || size > 0 && done < size) throw NotTaken("The file ended too early. Get it again.")
                }
            }
            if (!swap(part, to)) throw NotTaken("The file can't be saved in ${dir.name}.")
            return to
        } finally {
            part.delete()
        }
    }

    private fun stream(s: Source, inside: Brought.Zipped?): InputStream {
        val raw = s.path?.inputStream() ?: s.open()
        if (inside == null) return raw
        val zip = ZipInputStream(raw)
        while (true) { val e = zip.nextEntry ?: break; if (e.name == inside.inside) return zip }
        zip.close(); throw NotTaken(EMPTY_ZIP)
    }

    companion object {
        val DISCS = setOf("iso", "rvz", "wbfs", "ciso", "gcz", "wia")
        private val OTHER_ARCHIVES = setOf("7z", "rar", "tar", "gz", "xz", "zst", "bz2", "001")
        private const val SPARE = 64L shl 20
        private const val MOST_ID = 8L shl 10
        private const val EMPTY_ZIP = "There is no game and no disc in this zip."
        private const val UNKNOWN = "Paradox doesn't know this file. It takes .paradox files, disc images, and zips with one of them."

        private fun wanted(path: String) = GpackReader.isPackName(path) || path.substringAfterLast('.', "").lowercase() in DISCS
        private fun megabytes(n: Long) = if (n >= 1L shl 30) "%.1f GB".format(java.util.Locale.US, n / (1L shl 30).toFloat()) else "${(n shr 20) + 1} MB"

        /** A file name that stays in its folder. */
        fun safeName(name: String): String = name.substringAfterLast('/').substringAfterLast('\\').replace(Regex("[\\x00-\\x1f:*?\"<>|]"), "_").trimStart('.').ifBlank { "game.paradox" }

        /** [file], or the next name that nothing else has: game.paradox, game (2).paradox. */
        fun unused(file: File): File = if (!file.exists()) file else
            generateSequence(2) { it + 1 }.map { File(file.parentFile, "${file.nameWithoutExtension} ($it).${file.extension}") }.first { !it.exists() }

        /** Takes the number out of the name of [file] when the name without it is free now: "game (2).paradox" alone looks like something to delete. */
        fun named(file: File): File {
            val own = File(file.parentFile, file.name.replace(Regex(" \\(\\d+\\)(?=\\.paradox$)"), ""))
            return if (own != file && !own.exists() && file.renameTo(own)) own else file
        }

        /**
         * Puts [file] at [out] as the data of the game in [pack]. [into] moves a file there, and says false when it can't, such as from another storage:
         * then [copy] makes one beside it first, and what is at [out] stays until that is complete. [used]: the file was the game itself until now and
         * is nothing without its data, so no second one stays behind. Only then may anything be deleted, and only that file: ours may get its name.
         */
        fun settle(pack: File?, file: File, out: File, used: Boolean, into: (File) -> Boolean, copy: (File) -> Unit): Boolean {
            val put = into(file) || runCatching {
                val near = File(out.path + ".new")
                try { copy(near); into(near) } finally { near.delete() }
            }.getOrDefault(false).also { if (it && used) file.delete() }
            if (put) pack?.let(::named)
            return put
        }

        /** Puts [from] in the place of [to] without ever having neither. False: they are on different storages. */
        fun swap(from: File, to: File): Boolean {
            if (from.renameTo(to)) return true
            if (!to.exists()) return false
            val kept = File(to.parentFile, "${to.name}.old.${System.nanoTime()}")
            if (!to.renameTo(kept)) return false
            if (from.renameTo(to)) { kept.delete(); return true }
            kept.renameTo(to); return false
        }
    }
}
