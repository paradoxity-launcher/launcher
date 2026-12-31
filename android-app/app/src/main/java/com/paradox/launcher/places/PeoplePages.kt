// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.places

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.paradox.launcher.account.PlayerProfile
import com.paradox.launcher.feel.Feel
import com.paradox.launcher.home.photo
import com.paradox.launcher.parts.Act
import com.paradox.launcher.parts.Face
import com.paradox.launcher.parts.FreePlace
import com.paradox.launcher.parts.Hint
import com.paradox.launcher.parts.Letter
import com.paradox.launcher.parts.Seat
import com.paradox.launcher.parts.SeatFace
import com.paradox.launcher.parts.TabName
import com.paradox.launcher.parts.Words
import com.paradox.launcher.parts.foldable
import com.paradox.launcher.parts.wider
import com.paradox.launcher.settings.SectionId
import com.paradox.launcher.settings.SettingRow
import com.paradox.launcher.settings.SettingsSection
import com.paradox.launcher.skin.LocalSkin
import com.paradox.launcher.social.Being
import com.paradox.launcher.social.FriendCard
import com.paradox.launcher.social.FriendCards
import com.paradox.launcher.social.NetTrouble
import com.paradox.launcher.social.SeatCard
import com.paradox.launcher.social.Social

/** What the cards of friends ask for. The launcher and the menu over a game both answer. */
interface FriendWork {
    val social: Social
    val cards: List<FriendCard>
    /** Everything one can do with them, as a list. */
    fun person(name: String)
    fun add()
    /** The player wants to do something about it. */
    fun solve(what: NetTrouble)
    /** A page with them is on the screen (1), or gone (-1). */
    fun looks(by: Int) {}
}

/** The cards of the player's friends: the same on the launcher's own page, beside the seats of a game, and over a running one. */
internal class Friends(private val work: FriendWork, private val feel: Feel) {
    val social: Social get() = work.social
    val cards: List<FriendCard> get() = work.cards
    val tab: TabName get() = TabName("Friends", social.waiting.let { if (it > 0) "$it" else "" })
    fun columns(narrow: Boolean) = if (narrow) 2 else 3
    fun keyOf(i: Int): Any? = cards.getOrNull(i)?.key
    fun verb(i: Int): String? = cards.getOrNull(i)?.takeIf { it !is FriendCard.Trouble || it.does != null }?.let { "Choose" }

    fun does(i: Int) {
        when (val c = cards.getOrNull(i)) {
            // The list and the keyboard have sounds of their own.
            is FriendCard.Someone -> work.person(c.who.name)
            FriendCard.Add -> work.add()
            is FriendCard.Trouble -> if (c.does != null) { feel.ok(); work.solve(c.what) } else feel.no()
            null -> {}
        }
    }

    /** Somebody has this page in front of them: without a connection it is tried again soon. */
    @Composable
    fun Looked() = DisposableEffect(work) { work.looks(1); onDispose { work.looks(-1) } }

    @Composable
    fun Sum() = Words(FriendCards.sum(social), ink = LocalSkin.current.skin.colours.dim, lines = 1)

    @Composable
    fun Cards(at: Int, grid: LazyGridState, columns: Int, chosen: @Composable (Int) -> Boolean, tap: (Int) -> Unit) {
        Looked()
        Follow(grid, at)
        LazyVerticalGrid(GridCells.Fixed(columns), Modifier.wider(14.dp, 14.dp).fillMaxSize(), grid, PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(GAP.dp), horizontalArrangement = Arrangement.spacedBy(GAP.dp)) {
            items(cards.size, key = { cards.getOrNull(it)?.key ?: it }) { i ->
                val on = chosen(i)
                when (val c = cards.getOrNull(i)) {
                    is FriendCard.Someone -> Seat("@${c.who.name}", c.note, on, { tap(i) }, high = HIGH, strong = c.waits) { Face(c.who.mark, FACE, pale = c.who.being == Being.OFFLINE && !c.waits) }
                    FriendCard.Add -> Seat("Add a friend", "", on, { tap(i) }, high = HIGH) { ink -> FreePlace(FACE, ink, plus = true) }
                    is FriendCard.Trouble -> if (c.adds) Seat("Add a friend", "", on, { tap(i) }, high = HIGH) { ink -> FreePlace(FACE, ink, plus = true) } else Seat(c.does ?: if (c.what == NetTrouble.BANNED) "Banned" else c.what.title, "", on, { tap(i) }, high = HIGH) { ink -> FreePlace(FACE, ink) }
                    null -> {}
                }
            }
        }
    }

