// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.gpack.GpackReader
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import org.json.JSONObject

/** The smallest file that counts as a pack: a header and what `port.json` says. */
object TestPacks {
    fun write(file: File, meta: JSONObject, magic: ByteArray = GpackReader.MAGIC_PARADOX): File {
        val json = meta.toString().toByteArray()
        val header = ByteBuffer.allocate(80).order(ByteOrder.LITTLE_ENDIAN)
        header.put(magic)
        header.putShort(8, 1)
        header.put(10, 1)
        header.putLong(56, 80)
        header.putInt(64, json.size)
        val bytes = header.array()
        header.putInt(76, CRC32().apply { update(bytes, 0, 76) }.value.toInt())
        return file.apply { parentFile?.mkdirs(); writeBytes(header.array() + json) }
    }
}
