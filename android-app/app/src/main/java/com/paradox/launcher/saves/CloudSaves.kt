// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.saves

import com.paradox.launcher.play.PlayFiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** How it stands with the saves of one game. */
enum class CloudMark {
    /** There is none yet, here or there. */
    NOTHING,
    /** Only on this device, and it stays like that. */
    HERE,
    /** The same here and in the cloud. */
    SAVED,
    /** On its way, up or down. */
    MOVING,
    /** Not sent yet. It happens by itself as soon as there is a connection. */
    WAITS,
    /** Both went on. Only the player knows which one they want. */
    ASKS
}

/** [at]: when it was last the same here and there. [why]: a sentence, where the picture alone doesn't say it. */
data class CloudState(
    val mark: CloudMark, val at: Long = 0, val why: String = "", val theirs: SaveLid? = null, val mine: SaveLid? = null,
    /** Since when it is open on another device, with progress that isn't in the cloud yet. 0: nowhere. */
    val elsewhere: Long = 0,
    /** Which of the game's saves the question is about, by the names the player gave them. Empty: it has only one. */
    val about: List<String> = emptyList()
) {
    /** The picture for it. While another device has more, a tick would say too much. */
    val sign: CloudMark get() = if (elsewhere > 0) CloudMark.WAITS else mark
}

/** Whether a game may start: yes, or the player has to say which save counts, or another device has progress the cloud doesn't know yet. */
enum class CloudReady { GO, ASKS, ELSEWHERE }

/** What the cloud has to know about a game. [refuses]: why its saves stay on the device. [note]: why some of them do. */
data class CloudGame(val id: String, val minutes: Int = 0, val refuses: String = "", val note: String = "")

/** A version somebody can go back to. */
class CloudVersion(val n: Int, val lid: SaveLid, internal val head: CloudHead)

/** What the saves need from the launcher. */
interface CloudDoor {
    val device: String
    fun games(): List<CloudGame>
    /** Why there is no cloud for this player right now, in a sentence: no account, switched off, not open. Null: there is one. */
    fun closed(): String?
    fun key(): SaveKey?
    /** Whose saves these are. Another account starts from nothing. */
    fun who(): String
    /** A connection, or null while there is none. */
    suspend fun open(): CloudShelf?
    /** A game runs, so nobody may touch saves. */
    fun playing(): Boolean
    /** The game runs in this very process and stands still. Its saves can be sent then, but never be replaced. */
    val resting: Boolean get() = false
    /** A save from another device lies here now. */
    fun arrived(id: String, lid: SaveLid) = Unit
    /** The achievements the player has in a game, and what another device knew. */
    fun goals(id: String): JSONObject
    fun learn(id: String, goals: JSONObject, minutes: Int)
}

/**
 * Keeps the saves of every game the same on all devices of a player. It looks when the launcher
 * goes online, before a game starts and after it ends. Nothing is ever lost on the way: what is
 * replaced on the device was backed up first, and in the cloud older versions stay for a while.
 */
class CloudSaves(private val scope: CoroutineScope, private val vault: () -> SaveVault, folder: File, private val door: CloudDoor, private val now: () -> Long = System::currentTimeMillis) {
    private val file = File(folder, "cloud.json")
    private val temp = File(folder, "cloud.zip")

    /** What this device and the cloud last had in common, and in [past] what came before it. */
    private class Known(val content: String, val goals: String, val print: String, val at: Long, val past: List<String>,
        /** Of a game with several saves ([SaveScope.each]): what each of them was then. */
        val parts: Map<String, String> = emptyMap())

    private val known = ConcurrentHashMap<String, Known>()
    private var who = ""
    private val _state = MutableStateFlow<Map<String, CloudState>>(emptyMap())
    val state: StateFlow<Map<String, CloudState>> = _state
    private val _room = MutableStateFlow(0L to 0L)
    /** How much the player has in the cloud, and may have. In bytes. */
    val room: StateFlow<Pair<Long, Long>> = _room

    /** One look at a time. */
    private val line = Mutex()
    /** Held while saves are read or replaced. */
    private val files = Mutex()
    /** The game that starts or runs. Its saves are its own until it ends. */
    @Volatile private var out: String? = null
    @Volatile private var lookedAt = 0L
    /** What is still done with the saves of a game that ended. The next start waits for it. */
    @Volatile private var ending: Job? = null

    init { recall() }