    @Composable
    fun Side(at: Int) {
        val dim = LocalSkin.current.skin.colours.dim
        when (val c = cards.getOrNull(at)) {
            is FriendCard.Someone -> { Words(foldable("@${c.who.name}"), letter = Letter.HEAD); Words(c.says); if (c.more.isNotEmpty()) Words(c.more, ink = dim) }
            FriendCard.Add -> { Words("Add a friend", letter = Letter.HEAD); Words("By @name. They have to say yes."); Words("You then see here when they play, and can join them in games that allow it.", ink = dim) }
            is FriendCard.Trouble -> { Words(foldable(c.title), letter = Letter.HEAD); Words(c.text) }
            null -> {}
        }
    }

    companion object { const val GAP = 22; const val HIGH = 204; const val FACE = 84 }
}

/** The people of the launcher: friends, and the player. [numbers]: what stands under the player's own name. */
class PeoplePage(around: Around, friends: FriendWork, private val me: () -> PlayerProfile, private val numbers: () -> String, you: Boolean, rows: () -> List<SettingRow>) :
    LinesPage(around, "people", pages = { listOf(SettingsSection(SectionId.FRIENDS, emptyList()), SettingsSection(SectionId.YOU, rows())) }) {
    private val folk = Friends(friends, around.feel)
    private val friendly get() = tab == 0

    init { if (you) begin(1) }

    /** To the cards, where whoever waits for an answer comes first. */
    fun friends() { if (!friendly) flip(0); if (count > 0) choose(0) }

    override val tabs get() = listOf(folk.tab, TabName("You"))
    override val count get() = if (friendly) folk.cards.size else super.count
    override val columns get() = if (friendly) folk.columns(units.narrow) else 1
    override fun keyOf(i: Int) = if (friendly) folk.keyOf(i) else super.keyOf(i)
    override val first get() = if (friendly) 0 else super.first
    override fun tap(i: Int) { if (friendly) { choose(i); does(i) } else super.tap(i) }
    override fun does(i: Int) = if (friendly) folk.does(i) else super.does(i)
    override val hints: List<Hint> get() = if (!friendly) super.hints else listOfNotNull(Hint(Act.TAB_RIGHT, "Next page"), folk.verb(at)?.let { Hint(Act.YES, it) }, Hint(Act.BACK, "Back"))

    @Composable override fun RowScope.Sum() { if (friendly) folk.Sum() }

    @Composable override fun BoxScope.Things() { if (friendly) folk.Cards(at, grid(), columns, { chosen(it) }, ::tap) else Lined() }

    /** Who the player is here. */
    @Composable
    override fun Head() {
        val who = me()
        Row(Modifier.fillMaxWidth().height(104.dp), Arrangement.spacedBy(20.dp), Alignment.CenterVertically) {
            Face(who.mark, Friends.FACE, photo = photo(who.photo))
            Column {
                Words(who.shown, letter = Letter.HEAD, lines = 1)
                Words(numbers(), ink = LocalSkin.current.skin.colours.dim, lines = 2)
            }
        }
    }

    @Composable override fun ColumnScope.Side() { if (friendly) folk.Side(at) else Meaning() }
}

/** The seats of a game on this device. */
interface SeatWork {
    /** The game they belong to. */
    val id: String
    /** "2 to 4 players" */
    val players: String
    val seats: List<SeatCard>
    /** Friends can play along from devices of their own. */
    val online: Boolean
    /** The list of what this seat can play with. */
    fun change(seat: Int)
    fun invite()
}

/** Who plays this game with the player: first the seats of this device, then their friends. A game for one ([work] is null) only has the friends. */
class TogetherPage(around: Around, private val work: SeatWork?, friends: FriendWork, toFriends: Boolean = false) : Page(around) {
    private val folk = Friends(friends, around.feel)
    private val seats: List<SeatCard> get() = work?.seats.orEmpty()
    /** The seats, and the card for inviting. */
    private val own: Int get() = seats.size + if (work?.online == true) 1 else 0
    /** Friends who play this very game with a place free: most people open this page because of them. As many as fit, and all of them stand under Friends. */
    private val near: List<Int> get() = if (work?.online != true) emptyList() else
        folk.cards.withIndex().filter { (_, c) -> c is FriendCard.Someone && c.joins && c.who.game?.id == work.id }.map { it.index }.take((2 * minOf(4, (room + gap) / (NARROWEST + gap)) - own).coerceAtLeast(0))
    private val all: Int get() = own + near.size
    private val gap get() = if (units.narrow) 12 else Friends.GAP
    private val room get() = units.wide - units.side - 168
    /** They stand in two rows when a card would get too narrow for its words. */
    private val two get() = (room - gap * (all - 1)) / all.coerceAtLeast(1) < NARROWEST

