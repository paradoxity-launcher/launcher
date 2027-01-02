// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.social

import com.paradox.launcher.account.NameAnswer
import java.io.IOException
import com.paradox.launcher.account.ParadoxId
import com.paradox.launcher.saves.CloudShelf
import com.paradox.launcher.saves.NetShelf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/** A room for two, from [ParadoxNetwork.room]. [key] opens this phone's side of it at [at]. [near]: both are in one home, and this is their common secret for a way of their own. */
data class NetRoom(val with: String, val host: Boolean, val key: String, val at: NetAddress, val near: String = "") {
    /** Keys never get into a log. */
    override fun toString() = "NetRoom($with, host=$host, near=${near.isNotEmpty()})"
}

/** Who goes online. */
data class NetPlayer(val id: ParadoxId, val face: String, val hidden: Boolean)

/** What the phone knows about the codes that travel. The network never hears a name of a game. */
class NetNames(games: List<GameRef>, achievements: Map<String, List<Pair<String, String>>> = emptyMap()) {
    private val games = games.associateBy { gameCode(it.id) }
    private val done = achievements.flatMap { (g, all) -> all.map { (id, title) -> doneCode(g, id) to title } }.toMap()
    fun game(code: String): GameRef = games[code] ?: GameRef("", "another game")
    fun mine(code: String): GameRef? = games[code]
    fun achievement(code: String): String = done[code].orEmpty()

    companion object {
        fun gameCode(id: String) = hex(sha256("game\n$id".toByteArray())).take(16)
        fun buildCode(hash: String) = if (hash.isBlank()) "" else hex(sha256("build\n$hash".toByteArray())).take(16)
        fun doneCode(game: String, id: String) = hex(sha256("done\n$game\n$id".toByteArray())).take(16)
    }
}

/**
 * ParadoxNet. It is connected only while [be] says who and where, and only the launcher or
 * the game in front does that, so nothing runs in the background and no battery is spent there.
 */
