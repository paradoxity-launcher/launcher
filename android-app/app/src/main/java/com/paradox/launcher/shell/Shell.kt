// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.shell

import android.app.Application
import android.content.SharedPreferences
import android.graphics.Typeface
import android.view.View
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.res.ResourcesCompat
import com.paradox.launcher.BuildConfig
import com.paradox.launcher.LauncherEvent
import com.paradox.launcher.ParadoxUiState
import com.paradox.launcher.ParadoxViewModel
import com.paradox.launcher.R
import com.paradox.launcher.account.AccountFlow
import com.paradox.launcher.feel.AndroidInstrument
import com.paradox.launcher.feel.Feel
import com.paradox.launcher.feel.PoolSpeaker
import com.paradox.launcher.feel.TitleMusic
import com.paradox.launcher.hardware.DeviceTier
import com.paradox.launcher.home.CornerInfo
import com.paradox.launcher.home.HomeArt
import com.paradox.launcher.home.HomeDo
import com.paradox.launcher.home.HomePage
import com.paradox.launcher.home.HomePages
import com.paradox.launcher.home.HomePlace
import com.paradox.launcher.home.HomeWork
import com.paradox.launcher.home.Looks
import com.paradox.launcher.library.Shelf
import com.paradox.launcher.library.sortSheet
import com.paradox.launcher.media.ArtBitmapCache
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.moments.Moments
import com.paradox.launcher.parts.Act
import com.paradox.launcher.parts.CoverScene
import com.paradox.launcher.places.AccountPage
import com.paradox.launcher.places.AddPage
import com.paradox.launcher.places.Around
import com.paradox.launcher.places.Banner
import com.paradox.launcher.places.CatalogPage
import com.paradox.launcher.places.FriendWork
import com.paradox.launcher.places.GameSettings
import com.paradox.launcher.places.GoalsPage
import com.paradox.launcher.places.LauncherSettings
import com.paradox.launcher.places.LibraryPage
import com.paradox.launcher.places.OpenSource
import com.paradox.launcher.places.PeoplePage
import com.paradox.launcher.places.SeatWork
import com.paradox.launcher.places.ShelfWork
import com.paradox.launcher.places.TogetherPage
import com.paradox.launcher.places.UpdateWindow
import com.paradox.launcher.places.UpdateWork
import com.paradox.launcher.settings.SectionId
import com.paradox.launcher.settings.addRows
import com.paradox.launcher.settings.gamePages
import com.paradox.launcher.settings.launcherPages
import com.paradox.launcher.skin.Look
import com.paradox.launcher.skin.SkinFolder
import com.paradox.launcher.skin.SkinStore
import com.paradox.launcher.skin.Wearer
import com.paradox.launcher.social.FriendCards
import com.paradox.launcher.social.Hailed
import com.paradox.launcher.social.NetTrouble
import com.paradox.launcher.social.SeatCards
import com.paradox.launcher.social.YouWork
import com.paradox.launcher.social.youNumbers
import com.paradox.launcher.social.youRows
import com.paradox.launcher.update.News
import com.paradox.launcher.update.UpdateNews
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The launcher as one thing: what is open, who gets the buttons, how it sounds. */
class Shell(private val vm: ParadoxViewModel, app: Application, private val prefs: SharedPreferences, private val scope: CoroutineScope) {
    private val speaker = PoolSpeaker(app)
    val feel = Feel(speaker)
    private val music = TitleMusic(scope, AndroidInstrument(app))

    /** Pages are made from this, and draw again when something in it changes. */
    private var known: ParadoxUiState by mutableStateOf(vm.uiState.value)

    private val store: SkinStore = SkinStore(File(app.filesDir, "skins"), { SkinFolder(File(app.cacheDir, "letters"), runCatching { ResourcesCompat.getFont(app, R.font.archivo_regular) }.getOrNull() ?: Typeface.DEFAULT) },
        scope, ArtBitmapCache.worker, BuildConfig.DEBUG || BuildConfig.TRIAL, object : SkinStore.Hear {
            override fun came(look: Look) { scope.launch(Dispatchers.IO) { speaker.learn(look) } }
            override fun left(look: String) { scope.launch(Dispatchers.IO) { speaker.forget(look) } }
            override fun changed() = home.dress()
        })

