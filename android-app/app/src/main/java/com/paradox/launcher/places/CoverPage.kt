// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.places

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.paradox.launcher.library.Shelf
import com.paradox.launcher.library.Tile
import com.paradox.launcher.media.rememberArtBitmap
import com.paradox.launcher.model.LibraryFilter
import com.paradox.launcher.model.LibrarySort
import com.paradox.launcher.parts.Act
import com.paradox.launcher.parts.BigButton
import com.paradox.launcher.parts.Cover
import com.paradox.launcher.parts.Hint
import com.paradox.launcher.parts.Letter
import com.paradox.launcher.parts.PlusCover
import com.paradox.launcher.parts.Words
import com.paradox.launcher.parts.wider
import com.paradox.launcher.skin.LocalSkin

/** What a page says when there is nothing on it, and what to do about it. */
class Empty(val title: String, val text: String, val buttons: List<Pair<String, () -> Unit>> = emptyList())

/** A page of covers. They are whole, whatever shape they have, and stand on one line. What there is to say stands beside them. */
abstract class CoverPage(around: Around) : Page(around) {
    protected abstract val tiles: List<Tile>
    /** Instead of covers, while there are none. */
    protected abstract val nothing: Empty?
    /** The words below a plus at the end. */
    protected open val plus: String? get() = null
    protected abstract fun pressed(tile: Tile)
    protected open fun held(tile: Tile) {}
    protected open fun added() {}

    protected fun tile(i: Int): Tile? = if (nothing != null) null else tiles.getOrNull(i)
    private val room: Int get() = units.wide - units.side - 168
    override val columns: Int get() = if (nothing != null) 1 else (room + GAP) / ((if (units.narrow) 128 else 156) + GAP)
    override val count: Int get() = nothing?.buttons?.size ?: (tiles.size + if (plus != null) 1 else 0)
    override fun keyOf(i: Int): Any? = tile(i)?.id
    override val explains: Boolean get() = nothing == null

    override fun does(i: Int) {
        nothing?.let { it.buttons.getOrNull(i)?.second?.invoke(); return }
        tile(i)?.let(::pressed) ?: added()
    }
    override fun options(i: Int): Boolean { held(tile(i) ?: return false); return true }

    @Composable
    override fun BoxScope.Things() {
        nothing?.let { none ->
            return Nothing(none.title, none.text) { none.buttons.forEachIndexed { i, (words, _) -> val on = chosen(i); BigButton(words, on, { tap(i) }, down = on && down) } }
        }
        val state = grid()
        Follow(state, at)
        val cell = (room - GAP * (columns - 1)) / columns.toFloat()
        // The pictures are read as large as they are drawn, in steps, so that one of them serves every screen of this size.
        val dots = (with(LocalDensity.current) { 214.dp.toPx() } / 64).toInt() * 64 + 64
        // Two whole lines with their words, where they fit almost as large. On a lower screen the second one looks out from below.
        val high = ((units.high - 220 - 2 * 42 - 24) / 2).takeIf { it >= 190 } ?: 214
        LazyVerticalGrid(GridCells.Fixed(columns), Modifier.wider(14.dp, 14.dp).fillMaxSize(), state, PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(24.dp), horizontalArrangement = Arrangement.spacedBy(GAP.dp)) {
            items(tiles.size, key = { tiles.getOrNull(it)?.id ?: it }) { i ->
                val t = tiles.getOrNull(i) ?: return@items
                Box(Modifier.fillMaxWidth(), Alignment.BottomCenter) {
                    Cover(rememberArtBitmap(t.cover, dots), t.title, t.word, chosen(i), { tap(i) }, Modifier.semantics { contentDescription = t.title }, t.pale, t.part, { choose(i); held(t) }, cell, high, t.scene)
                }
            }
            plus?.let { words -> item(key = "+") { Box(Modifier.fillMaxWidth(), Alignment.BottomCenter) { PlusCover(words, chosen(tiles.size), { tap(tiles.size) }, high = high) } } }
        }
    }

    @Composable
    override fun ColumnScope.Side() {
        val t = tile(at) ?: return Beside()
        Words(t.title, letter = Letter.HEAD)
        if (t.says.isNotEmpty()) Words(t.says, Modifier.weight(1f, fill = false))
        // On a low screen every fact as a paragraph of its own leaves no room for the sentence over them.
        val dim = LocalSkin.current.skin.colours.dim
        if (units.short) { if (t.more.isNotEmpty()) Words(t.more.joinToString("\n"), ink = dim) } else for (line in t.more) Words(line, ink = dim)
    }
    /** What is said beside the plus. */
    @Composable protected open fun ColumnScope.Beside() {}

