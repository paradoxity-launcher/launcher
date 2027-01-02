// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.look

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.paradox.launcher.ParadoxUiState
import com.paradox.launcher.account.NameAnswer
import com.paradox.launcher.account.AccountFlow
import com.paradox.launcher.account.AccountHost
import com.paradox.launcher.account.ParadoxId
import com.paradox.launcher.account.PlayerProfile
import com.paradox.launcher.keyboard.TextRequest
import com.paradox.launcher.model.AchievementItem
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.GpackProfileKind
import com.paradox.launcher.parts.Act
import com.paradox.launcher.places.AccountPage
import com.paradox.launcher.places.FriendWork
import com.paradox.launcher.places.PeoplePage
import com.paradox.launcher.places.SeatWork
import com.paradox.launcher.places.TogetherPage
import com.paradox.launcher.skin.Look
import com.paradox.launcher.social.Being
import com.paradox.launcher.social.FriendCard
import com.paradox.launcher.social.FriendCards
import com.paradox.launcher.social.GameRef
import com.paradox.launcher.social.Invite
import com.paradox.launcher.social.NetAddress
import com.paradox.launcher.social.NetTrouble
import com.paradox.launcher.social.Person
import com.paradox.launcher.social.SeatCard
import com.paradox.launcher.social.Social
import com.paradox.launcher.social.YouWork
import com.paradox.launcher.social.youNumbers
import com.paradox.launcher.social.youRows
import com.paradox.launcher.update.Catalog
import com.paradox.launcher.update.UpdatesState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pages about people: friends, the player, the seats of a game, and making an account. The people here are made up, and only for the tests. */
class PeopleLook : PagesLookBase() {
    private inner class Folk(first: Social, val owner: String = "") : FriendWork {
        override var social by mutableStateOf(first)
        val did = ArrayList<String>()
        override val cards get() = FriendCards.of(social, solve = { if (it == NetTrouble.NO_ACCOUNT) "Make an account" else if (it == NetTrouble.UPDATE_FIRST) "Update Paradox" else if (it.name.startsWith("NAME")) "Take another name" else null }, owner = owner)
        override fun person(name: String) { did += name }
        override fun add() { did += "+" }
        override fun solve(what: NetTrouble) { did += what.name }
    }
    private val game = GameRef("lighthouse", "Lighthouse")
    private val far = GameRef("far", "The Extraordinarily Long Name of a Game That Nobody Can Say")
    /** The longest and widest names there can be. */
    private val wide = "WWWWWWWWWWWWWWWW"
    private val some = Social(open = true, friends = listOf(
        Person("wanderer", "FOX", Being.PLAYING, game, 24, places = 4, taken = 2), Person(wide, "CAP", Being.PLAYING, far, 151, places = 2, taken = 1), Person("the_last_keeper", "KNIGHT", Being.PLAYING, far, 5),
        Person("juno", "CAT", Being.ONLINE), Person("sol", "HOUR", seen = "yesterday"), Person("tarek", "BOT", seen = "3 days ago"), Person("luna", "RED", seen = "3 weeks ago")),
        requests = listOf(Person("new_in_town", "PINK", Being.ONLINE)), invites = listOf(Invite("wanderer", game, 1)))

    private val sampleGames get() = listOf("lighthouse" to "Lighthouse", "far" to far.title, "third" to "Third").mapIndexed { i, (id, title) ->
        GameEntry(id, title, "", "", "", "a", "b", "", "$id.paradox", GpackProfileKind.LOSSLESS, 0, 1, 0, 0, 0, 0, "", "", 2026, 125 * i, 10L - i, false, false, 0, 0,
            achievements = (0 until 40).map { n -> AchievementItem("$n", "A$n", "", 10, unlockedAtMs = if (n < 12 * i) 1 else 0) })
    }
    private val you = object : YouWork {
        override fun make() {}
        override fun come() {}
        override fun picture() {}
        override fun file() {}
        override fun hide(on: Boolean) {}
        override fun blocked() {}
        override fun goals(id: String) {}
    }
    private fun people(folk: Folk, me: PlayerProfile, about: Boolean = false, look: Look = plain): PeoplePage {
        val st = ParadoxUiState(allGames = sampleGames, profile = me, social = folk.social, updates = UpdatesState(catalog = Catalog(1, emptyList(), emptyList(), network = NetAddress("127.0.0.1", 1, "ab".repeat(32)))))
        return PeoplePage(around(look), folk, { me }, { youNumbers(st, st.allGames) }, about) { youRows(st, st.allGames, false, { "Achievements" }, you) }
    }