    /** Only the entry of [id] changes: the process of a running game writes here, too. */
    private fun remember(id: String) {
        val all = PlayFiles.readJson(file)?.takeIf { it.optString("who") == who }?.optJSONObject("games") ?: JSONObject()
        val k = known[id]
        if (k == null) all.remove(id)
        else all.put(id, JSONObject().put("content", k.content).put("goals", k.goals).put("print", k.print).put("at", k.at).put("past", k.past.joinToString(" ")).put("parts", JSONObject(k.parts)))
        PlayFiles.writeWhole(file, JSONObject().put("who", who).put("games", all).toString())
    }

    private fun recall(only: String? = null) = PlayFiles.readJson(file)?.let { o ->
        if (only == null) who = o.optString("who") else if (who != o.optString("who")) return@let
        val g = o.optJSONObject("games") ?: JSONObject()
        for (id in g.keys()) if (only == null || id == only) g.optJSONObject(id)?.let { known[id] = Known(it.optString("content"), it.optString("goals"), it.optString("print"), it.optLong("at"), it.optString("past").split(' ').filter(String::isNotEmpty), it.optJSONObject("parts")?.let { p -> p.keys().asSequence().associateWith(p::getString) }.orEmpty()) }
    }

    private fun show(id: String, s: CloudState) = _state.update { if (it[id] == s) it else it + (id to s) }

    // ---- When it looks -------------------------------------------------------------------------

    /** Looks at all games, or at [only] one. */
    fun look(only: String? = null): Job = scope.launch(Dispatchers.IO) { visit(only) }

    /**
     * Before a start: fetches what another device played. It never holds a start up for long, and without a
     * connection not at all. When it may start, the game's saves are left alone from here on until [ended].
     */
    suspend fun before(id: String, most: Long = 4_000): CloudReady {
        val g = door.games().firstOrNull { it.id == id }
        // The player asked for that save, so it is worth the time.
        ending?.let { withTimeoutOrNull(if (wanted(id)) 5 * most else most) { it.join() } }
        // Another device may have handed its save in a moment ago.
        val again = _state.value[id]?.let { it.elsewhere > 0 } == true
        if (g != null && g.refuses.isEmpty() && door.closed() == null && (again || now() - lookedAt > FRESH_MS)) {
            val job = look(id)
            withTimeoutOrNull(most) { job.join() }
        }
        val s = _state.value[id]
        if (s?.mark == CloudMark.ASKS) return CloudReady.ASKS
        if (s != null && s.elsewhere > 0) return CloudReady.ELSEWHERE
        go(id)
        return CloudReady.GO
    }

    /** The game starts now, whatever the cloud says. */
    suspend fun go(id: String) = files.withLock { out = id }

    /** The game is over. Its process may still write for a moment, so that is waited for. */
    fun ended(id: String): Job = scope.launch(Dispatchers.IO) {
        withTimeoutOrNull(10_000) { while (door.playing()) delay(200) }
        if (out == id) out = null
        // What it sent while it rested.
        recall(id)
        visit(id, if (wanted(id)) Way.FETCH else null)
        want(id, false)
    }.also { ending = it }

    // ---- From the process of the running game ---------------------------------------------------

    /** [newer]: the save another device made while this one slept. */
    class Opened(val newer: SaveLid?)

    /** From now on other devices know that there is progress here the cloud doesn't have. Null: the cloud can't be reached. One visit does both, because the server counts them. */
    suspend fun opens(id: String, rested: Boolean): Opened? = onShelf { s, key ->
        val k = known[id]
        val newest = if (rested) s.versions(key.game(id)).firstOrNull()?.let { key.openLid(it.game, it.lid) } else null
        note(s, key) { all -> all.put(id, JSONObject().put("device", door.device).put("at", now())); true }
        Opened(newest?.takeIf { it.device != door.device && it.content != k?.content && short(it.content) !in k?.past.orEmpty() })
    }

    /**
     * The screen is off, or something else is in front. What the game saved goes up now, so that the player can go on
     * with it on another device without closing it here first.
     */
    suspend fun rests(id: String) {
        // It may still write for a moment.
        while (true) { val print = vault().fingerprint(id); delay(QUIET_MS); if (vault().fingerprint(id) == print) break }
        visit(id)
    }

    /** The player goes on with that one, whatever the game still writes at its end. */
    fun want(id: String, yes: Boolean) { File(file.parentFile, WANT + hash(id)).run { if (yes) { parentFile?.mkdirs(); writeText("1") } else delete() } }
    private fun wanted(id: String) = File(file.parentFile, WANT + hash(id)).isFile
    private fun hash(id: String) = Integer.toHexString(id.hashCode())

