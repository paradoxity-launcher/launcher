// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.home.HomeButton
import com.paradox.launcher.home.HomeDo
import com.paradox.launcher.home.HomePage
import com.paradox.launcher.home.HomePages
import com.paradox.launcher.gpack.WholeFiles
import com.paradox.launcher.update.FeedClient
import com.paradox.launcher.model.AchievementItem
import com.paradox.launcher.model.Broken
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.GpackProfileKind
import com.paradox.launcher.model.LookSource
import com.paradox.launcher.model.MultiplayerInfo
import com.paradox.launcher.saves.CloudMark
import com.paradox.launcher.saves.CloudState
import com.paradox.launcher.skin.Word
import com.paradox.launcher.social.Being
import com.paradox.launcher.social.GameRef
import com.paradox.launcher.social.Invite
import com.paradox.launcher.social.Person
import com.paradox.launcher.social.Social
import com.paradox.launcher.update.UpdatePhase
import com.paradox.launcher.update.UpdateProgress
import com.paradox.launcher.update.UpdatesState
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every state a game can be in: its first button says what to do, the sentence over it says why. */
class HomePagesTest {
    private val game = GameEntry("g", "Lighthouse", "", "", "", "a", "b", "", "g.paradox", GpackProfileKind.LOSSLESS, 0, 432_013_312, 0, 0, 0, 0, "", "", 2026, 0, 0, false, false, 0, 0)
    private val remote = game.copy(remote = true, archivePath = null, entryLib = "", entrySymbol = "")

    private fun page(g: GameEntry, u: UpdatesState = UpdatesState(), disc: DiscBuild? = null, social: Social = Social()) =
        HomePages.of(ParadoxUiState(allGames = listOf(g), updates = u, discBuild = disc, social = social)).first()
    /** The big ones. The square one stands beside them. */
    private fun HomePage.says() = buttons.filter { it.cloud == null }.joinToString(" | ") { listOf(it.words, it.note).filter(String::isNotEmpty).joinToString(", ") }.replace('\u00a0', ' ')
    private fun HomePage.reason() = why?.let { "${it.first} ${it.then}".trim().replace('\u00a0', ' ') }

    @Test fun aGameThatCanBePlayed() {
        assertEquals("Play | Settings", page(game).says())
        val played = game.copy(playtimeMinutes = 125, lastPlayedEpochMs = 9, multiplayer = MultiplayerInfo(4, emptyList()),
            achievements = listOf(AchievementItem("a", "One", "", 5, unlockedAtMs = 1), AchievementItem("b", "Secret", "", 5, hidden = true), AchievementItem("c", "Light the lamp", "Reach the top.", 5)))
        val p = page(played, social = Social(true, listOf(Person("ann", "", Being.PLAYING, GameRef("g", "Lighthouse")), Person("bob", "", Being.PLAYING, GameRef("other", "Other")), Person("cat", "", Being.ONLINE))))
        assertEquals("Continue, 2 h 05 m | Play together, 1 playing | Achievements, 1 / 3 | Settings", p.says())
        // A hidden one is never told.
        assertEquals("Next: Light the lamp.", p.next?.first); assertEquals(2, p.next?.goal)
        assertTrue(p.ready); assertNull(p.why)
        assertEquals("Trophies", HomePages.of(ParadoxUiState(allGames = listOf(played))) { Word.TROPHIES }.first().buttons[2].words)
        assertEquals("a game for one player", "Play | Settings", page(game.copy(multiplayer = MultiplayerInfo(1, emptyList()))).says())
        assertEquals("under an hour", "Continue, 45 m | Settings", page(game.copy(playtimeMinutes = 45, lastPlayedEpochMs = 9)).says())
        assertEquals("under a minute", "Continue | Settings", page(game.copy(lastPlayedEpochMs = 9)).says())
    }

