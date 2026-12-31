// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.places

import android.os.SystemClock
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.paradox.launcher.home.HomePages
import com.paradox.launcher.media.rememberArtBitmap
import com.paradox.launcher.parts.*
import com.paradox.launcher.parts.fitted
import com.paradox.launcher.shell.LocalUnits
import com.paradox.launcher.shell.Place
import com.paradox.launcher.skin.LocalSkin
import com.paradox.launcher.skin.Sides
import com.paradox.launcher.ui.theme.ParadoxTokens.House
import com.paradox.launcher.update.News
import com.paradox.launcher.update.UpdatePhase
import com.paradox.launcher.update.UpdatesState
import kotlin.math.roundToInt

/** What the update window asks the launcher for. */
interface UpdateWork {
    /** Everything that is new, and what is on its way here. The launcher itself stands last: installing it closes the app. */
    val things: List<News>
    val state: UpdatesState
    fun start(ids: List<String>)
    fun pause()
    fun cover(n: News): String?
    /** What stands for the cover of a game that has none, the same as on the page with all games. */
    fun scene(n: News): CoverScene? = null
    /** What the game shows over its news. */
    fun banner(n: News): Banner
    /** The player has all of this in front of them: the window doesn't open by itself again for it. */
    fun seen()
}

/** A game's title picture and its logo. [hanging]: where the picture shows the logo itself, on 1280 x 720. */
class Banner(val picture: String? = null, val logo: String? = null, val hanging: Sides? = null)

/** How it stands with one thing: the words under its name, those at the right, and how far it is. */
data class Standing(val words: String, val value: String = "", val part: Float? = null) {
    companion object {
        /** [open]: it still has to be done. */
        fun of(n: News, u: UpdatesState, open: Boolean): Standing {
            val size = HomePages.size(n.bytes)
            val why = u.troubles[n.id]
            return when {
                !open -> Standing("Done", n.to)
                u.running == n.id -> u.progress.let { p ->
                    Standing(if (p == null) "Starting" else if (p.phase == UpdatePhase.DOWNLOADING) HomePages.loaded(p) else p.phase.label, p?.let { HomePages.percent(it.fraction) }.orEmpty(), p?.fraction ?: 0f)
                }
                n.launcher && u.installing -> Standing("Android installs it", n.to)
                n.id in u.waiting -> Standing("Waits for its turn", size)
                why != null -> Standing("Not updated. $why", size)
                n.launcher && u.launcherReady -> Standing("Downloaded, not installed yet", n.to)
                n.id in u.resumable -> Standing("Paused", size)
                n.fresh -> Standing("Not on this device yet", size)
                n.from.isBlank() || n.to.isBlank() || n.from == n.to -> Standing(if (n.to.isBlank()) "A newer one" else "Version ${n.to}", size)
                else -> Standing("${n.from} to ${n.to}", size)
            }
        }
    }
}

/** What the big button of the window says and does. */
enum class UpdateStep { CLOSE, PAUSE, WAIT, START }

/**
 * One window for everything that is new: on the left what gets updated and how far it is, on the right what changed, under that game's own
 * picture. One button does all of it. It can be hidden while it works.
 *
 * [first]: whose news is shown at first. [unasked]: it opened by itself. Then a press right afterwards was meant for what is behind it.
 */
class UpdateWindow(private val around: Around, private val work: UpdateWork, first: String? = null, private val unasked: Boolean = false) : Place {
    override val name get() = "news"
    override val full get() = false
    override val look get() = around.look()
    /** What was there when it opened stays, also when it is done. */
    private var all = work.things
    private val things: List<News>
        get() { val now = work.things; all = all.map { o -> now.firstOrNull { it.id == o.id } ?: o } + now.filter { n -> all.none { it.id == n.id } }; return all }
    private fun open(n: News) = work.things.any { it.id == n.id }
    private val left: List<News> get() = things.filter(::open)

    /** 0 and up: a thing. Below that the two buttons, and the text on the right. */
    private var spot by mutableIntStateOf(MAIN)
    /** There is no room for a second button. "Later" stands at the lower right of the screen anyway. */
    private var alone by mutableStateOf(false)
    val at: Int get() = if (spot == LATER && (alone || step == UpdateStep.CLOSE)) MAIN else spot
    private var from = MAIN
    private var since = 0L
    private var shown by mutableStateOf((all.firstOrNull { it.id == first } ?: all.firstOrNull())?.id)
    private var down by mutableStateOf(false)
    private val reading get() = at == TEXT
    private val reader = Reader(around.feel)

    val step: UpdateStep get() {
        val u = work.state
        return when {
            left.isEmpty() -> UpdateStep.CLOSE
            u.installing -> UpdateStep.WAIT
            u.running != null -> if (u.progress?.phase == UpdatePhase.FINISHING) UpdateStep.WAIT else UpdateStep.PAUSE
            else -> UpdateStep.START
        }
    }

