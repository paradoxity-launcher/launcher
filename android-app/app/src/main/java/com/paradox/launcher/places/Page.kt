// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.places

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.horizontalScrollAxisRange
import androidx.compose.ui.semantics.scrollBy
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.paradox.launcher.feel.Feel
import com.paradox.launcher.parts.Act
import com.paradox.launcher.parts.Arrive
import com.paradox.launcher.parts.Letter
import com.paradox.launcher.parts.Panel
import com.paradox.launcher.parts.PanelKind
import com.paradox.launcher.parts.Tab
import com.paradox.launcher.parts.TabName
import com.paradox.launcher.parts.Words
import com.paradox.launcher.parts.covering
import com.paradox.launcher.parts.letterStyle
import com.paradox.launcher.sheet.SheetController
import com.paradox.launcher.shell.LocalCalm
import com.paradox.launcher.shell.LocalRoom
import com.paradox.launcher.shell.LocalUnits
import com.paradox.launcher.shell.Place
import com.paradox.launcher.shell.Units
import com.paradox.launcher.skin.HouseSkin
import com.paradox.launcher.skin.LocalSkin
import com.paradox.launcher.skin.Look
import com.paradox.launcher.skin.PageArt
import com.paradox.launcher.ui.theme.ParadoxTokens.House

/** What a page gets from where it is opened: the launcher, or the menu over a running game. */
class Around(
    val feel: Feel,
    val lists: SheetController,
    val go: (Place) -> Unit,
    /** One step up. */
    val back: () -> Unit,
    /** What it wears. */
    val look: () -> Look = { Look.HOUSE },
    /** The game's title picture, out of focus: it stands behind a page that has no picture of its own. */
    val soft: () -> ImageBitmap? = { null },
    /** The game runs behind the page. */
    val over: Boolean = false,
    /** Which game the page is about. */
    val game: String? = null
)

/**
 * A page: its name or tabs at the top, what there is on the left, and on the right what the chosen thing means. All pages have this one shape,
 * those of a game, those of the launcher, and those over a running game. A page comes back as it was left.
 *
 * It says how many things there are, how they stand and what a press does. Moving around, the tabs and everything around the things is here.
 */
abstract class Page(protected val around: Around) : Place {
    protected val feel: Feel get() = around.feel
    override val look: Look get() = around.look()
    override val game: String? get() = around.game

    // ---- What a page says

    /** Its name at the top, when it has no tabs. */
    open val title: String get() = ""
    open val tabs: List<TabName> get() = emptyList()
    /** How much room is beside the words of a tab. */
    protected open val tabSide: Int get() = 28
    /** How many things there are on the tab in front, and how many stand beside each other. */
    abstract val count: Int
    protected open val columns: Int get() = 1
    /** What makes a thing the same one, when others came or went. */
    open fun keyOf(i: Int): Any? = null
    /** Which one is chosen when the tab is opened for the first time. */
    protected open val first: Int get() = 0
    /** A press on [i]. */
    protected open fun does(i: Int) {}
    /** Left or right on [i], for what changes with it. False: it only moves. */
    protected open fun sideways(i: Int, right: Boolean, again: Boolean): Boolean = false
    /** Where the triggers lead from [i] in a very long list, such as to the next letter. Null: most of a screen further. */
    protected open fun leap(i: Int, on: Boolean): Int? = null
    /** The three other buttons. False: they do nothing here. */
    protected open fun other(i: Int): Boolean = false
    protected open fun more(i: Int): Boolean = false
    protected open fun options(i: Int): Boolean = false
    /** Another one was chosen, or another tab. */
    protected open fun moved() {}
    /** There is a text at the right side. */
    protected open val explains: Boolean get() = true
    /** The picture a look has for this kind of page. */
    protected open val wall: (PageArt) -> String? get() = PageArt::settings

    /** What stands at the upper right. */
    @Composable protected open fun RowScope.Sum() {}
    @Composable protected abstract fun BoxScope.Things()
    @Composable protected open fun ColumnScope.Side() {}

    // ---- Where the player is

    private class Spot(val at: Int, val key: Any?)
    private val spots = mutableStateMapOf<Int, Spot>()
    private var open by mutableIntStateOf(0)
    val tab: Int get() = open.coerceIn(0, (tabs.size - 1).coerceAtLeast(0))