    @Test fun aGameThatIsNotReady() {
        fun of(p: HomePage) = p.says() to p.reason()
        assertEquals("it stopped before the first piece", "Download, 412 MB | Options" to "Not finished. No room.", of(page(remote, UpdatesState(troubles = mapOf("g" to "No room.")))))
        assertEquals("Resume download | Options" to "Paused. It goes on where it stopped.", of(page(remote, UpdatesState(resumable = setOf("g")))))
        assertEquals("Resume download | Options" to "Not finished. No connection.", of(page(remote, UpdatesState(resumable = setOf("g"), troubles = mapOf("g" to "No connection.")))))
        assertEquals("Pause | Options" to "Preparing.", of(page(remote, UpdatesState(running = "g"))))
        assertEquals("Waiting | Options" to "Another download goes first. This one follows by itself.", of(page(remote, UpdatesState(running = "x", waiting = listOf("g")))))
        val loading = UpdateProgress(UpdatePhase.DOWNLOADING, 173L shl 20, 412L shl 20, 8L shl 20)
        val p = page(remote, UpdatesState(running = "g", progress = loading))
        assertEquals("Pause, 41 % | Options" to "Downloading. 173 MB of 412 MB, 8 MB/\u2060s, 30 s", of(p))
        assertEquals(0.42f, p.buttons[0].part!!, 0.01f)
        assertEquals("a speed nobody knows", "Downloading. 173 MB of 412 MB", page(remote, UpdatesState(running = "g", progress = loading.copy(bytesPerSecond = 0))).reason())
        val last = page(remote, UpdatesState(running = "g", progress = UpdateProgress(UpdatePhase.FINISHING, 1, 1)))
        assertEquals("Installing | Options", last.says()); assertEquals(HomeDo.NOTHING, last.buttons[0].what)
        assertEquals("Add disc | Options" to "Almost ready. It needs your own disc image once: .iso, .rvz or .wbfs.", of(page(game.copy(requiresDisc = "{}"))))
        assertEquals("Stop, 45 % | Options" to "Reading your disc. It is read only once.", of(page(game.copy(requiresDisc = "{}"), disc = DiscBuild("g", "x", 45, 100))))
        assertEquals("Can't be played | Options" to "The game itself is missing. This file holds only its data.", of(page(game.copy(entryLib = "", entrySymbol = ""))))
        assertEquals("Can't be played | Options" to "It can't be started. This pack was changed after its publisher signed it.", of(page(game.copy(refusal = "this pack was changed after its publisher signed it"))))
        // Everything was in its file, and that one can't be started. Ours comes beside it and needs more, so the page says so before the download.
        val ours = FeedClient.parseCatalog(JSONObject("""{"format":1,"serial":3,"games":[{"id":"g","kind":"game","title":"T","version":"3","build":"cccccccccccccccccccc","size":49774740,"sha256":"00","pack":"a","index":"b","index_size":1,"index_sha256":"00","copy":"Islands 1.4"}]}"""))
        fun refused(g: GameEntry) = page(g, UpdatesState(available = UpdatesState.offers(ours, listOf(g.copy(archivePath = "g.paradox")))))
        assertEquals("Get the original, 47 MB | Options" to "It can't be started. This pack is not signed by this launcher's publisher. The original uses the game in this file.",
            of(refused(game.copy(refusal = "this pack is not signed by this launcher's publisher"))))
        assertEquals("Get the original, 47 MB | Options", of(refused(game.copy(refusal = WholeFiles.REFUSAL, broken = Broken.GAME))).first)
        assertEquals("Get it again, 47 MB | Options", of(refused(game.copy(refusal = WholeFiles.REFUSAL, broken = Broken.GAME, requiresCopy = """{"title":"Islands 1.4"}"""))).first)
        assertTrue("one that runs is left alone", refused(game).ready)
        assertFalse(p.ready); assertEquals("two buttons and a sentence", 3, p.lines)
        // A file that was read to its end and is damaged: the page asks for exactly that one.
        assertEquals("Add your copy | Options" to "Your copy is damaged. Copy it onto this device again.", of(page(game.copy(requiresCopy = """{"title":"Islands 1.4"}""", dataPackPath = "x", broken = Broken.DATA))))
        assertEquals("Add disc | Options" to "Its data is damaged. It is made from your disc image once more.", of(page(game.copy(requiresDisc = "{}", dataPackPath = "x", broken = Broken.DATA))))
        // Data that came along from another device: not "Play" and then a refusal.
        assertEquals("Add disc | Options" to "Its data isn't from this device. Add your disc image here, too.", of(page(game.copy(requiresDisc = "{}", dataPackPath = "x", discUnsure = true))))
        assertEquals("Can't be played | Options" to "It can't be started. Its file is damaged, so get it again.", of(page(game.copy(refusal = WholeFiles.REFUSAL, broken = Broken.GAME))))
    }

    /** Nobody downloads something and only then hears that they need a disc or a copy from a PC. */
    @Test fun whatElseItNeeds() {
        fun why(g: GameEntry) = HomePages.why(g, ParadoxUiState())?.then
        assertEquals("", why(remote))
        assertEquals("It also needs your own disc image, once.", why(remote.copy(requiresDisc = """{"id":"RB9E52"}""")))
        val craft = remote.copy(requiresCopy = """{"title":"Islands 1.4"}""")
        assertEquals("It also needs your own Islands 1.4 from a PC, once.", why(craft))
        assertTrue("it can be downloaded first", !craft.needsCopy && craft.copy(remote = false).needsCopy)
    }

