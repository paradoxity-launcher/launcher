// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.saves

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.paradox.launcher.BuildConfig
import com.paradox.launcher.LauncherEvent
import com.paradox.launcher.ParadoxViewModel
import com.paradox.launcher.account.ParadoxId
import com.paradox.launcher.bring.Bringer
import com.paradox.launcher.data.Trouble
import com.paradox.launcher.home.HomePages
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.formatByteSize
import com.paradox.launcher.model.momentOf
import com.paradox.launcher.model.shortWhen
import com.paradox.launcher.model.whenOf
import com.paradox.launcher.sheet.Sheet
import com.paradox.launcher.sheet.SheetLine
import com.paradox.launcher.sheet.SheetRow
import com.paradox.launcher.social.MultiplayerController
import com.paradox.launcher.social.NetTrouble
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** The saves of all games, as the launcher handles them: the backups on this device, the cloud, and files to take along. */
class LauncherSaves(private val vm: ParadoxViewModel, private val context: Context, private val prefs: SharedPreferences, private val scope: CoroutineScope) {
    /** The player's switch for all games. */
    var on by mutableStateOf(prefs.getBoolean(ON, true)); private set
    /** The games the player keeps out of the cloud. */
    private var out by mutableStateOf(prefs.getStringSet(OUT, null).orEmpty().toSet())
    /** What the player has in the cloud and may have, in bytes. 0 to 0: nobody asked yet. */
    var room by mutableStateOf(0L to 0L); private set

    private val door = object : CloudDoor {
        /** Only says "this one" or "another one". What the device is called stays here. */
        override val device: String by lazy { prefs.getString(DEVICE, null) ?: UUID.randomUUID().toString().take(8).also { prefs.edit().putString(DEVICE, it).apply() } }
        override fun games() = vm.uiState.value.allGames.filter { !it.remote && !it.archiveOnly && !it.isDemoEntry }
            .map { CloudGame(it.id, it.playtimeMinutes, if (it.cloudOff) BIG_WORLDS else if (it.id in out) "The cloud is off for this game." else "", it.cloudNote) }
        override fun closed(): String? = this@LauncherSaves.closed()
        override fun key(): SaveKey? = vm.people.id?.let { SaveKey(it.keyFor("saves")) }
        override fun who(): String = vm.people.id?.publicKey.orEmpty()
        override suspend fun open(): CloudShelf? = vm.people.shelf()
        override fun playing(): Boolean = vm.runnerAlive()
        override fun goals(id: String): JSONObject = vm.goalsOf(id)
        override fun learn(id: String, goals: JSONObject, minutes: Int) = vm.learn(id, goals, minutes)
        override fun arrived(id: String, lid: SaveLid) = came(id, lid.at)
    }
    val cloud = CloudSaves(scope, vm::saveVault, File(context.filesDir, "cloud"), door)

    /** Why there is no cloud right now, in a sentence. Null: there is one. */
    fun closed(): String? = when {
        !on -> "The cloud is off."
        vm.people.id == null -> "With an account they go to the cloud by themselves."
        vm.uiState.value.updates.catalog?.network == null -> "The cloud isn't open yet."
        else -> vm.uiState.value.run {
            if (BuildConfig.OWN && !social.open && social.trouble == NetTrouble.NAME_KEPT) "The cloud opens when you give @${profile.name} to this device in your server's window." else social.noCloud(profile.name)
        }
    }

    /** Everything that decides what the cloud can do. When one of it changes, it looks again. */
    private data class Known(val games: Set<String>, val open: Boolean, val trouble: NetTrouble, val who: String?, val address: Boolean)

    fun start() {
        // The process of a running game must find it, and never makes one itself.
        door.device
        scope.launch { cloud.state.collect(vm::showCloud) }
        scope.launch { cloud.room.collect { room = it } }
        scope.launch { watch() }
        scope.launch {
            vm.uiState.map { s -> if (!s.loaded) null else Known(s.allGames.filter { !it.remote }.mapTo(HashSet()) { it.id }, s.social.open, s.social.trouble, s.profile.name, s.updates.catalog?.network != null) }
                .distinctUntilChanged().collectLatest { if (it != null) { delay(300); cloud.look() } }
        }
    }

    private fun game(id: String): GameEntry? = vm.uiState.value.allGames.firstOrNull { it.id == id }
    private fun state(id: String): CloudState = cloud.state.value[id] ?: CloudState(CloudMark.NOTHING)
    private fun keeps(id: String) = id !in out && game(id)?.cloudOff == false

