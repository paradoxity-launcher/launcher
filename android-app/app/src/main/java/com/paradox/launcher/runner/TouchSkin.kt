// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.runner

import android.graphics.BitmapFactory
import android.util.Log
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * A game's own pictures for the on-screen pad: one sprite sheet (the pack's `touch` art slot)
 * and its map, port.json `touch_skin`:
 *
 * ```
 * { "scale": 3, "margin": 8, "pictures": { "disc_attack": [x, y, w, h], "disc_attack_held": [...], ... } }
 * ```
 *
 * Each picture is a control's box plus `margin` design units all round (room for outlines and
 * a pressed glow), at `scale` pixels per unit. Names are `<shape>_<action>` with a plain `<shape>`
 * fallback; shapes are `disc` (face buttons), `pad` (d-pad), `shoulder`, `pill` (Start/Select),
 * `guide`, `stick_base` and `stick_knob`. A `_held` twin is drawn while pressed when present.
 * Anything the skin leaves out is drawn by [TouchControls] as usual.
 */
internal class TouchSkin(
    private val sheet: ImageBitmap,
    private val pictures: Map<String, IntArray>,
    private val scale: Float,
    private val margin: Float,
    /** The ones whose corners are empty: a finger there is beside the button. */
    private val round: Set<String> = emptySet()
) {
    fun has(name: String): Boolean = name in pictures
    fun round(name: String): Boolean = name in round

    /** The first of `<shape>_<action>`, `<shape>` the skin has. */
    fun resolve(shape: String, action: String?): String? =
        listOfNotNull(action?.let { "${shape}_$it" }, shape).firstOrNull(::has)

    /** Draws [name] (its `_held` twin when [held]) over the element's box, margin included. */
    fun draw(modifier: Modifier, name: String, held: () -> Boolean): Modifier = modifier.drawBehind {
        val pick = if (held() && has("${name}_held")) "${name}_held" else name
        val r = pictures[pick] ?: return@drawBehind
        // Design size of the box alone; the margin scales with however large the box is drawn.
        val boxUnits = r[2] / scale - 2 * margin
        if (boxUnits <= 0f) return@drawBehind
        val m = margin * size.width / boxUnits
        drawImage(
            sheet,
            srcOffset = IntOffset(r[0], r[1]), srcSize = IntSize(r[2], r[3]),
            dstOffset = IntOffset((-m).roundToInt(), (-m).roundToInt()),
            dstSize = IntSize((size.width + 2 * m).roundToInt(), (size.height + 2 * m).roundToInt()),
            filterQuality = FilterQuality.High
        )
    }

    companion object {
        /** [sheet]: the pictures as they lie in the pack. Never a copy: Android may have cleared it away, and the buttons would be bare. */
        fun load(json: String, sheet: () -> ByteArray?): TouchSkin? {
            if (json.isBlank()) return null
            return runCatching {
                val o = JSONObject(json)
                val bytes = sheet() ?: error("the pack has none")
                val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("no picture")
                val pics = o.getJSONObject("pictures")
                val map = pics.keys().asSequence().mapNotNull { k ->
                    val a = pics.optJSONArray(k) ?: return@mapNotNull null
                    if (a.length() != 4) return@mapNotNull null
                    val r = IntArray(4) { a.optInt(it) }
                    val inside = r[0] >= 0 && r[1] >= 0 && r[2] > 0 && r[3] > 0 &&
                        r[0] + r[2] <= bitmap.width && r[1] + r[3] <= bitmap.height
                    if (inside) k to r else null
                }.toMap()
                if (map.isEmpty()) return null
                val scale = o.optDouble("scale", 1.0).toFloat().coerceAtLeast(0.1f)
                val margin = o.optDouble("margin", 0.0).toFloat().coerceAtLeast(0f)
                // A tenth of the box in from its corners: in a round picture nothing is there, or only the edge of a glow.
                val round = map.filterValues { r ->
                    val m = margin * scale
                    val d = m + minOf(r[2] - 2 * m, r[3] - 2 * m) * 0.1f
                    d * 2 < minOf(r[2], r[3]) && listOf(d to d, r[2] - 1 - d to d, d to r[3] - 1 - d, r[2] - 1 - d to r[3] - 1 - d)
                        .all { (x, y) -> bitmap.getPixel(r[0] + x.toInt(), r[1] + y.toInt()) ushr 24 < 64 }
                }.keys
                TouchSkin(bitmap.asImageBitmap(), map, scale, margin, round)
            }.onFailure { Log.w("TouchSkin", "pad pictures not loaded: ${it.message}") }.getOrNull()
        }
    }
}
