// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.home

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.IntSize
import com.paradox.launcher.account.PlayerProfile
import com.paradox.launcher.feel.Feel
import com.paradox.launcher.parts.Act
import com.paradox.launcher.parts.Hands
import com.paradox.launcher.parts.Hint
import com.paradox.launcher.shell.Place
import com.paradox.launcher.shell.Units
import com.paradox.launcher.skin.Look

/** What Home asks the launcher to do. */
interface HomeWork {
    fun does(what: HomeDo, id: String)
    /** The list of everything that can be done with this game. */
    fun options(id: String)
    fun allGames()
    fun friends()
    fun me()
    fun updates()
    /** The player has turned the row once, so nobody has to tell them any more. */
    fun turned()
    /** The row stands on this page now, or it moves: null. */
    fun stands(page: HomePage?) {}
}

/** Who says what a page wears. */
fun interface Looks {
    fun of(page: HomePage): Look
    /** False as long as its look is still on the way: then its buttons wait, so that nobody sees them change. */
    fun ready(page: HomePage): Boolean = true
    /** [near]: the pages in front and beside it, the most important one first. */
    fun want(all: List<HomePage>, near: List<HomePage>) {}
}

/** The upper right corner: you, what waits, the time, the battery. */
data class CornerInfo(
    val me: PlayerProfile = PlayerProfile(), /** People who wait for an answer. */ val waiting: Int = 0,
    /** Updates that wait, or how far a download is. Empty: nothing. */ val updates: String = "",
    val battery: Int = 100, val charging: Boolean = false
)

/**
 * The game somebody stops on fills the whole screen. Left and right change the whole menu, up and down go through its buttons.
 *
 * This is what Home knows. How it is drawn stands in HomeView.kt, what is on a page in [HomePages], where the logos are in [Row].
 */
class HomePlace(private val work: HomeWork, private val feel: Feel, val art: HomeArt, private val looks: Looks, turnedBefore: Boolean) : Place {
    override val name = NAME
    var pages by mutableStateOf<List<HomePage>>(emptyList()); private set
    var corner by mutableStateOf(CornerInfo())
    /** The page in front: it gets the buttons. */
    var at by mutableIntStateOf(0); private set
    /** The page the row stood still on last. This one and the two beside it are made, so that nothing has to be made at a press. */
    var still by mutableIntStateOf(0); private set
    /** The button that is chosen. */
    var item by mutableIntStateOf(0); private set
    /** The button a controller presses right now. */
    var down by mutableIntStateOf(-1)
    /** The logo a finger rests on, or -1. */
    var touched by mutableIntStateOf(-1)
    /** Counts the pictures while something moves. What moves reads it when it is drawn, so nothing is laid out again. */
    var frame by mutableIntStateOf(0); private set
    var moving by mutableStateOf(false); private set
    /** Counts up when a page got its look. */
    private var dressed by mutableIntStateOf(0)
    /** A window lies over the page and says itself what the buttons do. */
    var covered by mutableStateOf(false)
    /** A message stands where the corner is. */
    var message by mutableStateOf(false)
    /** Counts up when a logo has landed: then a light runs over it. */
    var landed by mutableIntStateOf(0); private set
    var turnedOnce by mutableStateOf(turnedBefore); private set
    /** Nothing slides. */
    var calm = false
        set(value) { field = value; motion.calm = value }

    var motion = RowMotion(1, 0, Ears()); private set
    var row: Row? = null; private set
    private var screen: HomeScreen? = null

    val page: HomePage? get() = pages.getOrNull(at)
    /** The page in front and the two beside it, the most important one first. */
    val near: List<HomePage> get() = if (pages.isEmpty()) emptyList() else listOf(at, at + 1, at - 1).map { pages[it.mod(pages.size)] }.distinct()
    override val look: Look get() = page?.let(::lookOf) ?: Look.HOUSE
    fun lookOf(page: HomePage): Look { dressed; return if (page.dressed) looks.of(page) else Look.HOUSE }
    fun dressedYet(page: HomePage): Boolean { dressed; return !page.dressed || looks.ready(page) }
    /** The page in front wears its look, and all its pictures are there. */
    val ready: Boolean get() = page?.let(::dressedYet) == true && art.ready

