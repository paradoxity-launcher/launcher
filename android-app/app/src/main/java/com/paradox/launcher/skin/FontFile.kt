// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.skin

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.util.BitSet
import java.util.zip.Inflater

/**
 * A file with letters. Android reads ttf and otf. A woff is the same thing in small packets, so it is unpacked here.
 *
 * It also knows which letters there are. Android can't be asked: it quietly takes a missing one from another font, and then
 * one letter in the middle of a word looks wrong.
 */
class FontFile private constructor(val bytes: ByteArray, private val letters: BitSet) {
    /** Is there a letter for everything in [text]? Empty room needs none. */
    fun has(text: String): Boolean = text.codePoints().allMatch { it <= ' '.code || it in EMPTY || letters.get(it) }

    companion object {
        /** No font of a game is bigger. A file that says so is broken, or wants to fill the memory. */
        private const val MOST = 8 shl 20
        private const val WOFF = 0x774F4646
        private val SFNT = setOf(0x00010000, 0x4F54544F, 0x74727565)
        /** Spaces that never break, break without being seen, or join. */
        private val EMPTY = setOf(0xA0, 0xAD, 0x2009, 0x200B, 0x200D, 0x202F, 0x2060, 0xFE0F)

        /** Null: nothing Android could draw with. */
        fun read(file: ByteArray): FontFile? = runCatching {
            val bytes = if (ByteBuffer.wrap(file).getInt(0) == WOFF) unpack(file) else file
            require(bytes.size <= MOST && ByteBuffer.wrap(bytes).getInt(0) in SFNT)
            FontFile(bytes, letters(bytes)).takeIf { it.letters.cardinality() > 0 }
        }.getOrNull()

        /** woff 1: a list of tables, each packed alone. Unpacked they stand behind each other, that is all. */
        private fun unpack(file: ByteArray): ByteArray {
            val b = ByteBuffer.wrap(file)
            val count = b.getShort(12).toInt() and 0xFFFF
            require(count in 1..64 && b.getInt(16) in 1..MOST)
            class Table(val tag: Int, val sum: Int, val data: ByteArray)
            var room = MOST
            val tables = (0 until count).map { i ->
                val at = 44 + i * 20
                val (offset, packed, whole) = Triple(b.getInt(at + 4), b.getInt(at + 8), b.getInt(at + 12))
                require(offset >= 0 && packed in 0..whole && whole <= room && offset + packed <= file.size)
                room -= whole
                val data = if (packed == whole) file.copyOfRange(offset, offset + whole) else ByteArray(whole).also { out ->
                    val inflater = Inflater()
                    try { inflater.setInput(file, offset, packed); var n = 0; while (n < whole) { val k = inflater.inflate(out, n, whole - n); require(k > 0); n += k } } finally { inflater.end() }
                }
                Table(b.getInt(at), b.getInt(at + 16), data)
            }
            val out = ByteArrayOutputStream()
            DataOutputStream(out).run {
                val half = Integer.highestOneBit(count)
                writeInt(b.getInt(4)); writeShort(count); writeShort(half * 16); writeShort(Integer.numberOfTrailingZeros(half)); writeShort((count - half) * 16)
                var at = 12 + count * 16
                for (t in tables) { writeInt(t.tag); writeInt(t.sum); writeInt(at); writeInt(t.data.size); at += (t.data.size + 3) and 3.inv() }
                for (t in tables) { write(t.data); repeat(-t.data.size and 3) { writeByte(0) } }
            }
            return out.toByteArray()
        }

        /** The table `cmap` says which letters there are. */
        private fun letters(font: ByteArray): BitSet {
            val b = ByteBuffer.wrap(font)
            fun short(at: Int) = b.getShort(at).toInt() and 0xFFFF
            val cmap = (0 until short(4)).map { 12 + it * 16 }.first { b.getInt(it) == 0x636D6170 }.let { b.getInt(it + 8) }
            val found = BitSet()
            for (i in 0 until short(cmap + 2)) {
                val at = cmap + b.getInt(cmap + 4 + i * 8 + 4)
                when (short(at)) {
                    4 -> {
                        val runs = short(at + 6) / 2
                        val (ends, starts) = at + 14 to at + 16 + runs * 2
                        for (r in 0 until runs) {
                            val (start, end) = short(starts + r * 2) to short(ends + r * 2)
                            val plus = short(starts + (runs + r) * 2)
                            val place = starts + (2 * runs + r) * 2
                            val jump = short(place)
                            for (c in start..end) {
                                if (c == 0xFFFF) break
                                val glyph = if (jump == 0) c + plus and 0xFFFF else short(place + jump + (c - start) * 2).let { g -> if (g == 0) 0 else g + plus and 0xFFFF }
                                if (glyph != 0) found.set(c)
                            }
                        }
                    }
                    12 -> for (g in 0 until b.getInt(at + 12).coerceIn(0, 20_000)) {
                        val run = at + 16 + g * 12
                        val (start, end) = b.getInt(run) to b.getInt(run + 4)
                        require(start in 0..end && end <= 0x10FFFF)
                        found.set(if (b.getInt(run + 8) == 0) start + 1 else start, end + 1)
                    }
                }
            }
            return found
        }
    }
}
