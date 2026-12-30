// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.places

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.paradox.launcher.media.rememberArtBitmap
import com.paradox.launcher.model.AchievementItem
import com.paradox.launcher.model.dayOf
import com.paradox.launcher.moments.Moment
import com.paradox.launcher.parts.Act
import com.paradox.launcher.parts.Cell
import com.paradox.launcher.parts.GoalPicture
import com.paradox.launcher.parts.GoalState
import com.paradox.launcher.parts.Hint
import com.paradox.launcher.parts.Letter
import com.paradox.launcher.parts.Meter
import com.paradox.launcher.parts.Shot
import com.paradox.launcher.parts.TabName
import com.paradox.launcher.parts.Words
import com.paradox.launcher.parts.covering
import com.paradox.launcher.parts.wider
import com.paradox.launcher.shell.Place
import com.paradox.launcher.skin.LocalSkin
import com.paradox.launcher.skin.PageArt
import kotlin.math.abs

/**
 * What can be earned in a game, and the pictures of the moments in which it was. The next one is chosen, so there is always something to do.
 * A hidden one says only that it is there.
 */
class GoalsPage(around: Around, private val goals: () -> List<AchievementItem>, moments: () -> List<Moment>) : Page(around) {
    /** Asked again only when something changed: they lie on the disk. */
    private val shots: List<Moment> by derivedStateOf(moments)
    override val name get() = "goals"
    private val pictures: Boolean get() = tab == 1
    private val next: Int get() = goals().indexOfFirst { !it.unlocked && !it.hidden }

    override val tabs get() = listOf(TabName(look.skin.word.many), TabName("Pictures"))
    override val count get() = if (pictures) shots.size else goals().size
    override val columns get() = if (pictures) look.skin.photo.columns else (units.wide - units.side - 168 + 16) / (CELL + 16)
    override val first get() = if (pictures) 0 else next.coerceAtLeast(0)
    override fun keyOf(i: Int): Any? = if (pictures) shots.getOrNull(i)?.goal else goals().getOrNull(i)?.id
    override val wall get() = PageArt::achievements
    override val hints get() = listOfNotNull(Hint(Act.TAB_RIGHT, "Next page"), if (pictures && count > 0) Hint(Act.YES, "Show") else null, Hint(Act.BACK, "Back"))

    override fun does(i: Int) {
        val all = shots
        if (!pictures || all.isEmpty()) return
        feel.ok()
        around.go(PictureView(around, all.map { it.file.path }, i) { choose(it) })
    }

    @Composable
    override fun RowScope.Sum() {
        val dim = LocalSkin.current.skin.colours.dim
        if (pictures) return shots.size.let { Words("$it ${if (it == 1) "picture" else "pictures"}", ink = dim, lines = 1) }
        val all = goals()
        val (done, points) = all.count { it.unlocked } to all.sumOf { it.gamerscore }
        if (!units.narrow) Meter(done / all.size.coerceAtLeast(1).toFloat(), Modifier.width(230.dp))
        Words("$done of ${all.size}", ink = dim, lines = 1, even = true)
        if (points > 0) Words("${all.filter { it.unlocked }.sumOf { it.gamerscore }} of $points points", ink = dim, lines = 1, even = true)
    }

    @Composable
    override fun BoxScope.Things() {
        val state = grid()
        Follow(state, at, middle = !pictures)
        if (pictures) LazyVerticalGrid(GridCells.Fixed(columns), Modifier.wider(14.dp, 14.dp).fillMaxSize(), state, PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(22.dp), horizontalArrangement = Arrangement.spacedBy(22.dp)) {
            items(count, key = { keyOf(it) ?: it }) { i -> shots.getOrNull(i)?.let { m -> Shot(rememberArtBitmap(m.file.path, SHOT), m.title, chosen(i), { tap(i) }) } }
        }
        else LazyVerticalGrid(GridCells.Fixed(columns), Modifier.wider(14.dp, 14.dp).width((columns * (CELL + 16) - 16 + 28).dp).fillMaxHeight(), state, PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            items(count, key = { keyOf(it) ?: it }) { i -> goals().getOrNull(i)?.let { g -> Cell(i, stateOf(i, g), chosen(i), { if (i != at) feel.move(); choose(i) }, Modifier.semantics { contentDescription = nameOf(g) }) } }
        }
    }