    /** Whether this game's saves go to the cloud now. */
    fun goes(id: String) = closed() == null && keeps(id)

    /** What this device is called in the cloud, for the process of a game that starts. Blank: its saves stay here. */
    fun forRunner(id: String): String { waits.value = null; return if (goes(id)) door.device else "" }

    /** What came from another device since the last message about it. */
    private val arrived = LinkedHashMap<String, Long>()

    /** Said once for everything that comes in together, and not when the player is on the way into the game: there they see it. */
    private fun came(id: String, at: Long) {
        if (id == waits.value) return
        synchronized(arrived) { arrived[id] = at }
        scope.launch {
            delay(1_200)
            val all = synchronized(arrived) { arrived.toMap().also { arrived.clear() } }
            if (all.isEmpty() || !vm.inFront || vm.runnerAlive()) return@launch
            val one = all.entries.singleOrNull()
            vm.showBanner(if (one != null) "${game(one.key)?.title}: your save from another device is here, from ${whenOf(one.value)}." else "Your saves from another device are here, for ${all.size} games.")
        }
    }

    fun turn(to: Boolean) { on = to; prefs.edit().putBoolean(ON, to).apply(); cloud.look() }
    private fun keep(id: String, yes: Boolean) { out = if (yes) out - id else out + id; prefs.edit().putStringSet(OUT, out).apply(); cloud.look(id) }

    // ---- The window of a game --------------------------------------------------------------------

    /** What the cloud opens. When both devices went on, that comes first. */
    fun open(id: String) {
        vm.refreshSaveInfo(id)
        if (state(id).mark == CloudMark.ASKS) ask(id) else vm.sheets.open { window(id) }
    }

    private fun window(id: String): Sheet? {
        val g = game(id) ?: return null
        val any = vm.uiState.value.saveInfo[id]?.hasLocal != false
        // Which part of it goes up, when the game has said so, and it isn't the reason why nothing does.
        val note = g.cloudNote.takeIf { closed() == null && keeps(id) && state(id).why != it }.orEmpty()
        return Sheet(CloudWords.NAME, if (g.cloudOff) STAYS_HERE else "${CloudWords.whole(state(id))} $note".trim(), buildList {
            when {
                g.cloudOff -> Unit
                !on -> add(SheetRow("on", "Turn the cloud on", "For all your games. After you play, their saves go up by themselves.") { turn(true) })
                vm.people.id == null -> add(SheetRow("account", "Make an account", "It takes a name, nothing else.") { vm.shell.account() })
                closed() != null -> vm.uiState.value.social.trouble.let { t -> vm.people.solves(t)?.let { add(SheetRow("solve", it, "Your account and your saves stay.") { vm.people.solve(t) }) } }
            }
            add(SheetRow("now", "Back up now", backs(g, any), enabled = any) { vm.backupSaves(id) })
            add(SheetRow("older", "Earlier versions", "Go back to how it was before.", stays = true) { older(id) })
            add(SheetRow("file", "Save to a file", "To keep, or for another device.", enabled = any) { export(listOf(id)) })
            if (closed() == null && !g.cloudOff) {
                add(SheetRow("keep", "Keep in the cloud", "Only this game. What is up there already stays.", on = keeps(id)) { keep(id, !keeps(id)) })
                if (!keeps(id)) add(SheetRow("drop", "Delete from the cloud", "Your save on this device stays.", danger = true, sure = "Press again to delete it") { drop(id) })
            }
        })
    }

    /** Where a backup by hand is now. It waits a moment for the cloud, so that the answer is true. */
    suspend fun backedUp(id: String): String {
        val here = "Backed up on this device."
        if (!keeps(id)) return here
        closed()?.let { return "$here $it" }
        withTimeoutOrNull(ANSWER_MS) { cloud.look(id).join() }
        return when (state(id).mark) {
            CloudMark.SAVED -> "Backed up, here and in the cloud."
            CloudMark.ASKS -> "$here The cloud has a different save. Choose the one you go on with."
            CloudMark.MOVING -> "$here It is on its way to the cloud."
            else -> "$here ${state(id).why.ifEmpty { "It goes to the cloud when there is a connection." }}"
        }
    }

