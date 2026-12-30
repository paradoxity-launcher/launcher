// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import java.io.File
import java.io.FileOutputStream

/**
 * Takes a picture the player chose. It is read at the size we need, turned the right way up, and
 * saved again as a new file: so nothing else that was in the photo (place, time, phone) is kept.
 */
object Pictures {
    /** Null when it is no picture or can't be read. [square] cuts the middle out. */
    fun read(context: Context, uri: Uri, maxW: Int, maxH: Int, square: Boolean = false): Bitmap? = runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
            val (w, h) = info.size.width to info.size.height
            val k = if (square) maxOf(maxW / w.toFloat(), maxH / h.toFloat()) else minOf(maxW / w.toFloat(), maxH / h.toFloat())
            if (k < 1f) d.setTargetSize((w * k).toInt().coerceAtLeast(1), (h * k).toInt().coerceAtLeast(1))
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }.let { b ->
            if (!square) b
            else minOf(b.width, b.height).let { s -> Bitmap.createBitmap(b, (b.width - s) / 2, (b.height - s) / 2, s, s) }
        }
    }.getOrNull()

    @Suppress("DEPRECATION")
    fun save(b: Bitmap, to: File): Boolean = runCatching {
        to.parentFile?.mkdirs()
        val tmp = File(to.path + ".tmp")
        FileOutputStream(tmp).use { b.compress(Bitmap.CompressFormat.WEBP, 92, it) } && tmp.renameTo(to)
    }.getOrDefault(false)
}
