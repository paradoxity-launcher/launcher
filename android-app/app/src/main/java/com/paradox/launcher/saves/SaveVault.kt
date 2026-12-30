// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.saves

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * What of a game's saves goes to the cloud and into the automatic backups, when that isn't all of it: a game with big worlds makes a small copy
 * of each, in a folder of its own. [folder]: that one, inside its saves. [each]: a folder in there where every folder is a save by itself, so one
 * can come from here and another one from there. Blank: it is one save. [card]: the file in each of them that says its `name`.
 */
data class SaveScope(val folder: String, val each: String = "", val card: String = "") {
    internal val inside get() = "saves/$folder/"
    /** Which save a file belongs to. Blank: to all of them. */
    fun part(path: String): String = if (each.isEmpty() || !path.startsWith("$inside$each/")) "" else path.removePrefix("$inside$each/").substringBefore('/')

    companion object {
        /** `cloud` of a `port.json`: the folder, or `{"folder": ..., "each": ...}`. Null: everything a game saves. */
        fun of(text: String): SaveScope? {
            if (text.isBlank() || text == "off") return null
            val o = if (text.startsWith("{")) runCatching { JSONObject(text) }.getOrNull() ?: return null else JSONObject().put("folder", text)
            fun good(s: String) = s.split('/').all { it.isNotEmpty() && it != "." && it != ".." && '\\' !in it }
            val folder = o.optString("folder"); val each = o.optString("each"); val card = o.optString("card")
            return if (good(folder) && (each.isEmpty() || good(each)) && (card.isEmpty() || good(card))) SaveScope(folder, each, card) else null
        }
    }
}

/**
 * Copies of each game's saves outside the app, so they survive uninstalling the launcher,
 * clearing its data and any game update.
 *
 * A game's saves are everything it wrote under `/game`: the folder `files/saves/<id>/` plus
 * `<id>.whiteouts` (files it deleted) and `<id>.origins` (which copies came from the pack).
 * Game updates replace only the pack, never these. The vault keeps zip snapshots of them in
 * `<vault>/<id>/`:
 *
 * - `auto`: after a play session, when something changed (the newest [KEEP_AUTO] are kept);
 * - `pre-update`: right before a game update is applied ([KEEP_PRE_UPDATE] kept);
 * - `manual` and `before-restore`: from the game page ([KEEP_MANUAL] kept).
 *
 * When a game has no saves on this device but the vault has some (a reinstall), the newest
 * snapshot is restored before the game starts.
 */
class SaveVault(private val filesDir: File, val root: File, private val scopes: (String) -> SaveScope? = { null }) {

    data class Snapshot(val file: File, val time: Long, val reason: String, val bytes: Long)

    /** The same folder the runner mounts as the game's copy-on-write saves. */
    fun saveDir(id: String) = File(filesDir, "saves/$id")
    private fun sideFiles(id: String) = listOf(
        File(filesDir, "saves/$id.whiteouts"),
        File(filesDir, "saves/$id.origins")
    )
    private fun vaultDir(id: String) = File(root, safe(id))

    fun scope(id: String): SaveScope? = scopes(id)
    /** Where the game keeps what goes to the cloud. */
    private fun kept(id: String) = scope(id)?.let { File(saveDir(id), it.folder) } ?: saveDir(id)
    private fun keptSides(id: String) = if (scope(id) == null) sideFiles(id).filter { it.isFile } else emptyList()

    /** What the player calls one of the saves of a game that has several. Blank: it doesn't say. */
    fun nameOf(id: String, part: String): String {
        val s = scope(id)?.takeIf { it.card.isNotEmpty() && part.isNotEmpty() } ?: return ""
        return runCatching { JSONObject(File(kept(id), "${s.each}/$part/${s.card}").readText()).optString("name") }.getOrDefault("")
    }

    /** True when the game has anything saved on this device. */
    fun hasLocalSaves(id: String): Boolean =
        saveDir(id).walkTopDown().any { it.isFile } || sideFiles(id).any { it.isFile }

    /** True when there is something for the cloud and the automatic backups. */
    fun hasKept(id: String): Boolean = kept(id).walkTopDown().any { it.isFile } || keptSides(id).isNotEmpty()

    /** What a game saved, by the names it has in a backup. Not while the game runs. [all]: also what stays on this device. */
    fun entries(id: String, all: Boolean = false): List<SaveEntry> {
        val dir = saveDir(id)
        val from = if (all) dir else kept(id)
        return from.walkTopDown().filter { it != from }.map { f ->
            val rel = f.relativeTo(dir).invariantSeparatorsPath
            if (f.isDirectory) SaveEntry("saves/$rel/", 0, 0, null) else SaveEntry("saves/$rel", f.lastModified(), f.length()) { f.inputStream() }
        }.toList() + (if (all) sideFiles(id).filter { it.isFile } else keptSides(id)).map { f -> SaveEntry("meta/" + f.name.substringAfterLast('.'), f.lastModified(), f.length()) { f.inputStream() } }
    }

