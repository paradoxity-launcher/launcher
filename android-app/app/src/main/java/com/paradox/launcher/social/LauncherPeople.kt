// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.social

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.paradox.launcher.LauncherEvent
import com.paradox.launcher.ParadoxViewModel
import com.paradox.launcher.account.AccountFlow
import com.paradox.launcher.account.NameAnswer
import com.paradox.launcher.BuildConfig
import com.paradox.launcher.account.AccountHost
import com.paradox.launcher.account.Mark
import com.paradox.launcher.account.MeStore
import com.paradox.launcher.account.ParadoxId
import com.paradox.launcher.account.PictureColor
import com.paradox.launcher.audio.Sfx
import com.paradox.launcher.ingame.PlayersController
import com.paradox.launcher.input.LauncherSeats
import com.paradox.launcher.keyboard.TextRequest
import com.paradox.launcher.play.AchievementList
import com.paradox.launcher.settings.SectionId
import com.paradox.launcher.sheet.Sheet
import com.paradox.launcher.sheet.SheetRow
import com.paradox.launcher.update.Behind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The player, their account and their friends, as the launcher knows them. Their pages are in places/PeoplePages. */
class LauncherPeople(private val vm: ParadoxViewModel, private val context: Context, private val prefs: SharedPreferences, private val scope: CoroutineScope) : AccountHost, MultiplayerHost {
    private val me = MeStore(context, prefs)
    /** Goes only where the signed catalog says. Without an address in it, nothing is ever connected. */
    private val network = ParadoxNetwork(scope, { prefs.getString(WORK, null) }, { prefs.edit().putString(WORK, it).apply() }, ::names, { from, text ->
        scope.launch { hails.say(Hailed(from, title = "@$from", text = text)) }
    }, called = { name -> scope.launch { called(name) } })
    private val hidden = MutableStateFlow(prefs.getBoolean(HIDDEN, false))
    /** The same as [hidden], for what is drawn. */
    var hides by mutableStateOf(hidden.value); private set
    private val inFront = MutableStateFlow(false)
    private val social: Social get() = vm.uiState.value.social

    val hails = Hails()
    /** Who plays with what, already here: it comes along into the game. */
    val seats = LauncherSeats(context)
    val players = PlayersController(seats, { social.friends }, vm.sheets, vm.sounds).also { it.came = ::greet }
    val multiplayer = MultiplayerController({ network }, players, vm.sheets, vm.sounds, scope, this)

    fun start() {
        goOnline()
        expect()
        scope.launch {
            network.state.collect { s -> vm.showSocial(s); hails.update(s.invites) }
        }
    }

    private val yeses = YesOnce()

    /** A friend said yes to an invite: the game starts by itself, so that both load at the same time. Once for each yes, and only while the player looks at the launcher. */
    private fun expect() = scope.launch {
        combine(network.state.map { it.coming }.distinctUntilChanged(), inFront, ::Pair).collect { (all, front) ->
            if (!front) return@collect
            yeses.new(all)?.let { scope.launch { goAhead(it) } }
        }
    }

    private suspend fun goAhead(i: Invite) {
        behind(i.game.id)?.let { return say("Update ${it.title} first, so that @${i.from} can join you.") }
        hails.say(Hailed(i.from, title = "@${i.from} is coming", text = "${i.game.title} starts", now = true))
        delay(READ_MS)
        // The game before may still be putting its saves away. One that is only paused stays: nothing that runs is ever closed for this.
        withTimeoutOrNull(CLOSING_MS) { while (vm.runnerAlive()) delay(250) } ?: return say("Close the game that is open. Then start ${i.game.title}: @${i.from} waits there.")
        if (inFront.value && network.state.value.isComing(i.from) != null) start(i.game, "")
    }

    /** Online only while the launcher is what the player looks at. A game that runs goes online by itself. */
    fun screen(visible: Boolean) { inFront.value = visible }

    private fun names(): NetNames = vm.uiState.value.allGames.let { all ->
        NetNames(all.map { GameRef(it.id, it.title) }, all.associate { g -> g.id to g.achievements.map { it.id to it.title } })
    }

    /** What decides whether the launcher is online: where the network is, whether a newer launcher is out, and who the player is. */
    private data class Net(val to: NetAddress?, val behind: Boolean, val face: String, val name: String)

