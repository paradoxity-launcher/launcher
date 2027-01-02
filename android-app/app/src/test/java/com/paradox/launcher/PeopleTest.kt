// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.account.PlayerProfile
import com.paradox.launcher.audio.Sfx
import com.paradox.launcher.audio.UiSounds
import com.paradox.launcher.ingame.Control
import com.paradox.launcher.ingame.PlayersController
import com.paradox.launcher.ingame.Table
import com.paradox.launcher.input.Layers
import com.paradox.launcher.model.AchievementItem
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.GpackProfileKind
import com.paradox.launcher.parts.tap
import com.paradox.launcher.runner.PadPlayers
import com.paradox.launcher.settings.ActionRow
import com.paradox.launcher.settings.ChoiceRow
import com.paradox.launcher.sheet.SheetController
import com.paradox.launcher.social.Being
import com.paradox.launcher.social.FriendCard
import com.paradox.launcher.social.FriendCards
import com.paradox.launcher.social.GameRef
import com.paradox.launcher.social.Hailed
import com.paradox.launcher.social.Hails
import com.paradox.launcher.social.Invite
import com.paradox.launcher.social.NetAddress
import com.paradox.launcher.social.NetTrouble
import com.paradox.launcher.social.Person
import com.paradox.launcher.social.SeatCards
import com.paradox.launcher.social.Social
import com.paradox.launcher.social.YouWork
import com.paradox.launcher.social.youNumbers
import com.paradox.launcher.social.youRows
import com.paradox.launcher.update.Catalog
import com.paradox.launcher.update.UpdatesState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The cards of friends, the seats of a game, what stands under You, and how news from people take turns. */
class PeopleTest {
    private object Quiet : UiSounds { override fun play(s: Sfx) = Unit; override fun playNavigate() = Unit }
    private val a = GameRef("a", "Game A")
    private fun playing(name: String, free: Int) = Person(name, "", Being.PLAYING, a, 24, places = 4, taken = 4 - free)

    // ---- friends -----------------------------------------------------------------------------

    private val all = Social(open = true, friends = listOf(Person("off", "", seen = "yesterday"), Person("on", "", Being.ONLINE), playing("full", 0), playing("one", 1), playing("two", 2), playing("asks", 1)),
        requests = listOf(Person("new", "", Being.ONLINE)), invites = listOf(Invite("asks", a, 1)))

    @Test fun whoWaitsComesFirstAndThenWhoCanBeJoined() {
        val cards = FriendCards.of(all)
        assertEquals(listOf("asks", "new", "one", "two", "+", "full", "on", "off"), cards.map { it.key })
        val someone = cards.filterIsInstance<FriendCard.Someone>().associateBy { it.who.name }
        assertEquals(listOf("Invites you", "Request", "One place free", "2 places free", "Playing", "Online", "Offline"), someone.values.map { it.note })
        assertEquals("Invites you to Game A" to "Playing Game A, 24\u00a0min", someone["asks"]!!.let { it.says to it.more })
        assertEquals("Last seen yesterday", someone["off"]!!.more)
        assertEquals("only these two wait for an answer", listOf("asks", "new"), someone.values.filter { it.waits }.map { it.who.name })
        assertEquals("5 of 6 online", FriendCards.sum(all)); assertEquals("No friends yet", FriendCards.sum(Social(open = true)))
    }

    /** Another version, or a game that isn't here: nobody is told of a place they can't take. */
    @Test fun aPlaceNobodyCanTakeIsNoPlace() {
        val cards = FriendCards.of(all, fits = { it.name == "two" })
        assertEquals(listOf("asks", "new", "two", "+", "full", "one", "on", "off"), cards.map { it.key })
        assertEquals("Playing", (cards[5] as FriendCard.Someone).note)
        // Whoever is in the same game already isn't offered a place either.
        assertEquals("You play together", (FriendCards.of(all, with = "ONE").first { it.key == "one" } as FriendCard.Someone).note)
    }