    /** The cloud under the last option, and the sentence that says what it means. */
    @Test fun theCloud() {
        fun of(g: GameEntry, s: CloudState?) = HomePages.of(ParadoxUiState(allGames = listOf(g), cloud = if (s == null) emptyMap() else mapOf("g" to s))).first()
        fun HomePage.cloud() = buttons.last().let { "${it.what} ${it.cloud}: ${it.line?.first} ${it.line?.then}".trim() }
        assertEquals("CLOUD NOTHING: Nothing saved yet.", of(game, null).cloud())
        assertEquals("CLOUD WAITS: Not in the cloud yet. It goes up by itself when there is a connection.", of(game, CloudState(CloudMark.WAITS)).cloud())
        assertEquals("CLOUD HERE: Saved on this device. The cloud isn't open yet.", of(game, CloudState(CloudMark.HERE, why = "The cloud isn't open yet.")).cloud())
        assertEquals("CLOUD ASKS: There are two different saves. Choose the one you go on with.", of(game, CloudState(CloudMark.ASKS)).cloud())
        assertTrue(of(game, CloudState(CloudMark.SAVED, 1_798_000_000_000)).cloud().startsWith("CLOUD SAVED: Saved in the cloud. Dec"))
        assertEquals("it takes no room from the logo", 2, of(game, CloudState(CloudMark.SAVED)).lines)
        assertTrue("a game whose worlds are too big has none", of(game.copy(cloud = "off"), CloudState(CloudMark.HERE)).buttons.none { it.what == HomeDo.CLOUD })
        assertTrue("nor has one that isn't ready", of(remote, null).buttons.none { it.what == HomeDo.CLOUD })
    }

    @Test fun anUpdateNeverKeepsAGameFromBeingPlayed() =
        assertEquals("Play | Settings", page(game, UpdatesState(running = "g", progress = UpdateProgress(UpdatePhase.DOWNLOADING, 1, 2))).says())

    @Test fun theRow() {
        fun g(id: String, title: String, at: Long = 0, away: Boolean = false) = game.copy(id = id, title = title, lastPlayedEpochMs = at, remote = away)
        val all = listOf(g("a", "Zebra"), g("b", "apple"), g("c", "Old", 10), g("d", "New", 20), g("e", "Never chosen", away = true), g("f", "On its way", away = true))
        assertEquals("the player's own first, then what the games list has besides", listOf("d", "c", "b", "f", "a", "e", HomePage.OWN), HomePages.of(ParadoxUiState(allGames = all, updates = UpdatesState(running = "f"))).map { it.id })
        val broken = listOf(g("x", "A changed copy").copy(refusal = "this pack was changed"), g("y", "Its data only").copy(entryLib = "", entrySymbol = ""), g("z", "It ran yesterday", 5).copy(refusal = "this pack was changed"))
        assertEquals("what can't be played is never the first thing somebody sees", listOf("d", "c", "z", "b", "a", "x", "y", "e", "f", HomePage.OWN), HomePages.of(ParadoxUiState(allGames = broken + all)).map { it.id })
    }

    @Test fun aGameWithItsOwnLookIsTheBetterFirstSight() {
        fun g(id: String, title: String, vararg look: LookSource) = game.copy(id = id, title = title, looks = look.toList())
        val all = listOf(g("a", "A test program"), g("z", "Zoo", LookSource("z.paradox", "1")), g("b", "Played", ).copy(lastPlayedEpochMs = 5), g("x", "Changed", LookSource("x.paradox", "1")).copy(refusal = "it was changed"))
        val pages = HomePages.of(ParadoxUiState(allGames = all))
        assertEquals(listOf("b", "z", "a", "x", HomePage.OWN), pages.map { it.id })
        assertEquals("a changed copy never dresses up", listOf(true, true, true, false, false), pages.map { it.dressed })
        assertTrue("only its data is there", page(game.copy(entryLib = "", entrySymbol = "", looks = listOf(LookSource("app:g", "1")))).dressed)
        assertTrue("on its way, and dressed already", page(remote.copy(looks = listOf(LookSource("app:g", "1"))), UpdatesState(running = "g")).let { it.dressed && !it.ready })
    }