    /** What a backup by hand holds. */
    fun backs(g: GameEntry, any: Boolean) = if (!any) "There is nothing to save yet." else if (g.cloudOff) "All of it, whole worlds too." else if (g.cloudIn != null) "Everything, also what doesn't go to the cloud." else "It also happens by itself after you play."

    private fun drop(id: String) { scope.launch { vm.showBanner(if (cloud.drop(id)) "It is no longer in the cloud." else NO_LINE) } }

    // ---- Both went on ------------------------------------------------------------------------------

    /** True: the player has to choose before this game starts. */
    fun asks(id: String) = state(id).mark == CloudMark.ASKS

    /** Nothing gets lost, whatever they take. [then]: they wanted to play, and it starts with their choice. */
    fun ask(id: String, then: (() -> Unit)? = null) = vm.sheets.open { if (asks(id)) question(id, then) else then?.let { away(id, it) } }

    /** Another device has this game open, with progress the cloud doesn't know. */
    private fun away(id: String, then: () -> Unit): Sheet? {
        val g = game(id) ?: return null
        val since = state(id).elsewhere.takeIf { it > 0 } ?: return null
        return Sheet("Still open on another device", "You started ${g.title} there ${whenOf(since)}. What you did since then isn't in the cloud yet.", listOf(
            SheetRow("wait", "Wait for it", "Close the game there. Its save comes here by itself.") { waits.value = id },
            SheetRow("go", "Play here anyway", "If both go on, you choose later which save counts.") { then() }), guardMs = MultiplayerController.GUARD_MS, question = true)
    }

    /** The game whose save the player waits for. */
    private val waits = MutableStateFlow<String?>(null)

    /**
     * While another device has more, a look now and then: what is handed in there comes here by itself. The devices of one player
     * have ten visits at once and six a minute together, and the other one needs some of them.
     */
    private suspend fun watch() = combine(cloud.state.map { s -> s.filterValues { it.elsewhere > 0 || it.mark == CloudMark.MOVING }.keys.toSet() }, waits) { open, id -> open to id }
        .distinctUntilChanged().collectLatest { (open, id) ->
            val mark = id?.takeIf { it !in open }?.let { state(it).mark }
            if (mark == CloudMark.SAVED || mark == CloudMark.ASKS) {
                if (mark == CloudMark.ASKS) ask(id) else vm.showBanner("Your save from the other device is here. You can go on in ${game(id)?.title}.")
                waits.value = null
            } else if (open.isNotEmpty() || id != null) repeat(60) {
                delay(if (id != null) SOON_MS else LATER_MS)
                if (vm.inFront && !vm.runnerAlive()) cloud.look(id ?: open.singleOrNull()).join()
            }
        }

    private fun question(id: String, then: (() -> Unit)?): Sheet? {
        val g = game(id) ?: return null
        val s = state(id)
        val (up, here) = (s.theirs ?: return null) to (s.mine ?: return null)
        fun take(theirs: Boolean) {
            scope.launch {
                cloud.choose(id, theirs).join()
                if (asks(id)) vm.showBanner(NO_LINE) else if (then == null) vm.showBanner(if (theirs) "You go on from the cloud." else "You go on from this device.")
                then?.invoke()
            }
        }
        val newer = up.at >= here.at
        // Both times stand side by side, so nobody has to go up and down to compare them.
        val rows = listOf(SheetRow("theirs", "The cloud", about(up, newer), value = at(up)) { take(true) }, SheetRow("mine", "This device", about(here, !newer), value = at(here)) { take(false) })
        return Sheet("Which save counts?", "This device and the cloud each went on in ${s.about.ifEmpty { listOf(g.title) }.let { if (it.size > 3) it.take(2) + "${it.size - 2} more" else it }.let { l -> if (l.size == 1) l[0] else l.dropLast(1).joinToString() + " and " + l.last() }}.",
            (if (newer) rows else rows.reversed()) + SheetRow("later", if (then == null) "Decide later" else "Play without deciding", "Both stay as they are.") { then?.invoke() },
            guardMs = MultiplayerController.GUARD_MS, question = true)
    }

    private fun at(l: SaveLid) = if (l.at > 0) shortWhen(l.at) else ""
    private fun about(l: SaveLid, newer: Boolean) = listOf(if (newer) "The newer one" else "The older one", played(l.minutes)).filter { it.isNotEmpty() }.joinToString(", ") + ". The other one stays under Earlier versions."
    private fun played(minutes: Int) = HomePages.played(minutes).let { if (it.isEmpty()) "" else "$it in all" }