    @Test fun withoutANetworkThereIsOneCardThatSaysWhy() {
        val kept = FriendCards.of(Social(trouble = NetTrouble.NAME_KEPT, code = "AB12"), solve = { "Another name" }).single() as FriendCard.Trouble
        assertEquals("Another name", kept.does); assertFalse("a code says nothing to a player", "AB12" in kept.text)
        // They came to add a friend. Whatever is missing about themselves, that stays what the card is for.
        for (t in listOf(NetTrouble.NO_ACCOUNT, NetTrouble.NAME_TAKEN, NetTrouble.NAME_REFUSED, NetTrouble.NAME_KEPT)) {
            assertTrue(t.name, (FriendCards.of(Social(trouble = t), solve = { "x" }).single() as FriendCard.Trouble).adds); assertEquals("Not online yet", FriendCards.sum(Social(trouble = t)))
        }
        for (t in listOf(NetTrouble.UPDATE_FIRST, NetTrouble.BANNED, NetTrouble.CONNECTING)) assertFalse(t.name, (FriendCards.of(Social(trouble = t), solve = { "x" }).single() as FriendCard.Trouble).adds)
        // Over a running game there is nothing to press, so it says where.
        val over = FriendCards.of(Social(trouble = NetTrouble.NO_ACCOUNT)).single() as FriendCard.Trouble
        assertFalse(over.adds); assertTrue(over.text, over.text.endsWith("under Friends, when you leave the game."))
        // Somebody with another name than yesterday is still somebody they know.
        val luna = FriendCards.of(Social(open = true, friends = listOf(Person("luna", "", seen = "today", was = "mika")))).first { it.key == "luna" } as FriendCard.Someone
        assertEquals("Last seen today\nWas @mika before.", luna.more)
        // The owner gives the name to themselves, and needs the code for it. Another name is no way out for them.
        val mine = FriendCards.of(Social(trouble = NetTrouble.NAME_KEPT, code = "ab12"), solve = { "x" }, owner = "paradox").single() as FriendCard.Trouble
        assertEquals("@paradox waits for you", mine.title); assertTrue(mine.text, "Name: paradox. Code: ab12." in mine.text)
        // A ban says until when and why. An hour that is over soon, and one that never is.
        val soon = 499_700L * 3600
        val day = java.time.Instant.ofEpochSecond(soon).atZone(java.time.ZoneId.systemDefault())
        val until = "${day.dayOfMonth} January, ${"%02d:%02d".format(day.hour, day.minute)}"
        assertEquals("Until $until, because of how others were treated. Your games work as before.", Social(trouble = NetTrouble.BANNED, code = "499700 2").why)
        assertEquals("For good, because of the name. Your games work as before.", Social(trouble = NetTrouble.BANNED, code = "0 1").why)
        for (odd in listOf("", "x", "x y")) assertEquals("Your games work as before.", Social(trouble = NetTrouble.BANNED, code = odd).why)
        val closed = FriendCards.of(Social()).single() as FriendCard.Trouble
        assertNull("nothing to do about it", closed.does); assertEquals(NetTrouble.CLOSED.title, FriendCards.sum(Social()))
    }

    // ---- seats -------------------------------------------------------------------------------

    private inner class Desk(override val seats: Int = 4) : Table {
        val who = PadPlayers { _, _, _ -> }.also { it.players = seats; it.pad(1); it.pad(2) }
        var gone = false
        override fun controls() = listOfNotNull(Control(1, "This device's buttons", who.playerOf(1)), Control(2, "Xbox controller", who.playerOf(2)).takeIf { !gone }, Control(Control.TOUCH, "Touch buttons", who.touchPlayer))
        override fun taken(player: Int) = who.taken(player)
        override fun give(control: Control, player: Int) { if (control.touch) who.touch(player) else who.sit(control.id, player) }
        override fun leave(player: Int) = who.leave(player)
    }
    private val sheets = SheetController(Quiet, Layers()) { 0 }
    private fun pick(id: String) = sheets.tap(sheets.top!!.rows.indexOfFirst { it.id == id }.also { assertTrue(id, it >= 0) })

    @Test fun everySeatSaysWhoAndWithWhat() {
        val desk = Desk(); val mika = Person("mika", "RED", Being.ONLINE); val came = ArrayList<Int>()
        val p = PlayersController(desk, { listOf(mika) }, sheets, Quiet).also { it.came = { seat -> came += seat } }
        val me = PlayerProfile("Marina", account = true)
        fun cards(most: Int = 4) = SeatCards.of(p, me, most)
        assertEquals(listOf("@Marina", "Free", "Free", "Free"), cards().map { it.name })
        assertEquals("Plays with this device's buttons.", cards()[0].says); assertEquals(listOf("Change", "Choose"), cards().take(2).map { it.verb })
        p.tap(1); assertEquals("it says what taking it means", "In use. Choosing it takes it away there.", sheets.top!!.rows.first { it.id == "with:1" }.text)
        pick("with:2"); assertEquals("somebody sat down", listOf(1), came)
        assertEquals("Player 2" to "Plays with the Xbox controller.", cards()[1].let { it.name to it.says }); assertNull("nobody knows who", cards()[1].mark)
        p.tap(1); pick("with:${Control.TOUCH}"); assertEquals("the same guest with something else is no news", listOf(1), came); assertEquals("Plays with the touch buttons.", cards()[1].says)
        p.tap(1); pick("with:2"); p.tap(1); pick("who"); pick("mika")
        assertEquals("@mika" to mika.mark, cards()[1].let { it.name to it.mark })
        desk.gone = true; assertEquals("No signal", cards()[1].note)
        assertEquals("a game for two has two seats", 2, cards(2).size); assertEquals("one that is only played online has one", 1, cards(1).size)
        p.tap(1); pick("leave"); assertEquals("it asks once more", true, desk.taken(1)); pick("leave"); assertEquals("Free", cards()[1].name)
    }

