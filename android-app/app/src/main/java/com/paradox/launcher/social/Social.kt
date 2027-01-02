// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.social

import com.paradox.launcher.account.Mark
import com.paradox.launcher.account.PictureColor
import kotlinx.coroutines.flow.StateFlow
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A game as people see it. The server only ever gets a code; the phone knows the name. */
data class GameRef(val id: String, val title: String)

enum class Being { OFFLINE, ONLINE, PLAYING }

/** Another player. [face] is the colour they chose ([PictureColor]), or blank. */
data class Person(
    val name: String,
    val face: String,
    val being: Being = Being.OFFLINE,
    /** What they play, or played last. */
    val game: GameRef? = null,
    val minutes: Int = 0,
    /** Who is in their group, themselves included, and how many fit in. */
    val party: List<Person> = emptyList(),
    val places: Int = 0,
    /** Places that friends on other devices have. */
    val taken: Int = 0,
    /** The exact version of the game they play, as a code. */
    val build: String = "",
    val seen: String = "",
    val achievements: Int = 0,
    val newest: String = "",
    /** Games both have. */
    val shared: List<GameRef> = emptyList(),
    /** What they were called until not long ago. */
    val was: String = ""
) {
    val mark: Mark get() = Mark(name, PictureColor.of(face, name))
    val free: Int get() = (places - party.size - taken).coerceAtLeast(0)
    val doing: String get() = when (being) {
        Being.PLAYING -> listOfNotNull(game?.title, if (minutes > 0) "$minutes\u00a0min" else null).joinToString(", ")
        Being.ONLINE -> "Online"
        Being.OFFLINE -> if (seen.isBlank()) "Offline" else "Last seen $seen"
    }
}

data class Invite(val from: String, val game: GameRef, val atMs: Long)

/** A yes to an invite starts the game once, also when the network says it again after a break or when the player left the game meanwhile. */
class YesOnce {
    private val known = HashMap<Pair<String, String>, Long>()

    /** The first one that is new. The others are no news any more either: one game starts, not two. */
    fun new(all: List<Invite>): Invite? = all.filter { i -> known.put(i.from to i.game.id, i.atMs).let { it == null || kotlin.math.abs(it - i.atMs) > SAME_MS } }.firstOrNull()

    /** The network counts in whole seconds, and every connection counts anew. */
    private companion object { const val SAME_MS = 10_000L }
}

/** Why there is nobody to see. */
enum class NetTrouble(val title: String, val text: String) {
    CLOSED("Not open yet", "Friends and invites come with it. Playing together on one device already works."),
    NO_ACCOUNT("Pick your @name first", "Friends find you with it, and then you add them here. It takes only a name: no mail address, no phone number."),
    CONNECTING("Connecting", "One moment."),
    UPDATE_FIRST("Update first", "There is a newer version, and playing with others needs it. Your games work without it."),
    NO_CONNECTION("No connection", "Paradox keeps trying. Your games work without it."),
    NAME_TAKEN("Pick another @name first", "Someone else has yours, or one that looks almost the same. Your account and your saves stay."),
    NAME_REFUSED("Pick another @name first", "Yours is not allowed. Your account and your saves stay."),
    NAME_KEPT("Pick another @name first", "Yours is kept back, so that nobody can pose as us. Your account and your saves stay."),
    BANNED("This account is banned", "Your games work as before.")
}

