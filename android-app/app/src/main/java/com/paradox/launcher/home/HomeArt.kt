// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.home

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.IntSize
import androidx.core.content.res.ResourcesCompat
import com.paradox.launcher.R
import com.paradox.launcher.media.ArtBitmapCache
import com.paradox.launcher.shell.Units
import com.paradox.launcher.skin.Look
import com.paradox.launcher.ui.theme.ParadoxTokens.House
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The screen the pictures are made for: [size] in dots, [dot] dots for a unit. */
data class HomeScreen(val units: Units, val size: IntSize, val dot: Float)

/**
 * The pictures of Home, made before somebody needs them: every logo small, the big logos and the scenes of the page in front and the two beside
 * it. Of all others there are only tiny scenes, for the moment after a fast run in which the real one still comes.
 *
 * Everything here is read on the main thread and made on another one.
 */
class HomeArt(private val context: Context, private val scope: CoroutineScope, private val worker: CoroutineDispatcher = ArtBitmapCache.worker) {
    private class Made<T>(val key: String, val it: T)
    private val big = HashMap<String, Made<LogoArt>>()
    private val small = HashMap<String, Made<LogoArt>>()
    private val scenes = HashMap<String, Made<SceneArt>>()
    private val tiny = HashMap<String, Made<SceneArt>>()
    private val shapes = HashMap<String, Float>()
    private val names = ConcurrentHashMap<String, NameLines>()
    private var job: Job? = null
    /** What is being made, or was made. The texts of a page change all the time while something loads, its pictures don't. */
    private var wish: List<Any?>? = null
    /** Something is still being made. */
    val busy: Boolean get() = job?.isActive == true

    /** A weak phone gets smaller pictures. */
    var weak = false
    /** Behind the launcher's own page: black instead of nearly black. */
    var black = false
    /** Counts up when a picture came. What draws them reads it, so it draws again. */
    var news by mutableIntStateOf(0); private set
    /** The same, when a logo turned out to have another shape than its file says. */
    var reshaped by mutableIntStateOf(0); private set
    /** The pictures of the page in front are complete. */
    var ready by mutableStateOf(false); private set
    /** Those of the two pages beside it as well. */
    var around by mutableStateOf(false); private set

    fun big(id: String): LogoArt? = big[id]?.it
    fun small(id: String): LogoArt? = small[id]?.it
    fun scene(id: String): SceneArt? = scenes[id]?.it
    fun tiny(id: String): SceneArt? = tiny[id]?.it

    private val letters by lazy { runCatching { ResourcesCompat.getFont(context, R.font.archivo_semibold) }.getOrNull() ?: Typeface.DEFAULT_BOLD }

    private fun logoFile(page: HomePage, look: Look): String? = if (page.ownLogo) page.logo else look.file(look.skin.home.logo)?.path ?: page.logo

    /** How big the logo of each page is. A shape is only sure once its file was read, before that its first lines have to do. */
    fun sizes(pages: List<HomePage>, looks: (HomePage) -> Look, units: Units): List<LogoSize> = pages.map { size(it, looks(it), units) }

    private fun size(page: HomePage, look: Look, units: Units, sure: Float? = null): LogoSize {
        val file = if (page.own) null else logoFile(page, look)
        val shape = if (page.own) LogoMaker.OWN_SHAPE else if (file == null) NONE else sure ?: shapes[file] ?: LogoMaker.USUAL_SHAPE
        val name = if (shape == NONE) name(page.title) else null
        return LogoSize.of(units, name?.shape ?: shape, page.lines, if (page.dressed && !page.ownBack) look.skin.home.logoInBack else null, name?.letter ?: 0f)
    }

    /** A game without a logo shows its name. */
    private fun name(title: String): NameLines = names.getOrPut(title) { LogoMaker.lines(title, letters) }

