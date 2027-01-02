// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.bring

import com.paradox.launcher.skin.SkinPlace
import com.paradox.launcher.update.FeedException
import com.paradox.launcher.update.UpdateCancelled
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** A file that a game needs of the player's own copy, and that this copy lacks or has in another version. [at]: where whoever made it offers it. */
data class Lack(val path: String, val size: Long, val hash: String, val at: String?, /** The game can't start without it. */ val must: Boolean) {
    companion object {
        /** What [com.paradox.launcher.runner.NativePortBridge.copyGap] says. Null: nobody can say. */
        fun read(said: String): List<Lack>? = if (!said.startsWith("=")) null else runCatching {
            JSONArray(said.drop(1)).let { a -> List(a.length()) { a.getJSONObject(it) } }
                .map { Lack(it.getString("path"), it.getLong("size"), it.getString("blake3"), it.optString("at").ifEmpty { null }, it.getBoolean("must")) }
        }.getOrNull()
    }
}

/**
 * Nobody is asked for a game twice. What an older copy lacks comes straight from whoever made it: the signed pack of the game
 * says where they offer it and which file it has to be, so a changed one is never taken. Nothing of it ever lies with us.
 *
 * It waits here, named by its hash, until the native side has added it to the player's own file. [root] isn't the cache: Android may empty that.
 */
class MakersFiles(private val root: File, private val open: (String) -> InputStream = ::web) {
    fun of(game: String) = File(root, SkinPlace.safe(game))

    /** Loads what isn't here yet. Gives back what didn't come, and why. */
    fun fetch(game: String, lacks: List<Lack>, told: (Long, Long) -> Unit = { _, _ -> }, stop: () -> Boolean = { false }): Map<Lack, Exception> {
        val into = of(game).apply { mkdirs() }
        // Another version's leftovers.
        into.listFiles { f -> lacks.none { it.hash == f.name } }?.forEach { it.delete() }
        val open = lacks.filter { it.at != null && HASH.matches(it.hash) }.distinctBy { it.hash }
        val (here, missing) = open.partition { File(into, it.hash).length() == it.size && File(into, it.hash).isFile }
        val total = open.sumOf { it.size }
        val done = AtomicLong(here.sumOf { it.size })
        val needs = missing.sumOf { it.size } + RESERVE
        if (missing.isNotEmpty() && into.usableSpace < needs) throw FeedException("Not enough space: needs ${mb(needs)}, ${mb(into.usableSpace)} free")
        val failed = ConcurrentHashMap<Lack, Exception>()
        val stopped = AtomicBoolean(false)
        val few = Executors.newFixedThreadPool(AT_ONCE)
        for (one in missing) few.execute {
            try { if (!stopped.get()) load(one, File(into, one.hash), { done.addAndGet(it) }) { stopped.get() } } catch (e: Exception) { failed[one] = e }
        }
        few.shutdown()
        while (!few.awaitTermination(200, TimeUnit.MILLISECONDS)) { if (stop()) stopped.set(true); told(done.get(), total) }
        if (stopped.get()) throw UpdateCancelled()
        told(done.get(), total)
        return failed
    }

    fun drop(game: String) { of(game).deleteRecursively() }

    private fun load(one: Lack, to: File, told: (Long) -> Unit, stop: () -> Boolean) {
        val part = File(to.path + ".partial")
        try {
            var n = 0L
            open(one.at!!).use { from ->
                part.outputStream().use { out ->
                    val b = ByteArray(1 shl 16)
                    while (true) {
                        if (stop()) throw UpdateCancelled()
                        val got = from.read(b)
                        if (got < 0) break
                        n += got
                        if (n > one.size) break
                        out.write(b, 0, got)
                        told(got.toLong())
                    }
                }
            }
            // Whether it is the right one is found out when it is added: every byte of it is compared there.
            if (n != one.size) throw FeedException("${one.at}: HTTP 404, another file lies there")
            if (!part.renameTo(to)) throw IOException("${to.name} can't be moved")
        } finally {
            part.delete()
        }
    }

    companion object {
        private const val AT_ONCE = 4
        private const val RESERVE = 64L shl 20
        private val HASH = Regex("[0-9a-f]{64}")
        private fun mb(b: Long) = "%.0f MB".format(java.util.Locale.US, b / 1048576.0)

        /** No cookies, no identifiers: that place sees an address and the file asked for, like the place where updates come from. */
        private fun web(url: String): InputStream {
            if (!url.startsWith("https://")) throw FeedException("This address isn't safe.")
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 10_000
            c.readTimeout = 30_000
            c.useCaches = false
            c.setRequestProperty("User-Agent", "Paradox")
            c.setRequestProperty("Accept-Encoding", "identity")
            val code = c.responseCode
            if (code != 200) { c.disconnect(); throw FeedException("$url: HTTP $code") }
            return c.inputStream
        }
    }
}
