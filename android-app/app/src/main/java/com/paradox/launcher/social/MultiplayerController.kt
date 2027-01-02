// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.social

import com.paradox.launcher.account.NameRules
import com.paradox.launcher.audio.Sfx
import com.paradox.launcher.audio.UiSounds
import com.paradox.launcher.ingame.PlayersController
import com.paradox.launcher.keyboard.TextKind
import com.paradox.launcher.keyboard.TextRequest
import com.paradox.launcher.sheet.Sheet
import com.paradox.launcher.sheet.SheetController
import com.paradox.launcher.sheet.SheetRow
import com.paradox.launcher.update.Behind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the page needs from where it is shown: the launcher, or the menu over a game. */
interface MultiplayerHost {
    /** The game to invite to, if there is one that can be played together from two devices. */
    val here: GameRef?
    /** A game is running that would have to close. */
    val running: GameRef?
    /** That game goes over to the friend's without a new start. */
    val goesOver: Boolean get() = false
    /** Who shares this very game from another device, or empty. */
    val with: String get() = ""
    /** The player's own name, without the @. */
    val name: String get() = ""
    /** The network's news about a person can be looked at here. */
    val profiles: Boolean get() = true
    /** How far the player is in a game: "12 of 40". Empty when that isn't known here. */
    fun progress(game: String): String = ""
    /** What keeps the player from joining a person in [game], in a sentence, or null. */
    fun missing(p: Person, game: GameRef? = p.game): String? = if (game?.id.isNullOrEmpty()) "You don't have this game." else null
    /** Not the newest version of this game or of the launcher: nobody can be joined or invited before the update. Never over a running game, which goes on as it is. */
    fun behind(game: String): Behind? = null
    /** The way to that update, or null where there is none: over a running game. */
    fun updater(what: Behind): (() -> Unit)? = null
    fun type(request: TextRequest, result: (String?) -> Unit)
    fun say(text: String)
    fun start(game: GameRef, with: String)
}

/**
 * Everything about playing with others, without its pages: the lists about a person, who can be invited, how a friend is added.
 * Joining always asks once more, with "Stay here" selected. An invite is a question already: its yes counts at once, unless a running game would close for it.
 */
