// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.update

import java.io.File
import java.io.InputStream

/** A feed folder on disk (tests, or a feed on the SD card). */
class DirTransport(private val root: File) : FeedTransport {
    override fun get(base: String, rel: String): ByteArray = File(root, rel).readBytes()
    override fun openRange(base: String, rel: String, offset: Long, len: Long): InputStream {
        val f = java.io.RandomAccessFile(File(root, rel), "r")
        f.seek(offset)
        var left = len
        return object : InputStream() {
            override fun read(): Int = if (left <= 0) -1 else f.read().also { if (it >= 0) left-- }
            override fun read(b: ByteArray, off: Int, l: Int): Int {
                if (left <= 0) return -1
                val n = f.read(b, off, minOf(l.toLong(), left).toInt())
                if (n > 0) left -= n
                return n
            }
            override fun close() = f.close()
        }
    }
}
