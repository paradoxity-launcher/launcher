// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.social

/** A card on the page of friends. */
sealed interface FriendCard {
    /** It stays the same card when others come or go. */
    val key: String

    /** Nobody can be seen now, and why. [does]: what the player can do about it. */
    data class Trouble(val what: NetTrouble, val text: String, val does: String?) : FriendCard { override val key get() = "trouble" }

    /** [note] stands under the name, [says] and [more] beside the cards. [waits]: for an answer of the player. */
    data class Someone(val who: Person, val note: String, val says: String, val more: String = "", val waits: Boolean = false) : FriendCard { override val key get() = who.name }

    data object Add : FriendCard { override val key get() = "+" }
}

/** The player's friends: who waits for an answer comes first, then who can be joined, then everybody else. */
object FriendCards {
    /**
     * [with]: who shares this very game from another device. [fits]: nothing on this device is in the way of joining them.
     * [solve]: what can be done about a trouble from here, in the words of a button.
     */
    fun of(s: Social, with: String = "", fits: (Person) -> Boolean = { true }, solve: (NetTrouble) -> String? = { null }): List<FriendCard> {
        if (!s.open) return listOf(FriendCard.Trouble(s.trouble, s.why, solve(s.trouble)))
        fun rank(p: Person) = when {
            s.inviteOf(p.name) != null -> 0
            s.requests.any { it.name == p.name } -> 1
            p.name.equals(with, ignoreCase = true) -> 2
            p.being == Being.PLAYING -> if (p.free > 0 && !p.game?.id.isNullOrEmpty() && fits(p)) 3 else 4
            p.being == Being.ONLINE -> 5
            else -> 6
        }
        fun card(p: Person): FriendCard {
            val plays = "Playing ${p.doing}"
            return when (rank(p)) {
                0 -> FriendCard.Someone(p, "Invites you", "Invites you to ${s.inviteOf(p.name)?.game?.title}", if (p.being == Being.PLAYING) plays else "", waits = true)
                1 -> FriendCard.Someone(p, "Request", "Wants to be friends", waits = true)
                2 -> FriendCard.Someone(p, "You play together", "You play together")
                3 -> FriendCard.Someone(p, places(p.free), plays, places(p.free))
                4 -> FriendCard.Someone(p, "Playing", plays)
                5 -> FriendCard.Someone(p, "Online", "Online")
                else -> FriendCard.Someone(p, "Offline", "Offline", if (p.seen.isBlank()) "" else "Last seen ${p.seen}")
            }
        }
        val all = (s.requests + s.friends).distinctBy { it.name.lowercase() }.sortedBy(::rank)
        val near = all.takeWhile { rank(it) < 4 }
        return near.map(::card) + FriendCard.Add + all.drop(near.size).map(::card)
    }

    fun places(free: Int) = if (free == 1) "One place free" else "$free places free"

    /** What stands at the upper right of the page. */
    fun sum(s: Social): String = when {
        !s.open -> s.trouble.title
        s.friends.isEmpty() -> "No friends yet"
        else -> "${s.online} of ${s.friends.size} online"
    }
}