    private fun goOnline() {
        val ui = vm.uiState.map { Net(it.updates.catalog?.network.takeIf { _ -> it.loaded }, it.updates.behind() != null, it.profile.face, it.profile.name) }.distinctUntilChanged()
        scope.launch {
            combine(ui, hidden, inFront, ::Triple).collectLatest { (net, hide, front) ->
                // A short look at something else doesn't cost a new connection.
                if (!front) delay(LEAVE_MS)
                else if (net.to != null && me.id != null) vm.lookForOthers()
                network.be(net.to.takeIf { front }, me.id?.let { NetPlayer(it, net.face, hide) }, net.behind)
            }
        }
        scope.launch {
            vm.uiState.map { s -> s.allGames.flatMap { g -> g.achievements.filter { it.unlocked }.map { g.id to it } } }.distinctUntilChanged().collectLatest { all ->
                network.achievements(all.size, all.maxByOrNull { it.second.unlockedAtMs }?.let { (g, a) -> NetNames.doneCode(g, a.id) }.orEmpty())
            }
        }
    }

    fun load() = me.load()
    private fun changed() = vm.showMe(me.load())

    // ---- Playing together ----------------------------------------------------------------------

    override val name: String get() = me.id?.name.orEmpty()
    /** The game somebody is invited to. */
    override val here: GameRef? get() = vm.shell.meant?.let { GameRef(it.id, it.title) }
    override val running: GameRef? get() = null
    override fun progress(game: String): String = vm.uiState.value.allGames.firstOrNull { it.id == game }?.let { AchievementList(it.achievements) }?.takeIf { it.total > 0 }?.let { "${it.done} of ${it.total}" }.orEmpty()
    override fun type(request: TextRequest, result: (String?) -> Unit) = vm.ask(request, result)
    override fun say(text: String) = vm.showBanner(text)
    override fun start(game: GameRef, with: String) { vm.shell.go(game.id); vm.startById(game.id, with) }
    override fun behind(game: String): Behind? = vm.uiState.value.updates.behind(game)
    /** The window about updates, or the settings when Android can't install that one: they say why. */
    override fun updater(what: Behind): () -> Unit = { if (vm.news(vm.uiState.value).isEmpty()) vm.shell.launcher(SectionId.UPDATES) else vm.shell.news(what.game) }
    override fun missing(p: Person, game: GameRef?): String? {
        val g = vm.uiState.value.allGames.firstOrNull { it.id == game?.id && !it.remote }
        return when {
            g == null -> "You don't have this game."
            g.needsDisc || g.needsCopy -> "Add your own copy of the game first."
            p.game?.id == g.id && p.build.isNotEmpty() && p.build != NetNames.buildCode(g.build) -> "Not the same version. Update the game on both devices."
            else -> null
        }
    }

    /** What can be done about it from here, in the words of a button. */
    fun solves(what: NetTrouble): String? = when (what) {
        NetTrouble.NO_ACCOUNT -> "Make an account"
        NetTrouble.UPDATE_FIRST -> "Update Paradox"
        in NAMES -> "Take another name"
        else -> null
    }

    fun solve(what: NetTrouble) = when (what) {
        NetTrouble.NO_ACCOUNT -> vm.shell.account()
        // The owner doesn't need another one: it only has to be given.
        NetTrouble.NAME_KEPT -> if (!BuildConfig.OWN) vm.shell.account(rename = true) else vm.sheets.open {
            if (social.trouble != NetTrouble.NAME_KEPT || social.open) null else Sheet("@$name waits for you", FriendCards.given(name, social.code), listOf(
                SheetRow("ok", "All right", "This page looks again by itself.") {},
                SheetRow("name", "Take another name", "Your account and your saves stay.") { vm.shell.account(rename = true) }
            ))
        }
        NetTrouble.UPDATE_FIRST -> updater(Behind(null, ""))()
        in NAMES -> vm.shell.account(rename = true)
        else -> Unit
    }

