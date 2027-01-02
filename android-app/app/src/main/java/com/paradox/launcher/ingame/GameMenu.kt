// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.ingame

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.paradox.launcher.account.PlayerProfile
import com.paradox.launcher.feel.Feel
import com.paradox.launcher.input.Layer
import com.paradox.launcher.input.Layers
import com.paradox.launcher.keyboard.TextRequest
import com.paradox.launcher.model.AchievementItem
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.GameProfile
import com.paradox.launcher.model.ProfileKeys
import com.paradox.launcher.model.TouchMode
import com.paradox.launcher.moments.Moment
import com.paradox.launcher.parts.Act
import com.paradox.launcher.places.Around
import com.paradox.launcher.places.FriendWork
import com.paradox.launcher.places.GameSettings
import com.paradox.launcher.places.GoalsPage
import com.paradox.launcher.places.Page
import com.paradox.launcher.places.SeatWork
import com.paradox.launcher.places.TogetherPage
import com.paradox.launcher.play.Expect
import com.paradox.launcher.settings.ActionRow
import com.paradox.launcher.settings.ChoiceRow
import com.paradox.launcher.settings.Restart
import com.paradox.launcher.settings.SectionId
import com.paradox.launcher.settings.SettingRow
import com.paradox.launcher.settings.SettingsSection
import com.paradox.launcher.settings.Tune
import com.paradox.launcher.settings.Tuned
import com.paradox.launcher.settings.pagesOf
import com.paradox.launcher.settings.resetGameRow
import com.paradox.launcher.settings.tuningSections
import com.paradox.launcher.sheet.SheetController
import com.paradox.launcher.sheet.SheetRow
import com.paradox.launcher.shell.Places
import com.paradox.launcher.shell.Said
import com.paradox.launcher.skin.Look
import com.paradox.launcher.social.FriendCards
import com.paradox.launcher.social.GameRef
import com.paradox.launcher.social.Hailed
import com.paradox.launcher.social.Hails
import com.paradox.launcher.social.Invite
import com.paradox.launcher.social.MultiplayerController
import com.paradox.launcher.social.MultiplayerHost
import com.paradox.launcher.social.NetNames
import com.paradox.launcher.social.NetTrouble
import com.paradox.launcher.social.NetworkService
import com.paradox.launcher.social.Person
import com.paradox.launcher.social.SeatCards
import com.paradox.launcher.update.Behind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the menu needs from the running game. */
interface GameMenuHost {
    fun opened()
    fun closed()
    /** Settings changed. Whatever can change while the game runs changes now. */
    fun use(before: GameProfile, now: GameProfile)
    /** One of the game's own settings the game can take while it runs. */
    fun useOwn(key: String, value: String)
    /** Tells the launcher, which keeps it. */
    fun keep(change: Tune)
    fun quit()
    /** Closes this game and starts that one. The same one: a restart. */
    fun next(gameId: String, /** To play in this friend's game. */ visit: String = "")
    /** Who plays along from another device, or blank, and whether it is their game. */
    val with: String get() = ""
    val visit: Boolean get() = false
    /** Ends the visit and nothing else. Null: the game has to close for that. */
    val goHome: (() -> Unit)? get() = null
    /** Games that have to be updated before they are played with others. */
    val behind: Set<String> get() = emptySet()
    /** The player moves the touch buttons. The menu is closed already. */
    fun moveTouch()
    /** The game has touch buttons, so they can be moved. */
    val movesTouch: Boolean get() = true
    fun type(request: TextRequest, result: (String?) -> Unit)
    /** An answer to the last press. */
    fun say(said: Said)
    /** How long this session is, and how fast the game runs as it is set now. */
    val minutes: Int get() = 0
    val speed: Expect? get() = null
}

/** A game nobody plays with anybody. */
private object Alone : Table {
    override val seats get() = 1
    override fun controls() = emptyList<Control>()
    override fun taken(player: Int) = player == 0
    override fun give(control: Control, player: Int) = Unit
    override fun leave(player: Int) = Unit
}

/**
 * The menu over a running game, without its picture. It opens on a few buttons ([QuickPlace]), and behind them are the launcher's own
 * pages. This only decides which one gets a button, what a change needs, and how to leave. Closed, it does nothing at all.
 */
