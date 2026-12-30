// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.update

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import org.json.JSONObject

/**
 * A pack split at its natural boundaries (header, dictionary, each stored chunk, art, tables),
 * or an APK split at its zip entries, each piece listed with its length and hash. Same format and cutting rules as the publisher's
 * `paradox feed` (paradox-cli/src/pieces.rs):
 *
 * gzip of: "PXIDX01\0", u64 file size, [32] SHA-256 of the file, u32 count,
 * count × (u32 length, [16] first 16 bytes of the piece's SHA-256). All little-endian.
 */
class PieceIndex(
    val fileSize: Long,
    val fileSha256: ByteArray,
    val lens: IntArray,
    /** Two longs per piece: the 16-byte hash as (high, low). */
    private val hashWords: LongArray
) {
    val count: Int get() = lens.size

    fun hashOf(i: Int): PieceKey = PieceKey(hashWords[2 * i], hashWords[2 * i + 1])

    fun offsets(): LongArray {
        val out = LongArray(lens.size)
        var at = 0L
        for (i in lens.indices) { out[i] = at; at += lens[i] }
        return out
    }

    /** Piece hash → offset of those bytes in this file (first occurrence). */
    fun locations(): Map<PieceKey, Long> {
        val map = HashMap<PieceKey, Long>(lens.size * 2)
        val offs = offsets()
        for (i in lens.indices) map.putIfAbsent(hashOf(i), offs[i])
        return map
    }

    fun encode(): ByteArray {
        val raw = ByteBuffer.allocate(52 + lens.size * 20).order(ByteOrder.LITTLE_ENDIAN)
        raw.put(MAGIC).putLong(fileSize).put(fileSha256).putInt(lens.size)
        for (i in lens.indices) {
            raw.putInt(lens[i])
            raw.order(ByteOrder.BIG_ENDIAN).putLong(hashWords[2 * i]).putLong(hashWords[2 * i + 1]).order(ByteOrder.LITTLE_ENDIAN)
        }
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(raw.array()) }
        return out.toByteArray()
    }

    companion object {
        val MAGIC = "PXIDX01\u0000".toByteArray(Charsets.US_ASCII)
        /** Regions with no structure (and very large art) are cut into pieces of at most this. */
        const val MAX_PIECE = 4L * 1024 * 1024
        /** Held pieces between two missing ones are downloaded anyway when together this small. */
        const val FETCH_GAP_MAX = 64L * 1024
        /** Longest single range request; big downloads are spread over several connections. */
        const val FETCH_RANGE_MAX = 16L * 1024 * 1024

        private const val HEADER_SIZE = 80
        private const val CHUNK_ENTRY_SIZE = 52

        fun decode(gz: ByteArray): PieceIndex {
            val raw = GZIPInputStream(ByteArrayInputStream(gz)).use { it.readBytes() }
            require(raw.size >= 52 && raw.copyOfRange(0, 8).contentEquals(MAGIC)) { "not a piece index" }
            val bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
            val size = bb.getLong(8)
            val sha = raw.copyOfRange(16, 48)
            val count = bb.getInt(48)
            require(count >= 0 && raw.size.toLong() == 52L + count.toLong() * 20) { "piece index is truncated" }
            val lens = IntArray(count)
            val words = LongArray(count * 2)
            val be = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN)
            var total = 0L
            for (i in 0 until count) {
                val at = 52 + i * 20
                lens[i] = bb.getInt(at)
                require(lens[i] > 0) { "empty piece" }
                total += lens[i]
                words[2 * i] = be.getLong(at + 4)
                words[2 * i + 1] = be.getLong(at + 12)
            }
            require(total == size) { "piece lengths do not add up to the file size" }
            return PieceIndex(size, sha, lens, words)
        }

        fun key(bytes: ByteArray, off: Int = 0, len: Int = bytes.size, md: MessageDigest = sha256()): PieceKey {
            md.reset()
            md.update(bytes, off, len)
            val d = md.digest()
            val be = ByteBuffer.wrap(d).order(ByteOrder.BIG_ENDIAN)
            return PieceKey(be.getLong(0), be.getLong(8))
        }

        fun sha256(): MessageDigest = MessageDigest.getInstance("SHA-256")

        /**
         * Where [file] is cut: at every region of a pack (header, dictionary, each stored chunk,
         * art, chunk table, manifest, QuickMeta) or of a zip such as an APK (each entry's header
         * and data, the central directory, the end record), then any stretch longer than
         * [MAX_PIECE] in [MAX_PIECE] steps. Anything else is cut in plain steps.
         */
        fun cutPoints(raf: RandomAccessFile, size: Long): LongArray {
            val cuts = ArrayList<Long>()
            cuts += 0L
            cuts += size
            val regions = runCatching { packRegions(raf, size) }.getOrNull()
                ?: runCatching { ApkFile.zipRegions(raf, size) }.getOrNull()
            regions?.forEach { (start, len) ->
                if (len > 0 && start < size) {
                    cuts += start
                    cuts += minOf(start + len, size)
                }
            }
            val sorted = cuts.distinct().sorted()
            val out = ArrayList<Long>(sorted.size + 16)
            for (k in 0 until sorted.size - 1) {
                var at = sorted[k]
                while (at < sorted[k + 1]) {
                    out += at
                    at += minOf(MAX_PIECE, sorted[k + 1] - at)
                }
            }
            out += size
            return out.toLongArray()
        }

        private fun packRegions(raf: RandomAccessFile, size: Long): List<Pair<Long, Long>> {
            require(size >= HEADER_SIZE)
            val hb = ByteArray(HEADER_SIZE)
            raf.seek(0)
            raf.readFully(hb)
            val h = ByteBuffer.wrap(hb).order(ByteOrder.LITTLE_ENDIAN)
            val crc = java.util.zip.CRC32().apply { update(hb, 0, 76) }.value.toInt()
            require(h.getInt(76) == crc) { "header checksum" }
            val dictOff = h.getLong(16); val dictLen = h.getInt(24).toLong() and 0xffffffffL
            val count = h.getInt(28).toLong() and 0xffffffffL
            val tableOff = h.getLong(32)
            val manOff = h.getLong(40); val manLen = h.getInt(48).toLong() and 0xffffffffL
            val metaOff = h.getLong(56); val metaLen = h.getInt(64).toLong() and 0xffffffffL
            val tableLen = count * CHUNK_ENTRY_SIZE
            require(tableOff + tableLen <= size && metaOff + metaLen <= size && tableLen < Int.MAX_VALUE)
            val regions = ArrayList<Pair<Long, Long>>((count + 8).toInt())
            regions += 0L to HEADER_SIZE.toLong()
            regions += dictOff to dictLen
            regions += tableOff to tableLen
            regions += manOff to manLen
            regions += metaOff to metaLen
            val table = ByteArray(tableLen.toInt())
            raf.seek(tableOff)
            raf.readFully(table)
            val t = ByteBuffer.wrap(table).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until count.toInt()) {
                val at = i * CHUNK_ENTRY_SIZE
                regions += t.getLong(at) to (t.getInt(at + 8).toLong() and 0xffffffffL)
            }
            val meta = ByteArray(metaLen.toInt())
            raf.seek(metaOff)
            raf.readFully(meta)
            runCatching { JSONObject(String(meta, Charsets.UTF_8)).optJSONObject("art") }.getOrNull()?.let { art ->
                for (slot in listOf("cover", "fanart", "icon")) {
                    val b = art.optJSONObject(slot) ?: continue
                    regions += b.optLong("offset") to b.optLong("len")
                }
            }
            return regions
        }

        /**
         * Cuts [file] into pieces and hashes them (one read). [progress] gets bytes done;
         * [cancelled] is polled between pieces.
         */
        fun ofFile(file: File, progress: (Long) -> Unit = {}, cancelled: () -> Boolean = { false }): PieceIndex {
            RandomAccessFile(file, "r").use { raf ->
                val size = raf.length()
                val cuts = cutPoints(raf, size)
                val n = cuts.size - 1
                val lens = IntArray(n)
                val words = LongArray(n * 2)
                val whole = sha256()
                val md = sha256()
                val buf = ByteArray(MAX_PIECE.toInt())
                raf.seek(0)
                for (i in 0 until n) {
                    if (cancelled()) throw UpdateCancelled()
                    val len = (cuts[i + 1] - cuts[i]).toInt()
                    raf.readFully(buf, 0, len)
                    whole.update(buf, 0, len)
                    val k = key(buf, 0, len, md)
                    lens[i] = len
                    words[2 * i] = k.hi
                    words[2 * i + 1] = k.lo
                    progress(cuts[i + 1])
                }
                return PieceIndex(size, whole.digest(), lens, words)
            }
        }

        /** Test helper: an index from explicit lengths and hashes. */
        internal fun of(lens: IntArray, keys: List<PieceKey>): PieceIndex {
            val words = LongArray(keys.size * 2)
            keys.forEachIndexed { i, k -> words[2 * i] = k.hi; words[2 * i + 1] = k.lo }
            return PieceIndex(lens.sumOf { it.toLong() }, ByteArray(32), lens, words)
        }
    }
}

