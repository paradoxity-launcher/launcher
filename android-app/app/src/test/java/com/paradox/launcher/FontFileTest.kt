// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.skin.FontFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import kotlin.random.Random

/** The letters a look brings: unpacked, and asked which ones there are. */
class FontFileTest {
    private val packed = File("../../tools/skin/samples/lighthouse/letters.woff").readBytes()
    private val house = File("src/main/res/font/archivo_regular.ttf").readBytes()

    @Test fun aPackedFontIsUnpacked() {
        val f = requireNotNull(FontFile.read(packed))
        val b = ByteBuffer.wrap(f.bytes)
        assertTrue(b.getInt(0) == 0x00010000 && f.bytes.size > packed.size)
        // Every table begins where the list says, at a place that can be divided by four, and ends inside the file.
        for (i in 0 until b.getShort(4)) { val (at, size) = b.getInt(12 + i * 16 + 8) to b.getInt(12 + i * 16 + 12); assertTrue(at % 4 == 0 && at + size <= f.bytes.size) }
        assertTrue(f.has("Continue 2 h 05 m, 100 % @name_1 (&+)"))
    }

    @Test fun anOpenFontStaysAsItIs() {
        val f = requireNotNull(FontFile.read(house))
        assertArrayEquals(house, f.bytes)
        assertTrue(f.has("Grüße, façade, Łódź, 0123456789 · …"))
        assertFalse(f.has("Привет"))
        assertFalse(f.has("日本"))
        assertFalse(f.has("👾"))
    }

    @Test fun oneMissingLetterIsEnough() {
        val f = requireNotNull(FontFile.read(packed))
        assertFalse(f.has("Continue 日"))
        // Spaces nobody sees need no letter.
        assertTrue(f.has("a\u00a0b\u200bc\n"))
    }

    @Test fun brokenFilesAreNoFont() {
        for (bad in listOf(ByteArray(0), ByteArray(3), ByteArray(200), "<html>".toByteArray(), "wOFF".toByteArray() + ByteArray(80), "wOF2".toByteArray() + ByteArray(80))) assertNull(FontFile.read(bad))
        assertNull(FontFile.read(packed.copyOf(packed.size / 2)))
        // Anything can lie in such a file. It may be refused or read, but nothing else happens.
        val random = Random(7)
        repeat(3000) {
            val broken = (if (it % 2 == 0) packed else house).copyOf()
            repeat(1 + random.nextInt(12)) { broken[if (random.nextInt(3) > 0) random.nextInt(400) else random.nextInt(broken.size)] = random.nextInt().toByte() }
            FontFile.read(broken)?.has("Aa1")
        }
        assertNotNull(FontFile.read(packed))
    }
}
