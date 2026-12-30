// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext

/**
 * Cover / fanart bitmap cache. The budget follows the device tier ([configure]); low-tier devices
 * also decode in RGB_565 (half the memory, art has no alpha).
 */
object ArtBitmapCache {
    @Volatile private var rgb565 = false
    private val cache = object : LruCache<String, ImageBitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.asAndroidBitmap().byteCount
    }

    fun configure(budgetBytes: Int, lowMemoryFormat: Boolean) {
        if (lowMemoryFormat != rgb565) cache.evictAll()
        rgb565 = lowMemoryFormat
        cache.resize(budgetBytes)
    }

    fun trim() = cache.trimToSize(cache.maxSize() / 2)

    /** Android needs memory, or the launcher went to the background on a weak phone. */
    fun clear() = cache.evictAll()

    /** Pictures decode two at a time: a fast scroll through a big library can't fill the memory. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val worker = Dispatchers.IO.limitedParallelism(2)

    fun get(key: String): ImageBitmap? = cache.get(key)
    fun put(key: String, picture: ImageBitmap) { cache.put(key, picture) }

    private val ratios = ConcurrentHashMap<String, Float>()

    /** Width / height from the file's header, without decoding it. */
    fun ratio(path: String?): Float {
        if (path == null) return DEFAULT_RATIO
        return ratios.getOrPut(path) {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            runCatching { BitmapFactory.decodeFile(path, o) }
            if (o.outWidth > 0 && o.outHeight > 0) (o.outWidth.toFloat() / o.outHeight).coerceIn(0.4f, 2f) else DEFAULT_RATIO
        }
    }
    private const val DEFAULT_RATIO = 2f / 3f

    private fun key(path: String, maxDim: Int) = "$path@$maxDim"

    fun peek(path: String?, maxDim: Int): ImageBitmap? = path?.let { cache.get(key(it, maxDim)) }

    fun load(path: String?, maxDim: Int): ImageBitmap? {
        if (path == null) return null
        cache.get(key(path, maxDim))?.let { return it }
        return decode(path, maxDim)?.let { b ->
            b.prepareToDraw()
            b.asImageBitmap().also { cache.put(key(path, maxDim), it) }
        }
    }

    /**
     * The picture at about [maxDim] on its longest side, or null. When memory is short it lets go
     * of everything cached and tries once more at half the size: a soft picture beats a crash.
     */
    fun decode(path: String, maxDim: Int): Bitmap? {
        if (!File(path).isFile) return null
        return try {
            decodeAt(path, maxDim)
        } catch (_: OutOfMemoryError) {
            cache.evictAll()
            runCatching { decodeAt(path, maxDim / 2) }.getOrNull()
        } catch (_: Exception) {
            null            // a damaged file
        }
    }

    private fun decodeAt(path: String, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxDim || bounds.outHeight / (sample * 2) >= maxDim) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = if (rgb565) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeFile(path, opts) ?: return null
        // inSampleSize only halves; scale the rest of the way so the cache holds what's drawn.
        val big = maxOf(raw.width, raw.height)
        return if (big > maxDim * 1.25f) {
            val f = maxDim.toFloat() / big
            Bitmap.createScaledBitmap(raw, (raw.width * f).toInt().coerceAtLeast(1), (raw.height * f).toInt().coerceAtLeast(1), true)
                .also { if (it !== raw) raw.recycle() }
        } else raw
    }
}

/** A picture that may still be on its way: [ready] is true once it is known whether there is one. */
class Art(val picture: ImageBitmap?, val ready: Boolean)

/** Shown at once when cached, otherwise decoded off the main thread. Never the picture of the path before. */
@Composable
fun rememberArt(path: String?, maxDim: Int): Art {
    // Remembered per path: without the keys, a game without a logo keeps showing the last game's.
    var art by remember(path, maxDim) { mutableStateOf(ArtBitmapCache.peek(path, maxDim).let { Art(it, it != null || path == null) }) }
    LaunchedEffect(path, maxDim) {
        if (!art.ready) art = Art(withContext(ArtBitmapCache.worker) { ArtBitmapCache.load(path, maxDim) }, true)
    }
    return art
}

@Composable
fun rememberArtBitmap(path: String?, maxDim: Int): ImageBitmap? = rememberArt(path, maxDim).picture
