// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.saves

import com.paradox.launcher.social.hex
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A file of a save, by the name it has in a backup: `saves/...`, or `meta/...` for what the launcher notes about it. Without [open] it is a folder. */
class SaveEntry(val path: String, val time: Long, val size: Long = 0, val open: (() -> InputStream)?)

/** A piece on its way. [box]: the locked bytes, made when the cloud asks for them. */
class SavePiece(val size: Int, val box: () -> ByteArray)

/** A version on its way: what it says about itself, and its locked pieces by name. */
class SavePack(val lid: SaveLid, val pieces: Map<String, SavePiece>)

/** The save is more than the cloud takes for one game. */
class SaveTooBig : IOException("too big")

/**
 * Cuts a save into pieces and puts it together again. All files are read as one long row, and it is cut where the content itself says so. So
 * something new in the middle changes the piece it is in, and all others keep their names and stay where they are.
 */
object SavePacker {
    const val MOST_BYTES = 8L shl 20
    const val MOST_PIECES = 1000

    /** How long a piece is before it is packed: mostly about 160 KB. The longer, the better it packs, and the more is sent again when a little changes. */
    private const val LEAST_CUT = 32 shl 10
    private const val MOST_CUT = 384 shl 10
    /** A file of its own size, so that it keeps its pieces whatever happens to the small ones beside it. */
    private const val OWN = 64 shl 10
    private const val WHERE = ((1L shl 17) - 1) shl 40
    /** What the server takes, with the lock around it. */
    private const val MOST_BOX = 60 shl 10
    /** After so much new the rest is packed faster: a first big save shouldn't keep a phone busy for long. */
    private const val CAREFUL = 8 shl 20

    /** A number for each byte that has nothing to do with its neighbours. The same on every device, or pieces would never be cut alike. */
    private val GEAR = LongArray(256).also { all ->
        var x = 0x5061726164_6f78L
        for (i in all.indices) {
            x += -0x61c8864680b583ebL
            var z = x
            z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
            z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
            all[i] = z xor (z ushr 31)
        }
    }

    private class Cutter(private val done: (ByteArray, Int) -> Unit) {
        private val b = ByteArray(MOST_CUT)
        private var n = 0
        private var h = 0L
        fun add(from: ByteArray, size: Int) {
            for (i in 0 until size) {
                val c = from[i]
                b[n++] = c
                h = (h shl 1) + GEAR[c.toInt() and 255]
                if (n >= LEAST_CUT && (h and WHERE) == 0L || n == MOST_CUT) end()
            }
        }
        fun end() { if (n > 0) done(b, n); n = 0; h = 0 }
    }

    private fun sha() = MessageDigest.getInstance("SHA-256")

    /** Stands for everything in it. When something was written plays no part: many games write the same thing again and again. */
    fun contentOf(sums: List<Pair<String, String>>): String {
        val all = sha()
        for ((path, sum) in sums.sortedBy { it.first }) all.update("$path\n$sum\n".toByteArray())
        return hex(all.digest()).take(32)
    }

    /** What is in every file, in the order of their names. Folders have nothing in them. */
    fun sums(entries: List<SaveEntry>): List<Pair<String, String>> {
        val b = ByteArray(64 shl 10)
        return entries.sortedBy { it.path }.map { e ->
            e.path to (e.open?.invoke()?.use { s -> sha().let { one -> while (true) { val n = s.read(b); if (n < 0) break; one.update(b, 0, n) }; hex(one.digest()).take(SUM) } } ?: "")
        }
    }

    fun pack(entries: List<SaveEntry>, key: SaveKey, goals: JSONObject, book: PieceBook, lid: (index: List<String>, bytes: Long) -> SaveLid): SavePack {
        val pieces = LinkedHashMap<String, SavePiece>()
        var weight = 0L
        fun send(name: String, size: Int, box: () -> ByteArray) {
            if (name in pieces) return
            pieces[name] = SavePiece(size, box)
            weight += size
            if (weight > MOST_BYTES || pieces.size > MOST_PIECES) throw SaveTooBig()
        }
        val sorted = entries.sortedBy { it.path }
        val files = JSONArray(); val folders = JSONArray(); val parts = JSONArray()
        val row = ArrayList<Pair<SaveEntry, Long>>()
        var bytes = 0L; var new = 0
        val cutter = Cutter { b, n ->
            val raw = hex(sha().run { update(b, 0, n); digest() }).take(32)
            var at = bytes
            val made = book.find(raw)?.onEach { m ->
                // Known, and most likely in the cloud. If not, it is made once more from the same place.
                val from = at
                send(m.name, m.size) { key.lock(read(row, from, m.raw), level = m.level).run { if (name == m.name) box else { book.forget(); throw IOException("packed in another way before") } } }
                at += m.raw
            } ?: ArrayList<PieceBook.Made>().also { list ->
                val level = if (new > CAREFUL) SaveKey.QUICK else SaveKey.BEST
                new += n
                seal(key, b, 0, n, level) { p, size -> send(p.name, p.box.size) { p.box }; list += PieceBook.Made(p.name, size, p.box.size, level) }
                book.note(raw, list)
            }
            made.forEach { parts.put(JSONArray().put(it.name).put(it.raw)) }
            bytes += n
        }
        val b = ByteArray(64 shl 10)
        var read = 0L
        for (e in sorted) {
            val stream = e.open?.invoke()
            if (stream == null) { folders.put(e.path); continue }
            row += e to read
            val one = sha()
            val from = read
            if (e.size >= OWN) cutter.end()
            stream.use { s -> while (true) { val n = s.read(b); if (n < 0) break; one.update(b, 0, n); cutter.add(b, n); read += n } }
            files.put(JSONObject().put("path", e.path).put("time", e.time).put("size", read - from).put("sum", hex(one.digest()).take(SUM)))
            if (e.size >= OWN) cutter.end()
        }
        cutter.end()
        val list = JSONObject().put("files", files).put("folders", folders).put("parts", parts).put("goals", goals).toString().toByteArray()
        val index = (list.indices step INDEX).map { at -> key.lock(list, at, minOf(INDEX, list.size - at)).let { p -> send(p.name, p.box.size) { p.box }; p.name } }
        return SavePack(lid(index, bytes), pieces)
    }

