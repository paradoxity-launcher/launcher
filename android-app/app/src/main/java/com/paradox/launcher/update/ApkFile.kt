// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.update

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.Inflater

/** What the launcher reads from an APK: who it is, which version, and who signed it. */
data class ApkInfo(
    val packageName: String,
    /** `versionCodeMajor << 32 | versionCode`, like `PackageInfo.longVersionCode`. */
    val versionCode: Long,
    val versionName: String,
    /** SHA-256 (hex) of each signer's certificate, sorted; empty without a v2/v3 signature. */
    val signers: List<String>
)

/**
 * Reads APKs the same way as the publisher's `paradox feed publish-apk`
 * (paradox-cli/src/apk.rs):
 * - the zip's entries, to cut an APK into pieces at the same places ([zipRegions]);
 * - the compiled AndroidManifest.xml, for package and versionCode;
 * - the APK signing block (v3 when present, else v2), for the signer certificates.
 *
 * Nothing here checks a signature: Android does that when it installs the APK. The launcher
 * compares certificates beforehand so it never offers or installs an APK Android would refuse.
 */
object ApkFile {
    class Entry(val name: String, val method: Int, val compSize: Long, val size: Long, val headerOffset: Long, val dataOffset: Long)
    class Dir(val entries: List<Entry>, val cdOffset: Long, val cdSize: Long, val eocdOffset: Long)

    private const val EOCD_SIG = 0x06054b50
    private const val CEN_SIG = 0x02014b50
    private const val LOC_SIG = 0x04034b50
    private const val EOCD_LEN = 22
    private val SIG_BLOCK_MAGIC = "APK Sig Block 42".toByteArray(Charsets.US_ASCII)
    private const val SIG_V2 = 0x7109871a
    private const val SIG_V3 = 0xf05368c0.toInt()
    private const val ATTR_VERSION_CODE = 0x0101021b
    private const val ATTR_VERSION_NAME = 0x0101021c
    private const val ATTR_VERSION_CODE_MAJOR = 0x01010576

    private fun le(b: ByteArray): ByteBuffer = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
    private fun u16(b: ByteBuffer, at: Int): Int = b.getShort(at).toInt() and 0xffff
    private fun u32(b: ByteBuffer, at: Int): Long = b.getInt(at).toLong() and 0xffffffffL

    private fun readAt(raf: RandomAccessFile, off: Long, buf: ByteArray) {
        raf.seek(off)
        raf.readFully(buf)
    }

    /**
     * The zip's central directory, each entry's local header checked. Any inconsistency throws
     * (no partial result), exactly where the publisher's reader gives up too.
     */
    fun readDir(raf: RandomAccessFile, size: Long): Dir {
        require(size >= EOCD_LEN) { "too small for a zip" }
        // The end record: the last one whose comment runs exactly to the end of the file.
        val tailLen = minOf(size, EOCD_LEN + 0xffffL).toInt()
        val tailStart = size - tailLen
        val tail = ByteArray(tailLen).also { readAt(raf, tailStart, it) }
        val t = le(tail)
        var e = -1
        var i = tailLen - EOCD_LEN
        while (i >= 0) {
            if (t.getInt(i) == EOCD_SIG && i + EOCD_LEN + u16(t, i + 20) == tailLen) { e = i; break }
            i--
        }
        require(e >= 0) { "no zip end record" }
        val cdSize = u32(t, e + 12)
        val cdOffset = u32(t, e + 16)
        val eocdOffset = tailStart + e
        // Also refuses zip64 (offsets of 0xffffffff): APKs are far smaller.
        require(cdOffset + cdSize <= eocdOffset) { "central directory outside the file" }
        val cd = ByteArray(cdSize.toInt()).also { readAt(raf, cdOffset, it) }
        val c = le(cd)
        val loc = ByteArray(30)
        val l = le(loc)
        val entries = ArrayList<Entry>()
        var p = 0
        while (p < cd.size) {
            require(p + 46 <= cd.size && c.getInt(p) == CEN_SIG) { "broken central directory" }
            val n = u16(c, p + 28)
            val x = u16(c, p + 30)
            val k = u16(c, p + 32)
            require(p + 46 + n + x + k <= cd.size) { "broken central directory" }
            val headerOffset = u32(c, p + 42)
            val compSize = u32(c, p + 20)
            require(headerOffset + 30 <= cdOffset) { "local header outside the file" }
            readAt(raf, headerOffset, loc)
            require(l.getInt(0) == LOC_SIG) { "broken local header" }
            val dataOffset = headerOffset + 30 + u16(l, 26) + u16(l, 28)
            require(dataOffset + compSize <= cdOffset) { "entry data outside the file" }
            entries += Entry(String(cd, p + 46, n, Charsets.UTF_8), u16(c, p + 10), compSize, u32(c, p + 24), headerOffset, dataOffset)
            p += 46 + n + x + k
        }
        return Dir(entries, cdOffset, cdSize, eocdOffset)
    }

