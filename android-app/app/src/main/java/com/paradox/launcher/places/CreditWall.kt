// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.places

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.paradox.launcher.credits.Credit
import com.paradox.launcher.credits.CreditList
import com.paradox.launcher.feel.Feel
import com.paradox.launcher.media.rememberArtBitmap
import com.paradox.launcher.parts.Letter
import com.paradox.launcher.parts.Seat
import com.paradox.launcher.parts.Words
import com.paradox.launcher.parts.covering
import com.paradox.launcher.parts.wider
import com.paradox.launcher.shell.Units
import com.paradox.launcher.skin.LocalSkin

/**
 * Everyone who made a part of the game: picture, name, and below it the maker. Nothing here can be turned off, because a game
 * that brings such a list needs all of it. A press opens the page of that part, where its maker is at home.
 */
internal class CreditWall(private val list: () -> CreditList?, private val feel: Feel, private val visit: (String) -> Unit) {
    private val all: List<Credit> get() = list()?.all.orEmpty()
    val count: Int get() = all.size
    fun columns(units: Units) = if (units.narrow) 2 else 3
    fun keyOf(i: Int): Any? = all.getOrNull(i)?.id
    fun verb(i: Int): String? = if (all.getOrNull(i)?.link.isNullOrEmpty()) null else "Its page"

    /** Too many to walk past: the triggers go from letter to letter. */
    val long: Boolean get() = count > 40
    private fun letter(i: Int): Char = all[i].name.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.takeIf { it.isLetter() } ?: '#'

    /** The first one of the next letter, or back to the first one of this letter, and then of the one before. */
    fun leap(at: Int, on: Boolean): Int? {
        if (!long) return null
        if (on) return (at + 1 until count).firstOrNull { letter(it) != letter(at) } ?: (count - 1)
        val from = (at - 1).coerceAtLeast(0)
        return (0..from).first { letter(it) == letter(from) }
    }

    fun does(i: Int) {
        val link = all.getOrNull(i)?.link.orEmpty()
        if (link.isEmpty()) feel.no() else { feel.ok(); visit(link) }
    }

    @Composable
    fun Sum() { val says = list()?.says ?: return; Words("$count ${if (count == 1) says.one else says.many}", ink = LocalSkin.current.skin.colours.dim, lines = 1) }

    @Composable
    fun Cards(at: Int, grid: LazyGridState, columns: Int, chosen: @Composable (Int) -> Boolean, tap: (Int) -> Unit) {
        // Line by line, so that the cards beside each other are equally high, however long a name is.
        Follow(grid, at / columns)
        LazyVerticalGrid(GridCells.Fixed(1), Modifier.wider(14.dp, 14.dp).fillMaxSize(), grid, PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(GAP.dp)) {
            items((count + columns - 1) / columns, key = { keyOf(it * columns) ?: it }) { line ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), Arrangement.spacedBy(GAP.dp)) {
                    for (i in line * columns until (line + 1) * columns) {
                        val c = all.getOrNull(i)
                        if (c == null) Spacer(Modifier.weight(1f))
                        else Seat(c.name, few(c.by), chosen(i), { tap(i) }, Modifier.weight(1f).fillMaxHeight(), high = HIGH) { ink -> Picture(c, SMALL, ink) }
                    }
                }
            }
        }
    }

    @Composable
    fun ColumnScope.Side(at: Int) {
        val dim = LocalSkin.current.skin.colours.dim
        val c = all.getOrNull(at) ?: return
        // The words come first. The picture takes the room they leave, and a letter instead of one stands on the card already.
        if (c.pic.isNotEmpty()) Picture(c, LARGE, LocalSkin.current.skin.colours.ink, Modifier.padding(bottom = 6.dp).weight(1f, fill = false))
        Words(c.name, letter = Letter.HEAD)
        Words(if (c.by.isEmpty()) NOBODY else "Made by ${c.by}")
        listOf(if (c.version.isEmpty()) "" else "Version ${c.version}", c.license).filter { it.isNotEmpty() }.joinToString(" · ").let { if (it.isNotEmpty()) Words(it, ink = dim) }
        // It stands beside nearly every one, so the few with very long names can do without it.
        list()?.says?.why?.let { if (it.isNotEmpty() && c.name.length + c.by.length < 72) Words(it, ink = dim) }
    }

    /** Its own picture. Without one its first letter stands there, nothing is made up. */
    @Composable
    private fun Picture(c: Credit, size: Int, ink: Color, modifier: Modifier = Modifier) {
        val picture = rememberArtBitmap(list()?.picture(c), PIXELS)
        Box(modifier.sizeIn(maxWidth = size.dp, maxHeight = size.dp).aspectRatio(1f).drawBehind {
            if (picture != null) covering(picture, this.size.toRect()) else drawRect(ink.copy(alpha = 0.12f))
        }, Alignment.Center) { if (picture == null) Words(c.name.take(1).uppercase(), letter = Letter.HEAD, ink = ink) }
    }

    companion object {
        /** The makers on a card. Of many only the first, and how many more: the side names them all. */
        fun few(by: String): String {
            if (by.isEmpty()) return NOBODY
            val names = by.split(Regex(", ?(and )?| & | and ")).filter { it.isNotBlank() }
            return if (by.length <= 34 || names.size < 2) by else "${names[0]} and ${names.size - 1} more"
        }

        private const val GAP = 18; private const val HIGH = 204; private const val SMALL = 84; private const val LARGE = 150
        /** As large as they lie in the pack. */
        private const val PIXELS = 128
        private const val NOBODY = "Nobody named"
    }
}