    private inner class Ears : RowMotion.Hear {
        override fun pass(n: Int, side: Int, more: Float) = feel.pass(n, side, more)
        override fun land(n: Int, more: Float) { feel.land(n, more); landed++ }
        override fun chosen(n: Int) { at = n; item = 0; down = -1; feel.look = look }
    }

    /** What the launcher knows has changed. The page in front stays in front, also when the order is another one. */
    fun show(new: List<HomePage>) {
        if (new == pages) return
        val same = new.map { it.id } == pages.map { it.id }
        val front = page?.id
        val group = page?.group
        val before = page?.buttons?.getOrNull(item)?.what
        val lines = new.map { it.lines to it.logo } != pages.map { it.lines to it.logo }
        pages = new
        if (!same) {
            // Another version of the same game takes its place.
            val n = new.indexOfFirst { it.id == front }.takeIf { it >= 0 } ?: new.indexOfFirst { it.group == group }.takeIf { it >= 0 } ?: at.coerceIn(0, new.lastIndex)
            motion = RowMotion(new.size, n, Ears()).also { it.calm = calm }
            moving = false; at = n; still = n
        }
        // The chosen button stays the same one, also when a line came or went above it.
        page?.buttons.orEmpty().let { b -> item = b.indexOfFirst { it.what == before }.takeIf { it >= 0 && same } ?: item.coerceIn(0, (b.size - 1).coerceAtLeast(0)) }
        if (!same || lines) lineUp()
        pictures()
        feel.look = look
        redraw(); tell()
    }

    /** The pictures were let go while something else was in front. Here they are wanted again. */
    fun fetch() = pictures()

    /** A game got its look, or a logo has another shape. */
    fun dress() { dressed++; lineUp(); pictures(); feel.look = look; redraw(); tell() }

    /** How big the screen is. */
    fun fit(units: Units, size: IntSize, dot: Float) {
        val new = HomeScreen(units, size, dot)
        if (new == screen) return
        screen = new
        lineUp(); pictures(); redraw()
    }

    private fun lineUp() { val s = screen ?: return; if (pages.isNotEmpty()) row = Row(s.units, art.sizes(pages, ::lookOf, s.units)) }
    private fun pictures() {
        if (pages.isNotEmpty()) looks.want(pages, near.filter { it.dressed })
        screen?.let { art.want(pages, ::lookOf, at, it) }
    }

    /** Everything that moves is worked out once for each picture, and then only drawn. */
    private fun redraw() { row?.place(motion.place, motion.run); frame++ }

    /** Behind the start picture: the row stands [by] games beside the page in front. Null: in its place again. */
    fun rehearse(by: Float?) { if (moving) return; if (by == null) motion.show(at) else motion.rehearse(at + by); redraw() }
    /** The light runs over the logo in front. */
    fun light() { landed++ }

    /** This game is in front, without a turn: something else lies over the row. False: it isn't in the row. */
    fun bring(id: String): Boolean {
        val n = pages.indexOfFirst { it.id == id }
        if (n < 0) return false
        if (n != at || moving) { motion.show(n); at = n; still = n; item = 0; down = -1; moving = false; feel.look = look; pictures(); redraw(); tell() }
        return true
    }

    // ---- Moving

    fun turn(by: Int, now: Long): Boolean {
        if (!motion.turn(by, now)) { feel.wall(); return false }
        if (!turnedOnce) { turnedOnce = true; work.turned() }
        go()
        return true
    }

    /** To page [i], the short way round. */
    fun reach(i: Int, now: Long) { val by = (i - at).mod(pages.size); if (by != 0) turn(if (by == pages.size - 1) -1 else by, now) }

    fun grab(units: Float, now: Long) { if (pages.size > 1) { motion.grab(units / GAME, now); go() } }
    fun push(units: Float, now: Long) { motion.push(units / GAME, now) }
    fun release(now: Long) { val from = at; motion.release(now); if (at != from && !turnedOnce) { turnedOnce = true; work.turned() }; go() }
    /** Another place comes over it: the row goes to its end at once. */
    private fun settle() { if (moving) { motion.show(at); moving = false; still = at; pictures(); redraw(); tell() } }