    /** What the big button does, and beside it how much has to come for that. */
    internal fun words(): Pair<String, String> = when (step) {
        UpdateStep.CLOSE -> "Close" to ""
        UpdateStep.WAIT -> "Installing" to ""
        UpdateStep.PAUSE -> "Pause" to ""
        UpdateStep.START -> {
            val u = work.state
            val open = left
            val size = HomePages.size(open.filterNot { it.launcher && u.launcherReady }.sumOf { it.bytes })
            if (open.all { it.launcher && u.launcherReady }) "Install" to "" else if (open.any { it.id in u.resumable }) "Continue" to ""
            else (if (open.size > 1) "Update all" else if (open[0].fresh) "Download" else "Update") to size
        }
    }

    internal fun title(): String {
        val open = left
        return if (open.isEmpty()) "Everything is up to date" else if (work.state.running != null) (if (open.any { it.id == work.state.running && it.fresh }) "Downloading" else "Updating")
            else if (open.size > 1) "${open.size} updates ready" else if (open[0].fresh) "Ready to download" else "Update ready"
    }

    private fun act() {
        val feel = around.feel
        when (step) {
            UpdateStep.CLOSE -> around.back()
            UpdateStep.WAIT -> feel.no()
            UpdateStep.PAUSE -> { feel.back(); work.pause() }
            // One that went wrong is tried again. The launcher goes last: installing it closes the app.
            UpdateStep.START -> { feel.ok(); work.start(left.sortedBy { it.launcher }.map { it.id }) }
        }
    }

    private fun choose(i: Int) { spot = i; things.getOrNull(i)?.let { shown = it.id } }
    private fun tap(i: Int) { choose(i); when (i) { MAIN -> act(); LATER -> around.back(); else -> around.feel.move() } }
    private fun read() { if (!reading) from = at; spot = TEXT }

    override fun press(act: Act, again: Boolean): Boolean {
        val feel = around.feel
        fun to(i: Int?) { if (i != null) { choose(i); feel.move() } else if (!again) feel.wall() }
        when (act) {
            Act.UP -> if (reading) reader.push(-1) else if (at == LATER) { read(); feel.move() } else to((if (at < 0) things.lastIndex else at - 1).takeIf { it >= 0 })
            Act.DOWN -> if (reading) reader.push(1) else to(if (at < 0) null else if (at < things.lastIndex) at + 1 else MAIN)
            Act.LEFT -> to(if (reading) from else if (at == LATER) MAIN else null)
            Act.RIGHT -> if (reading) { if (!again) feel.wall() } else if (at == MAIN && !alone && step != UpdateStep.CLOSE) to(LATER) else { read(); feel.move() }
            Act.FAR_UP, Act.FAR_DOWN -> reader.push(if (act == Act.FAR_UP) -4 else 4)
            Act.YES -> if (!again && !reading && !(unasked && SystemClock.uptimeMillis() - since < GUARD)) { down = true; if (at >= 0) { read(); feel.move() } else tap(at) }
            else -> return false
        }
        return true
    }
    override fun released(act: Act) { if (act == Act.YES) down = false }
    override fun enter(again: Boolean) { around.feel.look = look; if (!again) since = SystemClock.uptimeMillis(); work.seen() }
    override fun leave() { down = false }
    override fun close() = work.seen()

    override val hints get() = listOf(if (reading) Hint(Act.UPDOWN, "Read on") else Hint(Act.YES, if (at >= 0) "What is new" else "Choose"),
        Hint(Act.BACK, when (step) { UpdateStep.CLOSE -> "Close"; UpdateStep.PAUSE, UpdateStep.WAIT -> "Hide"; else -> "Later" }))

    @Composable
    override fun Draw() {
        val units = LocalUnits.current
        val small = units.narrow
        SideEffect { alone = small }
        Dark(0.66f, around.back) {
            Panel(PanelKind.WINDOW, Modifier.align(Alignment.TopCenter).padding(top = (units.high * 0.2f - 104).coerceAtLeast(16f).dp, bottom = 96.dp).width(minOf(1152, units.wide - 128).dp).fillMaxHeight()
                .pointerInput(Unit) { detectTapGestures { } }, 28, 28) {
                val gap = Arrangement.spacedBy(if (small) 20.dp else 28.dp)
                val side = if (small) 420.dp else 468.dp
                Row(Modifier.fillMaxWidth().weight(1f), gap) {
                    Column(Modifier.width(side).fillMaxHeight(), Arrangement.spacedBy(16.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Words(title(), letter = Letter.HEAD)
                            Words("Your games, saves and settings stay as they are." + if (left.any { it.launcher }) " Paradox closes at the end: open it again." else "", ink = LocalSkin.current.skin.colours.dim)
                        }
                        CompositionLocalProvider(LocalInWindow provides true) {
                            Rolling(Modifier.weight(1f)) { Rows { things.forEachIndexed { i, n -> key(n.id) { Thing(n, i) } } } }
                        }
                    }
                    Text(Modifier.weight(1f).fillMaxHeight())
                }
                // One under each half. A game's buttons are made for this width: in half of it their ends would meet and their words break.
                val (says, size) = words()
                Row(Modifier.fillMaxWidth().padding(top = 16.dp), if (small) Arrangement.Center else gap) {
                    BigButton(says, at == MAIN, { tap(MAIN) }, Modifier.width(side), note = size, down = down && at == MAIN)
                    if (!small && step != UpdateStep.CLOSE) BigButton(if (step == UpdateStep.START) "Later" else "Hide", at == LATER, { tap(LATER) }, Modifier.widthIn(max = side), down = down && at == LATER)
                }
            }
        }
    }

