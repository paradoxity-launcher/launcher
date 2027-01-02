// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.runner

import com.paradox.launcher.social.NetRoom
import org.json.JSONObject

/** What the game says about the other player (SDK v7, `net_report`). */
data class NetReport(
    val state: String = "alone", val percent: Int = 0, val why: String = "", val reason: Int = 0,
    val ms: Int = 0, /** Only the host decides here. */ val watching: Boolean = false, val screen: String = ""
) {
    companion object {
        fun of(json: String): NetReport? = runCatching {
            JSONObject(json).let { NetReport(it.getString("state"), it.optInt("percent").coerceIn(0, 100), it.optString("why"), it.optInt("reason"), it.optInt("ms"), it.optBoolean("watching"), it.optString("screen")) }
        }.getOrNull()
    }
}

/** What the player sees of it. */
data class OnlineView(
    /** The other player, without the @. Blank: nobody. */
    val with: String = "",
    /** This player visits: the game, its saves and its pause belong to the other one. */
    val visit: Boolean = false,
    /** Covers the picture until the visitor is in the game: what happens now. */
    val cover: String? = null,
    /** 0 to 100 while the game comes over, else -1. */
    val percent: Int = -1,
    /** One small line over the game while something is different from normal. */
    val line: String = "",
    /** [line] only says why nothing happens here. Most hosts go on at once, so it waits a few seconds. */
    val later: Boolean = false,
    /** [line] is about a screen of the game (a map, a menu, a film): their titles are in the middle of the top. */
    val screen: Boolean = false,
    /** The touch buttons are grey and do nothing: the host decides. */
    val watching: Boolean = false,
    /** Both play. */
    val together: Boolean = false,
    /** The visit is over, and why. */
    val over: String? = null,
    /** Joining again can help: nothing is wrong with the games themselves. */
    val again: Boolean = false
)

/** Something to say once. [good]: with the sound for good news. */
data class OnlineNews(val title: String, val text: String, val good: Boolean, /** Whom it is about. */ val who: String)

/**
 * Playing with a friend on another device, without its picture and without its connection: what the
 * network and the game say goes in, what the player sees comes out. No clock inside.
 */
class OnlineGame(
    /** Whose game this is a visit to. Blank: the player's own game. */ private val host: String,
    /** The game shows its own page on the way there. */ private val live: Boolean = false,
    private val news: (OnlineNews) -> Unit
) {
    val visit get() = host.isNotEmpty()
    var view = first()
        private set
    private var room: NetRoom? = null
    private var report = NetReport()
    private var wasTogether = false
    private var begun = false
    private var reached = false
    private var waiting = ""

    private fun first() = if (host.isEmpty()) OnlineView() else OnlineView(host, visit = true, cover = if (live) null else NO_NETWORK)

    /** 0 nobody, 1 this game is the real one, 2 a visit. */
    val role: Int get() = when { view.over != null -> 0; visit -> 2; room != null -> 1; else -> 0 }

    /** The network gave a seat, or took it. */
    fun seat(r: NetRoom?) {
        val before = room
        if (view.over != null) return
        room = r
        if (visit) {
            if (r != null) begun = true
            else if (begun) { end("@$host stopped playing."); return }
        } else if (before != null && r?.with != before.with) {
            if (wasTogether) news(OnlineNews("@${before.with} left", "You play on alone", good = false, before.with))
            report = NetReport(); wasTogether = false
        }
        look()
    }

    /** Whether this device reaches ParadoxNet. */
    fun network(open: Boolean) { if (open != reached) { reached = open; if (view.over == null) look() } }

    /** The player said yes to an invite, and the friend's game isn't there yet: what they wait for. Blank: nothing. A game that goes over by itself is played on meanwhile. */
    fun waits(what: String) { if (what != waiting) { waiting = what; if (view.over == null) look() } }

    /** The game has ended on this device. */
    fun gameOver() { if (visit && view.over == null) end("@$host stopped playing.") }

    /** There is no seat, and trying again won't help. */
    fun refused(why: String) { if (visit && why.isNotEmpty()) end(why) }

    fun heard(r: NetReport) {
        if (view.over != null) return
        report = r
        val with = room?.with ?: host
        if (r.state == "ended") {
            // Ended here, on purpose: there is nothing to tell.
            if (r.why == "self") { wasTogether = false; if (visit) end("") else { report = NetReport(); look() }; return }
            val why = problem(r, with)
            if (visit) { end(why ?: "@$with stopped playing.", again = r.why in AGAIN); return }
            if (why != null) news(OnlineNews("@$with could not join", why, good = false, with))
            else if (wasTogether) news(OnlineNews("@$with left", "You play on alone", good = false, with))
            wasTogether = false
        }
        if (r.state == "together" && !wasTogether) {
            wasTogether = true
            news(OnlineNews(if (visit) "You are in" else "@$with is here", if (visit) "You play in @$with's game" else "You play together now", good = true, with))
        }
        look()
    }

    private fun end(why: String, again: Boolean = false) { view = OnlineView(host, visit = true, over = why, again = again) }

    private fun look() {
        val with = room?.with ?: host
        val s = report.state
        view = OnlineView(
            with, visit,
            // Once in the game, a repair is only a line: the last picture stays.
            cover = if (!visit || wasTogether || live) null else when (s) { "joining" -> if (report.percent > 0) COMING else CONNECTING; "catching", "waiting" -> CATCHING; else -> if (waiting.isNotEmpty() && reached) waiting else if (reached || begun) CONNECTING else NO_NETWORK },
            percent = if (visit && !wasTogether && s == "joining" && report.percent > 0) report.percent else -1,
            line = when {
                with.isEmpty() || room == null && !visit -> waiting
                visit && !wasTogether -> ""
                s == "joining" || s == "catching" || visit && s == "alone" -> if (visit) "Connecting to @$with again" else if (wasTogether) "@$with is coming back" else "@$with is joining"
                s == "waiting" -> "Waiting for @$with"
                s == "away" -> if (visit) "@$with paused the game" else "@$with is away"
                visit && report.watching && report.screen !in QUIET -> if (report.screen == "movie") "@$with can skip this" else "@$with is choosing"
                else -> ""
            },
            later = visit && s == "together" && report.screen != "movie",
            screen = s == "together" && report.screen != "level",
            watching = visit && (report.watching || s != "together"), together = s == "together"
        )
    }

    private companion object {
        const val CONNECTING = "Connecting"
        const val NO_NETWORK = "Connecting to ParadoxNet"
        const val COMING = "Getting the game"
        const val CATCHING = "Almost there"
        /** Nothing is decided there. "page": results, or everybody has fallen, and the only way is on. Dying shows no line of ours, in no game. */
        val QUIET = setOf("loading", "page")
        val AGAIN = setOf("different", "broken", "gone")

        /** Why it can't work, when it is not just that someone left. */
        fun problem(r: NetReport, with: String): String? = when (r.why) {
            "version" -> "You and @$with have different versions of the game. Update it on both devices."
            "refused" -> when (r.reason) {
                1 -> "You and @$with have different versions of the game. Update it on both devices."
                2 -> "Your game files are not the same as @$with's. Both need the same edition of the game."
                else -> "A setting that changes the game is different. Put the game's settings back on both devices."
            }
            "different", "broken" -> "The two games did not stay the same. Try to join again."
            "removed" -> "@$with ended your visit."
            "gone" -> "The connection to @$with was gone for too long."
            else -> null
        }
    }
}