class GameMenu(
    val game: GameEntry,
    val start: MenuStart,
    began: Tuned,
    /** The game's own settings it takes while it runs. */
    private val live: Set<String>,
    private val achievements: () -> List<AchievementItem>,
    val network: NetworkService,
    private val feel: Feel,
    private val layers: Layers,
    val sheets: SheetController,
    private val scope: CoroutineScope,
    private val host: GameMenuHost,
    /** Who plays with what. */
    table: Table = Alone,
    names: Map<Int, String> = emptyMap(),
    /** The player on this device, as they show themselves. */
    val me: () -> PlayerProfile = { PlayerProfile() },
    /** What the game wears. */
    look: () -> Look = { Look.HOUSE },
    /** The pictures of what was earned. */
    private val moments: () -> List<Moment> = { emptyList() }
) : Layer, MultiplayerHost {
    var open by mutableStateOf(false); private set
    /** The game's settings as they are now. */
    var at by mutableStateOf(began); private set
    /** Counts up when something outside changed (an achievement, a controller), so that the pages look again. */
    private var tick by mutableIntStateOf(0)
    private var social by mutableStateOf(network.state.value)
    /** An invite stands there, and X opens Friends. */
    var asked = false

    override val with: String get() = host.with
    val players = PlayersController(table, { network.state.value.friends }, sheets, feel, names)
    val multiplayer = MultiplayerController({ network }, players, sheets, feel, scope, this)
    private val several: Boolean get() = game.multiplayer != null || players.seats > 1

    /** News over the game and over the menu. What the menu shows by itself isn't said again. */
    val hails = Hails { i -> if (open) i.game.title else "Open the menu to answer" }

    // ---- Open and close ----------------------------------------------------------------------

    private val around = Around(feel, sheets, { places.go(it) }, ::up, look, over = true, game = game.id)
    private val quick = QuickPlace(
        around, game.title, { look().let { l -> l.file(l.skin.home.logo)?.path } ?: start.games.firstOrNull { it.id == game.id }?.logoImagePath },
        { tick; quickButtons(several, social.waiting, look().skin.word.many.takeIf { achievements().isNotEmpty() }, waiting().isNotEmpty()) }, { waiting().isNotEmpty() }, ::does
    )
    val places: Places = Places(quick)

    /** Invites the cursor has already stood on. It does so once: the number stays. */
    private val met = HashSet<Invite>()

    /** [friends]: the game itself has a button that leads to them. */
    fun open(friends: Boolean = false) {
        if (open) return
        val new = social.invites.filter(met::add).maxByOrNull { it.atMs }
        hails.clear()
        open = true
        tick++
        quick.begin(if (new != null) QuickDo.TOGETHER else QuickDo.RESUME)
        layers.open(this)
        feel.ok()
        if (friends) places.go(mates(toFriends = true))
        host.opened()
        // Whoever opens the menu after an invite wants to answer it. Back leads to the menu itself.
        if (new != null) multiplayer.person(new.from)
    }

    fun close() = close(sound = true)

    fun close(sound: Boolean) {
        if (!open) return
        sheets.closeAll()
        places.backTo(quick.name)
        quick.leave()
        open = false
        layers.close(this)
        if (sound) feel.back()
        host.closed()
    }

    fun toggle() = if (open) close() else open()

    private fun does(what: QuickDo) {
        when (what) {
            QuickDo.RESUME -> return close()
            QuickDo.LEAVE -> return askToLeave()
            else -> feel.ok()
        }
        places.go(when (what) {
            QuickDo.TOGETHER -> mates(social.invites.isNotEmpty())
            QuickDo.GOALS -> GoalsPage(around, { tick; achievements() }, { tick; moments() })
            else -> GameSettings(around) { pagesOf(sections(), host.speed.takeIf { waiting().isEmpty() }) }
        })
    }

    private fun mates(toFriends: Boolean) = TogetherPage(around, seating.takeIf { several }, folk, toFriends)

    /** The invite that stands there is asked right away. Without one: the page of friends. */
    fun friends() {
        hails.showing.value?.invite?.takeIf { multiplayer.knows(it.from) }?.let { i -> hails.done(); feel.ok(); return multiplayer.person(i.from) }
        val page = places.top as? TogetherPage
        if (page != null) return page.friends()
        feel.ok()
        places.go(mates(toFriends = true))
    }

    /** Whose yes was told here already. */
    private val expected = HashSet<Invite>()

    /** Somebody said yes to an invite. The running game goes on, whatever it is. */
    private fun expects(all: List<Invite>) {
        all.filter(expected::add).forEach { i ->
            hails.say(when {
                i.game.id != game.id -> Hailed(i.from, title = "@${i.from} said yes", text = "${i.game.title} starts when you leave this game")
                players.away(1) == null && players.plays(1) != null -> Hailed(i.from, title = "@${i.from} said yes", text = "The second seat has to be free for them")
                else -> Hailed(i.from, title = "@${i.from} is coming", text = "They join by themselves", now = true)
            })
        }
    }

    /** Something the pages show changed outside the menu. */
    fun look() { tick++; players.look() }

    // ---- Settings ----------------------------------------------------------------------------

    private val beganProfile = start.tuner.launchProfile(game, began)
    /** The game's own settings as it runs with them. A setting nobody changed has the game's default. */
    private var runs by mutableStateOf(own(began))
    private val beganPreset = start.tuner.activePreset(game, began)?.id to began.quick

    private fun own(t: Tuned): Map<String, String> = game.portSettings.associate { it.key to it.default } + start.tuner.launchTweaks(game, t)

    /** The rows whose new value the running game does not have yet. */
    fun waiting(at: Tuned = this.at): Set<String> {
        val p = start.tuner.launchProfile(game, at)
        val own = own(at)
        val rows = buildSet {
            if (p.driverId != beganProfile.driverId) add("set:${ProfileKeys.DRIVER}")
            if (p.resolutionScale != beganProfile.resolutionScale) add("set:${ProfileKeys.SCALE}")
            if (p.fpsCap != beganProfile.fpsCap) add("set:${ProfileKeys.FPS}")
            own.forEach { (k, v) -> if (v != runs[k] && k !in live) add("port:$k") }
        }
        val preset = start.tuner.activePreset(game, at)?.id to at.quick
        return if (rows.isNotEmpty() && preset != beganPreset) rows + "preset" else rows
    }

    /** The launcher's own list for this game, with what each change needs. */
    fun sections(at: Tuned = this.at): List<SettingsSection> {
        val waits = waiting(at)
        return tuningSections(game, at, start.tuner, start.context, start.defaultDriver, ::tune).map { s ->
            val rows = s.rows.map { r -> if (r is ChoiceRow && !takesNow(r.id)) r.after(if (r.id in waits) Restart.WAITING else Restart.NEEDED) else r }
            SettingsSection(s.id, when (s.id) {
                SectionId.ADVANCED -> rows + resetGameRow(at, ::tune)
                SectionId.CONTROLS -> withTouchRow(rows, at)
                else -> rows
            })
        }.filter { it.rows.isNotEmpty() }
    }

    /** Only here, not in the launcher: the buttons are moved over the game they belong to. */
    private fun withTouchRow(rows: List<SettingRow>, at: Tuned): List<SettingRow> {
        val i = rows.indexOfFirst { it.id == "set:${ProfileKeys.TOUCH}" }
        if (i < 0 || !host.movesTouch || start.tuner.launchProfile(game, at).touchMode == TouchMode.OFF) return rows
        return rows.take(i + 1) + ActionRow("touch:move", "Move the touch buttons", "Place, size, hide. Only for this game.", run = { close(sound = false); host.moveTouch() }) + rows.drop(i + 1)
    }

    private fun takesNow(row: String) = row in NOW || row.startsWith("port:") && row.removePrefix("port:") in live

    fun tune(change: Tune) {
        val before = at
        val after = start.tuner.apply(game, before, change)
        if (after == before) return
        at = after
        host.keep(change)
        host.use(start.tuner.launchProfile(game, before), start.tuner.launchProfile(game, after))
        val old = own(before)
        own(after).forEach { (k, v) -> if (k in live && v != old[k] && v != runs[k]) { runs = runs + (k to v); host.useOwn(k, v) } }
    }

    /** The player changed one of the game's settings in the game's own menu: it has the value, the launcher only has to hear of it. */
    fun reported(key: String, value: String) {
        val s = game.portSettings.firstOrNull { it.key == key } ?: return
        if (s.options.none { it.value == value } && (s.number == null || value.toDoubleOrNull()?.isFinite() != true)) return
        runs = runs + (key to value)
        if (own(at)[key] != value) tune(Tune.SetOwn(key, value))
    }

    // ---- Leaving -----------------------------------------------------------------------------

    private val before = achievements().filter { it.unlocked }.map { it.id }.toSet()

    fun askToLeave() = sheets.open {
        val home = host.goHome
        if (host.visit) Leaving.visit(host.with, home ?: host::quit, ::close, home?.let { SheetRow("quit", "Close ${game.title}", "Your visit ends, too.") { host.quit() } })
        else {
            val all = achievements()
            Leaving.end(host.minutes, all.filter { it.unlocked && it.id !in before }, all.firstOrNull { !it.unlocked && !it.hidden }, host.with, waiting().isNotEmpty(), host::quit, ::close, ::askToRestart)
        }
    }

    fun askToRestart() = sheets.open { Leaving.restart(game.title, sheets::back) { host.next(game.id) } }

    // ---- Playing together ----------------------------------------------------------------------

    private val ref = GameRef(game.id, game.title)
    override val here: GameRef? get() = ref.takeIf { game.multiplayer?.online == true && host.with.isEmpty() }
    override val running: GameRef get() = ref
    override val goesOver: Boolean get() = game.multiplayer?.live == true
    override val profiles: Boolean get() = false
    override fun type(request: TextRequest, result: (String?) -> Unit) = host.type(request, result)
    override fun start(game: GameRef, with: String) = host.next(game.id, with)
    override fun behind(game: String): Behind? = if (game in host.behind) Behind(game, start.games.firstOrNull { it.id == game }?.title ?: ref.title) else null
    override fun missing(p: Person, game: GameRef?): String? = super.missing(p, game) ?: when {
        p.name.equals(host.with, ignoreCase = true) -> "You play together already."
        p.game?.id == this.game.id && game?.id == this.game.id && p.build.isNotEmpty() && p.build != NetNames.buildCode(this.game.build) -> "Not the same version. Update the game on both devices."
        else -> null
    }
    override fun say(text: String) = host.say(Said(text))


    private val seating = object : SeatWork {
        override val id get() = game.id
        override val players get() = game.multiplayer?.label.orEmpty()
        /** Whoever plays along from another device has a seat of their own, also where this one has only one. */
        override val seats by derivedStateOf { this@GameMenu.players.let { p -> p.shown; tick; SeatCards.of(p, me(), maxOf(p.seats, if (host.with.isEmpty()) 1 else 2)) } }
        override val online get() = here != null
        override fun change(seat: Int) = this@GameMenu.players.tap(seat)
        override fun invite() = multiplayer.inviting()
    }

    private val folk = object : FriendWork {
        override val social get() = this@GameMenu.social
        override val cards by derivedStateOf { FriendCards.of(social, host.with, fits = { missing(it) == null }) }
        override fun person(name: String) = multiplayer.person(name)
        override fun add() = multiplayer.addFriend()
        /** An account or a new name is made in the launcher. */
        override fun solve(what: NetTrouble) = Unit
        override fun looks(by: Int) = multiplayer.looks(by)
    }

    /** The page with the seats is in front, so Start on another controller takes one. */
    val seated: Boolean get() = open && sheets.top == null && (places.top as? TogetherPage)?.seated == true

    // ---- Buttons -----------------------------------------------------------------------------

    override fun press(code: Int): Boolean { hear(code, false); return true }
    override fun again(code: Int): Boolean { hear(code, true); return true }

    private fun hear(code: Int, again: Boolean) {
        val act = Act.of(code) ?: return
        val top = places.top
        when {
            // The player looks at the game. Only letting go counts.
            (top as? Page)?.peek == true -> Unit
            act == Act.OPTIONS -> if (!again) close()
            act == Act.BACK -> if (!again) up()
            act == Act.OTHER && asked -> if (!again) friends()
            else -> top.press(act, again)
        }
    }

    /** A finger on the words at the lower right. */
    fun act(act: Act) { if (act == Act.BACK) up() else places.top.press(act, false) }

    /** Something on the page ends, or it goes one step up, or back into the game. */
    private fun up() { if (places.top.back()) return; if (places.back()) feel.back() else close() }

    /** A button came up. */
    fun release(code: Int) { Act.of(code)?.let { places.top.released(it) } }

    /** Another app is in front: nothing is held any more. */
    fun rest() { if (open) places.top.leave() }

    init {
        scope.launch {
            var known = false
            network.state.collect { s ->
                social = s
                // What waits there isn't known as long as the network is closed.
                if (s.open) { if (known) hails.update(s.invites) else { known = true; hails.knows(s.invites) }; expects(s.coming) }
            }
        }
    }

    companion object {
        /** The launcher's own settings that work at once. */
        private val NOW = listOf(ProfileKeys.HUD, ProfileKeys.FIT, ProfileKeys.DEADZONE, ProfileKeys.LAYOUT, ProfileKeys.POWER, ProfileKeys.TOUCH).map { "set:$it" }.toSet()
    }
}