    /** What a game wears. Without the switch for it that is the plain look, everywhere. */
    private fun worn(id: String, build: String): Look = if (known.settings.dress) store.of(Wearer(id, build)) else Look.HOUSE
    private val wears = object : Looks {
        private fun wearer(p: HomePage) = Wearer(p.id, p.build)
        override fun of(page: HomePage): Look = worn(page.id, page.build)
        override fun ready(page: HomePage): Boolean = !known.settings.dress || store.ready(wearer(page))
        override fun want(all: List<HomePage>, near: List<HomePage>) { if (known.settings.dress) store.want(all.filter { it.dressed }.map(::wearer), near.map(::wearer)) }
    }

    val home: HomePlace = HomePlace(Work(), feel, HomeArt(app, scope), wears, prefs.getBoolean(TURNED, false))
    val places = Places(home) { tune() }
    /** The start picture, while the app begins. */
    var start: Start? by mutableStateOf(Start(home, { home.near.map(home::lookOf) + store.whole }, ::started)); private set

    /** The game somebody asked for before it was in the row. */
    private var wanted: String? = null
    private var dressed = known.settings.dress
    /** No picture is in memory: a game has it. */
    private var resting = false

    /** Pictures or looks are still on their way. */
    val busy: Boolean get() = start != null || store.busy || home.art.busy
    /** Android's own Back leaves the app here. */
    val atHome: Boolean get() = places.deep == 1

    init { scope.launch { vm.uiState.collect(::show) } }

    // ---- What the launcher knows

    private fun show(st: ParadoxUiState) {
        known = st
        if (!st.loaded) return
        val sound = st.settings.uiSoundsEnabled
        if (sound != speaker.on) scope.launch(Dispatchers.IO) { if (sound != speaker.on) { speaker.turn(sound); if (sound) store.whole.forEach(speaker::learn) } }
        speaker.ticks = st.settings.ticks
        val weak = st.tier == DeviceTier.LOW
        home.art.weak = weak
        store.most = if (weak) 3 else 4
        home.show(HomePages.of(st, vm.onePerGame(st.allGames)) { worn(it.id, it.wears).skin.word })
        home.corner = CornerInfo(st.profile, st.social.waiting, updates(st), st.capabilities.batteryPercent, st.capabilities.isCharging)
        if (st.settings.dress != dressed || st.settings.oledPureBlack != home.art.black) { dressed = st.settings.dress; home.art.black = st.settings.oledPureBlack; home.dress(); home.fetch() }
        if (st.asleep != resting) { resting = st.asleep; if (resting) home.art.trim(null) else home.fetch() }
        wanted?.let { if (home.bring(it)) { wanted = null; places.backTo(home.name) } }
        tune()
    }

    /** What the arrow in the corner says: how far something is, or how much is new. */
    private fun updates(st: ParadoxUiState): String {
        val u = st.updates
        return when {
            u.running != null && u.progress != null -> HomePages.percent(u.progress.fraction)
            u.running != null -> "\u2026"
            u.totalUpdateCount > 0 -> "${u.totalUpdateCount}"
            else -> ""
        }
    }

    /** The game that starts right now. Its loading picture covers everything until its own window stands there. */
    var going: GameEntry? by mutableStateOf(null); private set
    /** What it wears. */
    val goesIn: Look get() = going?.let { worn(it.id, it.wears) } ?: Look.HOUSE
    private var patience: Job? = null

    /** The player pressed Play, and nothing is in the way any more. */
    fun goes(game: GameEntry) = goes(game, LONGEST)
    private fun goes(game: GameEntry, ms: Long) {
        going = game
        tune()
        patience?.cancel()
        // Android should have opened the other window by then. Nobody has to look at a picture that leads nowhere.
        patience = scope.launch { delay(ms); stays() }
    }

    /** Its window opens now. */
    fun leaves() { going?.let { goes(it, OPENS) } }
    /** It doesn't start after all. */
    fun stays() { patience?.cancel(); going = null; tune() }

    /** The launcher came to the front, or a game or another app did. */
    fun front() { if (vm.inFront && going != null) stays(); if (!vm.inFront) { home.letGo(); if (start != null) started() }; tune() }

    private fun started() { start = null; home.rehearse(null); tune() }

    /** The title music of the game somebody stays on. Quieter on a page of that game and under a window, silent on every other page. */
    private fun tune() {
        val st = vm.uiState.value
        val p = home.page
        val may = st.loaded && vm.inFront && start == null && going == null && st.settings.uiSoundsEnabled && st.settings.titleMusic && !home.moving && p != null && p.dressed
        val under = places.seen.first()
        val here = under === home || p != null && under.game == p.id
        music.want(if (may && here) home.look.run { file(skin.home.music) } else null, if (places.top === home) TitleMusic.HOME else TitleMusic.PAGE)
    }