class ParadoxNetwork(
    private val scope: CoroutineScope,
    /** Keeps the one piece of work a new account costs ([work]). */
    private val readWork: () -> String?, private val writeWork: (String) -> Unit,
    private val names: () -> NetNames,
    /** A friend sent one of the ready-made messages: their name, and the words. */
    private val said: (String, String) -> Unit,
    private val pipe: (NetAddress) -> NetPipe = ::NetPipe,
    private val now: () -> Long = System::currentTimeMillis,
    /** The account is called differently by now: it got another name on another device, and the file here is from before that. */
    private val called: (String) -> Unit = {},
    /** How long the first wait for a new connection is about. Every one after it takes twice as long. */
    private val beat: Long = 1_500
) : NetworkService {
    private data class Goal(val to: NetAddress, val me: NetPlayer)

    private val _state = MutableStateFlow(Social())
    override val state: StateFlow<Social> = _state
    private val goal = MutableStateFlow<Goal?>(null)
    @Volatile private var line: NetPipe? = null
    private val waiting = ConcurrentHashMap<Int, CompletableDeferred<JSONObject?>>()
    private val counter = AtomicInteger(1)
    private data class Playing(val game: String = "", val places: Int = 0, val build: String = "")
    private var playing = Playing()
    /** Whose game this one is a visit to. */
    private val visits = MutableStateFlow("")
    private var visiting by visits::value
    private val eyes = MutableStateFlow(0)
    /** The network told us about our seat since the last connection. */
    @Volatile private var seated = false
    /** The language of the server on the other end. */
    @Volatile private var knows = 0
    private val _waits = MutableStateFlow(false)
    /** This player said yes to an invite, and the friend's game isn't there yet. The seat is asked for as soon as it is. */
    val waits: StateFlow<Boolean> = _waits

    private val _room = MutableStateFlow<NetRoom?>(null)
    /** Who sits in the same game on another device. Kept while the connection is only broken. */
    val room: StateFlow<NetRoom?> = _room
    /** Where the other one's device can be reached inside this home. */
    @Volatile var theirs: List<String> = emptyList(); private set
    private val _refused = MutableStateFlow("")
    /** Why there is no seat beside the friend, in a sentence. Blank while it may still work. */
    val refused: StateFlow<String> = _refused
    private var done: Pair<Int, String> = 0 to ""

    init {
        scope.launch(Dispatchers.IO) {
            goal.collectLatest { g ->
                if (g != null) stay(g)
            }
        }
    }

    /** Goes online, or leaves when one of them is missing. [behind]: a newer version is out, and playing with others needs it. */
    fun be(to: NetAddress?, me: NetPlayer?, behind: Boolean = false) {
        val g = if (to != null && me != null && !behind) Goal(to, me) else null
        if (g == goal.value && g != null) return
        if (g == null) _state.value = Social(trouble = if (to == null) NetTrouble.CLOSED else if (me == null) NetTrouble.NO_ACCOUNT else NetTrouble.UPDATE_FIRST)
        else if (!_state.value.open) _state.value = Social(trouble = NetTrouble.CONNECTING)
        goal.value = g
    }

    /** What is played now, in which exact version, and how many could join. */
    fun play(game: String?, places: Int = 0, build: String = "") {
        val now = Playing(game?.let(NetNames::gameCode) ?: "", places, NetNames.buildCode(build))
        if (now == playing) return
        playing = now
        scope.launch { sayPlaying(); sit() }
    }

    /** One after the other: a seat is only given for the game the network already knows we play. */
    private val order = Mutex()

    private suspend fun sayPlaying() = order.withLock {
        val p = playing
        ask("play", "game" to p.game, "places" to p.places, "build" to p.build)
    }

    /** This game is a visit to [name]'s: sits down beside them, now and after every broken connection. */
    fun visit(name: String) {
        visiting = name
        seated = false
        _waits.value = false
        _refused.value = ""
        scope.launch { sit() }
    }

    private suspend fun sit() {
        val who = visiting
        val re = order.withLock {
            // Without a game yet, [play] comes back here as soon as there is one.
            if (who.isEmpty() || line == null || seated || playing.game.isEmpty()) return
            ask("sit", "who" to who)
        }
        when (re) {
            "ok", "" -> Unit
            "too_fast" -> { delay(4_000); sit() }
            "not_playing" -> if (visiting == who) { if (awaited(who)) _waits.value = true else _refused.value = sentence(re, who) }
            else -> if (visiting == who) { _waits.value = false; _refused.value = sentence(re, who) }
        }
    }

    /** The player took an invite of theirs. What the network knows about that comes with the first page of a connection. */
    private suspend fun awaited(who: String) = knows >= KNOWS_COME && withTimeoutOrNull(FIRST_PAGE_MS) { _state.first { it.open && it.goesTo(who) } } != null

    /** Something changed while the friend's game was still on its way: it is there now, or nobody comes any more. */
    private fun seatAgain() {
        val who = visiting
        if (!_waits.value || who.isEmpty() || seated) return
        val s = _state.value
        val there = s.person(who)?.let { it.being == Being.PLAYING && it.places > 1 && NetNames.gameCode(it.game?.id.orEmpty()) == playing.game } == true
        if (there) scope.launch { sit() }
        else if (!s.goesTo(who)) scope.launch {
            // The seat itself ends the invite too, and its news may still be on the way.
            delay(SETTLE_MS)
            if (_waits.value && !seated && visiting == who && !_state.value.goesTo(who)) { _waits.value = false; _refused.value = "@$who did not start the game." }
        }
    }

    /** Tells the other one in the room where this device is inside their common home. */
    fun near(at: List<String>) { scope.launch { ask("near", "at" to JSONArray(at)) } }

    /** Leaves the room, or sends the other one out of it. */
    fun stand() { scope.launch { leaveRoom() } }

    suspend fun leaveRoom() {
        val who = visiting
        val yes = _waits.value
        visiting = ""
        _room.value = null
        _waits.value = false
        // Whoever said yes and leaves before the other one was there says so.
        if (yes) ask("not_now", "who" to who) else ask("stand")
    }

    fun achievements(count: Int, newest: String) {
        if (done == count to newest) return
        done = count to newest
        scope.launch { ask("done", "count" to count, "newest" to newest) }
    }

    // ---- The connection ------------------------------------------------------------------------

    private suspend fun stay(g: Goal) {
        // collectLatest starts this on its own thread. Reading blocks, so without letting go once it
        // would never hear that the goal changed, and the player would stay online after leaving.
        yield()
        var fails = 0
        while (true) {
            val began = now()
            val refused = runCatching { once(g) }.getOrNull()
            currentCoroutineContext().ensureActive()
            if (refused != null) {
                _state.value = Social(trouble = refused.first, code = refused.second)
                // A kept name can be given to this key at any moment. Everything else changes only with the account.
                if (refused.first != NetTrouble.NAME_KEPT) return
                delay(KEPT_MS)
                continue
            }
            fails = if (now() - began > 60_000) 0 else fails + 1
            // A short gap isn't worth telling.
            if (fails > 1) _state.value = Social(trouble = NetTrouble.NO_CONNECTION)
            pause(fails)
        }
    }

    override fun looks(by: Int) = eyes.update { it + by }

    /**
     * Every wait is longer than the one before, so that a server which has trouble isn't flooded by everybody at once. But while somebody looks at their
     * friends, sits in a game with one or is on the way into it, the next try comes after a few seconds: their place is kept for a minute only.
     */
    private suspend fun pause(fails: Int) {
        val long = ((beat shl fails.coerceAtMost(8)).coerceAtMost(beat * 200) * Random.nextDouble(0.7, 1.3)).toLong()
        val soon = minOf(long, (beat * Random.nextDouble(2.2, 3.2)).toLong())
        delay(soon)
        withTimeoutOrNull(long - soon) { combine(eyes, _room, visits) { n, r, v -> n > 0 || r != null || v.isNotEmpty() }.first { it } }
    }

    /** One connection from start to end. Answers why the network doesn't want us, or throws when it was only lost. */
    private suspend fun once(g: Goal): Pair<NetTrouble, String> = coroutineScope {
        val p = pipe(g.to)
        val watch = launch { try { awaitCancellation() } finally { p.close() } }
        try {
            p.open()
            val hello = JSONObject(p.read())
            // A server that is behind is just about to renew itself: later.
            check(hello.getString("t") == "hello" && hello.getInt("v") >= LEAST)
            knows = hello.getInt("v")
            val nonce = hello.getString("nonce")
            val e = Base64.getEncoder()
            p.write(JSONObject().put("t", "enter").put("n", 1).put("name", g.me.id.name).put("key", g.me.id.publicKey)
                .put("sign", e.encodeToString(g.me.id.sign(proof(g.to.mark, nonce, g.me.id.name).toByteArray())))
                .put("work", work(g.me.id.publicKey)).put("face", g.me.face.lowercase()).put("hide", g.me.hidden).put("v", SPEAKS).toString())
            val first = JSONObject(p.read())
            when (val re = first.optString("re")) {
                "ok" -> first.optString("code").takeIf { nameOk(it) && it != g.me.id.name }?.let(called)
                "name_taken" -> return@coroutineScope NetTrouble.NAME_TAKEN to ""
                "name_not_allowed" -> return@coroutineScope NetTrouble.NAME_REFUSED to ""
                "name_kept" -> return@coroutineScope NetTrouble.NAME_KEPT to first.optString("code").take(24)
                "banned" -> return@coroutineScope NetTrouble.BANNED to first.optString("code").take(24)
                "update" -> return@coroutineScope NetTrouble.UPDATE_FIRST to ""
                else -> error(re)
            }
            line = p
            launch {
                seated = false
                if (playing.game.isNotEmpty()) sayPlaying()
                sit()
                // The network gives the seat back at once, or it is gone: away for too long.
                delay(1_500)
                if (!seated) _room.value = null
                if (done.first > 0) ask("done", "count" to done.first, "newest" to done.second)
                while (true) { delay(50_000); ask("ping") }
            }
            while (true) heard(JSONObject(p.read()))
            @Suppress("UNREACHABLE_CODE") error("")
        } finally {
            if (line === p) line = null
            waiting.values.forEach { it.complete(null) }
            waiting.clear()
            p.close()
            watch.cancel()
        }
    }

    private fun heard(o: JSONObject) {
        when (o.getString("t")) {
            "re" -> waiting.remove(o.getInt("n"))?.complete(o)
            "all" -> { _state.update { read(o, it, names(), now()).copy(takes = knows >= KNOWS_COME) }; seatAgain() }
            "room" -> {
                val with = o.getString("with").takeIf(::nameOk) ?: return
                val key = o.getString("key").takeIf(::keyOk) ?: return
                val host = o.getBoolean("host")
                // Left over from a visit that ended without a goodbye: this is somebody's own game now.
                if (!host && !with.equals(visiting, ignoreCase = true)) stand()
                else goal.value?.let {
                    seated = true; _waits.value = false
                    val r = NetRoom(with, host, key, it.to, o.optString("near").takeIf(::keyOk).orEmpty())
                    if (r.near != _room.value?.near) theirs = emptyList()
                    _room.value = r
                }
            }
            "near" -> theirs = o.optJSONArray("at").let { a -> List((a?.length() ?: 0).coerceAtMost(8)) { a!!.optString(it) } }.filter { it.length <= 64 }
            "alone" -> if (o.getString("with").equals(_room.value?.with, ignoreCase = true)) _room.value = null
            "said" -> {
                val from = o.getString("from").takeIf(::nameOk) ?: return
                ReadyMessage.entries.getOrNull(o.getInt("what"))?.let { said(from, it.text) }
            }
        }
    }

    /** The answer, or an empty text when there was none. */
    private suspend fun ask(what: String, vararg with: Pair<String, Any>): String = answer(what, *with)?.optString("re").orEmpty()

    private suspend fun answer(what: String, vararg with: Pair<String, Any>): JSONObject? = withContext(Dispatchers.IO) {
        val p = line ?: return@withContext null
        val n = counter.incrementAndGet()
        val answer = CompletableDeferred<JSONObject?>()
        waiting[n] = answer
        val sent = runCatching { p.write(JSONObject().put("t", what).put("n", n).apply { with.forEach { (k, v) -> put(k, v) } }.toString()) }.isSuccess
        val re = if (sent) withTimeoutOrNull(10_000) { answer.await() } else null
        waiting.remove(n)
        re
    }

    /** The account goes on under another name, with its friends and its saves. Only while it is online. */
    suspend fun rename(name: String): NameAnswer = nameAnswer(ask("rename", "name" to name))

    /** Asks whether somebody could take [name]. Without an account it is a connection of its own, and it says nothing about the player. */
    suspend fun free(to: NetAddress, name: String): NameAnswer = if (line != null && _state.value.open) nameAnswer(ask("free", "name" to name)) else withContext(Dispatchers.IO) {
        val p = pipe(to)
        withTimeoutOrNull(FREE_MS) {
            coroutineScope {
                val watch = launch { try { awaitCancellation() } finally { p.close() } }
                try {
                    p.open()
                    if (JSONObject(p.read()).getInt("v") < KNOWS_FREE) return@coroutineScope NameAnswer.UNKNOWN
                    p.write(JSONObject().put("t", "free").put("n", 1).put("name", name).toString())
                    nameAnswer(JSONObject(p.read()).optString("re"))
                } catch (e: IOException) { NameAnswer.UNKNOWN } catch (e: org.json.JSONException) { NameAnswer.UNKNOWN } finally { watch.cancel() }
            }
        } ?: NameAnswer.UNKNOWN
    }

    /** The player's own saves. A connection of its own, so that a big one never holds up an invite. Null: not now. */
    suspend fun shelf(): CloudShelf? = withContext(Dispatchers.IO) {
        val to = goal.value?.to ?: return@withContext null
        val ticket = answer("locker")?.takeIf { it.optString("re") == "ok" }?.optString("code")?.takeIf(::keyOk) ?: return@withContext null
        val p = pipe(to)
        runCatching { p.open(); p.locker(ticket); NetShelf(p) }.onFailure { p.close() }.getOrNull()
    }

    private suspend fun tell(name: String, ok: String, what: String, vararg with: Pair<String, Any>): String =
        when (val re = ask(what, "who" to name, *with)) { "ok" -> ok; else -> sentence(re, name) }

    // ---- What the screens can do ---------------------------------------------------------------

    override suspend fun add(name: String) = tell(name, "Request sent to @$name.", "add")
    override suspend fun accept(name: String) = tell(name, "@$name is your friend now.", "accept")
    override suspend fun decline(name: String) = tell(name, "Declined. @$name is not told.", "decline")
    override suspend fun invite(name: String, game: GameRef): String {
        val code = NetNames.gameCode(game.id)
        val self = _state.value.takes && playing.game != code
        return tell(name, if (self) "@$name got your invite. ${game.title} starts by itself when they say yes." else "@$name got your invite to ${game.title}.", "invite", "game" to code)
    }
    override suspend fun notNow(name: String) = tell(name, "", "not_now")
    override suspend fun message(name: String, what: ReadyMessage) = tell(name, "Sent to @$name: ${what.text}", "message", "what" to what.ordinal)
    override suspend fun report(name: String, why: ReportReason) = tell(name, "Reported and blocked.", "report", "why" to why.ordinal)
    override suspend fun block(name: String) = tell(name, "@$name can't reach you any more.", "block")
    override suspend fun unblock(name: String) = tell(name, "@$name is no longer blocked.", "unblock")
    override suspend fun unfriend(name: String) = tell(name, "@$name is no longer your friend.", "unfriend")
    override suspend fun takeBack(name: String) = tell(name, "Your invite to @$name is taken back.", "not_now")
    override suspend fun join(name: String): String? = tell(name, "", "join").ifEmpty { null }
    override suspend fun come(name: String): String? = when (val re = ask("come", "who" to name)) {
        // The page that says so is on its way. Whoever goes on with it now should know already.
        "ok" -> null.also { _state.update { s -> s.copy(invites = s.invites.filterNot { it.from == name }, going = s.going + name) } }
        "not_playing" -> "That invite is over. Invite @$name yourself."
        else -> sentence(re, name)
    }
    override suspend fun forget(): Boolean = ask("forget") == "ok"

    // ---- Work ----------------------------------------------------------------------------------

    /** A new account costs a phone about a second of counting, once. For thousands of false ones that is a lot. */
    private suspend fun work(key: String): Long {
        val raw = Base64.getDecoder().decode(key).takeLast(65).toByteArray()
        val mine = hex(sha256(raw)).take(16)
        readWork()?.split(' ')?.takeIf { it.size == 2 && it[0] == mine }?.get(1)?.toLongOrNull()?.let { return it }
        val found = count(raw) { currentCoroutineContext().ensureActive() }
        writeWork("$mine $found")
        return found
    }

    companion object {
        const val WORK_BITS = 18
        /** The language of this launcher, and the oldest one of a server it still understands. The server has the same two numbers. */
        private const val KEPT_MS = 20_000L
        private const val FREE_MS = 6_000L
        /** Servers that speak this can say whether a name is free. */
        private const val KNOWS_FREE = 3
        /** Servers that speak this let a friend say yes before the game runs. */
        private const val KNOWS_COME = 4
        private const val FIRST_PAGE_MS = 2_500L
        private const val SETTLE_MS = 2_500L
        const val SPEAKS = 4
        const val LEAST = 2
        private const val INVITE_SECONDS = 900

        fun proof(mark: String, nonce: String, name: String) = "paradox network, enter, 1\n$mark\n$nonce\n${name.lowercase()}"

        suspend fun count(raw: ByteArray, check: suspend () -> Unit = {}): Long {
            val b = ByteBuffer.wrap("paradox network, work, 1\n".toByteArray() + raw + ByteArray(8))
            val d = MessageDigest.getInstance("SHA-256")
            var w = 0L
            while (true) {
                if (w and 0xFFFF == 0L) check()
                b.putLong(b.capacity() - 8, w)
                if (ByteBuffer.wrap(d.digest(b.array())).getLong(0).countLeadingZeroBits() >= WORK_BITS) return w
                w++
            }
        }

        /** Nothing from outside gets onto the screen unless it looks like a name. */
        private fun nameOk(s: String) = s.length in 3..16 && s.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' }

        private fun keyOk(k: String) = k.length == 48 && k.all { it in '0'..'9' || it in 'a'..'f' }

        private fun JSONArray?.each(): List<JSONObject> = List((this?.length() ?: 0).coerceAtMost(300)) { this!!.optJSONObject(it) }.filterNotNull()
        private fun JSONArray?.texts(): List<String> = List((this?.length() ?: 0).coerceAtMost(300)) { this!!.optString(it) }.filter(::nameOk)

        private fun nameAnswer(re: String) = when (re) {
            "ok" -> NameAnswer.FREE
            "name_taken" -> NameAnswer.TAKEN
            "name_kept" -> NameAnswer.KEPT
            "name_not_allowed" -> NameAnswer.REFUSED
            "too_fast" -> NameAnswer.LATER
            else -> NameAnswer.UNKNOWN
        }

        fun person(o: JSONObject, names: NetNames): Person? {
            val name = o.optString("name").takeIf(::nameOk) ?: return null
            val being = Being.entries.getOrElse(o.optInt("being")) { Being.OFFLINE }
            val code = o.optString("game")
            val face = o.optString("face").take(24).uppercase()
            val places = o.optInt("places").coerceIn(0, 8)
            val me = Person(name, face)
            return me.copy(
                being = being, game = if (code.isEmpty()) null else names.game(code), minutes = o.optInt("minutes").coerceAtLeast(0),
                party = if (being == Being.PLAYING && places > 1) listOf(me) else emptyList(), places = places, taken = o.optInt("taken").coerceIn(0, 8), build = o.optString("build").take(24),
                seen = if (being != Being.OFFLINE) "" else when (val d = o.optInt("days")) { 0 -> "today"; 1 -> "yesterday"; in 2..60 -> "$d days ago"; else -> "a long time ago" },
                achievements = o.optInt("done").coerceAtLeast(0), newest = names.achievement(o.optString("newest")),
                shared = listOfNotNull(names.mine(code)), was = o.optString("was").takeIf(::nameOk).orEmpty()
            )
        }

        private fun call(i: JSONObject, before: List<Invite>, names: NetNames, now: Long): Invite? {
            val from = i.optString("from").takeIf(::nameOk) ?: return null
            // Not for a game this phone doesn't have: there would be nothing to start.
            val game = names.mine(i.optString("game")) ?: return null
            val at = now - (INVITE_SECONDS - i.optInt("left").coerceIn(0, INVITE_SECONDS)) * 1000L
            // The same one keeps its time, or it would pop up again with every page.
            return before.firstOrNull { it.from == from && it.game == game && kotlin.math.abs(it.atMs - at) < 5_000 } ?: Invite(from, game, at)
        }

        /** The page the network sends whenever something changed. */
        fun read(o: JSONObject, before: Social, names: NetNames, now: Long): Social = Social(
            open = true,
            friends = o.optJSONArray("friends").each().mapNotNull { person(it, names) }.sortedBy { it.name.lowercase() },
            requests = o.optJSONArray("requests").each().mapNotNull { person(it, names) },
            // One the player said yes to is no question any more.
            invites = o.optJSONArray("invites").each().filterNot { it.optBoolean("taken") }.mapNotNull { call(it, before.invites, names, now) },
            going = o.optJSONArray("invites").each().filter { it.optBoolean("taken") }.map { it.optString("from") }.filter(::nameOk).toSet(),
            coming = o.optJSONArray("coming").each().mapNotNull { call(it, before.coming, names, now) },
            invited = o.optJSONArray("invited").texts().toSet(),
            blocked = o.optJSONArray("blocked").texts()
        )

        fun sentence(re: String, name: String): String = when (re) {
            "" -> "ParadoxNet doesn't answer. Try again."
            "already" -> "@$name is already your friend, or has your request."
            "nobody" -> "Nobody is called @$name."
            "yourself" -> "That is you."
            "not_friends" -> "@$name is not your friend."
            "offline" -> "@$name is offline."
            "not_playing" -> "@$name is not playing any more."
            "full" -> "There is no free place."
            "other_build" -> "@$name plays another version of the game. Update it on both devices."
            "too_many", "too_fast" -> "That was a lot at once. Wait a moment."
            else -> "That didn't work. Try again."
        }
    }
}