    /** The chosen thing. It stays the same one when others come or go. */
    val at: Int
        get() {
            val n = count
            if (n == 0) return 0
            val s = spots[tab] ?: return first.coerceIn(0, n - 1)
            if (s.key != null && (s.at >= n || keyOf(s.at) != s.key)) (0 until n).firstOrNull { keyOf(it) == s.key }?.let { return it }
            return s.at.coerceIn(0, n - 1)
        }
    /** A controller presses the chosen thing right now. */
    var down by mutableStateOf(false); private set
    /** The game behind the page is looked at: only the words at the lower right stay. */
    var peek by mutableStateOf(false); protected set
    protected var units by mutableStateOf(Units(1280, 720, 0, 1f)); private set
    private var came = false
    private val rolls = HashMap<Int, ScrollState>()
    private val grids = HashMap<Int, LazyGridState>()
    protected fun roll(): ScrollState = rolls.getOrPut(tab) { ScrollState(0) }
    protected fun grid(): LazyGridState = grids.getOrPut(tab) { LazyGridState() }

    /** Whether [i] is the chosen one. Only what changes is drawn again. */
    @Composable protected fun chosen(i: Int): Boolean = remember(i, tab) { derivedStateOf { at == i } }.value

    fun choose(i: Int) { if (i == at && tab in spots) return; val other = i != at; spots[tab] = Spot(i, keyOf(i)); if (other) moved() }
    fun flip(to: Int) { val n = tabs.size; if (n < 2) return; open = to.mod(n); feel.tab(); moved() }
    /** Opens on this tab. */
    protected fun begin(tab: Int) { open = tab }

    /** A finger or a mouse pressed [i]. */
    open fun tap(i: Int) { choose(i); does(i) }

    override fun press(act: Act, again: Boolean): Boolean {
        val i = at
        when (act) {
            Act.TAB_LEFT, Act.TAB_RIGHT -> { if (tabs.size < 2) return false; if (!again) flip(tab + if (act == Act.TAB_LEFT) -1 else 1) }
            Act.UP, Act.DOWN, Act.LEFT, Act.RIGHT -> {
                val side = act == Act.LEFT || act == Act.RIGHT
                if (!(side && count > 0 && sideways(i, act == Act.RIGHT, again))) step(act, again)
            }
            Act.FAR_UP, Act.FAR_DOWN -> leap(i, act == Act.FAR_DOWN).let { to -> if (to == null) far(act == Act.FAR_DOWN) else if (to != i) { choose(to); feel.tab() } else if (!again) feel.wall() }
            Act.YES -> if (!again && count > 0) { down = true; does(i) }
            Act.OTHER -> return !again && count > 0 && other(i)
            Act.MORE -> return !again && more(i)
            Act.OPTIONS -> return !again && options(i)
            else -> return false
        }
        return true
    }

    override fun released(act: Act) { if (act == Act.YES) down = false }
    override fun leave() { down = false; peek = false }
    override fun enter(again: Boolean) { feel.look = look }

    private fun step(act: Act, again: Boolean) {
        val to = next(act, at, count, columns)
        if (to != at) { choose(to); feel.move() } else if (!again) feel.wall()
    }

    /** Most of a screen further in a long list. */
    private fun far(on: Boolean) {
        val lines = grids[tab]?.layoutInfo?.let { l -> l.visibleItemsInfo.firstOrNull()?.let { (l.viewportSize.height * 0.8f / it.size.height.coerceAtLeast(1)).toInt() } } ?: ((units.high - 220) * 0.8f / 80).toInt()
        val by = lines.coerceAtLeast(1) * columns
        val to = (if (on) at + by else at - by).let { t -> if (t < 0) at % columns else if (t >= count) (count - 1).coerceAtLeast(0) else t }
        if (to != at) { choose(to); feel.tab() } else feel.wall()
    }

    // ---- How it is drawn