    /** Android is short on memory: only what is in sight stays. The rest is made again when somebody goes there. */
    fun memoryShort() { home.art.trim(home.page?.id); store.trim() }
    /** Somebody plays, or looks at another app. The memory is theirs now. Only the page in front stays, so that it is there at once when they come back. */
    fun away() { home.art.trim(home.page?.id); store.trim(front = true) }

    /** Where a tick is felt. */
    fun hand(view: View?) { speaker.hand = view }

    // ---- Buttons

    /** A button, after Confirm and Back changed places. [again]: it is still held. */
    fun input(code: Int, again: Boolean) {
        if (going != null) return
        start?.let { if (!again) it.hurry(); return }
        wanted = null
        if (again && vm.layers.any) return
        val act = Act.of(code) ?: return
        if (act == Act.BACK) { if (!again) up() } else if (act == Act.OTHER && asked) { if (!again) friends() } else places.top.press(act, again)
    }

    fun released(code: Int) { Act.of(code)?.let { places.top.released(it) } }

    /** How fast a held button goes on. Left and right on Home are slower: every step is a whole game. */
    fun pace(code: Int): (Long) -> Long {
        val games = places.top === home && Act.of(code).let { it == Act.LEFT || it == Act.RIGHT }
        return if (games) { _ -> 150 } else { last -> if (last > 105) 105 else 70 }
    }

    /** Somebody pressed one of the words at the lower right. */
    fun act(act: Act) { if (going != null) return; if (act == Act.BACK) up() else places.top.press(act, false) }

    /** The keyboard's own keys that mean something here. */
    fun wants(keyCode: Int): Boolean = Act.of(keyCode) != null

    // ---- The pages

    private fun game(id: String): GameEntry? = known.allGames.firstOrNull { it.id == id }
    private val moments = Moments(File(app.filesDir, "moments"))

    /** What the launcher's own pages get. They wear the look of the game in front, like everything else. */
    private val ours = Around(feel, vm.sheets, { places.go(it) }, ::up, { home.look }, { home.art.news; home.page?.let { home.art.scene(it.id)?.soft } })
    /** What a page of this game gets. It wears the look of the game, as long as that can be played. */
    private fun around(id: String) = Around(feel, vm.sheets, { places.go(it) }, ::up, { home.pages.firstOrNull { it.id == id }?.let(home::lookOf) ?: Look.HOUSE }, { home.art.news; home.art.scene(id)?.soft }, game = id)
    /** One step up. Something on the page can end before the page does. */
    private fun up() { if (!places.top.back() && places.back()) feel.back() }

    // Whatever was pressed has made its sound already: nothing below makes one.

    /** To this game's own page, as soon as there is one. */
    fun go(id: String) { if (home.bring(id)) places.backTo(home.name) else wanted = id }

    /** The page opens over that game's own page, so that Back leads there. */
    private fun open(id: String, page: (Around) -> Place) { home.bring(id); places.go(page(around(id))) }

    fun goals(id: String) = open(id) { a -> GoalsPage(a, { game(id)?.achievements.orEmpty() }, { moments.of(id, game(id)?.achievements.orEmpty()) }) }
    fun settings(id: String, at: SectionId? = null) { vm.refreshSaveInfo(id); game(id)?.let(vm.credits::want)
        open(id) { a -> GameSettings(a, at, { vm.credits.of(id) }, { vm.emit(LauncherEvent.OpenUrl(it)) }) { game(id)?.let { gamePages(it, known, vm) }.orEmpty() } }
    }
    /** The launcher's own settings. */
    /** Whose work is inside the launcher. */
    fun sources() = places.go(OpenSource(ours, { vm.sources }, vm::licence, vm::openLink))
    fun launcher(at: SectionId? = null) = places.go(LauncherSettings(ours, at) { launcherPages(known, vm) })

    // ---- The player, their friends, and who plays along

    private val people get() = vm.people
    private val me by derivedStateOf { known.profile }
    private val folk = object : FriendWork {
        override val social by derivedStateOf { known.social }
        override val cards by derivedStateOf { FriendCards.of(social, fits = { people.missing(it) == null }, solve = people::solves, owner = if (BuildConfig.OWN) people.name else "") }
        override fun person(name: String) = people.multiplayer.person(name)
        override fun add() = people.multiplayer.addFriend()
        override fun solve(what: NetTrouble) = people.solve(what)
        override fun looks(by: Int) = people.looks(by)
    }
    private val you = object : YouWork {
        override fun make() = account()
        override fun come() = people.come()
        override fun picture() = vm.sheets.open(people::pictures)
        override fun file() = vm.sheets.open(people::idFile)
        override fun hide(on: Boolean) = people.hide(on)
        override fun blocked() = vm.sheets.open(people::blocked)
        override fun goals(id: String) = this@Shell.goals(id)
    }