class MultiplayerController(
    private val network: () -> NetworkService, /** Null: a game for one. */ val players: PlayersController?, private val sheets: SheetController, private val sounds: UiSounds,
    private val scope: CoroutineScope, private val host: MultiplayerHost
) {
    private val social get() = network().state.value

    init { players?.invite = ::inviteRow }

    /** A page with friends is on the screen (1), or gone (-1). */
    fun looks(by: Int) = network().looks(by)

    /** They are in this very game already: there is nothing to join or to invite to. */
    fun sharesGame(p: Person) = p.name == host.with

    /** One line about a person: what they want, or what they do. */
    fun about(p: Person, s: Social = social): String = when {
        s.requests.any { it.name == p.name } -> "Wants to be friends"
        s.inviteOf(p.name) != null -> "Invites you to ${s.inviteOf(p.name)!!.game.title}"
        sharesGame(p) -> "You play together"
        s.isComing(p.name) != null -> "On the way to ${s.isComing(p.name)!!.game.title}"
        else -> p.doing
    }

    fun joinable(p: Person) = p.being == Being.PLAYING && p.free > 0 && !sharesGame(p)
    fun places(p: Person): String = when (p.free) { 0 -> "Full"; 1 -> "One place free"; else -> "${p.free} places free" }

    /** Somebody a list can be opened about. */
    fun knows(name: String) = social.person(name) != null

    // ---- One person --------------------------------------------------------------------------

    private fun send(what: suspend NetworkService.() -> String) { scope.launch { network().what().takeIf { it.isNotEmpty() }?.let(host::say) } }

    /** Everything one can do with a person, the likeliest first. */
    fun person(name: String) = sheets.open {
        val s = social
        val p = s.person(name) ?: return@open null
        val there = p.being != Being.OFFLINE
        Sheet("@${p.name}", about(p, s), buildList {
            if (s.requests.any { it.name == p.name }) {
                add(SheetRow("accept", "Accept", "You see each other from then on.") { sounds.play(Sfx.DONE); send { accept(p.name) } })
                add(SheetRow("decline", "Decline", "@${p.name} is not told.") { send { decline(p.name) } })
            } else {
                val i = s.inviteOf(p.name)
                val late = (when { i != null -> i.game.id; joinable(p) -> p.game?.id; else -> host.here?.id?.takeIf { there && !sharesGame(p) } })?.let(host::behind)
                if (i != null) {
                    add(yes(p, i, s, late))
                    add(SheetRow("notnow", "Not now", if (s.takes) "@${p.name} is told." else "The invite goes away.") { send { notNow(p.name) } })
                } else if (s.goesTo(p.name)) add(SheetRow("notnow", "Not now", "You said yes. @${p.name} is told that you don't come.") { send { notNow(p.name) } })
                else if (joinable(p)) (late?.first() ?: host.missing(p)).let { why -> add(SheetRow("join", "Join game", why ?: s.inviteOf(p.name)?.let { "@${p.name} invites you to ${it.game.title}." } ?: "${p.game?.title}, ${places(p).replaceFirstChar(Char::lowercase)}.", stays = true, enabled = why == null) { askToJoin(p) }) }
                else if (there && !sharesGame(p)) host.here?.let { g -> add(inviteRow(p, g, s)) }
                late?.let(host::updater)?.let { go -> add(SheetRow("update", "Update ${late.title}", "Playing with others needs the newest version.") { go() }) }
                if (there) add(SheetRow("message", "Message", "Ready-made ones.", stays = true) { message(p.name) })
                if (host.profiles) add(SheetRow("profile", "Profile", if (p.achievements > 0) "${p.achievements}\u00a0achievements." else "", stays = true) { profile(p.name) })
            }
            add(SheetRow("more", if (p in s.friends) "Report, block or remove" else "Report or block", stays = true) { more(p.name) })
        }, guardMs = GUARD_MS, face = p.mark)
    }

    /** Yes to an invite. Their game doesn't have to run yet: then it starts on both devices, and the two find each other. */
    private fun yes(p: Person, i: Invite, s: Social, late: Behind?): SheetRow {
        val ready = joinable(p) && p.game?.id == i.game.id
        val no = late?.first() ?: host.missing(p, i.game) ?: if (ready || s.takes) null else "@${p.name} is not in the game yet."
        return SheetRow("come", "Accept", no ?: when {
            ready -> "You play in @${p.name}'s game."
            p.being == Being.PLAYING -> "@${p.name} is still in another game. You wait for them."
            else -> "The game starts for both of you."
        }, enabled = no == null) { if (host.running == null) go(p, i.game, yes = true) else askToJoin(p, i) }
    }

    private fun go(p: Person, game: GameRef, yes: Boolean) {
        scope.launch { network().run { if (yes && state.value.takes) come(p.name) else join(p.name) }?.let(host::say) ?: host.start(game, p.name) }
    }

    private fun inviteRow(p: Person, g: GameRef, s: Social): SheetRow = (p.name in s.invited).let { done ->
        val late = host.behind(g.id)
        if (done && s.takes) SheetRow("back:${p.name}", "Take the invite back", if (s.isComing(p.name) == null) "@${p.name} has not answered yet." else "@${p.name} said yes and is on the way.") { send { takeBack(p.name) } } else
        SheetRow("invite:${p.name}", "Invite", if (done) "Waiting for an answer." else late?.first() ?: "To ${g.title}. They get a small message.", value = if (done) "Invited" else "", enabled = !done && late == null) { send { invite(p.name, g) } }
    }

    private fun Behind.first() = "Update $title first."

    /** For an empty seat: a friend on another device. Only where a game can do that. */
    private fun inviteRow(): SheetRow? = host.here?.takeIf { social.open }?.let { g ->
        val late = host.behind(g.id)
        SheetRow("friend", "Invite a friend", late?.first() ?: "They play on their own device.", stays = true, enabled = late == null) { inviting() }
    }

    /** Who can be asked to play along from their own device. */
    fun inviting() = sheets.open {
        val g = host.here ?: return@open null
        val s = social
        val late = host.behind(g.id)
        val there = s.friends.filter { it.being != Being.OFFLINE && !sharesGame(it) }
        Sheet("Invite a friend", "To ${g.title}. They play on their own device.", if (there.isEmpty()) listOf(
            SheetRow("none", "Nobody is online", if (s.friends.isEmpty()) "You have no friends here yet." else "None of your friends is online.", info = true),
            SheetRow("add", "Add a friend", "By @name.") { addFriend() }
        ) else there.map { p ->
            val done = p.name in s.invited
            SheetRow(p.name, "@${p.name}", if (done) "Waiting for an answer." else late?.first() ?: "They get a small message.", value = if (done) "Invited" else "", face = p.mark, enabled = !done && late == null) { send { invite(p.name, g) } }
        } + listOfNotNull(late?.let(host::updater)?.let { go -> SheetRow("update", "Update ${late.title}", "Playing with others needs the newest version.") { go() } }), guardMs = GUARD_MS)
    }

    /** The network knows three things about a friend: how many achievements in all, the newest one, and what they play or played last. What stands beside a game is the player's own. */
    fun profile(name: String) = sheets.open {
        val p = social.person(name) ?: return@open null
        fun mine(g: GameRef) = if (p.shared.none { it.id == g.id }) "" else "You both have it." + host.progress(g.id).let { if (it.isEmpty()) "" else " You have $it there." }
        Sheet("@${p.name}", if (p.being == Being.PLAYING) "Playing" else p.doing, buildList {
            add(SheetRow("done", "Achievements", "In all games together.", value = "${p.achievements}", info = true))
            if (p.newest.isNotBlank()) add(SheetRow("newest", "Newest", "The last thing they achieved.", value = p.newest, info = true))
            p.game?.let { g -> add(SheetRow("game", if (p.being == Being.PLAYING) "Playing" else "Played last", mine(g), value = g.title, info = true)) }
            p.shared.filter { it.id != p.game?.id }.forEach { g -> add(SheetRow("both:${g.id}", g.title, mine(g), value = host.progress(g.id), info = true)) }
        }, face = p.mark)
    }

    private fun askToJoin(p: Person, i: Invite? = null) {
        val game = i?.game ?: p.game ?: return
        val closes = host.running
        sheets.open {
            Sheet("Join @${p.name}?", when (closes?.id) {
                null -> "${game.title} starts, and you play in @${p.name}'s game as player 2."
                game.id -> if (host.goesOver) "Your own game is saved first. It waits for you until you come back." else "The game starts again to do that. Save in the game first."
                else -> "${closes.title} will close. Save in the game first."
            }, listOf(
                SheetRow("stay", "Stay here", "Nothing changes.") {},
                SheetRow("join", "Join game", if (joinable(p) && p.game?.id == game.id) "${game.title}, ${p.places - p.free} of ${p.places} players" else game.title) { go(p, game, yes = i != null) }
            ), start = 0, guardMs = GUARD_MS, question = true)
        }
    }

    fun message(name: String) = sheets.open {
        Sheet("To @$name", "Ready-made messages only, so nobody can type an insult.", ReadyMessage.entries.map { m -> SheetRow(m.name, m.text) { send { message(name, m) } } })
    }

    fun more(name: String) = sheets.open {
        val s = social
        val p = s.person(name) ?: return@open null
        Sheet("@$name", rows = buildList {
            add(SheetRow("report", "Report", "Photo, name or behaviour.", stays = true) { report(name) })
            add(SheetRow("block", "Block", "No invites, no messages, never in the same game.", danger = true, sure = "Press again to block") { send { block(name) } })
            if (p in s.friends) add(SheetRow("unfriend", "Remove friend", "@$name is not told.", danger = true, sure = "Press again to remove") { send { unfriend(name) } })
        })
    }

    private fun report(name: String) = sheets.open {
        Sheet("Report @$name", "It goes straight to ParadoxNet, and @$name is blocked for you.", ReportReason.entries.map { r -> SheetRow(r.name, r.text, sure = "Press again to report") { send { report(name, r) } } })
    }

    fun addFriend() = host.type(TextRequest("Friend's @name", max = NameRules.MAX, kind = TextKind.NAME, hint = "Exactly as they wrote it", done = "Send", check = ::wrong)) { name ->
        if (name != null) send { add(name) }
    }

    /** Who can't be asked to be a friend, and why. */
    private fun wrong(name: String): String? = NameRules.problem(name) ?: when {
        NameRules.same(name, host.name) -> "That is you."
        social.friends.any { NameRules.same(it.name, name) } -> "Your friend already."
        else -> null
    }

    companion object { const val GUARD_MS = 400L }
}