    /** One that doesn't fit into a piece is halved. How small it gets is only known afterwards. */
    private fun seal(key: SaveKey, b: ByteArray, from: Int, n: Int, level: Int, done: (SaveKey.Piece, Int) -> Unit) {
        val p = key.lock(b, from, n, level)
        if (p.box.size <= MOST_BOX) return done(p, n)
        // What hardly packs is cut to size at once.
        val into = ((p.box.size + MOST_BOX - 1) / MOST_BOX).coerceAtLeast(2)
        val each = (n + into - 1) / into
        for (at in 0 until n step each) seal(key, b, from + at, minOf(each, n - at), level, done)
    }

    /** [n] bytes of the row, from [from] on. */
    private fun read(row: List<Pair<SaveEntry, Long>>, from: Long, n: Int): ByteArray {
        val out = ByteArrayOutputStream(n)
        val b = ByteArray(64 shl 10)
        for (i in row.indices.reversed().first { row[it].second <= from }..row.lastIndex) {
            if (out.size() == n) break
            row[i].first.open!!().use { s ->
                var skip = maxOf(0L, from - row[i].second)
                while (skip > 0) { val k = s.read(b, 0, minOf(skip, b.size.toLong()).toInt()); if (k < 0) break; skip -= k }
                while (out.size() < n) { val k = s.read(b, 0, minOf(b.size, n - out.size())); if (k < 0) break; out.write(b, 0, k) }
            }
        }
        if (out.size() != n) throw IOException("it changed in the meantime")
        return out.toByteArray()
    }

    private const val INDEX = 128 shl 10
    private const val SUM = 32

    /** What a version is made of. */
    fun index(lid: SaveLid, get: (String) -> ByteArray): SaveIndex {
        val b = ByteArrayOutputStream()
        lid.index.forEach { b.write(get(it)) }
        return SaveIndex(JSONObject(b.toString("UTF-8")), get)
    }

    /**
     * Makes an ordinary backup file out of a version. Throws when something is missing or damaged, and then there is none. [mine]: files of this
     * device that take part. Where [theirs] says no, the one of this device counts.
     */
    fun unpack(index: SaveIndex, content: String?, to: File, mine: List<SaveEntry> = emptyList(), theirs: (String) -> Boolean = { true }) {
        val up = index.files.filter { theirs(it.path) }.associateBy { it.path }
        val here = mine.filter { !theirs(it.path) }.associateBy { it.path }
        val sums = ArrayList<Pair<String, String>>()
        try {
            ZipOutputStream(to.outputStream().buffered()).use { zip ->
                // It is read again right away and then deleted.
                zip.setLevel(0)
                for (name in (up.keys + index.folders.filter(theirs) + here.keys).sorted()) {
                    val f = up[name]; val h = here[name]
                    zip.putNextEntry(ZipEntry(name).apply { (f?.time ?: h?.takeIf { it.open != null }?.time)?.let { time = it } })
                    if (f != null) { index.copy(f) { b, at, n -> zip.write(b, at, n) }; sums += name to f.sum }
                    else { h?.open?.invoke()?.use { it.copyTo(zip) }; sums += name to "" }
                    zip.closeEntry()
                }
            }
            if (content != null && contentOf(sums) != content) throw IOException("damaged")
        } catch (t: Throwable) { to.delete(); throw t }
    }
}

/** The list of files of a version, and the way to what is in them. Only the pieces somebody asks for are fetched. */
class SaveIndex(o: JSONObject, private val get: (String) -> ByteArray) {
    class Item(val path: String, val time: Long, val size: Long, val sum: String, internal val at: Long)

    val goals: JSONObject = o.optJSONObject("goals") ?: JSONObject()
    val folders: List<String> = o.getJSONArray("folders").let { a -> List(a.length(), a::getString) }
    val files: List<Item> = o.getJSONArray("files").let { a -> var at = 0L; List(a.length()) { a.getJSONObject(it).run { Item(getString("path"), getLong("time"), getLong("size"), getString("sum"), at).also { f -> at += f.size } } } }
    private val names: List<String>
    private val starts: LongArray
    private var held = -1
    private var bytes = ByteArray(0)

    init {
        val a = o.getJSONArray("parts")
        names = List(a.length()) { a.getJSONArray(it).getString(0) }
        starts = LongArray(a.length() + 1)
        for (i in names.indices) starts[i + 1] = starts[i] + a.getJSONArray(i).getInt(1)
    }

    fun copy(f: Item, to: (ByteArray, Int, Int) -> Unit) {
        val sum = MessageDigest.getInstance("SHA-256")
        var at = f.at
        while (at < f.at + f.size) {
            val i = java.util.Arrays.binarySearch(starts, at).let { if (it >= 0) it else -it - 2 }
            if (i !in names.indices) throw IOException("damaged")
            if (held != i) { bytes = get(names[i]); held = i; if (bytes.size.toLong() != starts[i + 1] - starts[i]) throw IOException("damaged") }
            val from = (at - starts[i]).toInt()
            val n = minOf(bytes.size - from, (f.at + f.size - at).toInt())
            sum.update(bytes, from, n); to(bytes, from, n)
            at += n
        }
        if (hex(sum.digest()).take(f.sum.length) != f.sum) throw IOException("damaged")
    }
}