/** Everything the Multiplayer page shows. */
data class Social(
    /** False: there is no network to talk to. Everything else is empty then. */
    val open: Boolean = false,
    val friends: List<Person> = emptyList(),
    /** They want to be friends. */
    val requests: List<Person> = emptyList(),
    val invites: List<Invite> = emptyList(),
    /** Who was invited by the player, lately. */
    val invited: Set<String> = emptySet(),
    /** They said yes to an invite of the player's and are on the way into that game. */
    val coming: List<Invite> = emptyList(),
    /** To whose invite the player said yes, as long as the two don't sit together. */
    val going: Set<String> = emptySet(),
    /** An invite can be taken before its game runs. An older network doesn't know that. */
    val takes: Boolean = false,
    val blocked: List<String> = emptyList(),
    /** Only while not [open]. */
    val trouble: NetTrouble = NetTrouble.CLOSED,
    /** With [NetTrouble.NAME_KEPT]: shows whoever keeps the names which key asked. With [NetTrouble.BANNED]: until when, and why. */
    val code: String = ""
) {
    /** What the trouble means for this player. */
    val why: String get() = when {
        trouble == NetTrouble.BANNED -> banned(code)
        else -> trouble.text
    }

    /** Why the cloud doesn't take this player's saves either. Null: nothing that waiting wouldn't solve. */
    fun noCloud(name: String): String? = if (open) null else when (trouble) {
        NetTrouble.NAME_TAKEN -> "The cloud needs another name: someone else has @$name."
        NetTrouble.NAME_REFUSED -> "The cloud needs another name: @$name is not allowed."
        NetTrouble.NAME_KEPT -> "The cloud needs another name: @$name is kept back."
        NetTrouble.BANNED -> "This account is banned, so the cloud is closed for it."
        NetTrouble.UPDATE_FIRST -> "The cloud needs the newest version of Paradox."
        else -> null
    }

    /** The red number on Multiplayer. */
    val waiting: Int get() = requests.size + invites.size
    val online: Int get() = friends.count { it.being != Being.OFFLINE }
    fun person(name: String): Person? = (friends + requests).firstOrNull { it.name.equals(name, ignoreCase = true) }
    fun inviteOf(name: String): Invite? = invites.firstOrNull { it.from.equals(name, ignoreCase = true) }
    fun goesTo(name: String): Boolean = going.any { it.equals(name, ignoreCase = true) }
    fun isComing(name: String): Invite? = coming.firstOrNull { it.from.equals(name, ignoreCase = true) }

    /** There is a place for another player in this friend's game. */
    fun hasPlace(name: String, game: String): Boolean = person(name)?.let { it.being == Being.PLAYING && it.game?.id == game && it.free > 0 } == true

    /** What somebody waits for who said yes while the friend's game isn't there yet. */
    fun waitsFor(name: String, game: String): String = person(name).let { p ->
        when {
            p == null || p.being == Being.OFFLINE -> "They are away for a moment"
            p.being == Being.PLAYING && p.game?.id != game -> "They are still in another game"
            else -> "Their game is starting"
        }
    }
}

/** Travels as a number and shows in the reader's language. Never change the order. */
enum class ReadyMessage(val text: String) { PLAY("Want to play?"), JOIN("Join me"), MINUTE("One minute"), GOOD_GAME("Good game"), THANKS("Thanks"), NOT_NOW("Not now") }

enum class ReportReason(val text: String) { PHOTO("Photo"), NAME("Name"), BEHAVIOUR("Behaviour") }

/**
 * The way to other players. The screens know only this, so the server can be put in
 * without touching them. Each call answers with one short sentence for the player.
 */
interface NetworkService {
    val state: StateFlow<Social>
    suspend fun add(name: String): String
    suspend fun accept(name: String): String
    suspend fun decline(name: String): String
    suspend fun invite(name: String, game: GameRef): String
    /** No to a friend's invite, also after a yes. They are told. */
    suspend fun notNow(name: String): String
    suspend fun message(name: String, what: ReadyMessage): String
    suspend fun report(name: String, why: ReportReason): String
    suspend fun block(name: String): String
    suspend fun unblock(name: String): String
    suspend fun unfriend(name: String): String
    /** Deletes the account on the network, with everything about it. */
    suspend fun forget(): Boolean
    /** Null: go on and start the game. Otherwise why not. */
    suspend fun join(name: String): String?
    /** Yes to a friend's invite, also when their game doesn't run yet: they hear it, and theirs starts by itself. Answers like [join]. */
    suspend fun come(name: String): String?
    /** The player's own invite goes away again. */
    suspend fun takeBack(name: String): String
    /** Somebody looks at their friends (1), or stops doing that (-1). Without a connection the next try then comes in seconds, not in minutes. */
    fun looks(by: Int) {}
}

/** "499700 2": the hour it ends, counted from 1970 (0: never), and the reason. A server from before that says neither. */
private fun banned(code: String): String {
    val said = code.split(' ').mapNotNull(String::toIntOrNull)
    val end = when (val hour = said.getOrNull(0)) {
        null -> null
        0 -> "For good"
        else -> "Until " + Instant.ofEpochSecond(hour * 3600L).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMMM, HH:mm", Locale.ENGLISH))
    }
    val why = when (said.getOrNull(1)) { 0 -> "because of the photo"; 1 -> "because of the name"; 2 -> "because of how others were treated"; 3 -> "because the network was misused"; else -> null }
    return listOfNotNull(end?.let { listOfNotNull(it, why).joinToString(", ") + "." }, NetTrouble.BANNED.text).joinToString(" ")
}
