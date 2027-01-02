// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.update

import org.json.JSONObject
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.BitSet
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

enum class UpdatePhase(val label: String) {
    PREPARING("Preparing"),
    CHECKING("Checking installed files"),
    COPYING("Reusing installed files"),
    DOWNLOADING("Downloading"),
    FINISHING("Finishing")
}

data class UpdateProgress(val phase: UpdatePhase, val done: Long, val total: Long, val bytesPerSecond: Long = 0L) {
    val fraction: Float get() = if (total > 0) (done.toDouble() / total).toFloat().coerceIn(0f, 1f) else 0f
}

data class UpdateResult(val target: File, val downloaded: Long, val reused: Long, val millis: Long)

/**
 * Builds the new build of a pack next to the old one from pieces it already has and byte ranges
 * of the new pack downloaded in parallel, then swaps it in with one rename.
 *
 * - Every piece, copied or downloaded, is checked against the signed index before it is
 *   written, so the result is the published file, byte for byte.
 * - The old pack stays playable until the rename; saves are never touched (they live apart from
 *   the pack, in the app's saves folder).
 * - Interrupted updates resume: `<pack>.partial` and a small state file keep the pieces done.
 * - [workDir] (app-private) keeps the piece index of each pack the updater wrote, so the next
 *   update needs no full read of the installed pack.
 */
