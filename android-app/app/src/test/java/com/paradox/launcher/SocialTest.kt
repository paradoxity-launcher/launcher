// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.account.NameAnswer
import android.view.KeyEvent
import com.paradox.launcher.account.AccountButton
import com.paradox.launcher.account.AccountFlow
import com.paradox.launcher.account.AccountHost
import com.paradox.launcher.account.AccountStep
import com.paradox.launcher.account.AccountStore
import com.paradox.launcher.account.NameRules
import com.paradox.launcher.account.ParadoxId
import com.paradox.launcher.audio.Sfx
import com.paradox.launcher.audio.UiSounds
import com.paradox.launcher.ingame.Control
import com.paradox.launcher.ingame.PlayersController
import com.paradox.launcher.ingame.Table
import com.paradox.launcher.input.Layers
import com.paradox.launcher.keyboard.TextRequest
import com.paradox.launcher.runner.PadPlayers
import com.paradox.launcher.sheet.SheetController
import com.paradox.launcher.social.Being
import com.paradox.launcher.social.Invite
import com.paradox.launcher.social.YesOnce
import com.paradox.launcher.social.GameRef
import com.paradox.launcher.social.MultiplayerController
import com.paradox.launcher.social.MultiplayerHost
import com.paradox.launcher.social.NetAddress
import com.paradox.launcher.social.NetNames
import com.paradox.launcher.social.NetPlayer
import com.paradox.launcher.social.NetTrouble
import com.paradox.launcher.social.NetworkService
import com.paradox.launcher.social.NoNetwork
import com.paradox.launcher.social.ParadoxNetwork
import com.paradox.launcher.social.Social
import com.paradox.launcher.update.Behind
import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SocialTest {
    private object Quiet : UiSounds {
        override fun play(sfx: Sfx) = Unit
        override fun playNavigate() = Unit
        override fun playConfirm() = Unit
        override fun playBack() = Unit
        override fun playToggle(on: Boolean) = Unit
    }
    private val a = KeyEvent.KEYCODE_BUTTON_A
    private val b = KeyEvent.KEYCODE_BUTTON_B
    private val down = KeyEvent.KEYCODE_DPAD_DOWN

    // ---- names -------------------------------------------------------------------------------

    @Test fun namesThatAreFine() {
        for (n in listOf("Paradox", "mika", "zed_99", "Cassandra", "Nigeria", "as_it_is", "grape", "peacock", "therapist", "Hancock", "Nazir", "Essex", "class_1", "x_x_1"))
            assertNull(n, NameRules.problem(n))
    }

    @Test fun namesThatAreNot() {
        for (n in listOf("", "ab", "a".repeat(17), "a b c", "mail@x.y", "émile", "___", "a-b-c")) assertNotNull(n, NameRules.problem(n))
        // Written backwards here on purpose: a list of rude words helps nobody who reads this file.
        for (n in listOf("tihs", "T1hs", "ttiihhss", "kcuf_uoy", "k_c_u_f", "toidi_eht", "ssa_gib", "red1ots_n0r0m")) assertEquals(n, "That name is not allowed.", NameRules.problem(n.reversed()))
    }

    // ---- the ID file -------------------------------------------------------------------------

    @Test fun theFileBringsTheSameAccountBack() {
        val id = ParadoxId.create("Paradox")
        val back = ParadoxId.of(id.toFile())!!
        assertEquals("Paradox", back.name)
        assertEquals(id.publicKey, back.publicKey)
        val msg = "hello".toByteArray()
        assertTrue(ParadoxId.verify(Base64.getDecoder().decode(id.publicKey), msg, back.sign(msg)))
        assertFalse(ParadoxId.verify(Base64.getDecoder().decode(ParadoxId.create("other").publicKey), msg, back.sign(msg)))
        assertEquals("Paradox.paradox-id", id.fileName)
        assertFalse("the secret must not show up in a log", id.toString().contains(id.toFile().substringAfter("\"key\":\"").take(20)))
    }

    @Test fun damagedOrOtherFilesAreRefused() {
        val text = ParadoxId.create("mika").toFile()
        val other = ParadoxId.create("mika").toFile()
        for (bad in listOf("", "hello", "{}", text.dropLast(30), text.replace("mika", "luna"), text.replaceFirst(Regex("\"key\":\"[^\"]*\""), Regex("\"key\":\"[^\"]*\"").find(other)!!.value)))
            assertNull(ParadoxId.of(bad))
    }

    @Test fun theStoreKeepsAndForgets() {
        val dir = java.nio.file.Files.createTempDirectory("id").toFile()
        try {
            val s = AccountStore(dir)
            assertNull(s.load())
            assertTrue(s.save(ParadoxId.create("mika")))
            assertEquals("mika", AccountStore(dir).load()!!.name)
            s.remove()
            assertNull(s.load())
        } finally { dir.deleteRecursively() }
    }

    // ---- a new account -----------------------------------------------------------------------

    private inner class Host : AccountHost {
        var typed: String? = null
        var saveWorks = true
        var room = true
        var file: String? = null
        var done: ParadoxId? = null
        val saved = mutableListOf<ParadoxId>()
        override fun type(request: TextRequest, result: (String?) -> Unit) = result(typed)
        override fun saveFile(id: ParadoxId, done: (Boolean) -> Unit) { if (saveWorks) saved += id; done(saveWorks) }
        override fun openFile(done: (String?) -> Unit) = done(file)
        override fun ready(id: ParadoxId): Boolean { if (room) done = id; return room }
        /** What the network says. Null: it hasn't answered yet, and [later] answers. */
        var says: NameAnswer? = NameAnswer.FREE
        val later = ArrayList<(NameAnswer) -> Unit>()
        override fun free(name: String, done: (NameAnswer) -> Unit) { says?.let(done) ?: run { later += done } }
        /** What the network says when the account is to be called differently. */
        var moves = NameAnswer.FREE; val moved = ArrayList<String>()
        override fun rename(to: ParadoxId, done: (NameAnswer) -> Unit) { moved += to.name; done(moves) }
    }

    @Test fun noAccountWithoutTheSavedFileAndTheTick() {
        val host = Host(); val f = AccountFlow(host); val chosen = ArrayList<AccountButton>(); f.next = { chosen += it }
        f.press(AccountButton.CONTINUE); assertEquals("there is no name yet", AccountStep.NAME, f.state.step)
        host.typed = "mika"; f.press(AccountButton.NAME); assertEquals("the way on is chosen by itself", AccountButton.CONTINUE, chosen.last())
        f.press(AccountButton.CONTINUE); assertEquals(AccountStep.SAVE, f.state.step)
        assertEquals("no way around it", listOf(AccountButton.SAVE_FILE), f.state.buttons)
        f.press(AccountButton.CONTINUE); f.press(AccountButton.TICK); f.press(AccountButton.CONTINUE); assertNull(host.done)
        host.saveWorks = false; f.press(AccountButton.SAVE_FILE); assertFalse(f.state.saved); assertEquals(AccountFlow.NOT_SAVED, f.state.problem)
        host.saveWorks = true; f.press(AccountButton.SAVE_FILE); assertEquals("" to AccountButton.TICK, f.state.problem to chosen.last())
        f.press(AccountButton.CONTINUE); assertNull("not ticked yet", host.done)
        f.press(AccountButton.TICK); f.press(AccountButton.TICK); f.press(AccountButton.CONTINUE); assertNull("ticked and unticked", host.done)
        f.press(AccountButton.TICK)
        host.room = false; f.press(AccountButton.CONTINUE); assertEquals("nothing pretends to have worked", AccountStep.SAVE to AccountFlow.FULL, f.state.step to f.state.problem)
        host.room = true; f.press(AccountButton.CONTINUE)
        assertEquals(host.saved.last().publicKey, host.done!!.publicKey); assertEquals(AccountStep.DONE to listOf(AccountButton.DONE, AccountButton.FRIEND), f.state.step to f.state.buttons)
        assertFalse("there is no way back from here", f.back())
    }

    /** The server's own list, `names.rs`. A name it turns away must not get as far as a saved file. */
    @Test fun aNameThatIsKeptBackIsSaidAtOnce() {
        for (n in listOf("Paradox", "P4RADOX", "para_dox", "Paradox_Team", "parradox", "4dmin", "M0d", "he1p", "TheParadox", "Mika_Official", "mikaofficial", "admin_mika", "Mika_Mod", "real_staff")) { assertNull(n, NameRules.problem(n)); assertTrue(n, NameRules.taking(n)!!.startsWith("That name is kept back")) }
        for (n in listOf("mika", "Nova", "modest", "the_last_keeper", "supporter", "pablo")) assertNull(n, NameRules.taking(n))
        val asked = ArrayList<TextRequest>(); val f = AccountFlow(object : AccountHost by Host() { override fun type(request: TextRequest, result: (String?) -> Unit) { asked += request } })
        f.press(AccountButton.NAME); assertNotNull("the keyboard says it", asked.single().check("paradox"))
        assertNull("a friend may have one", NameRules.problem("paradox"))
    }

    /**: "people cant impose as other people make sure of it.. u could tell them of whats not available if it matches one in the server". */
    @Test fun aNameSomebodyHasIsSaidBeforeAFileIsSaved() {
        val host = Host(); val f = AccountFlow(host); val chosen = ArrayList<AccountButton>(); f.next = { chosen += it }
        host.typed = "mika"
        for ((a, words) in listOf(NameAnswer.TAKEN to AccountFlow.TAKEN, NameAnswer.KEPT to AccountFlow.KEPT, NameAnswer.REFUSED to AccountFlow.REFUSED)) {
            host.says = a; f.press(AccountButton.NAME)
            assertEquals(words, f.state.problem); assertEquals("another name is all there is", AccountButton.NAME, chosen.last()); assertFalse(AccountButton.CONTINUE in f.state.buttons)
            f.press(AccountButton.CONTINUE); assertEquals(AccountStep.NAME, f.state.step)
        }
        // While it is being looked up there is no way on, and an answer about the name before is too late.
        host.says = null; f.press(AccountButton.NAME); assertTrue(f.state.looks); assertFalse(AccountButton.CONTINUE in f.state.buttons)
        host.typed = "luna"; f.press(AccountButton.NAME); host.later[0](NameAnswer.FREE); assertTrue("that was for mika", f.state.looks)
        host.later[1](NameAnswer.FREE); assertEquals(NameAnswer.FREE to false, f.state.answer to f.state.looks); assertEquals(AccountButton.CONTINUE, chosen.last())
        // Without a network nobody is held up.
        host.says = NameAnswer.UNKNOWN; host.typed = "nova"; f.press(AccountButton.NAME); f.press(AccountButton.CONTINUE); assertEquals(AccountStep.SAVE, f.state.step)
    }

    /** "There is no connection" isn't the reason when the network turned the player away. */
    @Test fun theCloudNamesTheRealReason() {
        fun says(t: NetTrouble, open: Boolean = false) = Social(open = open, trouble = t).noCloud("paradox")
        assertEquals("The cloud needs another name: @paradox is kept back.", says(NetTrouble.NAME_KEPT))
        for (t in listOf(NetTrouble.NAME_TAKEN, NetTrouble.NAME_REFUSED, NetTrouble.BANNED, NetTrouble.UPDATE_FIRST)) { assertNotNull(t.name, says(t)); assertNull(says(t, open = true)) }
        for (t in listOf(NetTrouble.CONNECTING, NetTrouble.NO_CONNECTION, NetTrouble.CLOSED, NetTrouble.NO_ACCOUNT)) assertNull("waiting solves it, or somebody else says it: $t", says(t))
    }

    @Test fun anotherNameNeedsAnotherFile() {
        val host = Host(); val f = AccountFlow(host)
        host.typed = "mika"; f.press(AccountButton.NAME); f.press(AccountButton.CONTINUE); f.press(AccountButton.SAVE_FILE)
        assertTrue(f.back()); assertEquals(AccountStep.NAME, f.state.step)
        f.press(AccountButton.CONTINUE); assertTrue("the same name: the file still counts", f.state.saved); f.press(AccountButton.TICK); f.back(); f.press(AccountButton.CONTINUE); assertTrue("and so does the tick", f.state.ticked); f.back()
        host.typed = "luna"; f.press(AccountButton.NAME); f.press(AccountButton.CONTINUE); assertFalse(f.state.saved || f.state.ticked)
        assertFalse(AccountFlow(host).back())
    }

    @Test fun anotherNameForTheSameAccount() {
        val host = Host(); val mine = ParadoxId.create("mika"); val f = AccountFlow(host, mine)
        assertEquals("the network refused that one, so there is no way on with it", "mika" to listOf(AccountButton.NAME), f.state.name to f.state.buttons)
        host.typed = "luna"; f.press(AccountButton.NAME); for (b in listOf(AccountButton.CONTINUE, AccountButton.SAVE_FILE, AccountButton.TICK, AccountButton.CONTINUE)) f.press(b)
        assertEquals("the key stays", "luna" to mine.publicKey, host.done!!.name to host.done!!.publicKey); assertEquals("they wanted to play with somebody", listOf(AccountButton.DONE, AccountButton.FRIEND), f.state.buttons)
        assertEquals("the network moved it once, friends and all", listOf("luna"), host.moved)
    }

    /** There is no new file before the network agreed: with one of its own making a player would stand there without their friends. */
    @Test fun aNewNameNeedsTheNetwork() {
        val host = Host(); val mine = ParadoxId.create("mika"); val f = AccountFlow(host, mine); host.typed = "luna"
        for ((a, words) in listOf(NameAnswer.UNKNOWN to AccountFlow.OFFLINE, NameAnswer.LATER to AccountFlow.OFTEN, NameAnswer.TAKEN to AccountFlow.TAKEN, NameAnswer.KEPT to AccountFlow.KEPT)) {
            host.moves = a; f.press(AccountButton.NAME); f.press(AccountButton.CONTINUE)
            assertEquals(words, f.state.problem); assertEquals(AccountStep.NAME, f.state.step); assertNull("still who they were", host.done)
        }
        host.moves = NameAnswer.FREE; f.press(AccountButton.NAME); f.press(AccountButton.CONTINUE); assertEquals(AccountStep.SAVE, f.state.step)
        // Back, and on with the same name: it doesn't move twice.
        val n = host.moved.size; f.back(); f.press(AccountButton.CONTINUE); assertEquals(AccountStep.SAVE to n, f.state.step to host.moved.size)
    }

    @Test fun comingBackWithAFile() {
        val host = Host(); val f = AccountFlow(host); var found: ParadoxId? = null; f.found = { found = it }
        f.press(AccountButton.HAVE_FILE); assertEquals("nothing was chosen, so nothing is wrong", "", f.state.problem)
        host.file = "nonsense"; f.press(AccountButton.HAVE_FILE); assertEquals(AccountFlow.NO_FILE, f.state.problem); assertNull(found)
        host.file = ParadoxId.create("mika").toFile(); f.press(AccountButton.HAVE_FILE)
        assertEquals("mika", host.done!!.name); assertEquals("mika", found!!.name)
    }

    // ---- friends -----------------------------------------------------------------------------

    private var clock = 1000L
    private val layers = Layers()
    private val sheets = SheetController(Quiet, layers) { clock }
    private val said = mutableListOf<String>()
    private var net: NetworkService = TestNetwork(listOf(GameRef("a", "Game A"), GameRef("b", "Game B"))) { clock }
    private val host = object : MultiplayerHost {
        override val name = "Paradox"
        override var here: GameRef? = GameRef("a", "Game A")
        override var running: GameRef? = null
        override var with = ""
        var started: String? = null
        var typed: String? = null
        var asked: TextRequest? = null
        override fun type(request: TextRequest, result: (String?) -> Unit) { asked = request; result(typed) }
        override fun say(text: String) { said += text }
        override fun progress(game: String) = if (game == "a") "12 of 40" else ""
        override fun start(game: GameRef, with: String) { started = game.id }
        var late: Behind? = null
        var updated: Behind? = null
        override fun behind(game: String) = late
        override fun updater(what: Behind): () -> Unit = { updated = what }
    }
    private val f = MultiplayerController({ net }, null, sheets, Quiet, CoroutineScope(Dispatchers.Unconfined), host)

    private fun pick(id: String) { clock += 500; sheets.tap(sheets.top!!.rows.indexOfFirst { it.id == id }.also { assertTrue(id, it >= 0) }) }
    private fun has(id: String) = sheets.top!!.rows.any { it.id == id }
    private val made get() = net as TestNetwork
    private fun mika(being: Being, game: GameRef? = null) = made.change { s -> s.copy(friends = s.friends.map { if (it.name == "mika") it.copy(being = being, game = game, places = if (being == Being.PLAYING) 2 else 0, party = emptyList()) else it }) }

    /** An invite is a question with a yes and a no, whatever the friend does at that moment. */
    @Test fun anInviteIsTakenOrRefused() {
        made.change { it.copy(takes = true) }
        f.person("mika")
        assertEquals(listOf("come", "notnow"), sheets.top!!.rows.take(2).map { it.id }); assertFalse("one yes, not two", has("join"))
        sheets.press(a); assertEquals("a double press says nothing", emptyList<String>(), made.came)
        clock += 500; sheets.press(a)
        assertEquals(listOf("mika"), made.came); assertEquals("a", host.started); assertFalse("no second question: nothing closes", layers.any)
        // Said yes: the way back is there until they sit together.
        f.person("mika"); assertFalse(has("come")); assertFalse(has("join")); pick("notnow"); assertFalse(net.state.value.goesTo("mika"))
        // In the launcher, offline for a moment, or still in another game.
        for ((being, game, says) in listOf(Triple(Being.ONLINE, null, "The game starts for both of you."), Triple(Being.OFFLINE, null, "The game starts for both of you."),
            Triple(Being.PLAYING, GameRef("b", "Game B"), "@mika is still in another game. You wait for them."), Triple(Being.PLAYING, GameRef("a", "Game A"), "You play in @mika's game."))) {
            host.started = null; made.came.clear(); mika(being, game); made.change { it.copy(invites = listOf(Invite("mika", GameRef("a", "Game A"), clock)), going = emptySet()) }
            f.person("mika"); val row = sheets.top!!.rows.first { it.id == "come" }
            assertEquals(says, row.text); assertTrue(row.enabled); assertFalse("no inviting back in its place", has("invite:mika"))
            pick("come"); assertEquals(listOf("mika"), made.came); assertEquals("a", host.started)
        }
        host.started = null; made.change { it.copy(invites = listOf(Invite("mika", GameRef("a", "Game A"), clock)), going = emptySet()) }
        f.person("mika"); pick("notnow"); assertNull(net.state.value.inviteOf("mika")); assertNull(host.started)
    }

    /** A running game would close for it: that is asked first, with Stay here selected. */
    @Test fun aYesNeverClosesAGameUnasked() {
        made.change { it.copy(takes = true) }; host.running = GameRef("z", "Zebra")
        f.person("mika"); pick("come")
        assertEquals("Join @mika?", sheets.top!!.title); assertTrue(sheets.top!!.text.startsWith("Zebra will close")); assertEquals(0, sheets.state.value.last().focus)
        assertEquals(emptyList<String>(), made.came)
        pick("join"); assertEquals(listOf("mika"), made.came); assertEquals("a", host.started)
    }

    /** A network from before that can only let somebody into a game that runs. */
    @Test fun withAnOldNetworkAnInviteWaitsForTheGame() {
        f.person("mika"); assertTrue(sheets.top!!.rows.first { it.id == "come" }.enabled); pick("come")
        assertEquals("asked the old way", emptyList<String>(), made.came); assertEquals(listOf("Nobody is really there."), said)
        mika(Being.ONLINE); f.person("mika"); assertFalse(sheets.top!!.rows.first { it.id == "come" }.enabled); assertTrue(has("notnow"))
    }

    @Test fun anInviteCanBeTakenBack() {
        made.change { it.copy(takes = true, invited = setOf("rook")) }
        f.person("rook"); assertFalse(has("invite:rook")); pick("back:rook")
        assertFalse("rook" in net.state.value.invited); assertEquals("Your invite to @rook is taken back.", said.last())
        made.change { it.copy(coming = listOf(Invite("juno", GameRef("a", "Game A"), 1))) }
        assertEquals("On the way to Game A", f.about(net.state.value.person("juno")!!))
    }

    /** The same yes comes again with every connection. It starts the game once. */
    @Test fun aYesStartsTheGameOnce() {
        val y = YesOnce(); val i = Invite("mika", GameRef("a", "Game A"), 100_000)
        assertEquals(i, y.new(listOf(i))); assertNull(y.new(listOf(i))); assertNull(y.new(emptyList())); assertNull("counted anew", y.new(listOf(i.copy(atMs = 101_400))))
        val next = i.copy(atMs = 160_000); assertEquals("they said yes to another invite", next, y.new(listOf(next)))
        assertEquals("one game starts, not two", "rook", y.new(listOf(Invite("rook", i.game, 200_000), Invite("zed", i.game, 200_000)))!!.from); assertNull(y.new(listOf(Invite("zed", i.game, 200_000))))
    }

    /** Without an invite: the plain way into a friend's game. */
    private fun uninvited() = made.change { it.copy(invites = emptyList()) }

    @Test fun joiningAlwaysAsksAndADoublePressStays() {
        uninvited(); f.person("mika")
        assertEquals("@mika", sheets.top!!.title)
        sheets.press(a)                                 // the second half of a double press
        assertEquals("too early", "@mika", sheets.top!!.title)
        clock += 500; sheets.press(a)                   // Join game
        assertEquals("Join @mika?", sheets.top!!.title)
        assertEquals(0, sheets.state.value.last().focus)
        sheets.press(a); assertTrue("too early, still open", layers.any)
        clock += 500; sheets.press(a)                   // Stay here
        assertFalse(layers.any)
        assertEquals(emptyList<String>(), said)
        assertNull(host.started)
    }

    @Test fun theJoinQuestionNamesTheGameThatCloses() {
        uninvited(); host.running = GameRef("z", "Zebra"); f.person("mika"); pick("join")
        assertTrue(sheets.top!!.text.startsWith("Zebra will close"))
    }

    @Test fun whoSharesTheGameIsNotAskedInAgain() {
        f.person("mika"); pick("notnow")
        host.with = "mika"
        assertEquals("You play together", f.about(net.state.value.person("mika")!!))
        f.person("mika"); assertFalse(has("join")); assertFalse(has("invite:mika")); assertTrue(has("message"))
        sheets.closeAll(); host.with = "rook"; f.person("rook"); assertFalse(has("invite:rook"))
    }

    @Test fun whoIsNotTheNewestUpdatesFirst() {
        host.late = Behind("a", "Game A")
        f.person("mika"); assertFalse(sheets.top!!.rows.first { it.id == "come" }.enabled); assertTrue("no is always possible", sheets.top!!.rows.first { it.id == "notnow" }.enabled); assertTrue(has("update"))
        sheets.closeAll(); uninvited(); f.person("mika")
        fun row(id: String) = sheets.top!!.rows.first { it.id == id }
        assertFalse(row("join").enabled); assertEquals("Update Game A first.", row("join").text)
        pick("update"); assertEquals("a", host.updated!!.game)
        f.person("rook")
        assertFalse(row("invite:rook").enabled); assertEquals("Update Game A first.", row("invite:rook").text); assertTrue(has("update"))
        sheets.closeAll(); f.person("tarek"); assertFalse("nobody to play with, nothing to update for", has("update"))
        // Updated: everything works again.
        sheets.closeAll(); host.late = null; f.person("mika"); assertTrue(row("join").enabled); assertFalse(has("update"))
        assertNull(host.started)
    }

    @Test fun anOldVersionNeverConnects() {
        val asked = mutableListOf<NetAddress>()
        val scope = CoroutineScope(Dispatchers.Unconfined + kotlinx.coroutines.SupervisorJob())
        val n = ParadoxNetwork(scope, { null }, {}, { NetNames(emptyList()) }, { _, _ -> }, pipe = { asked += it; error("nobody there") })
        val to = NetAddress("127.0.0.1", 1, "ab".repeat(32)); val me = NetPlayer(ParadoxId.create("mika"), "", false)
        n.be(to, me, behind = true)
        assertEquals(NetTrouble.UPDATE_FIRST, n.state.value.trouble); assertFalse(n.state.value.open)
        Thread.sleep(150); assertTrue("it did not even try", asked.isEmpty())
        n.be(null, me, behind = true); assertEquals("without a network there is nothing to update for", NetTrouble.CLOSED, n.state.value.trouble)
        n.be(to, null, behind = true); assertEquals(NetTrouble.NO_ACCOUNT, n.state.value.trouble)
        n.be(to, me); for (i in 1..40) if (asked.isEmpty()) Thread.sleep(50)
        assertEquals("updated: it connects", listOf(to), asked.distinct())
        n.be(null, null); scope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
    }

    @Test fun aFullGroupCanNotBeJoined() {
        f.person("rook")
        assertFalse(has("join")); assertTrue(has("invite:rook"))
        pick("invite:rook"); f.person("rook")
        assertFalse("only once", sheets.top!!.rows.first { it.id == "invite:rook" }.enabled)
        sheets.closeAll(); host.here = null; f.person("rook"); assertFalse(has("invite:rook"))
    }

    @Test fun acceptDeclineBlockAndMessages() {
        f.person("luna")
        assertEquals(listOf("accept", "decline", "more"), sheets.top!!.rows.map { it.id })
        pick("accept")
        assertTrue(net.state.value.friends.any { it.name == "luna" })
        f.message("rook")
        clock += 500; sheets.press(a)
        assertEquals("Sent to @rook: Want to play?", said.last())
        f.more("rook"); sheets.press(down); sheets.press(a)
        assertNotNull("asked again", net.state.value.person("rook"))
        sheets.press(a)
        assertNull(net.state.value.person("rook"))
    }

    @Test fun aWindowAboutSomeoneWhoIsGoneCloses() {
        f.person("rook")
        kotlinx.coroutines.runBlocking { net.block("rook") }
        assertNull(sheets.top); sheets.press(a); assertFalse(layers.any)
    }

    // ---- an empty seat -----------------------------------------------------------------------

    private inner class Two : Table {
        val who = PadPlayers { _, _, _ -> }.also { it.players = 2; it.pad(1); it.pad(2) }
        override val seats = 2
        override fun controls() = listOf(Control(1, "Own", who.playerOf(1)), Control(2, "Xbox", who.playerOf(2)))
        override fun taken(player: Int) = who.taken(player)
        override fun give(control: Control, player: Int) = who.sit(control.id, player)
        override fun leave(player: Int) = who.leave(player)
    }

    /** An empty seat can ask a friend on another device, but only where a game can do that. */
    @Test fun aFriendCanBeAskedToAnEmptySeat() {
        val seats = PlayersController(Two(), { net.state.value.friends }, sheets, Quiet)
        MultiplayerController({ net }, seats, sheets, Quiet, CoroutineScope(Dispatchers.Unconfined), host)
        seats.tap(1); assertTrue(has("friend")); pick("friend"); pick("juno"); assertTrue("juno" in net.state.value.invited)
        host.here = null; seats.tap(1); assertFalse(has("friend"))
    }

    @Test fun aFriendsProfile() {
        f.person("mika"); pick("profile")
        val rows = sheets.top!!.rows.associateBy { it.id }
        assertEquals("@mika" to "Playing", sheets.top!!.let { it.title to it.text })
        assertEquals(listOf("38", "Good listener", "Game A"), listOf("done", "newest", "game").map { rows.getValue(it).value })
        assertEquals("what stands beside a game is the player's own", "You both have it. You have 12 of 40 there.", rows.getValue("game").text)
        assertEquals("another game both have", "You both have it.", rows.getValue("both:b").text)
        assertTrue("it is only to read", rows.values.all { it.info })
        sheets.closeAll(); f.person("sol"); pick("profile"); assertEquals("Last seen yesterday", sheets.top!!.text); assertEquals("Played last", sheets.top!!.rows.first { it.id == "game" }.label)
    }

    @Test fun invitingFromTheSeats() {
        f.inviting(); assertEquals("only who is there", listOf("mika", "rook", "juno"), sheets.top!!.rows.map { it.id })
        pick("juno"); f.inviting(); sheets.top!!.rows.first { it.id == "juno" }.let { assertEquals("Invited" to false, it.value to it.enabled) }
        sheets.closeAll(); host.late = Behind("a", "Game A"); f.inviting()
        assertEquals("the way to the update stands below", "update", sheets.top!!.rows.last().id); assertTrue(sheets.top!!.rows.dropLast(1).none { it.enabled })
        sheets.closeAll(); host.late = null; net = TestNetwork(emptyList()) { clock }; for (n in listOf("mika", "rook", "juno")) kotlinx.coroutines.runBlocking { net.unfriend(n) }
        f.inviting(); assertEquals(listOf("none", "add"), sheets.top!!.rows.map { it.id }); assertEquals("None of your friends is online.", sheets.top!!.rows[0].text)
    }

    @Test fun whoCanNotBeAskedToBeAFriend() {
        f.addFriend(); val check = host.asked!!.check
        assertEquals("That is you.", check("PARADOX")); assertEquals("Your friend already.", check("Mika")); assertNull(check("somebody"))
        assertNotNull("not a name at all", check("a b"))
    }

    @Test fun withoutANetworkNothingPretends() {
        net = NoNetwork()
        assertFalse(net.state.value.open)
        f.person("mika"); assertNull(sheets.top)
    }
}