    private companion object { const val GAP = 22 }
}

/** What the page of all games asks the launcher for. */
interface ShelfWork {
    val tiles: List<Tile>
    /** How many there are without any filter. */
    val games: Int
    val filter: LibraryFilter
    val sort: LibrarySort
    val search: String
    /** Android does not let Paradox read the folder with the games. */
    val shut: Boolean
    fun go(id: String)
    fun options(id: String)
    fun sorting()
    fun add()
    fun allow()
    /** No search and no filter any more. */
    fun showAll()
}

/** Every game of this device. A press goes to that game's own page. [start]: the one that is chosen at first. */
class LibraryPage(around: Around, private val work: ShelfWork, private val start: String? = null) : CoverPage(around) {
    override val name get() = "library"
    override val title get() = "All games"
    override val tiles get() = work.tiles
    override val first get() = tiles.indexOfFirst { it.id == start }.coerceAtLeast(0)
    override val plus get() = "Add".takeIf { work.filter == LibraryFilter.ALL && work.search.isBlank() }
    private val searched get() = work.search.isNotBlank()

    override val nothing: Empty?
        get() = when {
            tiles.isNotEmpty() -> null
            work.shut -> Empty("Paradox can't see your games folder", "It needs your permission to read the files in it.", listOf("Allow" to { feel.ok(); work.allow() }))
            work.games == 0 -> Empty("No games yet", "Add one from the games list, or from a file.", listOf("Add a game" to { feel.ok(); work.add() }))
            else -> Empty("Nothing here", if (searched) "No game matches \u201C${work.search}\u201D." else if (work.filter == LibraryFilter.FAVORITES) "No favorites yet. A game's options have a switch for it." else "Nothing played yet.",
                listOf("Show all games" to { feel.ok(); work.showAll() }, "Sort and search" to { work.sorting() }))
        }

    override fun pressed(tile: Tile) { feel.ok(); work.go(tile.id) }
    /** For a game that is only announced there is nothing to choose. */
    override fun held(tile: Tile) { if (tile.word != Shelf.SOON) work.options(tile.id) }
    override fun added() { feel.ok(); work.add() }
    override fun more(i: Int): Boolean { if (work.games == 0) return false; work.sorting(); return true }
    /** A search ends before the page does. */
    override fun back(): Boolean { if (!searched) return false; feel.back(); work.showAll(); return true }

    override val hints: List<Hint> get() {
        val t = tile(at)
        return listOfNotNull(if (work.games > 0) Hint(Act.MORE, "Sort and search") else null, if (t != null && t.word != Shelf.SOON) Hint(Act.OPTIONS, "Options") else null,
            Hint(Act.YES, t?.verb ?: "Choose"), Hint(Act.BACK, if (searched) "Show all" else "Back"))
    }

    @Composable
    override fun RowScope.Sum() {
        if (work.games == 0) return
        val n = tiles.size
        Words((if (searched) "\u201C${work.search}\u201D: " else if (work.filter == LibraryFilter.ALL) "" else "${work.filter.label}: ") + "$n ${if (n == 1) "game" else "games"}, ${work.sort.label}", ink = LocalSkin.current.skin.colours.dim, lines = 1)
    }

    @Composable
    override fun ColumnScope.Beside() { Words("Add a game", letter = Letter.HEAD); Words("From the games list, or from a file.") }
}

/** The games made for this launcher. One that is missing here is loaded with a press. */
class CatalogPage(around: Around, private val offers: () -> List<Tile>, private val looking: () -> Boolean, private val get: (String) -> Unit, private val lookNow: () -> Unit) : CoverPage(around) {
    override val name get() = "catalog"
    override val title get() = "Games list"
    override val tiles get() = offers()
    override val nothing: Empty?
        get() = if (tiles.isNotEmpty()) null else if (looking()) Empty("Looking for games", "This takes a moment.") else Empty("The games list isn't here yet", "It comes from the internet, the first time Paradox is online.", listOf("Look now" to { feel.ok(); lookNow() }))

    override fun pressed(tile: Tile) { feel.ok(); get(tile.id) }
    override val hints get() = listOfNotNull(if (count > 0) Hint(Act.YES, tile(at)?.verb ?: "Choose") else null, Hint(Act.BACK, "Back"))

    @Composable
    override fun RowScope.Sum() {
        if (tiles.isEmpty()) return
        val n = Shelf.missing(tiles)
        Words(if (n > 0) "$n to add" else "You have them all", ink = LocalSkin.current.skin.colours.dim, lines = 1)
    }
}