class PackUpdater(
    private val client: FeedClient,
    private val workDir: File,
    private val connections: Int = 6
) {
    /** How often each address failed since it last worked. */
    private val misses = java.util.concurrent.ConcurrentHashMap<String, Int>()

    fun run(
        catalog: Catalog,
        entry: CatalogEntry,
        installed: File?,
        installedBuild: String?,
        target: File,
        onProgress: (UpdateProgress) -> Unit,
        cancelled: () -> Boolean,
        /** The new file is complete and right. What it needs beside itself is brought now, while the old one is still in its place. Throws: it stays there. */
        ready: (File) -> Unit = {}
    ): UpdateResult {
        val t0 = System.currentTimeMillis()
        val bases = client.bases(catalog, entry)
        misses.clear()
        onProgress(UpdateProgress(UpdatePhase.PREPARING, 0, 1))
        val newIdx = client.fetchIndex(entry, bases)
        val n = newIdx.count
        val offsets = newIdx.offsets()

        val dir = target.absoluteFile.parentFile ?: throw FeedException("No folder for ${target.name}")
        dir.mkdirs()
        val partial = File(dir, target.name + ".partial")
        val stateFile = File(workDir, "resume/${safeName(entry.id)}.json")
        val done = loadState(stateFile, entry, partial) ?: BooleanArray(n)
        val resuming = done.any { it }
        val needBytes = if (resuming) 0L else entry.size
        if (dir.usableSpace < needBytes + RESERVE_BYTES) {
            throw FeedException("Not enough space in ${dir.path}: needs ${mb(needBytes + RESERVE_BYTES)}, ${mb(dir.usableSpace)} free")
        }

        // What the installed pack holds.
        val localIdx: PieceIndex? = if (installed != null && installed.isFile) {
            loadCachedIndex(installed)
                ?: feedIndexOf(entry, installedBuild, installed, bases)
                ?: PieceIndex.ofFile(
                    installed,
                    progress = { d -> onProgress(UpdateProgress(UpdatePhase.CHECKING, d, installed.length())) },
                    cancelled = cancelled
                ).also { saveCachedIndex(installed, it) }
        } else null
        val plan = Planner.plan(
            newIdx,
            localIdx?.locations().orEmpty(),
            localIdx?.let { Planner.lengths(it) }.orEmpty(),
            done
        )

        val doneLock = Any()
        var lastSave = System.currentTimeMillis()
        fun markDone(i: Int) = synchronized(doneLock) {
            done[i] = true
            val now = System.currentTimeMillis()
            if (now - lastSave > 2_000) {
                lastSave = now
                saveState(stateFile, entry, partial, done)
            }
        }

        var downloaded = plan.fetchBytes
        RandomAccessFile(partial, "rw").use { out ->
            if (!resuming) out.setLength(entry.size)
            val ch = out.channel

            // 1. Pieces the installed pack already has, checked one by one.
            val refetch = ArrayList<FetchRange>()
            if (installed != null && plan.copies.isNotEmpty()) {
                RandomAccessFile(installed, "r").use { src ->
                    val buf = ByteArray(PieceIndex.MAX_PIECE.toInt())
                    val md = PieceIndex.sha256()
                    var copied = 0L
                    var lastReport = 0L
                    for ((i, srcOff) in plan.copies) {
                        if (cancelled()) { saveState(stateFile, entry, partial, done); throw UpdateCancelled() }
                        val len = newIdx.lens[i]
                        val ok = runCatching {
                            src.seek(srcOff)
                            src.readFully(buf, 0, len)
                            PieceIndex.key(buf, 0, len, md) == newIdx.hashOf(i)
                        }.getOrDefault(false)
                        if (ok) {
                            writeFully(ch, buf, len, offsets[i])
                            markDone(i)
                        } else {
                            refetch += FetchRange(offsets[i], len.toLong(), i, i + 1)
                        }
                        copied += len
                        if (copied - lastReport > 32L * 1024 * 1024) {
                            lastReport = copied
                            onProgress(UpdateProgress(UpdatePhase.COPYING, copied, plan.copyBytes))
                        }
                    }
                }
            }

            // 2. Everything else: byte ranges of the new pack, several connections at once.
            val ranges = plan.fetches + refetch
            val total = ranges.sumOf { it.len }
            downloaded = total
            val got = AtomicLong(0)
            val dlStart = System.currentTimeMillis()
            var lastReport = 0L
            fun report() {
                val now = System.currentTimeMillis()
                if (now - lastReport < 250) return
                lastReport = now
                val secs = (now - dlStart).coerceAtLeast(1) / 1000.0
                onProgress(UpdateProgress(UpdatePhase.DOWNLOADING, got.get(), total, (got.get() / secs).toLong()))
            }
            onProgress(UpdateProgress(UpdatePhase.DOWNLOADING, 0, total))
            if (ranges.isNotEmpty()) {
                val pool: ExecutorService = Executors.newFixedThreadPool(connections.coerceIn(1, ranges.size))
                try {
                    val jobs: List<Future<*>> = ranges.mapIndexed { k, r ->
                        pool.submit {
                            fetchRange(r, k, bases, entry, newIdx, offsets, ch, done, doneLock, ::markDone, cancelled) { bytes ->
                                got.addAndGet(bytes)
                                synchronized(this) { report() }
                            }
                        }
                    }
                    for (j in jobs) {
                        try {
                            j.get()
                        } catch (e: java.util.concurrent.ExecutionException) {
                            pool.shutdownNow()
                            pool.awaitTermination(5, TimeUnit.SECONDS)
                            runCatching { ch.force(true) }
                            synchronized(doneLock) { saveState(stateFile, entry, partial, done) }
                            throw e.cause ?: e
                        }
                    }
                } finally {
                    pool.shutdownNow()
                    pool.awaitTermination(5, TimeUnit.SECONDS)
                }
            }
            onProgress(UpdateProgress(UpdatePhase.FINISHING, 1, 1))
            if (done.any { !it }) {
                runCatching { ch.force(true) }
                saveState(stateFile, entry, partial, done)
                throw FeedException("Some parts are still missing. Try again.")
            }
            ch.force(true)
        }

        // 2b. Verify the complete staged file against the signed catalog SHA-256 before swapping.
        if (partial.length() != entry.size || FeedClient.hex(LauncherUpdate.sha256(partial)) != entry.sha256) {
            stateFile.delete()
            partial.delete()
            throw FeedException("Downloaded file failed integrity check; please retry the update")
        }

        // Should that not work, the next try begins here and loads nothing again.
        saveState(stateFile, entry, partial, done)
        ready(partial)

        // 3. Swap: one rename replaces the old pack (same folder, same file system).
        if (!partial.renameTo(target)) {
            val old = File(dir, target.name + ".old")
            old.delete()
            if (target.exists() && !target.renameTo(old)) throw FeedException("Could not replace ${target.path}")
            if (!partial.renameTo(target)) {
                if (!old.renameTo(target)) {
                    throw FeedException("Could not move the update into place (restore of ${old.name} also failed)")
                }
                throw FeedException("Could not move the update into place")
            }
            old.delete()
        }
        stateFile.delete()
        saveCachedIndex(target, newIdx)
        return UpdateResult(target, downloaded, entry.size - downloaded, System.currentTimeMillis() - t0)
    }

    private fun fetchRange(
        r: FetchRange,
        seed: Int,
        bases: List<String>,
        entry: CatalogEntry,
        idx: PieceIndex,
        offsets: LongArray,
        ch: FileChannel,
        done: BooleanArray,
        doneLock: Any,
        markDone: (Int) -> Unit,
        cancelled: () -> Boolean,
        onBytes: (Long) -> Unit
    ) {
        val buf = ByteArray(PieceIndex.MAX_PIECE.toInt())
        val md = PieceIndex.sha256()
        var lastError: Exception? = null
        for (attempt in 0 until 3 * bases.size) {
            // Queued ranges stop here after a pause, before opening a connection.
            if (cancelled()) throw UpdateCancelled()
            val first = synchronized(doneLock) { (r.first until r.end).firstOrNull { !done[it] } } ?: return
            val offset = offsets[first]
            val len = r.offset + r.len - offset
            // An address that failed twice in a row is passed over as long as another one works.
            val awake = bases.filter { (misses[it] ?: 0) < 2 }.ifEmpty { bases }
            val base = awake[(seed + attempt) % awake.size]
            try {
                client.transport.openRange(base, entry.pack, offset, len).use { input ->
                    for (i in first until r.end) {
                        if (cancelled()) throw UpdateCancelled()
                        val pieceLen = idx.lens[i]
                        readFully(input, buf, pieceLen)
                        if (PieceIndex.key(buf, 0, pieceLen, md) != idx.hashOf(i)) {
                            throw FeedException("$base${entry.pack}: bytes do not match the signed index")
                        }
                        writeFully(ch, buf, pieceLen, offsets[i])
                        markDone(i)
                        onBytes(pieceLen.toLong())
                    }
                }
                misses.remove(base)
                return
            } catch (e: UpdateCancelled) {
                throw e
            } catch (e: Exception) {
                lastError = e
                misses.merge(base, 1, Int::plus)
                if (attempt + 1 < 3 * bases.size) Thread.sleep(minOf(4_000L, 300L shl minOf(attempt, 4)))
            }
        }
        throw lastError ?: FeedException("Download failed")
    }

    /** The index the publisher keeps for an older build, when it describes this exact file. */
    private fun feedIndexOf(entry: CatalogEntry, build: String?, installed: File, bases: List<String>): PieceIndex? {
        if (build.isNullOrBlank()) return null
        for (b in bases) {
            val idx = runCatching { PieceIndex.decode(client.transport.get(b, entry.indexPathFor(build))) }.getOrNull()
            // Not signed, and not needed to be: every piece copied with it is checked against the
            // new build's signed index, so a wrong one only costs extra downloads.
            if (idx != null) return idx.takeIf { it.fileSize == installed.length() }
        }
        return null
    }

    private fun cacheFiles(pack: File): Pair<File, File> {
        val key = FeedClient.hex(FeedClient.sha256(pack.absolutePath.toByteArray())).take(20)
        val d = File(workDir, "index")
        return File(d, "$key.pidx") to File(d, "$key.json")
    }

    private fun loadCachedIndex(pack: File): PieceIndex? = runCatching {
        val (idxFile, metaFile) = cacheFiles(pack)
        val meta = JSONObject(metaFile.readText())
        if (meta.getString("path") != pack.absolutePath || meta.getLong("size") != pack.length() ||
            meta.getLong("mtime") != pack.lastModified()
        ) return null
        PieceIndex.decode(idxFile.readBytes()).takeIf { it.fileSize == pack.length() }
    }.getOrNull()

    private fun saveCachedIndex(pack: File, idx: PieceIndex) {
        runCatching {
            val (idxFile, metaFile) = cacheFiles(pack)
            idxFile.parentFile?.mkdirs()
            idxFile.writeBytes(idx.encode())
            metaFile.writeText(
                JSONObject().put("path", pack.absolutePath).put("size", pack.length()).put("mtime", pack.lastModified()).toString()
            )
        }
    }

    private fun loadState(stateFile: File, entry: CatalogEntry, partial: File): BooleanArray? = runCatching {
        if (!partial.isFile || partial.length() != entry.size) return null
        val j = JSONObject(stateFile.readText())
        if (j.getString("sha256") != entry.sha256 || j.getString("partial") != partial.absolutePath) return null
        if (j.has("size") && j.getLong("size") != entry.size) return null
        val bits = BitSet.valueOf(java.util.Base64.getDecoder().decode(j.getString("done")))
        val n = j.getInt("count")
        if (n <= 0) return null
        BooleanArray(n) { bits[it] }
    }.getOrNull()

    private fun saveState(stateFile: File, entry: CatalogEntry, partial: File, done: BooleanArray) {
        runCatching {
            val bits = BitSet(done.size)
            done.forEachIndexed { i, d -> if (d) bits.set(i) }
            stateFile.parentFile?.mkdirs()
            val tmp = File(stateFile.path + ".partial")
            tmp.writeText(
                JSONObject()
                    .put("sha256", entry.sha256)
                    .put("size", entry.size)
                    .put("partial", partial.absolutePath)
                    .put("count", done.size)
                    .put("done", java.util.Base64.getEncoder().encodeToString(bits.toByteArray()))
                    .toString()
            )
            if (!tmp.renameTo(stateFile)) {
                val bak = File(stateFile.path + ".bak")
                val had = stateFile.exists()
                if (had) { bak.delete(); stateFile.renameTo(bak) }
                if (!tmp.renameTo(stateFile)) {
                    if (had && bak.exists()) bak.renameTo(stateFile)
                    tmp.delete()
                } else if (had) {
                    bak.delete()
                }
            }
        }
    }

    /** Removes a half-finished update of [entry] (its `.partial` and resume state). */
    fun discard(entry: CatalogEntry, target: File) {
        File(target.absoluteFile.parentFile, target.name + ".partial").delete()
        File(workDir, "resume/${safeName(entry.id)}.json").delete()
    }

    /** True when an interrupted update of [entry] into [target] can be resumed. */
    fun hasResumable(entry: CatalogEntry, target: File): Boolean =
        loadState(File(workDir, "resume/${safeName(entry.id)}.json"), entry, File(target.absoluteFile.parentFile, target.name + ".partial")) != null

    /**
     * Where an interrupted download of this exact build of [entry] was going, if it can be resumed
     * (after a restart too). Null when there is none, or it was for another build.
     */
    fun resumeTarget(entry: CatalogEntry): File? = runCatching {
        val j = JSONObject(File(workDir, "resume/${safeName(entry.id)}.json").readText())
        val partial = File(j.getString("partial"))
        if (j.getString("sha256") != entry.sha256 || !partial.name.endsWith(".partial")) return null
        File(partial.parentFile, partial.name.removeSuffix(".partial")).takeIf { hasResumable(entry, it) }
    }.getOrNull()

    companion object {
        /** Kept free beyond the pack itself, so the device is not filled to the last byte. */
        const val RESERVE_BYTES = 64L * 1024 * 1024

        fun safeName(id: String) = id.map { if (it.isLetterOrDigit() || it == '_' || it == '-' || it == '.') it else '_' }.joinToString("")

        private fun mb(b: Long) = "%.0f MB".format(java.util.Locale.US, b / 1048576.0)

        private fun readFully(input: InputStream, buf: ByteArray, len: Int) {
            var at = 0
            while (at < len) {
                val r = input.read(buf, at, len - at)
                if (r < 0) throw EOFException("connection closed early")
                at += r
            }
        }

        private fun writeFully(ch: FileChannel, buf: ByteArray, len: Int, pos: Long) {
            val bb = ByteBuffer.wrap(buf, 0, len)
            var p = pos
            while (bb.hasRemaining()) p += ch.write(bb, p)
        }
    }
}