/** First 16 bytes of a piece's SHA-256, as two longs (cheap map key). */
data class PieceKey(val hi: Long, val lo: Long)

/** A byte range of the new file to download: pieces [first] until [end]. */
data class FetchRange(val offset: Long, val len: Long, val first: Int, val end: Int)

class UpdatePlan(
    /** (piece of the new file, offset of the same bytes in the local file) */
    val copies: List<Pair<Int, Long>>,
    val fetches: List<FetchRange>,
    val copyBytes: Long,
    val fetchBytes: Long
)

class UpdateCancelled : Exception("cancelled")

object Planner {
    /**
     * Which pieces of [new] come from the local file ([local]: hash → offset; a hit only counts
     * when the lengths agree, which the copy step checks again by hash) and which byte ranges
     * to download. Pieces with [done] set are skipped (resuming).
     */
    fun plan(new: PieceIndex, local: Map<PieceKey, Long>, localLens: Map<PieceKey, Int>, done: BooleanArray? = null): UpdatePlan {
        val n = new.count
        val offsets = new.offsets()
        fun skip(i: Int) = done != null && done[i]
        val have = arrayOfNulls<Long>(n)
        for (i in 0 until n) {
            val k = new.hashOf(i)
            val off = local[k]
            if (off != null && localLens[k] == new.lens[i]) have[i] = off
        }
        // A short run of held pieces between two missing ones: download it with them.
        var i = 0
        while (i < n) {
            if (have[i] == null || skip(i)) { i++; continue }
            val start = i
            var run = 0L
            while (i < n && have[i] != null && !skip(i)) { run += new.lens[i]; i++ }
            fun missing(k: Int) = have[k] == null && !skip(k)
            if (start > 0 && i < n && missing(start - 1) && missing(i) && run <= PieceIndex.FETCH_GAP_MAX) {
                for (k in start until i) have[k] = null
            }
        }
        val copies = ArrayList<Pair<Int, Long>>()
        val fetches = ArrayList<FetchRange>()
        var copyBytes = 0L
        var fetchBytes = 0L
        i = 0
        while (i < n) {
            if (skip(i)) { i++; continue }
            val src = have[i]
            if (src != null) {
                copies += i to src
                copyBytes += new.lens[i]
                i++
                continue
            }
            val first = i
            var len = 0L
            while (i < n && have[i] == null && !skip(i) && (len == 0L || len + new.lens[i] <= PieceIndex.FETCH_RANGE_MAX)) {
                len += new.lens[i]
                i++
            }
            fetchBytes += len
            fetches += FetchRange(offsets[first], len, first, i)
        }
        return UpdatePlan(copies, fetches, copyBytes, fetchBytes)
    }

    /** Hash → length for every piece of [idx], to pair with [PieceIndex.locations]. */
    fun lengths(idx: PieceIndex): Map<PieceKey, Int> {
        val map = HashMap<PieceKey, Int>(idx.count * 2)
        for (i in 0 until idx.count) map.putIfAbsent(idx.hashOf(i), idx.lens[i])
        return map
    }
}