    /** Start on the page with the seats. True when that was all it did. */
    fun startPressed(pad: Int): Boolean {
        val answer = seats.start(pad, players.plays(0)?.id)
        when (answer) {
            LauncherSeats.Start.JOINED -> { players.look(); greet(seats.playerOf(pad)) }
            LauncherSeats.Start.SITS -> Unit
            LauncherSeats.Start.FIRST -> vm.showBanner("This controller is player 1. Press Start on another one.")
            LauncherSeats.Start.FULL -> { vm.sounds.play(Sfx.NO); vm.showBanner(when (seats.most) { 1 -> "Only one can play this on one device."; 2 -> "Both seats are taken."; else -> "All ${seats.most} seats are taken." }) }
        }
        return true
    }

    /** Somebody sits down at this device. */
    private fun greet(seat: Int): Unit = hails.say(Hailed(seat = seat, title = "Player ${seat + 1} is in", text = players.plays(seat)?.label.orEmpty(), now = true))

    /** The names given to guests, by the seats they get in the game. */
    fun seatNames(): Map<Int, String> = seats.order().mapNotNull { (from, to) -> players.state.value.names[from]?.let { to to it } }.toMap()

    // ---- The player's picture and ID file ------------------------------------------------------

    fun hide(on: Boolean) { hidden.value = on; hides = on; prefs.edit().putBoolean(HIDDEN, on).apply() }

    fun pictures(): Sheet {
        val at = vm.uiState.value.profile
        return Sheet("Your picture", "A photo stays on this device. Friends see your colour and your first letter.", buildList {
            add(SheetRow("photo", "Use a photo", "Cut to a circle, and saved without its place and time.", inUse = at.photo != null) { vm.emit(LauncherEvent.PickPhoto) })
            PictureColor.entries.forEach { c -> add(SheetRow(c.name, c.label, face = Mark(at.name, c), inUse = at.photo == null && at.mark.color == c) { me.color(c); changed() }) }
        })
    }

    fun photoPicked(uri: Uri) {
        scope.launch(Dispatchers.IO) { if (me.photo(context, uri)) changed() else vm.showBanner("That picture can't be read. Try another one.") }
    }

    fun idFile(): Sheet? {
        val id = me.id ?: return null
        // Whoever keeps names back can give one to this key.
        val code = if (social.trouble == NetTrouble.NAME_KEPT && !social.open && social.code.isNotEmpty()) " Its code: ${social.code}." else ""
        return Sheet("My ID file", "Whoever has ${id.fileName} is you. Never send it to anyone.$code", listOfNotNull(
            SheetRow("name", "Choose another name", "Your account, friends and saves stay.") { vm.shell.account(rename = true) }.takeIf { social.trouble in NAMES && !social.open },
            SheetRow("save", "Save another copy", "On a second device, or a stick.") { saveFile(id) { ok -> vm.showBanner(if (ok) "Saved." else "The file was not saved.") } },
            SheetRow("out", "Sign out on this device", "Without your saved file you can't come back.", danger = true, sure = "Press again to sign out") { me.signOut(); changed() },
            SheetRow("forget", "Delete my account", "Your name, your friends and your saves in the cloud.", danger = true, sure = "Press again to delete it for good") {
                scope.launch { if (network.forget()) { me.signOut(); changed(); vm.showBanner("Your account is deleted.") } else vm.showBanner(ParadoxNetwork.sentence("", "")) }
            }.takeIf { social.open }
        ))
    }

    fun blocked(): Sheet? = social.blocked.takeIf { it.isNotEmpty() }?.let { all ->
        Sheet("Blocked players", "Choose one to unblock.", all.map { n ->
            SheetRow(n, "@$n", "They can't see you, invite you or write to you.", sure = "Press again to unblock") { scope.launch { vm.showBanner(network.unblock(n)) } }
        })
    }

    /** The way to the player's saves. Null: there is no connection right now. */
    suspend fun shelf() = network.shelf()
    fun looks(by: Int) = network.looks(by)

    // ---- Account -------------------------------------------------------------------------------

    /** The account of this device, to give it another name. */
    val id: ParadoxId? get() = me.id

    /** Somebody comes back with their file. */
    fun come() = openFile { text ->
        if (text == null) return@openFile
        val mine = ParadoxId.of(text)
        vm.showBanner(if (mine == null) AccountFlow.NO_FILE else if (ready(mine)) back(mine) else AccountFlow.FULL)
    }
    fun back(id: ParadoxId) = "Welcome back, @${id.name}."

