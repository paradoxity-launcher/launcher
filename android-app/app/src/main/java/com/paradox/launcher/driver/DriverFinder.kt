// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.driver

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.paradox.launcher.model.GpuDriverEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * "Find the best driver".
 * Gets every driver that fits this chip, lets each draw the same scene in a process of its own, and proposes the
 * fastest one that draws it right. The player's choice only changes when they say so.
 *
 * Every driver has two turns, the second time in the other order, so that a phone getting warm is no disadvantage for
 * the last one. The better turn counts. A driver has to be clearly faster than the phone's own to be proposed.
 */
class DriverFinder(
    private val scope: CoroutineScope,
    /** What is on this device, the phone's own first. */
    private val here: () -> List<GpuDriverEntry>,
    private val offered: () -> List<CatalogDriver>,
    private val get: suspend (CatalogDriver, (Float) -> Unit) -> GpuDriverEntry?,
    private val attempt: suspend (GpuDriverEntry, Float) -> Tried,
    /** Deletes one that was only here for the test. */
    private val drop: (String) -> Unit
) {
    enum class Now { WAITS, LOADS, TRIES, RIGHT, WRONG, FAILS, MISSED }
    data class Line(val id: String, val name: String, val by: String, val now: Now = Now.WAITS, val fps: Double = 0.0, val share: Float = 0f)

    var lines by mutableStateOf<List<Line>>(emptyList()); private set
    var running by mutableStateOf(false); private set
    /** The one to take, once all were tried. */
    var best by mutableStateOf<String?>(null); private set
    /** How much faster [best] is than the phone's own, in percent. Null: the own one doesn't work. */
    var gain by mutableStateOf<Int?>(null); private set
    private var job: Job? = null

    private fun set(id: String, change: (Line) -> Line) { lines = lines.map { if (it.id == id) change(it) else it } }

    fun start() {
        if (running) return
        running = true; best = null; gain = null
        job = scope.launch {
            val brought = ArrayList<String>()
            try {
                val had = here()
                val more = offered().filter { o -> had.none { it.id == o.id } }
                lines = had.map { Line(it.id, if (it.isStock) "Your device's own" else it.name, it.vendor.takeIf { v -> !it.isStock }.orEmpty()) } + more.map { Line(it.id, it.name, it.by) }
                val all = ArrayList(had)
                // Everything is here before the first one is measured: a download would slow a test down.
                for (o in more) {
                    set(o.id) { it.copy(now = Now.LOADS) }
                    val got = get(o) { share -> set(o.id) { it.copy(share = share) } }
                    if (got != null) { all += got; brought += got.id }
                    set(o.id) { it.copy(now = if (got == null) Now.MISSED else Now.WAITS) }
                }
                val seen = HashMap<String, Tried>()
                for (turn in listOf(all.toList(), all.reversed())) for (d in turn) {
                    if (!isActive) return@launch
                    val before = seen[d.id]
                    if (before != null && !before.right) continue
                    set(d.id) { it.copy(now = Now.TRIES) }
                    var now = attempt(d, SECONDS)
                    val own = seen[DriverManager.SYSTEM]?.takeIf { it.right }
                    // It can draw the known picture and still get a real scene wrong.
                    if (now.right && own != null && !d.isStock && now.apart(own) > FAR_APART) now = now.copy(right = false)
                    val kept = if (before != null && now.right && before.fps > now.fps) before else now
                    seen[d.id] = kept
                    set(d.id) { it.copy(now = when { kept.right -> Now.RIGHT; kept.why.isEmpty() -> Now.WRONG; else -> Now.FAILS }, fps = kept.fps) }
                }
                val right = all.filter { seen[it.id]?.right == true }
                val own = seen[DriverManager.SYSTEM]?.takeIf { it.right }
                val top = right.maxByOrNull { seen[it.id]!!.fps }
                val take = if (own != null && (top == null || seen[top.id]!!.fps < own.fps * WORTH_IT)) DriverManager.SYSTEM else top?.id
                gain = own?.let { o -> take?.let { ((seen[it]!!.fps / o.fps - 1) * 100).roundToInt() } }
                best = take
            } finally {
                // The others were only guests. Whoever wants one later takes it from the list.
                for (id in brought) if (id != best) drop(id)
                running = false
            }
        }
    }

    fun stop() { job?.cancel() }

    companion object {
        const val SECONDS = 1.6f
        /** Less is within what one phone measures from one minute to the next. */
        const val WORTH_IT = 1.05
        /** Drivers round differently. More than this is another picture. */
        const val FAR_APART = 6.0
    }
}
