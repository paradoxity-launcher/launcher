// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.social

/** A card on the page of friends. */
sealed interface FriendCard {
    /** It stays the same card when others come or go. */
    val key: String

    /**
     * Nobody can be seen now, and why. [does]: what the player can do about it. [adds]: they came to add somebody, and only something about
     * themselves is missing for it. Then the card stays the one they look for, and the way there goes on to it.
     */
    data class Trouble(val what: NetTrouble, val title: String, val text: String, val does: String?, val adds: Boolean = false) : FriendCard { override val key get() = "trouble" }

    /** [note] stands under the name, [says] and [more] beside the cards. [waits]: for an answer of the player. [joins]: there is a place in their game. */
    data class Someone(val who: Person, val note: String, val says: String, val more: String = "", val waits: Boolean = false, val joins: Boolean = false) : FriendCard { override val key get() = who.name }

    data object Add : FriendCard { override val key get() = "+" }
}

/** The player's friends: who waits for an answer comes first, then who can be joined, then everybody else. */
object FriendCards {
    /**
     * [with]: who shares this very game from another device. [fits]: nothing on this device is in the way of joining them.
     * [solve]: what can be done about a trouble from here, in the words of a button. [owner]: the name of whoever runs the server, on their own build.
     */
    fun of(s: Social, with: String = "", fits: (Person) -> Boolean = { true }, solve: (NetTrouble) -> String? = { null }, owner: String = ""): List<FriendCard> {
        if (!s.open) return listOf(solve(s.trouble).let { does ->
            val waits = owner.isNotEmpty() && s.trouble == NetTrouble.NAME_KEPT
            FriendCard.Trouble(s.trouble, if (waits) "@$owner waits for you" else s.trouble.title, if (waits) given(owner, s.code) else if (does == null && s.trouble in ADDS) "${s.why} $AFTER" else s.why, does, does != null && s.trouble in ADDS)
        })
        fun rank(p: Person) = when {
            s.inviteOf(p.name) != null -> 0
            s.requests.any { it.name == p.name } -> 1
            p.name.equals(with, ignoreCase = true) -> 2
            p.being == Being.PLAYING -> if (p.free > 0 && !p.game?.id.isNullOrEmpty() && fits(p)) 3 else 4
            p.being == Being.ONLINE -> 5
            else -> 6
        }
        fun plain(p: Person): FriendCard.Someone {
            val plays = "Playing ${p.doing}"
            return when (rank(p)) {
                0 -> FriendCard.Someone(p, "Invites you", "Invites you to ${s.inviteOf(p.name)?.game?.title}", if (p.being == Being.PLAYING) plays else "", waits = true)
                1 -> FriendCard.Someone(p, "Request", "Wants to be friends", waits = true)
                2 -> FriendCard.Someone(p, "You play together", "You play together")
                3 -> FriendCard.Someone(p, places(p.free), plays, places(p.free), joins = true)
                4 -> FriendCard.Someone(p, "Playing", plays)
                5 -> s.isComing(p.name)?.let { FriendCard.Someone(p, "Is coming", "On the way to ${it.game.title}") } ?: FriendCard.Someone(p, "Online", "Online")
                else -> FriendCard.Someone(p, "Offline", "Offline", if (p.seen.isBlank()) "" else "Last seen ${p.seen}")
            }
        }
        fun card(p: Person): FriendCard = plain(p).let { if (p.was.isEmpty()) it else it.copy(more = listOf(it.more, "Was @${p.was} before.").filter(String::isNotEmpty).joinToString("\n")) }
        val all = (s.requests + s.friends).distinctBy { it.name.lowercase() }.sortedBy(::rank)
        val near = all.takeWhile { rank(it) < 4 }
        return near.map(::card) + FriendCard.Add + all.drop(near.size).map(::card)
    }

    /** What is missing is the player's own name, so adding a friend is still what the card is for. */
    private val ADDS = setOf(NetTrouble.NO_ACCOUNT, NetTrouble.NAME_TAKEN, NetTrouble.NAME_REFUSED, NetTrouble.NAME_KEPT)

    /** Over a running game nothing of that can be done. */
    private const val AFTER = "You can do that in Paradox, under Friends, when you leave the game."

    /** Only for the owner: how a name that is kept back becomes theirs. */
    fun given(name: String, code: String) = "Give it to this device once, in your server's window on your PC: People, Give a name that is kept back. Name: $name. Code: $code. Then you are online by yourself."

    fun places(free: Int) = if (free == 1) "One place free" else "$free places free"

    /** What stands at the upper right of the page. */
    fun sum(s: Social): String = when {
        !s.open -> if (s.trouble in ADDS) "Not online yet" else s.trouble.title
        s.friends.isEmpty() -> "No friends yet"
        else -> "${s.online} of ${s.friends.size} online"
    }
}