    /** No game at all: the ones the app has a look for stand in the row and say that they aren't here. With the first game they go. */
    @Test fun theFirstStart() {
        fun g(id: String, title: String) = remote.copy(id = id, title = title, looks = listOf(LookSource("app:$id", "b")))
        val first = ParadoxUiState(showcase = listOf(g("tower", "The Tower"), g("ship", "The Ship")))
        assertEquals(listOf("tower", "ship", HomePage.OWN), HomePages.of(first).map { it.id })
        val p = HomePages.of(first).first()
        assertEquals("Add a game | Friends | Settings", p.says()); assertEquals("Not on this device yet.", p.reason())
        assertTrue(p.dressed); assertFalse(p.here); assertEquals("b", p.build)
        val shut = HomePages.of(first.copy(storageMissing = true)).first()
        assertEquals("Allow file access | Add a game | Settings", shut.says()); assertEquals("Paradox can't see your games yet.", shut.reason())
        val offered = HomePages.of(first.copy(allGames = listOf(g("tower", "The Tower"))))
        assertEquals("the games list has one of them", "Download, 412 MB | Options", offered[0].says()); assertTrue(offered[0].dressed && offered[0].here); assertFalse(offered[1].here)
        assertEquals("one game is enough", listOf("g", HomePage.OWN), HomePages.of(first.copy(allGames = listOf(game))).map { it.id })
        assertEquals("one on its way isn't here yet", listOf("ship", "tower", HomePage.OWN), HomePages.of(first.copy(allGames = listOf(g("ship", "The Ship")), updates = UpdatesState(running = "ship"))).map { it.id })
    }

    /** Worlds too big for the cloud: no cloud on the page, and the small copies on the device go on. */
    @Test fun oneThatNeverGoesToTheCloud() {
        val small = game.copy(cloud = """{"folder":"instance/cloud","each":"worlds","card":"world.json","off":true}""")
        assertTrue(small.cloudOff); assertEquals("instance/cloud", small.cloudIn?.folder)
        assertTrue(HomePages.of(ParadoxUiState(allGames = listOf(small))).first().buttons.none { it.cloud != null })
        assertTrue(game.copy(cloud = "off").cloudOff); assertFalse(game.copy(cloud = "instance/cloud").cloudOff); assertFalse(game.cloudOff)
        assertFalse(game.copy(cloud = """{"folder":"instance/cloud"}""").cloudOff)
    }

    /** A game that is only announced has a page like the others, stands behind them, and there is nothing to press on it. */
    @Test fun oneThatComesSoon() {
        val soon = remote.copy(id = "soon", title = "Aardvark", soon = true, synopsis = "")
        val st = ParadoxUiState(allGames = listOf(soon, remote.copy(id = "away", title = "Zebra"), game))
        val pages = HomePages.of(st)
        assertEquals(listOf("g", "away", "soon", HomePage.OWN), pages.map { it.id })
        assertEquals("Coming soon", pages[2].says()); assertEquals("We are still working on it. It shows up here by itself.", pages[2].reason())
        assertFalse(pages[2].here); assertEquals("All games, 1 | Friends | Add a game | Settings", pages.last().says())
        assertEquals("its own words go first", "Three days.", HomePages.of(ParadoxUiState(allGames = listOf(soon.copy(synopsis = "Three days."))))[0].reason())
        assertEquals("also before Paradox may use the folder: there is nothing to load", "Coming soon", HomePages.of(ParadoxUiState(allGames = listOf(soon), storageMissing = true))[0].says())
        val many = (1..9).map { remote.copy(id = "g$it", title = "Game $it") }
        assertEquals("the row stays short", 6 + 1, HomePages.of(ParadoxUiState(allGames = many)).size)
    }

    @Test fun theLaunchersOwnPage() {
        fun own(st: ParadoxUiState) = HomePages.of(st).last()
        val one = ParadoxUiState(allGames = listOf(game))
        assertEquals("All games, 1 | Friends | Add a game | Settings", own(one).says())
        assertEquals("Friends, 2", own(one.copy(social = Social(true, requests = listOf(Person("a", "")), invites = listOf(Invite("b", GameRef("g", "G"), 0))))).buttons[1].let { "${it.words}, ${it.note}" })
        val none = own(ParadoxUiState())
        assertEquals("Add a game | Friends | Settings", none.says()); assertEquals("No games yet.", none.next?.first)
        assertEquals("Allow file access | Add a game | Friends | Settings", own(ParadoxUiState(storageMissing = true)).says())
        assertEquals(HomeButton(HomeDo.ACCESS, "Allow file access"), own(one.copy(storageMissing = true)).buttons[0])
    }
}