    /** Size, time and name of every file for the cloud: changes whenever the game writes anything there. */
    fun fingerprint(id: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        val dir = kept(id)
        val files = dir.walkTopDown().filter { it.isFile }.map { it.relativeTo(dir).invariantSeparatorsPath to it } + keptSides(id).map { "#" + it.name to it }
        for ((rel, f) in files.sortedBy { it.first }) {
            md.update("$rel|${f.length()}|${f.lastModified()}\n".toByteArray())
        }
        return md.digest().joinToString("") { "%02x".format(Locale.US, it) }
    }

    fun snapshots(id: String): List<Snapshot> =
        vaultDir(id).listFiles { f -> f.isFile && f.name.endsWith(".zip") }.orEmpty()
            .mapNotNull { f -> parse(f) }
            .sortedByDescending { it.time }

    private fun lockFor(id: String): Any = gameLocks.computeIfAbsent(safe(id)) { Any() }

    /**
     * Snapshots the game's saves. Returns null when there is nothing to save, or (unless [force])
     * when nothing changed since the last snapshot. Of a game with a [SaveScope] the automatic ones hold only
     * that folder. What the player asks for, and what is made before an update, holds everything.
     */
    fun backup(id: String, reason: String = REASON_AUTO, force: Boolean = false): Snapshot? = synchronized(lockFor(id)) {
        backupLocked(id, reason, force, reason == REASON_MANUAL || reason == REASON_PRE_UPDATE)
    }