    // ---- the player --------------------------------------------------------------------------

    private fun game(id: String, title: String, minutes: Int, last: Long, vararg done: Boolean) =
        GameEntry(id, title, "", "", "", "a", "b", "", "$id.paradox", GpackProfileKind.LOSSLESS, 0, 1, 0, 0, 0, 0, "", "", 2026, minutes, last, false, false, 0, 0,
            achievements = done.mapIndexed { i, d -> AchievementItem("$i", "A$i", "", 10, unlockedAtMs = if (d) 1 else 0) })
    private val games = listOf(game("a", "Game A", 125, 5, true, true, false), game("b", "Game B", 0, 9, false), game("c", "Game C", 5, 7))
    private val asked = ArrayList<String>()
    private val work = object : YouWork {
        override fun make() { asked += "make" }
        override fun come() { asked += "come" }
        override fun picture() { asked += "picture" }
        override fun file() { asked += "file" }
        override fun hide(on: Boolean) { asked += "hide $on" }
        override fun blocked() { asked += "blocked" }
        override fun goals(id: String) { asked += "goals $id" }
    }
    private fun rows(st: ParadoxUiState) = youRows(st, games, false, { "Trophies" }, work)

    @Test fun whatStandsUnderYou() {
        val without = ParadoxUiState(allGames = games)
        assertEquals("No account yet", youNumbers(without, games)); assertEquals(listOf("make", "come", "picture", "of:b", "of:a"), rows(without).map { it.id })
        val with = without.copy(profile = PlayerProfile("mika", account = true), social = Social(friends = listOf(Person("one", "")), blocked = listOf("x")))
        assertEquals("1\u00a0friend, 2\u00a0achievements, 20\u00a0points", youNumbers(with, games))
        assertEquals("without a network nobody could see the player anyway", listOf("picture", "file", "blocked", "of:b", "of:a"), rows(with).map { it.id })
        val a = rows(with).last() as ActionRow
        assertEquals("2 of 3" to "2\u00a0h\u00a005\u00a0m played. 20 of 30 points.", a.value to a.desc); assertEquals("Trophies", a.verb)
        a.run(); assertEquals(listOf("goals a"), asked)
        assertFalse("nobody to unblock", (rows(with.copy(social = Social())).first { it.id == "blocked" } as ActionRow).enabled)
        val net = Catalog(1, emptyList(), emptyList(), network = NetAddress("127.0.0.1", 1, "ab".repeat(32)))
        val hide = rows(with.copy(updates = UpdatesState(catalog = net))).first { it.id == "hide" } as ChoiceRow
        assertTrue(hide.isSwitch); hide.pick(1); assertEquals("hide true", asked.last())
    }

    // ---- news from people --------------------------------------------------------------------

    private fun invite(from: String, at: Long) = Invite(from, a, at)

    @Test fun anInviteComesOnceAndLeaves() {
        val h = Hails(); val one = invite("mika", 1); val two = invite("rook", 2)
        fun now() = h.showing.value?.invite
        h.update(listOf(one)); assertEquals(one, now()); assertEquals("@mika invites you" to "Game A", h.showing.value!!.let { it.title to it.text })
        h.done(); assertNull(now())
        h.update(listOf(one)); assertNull("not a second time", now())
        h.update(listOf(one, two)); assertEquals("a new one does", two, now())
        h.update(listOf(one)); assertNull("taken back", now())
        h.update(listOf(one, two)); h.done(); assertNull("the newest speaks for all", now())
        h.update(emptyList()); h.update(listOf(one.copy(atMs = 9))); assertEquals("asked again later", 9L, now()!!.atMs)
    }

    /** [seen on the handheld: "the game starts" stood there again eight minutes later, when it was over] */
    @Test fun whatWasOnlyTrueThenIsNotSaidLater() {
        val h = Hails(); val starts = Hailed("mika", title = "@mika is coming", text = "Harbour starts", now = true); val word = Hailed("rook", title = "@rook", text = "Join me")
        h.say(starts); h.away(); assertNull("a game opens over it", h.showing.value)
        h.say(word); h.say(starts); h.away(); assertEquals("what somebody wrote stays", word, h.showing.value); h.done(); assertNull(h.showing.value)
        h.say(starts); h.say(word); h.away(); assertEquals("and nobody read it yet", word, h.showing.value); h.done()
        h.say(starts); h.update(listOf(invite("mika", 4))); h.away(); assertEquals("an invite still waits for its answer", "@mika invites you", h.showing.value!!.title)
    }

