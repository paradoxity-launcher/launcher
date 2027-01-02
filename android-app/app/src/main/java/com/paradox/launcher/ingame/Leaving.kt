// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.ingame

import com.paradox.launcher.home.HomePages
import com.paradox.launcher.model.AchievementItem
import com.paradox.launcher.sheet.Sheet
import com.paradox.launcher.sheet.SheetLine
import com.paradox.launcher.sheet.SheetRow
import com.paradox.launcher.social.MultiplayerController

/**
 * The questions about leaving: a running game, one that still loads, one that did not start. They stand in the middle and wear the
 * game's look. A second press right after the first one doesn't count.
 */
internal object Leaving {
    private fun ask(title: String, text: String, vararg rows: SheetRow?, lines: List<SheetLine> = emptyList(), exact: List<String> = emptyList()) =
        Sheet(title, text, rows.filterNotNull(), guardMs = MultiplayerController.GUARD_MS, question = true, lines = lines, exact = exact)

    /** The end of a session: how long it was, what was earned in it, and what comes next. */
    fun end(minutes: Int, won: List<AchievementItem>, next: AchievementItem?, guest: String, waits: Boolean, home: () -> Unit, stay: () -> Unit, again: () -> Unit) = ask(
        played(minutes), "What you did since you last saved in the game is lost." + if (guest.isEmpty()) "" else " It also ends for @$guest.",
        SheetRow("home", "Home") { home() },
        SheetRow("stay", "Keep playing", stays = true) { stay() },
        SheetRow("again", "Restart the game", if (waits) "What you changed in Settings starts to work." else "", stays = true) { again() },
        lines = won.take(3).map { SheetLine("${it.title}: done") } + listOfNotNull(
            if (won.size > 3) SheetLine("And ${won.size - 3} more") else null,
            next?.let { SheetLine("Next: ${it.title}. ${it.description}".trim(), dim = true) }
        )
    )

    fun played(minutes: Int): String = when {
        minutes < 2 -> "1 minute played"
        minutes < 60 -> "$minutes minutes played"
        else -> HomePages.played(minutes) + " played"
    }

    /** The game belongs to [host]: it goes on without this player. [quit]: when leaving it doesn't close the own one. */
    fun visit(host: String, leave: () -> Unit, stay: () -> Unit, quit: SheetRow? = null) = ask("Leave @$host's game?", "@$host plays on. You can join again.",
        SheetRow("leave", "Leave") { leave() }, SheetRow("stay", "Keep playing", stays = true) { stay() }, quit)

    fun restart(game: String, later: () -> Unit, now: () -> Unit) = ask("Restart $game?", "Save in the game first. Then what you changed starts to work.",
        SheetRow("later", "Later", "It is used at the next start.", stays = true) { later() }, SheetRow("again", "Restart now") { now() })

    /** The game rested here, and the player went on with it on another device. */
    fun wentOn(game: String, at: String, there: () -> Unit, stay: () -> Unit) = ask("You went on elsewhere", "You played $game on another device $at. The game here doesn't know about that.",
        SheetRow("there", "Go on from there", "It starts again here with that save.") { there() },
        SheetRow("stay", "Stay here", "When you leave, you choose which save counts.", stays = true) { stay() })

    /** While something loads. [host]: whose game it is, when it is a visit. [began]: somebody has already played. */
    fun stop(host: String?, began: Boolean, stay: () -> Unit, stop: () -> Unit) = ask(
        if (host == null) "Stop loading?" else "Stop joining?",
        if (host != null) "@$host plays on. You can join again." else if (began) "The game closes. What you saved in it stays." else "You have not played yet, so nothing is lost.",
        SheetRow("stay", if (host == null) "Keep loading" else "Keep joining", stays = true) { stay() }, SheetRow("stop", "Stop") { stop() })

    fun failed(game: String, why: String, back: () -> Unit, report: () -> Unit, copy: () -> Unit, exact: List<String> = emptyList()) = ask("$game could not start", why,
        SheetRow("back", "Back") { back() }, SheetRow("report", "Report the problem", "Puts what happened into one file you can share.") { report() }, SheetRow("copy", "Copy the details", "For whoever helps you.", stays = true) { copy() }, exact = exact)

    /** A visit has ended, but not by this player. [again]: trying once more can help. */
    fun out(host: String, why: String, back: () -> Unit, again: (() -> Unit)?) = ask("You are out of @$host's game", why,
        SheetRow("back", "Back") { back() }, again?.let { SheetRow("again", "Join again") { it() } })
}