    /**
     * Piece boundaries of a zip: each entry's local header, each entry's data, the central
     * directory and the end record. An unchanged entry gives the same pieces wherever it moved.
     */
    fun zipRegions(raf: RandomAccessFile, size: Long): List<Pair<Long, Long>> {
        val dir = readDir(raf, size)
        val out = ArrayList<Pair<Long, Long>>(dir.entries.size * 2 + 2)
        for (e in dir.entries) {
            out += e.headerOffset to (e.dataOffset - e.headerOffset)
            out += e.dataOffset to e.compSize
        }
        out += dir.cdOffset to dir.cdSize
        out += dir.eocdOffset to (size - dir.eocdOffset)
        return out
    }

    /** An entry's bytes, inflated, at most [limit] of them. */
    fun readEntry(raf: RandomAccessFile, e: Entry, limit: Int = 16 shl 20): ByteArray {
        require(e.compSize <= Int.MAX_VALUE) { "${e.name} is too large" }
        val comp = ByteArray(e.compSize.toInt()).also { readAt(raf, e.dataOffset, it) }
        return when (e.method) {
            0 -> if (comp.size <= limit) comp else comp.copyOf(limit)
            8 -> {
                val inf = Inflater(true)
                try {
                    inf.setInput(comp)
                    val out = ByteArrayOutputStream(minOf(e.size, limit.toLong()).toInt())
                    val buf = ByteArray(64 * 1024)
                    while (!inf.finished() && out.size() < limit) {
                        val n = inf.inflate(buf, 0, minOf(buf.size, limit - out.size()))
                        if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                } finally {
                    inf.end()
                }
            }
            else -> throw FeedException("${e.name}: compression method ${e.method}")
        }
    }

    // ---- AndroidManifest.xml (binary XML) -----------------------------------------------------

    /** The strings of a binary XML string pool chunk (UTF-8 or UTF-16). */
    fun stringPool(chunk: ByteArray): List<String> {
        val b = le(chunk)
        require(chunk.size >= 28) { "broken string pool" }
        val header = u16(b, 2)
        val count = u32(b, 8)
        val utf8 = (b.getInt(16) and 0x100) != 0
        val start = u32(b, 20)
        require(header + count * 4 <= chunk.size) { "broken string pool" }
        return List(count.toInt()) { i ->
            val at = start + u32(b, header + i * 4)
            require(at < chunk.size) { "broken string pool" }
            var p = at.toInt()
            if (utf8) {
                // Length in characters, then in bytes; each 1 byte, or 2 when the high bit is set.
                fun len(): Int {
                    require(p < chunk.size) { "broken string pool" }
                    val b0 = chunk[p++].toInt() and 0xff
                    if (b0 and 0x80 == 0) return b0
                    require(p < chunk.size) { "broken string pool" }
                    return ((b0 and 0x7f) shl 8) or (chunk[p++].toInt() and 0xff)
                }
                len()
                val n = len()
                require(p + n <= chunk.size) { "broken string pool" }
                String(chunk, p, n, Charsets.UTF_8)
            } else {
                // Length in UTF-16 units: one u16, or two when the high bit is set.
                require(p + 2 <= chunk.size) { "broken string pool" }
                var n = u16(b, p)
                p += 2
                if (n and 0x8000 != 0) {
                    require(p + 2 <= chunk.size) { "broken string pool" }
                    n = ((n and 0x7fff) shl 16) or u16(b, p)
                    p += 2
                }
                require(p.toLong() + 2L * n <= chunk.size) { "broken string pool" }
                String(chunk, p, 2 * n, Charsets.UTF_16LE)
            }
        }
    }

    data class Manifest(val packageName: String, val versionCode: Long, val versionName: String)

    /** Package, versionCode and versionName from a compiled AndroidManifest.xml. */
    fun parseManifest(xml: ByteArray): Manifest {
        val b = le(xml)
        require(xml.size >= 8 && u16(b, 0) == 0x0003) { "AndroidManifest.xml is not binary XML" }
        val total = minOf(u32(b, 4), xml.size.toLong()).toInt()
        var strings: List<String> = emptyList()
        var resIds = IntArray(0)
        var p = u16(b, 2)
        while (p + 8 <= total) {
            val type = u16(b, p)
            val header = u16(b, p + 2)
            val size = u32(b, p + 4)
            require(size >= 8 && header <= size && p + size <= total) { "AndroidManifest.xml: broken chunk" }
            val chunk = xml.copyOfRange(p, p + size.toInt())
            when (type) {
                0x0001 -> strings = stringPool(chunk)
                0x0180 -> le(chunk).let { cb -> resIds = IntArray((chunk.size - header) / 4) { cb.getInt(header + 4 * it) } }
                0x0102 -> return manifestElement(chunk, header, strings, resIds)
            }
            p += size.toInt()
        }
        throw FeedException("AndroidManifest.xml has no <manifest> element")
    }

    private fun manifestElement(chunk: ByteArray, ext: Int, strings: List<String>, resIds: IntArray): Manifest {
        val b = le(chunk)
        require(ext + 20 <= chunk.size) { "AndroidManifest.xml: broken <manifest> element" }
        fun str(i: Long): String? = if (i >= 0 && i < strings.size) strings[i.toInt()] else null
        require(str(u32(b, ext + 4)) == "manifest") { "AndroidManifest.xml does not start with <manifest>" }
        val attrStart = u16(b, ext + 8)
        val attrSize = u16(b, ext + 10)
        val count = u16(b, ext + 12)
        require(attrSize >= 20 && ext + attrStart + count * attrSize <= chunk.size) { "AndroidManifest.xml: broken <manifest> element" }
        var pkg = ""
        var name = ""
        var code = 0L
        var major = 0L
        for (k in 0 until count) {
            val a = ext + attrStart + k * attrSize
            val nameIdx = u32(b, a + 4)
            val raw = u32(b, a + 8)
            val dataType = chunk[a + 15].toInt() and 0xff
            val data = u32(b, a + 16)
            fun stringValue(): String? = str(raw) ?: if (dataType == 0x03) str(data) else null
            fun intValue(): Long? = when (dataType) {
                0x10, 0x11 -> data
                0x03 -> str(data)?.trim()?.toLongOrNull()
                else -> str(raw)?.trim()?.toLongOrNull()
            }
            val resId = if (nameIdx < resIds.size) resIds[nameIdx.toInt()] else null
            when {
                resId == ATTR_VERSION_CODE -> code = intValue() ?: throw FeedException("AndroidManifest.xml: unreadable versionCode")
                resId == ATTR_VERSION_CODE_MAJOR -> major = intValue() ?: 0L
                resId == ATTR_VERSION_NAME -> name = stringValue().orEmpty()
                str(nameIdx) == "package" -> pkg = stringValue().orEmpty()
            }
        }
        require(pkg.isNotEmpty()) { "AndroidManifest.xml has no package name" }
        return Manifest(pkg, (major shl 32) or (code and 0xffffffffL), name)
    }

    // ---- APK signing block (signature schemes v2 and v3) ---------------------------------------

    /** Reads length-prefixed (u32 LE) fields of [buf] from [start] until [end]. */
    private class Lp(val buf: ByteArray, var p: Int, val end: Int) {
        fun next(): Lp {
            require(p + 4 <= end) { "truncated signing block" }
            val n = le(buf).getInt(p).toLong() and 0xffffffffL
            p += 4
            require(p + n <= end) { "truncated signing block" }
            return Lp(buf, p, p + n.toInt()).also { p += n.toInt() }
        }
        fun hasMore() = p < end
        fun bytes(): ByteArray = buf.copyOfRange(p, end)
    }

    /**
     * SHA-256 (hex) of each signer's certificate, sorted: from the v3 scheme when present (what
     * Android uses), else v2. Empty when the APK has neither (v1-only or unsigned).
     */
    fun signers(raf: RandomAccessFile, cdOffset: Long): List<String> {
        if (cdOffset < 32) return emptyList()
        val foot = ByteArray(24).also { readAt(raf, cdOffset - 24, it) }
        if (!foot.copyOfRange(8, 24).contentEquals(SIG_BLOCK_MAGIC)) return emptyList()
        val blockSize = le(foot).getLong(0)
        require(blockSize in 32..(64L shl 20) && blockSize + 8 <= cdOffset) { "broken APK signing block" }
        val block = ByteArray((blockSize + 8).toInt()).also { readAt(raf, cdOffset - blockSize - 8, it) }
        val bb = le(block)
        require(bb.getLong(0) == blockSize) { "broken APK signing block" }
        val end = block.size - 24
        var v2: Lp? = null
        var v3: Lp? = null
        var p = 8
        while (p < end) {
            require(p + 12 <= end) { "broken APK signing block" }
            val len = bb.getLong(p)
            require(len >= 4 && len <= end - p - 8) { "broken APK signing block" }
            val value = Lp(block, p + 12, p + 8 + len.toInt())
            when (bb.getInt(p + 8)) {
                SIG_V2 -> v2 = value
                SIG_V3 -> v3 = value
            }
            p += 8 + len.toInt()
        }
        val scheme = v3 ?: v2 ?: return emptyList()
        val md = MessageDigest.getInstance("SHA-256")
        val out = sortedSetOf<String>()
        val signerSeq = scheme.next()
        while (signerSeq.hasMore()) {
            // signer: signed data, ...; signed data: digests, certificates, ...
            val signed = signerSeq.next().next()
            signed.next()
            val certs = signed.next()
            if (certs.hasMore()) out += FeedClient.hex(md.digest(certs.next().bytes()))
        }
        return out.toList()
    }

    /** Package, version and signers of [file]. Throws [FeedException] when it is not a readable APK. */
    fun read(file: File): ApkInfo = try {
        RandomAccessFile(file, "r").use { raf ->
            val dir = readDir(raf, raf.length())
            val entry = dir.entries.firstOrNull { it.name == "AndroidManifest.xml" }
                ?: throw FeedException("${file.name} is not an APK: no AndroidManifest.xml")
            val m = parseManifest(readEntry(raf, entry))
            ApkInfo(m.packageName, m.versionCode, m.versionName, signers(raf, dir.cdOffset))
        }
    } catch (e: FeedException) {
        throw e
    } catch (e: Exception) {
        throw FeedException("${file.name} is not a readable APK: ${e.message}")
    }
}
