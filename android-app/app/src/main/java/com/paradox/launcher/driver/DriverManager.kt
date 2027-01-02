// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.driver

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import com.paradox.launcher.model.GpuDriverEntry
import com.paradox.launcher.library.Unpacked
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream

/** Says itself what is wrong with a file, in words for the player. */
class DriverRefused(message: String) : IOException(message)

/**
 * The graphics drivers a game can run with: the phone's own, the ones of [DriverCatalog], and files the player adds.
 * A driver is code that runs inside
 * the games, so an own file is always the player's own choice: nothing is taken from a shared folder, from a game or
 * from a mod, and the list says "Your file". Also the Crash Guard, which takes a driver back when a game dies with
 * it at the start.
 */
class DriverManager(private val context: Context) {

    companion object {
        const val SYSTEM = "stock_vulkan"
        /** How the names of the player's own files begin. */
        const val OWN = "own_"
        /** No driver package is larger. Unpacked it may be [LARGEST_OPEN]. */
        const val LARGEST = 96L shl 20
        private const val LARGEST_OPEN = 512L shl 20
        private const val MOST_FILES = 64

        fun installedIn(root: File): List<GpuDriverEntry> = root.listFiles().orEmpty().filter { it.isDirectory }.sortedBy { it.name }.mapNotNull { dir ->
            val meta = File(dir, "meta.json").takeIf { it.isFile } ?: return@mapNotNull null
            runCatching {
                val json = JSONObject(meta.readText())
                val lib = json.optString("libraryName").ifEmpty { soIn(dir)?.name ?: return@runCatching null }
                if (!File(dir, lib).isFile) return@runCatching null
                val name = json.optString("name").trim().take(40).ifEmpty { lib.removeSuffix(".so") }
                GpuDriverEntry(
                    id = dir.name, name = name,
                    version = json.optString("driverVersion").trim().take(40),
                    vendor = json.optString("author", json.optString("vendor")).trim().take(40),
                    libraryName = lib, extractedDir = dir.absolutePath,
                    requiresAdreno = name.contains("turnip", true) || name.contains("adreno", true) || lib.contains("freedreno", true) || lib.contains("adreno", true),
                    isStock = false, own = dir.name.startsWith(OWN)
                )
            }.getOrNull()
        }

        /** Half a driver, left by a phone that went off in the middle, and the one own file older launchers kept. */
        fun tidy(root: File) {
            val good = installedIn(root).map { it.id }.toSet()
            root.listFiles().orEmpty().filter { it.name !in good || it.name.startsWith("drv_") }.forEach { it.deleteRecursively() }
        }

        private fun soIn(dir: File): File? = dir.walkTopDown().maxDepth(3).filter { it.isFile && it.extension == "so" }.sortedBy { it.name }.firstOrNull()

        /** The first bytes of a library for 64-bit phones. */
        fun isLibrary(head: ByteArray): Boolean = head.size >= 20 && head[0] == 0x7f.toByte() && head[1] == 'E'.code.toByte() && head[2] == 'L'.code.toByte() &&
            head[3] == 'F'.code.toByte() && head[4] == 2.toByte() && (head[18].toInt() and 0xff) == 183

        /** "14" for 34. */
        fun androidOf(api: Int) = when { api == 32 -> "12L"; api < 32 -> "${api - 19}"; else -> "${api - 20}" }

        /**
         * Puts a file of the player's into [root]: an adrenotools package (.zip with meta.json and the library), or the
         * library alone. The same file twice is one driver. [DriverRefused] says what is wrong with it.
         */
        fun addOwn(root: File, name: String, android: Int, input: InputStream): GpuDriverEntry {
            val part = File(root, "$OWN.part").apply { deleteRecursively(); mkdirs() }
            try {
                val file = File(part, "file")
                val digest = MessageDigest.getInstance("SHA-256")
                val size = file.outputStream().use { copy(input, it, LARGEST) { b, n -> digest.update(b, 0, n) } } ?: throw DriverRefused("This file is too large for a graphics driver.")
                val id = OWN + hex(digest.digest()).take(12)
                val head = file.inputStream().use { s -> ByteArray(20).also { s.read(it) } }
                val open = File(part, "open").apply { mkdirs() }
                when {
                    size == 0L -> throw DriverRefused("This file is empty.")
                    isLibrary(head) -> file.copyTo(File(open, "vulkan.own.so"))
                    head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() -> file.inputStream().use { unzip(it, open) }
                    else -> throw DriverRefused("This is not a graphics driver. They are zip files.")
                }
                val meta = open.walkTopDown().maxDepth(2).firstOrNull { it.isFile && it.name == "meta.json" }
                val json = meta?.let { runCatching { JSONObject(it.readText()) }.getOrNull() } ?: JSONObject()
                val from = meta?.parentFile ?: open
                val lib = json.optString("libraryName").takeIf { it.isNotBlank() && !it.contains('/') && !it.contains('\\') }?.let { File(from, it) }?.takeIf { it.isFile } ?: soIn(open)
                    ?: throw DriverRefused("There is no graphics driver in this zip.")
                if (!lib.inputStream().use { s -> isLibrary(ByteArray(20).also { s.read(it) }) }) throw DriverRefused("This driver is not made for 64-bit phones.")
                val needs = json.optInt("minApi")
                if (needs > android) throw DriverRefused("This driver needs Android ${androidOf(needs)} or newer.")
                if (json.optString("name").isBlank()) json.put("name", name.removeSuffix(".zip").removeSuffix(".adpkg").take(40).ifBlank { "Driver" })
                val home = lib.parentFile!!
                File(home, "meta.json").writeText(json.put("libraryName", lib.name).toString(2))
                val to = File(root, id).apply { deleteRecursively() }
                if (!home.renameTo(to)) { home.copyRecursively(to, true) }
                return installedIn(root).firstOrNull { it.id == id } ?: throw DriverRefused("This file can't be used as a driver.")
            } finally {
                part.deleteRecursively()
            }
        }

        private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(Locale.US, it) }