    /** The launcher's page about people. [about]: the player themselves is in front, not their friends. */
    fun people(about: Boolean = false) = places.go(PeoplePage(ours, folk, { me }, { youNumbers(known, row) }, about) { youRows(known, row, people.hides, { worn(it.id, it.wears).skin.word.many }, you) })

    /** An invite is on the screen: its button opens the question, whatever is open. */
    var asked = false

    /** Somebody wants to answer an invite, or to see who wrote. That says no yes to anybody. */
    fun friends() {
        val i = people.hails.showing.value?.invite
        people.hails.done()
        feel.ok()
        if (i != null && people.multiplayer.knows(i.from)) return people.multiplayer.person(i.from)
        when (val page = places.top) { is PeoplePage -> page.friends(); is TogetherPage -> page.friends(); else -> people() }
    }

    /** What news from a person wears: the game it is about, or whatever is in front. */
    fun lookOf(h: Hailed): Look = h.invite?.let { i -> home.pages.firstOrNull { it.id == i.game.id } }?.let(home::lookOf) ?: places.top.look

    private inner class Seating(override val id: String) : SeatWork {
        private val info get() = game(id)?.multiplayer
        /** Games that are only played from device to device have one seat here. */
        val most: Int get() = info?.let { if (it.local) it.maxPlayers.coerceIn(1, 4) else 1 } ?: 1
        override val players get() = info?.label.orEmpty()
        override val seats by derivedStateOf { people.players.let { it.shown; SeatCards.of(it, me, most) } }
        override val online get() = info?.online == true
        override fun change(seat: Int) = people.players.tap(seat)
        override fun invite() = people.multiplayer.inviting()
    }

    /** Who plays this game: the seats of this device, and friends on theirs. Whoever is invited to it sees by whom first. */
    fun together(id: String) {
        val seats = Seating(id)
        people.seats.most = seats.most
        people.players.look()
        open(id) { a -> TogetherPage(a, seats, folk, toFriends = known.social.invites.any { it.game.id == id }) }
    }

    /** The seats are in front: Start on another controller takes one. */
    val seats: Boolean get() = !vm.layers.any && (places.top as? TogetherPage)?.seated == true

    /** The game an invite is for: the one whose page is open, else the one in front, else the first one that friends can join. */
    val meant: GameEntry? get() {
        fun open(g: GameEntry?) = g?.takeIf { !it.remote && it.multiplayer?.online == true }
        return open(places.seen.firstNotNullOfOrNull { it.game }?.let(::game)) ?: open(home.page?.id?.let(::game)) ?: row.firstOrNull { open(it) != null }
    }

    /** A new account, or another name for the one there is. */
    fun account(rename: Boolean = false) {
        val flow = AccountFlow(people, if (rename) people.id else null)
        val page = AccountPage(ours, flow, if (rename) people.renamesBecause() else "") { people.multiplayer.addFriend() }
        flow.found = { id -> if (places.top === page) places.back(); vm.showBanner(people.back(id)) }
        places.go(page)
    }

    // ---- All games, and what can be added

    /** The games of the row. */
    private val row by derivedStateOf { HomePages.inRow(vm.onePerGame(known.allGames), known.updates) }
    /** Every game of the games list, what is missing here first. */
    private val offers by derivedStateOf { Shelf.catalog(known, vm.onePerGame(known.allGames), row, ::sceneOf) }
    /** How many games there are to add. */
    val missing: Int get() = Shelf.missing(offers)

    private val shelf = object : ShelfWork {
        override val tiles by derivedStateOf { Shelf.library(known, row, ::sceneOf) { worn(it.id, it.wears).skin.word.many } }
        override val games get() = row.size
        override val filter get() = known.activeFilter
        override val sort get() = known.activeSort
        override val search get() = known.searchQuery
        override val shut get() = known.storageMissing
        override fun go(id: String) = this@Shell.go(id)
        override fun options(id: String) = vm.openMore(id, cover = true)
        override fun sorting() = vm.sheets.open { sortSheet(vm) }
        override fun add() = adding()
        override fun allow() = vm.emit(LauncherEvent.GrantStorage)
        override fun showAll() = vm.clearFilterAndSearch()
    }