    init { if (toFriends && work != null) begin(1) }

    /** The seats are in front: Start on another controller takes one. */
    val seated: Boolean get() = work != null && tab == 0
    fun friends() { if (seated) flip(1); if (count > 0) choose(0) }

    override val name get() = "together"
    override val title get() = if (work == null) "Friends" else ""
    override val tabs get() = if (work == null) emptyList() else listOf(TabName("Play together"), folk.tab)
    override val count get() = if (seated) all else folk.cards.size
    override val columns get() = if (!seated) folk.columns(units.narrow) else if (two) (all + 1) / 2 else all.coerceAtLeast(1)
    override fun keyOf(i: Int) = if (seated) friend(i)?.let(folk::keyOf) else folk.keyOf(i)
    override val first get() = if (seated && near.isNotEmpty()) own else 0
    /** Which of the friends' cards this one is. Null: a seat. */
    private fun friend(i: Int): Int? = near.getOrNull(i - own)

    override fun does(i: Int) {
        if (!seated) return folk.does(i)
        friend(i)?.let { return folk.does(it) }
        val s = seats.getOrNull(i)
        // Without the network nobody can be asked. The other page says why, and what to do about it.
        if (s != null) work?.change(s.seat) else if (folk.social.open) work?.invite() else flip(1)
    }

    override val hints: List<Hint> get() {
        val verb = if (!seated) folk.verb(at) else friend(at)?.let(folk::verb) ?: seats.getOrNull(at)?.verb ?: "Invite"
        return listOfNotNull(if (tabs.size > 1) Hint(Act.TAB_RIGHT, "Next page") else null, verb?.let { Hint(Act.YES, it) }, Hint(Act.BACK, "Back"))
    }

    @Composable override fun RowScope.Sum() { if (seated) Words(work?.players.orEmpty(), ink = LocalSkin.current.skin.colours.dim, lines = 1) else folk.Sum() }

    @Composable
    override fun BoxScope.Things() {
        if (!seated) return folk.Cards(at, grid(), columns, { chosen(it) }, ::tap)
        folk.Looked()
        val wide = minOf(300f, (room - gap * (columns - 1)) / columns.toFloat())
        val high = if (two) minOf(236, (units.high - 220 - gap) / 2) else 250
        Column(verticalArrangement = Arrangement.spacedBy(gap.dp)) {
            for (line in (0 until all).chunked(columns)) Row(horizontalArrangement = Arrangement.spacedBy(gap.dp)) { for (i in line) key(i) { One(i, Modifier.width(wide.dp), high) } }
        }
    }

    /** Smaller where friends fill a second row, so that the widest name still has its lines. */
    private val face get() = if (two && near.isNotEmpty()) 56 else Friends.FACE

    @Composable
    private fun One(i: Int, modifier: Modifier, high: Int) {
        (friend(i)?.let(folk.cards::getOrNull) as? FriendCard.Someone)?.let { c -> return Seat("@${c.who.name}", if (two) "" else "Playing now", chosen(i), { tap(i) }, modifier, high) { Face(c.who.mark, face) } }
        val s = seats.getOrNull(i) ?: return Seat("Invite a friend", "", chosen(i), { tap(i) }, modifier, high) { ink -> FreePlace(face, ink, plus = true) }
        Seat(s.name, s.note, chosen(i), { tap(i) }, modifier, high) { ink ->
            val mark = s.mark
            if (mark != null) Face(mark, face, photo = photo(s.photo)) else if (s.free) FreePlace(face, ink) else SeatFace(s.seat, face)
        }
    }

    @Composable
    override fun ColumnScope.Side() {
        if (!seated) return folk.Side(at)
        friend(at)?.let { return folk.Side(it) }
        val s = seats.getOrNull(at)
        if (s != null) { Words(foldable(s.title), letter = Letter.HEAD); Words(s.says); return }
        Words("Invite a friend", letter = Letter.HEAD)
        Words("For a friend somewhere else. Both need the game.")
        val not = if (!folk.social.open) (folk.cards.firstOrNull() as? FriendCard.Trouble)?.let { "${it.title}. ${it.text}" } ?: folk.social.why else if (folk.social.friends.isEmpty()) "No friends yet." else ""
        if (not.isNotEmpty()) Words(not, ink = LocalSkin.current.skin.colours.dim)
    }

    /** A card with less room than this has none for its words. */
    private companion object { const val NARROWEST = 138 }
}
