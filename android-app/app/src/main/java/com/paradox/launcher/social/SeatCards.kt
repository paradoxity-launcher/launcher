// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.social

import com.paradox.launcher.account.Mark
import com.paradox.launcher.account.PlayerProfile
import com.paradox.launcher.ingame.Control
import com.paradox.launcher.ingame.PlayersController

/** A seat of a game. [name] and [note] stand on its card, [title] and [says] beside it. */
data class SeatCard(
    val seat: Int, val name: String, val title: String, val says: String, val note: String = "",
    /** Somebody with a name sits there. Without one it is a guest, or nobody. */
    val mark: Mark? = null, val photo: String? = null, val free: Boolean = false, val verb: String = "Change"
)

/** Who sits where: whoever holds this device, guests with a controller, and friends on devices of their own. */
object SeatCards {
    fun of(p: PlayersController, me: PlayerProfile, most: Int): List<SeatCard> = (0 until most.coerceIn(1, 4)).map { i ->
        val away = p.away(i)
        val with = p.plays(i)
        when {
            i == p.mine -> SeatCard(i, me.shown, me.shown, with?.let { "Plays with ${words(it)}." }.orEmpty(), mark = me.mark, photo = me.photo)
            away != null -> SeatCard(i, "@$away", "@$away", "Plays on their own device.", mark = p.friend(i)?.mark ?: PlayerProfile(away).mark, verb = "Choose")
            p.taken(i) -> {
                val friend = p.friend(i)
                SeatCard(i, friend?.let { "@${it.name}" } ?: "Player ${i + 1}", "Player ${i + 1}",
                    if (with != null) "Plays with ${words(with)}." else "Nothing to play with. Connect the controller again, or choose another one.",
                    note = if (with == null) "No signal" else "", mark = friend?.mark)
            }
            else -> SeatCard(i, "Free", "Free seat", "Press Start on a second controller. That works while you play, too.", free = true, verb = "Choose")
        }
    }

    /** In a sentence: "Plays with the Xbox controller." */
    private fun words(c: Control) = if (c.touch) "the touch buttons" else if (c.label.startsWith("This ")) c.label.replaceFirstChar(Char::lowercase) else "the ${if (c.label.startsWith("Controller")) c.label.replaceFirstChar(Char::lowercase) else c.label}"
}