    @Composable
    private fun Thing(n: News, i: Int) {
        val how = Standing.of(n, work.state, open(n))
        val on = at == i
        val row = LocalSkin.current.skin.row
        // Our own mark is light on a dark line, and dark on a light one, as the words on it are.
        val ink = (if (on) row.on.ink else null) ?: row.plain?.ink ?: LocalSkin.current.skin.colours.ink
        RowLine(n.title, on, { tap(i) }, Modifier.inSight(on).heightIn(min = 86.dp), value = how.value, second = how.words, part = how.part, down = down && on, before = {
            Box(Modifier.size(54.dp, 66.dp), Alignment.Center) {
                if (n.launcher) Mark(44, tones = if (ink.luminance() < 0.5f) ParadoxMark.shade else ParadoxMark.light) else SmallCover(rememberArtBitmap(work.cover(n), 192), work.scene(n))
            }
        })
    }

    /** Everything that was missed, the newest first. */
    @Composable
    private fun Text(modifier: Modifier) {
        val n = things.firstOrNull { it.id == shown } ?: return
        reader.Moves()
        LaunchedEffect(shown) { reader.scroll.scrollTo(0) }
        val mark = LocalSkin.current.skin.colours.mark
        Box(modifier.drawBehind {
            if (!reading) return@drawBehind
            val room = 12 * density
            drawRect(mark, Offset(-room, -room), Size(size.width + 2 * room, size.height + 2 * room), style = Stroke(3 * density))
        }.pointerInput(Unit) { detectTapGestures { read() } }.clipToBounds()) {
            Column(Modifier.verticalScroll(reader.scroll).padding(bottom = 14.dp)) {
                Picture(n)
                val on = Modifier.padding(start = 4.dp, end = 14.dp)
                if (n.fresh) Words(n.about.ifBlank { "It loads while you look around, and waits while you play." }, on.padding(top = 20.dp))
                for (r in n.missed) {
                    Words(if (r.version.firstOrNull()?.isDigit() == true) "Version ${r.version}" else r.version.ifBlank { "What changed" }, on.padding(top = 20.dp, bottom = 6.dp), Letter.HEAD)
                    for (p in r.points.ifEmpty { listOf("Small fixes.") }) Row(on.padding(top = 8.dp)) {
                        Words("\u2022", Modifier.width(22.dp))
                        Words(p, Modifier.weight(1f))
                    }
                }
            }
        }
    }

    /** The game's own title picture and logo. */
    @Composable
    private fun Picture(n: News) {
        val b = work.banner(n)
        val back = rememberArtBitmap(b.picture, 1280)
        val logo = rememberArtBitmap(b.logo.takeIf { b.hanging == null }, 640)
        val mark = ParadoxMark.shade
        Box(Modifier.fillMaxWidth().height(if (LocalUnits.current.short) 132.dp else 176.dp).clipToBounds().drawBehind {
            drawRect(House.shadeMiddle)
            if (n.launcher) {
                val high = size.height * 1.45f
                paradoxMark(Offset(size.width - high * ParadoxMark.SHAPE - 24 * density, (size.height - high) / 2), high, mark)
                val wide = 260 * density
                with(Wordmark) { wordmark(Offset(24 * density, (size.height - wide / shape) / 2), wide / shape, House.ink) }
            }
            else if (back != null) hung(back, b.hanging)
            if (back != null && b.hanging == null) drawRect(House.shadeSoft)
            if (logo != null) {
                val room = 24 * density
                whole(logo, fitted(logo, Rect(room, room, size.width - room, size.height - room)))
            }
        }, Alignment.Center) { if (!n.launcher && logo == null && b.hanging == null) Words(n.title, letter = Letter.HEAD, align = TextAlign.Center) }
    }

    /** The picture fills the banner. Shows it a logo, then that stands in the middle, about a third as wide. */
    private fun DrawScope.hung(back: ImageBitmap, logo: Sides?) {
        if (logo == null) return covering(back, size.toRect())
        val unit = back.width / 1280f
        val k = maxOf(size.width / back.width, size.height / back.height, 0.34f * size.width / (logo.c * unit))
        val (w, h) = back.width * k to back.height * k
        val x = (size.width / 2 - (logo.a + logo.c / 2) * unit * k).coerceIn(size.width - w, 0f)
        val y = (size.height / 2 - (logo.b + logo.d / 2) * unit * k).coerceIn(size.height - h, 0f)
        drawImage(back, dstOffset = IntOffset(x.roundToInt(), y.roundToInt()), dstSize = IntSize(w.roundToInt(), h.roundToInt()), filterQuality = FilterQuality.Medium)
    }

    companion object {
        const val TEXT = -1
        const val MAIN = -2
        const val LATER = -3
        /** Nobody presses a button they have only just seen. */
        private const val GUARD = 700L
    }
}