    /** What the first lines of the files say. Only a moment, also for many games. */
    private fun firstShapes(pages: List<HomePage>, looks: List<Look>): Map<String, Float> = pages.indices.mapNotNull { if (pages[it].own) null else logoFile(pages[it], looks[it]) }.distinct().filter { it !in shapes }.associateWith { f ->
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeFile(f, o) }
        if (o.outWidth > 0 && o.outHeight > 0) (o.outWidth / o.outHeight.toFloat()).coerceIn(0.3f, 9f) else NONE
    }

    /** Makes what is missing, the page [at] first, and lets go of what is far away. The newest call counts. */
    fun want(pages: List<HomePage>, looksOf: (HomePage) -> Look, at: Int, screen: HomeScreen) {
        if (pages.isEmpty() || screen.size.width <= 0) return
        val looks = pages.map(looksOf)
        val new = pages.mapIndexed { i, p -> listOf(p.id, p.build, p.lines, if (p.own) null else logoFile(p, looks[i]), sceneKey(p, looks[i], screen)) } + at
        if (new == wish) return
        wish = new; ready = false; around = false
        job?.cancel()
        job = scope.launch {
            val n = pages.size
            val first = withContext(worker) { firstShapes(pages, looks) }
            if (first.isNotEmpty()) { shapes += first; reshaped++ }
            val near = listOf(at, at + 1, at - 1).map { it.mod(n) }.distinct()
            val far = pages.indices.sortedBy { min((it - at).mod(n), (at - it).mod(n)) }
            for ((step, i) in near.withIndex()) {
                val (page, look) = pages[i] to looks[i]
                logo(page, look, screen, true); logo(page, look, screen, false)
                if (step == 0 && n > 1) logo(pages[near[1]], looks[near[1]], screen, false)
                scene(page, look, screen)
                if (step == 0) ready = true
            }
            around = true
            val keep = near.mapTo(HashSet()) { pages[it].id }
            big.keys.retainAll(keep); scenes.keys.retainAll(keep)
            for (i in far) logo(pages[i], looks[i], screen, false)
            for (i in far) tinyScene(pages[i], looks[i], screen)
            pages.mapTo(HashSet()) { it.id }.let { ids -> small.keys.retainAll(ids); tiny.keys.retainAll(ids) }
        }
    }

    /** Memory is short: only what is in sight stays. */
    fun trim(at: String?) {
        job?.cancel(); wish = null; ready = false; around = false
        big.keys.retainAll { it == at }; scenes.keys.retainAll { it == at }; tiny.clear()
    }

    private class NewLogo(val key: String, val shape: Float?, val art: LogoArt)

    private suspend fun logo(page: HomePage, look: Look, screen: HomeScreen, large: Boolean) {
        val into = if (large) big else small
        val file = if (page.own) null else logoFile(page, look)
        val old = into[page.id]?.key
        val expected = size(page, look, screen.units)
        val new = withContext(worker) {
            val stamp = file?.let { File(it).lastModified() } ?: 0
            fun key(z: LogoSize) = "${if (page.own) "" else file ?: page.title}|$stamp|${(z.wide * screen.dot).roundToInt()}|${(z.wide * z.small * screen.dot).roundToInt()}"
            if (old == key(expected)) return@withContext null
            val picture = file?.let { read(it, (max(expected.wide, expected.high) * screen.dot * if (large) 1f else expected.small).roundToInt().coerceAtLeast(160)) }?.let(LogoMaker::trimmed)
            // Now it is sure which shape it has. A file that can't be read is written as a name.
            val shape = if (file == null) null else picture?.let { (it.width / it.height.toFloat()).coerceIn(0.3f, 9f) } ?: NONE
            val z = size(page, look, screen.units, shape)
            val unit = screen.dot * if (large) 1f else z.small
            val (w, h) = (z.wide * unit).roundToInt() to (z.high * unit).roundToInt()
            NewLogo(key(z), shape, LogoMaker.make(w, h, unit, large) { canvas ->
                if (page.own) LogoMaker.own(canvas, w, h) else if (picture != null) LogoMaker.file(canvas, picture, w, h, look.skin.pixel) else LogoMaker.name(canvas, name(page.title), w, h, letters)
            }).also { picture?.recycle() }
        } ?: return
        if (file != null && new.shape != null && shapes[file] != new.shape) { shapes[file] = new.shape; reshaped++ }
        into[page.id] = Made(new.key, new.art); news++
    }

    /** The picture of a page only changes with these. A look whose buttons came into memory a moment later has the same picture. */
    private fun sceneKey(page: HomePage, look: Look, screen: HomeScreen) =
        listOf(page.own, page.dressed, look.id, look.folder, look.skin.home, page.back, page.cover, if (page.cover == null) page.title else "", page.colour, black && !page.dressed, screen).joinToString("|")

    private suspend fun scene(page: HomePage, look: Look, screen: HomeScreen) {
        val key = sceneKey(page, look, screen)
        if (scenes[page.id]?.key == key) return
        val made = make(page, look, screen, if (weak) 2 / 3f else 1f)
        scenes[page.id] = Made(key, made); news++
    }

    private suspend fun tinyScene(page: HomePage, look: Look, screen: HomeScreen) {
        val key = sceneKey(page, look, screen)
        if (tiny[page.id]?.key == key) return
        tiny[page.id] = Made(key, make(page, look, screen, 1 / 12f))
    }

    /** [k]: how big, 1 is the whole screen. What it was made from goes at once. Left to Android it would stay until the next big clean-up, and a turn needs 15 MB of it. */
    private suspend fun make(page: HomePage, look: Look, screen: HomeScreen, k: Float): SceneArt = withContext(worker) {
        val used = ArrayList<Bitmap>()
        val size = IntSize((screen.size.width * k).roundToInt().coerceAtLeast(1), (screen.size.height * k).roundToInt().coerceAtLeast(1))
        SceneMaker(screen.units, size, screen.dot * k, weak, if (black) Color.Black else House.room) { file, side -> read(file, side)?.also(used::add) }.make(page, look).also { used.forEach(Bitmap::recycle) }
    }

    private fun read(file: String, side: Int): Bitmap? = ArtBitmapCache.decode(file, side.coerceAtLeast(16))

    private companion object {
        /** The shape of a logo that isn't there. */
        const val NONE = 0f
    }
}