    @Composable
    override fun Draw() {
        units = LocalUnits.current
        val calm = LocalCalm.current
        val seen = remember { Animatable(if (came || calm) 1f else 0f) }
        LaunchedEffect(Unit) { came = true; seen.animateTo(1f, tween(200, easing = Arrive)) }
        val gone = if (peek) 0f else 1f
        Box(Modifier.fillMaxSize().behind(this) { (seen.value * 1.25f).coerceAtMost(1f) * gone })
        // Nothing is laid out again while it comes, and every letter fades by itself: that costs a weak phone nothing.
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = (seen.value * 1.25f).coerceAtMost(1f) * gone; translationY = (1 - seen.value) * 8 * density; compositingStrategy = CompositingStrategy.ModulateAlpha }) {
            Row(Modifier.padding(start = 64.dp, end = 64.dp, top = 24.dp).fillMaxWidth().height(units.tall(80).dp), Arrangement.spacedBy(28.dp), Alignment.CenterVertically) {
                if (title.isNotEmpty()) Words(title, letter = Letter.PAGE, lines = 1)
                if (tabs.isNotEmpty()) TabStrip(tabs, tab, { if (it != tab) flip(it) }, Modifier.weight(1f), tabSide) else Spacer(Modifier.weight(1f))
                Row(horizontalArrangement = Arrangement.spacedBy(22.dp), verticalAlignment = Alignment.CenterVertically) { Sum() }
            }
            val side = explains
            key(tab) {
                Box(Modifier.padding(start = 64.dp, top = 124.dp, bottom = 96.dp, end = if (side) (units.side + 104).dp else 64.dp).fillMaxSize()) { Things() }
                if (side) Panel(PanelKind.SIDE, Modifier.align(Alignment.TopEnd).padding(top = 124.dp, end = 64.dp, bottom = 96.dp).width(units.side.dp).fillMaxHeight(), if (units.narrow) 22 else 28, 28, if (units.short) 8.dp else 14.dp) { Side() }
            }
        }
    }

    /** What stands behind it: the picture the skin has for it, else the title picture, softer and darker. Over a running game only the dark. */
    @Composable
    private fun Modifier.behind(page: Page, see: () -> Float): Modifier {
        val look = page.look
        val room = LocalRoom.current
        return drawBehind {
            val a = see()
            if (a == 0f) return@drawBehind
            val which = page.wall
            if (page.around.over) return@drawBehind drawRect(Color.Black, alpha = 0.74f * a)
            wall(look, look.picture(which(look.skin.pages)), page.around.soft(), room, a)
        }
    }

    companion object {
        /** Where a direction leads, when [count] things stand in rows of [columns]. The last row may be short: down goes to its end rather than nowhere. */
        fun next(act: Act, at: Int, count: Int, columns: Int): Int = when (act) {
            Act.LEFT -> if (at % columns > 0) at - 1 else at
            Act.RIGHT -> if (at % columns < columns - 1 && at + 1 < count) at + 1 else at
            Act.UP -> if (at >= columns) at - columns else at
            Act.DOWN -> if (at + columns < count) at + columns else if (at / columns < (count - 1) / columns) count - 1 else at
            else -> at
        }
    }
}

/**
 * The tabs of a page. When there isn't room for all of them they first stand closer, and then the row slides so that the chosen one is in sight.
 * [side]: the room beside the words.
 */
@Composable
internal fun TabStrip(tabs: List<TabName>, at: Int, press: (Int) -> Unit, modifier: Modifier = Modifier, side: Int = 28) = BoxWithConstraints(modifier) {
    val look = LocalSkin.current
    val density = LocalDensity.current
    val pen = rememberTextMeasurer(24)
    val tap = LocalUnits.current.tap
    // The chosen one has stronger letters. All are measured like that, so that nothing moves when another one is chosen.
    // In whole dots, or the last letter of a word is a hair too wide for its tab.
    fun wide(t: TabName, by: Int): Float = with(density) {
        fun words(w: String, l: Letter) = pen.measure(w, letterStyle(look, l, look.text != null && look.canWrite(w), even = l == Letter.TEXT), maxLines = 1).size.width
        maxOf(tap.dp.roundToPx(), words(t.words, Letter.TAB_ON) + 2 * by.dp.roundToPx() + if (t.number.isEmpty()) 0 else words(t.number, Letter.TEXT) + 8.dp.roundToPx()) / density.density
    }
    val room = maxWidth.value
    val plain = look.skin.tab.plain
    val normal = if (plain == null) side else side * 3 / 4
    val whole = tabs.map { wide(it, normal) }.sum() + GAP * (tabs.size - 1)
    val by = if (whole <= room) normal else 16
    val each = tabs.map { wide(it, by) }
    val all = each.sum() + GAP * (tabs.size - 1)
    val more = (all - room).coerceAtLeast(0f)
    val slide by animateFloatAsState(if (more <= 0f) 0f else (each.take(at).sum() + GAP * at + each[at] / 2 - room / 2).coerceIn(0f, more), if (LocalCalm.current) snap() else tween(200, easing = Arrive), label = "tabs")
    val row: @Composable () -> Unit = {
        Row(Modifier.wrapContentWidth(Alignment.Start, unbounded = true).graphicsLayer { translationX = -slide * density.density }, Arrangement.spacedBy(GAP.dp)) {
            tabs.forEachIndexed { i, t -> Tab(t, i == at, { press(i) }, Modifier.width(each[i].dp), side = by) }
        }
    }
    // To a screen reader it is a row that can be pushed along: that goes to the next tab.
    val pushed = Modifier.semantics { horizontalScrollAxisRange = ScrollAxisRange({ slide }, { more }); scrollBy { x, _ -> val to = at + if (x > 0) 1 else -1; if (to in tabs.indices) press(to); to in tabs.indices } }
    if (more <= 0f) row() else Box(pushed.fillMaxWidth().clipToBounds().drawWithContent {
        // On a sheet of its own, so that only the words fade and never what lies behind them.
        drawContext.canvas.saveLayer(size.toRect(), Paint())
        drawContent()
        val soft = 60 * density.density
        if (slide > 1f) drawRect(Brush.horizontalGradient(0f to Color.Transparent, 1f to Color.Black, endX = soft), Offset.Zero, Size(soft, size.height), blendMode = BlendMode.DstIn)
        if (more - slide > 1f) drawRect(Brush.horizontalGradient(0f to Color.Black, 1f to Color.Transparent, startX = size.width - soft, endX = size.width), Offset(size.width - soft, 0f), Size(soft, size.height), blendMode = BlendMode.DstIn)
        drawContext.canvas.restore()
    }) { row() }
}

