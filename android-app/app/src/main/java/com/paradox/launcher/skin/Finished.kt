// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.skin

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

/**
 * For a big picture that is finished and only waits to be drawn: it goes into the graphics memory, and only there. A usual one lies in memory
 * twice as soon as it was drawn once, and it is brought there the first time it is drawn, which can cost a picture in the middle of a movement.
 *
 * Nobody can read its dots afterwards. Pictures that are drawn much smaller than they are (logos, signs) stay usual ones: those need their
 * smaller copies, or their edges flicker.
 */
object Finished {
    /** Android 9 can't do it before the launcher's first picture was drawn, and a computer that draws without a graphics chip (our tests) not at all. */
    private val possible = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && Build.FINGERPRINT != "robolectric"

    /** [b] belongs to this function afterwards. */
    fun picture(b: Bitmap): ImageBitmap {
        if (possible) b.copy(Bitmap.Config.HARDWARE, false)?.let { b.recycle(); return it.asImageBitmap() }
        b.prepareToDraw()
        return b.asImageBitmap()
    }
}