        /** Null: there is more than [most]. */
        private fun copy(from: InputStream, to: java.io.OutputStream, most: Long, each: (ByteArray, Int) -> Unit = { _, _ -> }): Long? {
            val buf = ByteArray(1 shl 16); var done = 0L
            while (true) {
                val n = from.read(buf); if (n < 0) return done
                done += n; if (done > most) return null
                each(buf, n); to.write(buf, 0, n)
            }
        }

        private fun unzip(raw: InputStream, into: File) {
            val root = into.canonicalPath + File.separator
            var left = LARGEST_OPEN; var files = 0
            ZipInputStream(raw).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (e.isDirectory) continue
                    val out = File(into, e.name)
                    if (!out.canonicalPath.startsWith(root)) throw DriverRefused("This zip is damaged or not safe.")
                    if (++files > MOST_FILES) throw DriverRefused("There is much more in this zip than a graphics driver.")
                    out.parentFile?.mkdirs()
                    left -= out.outputStream().use { copy(zip, it, left) } ?: throw DriverRefused("This zip is far too large when it is opened.")
                }
            }
        }
    }

    private val driversRoot: File = File(context.filesDir, "gpu_drivers").apply { mkdirs() }
    private val crashLockFile: File = File(context.filesDir, "booting.lock")

    fun listDrivers(): List<GpuDriverEntry> =
        listOf(GpuDriverEntry(SYSTEM, "System driver", "OS Default", "System", "", "", requiresAdreno = false, isStock = true)) + installedIn(driversRoot)

    /** At the start of the launcher. */
    fun tidy() {
        context.deleteSharedPreferences("paradox_drivers")   // it only remembered the one own file of old launchers
        tidy(driversRoot)
    }

    /** See the one with a folder. */
    fun addOwn(name: String, input: InputStream): Result<GpuDriverEntry> = runCatching { input.use { addOwn(driversRoot, name, Build.VERSION.SDK_INT, it) } }

    /**
     * Downloads a [CatalogDriver] (pinned size + SHA-256), unpacks it into gpu_drivers/<id>/ and
     * returns the installed entry. A file that does not match the pin is deleted, never unpacked.
     */
    fun installCatalog(entry: CatalogDriver, progress: (Long, Long) -> Unit): Result<GpuDriverEntry> = runCatching {
        val part = File(context.cacheDir, "${entry.id}.zip.part").apply { delete() }
        val target = File(driversRoot, entry.id)
        val conn = (URL(entry.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 30_000; instanceFollowRedirects = true
        }
        try {
            if (conn.responseCode !in 200..299) throw IOException("Server answered ${conn.responseCode}")
            val digest = MessageDigest.getInstance("SHA-256"); var seen = 0L
            val done = conn.inputStream.use { input -> part.outputStream().use { out -> copy(input, out, entry.size) { b, n -> digest.update(b, 0, n); seen += n; progress(seen, entry.size) } } }
            if (done != entry.size || hex(digest.digest()) != entry.sha256) throw SecurityException("Download does not match the pinned file (size or SHA-256)")
            target.deleteRecursively(); target.mkdirs()
            FileInputStream(part).use { unzip(it, target) }
        } finally {
            conn.disconnect(); part.delete()
        }
        val meta = File(target, "meta.json")
        val json = if (meta.isFile) JSONObject(meta.readText()) else JSONObject()
        json.put("name", entry.name).put("driverVersion", entry.version).put("author", entry.by)
        if (json.optString("libraryName").isBlank()) json.put("libraryName", soIn(target)?.name.orEmpty())
        meta.writeText(json.toString(2))
        listDrivers().first { it.id == entry.id }
    }

    fun deleteDriver(driverId: String): Boolean =
        listDrivers().any { it.id == driverId && !it.isStock } && File(driversRoot, driverId).deleteRecursively()

    // --- Crash Guard Sentinel ---

    fun markBooting(gameId: String, driverId: String) {
        val payload = JSONObject()
            .put("gameId", gameId)
            .put("driverId", driverId)
            .put("timestamp", System.currentTimeMillis())
            .put("free", ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(it) }.availMem / 1_048_576)
        crashLockFile.writeText(payload.toString())
    }

    /** The player was told why it did not start, so nobody has to tell them again that it did not. [report]: they want to send a report. */
    fun toldWhy(report: Boolean = false) = note { put("told", true).put("report", report) }

    /** Its first picture is there: nothing was wrong with the start. From now on it is a game somebody plays. */
    fun pictured() = note { put("seen", true) }

    /** The player went to another app while the game runs, or came back. */
    fun away(now: Boolean) = note { put("away", now) }

    /** The game's process ends itself now, in order. Android writes that down like a kill, which says nothing about the game. */
    fun endsInOrder() = note { put("order", true) }

    private fun note(more: JSONObject.() -> JSONObject) {
        if (crashLockFile.isFile) runCatching { crashLockFile.writeText(JSONObject(crashLockFile.readText()).more().toString()) }
    }

    fun clearBootingMark() {
        if (crashLockFile.exists()) crashLockFile.delete()
    }

    /**
     * How the last game in `:port_runner` ended. Without [BootCrash.seen] it never showed a frame: it crashed, failed or quit
     * before its first picture, on whatever device and driver. With it, somebody played. When the player stopped the start
     * there is no mark, and a game that was left has [BootCrash.order].
     * Returns what it was and clears the mark; null while the runner is still alive.
     */
    fun consumeBootCrash(): BootCrash? {
        if (!crashLockFile.isFile || runnerAlive()) return null
        val text = runCatching { crashLockFile.readText() }.getOrNull()
        crashLockFile.delete()
        val json = text?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        return BootCrash(json.optString("gameId"), json.optString("driverId"), json.optBoolean("told"), json.optLong("timestamp"), json.optBoolean("order"), json.optBoolean("report"), json.optBoolean("seen"), json.optBoolean("away"), json.optLong("free"), lastWords(json.optString("gameId"), json.optLong("timestamp")))
    }

    /** What the game said last before it was gone: the native host writes it down at once. */
    private fun lastWords(gameId: String, since: Long): String = runCatching {
        File(Unpacked(context).of(gameId), "last_words.txt").takeIf { it.isFile && it.lastModified() >= since - 2000 }?.readText()?.trim()
    }.getOrNull().orEmpty()

    fun runnerAlive(): Boolean {
        val am = context.getSystemService(ActivityManager::class.java) ?: return false
        return am.runningAppProcesses.orEmpty().any { it.processName.endsWith(":port_runner") }
    }
}

/**
 * The last game's end. [told]: the player knows why. [at]: when it began. [order]: its process ended itself. [report]: the player wants to
 * send a report. [seen]: it had shown its first picture. [away]: the player was in another app.
 * [free]: the free memory when it began, in MB. [words]: the last error the game itself spoke of.
 */
data class BootCrash(val game: String, val driver: String, val told: Boolean, val at: Long = 0, val order: Boolean = false, val report: Boolean = false, val seen: Boolean = false, val away: Boolean = false, val free: Long = 0, val words: String = "")