private const val GAP = 6

/** A page with nothing on it says so, and what to do about it. */
@Composable
internal fun Nothing(title: String, text: String, buttons: @Composable ColumnScope.() -> Unit = {}) = Column(Modifier.width(520.dp).padding(top = 40.dp), Arrangement.spacedBy(14.dp)) {
    Words(title, letter = Letter.HEAD)
    Words(text)
    Column(Modifier.padding(top = 12.dp).width(408.dp), content = buttons)
}

/** The chosen thing of a long grid stays in sight. [middle]: it stands in the middle, as far as the list allows. */
@Composable
internal fun Follow(grid: LazyGridState, at: Int, middle: Boolean = false) {
    val calm = LocalCalm.current
    val room = with(LocalDensity.current) { 58.dp.roundToPx() }
    var before by remember { mutableIntStateOf(-1) }
    LaunchedEffect(at, middle) {
        val first = before < 0
        before = at
        if (first && at == 0) return@LaunchedEffect
        suspend fun to(): Float? {
            val info = grid.layoutInfo
            val item = info.visibleItemsInfo.firstOrNull { it.index == at } ?: return null
            val (top, low) = item.offset.y - info.viewportStartOffset to item.offset.y + item.size.height - info.viewportStartOffset
            val high = info.viewportSize.height
            val by = if (middle) (top + low - high) / 2 else { val r = minOf(room, (high - item.size.height) / 2).coerceAtLeast(0); if (top < r) top - r else if (low > high - r) low - high + r else 0 }
            return by.toFloat()
        }
        val by = to() ?: run { grid.scrollToItem(at); to() } ?: return@LaunchedEffect
        if (by != 0f) if (first || calm) grid.scrollBy(by) else grid.animateScrollBy(by, tween(200, easing = Arrive))
    }
}

/** The wall of a page: the picture the look has for it ([own]), else the game's title picture ([soft]), darker, and a dark ground for the line with the buttons. Neither: only [room]. */
internal fun DrawScope.wall(look: Look, own: ImageBitmap?, soft: ImageBitmap?, room: Color, a: Float = 1f) {
    if (look.id == HouseSkin.ID && soft == null) return drawRect(room, alpha = a)
    val art = look.skin.pages
    val floor = look.skin.colours.floor
    drawRect(floor, alpha = a)
    (own ?: soft)?.let { covering(it, size.toRect(), alpha = a) }
    (art.shade ?: if (own == null) House.shadeSoft else null)?.let { drawRect(it, alpha = a) }
    val low = 150 * density
    drawRect(Brush.verticalGradient(0f to floor.copy(alpha = 0f), 0.6f to floor.copy(alpha = 0.72f), 1f to floor.copy(alpha = 0.85f), startY = size.height - low, endY = size.height),
        Offset(0f, size.height - low), Size(size.width, low), alpha = a)
}
