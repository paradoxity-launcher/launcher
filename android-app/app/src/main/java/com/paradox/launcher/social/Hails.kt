// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.social

import com.paradox.launcher.model.AchievementItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** News. From a person their circle comes first, and the words roll out of it. An achievement comes in the game's own pop-up. */
data class Hailed(
    /** A friend by name, or a guest at this device by the seat (from 0). */
    val who: String = "", val seat: Int = -1,
    val title: String, val text: String = "",
    /** They want to play. It can be pressed, and that only opens the question. */
    val invite: Invite? = null,
    /** Somebody leaves. */
    val bye: Boolean = false,
    /** The line: something is not as usual. It stands there as long as that is true, and makes no sound. */
    val stays: Boolean = false,
    /** An achievement. [number]: its place in the game's list. [more]: so many came with it that get no pop-up of their own. */
    val goal: AchievementItem? = null, val number: Int = 0, val more: Int = 0,
    /** How long it stays, when that isn't the usual time. */
    val ms: Long = 0,
    /** Only true at this moment ("The game starts"). Nobody hears it later. */
    val now: Boolean = false
) {
    val showMs: Long get() = when { stays -> Long.MAX_VALUE; ms > 0 -> ms; goal != null -> 4_200L; invite != null -> Hails.INVITE_MS; else -> 4_200L + (title.length + text.length) * 22 }

    /** The same person again: only the words change, nothing rolls a second time. */
    fun sameAs(h: Hailed?) = h != null && goal == null && h.goal == null && who == h.who && seat == h.seat && (invite == null) == (h.invite == null)
}

/**
 * News, never two at once. Each invite comes once, and the newest speaks for all that wait. One nobody answered stays in Friends with
 * the red number. The line makes room for everything else, and comes back after it.
 */
class Hails(/** The second line of an invite. */ private val under: (Invite) -> String = { it.game.title }) {
    private val line = ArrayList<Hailed>()
    private var standing: Hailed? = null
    private var invites: List<Invite> = emptyList()
    private val met = HashSet<Invite>()
    private val _showing = MutableStateFlow<Hailed?>(null)
    val showing: StateFlow<Hailed?> = _showing

    private val free get() = _showing.value.let { it == null || it.stays }
    private fun next(): Hailed? = line.removeFirstOrNull() ?: standing

    /** The invites there are now. One that was taken back or answered leaves at once. */
    fun update(all: List<Invite>) {
        invites = all
        met.retainAll(all.toSet())
        line.removeAll { it.invite != null }
        val new = all.filter { it !in met }.maxByOrNull { it.atMs }?.let { Hailed(it.from, title = "@${it.from} invites you", text = under(it), invite = it) }
        when {
            free -> if (new != null) _showing.value = new
            _showing.value?.invite != null -> _showing.value = new ?: next()
            // Somebody just came or wrote. That is over soon.
            new != null -> line.add(0, new)
        }
    }

    /** These are nothing new: they were there before. */
    fun knows(all: List<Invite>) { met += all; update(all) }

    /** Somebody came, left or wrote. */
    fun say(h: Hailed) {
        if (free || h.sameAs(_showing.value)) { _showing.value = h; return }
        line.removeAll(h::sameAs)
        line += h
    }

    /** An achievement. An old save can earn a lot at once: two wait, and the last of them says how many more there are. */
    fun earned(goal: AchievementItem, number: Int) {
        val h = Hailed(title = goal.title, goal = goal, number = number)
        if (free) { _showing.value = h; return }
        if (line.count { it.goal != null } < WAITING) { line += h; return }
        val last = line.indexOfLast { it.goal != null }
        line[last] = line[last].copy(more = line[last].more + 1)
    }

    /** What is not as usual right now, or null. */
    fun stay(h: Hailed?) {
        standing = h?.copy(stays = true)
        if (free) _showing.value = standing
    }

    /** Nobody looks any more: a game is in front, or the screen is dark. What was only true at that moment isn't said later. */
    fun away() {
        line.removeAll { it.now }
        if (_showing.value?.now == true) _showing.value = next()
    }

    /** Its time is over, or the player went to look. */
    fun done() {
        if (_showing.value?.invite != null) met += invites
        _showing.value = next()
    }

    /** The menu over the game opens. It tells everything that was still to be said. */
    fun clear() {
        met += invites
        line.clear()
        standing = null
        _showing.value = null
    }

    companion object {
        const val INVITE_MS = 9_000L
        private const val WAITING = 2
    }
}