    // ---- Earlier versions --------------------------------------------------------------------------

    private var near by mutableStateOf<List<SaveVault.Snapshot>?>(null)
    /** Null: the cloud is still asked. */
    private var far by mutableStateOf<List<CloudVersion>?>(null)

    fun older(id: String) {
        near = null; far = if (closed() == null && game(id)?.cloudOff == false) null else emptyList()
        scope.launch { near = withContext(Dispatchers.IO) { runCatching { vm.saveVault().snapshots(id) }.getOrDefault(emptyList()) } }
        if (far == null) scope.launch { far = cloud.versions(id).orEmpty() }
        vm.sheets.open { olderSheet(id) }
    }

    private fun olderSheet(id: String): Sheet {
        val up = far.orEmpty().map { v ->
            v.lid.at to SheetRow("c${v.n}", momentOf(v.lid.at), listOf(if (v.lid.device == door.device) "From this device" else "From another device", played(v.lid.minutes)).filter { it.isNotEmpty() }.joinToString(", ") + ".",
                "Cloud", sure = SURE) { back(id, v.lid.at) { cloud.goBack(id, v) } }
        }
        val here = near.orEmpty().map { b ->
            b.time to SheetRow(b.file.name, momentOf(b.time), when (b.reason) {
                SaveVault.REASON_PRE_UPDATE -> "Made before an update."
                SaveVault.REASON_MANUAL -> "Made by you."
                SaveVault.REASON_BEFORE_RESTORE -> "What you had before you went back."
                else -> "Made after you played."
            }, "Here", sure = SURE) { back(id, b.time) { vm.saveVault().restore(id, b); cloud.look(id); true } }
        }
        val rows = (up + here).sortedByDescending { it.first }.map { it.second }
        val asking = near == null || far == null
        return Sheet("Earlier versions", if (rows.isEmpty()) "" else "What you have now is backed up first, so you can always come back.",
            if (rows.isNotEmpty()) rows else listOf(SheetRow("none", if (asking) "Looking for them" else "There is none yet", if (asking) "" else "The first one is made after you play.", info = true)))
    }

    private fun back(id: String, at: Long, run: suspend () -> Boolean) {
        scope.launch(Dispatchers.IO) {
            if (vm.runnerAlive()) return@launch vm.showBanner(CLOSE_FIRST)
            val done = runCatching { run() }
            vm.showBanner(when {
                done.isFailure -> "Nothing was changed. ${Trouble.why(done.exceptionOrNull())}"
                done.getOrNull() == false -> NO_LINE
                else -> "You are back at ${momentOf(at)}."
            })
            vm.refreshSaveInfo(id)
        }
    }

    // ---- Files to take along -----------------------------------------------------------------------

    private class Taking(val games: List<SaveFile.One>, val id: ParadoxId?)
    private var toSave: Taking? = null