    @Test fun friends() {
        val wrong = ArrayList<String>()
        for (screen in Screen.all) {
            val folk = Folk(some); val page = people(folk, PlayerProfile("Marina", account = true)); val shown = show(page, screen)
            assertEquals("who waits comes first", "wanderer", (folk.cards[page.at] as FriendCard.Someone).who.name)
            wrong += shown.look("friends", page)
            // Every card once: beside it stands what is known about them.
            for (i in 1 until page.count) { page.choose(i); shown.play(260); wrong += shown.look("friends_$i", page) }
            page.flip(1); shown.play(300); wrong += shown.look("you", page)
            repeat(page.count) { page.press(Act.DOWN, false); shown.play(200) }; shown.settle(); wrong += shown.look("you_games", page)
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    @Test fun nobodyAndNoNetwork() {
        val wrong = ArrayList<String>()
        for (screen in listOf(Screen.TV, Screen.SQUARE)) {
            val alone = people(Folk(Social(open = true)), PlayerProfile("Marina", account = true)); wrong += show(alone, screen).look("friends_none", alone)
            assertEquals("adding one is all there is", 1, alone.count)
            for (what in NetTrouble.entries) { val page = people(Folk(Social(trouble = what, code = when (what) { NetTrouble.NAME_KEPT -> "AB12-CD34"; NetTrouble.BANNED -> "499700 2"; else -> "" })), PlayerProfile()); wrong += show(page, screen).look("friends_${what.name.lowercase()}", page) }
            val mine = people(Folk(Social(trouble = NetTrouble.NAME_KEPT, code = "ab12cd34ef56"), "paradox"), PlayerProfile("paradox", account = true)); wrong += show(mine, screen).look("friends_owner", mine)
            val new = people(Folk(Social()), PlayerProfile(), about = true); val shown = show(new, screen); wrong += shown.look("you_new", new)
            assertTrue(shown.said("No account yet"))
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    /** What can be done about it is one press away, and where nothing can be done a press says so. */
    @Test fun whatAPressDoes() {
        val folk = Folk(some); val page = people(folk, PlayerProfile("Marina", account = true)); val shown = show(page, Screen.PHONE)
        page.press(Act.YES, false); shown.words("Add a friend").let { (x, y) -> shown.tap(x, y) }; assertEquals(listOf("wanderer", "+"), folk.did)
        shown.words("You").let { (x, y) -> shown.tap(x, y) }; shown.play(300); assertEquals(1, page.tab); page.friends(); shown.play(300); assertEquals("back to who waits", 0 to 0, page.tab to page.at)
        val closed = Folk(Social(trouble = NetTrouble.NO_ACCOUNT)); people(closed, PlayerProfile()).also { show(it, Screen.PHONE); assertEquals(listOf(Act.TAB_RIGHT, Act.YES, Act.BACK), it.hints.map { h -> h.act }); it.press(Act.YES, false) }; assertEquals(listOf("NO_ACCOUNT"), closed.did)
        val off = Folk(Social(trouble = NetTrouble.CLOSED)); people(off, PlayerProfile()).also { show(it, Screen.PHONE); assertFalse("nothing to choose", it.hints.any { h -> h.act == Act.YES }); it.press(Act.YES, false) }; assertTrue(off.did.isEmpty())
    }

    // ---- the seats of a game ------------------------------------------------------------------

    private class Seats(override val seats: List<SeatCard>, override val online: Boolean, override val id: String = "none") : SeatWork {
        val did = ArrayList<Int>()
        override val players = "2 to ${seats.size} players"
        override fun change(seat: Int) { did += seat }
        override fun invite() { did += -1 }
    }
    private fun seats(n: Int, full: Boolean) = (0 until n).map { i ->
        when {
            i == 0 -> SeatCard(0, "@Marina", "@Marina", "Plays with this device's buttons.", mark = PlayerProfile("Marina").mark)
            full && i == 1 -> SeatCard(1, "@$wide", "Player 2", "Plays with the Xbox controller.", mark = PlayerProfile(wide).mark)
            full && i == 2 -> SeatCard(2, "Player 3", "Player 3", "Nothing to play with. Connect the controller again, or choose another one.", note = "No signal")
            else -> SeatCard(i, "Free", "Free seat", "Press Start on a second controller. That works while you play, too.", free = true, verb = "Choose")
        }
    }

    @Test fun together() {
        val wrong = ArrayList<String>()
        for (screen in Screen.all) for ((which, look) in listOf("house" to Look.HOUSE, "lighthouse" to dressed)) for (n in listOf(1, 2, 4)) {
            val page = TogetherPage(around(look, soft = "back.webp"), Seats(seats(n, n == 4), online = true), Folk(some)); val shown = show(page, screen)
            assertEquals("the seats, and a friend from elsewhere", n + 1, page.count)
            wrong += shown.look("seats_${which}_$n", page)
            repeat(page.count) { page.choose(it); shown.play(220); wrong += shown.look("seats_${which}_${n}_$it", page) }
            if (n == 4) { page.flip(1); shown.play(300); wrong += shown.look("seats_${which}_friends", page) }
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    /** Whoever comes because a friend is playing finds them right here, chosen, and one press away. */
    @Test fun friendsWhoPlayStandBesideTheSeats() {
        val wrong = ArrayList<String>(); var fewest = 99
        fun playing(n: Int) = Social(open = true, friends = (0 until n).map { Person(if (it == 1) wide else "mika_$it", "FOX", Being.PLAYING, game, 24, places = 2) } + Person("elsewhere", "CAT", Being.PLAYING, far, 5, places = 2) +
            Person("no_place", "CAT", Being.PLAYING, game, 5, places = 2, taken = 2) + Person("juno", "CAT", Being.ONLINE))
        for (screen in Screen.all) for ((which, look) in listOf("house" to Look.HOUSE, "lighthouse" to dressed)) for (n in listOf(1, 2, 4)) for (friends in listOf(1, 9)) {
            val folk = Folk(playing(friends)); val page = TogetherPage(around(look, soft = "back.webp"), Seats(seats(n, n == 4), online = true, id = game.id), folk); val shown = show(page, screen); val near = page.count - n - 1
            assertTrue("$screen $n $friends: $near", near in 1..friends); if (friends > 1) fewest = minOf(fewest, near)
            assertTrue(page.seated); assertEquals("the first friend is chosen", n + 1, page.at); wrong += shown.look("seats_near_${which}_${n}_$friends", page)
            page.press(Act.YES, false); assertEquals(listOf("mika_0"), folk.did); page.choose(page.count - 1); shown.play(220); wrong += shown.look("seats_near_${which}_${n}_${friends}_last", page)
            // They stop: the page has the seats again, and something of it is chosen.
            folk.social = playing(0); shown.play(300); assertEquals(n + 1, page.count); assertTrue(page.at in 0..n)
        }
        assertEquals("", wrong.joinToString("\n")); assertTrue("room for $fewest at least", fewest >= 1)
        // On one device only, and for another game, nobody stands there.
        assertEquals(2, TogetherPage(around(dressed), Seats(seats(2, false), online = false, id = game.id), Folk(playing(3))).also { show(it, Screen.TV) }.count)
        assertEquals(3, TogetherPage(around(dressed), Seats(seats(2, false), online = true, id = "third"), Folk(playing(3))).also { show(it, Screen.TV) }.count)
    }

    @Test fun theSeatsWithButtonsAndAFinger() {
        val table = Seats(seats(4, true), online = true); val folk = Folk(some); val page = TogetherPage(around(dressed), table, folk); val shown = show(page, Screen.TV)
        assertTrue(page.seated); page.press(Act.RIGHT, false); page.press(Act.YES, false); assertEquals(listOf(1), table.did)
        page.press(Act.DOWN, false); assertEquals("the last one is the friend from elsewhere", 4, page.at); page.press(Act.YES, false); assertEquals(listOf(1, -1), table.did)
        shown.words("Player 3").let { (x, y) -> shown.tap(x, y) }; assertEquals(listOf(1, -1, 2), table.did)
        page.friends(); shown.play(300); assertFalse(page.seated); assertEquals(0, page.at)
        // Whoever comes because of an invite sees by whom.
        assertFalse(TogetherPage(around(dressed), table, folk, toFriends = true).seated)
        // Without the network the last card leads to the page that says why.
        val shut = TogetherPage(around(dressed), Seats(seats(2, false), online = true), Folk(Social())); show(shut, Screen.TV); shut.choose(2); shut.press(Act.YES, false); assertFalse(shut.seated)
        // A game that is only played on one device has no such card, and one for a single player only has the friends.
        // Without a name yet: the reason is a whole sentence there too, not one that begins in the middle.
        for (screen in Screen.all) {
            val nameless = TogetherPage(around(dressed), Seats(seats(2, false), online = true), Folk(Social(trouble = NetTrouble.NO_ACCOUNT))); val seen = show(nameless, screen)
            nameless.choose(2); seen.play(260); NetTrouble.NO_ACCOUNT.let { assertTrue(seen.said("${it.title}. ${it.text}")) }; assertEquals("", seen.look("seats_nameless", nameless).joinToString("\n"))
        }
        assertEquals(2, TogetherPage(around(dressed), Seats(seats(2, false), online = false), folk).also { show(it, Screen.TV) }.count)
        TogetherPage(around(dressed), null, folk).let { alone -> val seen = show(alone, Screen.TV); assertFalse(alone.seated); assertEquals("", seen.look("seats_none", alone).joinToString("\n")) }
    }

    // ---- an account ---------------------------------------------------------------------------

    private class Host(var typed: String? = "keeper", val saves: Boolean = true) : AccountHost {
        override fun type(request: TextRequest, result: (String?) -> Unit) = result(typed)
        override fun saveFile(id: ParadoxId, done: (Boolean) -> Unit) = done(saves)
        override fun openFile(done: (String?) -> Unit) = done("nonsense")
        override fun ready(id: ParadoxId) = true
        var says = NameAnswer.FREE
        override fun free(name: String, done: (NameAnswer) -> Unit) = done(says)
        override fun rename(to: ParadoxId, done: (NameAnswer) -> Unit) = done(says)
    }

    @Test fun anAccount() {
        val wrong = ArrayList<String>()
        // A finger needs taller buttons, and a game's letters can be taller too: all of it has to fit on every screen in every look.
        for ((which, screen, look) in Screen.all.map { Triple("account", it, plain) } + listOf(Screen.HANDHELD, Screen.SQUARE, Screen.BIG_LETTERS, Screen.TV).map { Triple("account_dressed", it, dressed) } + Triple("account", Screen.HANDHELD, plain)) {
            val host = Host(); var friend = 0; val page = AccountPage(around(look), AccountFlow(host)) { friend++ }; val shown = show(page, screen)
            fun see(name: String) { shown.play(260); wrong += shown.look("${which}_$name", page) }
            fun press(words: String) = shown.words(words).let { (x, y) -> shown.tap(x, y); shown.play(200) }
            see("1"); press("I already have an ID file"); see("1_wrong")
            host.typed = wide; host.says = NameAnswer.TAKEN; press("Type a name"); see("1_taken"); assertFalse("no way on with a name that somebody has", shown.said("Continue"))
            host.says = NameAnswer.FREE; press("@$wide"); see("1_named"); assertTrue(shown.said("@$wide is free.")); press("Continue"); see("2")
            assertFalse("the way on isn't there yet", shown.said("Continue")); press("Save the file"); see("2_saved"); assertFalse("a tick that isn't there says nothing", shown.said("No")); press("I have a backup"); see("2_ticked")
            assertTrue(page.back()); shown.play(200); assertTrue("one step back, nothing is lost", shown.said("Pick your @name")); press("Continue"); press("Continue"); see("3")
            closed = 0; press("Add a friend"); assertEquals("the page is over, and the next one opens", 1 to 1, closed to friend)
        }
        val broken = AccountPage(around(), AccountFlow(Host(saves = false))) {}; val shown = show(broken, Screen.SQUARE)
        for (words in listOf("Type a name", "Continue", "Save the file")) shown.words(words).let { (x, y) -> shown.tap(x, y); shown.play(200) }
        wrong += shown.look("account_not_saved", broken)
        val other = AccountPage(around(), AccountFlow(Host("mika"), ParadoxId.create("the_last_keeper")), "Someone else is @the_last_keeper, or looks almost the same. That's why friends can't add you yet.") {}; wrong += show(other, Screen.PHONE).look("account_rename", other)
        assertEquals("", wrong.joinToString("\n"))
    }
}