    private fun go() { redraw(); if (motion.moving) { moving = true; tell() } }
    private fun tell() = work.stands(if (moving) null else page)

    /** The next picture. Returns false when everything stands still. */
    fun step(dt: Float, now: Long): Boolean {
        motion.step(dt, now)
        redraw()
        if (motion.moving) return true
        moving = false; still = at
        pictures(); tell()
        return false
    }

    // ---- Buttons

    override fun press(act: Act, again: Boolean): Boolean = press(act, again, SystemClock.uptimeMillis())

    fun press(act: Act, again: Boolean, now: Long): Boolean {
        val p = page ?: return false
        when (act) {
            Act.LEFT, Act.RIGHT -> { motion.held = true; turn(if (act == Act.LEFT) -1 else 1, now) }
            Act.UP, Act.DOWN -> {
                val to = item + if (act == Act.UP) -1 else 1
                if (to in p.buttons.indices) { item = to; feel.move() } else if (!again) feel.wall()
            }
            Act.YES -> if (!again) { down = item; p.buttons.getOrNull(item)?.let { does(it, p) } }
            Act.MORE -> if (pages.size > 1) work.allGames() else return false
            Act.OPTIONS -> options()
            Act.OTHER -> if (corner.waiting > 0) work.friends() else return false
            else -> return false
        }
        return true
    }

    override fun released(act: Act) { if (act == Act.LEFT || act == Act.RIGHT) motion.held = false; if (act == Act.YES) down = -1 }

    /** Nothing is held any more: another app is in front. */
    fun letGo() { motion.held = false; down = -1 }

    fun choose(i: Int) { if (i != item && page?.buttons?.indices?.contains(i) == true) item = i }

    /** A finger pressed button [i] of page [of]. While the row turns, only buttons that can already be seen do something. */
    fun tap(of: String, i: Int) {
        val p = page?.takeIf { it.id == of && (row?.menuSee(at) ?: 0f) > 0.5f } ?: return
        choose(i); p.buttons.getOrNull(i)?.let { does(it, p) }
    }

    private fun does(b: HomeButton, p: HomePage) { if (b.what == HomeDo.NOTHING) feel.no() else if (b.what == HomeDo.OPTIONS) work.options(p.id) else work.does(b.what, p.id) }
    fun options() { val p = page ?: return; if (p.own || !p.here) work.does(HomeDo.LAUNCHER, p.id) else work.options(p.id) }
    fun friends() = work.friends()
    fun me() = work.me()
    fun updates() = work.updates()

    /** What the buttons do on page [p]. It belongs to the page: every game has its own signs and letters there. */
    fun hintsOf(p: HomePage, units: Units, hands: Hands): List<Hint> = listOfNotNull(
        if (turnedOnce || pages.size < 2) null else Hint(Act.SIDE, "Other game"),
        if (p.own || !p.here || pages.size < 3 || units.narrow && !hands.touch) null else Hint(Act.MORE, "All games"),
        // A finger needs no second Options where the page has it as a button.
        if (p.own || !p.here || hands.touch && !p.ready) null else Hint(Act.OPTIONS, "Options"),
        Hint(Act.YES, "Choose")
    )

    override fun enter(again: Boolean) { feel.look = look }
    override fun leave() { settle(); motion.held = false; down = -1 }

    @Composable override fun Draw() = Home(this)

    /** Which logo is at this place, in units. The small ones have some room around them, so that a finger finds them. -1: none. */
    fun logoAt(px: Float, py: Float): Int {
        val r = row ?: return -1
        return (0 until r.count).firstOrNull { i ->
            val small = r.open[i] < 0.5f
            val (w, h) = r.logos[i].wide * r.scale[i] / 2 + (if (small) 40 else 0) to r.logos[i].high * r.scale[i] / 2 + (if (small) 22 else 0)
            (r.see[i] > 0.3f || !small) && px in r.x[i] - w..r.x[i] + w && py in r.y[i] - h..r.y[i] + h
        } ?: -1
    }

    companion object {
        const val NAME = "home"
        /** A finger pushes this many units for one game. */
        private const val GAME = 300f
    }
}