    private fun ones(ids: List<String>?): List<SaveFile.One> {
        val vault = vm.saveVault()
        return vm.uiState.value.allGames.filter { !it.remote && (ids == null || it.id in ids) && vault.hasLocalSaves(it.id) }.map { g ->
            val dir = vault.saveDir(g.id)
            SaveFile.One(g.id, g.title, vault.entries(g.id, all = true).maxOfOrNull { if (it.open == null) 0 else it.time } ?: 0, g.playtimeMinutes, dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }, vm.goalsOf(g.id))
        }
    }

    /** [ids]: null for all games. [move]: the account goes along. */
    fun export(ids: List<String>?, move: Boolean = false) {
        scope.launch(Dispatchers.IO) {
            if (vm.runnerAlive()) return@launch vm.showBanner(CLOSE_FIRST)
            val games = ones(ids)
            val id = if (move) vm.people.id else null
            if (games.isEmpty() && id == null) return@launch vm.showBanner("There is nothing saved yet.")
            toSave = Taking(games, id)
            val name = if (id != null) "${id.name}${SaveFile.MOVE}" else (if (ids?.size == 1) "${games[0].title} " else "Paradox saves ") + LocalDate.now() + SaveFile.SAVES
            vm.emit(LauncherEvent.SaveSaves(Bringer.safeName(name)))
        }
    }

    /** Writes the file where the player wanted it, and reads it back: only then it counts as saved. */
    fun placePicked(uri: Uri?) {
        val what = toSave
        toSave = null
        if (uri == null) return
        if (what == null) { runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }; return }
        scope.launch(Dispatchers.IO) {
            vm.tell("Saving")
            val ok = runCatching {
                val sums = List(2) { MessageDigest.getInstance("SHA-256") }
                val vault = vm.saveVault()
                context.contentResolver.openOutputStream(uri, "wt")!!.buffered().use { to -> SaveFile.write(DigestOutputStream(to, sums[0]), what.games, what.id) { g, into -> vault.write(g.game, into) } }
                context.contentResolver.openInputStream(uri)!!.use { DigestInputStream(it, sums[1]).skipAll() }
                if (!sums[0].digest().contentEquals(sums[1].digest())) throw IOException("it came back different")
            }.onFailure { Log.w("Paradox", "saves not written", it) }
            vm.tell(null)
            vm.showBanner(when {
                ok.isFailure -> "The file was not saved. ${Trouble.why(ok.exceptionOrNull())}"
                what.id != null -> "Saved. Open this file on the other device."
                else -> "Saved."
            })
        }
    }

    private fun InputStream.skipAll() { val b = ByteArray(1 shl 16); while (read(b) >= 0) Unit }

    /** Puts everything in [file] in its place. [account]: the one in it, too. Throws when it doesn't work, with everything as it was for the games that were not reached. */
    fun take(file: File, inside: SaveFile.Inside, account: Boolean) {
        if (vm.runnerAlive()) throw IOException(CLOSE_FIRST)
        val vault = vm.saveVault()
        val temp = File(context.cacheDir, "incoming.zip")
        try {
            inside.games.forEachIndexed { i, g ->
                SaveFile.take(file, i, temp)
                vault.restore(g.game, SaveVault.Snapshot(temp, g.at, "file", temp.length()))
                vm.learn(g.game, g.goals, g.minutes)
                vm.refreshSaveInfo(g.game)
            }
        } finally { temp.delete() }
        if (account && inside.id != null && !vm.people.ready(inside.id)) throw IOException("the account can't be kept")
        cloud.look()
    }

    /** Somebody comes to a new device with the file of a whole move. [who] signs in with the account in it. */
    suspend fun arrive(uri: Uri, who: suspend (ParadoxId?) -> Unit) {
        val file = File(context.cacheDir, "arriving")
        try {
            val inside = runCatching { context.contentResolver.openInputStream(uri)!!.use { from -> file.outputStream().use { from.copyTo(it) } } }.map { SaveFile.look(file) }.getOrNull()
            who(inside?.id)
            if (inside?.id == null || inside.games.isEmpty()) return
            vm.tell("Bringing your saves back")
            val done = runCatching { take(file, inside, false) }
            vm.tell(null)
            vm.showBanner(if (done.isSuccess) "Welcome back, @${inside.id.name}. Your saves are here." else "Your saves are not here yet. ${Trouble.why(done.exceptionOrNull())}")
        } finally { file.delete() }
    }

    fun moving(): Sheet {
        val follows = closed() == null
        return Sheet("Move to another device", "Whoever has this file is you. Never send it to anyone.", listOfNotNull(
            vm.people.id?.let { id -> SheetRow("id", "Only your account", if (follows) "What is in the cloud follows by itself." else "Your saves stay here.") { vm.people.saveFile(id) { ok -> vm.showBanner(if (ok) "Saved. Open this file on the other device." else "The file was not saved.") } } },
            SheetRow("all", if (vm.people.id == null) "Your saves" else "Your account and your saves", "One file with everything. Open it on the other device, and go on there.") { export(null, move = true) }
        ).let { if (follows) it else it.reversed() })
    }

    companion object {
        private const val ON = "cloud_on"
        private const val OUT = "cloud_out"
        private const val DEVICE = "cloud_device"
        private const val SURE = "Press again to go back to it"
        private const val SOON_MS = 12_000L
        private const val LATER_MS = 30_000L
        private const val ANSWER_MS = 6_000L
        private const val NO_LINE = "The cloud can't be reached right now."
        private const val CLOSE_FIRST = "Close the game first."
        const val STAYS_HERE = "They stay on this device. Its worlds are too big for the cloud."
        const val BIG_WORLDS = "Its worlds are too big for the cloud. Save them to a file instead."
        fun size(room: Pair<Long, Long>) = "${formatByteSize(room.first)} of ${formatByteSize(room.second)}"
    }
}