    @Test fun neverTwoAtOnce() {
        val h = Hails(); val guest = Hailed(seat = 1, title = "Player 2 is in", text = "Xbox controller"); val word = Hailed("mika", title = "@mika", text = "Join me")
        h.say(guest); h.say(word); assertEquals(guest, h.showing.value)
        h.update(listOf(invite("rook", 3))); assertEquals("it waits as well", guest, h.showing.value)
        h.done(); assertEquals("who waits for an answer goes first", "rook", h.showing.value!!.who)
        h.done(); assertEquals(word, h.showing.value); h.done(); assertNull(h.showing.value)
        // The same person writes again: only the words change.
        h.say(word); h.say(word.copy(text = "One minute")); assertEquals("One minute", h.showing.value!!.text); h.done(); assertNull(h.showing.value)
        // Two words of the same person while something else is shown: the last one counts.
        h.say(guest); h.say(word); h.say(word.copy(text = "Thanks")); h.done(); assertEquals("Thanks", h.showing.value!!.text); h.done(); assertNull(h.showing.value)
        assertTrue("an invite stays longer", Hailed("a", title = "x", invite = invite("a", 1)).showMs > word.showMs)
    }

    private fun goal(n: Int) = AchievementItem("g$n", "Goal $n", "", 10)

    /** An old save can earn a lot in one go. Three come, and the last one says how many more there are. */
    @Test fun threeAchievementsAtMost() {
        val h = Hails(); (1..7).forEach { h.earned(goal(it), it - 1) }
        fun now() = h.showing.value?.let { Triple(it.title, it.number, it.more) }
        assertEquals(Triple("Goal 1", 0, 0), now()); h.done(); assertEquals(Triple("Goal 2", 1, 0), now()); h.done(); assertEquals(Triple("Goal 3", 2, 4), now()); h.done(); assertNull(now())
        // One after the other each has its own pop-up, also the same one under another name.
        h.earned(goal(8), 7); assertFalse(h.showing.value!!.sameAs(h.showing.value)); h.earned(goal(9), 8); h.done(); assertEquals("Goal 9", h.showing.value!!.title); h.done()
        // Between people it waits like everything else.
        h.say(Hailed(seat = 1, title = "Player 2 is in")); h.earned(goal(1), 0); assertEquals(1, h.showing.value!!.seat); h.done(); assertEquals("Goal 1", h.showing.value!!.title)
    }

    /** Something isn't as usual: that stands there as long as it lasts, lets everything else pass, and comes back after it. */
    @Test fun theLineStays() {
        val h = Hails(); val gone = Hailed("mika", title = "Waiting for @mika", text = "0:12"); val word = Hailed("rook", title = "@rook", text = "Hello")
        h.stay(gone); assertEquals("Waiting for @mika" to true, h.showing.value!!.let { it.title to it.stays }); assertTrue(h.showing.value!!.showMs > 1_000_000)
        h.stay(gone.copy(text = "0:11")); assertEquals("0:11", h.showing.value!!.text); assertTrue("only the words change", h.showing.value!!.sameAs(gone))
        h.say(word); assertEquals("news goes first", word, h.showing.value); h.stay(gone.copy(text = "0:10")); assertEquals(word, h.showing.value)
        h.done(); assertEquals("0:10", h.showing.value!!.text)
        h.update(listOf(invite("rook", 3))); assertEquals("rook", h.showing.value!!.who); h.done(); assertEquals("mika", h.showing.value!!.who)
        h.say(word); h.stay(null); h.done(); assertNull("it is over meanwhile", h.showing.value)
        h.stay(gone); h.stay(null); assertNull(h.showing.value)
    }

    /** The menu over a game tells what was still to come, so nothing of it pops up when the menu closes. */
    @Test fun theMenuTellsTheRest() {
        val h = Hails { "Answer in the menu, under Friends" }; val old = invite("mika", 1); val new = invite("rook", 2)
        h.knows(listOf(old)); assertNull("it was there before the game", h.showing.value)
        h.update(listOf(old, new)); assertEquals("rook" to "Answer in the menu, under Friends", h.showing.value!!.let { it.who to it.text })
        h.say(Hailed(seat = 1, title = "Player 2 is in")); h.earned(goal(1), 0); h.stay(Hailed("mika", title = "Waiting for @mika"))
        h.clear(); assertNull(h.showing.value); h.done(); assertNull(h.showing.value); h.update(listOf(old, new)); assertNull("nothing comes twice", h.showing.value)
    }

    /** An invite that is taken back before anybody saw it never shows. */
    @Test fun whatIsOverIsNotShownLater() {
        val h = Hails(); h.say(Hailed(seat = 1, title = "Player 2 is in")); h.update(listOf(invite("rook", 3))); h.update(emptyList()); h.done(); assertNull(h.showing.value)
    }
}