    private suspend fun <T> onShelf(what: (CloudShelf, SaveKey) -> T): T? = withContext(Dispatchers.IO) {
        line.withLock { val key = door.key(); if (key == null || door.closed() != null) null else runCatching { door.open()?.use { what(it, key) } }.getOrNull() }
    }

    /**
     * Which games are open where, with progress the cloud doesn't have. Locked like a save, under a name no game has. A game has
     * one entry: whoever opened it last.
     */
    private fun note(s: CloudShelf, key: SaveKey, change: (JSONObject) -> Boolean) {
        val code = key.game(NOTES)
        repeat(2) {
            val head = s.versions(code).firstOrNull()
            val all = noted(key, head)
            if (!change(all)) return
            // Somebody with so many open games has forgotten the first ones.
            while (all.length() > 12) all.remove(all.keys().asSequence().minByOrNull { all.optJSONObject(it)?.optLong("at") ?: 0 }!!)
            val piece = key.lock(NOTES.toByteArray())
            if (s.lack(listOf(piece.name)).isNotEmpty()) s.piece(piece.name, piece.box)
            if (s.put(code, head?.n ?: 0, listOf(piece.name), key.lockLid(code, SaveLid(now(), door.device, 0, 0, all.toString(), "", listOf(piece.name)))) != "newer") return
        }
    }

    private fun noted(key: SaveKey, head: CloudHead?): JSONObject = head?.let { key.openLid(it.game, it.lid) }?.let { runCatching { JSONObject(it.content) }.getOrNull() } ?: JSONObject()

    // ---- What the player can do ----------------------------------------------------------------

    /** The answer when both went on. The one not taken stays: here as a backup, or there as an older version. */
    fun choose(id: String, theirs: Boolean): Job = scope.launch(Dispatchers.IO) { visit(id, if (theirs) Way.FETCH else Way.SEND) }

    /** Null: the cloud can't be reached. */
    suspend fun versions(id: String): List<CloudVersion>? = withContext(Dispatchers.IO) {
        line.withLock {
            val key = door.key() ?: return@withLock null
            if (door.closed() != null) return@withLock null
            runCatching { door.open()?.use { s -> s.versions(key.game(id)).mapNotNull { h -> key.openLid(h.game, h.lid)?.let { CloudVersion(h.n, it, h) } } } }.getOrNull()
        }
    }

    /** Puts an older version in place. The other devices get it as the newest one then. False: the cloud can't be reached. Throws when it can't be put in place. */
    suspend fun goBack(id: String, to: CloudVersion): Boolean = withContext(Dispatchers.IO) {
        val ok = line.withLock {
            val key = door.key() ?: return@withLock false
            val shelf = runCatching { door.open() }.getOrNull() ?: return@withLock false
            shelf.use { s -> place(id, to.lid, SavePacker.index(to.lid) { key.open(it, s.get(it)) }) }
        }
        if (ok) visit(id)
        ok
    }

    /** Takes a game out of the cloud. What is on this device stays. */
    suspend fun drop(id: String): Boolean = withContext(Dispatchers.IO) {
        line.withLock {
            val key = door.key() ?: return@withLock false
            runCatching { door.open()!!.use { it.drop(key.game(id)); room(it) } }.isSuccess.also { if (it) { known.remove(id); remember(id); idle(CloudGame(id)) } }
        }
    }

    // ---- How it works --------------------------------------------------------------------------

    internal enum class Way { NOTHING, SAME, SEND, FETCH, ASK }