    /** A search from the last time would only be in the way. */
    fun library() { if (known.searchQuery.isNotBlank()) vm.setSearchQuery(""); places.go(LibraryPage(ours, shelf, home.page?.id)) }
    fun adding() = places.go(AddPage(ours) { addRows(vm) })
    fun catalog() = places.go(CatalogPage(ours, { offers }, { known.updates.checking }, ::fetch) { vm.checkForUpdates(true) })

    /** A game without a cover shows its own background and logo instead, or light in its colour. */
    private fun sceneOf(g: GameEntry): CoverScene? = CoverScene.of(worn(g.id, g.wears), g.colour)

    /** From the games list: to that game, and it loads there when it isn't here yet. */
    private fun fetch(id: String) {
        val mine = row.firstOrNull { it.groupKey == game(id)?.groupKey }
        if (mine == null && game(id)?.soon != true) vm.load(listOf(id))
        go(mine?.id ?: id)
    }

    // ---- Updates

    private val updates = object : UpdateWork {
        override val things: List<News> by derivedStateOf {
            val new = vm.news(known)
            new.filter { !it.launcher } + UpdateNews.loads(known.allGames, known.updates) + new.filter { it.launcher }
        }
        override val state get() = known.updates
        override fun start(ids: List<String>) = vm.load(ids)
        override fun pause() = vm.pauseLoading()
        override fun cover(n: News) = game(n.id)?.coverImagePath
        override fun scene(n: News) = game(n.id)?.let(::sceneOf)
        override fun banner(n: News): Banner {
            val g = game(n.id) ?: return Banner()
            val page = home.pages.firstOrNull { it.id == n.id }
            val look = page?.let(home::lookOf)
            val art = look?.skin?.home
            val back = if (page == null || page.ownBack) null else look?.file(art?.back)
            return if (back == null) Banner(g.fanartImagePath, g.logoImagePath) else Banner(back.path, look?.file(art?.logo)?.path, art?.logoInBack)
        }
        override fun seen() = vm.newsSeen()
    }

    /** Everything that is new, and one button to get it. [of]: this one first. [unasked]: it opens by itself. */
    fun news(of: String? = null, unasked: Boolean = false) { if (places.top !is UpdateWindow) places.go(UpdateWindow(ours, updates, of, unasked)) }

    // ---- What Home asks for

    /** What a button of a game's page does. */
    fun does(what: HomeDo, id: String) {
        when (what) {
            HomeDo.PLAY -> game(id)?.let { vm.launch(it, false) }
            HomeDo.DOWNLOAD -> vm.load(listOf(id))
            HomeDo.PAUSE -> vm.pauseLoading()
            HomeDo.DISC -> game(id)?.let(vm::addDisc)
            HomeDo.STOP_DISC -> vm.cancelDiscBuild()
            HomeDo.TOGETHER -> together(id)
            HomeDo.GOALS -> goals(id)
            HomeDo.SETTINGS -> settings(id)
            HomeDo.ALL_GAMES -> library()
            HomeDo.FRIENDS -> people()
            HomeDo.ADD -> adding()
            HomeDo.LAUNCHER -> launcher()
            HomeDo.ACCESS -> vm.emit(LauncherEvent.GrantStorage)
            HomeDo.OPTIONS -> vm.openMore(id)
            HomeDo.CLOUD -> vm.saves.open(id)
            HomeDo.NOTHING -> {}
        }
    }

    private inner class Work : HomeWork {
        override fun does(what: HomeDo, id: String) {
            when (what) {
                HomeDo.PAUSE, HomeDo.STOP_DISC -> feel.back()
                HomeDo.NOTHING -> feel.no()
                // These have a sound of their own.
                HomeDo.PLAY, HomeDo.OPTIONS, HomeDo.CLOUD -> {}
                else -> feel.ok()
            }
            this@Shell.does(what, id)
        }

        override fun options(id: String) = vm.openMore(id)
        override fun allGames() { feel.ok(); library() }
        override fun friends() { feel.ok(); people() }
        /** Whoever waits for an answer comes before the player's own page. */
        override fun me() { feel.ok(); people(about = known.social.waiting == 0) }
        override fun updates() { feel.ok(); news() }
        override fun turned() { prefs.edit().putBoolean(TURNED, true).apply() }
        override fun stands(page: HomePage?) = tune()
    }

    private companion object {
        const val TURNED = "new_launcher_turned"
        /** Bringing back saves can take a while, a window can't. In ms. */
        const val LONGEST = 30_000L
        const val OPENS = 8_000L
    }
}