    private var toSave: Pair<ParadoxId, (Boolean) -> Unit>? = null
    private var toOpen: ((String?) -> Unit)? = null

    override fun saveFile(id: ParadoxId, done: (Boolean) -> Unit) { toSave = id to done; vm.emit(LauncherEvent.SaveId(id.fileName)) }
    override fun openFile(done: (String?) -> Unit) { toOpen = done; vm.emit(LauncherEvent.OpenId) }

    /** Writes the ID file where the player wanted it, and reads it back: only then it counts as saved. */
    fun placePicked(uri: Uri?) {
        val (id, done) = toSave ?: return Unit.also { uri?.let(::removeEmpty) }
        toSave = null
        if (uri == null) return
        scope.launch(Dispatchers.IO) {
            val ok = runCatching {
                context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(id.toFile().toByteArray()) }
                ParadoxId.of(read(uri)!!)?.publicKey == id.publicKey
            }.getOrDefault(false)
            launch(Dispatchers.Main) { done(ok) }
        }
    }

    fun filePicked(uri: Uri?) {
        val done = toOpen ?: return
        toOpen = null
        if (uri == null) return done(null)
        scope.launch(Dispatchers.IO) {
            val text = read(uri).orEmpty()
            // Not the ID file but the whole move: the account in it comes first, then the saves.
            if (text.startsWith("PK")) vm.saves.arrive(uri) { id -> withContext(Dispatchers.Main) { done(id?.toFile().orEmpty()) } }
            else withContext(Dispatchers.Main) { done(text) }
        }
    }

    private fun read(uri: Uri): String? = runCatching {
        context.contentResolver.openInputStream(uri)!!.use { s -> val b = ByteArray(MOST); var n = 0; while (n < MOST) { val r = s.read(b, n, MOST - n); if (r < 0) break; n += r }; String(b, 0, n) }
    }.getOrNull()

    /** Android closed the launcher while the player chose a place: the account to save is gone, so its empty file goes too. */
    private fun removeEmpty(uri: Uri) { runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, uri) } }

    override fun ready(id: ParadoxId): Boolean = me.use(id).also { if (it) changed() }

    override fun free(name: String, done: (NameAnswer) -> Unit) {
        val to = vm.uiState.value.updates.catalog?.network ?: return done(NameAnswer.UNKNOWN)
        scope.launch { network.free(to, name).let { done(if (it == NameAnswer.KEPT && BuildConfig.OWN && !social.open) NameAnswer.WAITS else it) } }
    }

    override fun rename(to: ParadoxId, done: (NameAnswer) -> Unit) {
        // Under the name they have now the network never let them in: there is nothing yet that could move.
        if (!social.open) return done(if (social.trouble in NAMES) NameAnswer.FREE else NameAnswer.UNKNOWN)
        scope.launch {
            val a = network.rename(to.name)
            // From now on this is who they are, also when they leave before the new file is saved: the old one opens the account as well.
            done(if (a == NameAnswer.FREE && !ready(to)) NameAnswer.UNKNOWN else a)
        }
    }

    /** The account got another name on another device. The file here is from before that, and still the right one. */
    private fun called(name: String) {
        val id = me.id ?: return
        if (id.name != name && ready(id.renamed(name))) vm.showBanner("You are @$name now, as on your other device.")
    }

    /** What is wrong with the name they have, for the page on which they choose another one. */
    fun renamesBecause(): String = if (social.open) "" else when (social.trouble) {
        NetTrouble.NAME_TAKEN -> "Someone else is @$name, or looks almost the same. That's why friends can't add you yet."
        NetTrouble.NAME_REFUSED -> "@$name is not allowed. That's why friends can't add you yet."
        NetTrouble.NAME_KEPT -> "@$name is kept back. That's why friends can't add you yet."
        else -> ""
    }

    companion object {
        private const val MOST = 64 * 1024
        private const val LEAVE_MS = 20_000L
        /** Long enough to read who comes. */
        private const val READ_MS = 1_600L
        private const val CLOSING_MS = 10_000L
        /** Troubles that another name solves. */
        private val NAMES = listOf(NetTrouble.NAME_TAKEN, NetTrouble.NAME_REFUSED, NetTrouble.NAME_KEPT)
        const val WORK = "net_work"
        const val HIDDEN = "net_hidden"
    }
}