    private suspend fun visit(only: String?, choice: Way? = null) = line.withLock {
        val me = door.who()
        // Signed out: it stays known what both had in common, so the same player goes on without a question when they come back.
        if (me.isNotEmpty() && me != who) { known.clear(); who = me; _state.value = emptyMap() }
        val games = door.games().filter { only == null || it.id == only }
        val closed = door.closed()
        val key = door.key()
        if (closed != null || key == null) { games.forEach { alone(it, closed.orEmpty()) }; return@withLock }
        games.filter { it.refuses.isNotEmpty() }.forEach { alone(it, it.refuses) }
        val wanted = games.filter { it.refuses.isEmpty() }
        if (wanted.isEmpty()) return@withLock
        wanted.forEach(::idle)
        val shelf = runCatching { door.open() }.getOrNull() ?: return@withLock
        shelf.use { s ->
            val heads = runCatching { s.all() }.getOrNull()?.associateBy { it.game } ?: return@withLock
            room(s)
            if (only == null) lookedAt = now()
            val open = noted(key, heads[key.game(NOTES)])
            for (g in wanted) {
                runCatching { settle(g, s, key, heads[key.game(g.id)], choice); away(g.id, open.optJSONObject(g.id), key, heads[key.game(g.id)]) }.onFailure {
                    // The device keeps what it has, and the next look tries again.
                    show(g.id, CloudState(if (it is SaveTooBig) CloudMark.HERE else CloudMark.WAITS, known[g.id]?.at ?: 0, if (it is SaveTooBig) TOO_BIG else ""))
                }
            }
            // What is in the cloud is no longer only here. A game that saved nothing has nothing to hand in.
            fun done(id: String, all: JSONObject) = (door.resting || out != id && !door.playing()) && _state.value[id]?.mark.let { it == CloudMark.SAVED || it == CloudMark.NOTHING } &&
                all.optJSONObject(id)?.optString("device") == door.device
            if (wanted.any { done(it.id, open) }) runCatching { note(s, key) { all -> wanted.count { done(it.id, all) && all.remove(it.id) != null } > 0 } }
            room(s)
        }
    }

    /** Another device may have this game open and didn't hand its save in. */
    private fun away(id: String, note: JSONObject?, key: SaveKey, head: CloudHead?) {
        val at = note?.optLong("at")?.takeIf { it > 0 && now() - it <= FORGOTTEN_MS && note.optString("device") != door.device } ?: 0
        // It did, and only the note is still there.
        val done = at > 0 && head?.let { key.openLid(it.game, it.lid) }?.let { it.device == note!!.optString("device") && it.at >= at } == true
        _state.update { all -> all[id]?.let { s -> all + (id to s.copy(elsewhere = if (done || s.mark != CloudMark.SAVED && s.mark != CloudMark.NOTHING) 0 else at)) } ?: all }
    }

    private fun room(s: CloudShelf) { if (s.most > 0) _room.value = s.used to s.most }
    private fun saves(id: String) = vault().hasKept(id)
    /** Nothing for the cloud. What the game made in another way before stays where it is, and the game says why. */
    private fun none(g: CloudGame) = if (vault().scope(g.id) != null && vault().hasLocalSaves(g.id)) CloudState(CloudMark.HERE, why = g.note) else CloudState(CloudMark.NOTHING)
    private fun alone(g: CloudGame, why: String) = show(g.id, CloudState(if (vault().hasLocalSaves(g.id)) CloudMark.HERE else CloudMark.NOTHING, 0, why))

    /** What can be said without a connection. */
    private fun idle(g: CloudGame) {
        val before = _state.value[g.id]
        if (before?.mark == CloudMark.ASKS) return
        val k = known[g.id]
        show(g.id, when {
            !saves(g.id) -> none(g).copy(elsewhere = before?.elsewhere ?: 0)
            k != null && k.print == vault().fingerprint(g.id) -> CloudState(CloudMark.SAVED, k.at, elsewhere = before?.elsewhere ?: 0)
            else -> CloudState(CloudMark.WAITS, k?.at ?: 0, before?.why.orEmpty())
        })
    }