    private fun backupLocked(id: String, reason: String, force: Boolean, all: Boolean): Snapshot? {
        if (if (all) !hasLocalSaves(id) else !hasKept(id)) return null
        val fp = fingerprint(id)
        val fpFile = File(vaultDir(id), "last.fingerprint")
        if (!force && fpFile.isFile && fpFile.readText() == fp) return null
        val dir = vaultDir(id).apply { mkdirs() }
        val now = System.currentTimeMillis()
        var at = now
        while (File(dir, "${stamp.get()!!.format(Date(at))}-$reason.zip").exists()) at++
        val name = "${stamp.get()!!.format(Date(at))}-$reason.zip"
        val out = File(dir, name)
        val tmp = File(dir, "$name.partial")
        try {
            tmp.outputStream().buffered().use { write(id, it, all) }
            if (!tmp.renameTo(out)) {
                tmp.delete()
                return null
            }
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
        fpFile.writeText(fp)
        prune(id)
        return parse(out)
    }

    /** Writes the saves of now as a backup into [to]. */
    fun write(id: String, to: OutputStream, all: Boolean = true) {
        val zip = ZipOutputStream(to)
        for (e in entries(id, all)) {
            zip.putNextEntry(ZipEntry(e.path).apply { if (e.open != null) time = e.time })
            e.open?.invoke()?.use { it.copyTo(zip) }
            zip.closeEntry()
        }
        zip.finish()
    }

    /** Rejects empty, truncated, or unsafe snapshot zips before touching live saves. True when nothing in it lies outside [folder]. */
    private fun validateSnapshot(file: File, folder: String?): Boolean {
        if (!file.isFile || file.length() == 0L) throw IOException("Backup file is missing or empty.")
        var validEntries = 0
        var only = folder != null
        ZipFile(file).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                val name = e.name
                if (name.contains("..") || name.startsWith("/") || name.contains('\\')) {
                    throw IOException("Backup contains an invalid path: $name")
                }
                if (name.startsWith("saves/") || name == "meta/whiteouts" || name == "meta/origins") {
                    if (!e.isDirectory) {
                        zip.getInputStream(e).use { input ->
                            val buf = ByteArray(8192)
                            while (input.read(buf) >= 0) { /* verify CRC & readability */ }
                        }
                    }
                    validEntries++
                    if (folder != null && !name.startsWith(folder)) only = false
                }
            }
        }
        if (validEntries == 0) throw IOException("Backup contains no save data.")
        return only
    }

    /**
     * Replaces the game's saves with [snapshot]. The current saves are snapshotted first
     * (`before-restore`), so a restore can be undone. Never call it while the game runs. A snapshot that holds only the
     * folder of a [SaveScope] replaces only that folder.
     */
    fun restore(id: String, snapshot: Snapshot) = synchronized(lockFor(id)) {
        // 1. Verify the target snapshot completely before touching live saves.
        val prefix = scope(id)?.inside?.takeIf { validateSnapshot(snapshot.file, it) } ?: "saves/".also { validateSnapshot(snapshot.file, null) }
        val whole = prefix == "saves/"

        // 2. Require a readable pre-restore backup if local saves exist.
        if (if (whole) hasLocalSaves(id) else hasKept(id)) {
            backupLocked(id, REASON_BEFORE_RESTORE, force = true, all = whole)
                ?: throw IOException("Could not back up current saves before restoring.")
        }

        // 3. Extract into a unique staging folder beside live saves.
        val saves = if (whole) saveDir(id) else kept(id).also { it.parentFile?.mkdirs() }
        val sideFiles = if (whole) sideFiles(id) else emptyList()
        val parent = saveDir(id).parentFile ?: throw IOException("Invalid save directory.")
        parent.mkdirs()
        val staging = File(parent, "$id.restoring.${System.nanoTime()}")
        val backupDir = File(parent, "$id.old.${System.nanoTime()}")
        staging.deleteRecursively()
        if (!staging.mkdirs()) throw IOException("Could not create restore staging folder.")
        val sides = HashMap<String, ByteArray>()
        try {
            ZipInputStream(snapshot.file.inputStream().buffered()).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    val name = e.name
                    if (name.contains("..") || name.startsWith("/") || name.contains('\\')) {
                        throw IOException("Backup contains an invalid path: $name")
                    }
                    when {
                        name.startsWith(prefix) -> {
                            val rel = name.removePrefix(prefix)
                            if (rel.isEmpty()) continue
                            val f = File(staging, rel)
                            if (e.isDirectory) f.mkdirs() else {
                                f.parentFile?.mkdirs()
                                f.outputStream().use { zip.copyTo(it) }
                                if (e.time > 0) f.setLastModified(e.time)
                            }
                        }
                        name == "meta/whiteouts" || name == "meta/origins" -> sides[name.removePrefix("meta/")] = zip.readBytes()
                    }
                }
            }
        } catch (t: Throwable) {
            staging.deleteRecursively()
            throw t
        }

        // 4. Swap live saves aside before committing staging so failure rolls back cleanly.
        val hadSaves = saves.exists()
        val sideBackups = sideFiles.map { f ->
            val bak = File(parent, "${f.name}.old.${System.nanoTime()}")
            val existed = f.isFile
            if (existed && !f.renameTo(bak)) {
                staging.deleteRecursively()
                throw IOException("Could not move ${f.name} aside for restore.")
            }
            Triple(f, bak, existed)
        }
        if (hadSaves && !saves.renameTo(backupDir)) {
            sideBackups.forEach { (f, bak, existed) -> if (existed) bak.renameTo(f) }
            staging.deleteRecursively()
            throw IOException("Could not move current saves aside for restore.")
        }
        try {
            if (!staging.renameTo(saves)) {
                staging.copyRecursively(saves, overwrite = true)
                staging.deleteRecursively()
            }
            for (f in sideFiles) {
                val bytes = sides[f.name.substringAfterLast('.')]
                if (bytes != null) f.writeBytes(bytes) else f.delete()
            }
            if (hadSaves) backupDir.deleteRecursively()
            sideBackups.forEach { (_, bak, _) -> bak.delete() }
        } catch (t: Throwable) {
            saves.deleteRecursively()
            if (hadSaves && backupDir.exists()) backupDir.renameTo(saves)
            sideBackups.forEach { (f, bak, existed) ->
                if (existed && bak.exists()) {
                    f.delete()
                    bak.renameTo(f)
                }
            }
            staging.deleteRecursively()
            throw t
        }
        File(vaultDir(id).apply { mkdirs() }, "last.fingerprint").writeText(fingerprint(id))
    }

    /** No saves here but some in the vault (a reinstall): restores the newest. */
    fun restoreIfMissing(id: String): Snapshot? {
        if (hasLocalSaves(id)) return null
        val latest = snapshots(id).firstOrNull { it.reason != REASON_BEFORE_RESTORE } ?: return null
        restore(id, latest)
        return latest
    }

    private fun prune(id: String) {
        val all = snapshots(id)
        fun keep(reason: String, n: Int) = all.filter { it.reason == reason }.drop(n).forEach { it.file.delete() }
        val big = scope(id) != null
        keep(REASON_AUTO, KEEP_AUTO)
        keep(REASON_PRE_UPDATE, if (big) 1 else KEEP_PRE_UPDATE)
        keep(REASON_MANUAL, if (big) KEEP_BIG else KEEP_MANUAL)
        keep(REASON_BEFORE_RESTORE, if (big) KEEP_BIG else KEEP_MANUAL)
    }

    private fun parse(f: File): Snapshot? {
        val base = f.name.removeSuffix(".zip")
        val cut = base.indexOf('-', 16).takeIf { it > 0 } ?: return null
        val time = runCatching { stamp.get()!!.parse(base.substring(0, cut))?.time }.getOrNull() ?: f.lastModified()
        return Snapshot(f, time, base.substring(cut + 1), f.length())
    }

    companion object {
        const val REASON_AUTO = "auto"
        const val REASON_PRE_UPDATE = "pre-update"
        const val REASON_MANUAL = "manual"
        const val REASON_BEFORE_RESTORE = "before-restore"
        const val KEEP_AUTO = 8
        const val KEEP_PRE_UPDATE = 3
        const val KEEP_MANUAL = 5
        /** Of a game with big worlds, where these hold all of them. */
        const val KEEP_BIG = 2

        private val gameLocks = ConcurrentHashMap<String, Any>()
        private val stamp = object : ThreadLocal<SimpleDateFormat>() {
            override fun initialValue() = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US)
        }

        fun safe(id: String) = id.map { if (it.isLetterOrDigit() || it == '_' || it == '-' || it == '.') it else '_' }.joinToString("")
    }
}
