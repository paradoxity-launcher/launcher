// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.skin

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import kotlin.math.roundToInt

/** How much of the height a sign fills. The rest is air above and below, as the buttons of the house have it: a game puts them between its letters. */
private const val FILLS = 0.86f

/**
 * One sign of this look as a picture of its own, exactly [height] dots high, for what is drawn outside the launcher's pages. Null when the look
 * lacks one of all that a game can ask for ([SignNames.more]): never two styles beside each other.
 */
fun Look.signPicture(name: String, height: Int): Bitmap? {
    val sheet = skin.signs ?: return null
    val box = sheet.at[name] ?: return null
    if (height < 1 || !SignNames.more.all { it in sheet.at }) return null
    val all = picture(sheet.file)?.asAndroidBitmap() ?: return null
    val room = height * FILLS
    // Dots stay whole dots: as many times as big as fit.
    val dots = sheet.dots && room >= sheet.high
    val k = if (dots) (room / sheet.high).toInt().toFloat() else room / sheet.high
    val wide = (box.wide * k).roundToInt().coerceAtLeast(1)
    val high = (sheet.high * k).roundToInt().coerceAtLeast(1)
    var one = Bitmap.createBitmap(all, box.x, box.y, box.wide, sheet.high)
    // Much smaller than it is: in halves, or thin lines break.
    while (!dots && one.height >= high * 2 && one.width >= 4) one = Bitmap.createScaledBitmap(one, one.width / 2, one.height / 2, true)
    val out = Bitmap.createBitmap(wide, height, Bitmap.Config.ARGB_8888)
    val top = (height - high) / 2
    // A new Paint smooths pictures even when it isn't asked to.
    Canvas(out).drawBitmap(one, null, Rect(0, top, wide, top + high), Paint().apply { isFilterBitmap = !dots })
    return out
}