    private suspend fun settle(g: CloudGame, shelf: CloudShelf, key: SaveKey, head: CloudHead?, choice: Way?, again: Boolean = false) {
        // What a game writes right now is looked at when it is done.
        if (out == g.id || door.playing()) return
        val theirs = head?.let { key.openLid(it.game, it.lid) ?: return show(g.id, CloudState(CloudMark.WAITS, 0, NEWER_KIND)) }
        val k = known[g.id]
        val scope = vault().scope(g.id)?.takeIf { it.each.isNotEmpty() }
        var now = files.withLock { here(g.id, k, scope) }
        var way = way(now.content, theirs?.content, k?.content, k?.past.orEmpty(), theirs?.past.orEmpty())
        // Only the save of a game that ended can be replaced. A running one says at its end what it made of it.
        if (door.resting && way != Way.SEND && way != Way.SAME) return
        if (way == Way.NOTHING) return show(g.id, none(g))
        val get = { n: String -> key.open(n, shelf.get(n)) }
        val index by lazy(LazyThreadSafetyMode.NONE) { SavePacker.index(theirs!!, get) }
        var about = emptyList<String>()
        if (way == Way.ASK && scope != null) when (join(g.id, scope, theirs!!, index, now, k, choice) { about = it }) {
            Joined.WAITS -> return idle(g)
            Joined.DONE -> { now = files.withLock { here(g.id, null, scope) }; way = if (now.content == theirs.content) Way.SAME else Way.SEND }
            Joined.ASKS -> Unit
        } else if (way == Way.ASK && choice != null) way = choice
        if (way == Way.ASK) return show(g.id, CloudState(CloudMark.ASKS, k?.at ?: 0, theirs = theirs, mine = lid(g, now.content!!, "", emptyList(), 0, newest(g.id)), about = about))
        var goals = door.goals(g.id)
        if (theirs != null && (way == Way.FETCH || theirs.goals != k?.goals && theirs.goals != stands(goals))) {
            if (way == Way.FETCH) show(g.id, CloudState(CloudMark.MOVING, k?.at ?: 0, "Getting your save from the cloud."))
            if (way == Way.FETCH && !place(g.id, theirs, index)) return idle(g)
            // Whoever just chose it doesn't have to be told.
            if (way == Way.FETCH && choice == null && theirs.device != door.device) door.arrived(g.id, theirs)
            // Achievements never collide: whoever earned one has it everywhere.
            door.learn(g.id, index.goals, theirs.minutes)
            goals = door.goals(g.id)
        }
        if (way == Way.FETCH) now = files.withLock { here(g.id, null, scope) }.copy(content = theirs!!.content)
        val content = now.content!!
        val past = past(content, theirs?.past.orEmpty(), theirs?.content, k?.past.orEmpty(), k?.content)
        if (way == Way.SEND || theirs!!.goals != stands(goals)) {
            show(g.id, CloudState(CloudMark.MOVING, k?.at ?: 0, "Saving to the cloud."))
            val book = PieceBook(File(file.parentFile, "pieces-" + hash(g.id)), key.game("book"))
            val pack = files.withLock {
                if (out == g.id || door.playing()) return idle(g)
                SavePacker.pack(vault().entries(g.id), key, goals, book) { index, bytes -> lid(g, content, stands(goals), index, bytes, newest(g.id).takeIf { it > 0 } ?: now()).copy(past = past) }
            }
            // It wrote something after all: half of it must not go up.
            if (door.resting && vault().fingerprint(g.id) != now.print) return
            val lack = shelf.lack(pack.pieces.keys)
            pack.pieces.forEach { (name, p) -> if (name in lack) shelf.piece(name, p.box()) }
            when (val re = shelf.put(key.game(g.id), head?.n ?: 0, pack.pieces.keys, key.lockLid(key.game(g.id), pack.lid))) {
                "ok" -> book.keep()
                // Another device was faster, so an answer from before doesn't count. One more look, then the next time.
                "newer" -> return if (again) idle(g) else settle(g, shelf, key, shelf.versions(key.game(g.id)).firstOrNull(), null, true)
                else -> return show(g.id, CloudState(if (re in STAYS) CloudMark.HERE else CloudMark.WAITS, k?.at ?: 0, sentence(re)))
            }
        }
        val at = now()
        known[g.id] = Known(content, stands(goals), now.print, at, past, now.parts)
        remember(g.id)
        show(g.id, CloudState(CloudMark.SAVED, at))
    }

    /** What lies on this device: all of it as one word, when it was written, and the single saves in it. */
    private data class Here(val content: String?, val print: String, val parts: Map<String, String>)

    private fun here(id: String, k: Known?, scope: SaveScope?): Here {
        if (!saves(id)) return Here(null, "", emptyMap())
        val print = vault().fingerprint(id)
        if (k?.print == print) return Here(k.content, print, k.parts)
        val sums = SavePacker.sums(vault().entries(id))
        return Here(SavePacker.contentOf(sums), print, scope?.let { parts(it, sums) }.orEmpty())
    }

    private fun parts(scope: SaveScope, sums: List<Pair<String, String>>): Map<String, String> =
        sums.groupBy { scope.part(it.first) }.mapValues { (_, all) -> short(SavePacker.contentOf(all)) }

    private enum class Joined { DONE, ASKS, WAITS }