    private fun stateOf(i: Int, g: AchievementItem) = if (g.secret) GoalState.HIDDEN else if (g.unlocked || i == next) GoalState.EARNED else GoalState.MISSING
    private fun nameOf(g: AchievementItem) = if (g.secret) "Hidden" else g.title

    @Composable
    override fun ColumnScope.Side() {
        val dim = LocalSkin.current.skin.colours.dim
        if (pictures) {
            val m = shots.getOrNull(at)
            Words(m?.title ?: "No pictures yet", letter = Letter.HEAD)
            return Words(if (m == null) "The moment you earn something is kept here by itself." else "Kept by itself, the moment you earned it.")
        }
        val g = goals().getOrNull(at) ?: return
        val picture = shots.firstOrNull { it.goal == g.id }?.let { rememberArtBitmap(it.file.path, SHOT) }
        val state = stateOf(at, g)
        // The words come first. The picture takes the room they leave.
        if (picture != null) Box(Modifier.padding(bottom = 8.dp).weight(1f, fill = false).fillMaxWidth().then(if (units.short) Modifier.height(112.dp) else Modifier.aspectRatio(16 / 9f)).drawBehind { covering(picture, size.toRect()) }) {
            GoalPicture(at, state, Modifier.align(Alignment.BottomStart).padding(start = 10.dp, bottom = 10.dp).size(72.dp), roomy = false)
        }
        else GoalPicture(at, state, Modifier.padding(top = 2.dp, bottom = 8.dp).weight(1f, fill = false).heightIn(max = (units.high * 0.52f - 206).dp).aspectRatio(1f, matchHeightConstraintsFirst = true), roomy = false)
        Words(nameOf(g), letter = Letter.HEAD)
        Words(if (g.secret) "Keep playing to find it." else g.description)
        val points = if (g.gamerscore > 0) "${g.gamerscore}\u00a0${if (g.gamerscore == 1) "point" else "points"}" else null
        Words(listOfNotNull(points, if (g.unlocked) "Done ${dayOf(g.unlockedAtMs)}" else if (at == next) "Your next one" else "Not yet").joinToString(" · "), ink = dim)
    }

    private companion object {
        const val CELL = 104
        /** As wide as the pictures are taken. */
        const val SHOT = 640
    }
}

/** One picture, as large as the screen. Left and right, or a push with a finger, go to the next one, and the page behind goes along. */
class PictureView(private val around: Around, private val pictures: List<String>, start: Int, private val went: (Int) -> Unit) : Place {
    override val name get() = "picture"
    override val look get() = around.look()
    override val game get() = around.game
    override val bright get() = true
    override val hints get() = listOfNotNull(if (pictures.size > 1) Hint(Act.SIDE, "Next picture") else null, Hint(Act.BACK, "Back"))
    var at by mutableIntStateOf(start.coerceIn(pictures.indices)); private set

    private fun turn(by: Int, again: Boolean = false) {
        val to = at + by
        if (to !in pictures.indices) { if (!again) around.feel.wall(); return }
        at = to; around.feel.move(); went(to)
    }
    private fun shut() { around.feel.back(); around.back() }

    override fun press(act: Act, again: Boolean): Boolean {
        when (act) {
            Act.LEFT, Act.RIGHT -> turn(if (act == Act.LEFT) -1 else 1, again)
            Act.YES -> if (!again) shut()
            else -> return false
        }
        return true
    }

    @Composable
    override fun Draw() {
        val picture = rememberArtBitmap(pictures[at], 1920)
        Box(Modifier.fillMaxSize()
            .pointerInput(Unit) {
                var pushed = 0f
                detectHorizontalDragGestures(onDragStart = { pushed = 0f }, onDragEnd = { if (abs(pushed) > 40 * density) turn(if (pushed < 0) 1 else -1) }) { _, by -> pushed += by }
            }
            .pointerInput(Unit) { detectTapGestures { shut() } }
            .drawBehind { drawRect(Color.Black); picture?.let { covering(it, size.toRect()) } })
    }
}
