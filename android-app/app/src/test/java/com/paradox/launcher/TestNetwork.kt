// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.social.Being
import com.paradox.launcher.social.GameRef
import com.paradox.launcher.social.Invite
import com.paradox.launcher.social.NetworkService
import com.paradox.launcher.social.Person
import com.paradox.launcher.social.ReadyMessage
import com.paradox.launcher.social.ReportReason
import com.paradox.launcher.social.Social
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** A network with made-up people, for the tests only. It is never part of the app. */
class TestNetwork(games: List<GameRef>, private val now: () -> Long) : NetworkService {
    private val _state = MutableStateFlow(people(games))
    override val state: StateFlow<Social> = _state

    private fun people(games: List<GameRef>): Social {
        fun g(i: Int) = games.getOrNull(if (games.isEmpty()) 0 else i % games.size)
        fun both(vararg i: Int) = i.toList().mapNotNull { g(it) }.distinct()
        val zed = Person("zed", "CAP")
        val mika = Person("mika", "FOX", Being.PLAYING, g(0), 24, places = 3, achievements = 38, newest = "Good listener", shared = both(0, 1))
        val rook = Person("rook", "KNIGHT", Being.PLAYING, g(1), 51, places = 1, achievements = 61, newest = "Strong arms", shared = both(1, 2))
        return Social(
            open = true,
            friends = listOf(
                mika.copy(party = listOf(mika, zed)), rook.copy(party = listOf(rook)),
                Person("juno", "CAP", Being.ONLINE, g(2), achievements = 12, newest = "First spark", shared = both(2)),
                Person("sol", "HOUR", Being.OFFLINE, g(3), seen = "yesterday", achievements = 27, newest = "Untouched", shared = both(0)),
                Person("tarek", "BOT", Being.OFFLINE, g(1), seen = "3 days ago", achievements = 90, newest = "Night walker", shared = both(0, 1, 2))
            ),
            requests = listOf(Person("luna", "CAT", Being.ONLINE, g(0), achievements = 5, newest = "First spark")),
            invites = listOfNotNull(g(0)?.let { Invite("mika", it, now()) })
        )
    }

    private fun gone(name: String) = _state.update { s ->
        s.copy(friends = s.friends.filterNot { it.name == name }, requests = s.requests.filterNot { it.name == name }, invites = s.invites.filterNot { it.from == name })
    }

    override suspend fun add(name: String): String = if (_state.value.friends.any { it.name.equals(name, true) }) "@$name is already your friend." else "Request sent to @$name."
    override suspend fun accept(name: String): String {
        val p = _state.value.requests.firstOrNull { it.name == name } ?: return ""
        _state.update { s -> s.copy(requests = s.requests - p, friends = s.friends + p) }
        return "@$name is your friend now."
    }
    override suspend fun decline(name: String): String { gone(name); return "Declined. @$name is not told." }
    override suspend fun invite(name: String, game: GameRef): String { _state.update { it.copy(invited = it.invited + name) }; return "@$name got your invite to ${game.title}." }
    override suspend fun notNow(name: String): String { _state.update { s -> s.copy(invites = s.invites.filterNot { it.from == name }, going = s.going - name) }; return "" }
    override suspend fun message(name: String, what: ReadyMessage) = "Sent to @$name: ${what.text}"
    override suspend fun report(name: String, why: ReportReason): String { gone(name); return "Reported and blocked." }
    override suspend fun block(name: String): String { gone(name); return "@$name can't reach you any more." }
    override suspend fun unfriend(name: String): String { gone(name); return "@$name is no longer your friend." }
    override suspend fun unblock(name: String): String { _state.update { it.copy(blocked = it.blocked - name) }; return "@$name is no longer blocked." }
    override suspend fun forget() = true
    override suspend fun join(name: String): String? = "Nobody is really there."
    /** Yes was said to them. */
    val came = mutableListOf<String>()
    override suspend fun come(name: String): String? { came += name; _state.update { s -> s.copy(invites = s.invites.filterNot { it.from == name }, going = s.going + name) }; return null }
    override suspend fun takeBack(name: String): String { _state.update { it.copy(invited = it.invited - name, coming = it.coming.filterNot { c -> c.from == name }) }; return "Your invite to @$name is taken back." }
    fun change(to: (Social) -> Social) = _state.update(to)
}