    /**
     * Both went on, but maybe in different saves of the game: what changed only there comes here, everything else stays. Only when one save changed
     * on both sides somebody has to be asked, and then the answer counts for that one alone.
     */
    private suspend fun join(id: String, scope: SaveScope, theirs: SaveLid, index: SaveIndex, now: Here, k: Known?, choice: Way?, asks: (List<String>) -> Unit): Joined {
        val there = parts(scope, index.files.map { it.path to it.sum } + index.folders.map { it to "" })
        val both = k?.parts.orEmpty()
        val new = there.filter { (part, sum) -> now.parts[part] != sum && both[part] != sum }.keys
        val split = new.filter { now.parts[it] != null && now.parts[it] != both[it] }
        if (split.isNotEmpty() && choice == null) { asks(split.map { vault().nameOf(id, it) }.filter(String::isNotEmpty).sorted()); return Joined.ASKS }
        val come = if (choice == Way.FETCH) new else new - split.toSet()
        if (come.isEmpty()) return Joined.DONE
        if (!place(id, theirs, index) { scope.part(it) in come }) return Joined.WAITS
        if (choice == null && theirs.device != door.device) door.arrived(id, theirs)
        return Joined.DONE
    }

    /** False: a game runs, so it has to wait. [theirs]: which files come from there. All others stay as they are here. */
    private suspend fun place(id: String, lid: SaveLid, index: SaveIndex, theirs: ((String) -> Boolean)? = null): Boolean {
        temp.parentFile?.mkdirs()
        try {
            if (theirs == null) SavePacker.unpack(index, lid.content, temp) else files.withLock { SavePacker.unpack(index, null, temp, vault().entries(id), theirs) }
            return files.withLock {
                if (out == id || door.playing()) false
                else { vault().restore(id, SaveVault.Snapshot(temp, lid.at, "cloud", temp.length())); true }
            }
        } finally { temp.delete() }
    }

    private fun newest(id: String): Long = vault().entries(id).maxOfOrNull { if (it.open == null) 0 else it.time } ?: 0
    private fun lid(g: CloudGame, content: String, goals: String, index: List<String>, bytes: Long, at: Long) = SaveLid(at, door.device, g.minutes, bytes, content, goals, index)

    companion object {
        /** So long a look is good enough for the next start. */
        private const val FRESH_MS = 60_000L
        /** A game that wrote nothing for so long is done with it. */
        private const val QUIET_MS = 1_200L
        /** A device that didn't come back for so long won't. */
        private const val FORGOTTEN_MS = 30L * 24 * 3600 * 1000
        private const val NOTES = "\u0000open"
        private const val WANT = "want-"
        const val TOO_BIG = "This save is too big for the cloud. Save it to a file instead."
        private const val NEWER_KIND = "The one in the cloud needs a newer Paradox. Update it first."
        /** Trying again would change nothing. */
        private val STAYS = setOf("too_big", "no_room")

        internal fun sentence(re: String): String = when (re) {
            "too_big" -> TOO_BIG
            "no_room" -> "Your room in the cloud is used up. Take a game out of it, or save to a file."
            "full" -> "The cloud is full right now. Paradox tries again later."
            else -> ""
        }

        /**
         * [known]: what both had the last time they were the same, [passed]: what came before that here, [past]: what came before
         * the one in the cloud. A server that lost some saves, or all of them, is caught up without a question, and an older
         * device that comes first can't put its save over a newer one.
         */
        internal fun way(mine: String?, theirs: String?, known: String?, passed: List<String> = emptyList(), past: List<String> = emptyList()): Way = when {
            mine == null && theirs == null -> Way.NOTHING
            theirs == null -> Way.SEND
            mine == null -> Way.FETCH
            mine == theirs -> Way.SAME
            theirs == known -> Way.SEND
            // The first time on this device: what lies here may be an old copy of the one in the cloud.
            known == null -> if (short(mine) in past) Way.FETCH else Way.ASK
            // The one in the cloud went on from what both had.
            short(known) in past -> if (mine == known) Way.FETCH else Way.ASK
            // The one in the cloud is one from before.
            short(theirs) in passed -> Way.SEND
            // So much was played elsewhere that ours fell off the list.
            mine == known && past.size >= PAST -> Way.FETCH
            else -> Way.ASK
        }

        /** Everything the save [now] came out of. */
        internal fun past(now: String, theirPast: List<String>, theirs: String?, myPast: List<String>, known: String?): List<String> =
            (myPast + listOfNotNull(known?.let(::short)) + theirPast + listOfNotNull(theirs?.let(::short))).distinct().filter { it != short(now) }.takeLast(PAST)

        private const val PAST = 32
        private fun short(content: String) = content.take(10)

        internal fun stands(goals: JSONObject): String =
            com.paradox.launcher.social.hex(com.paradox.launcher.social.sha256(goals.keys().asSequence().sorted().joinToString("\n").toByteArray())).take(16)
    }
}
