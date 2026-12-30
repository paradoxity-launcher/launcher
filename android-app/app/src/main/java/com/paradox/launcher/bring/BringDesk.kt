// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.bring

import android.app.Application
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.system.Os
import com.paradox.launcher.BuildConfig
import com.paradox.launcher.account.ParadoxId
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.ModEntry
import com.paradox.launcher.model.formatByteSize
import com.paradox.launcher.model.momentOf
import com.paradox.launcher.saves.SaveFile
import com.paradox.launcher.settings.storageGranted
import com.paradox.launcher.sheet.Sheet
import com.paradox.launcher.sheet.SheetController
import com.paradox.launcher.sheet.SheetLine
import com.paradox.launcher.sheet.SheetRow
import com.paradox.launcher.social.MultiplayerController
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the desk needs from the launcher around it. */
interface BringWork {
    val games: List<GameEntry>
    /** The game of the list that wants this disc. */
    fun offered(disc: String): Offered?
    fun offeredGame(id: String): Offered?
    fun get(id: String)
    fun say(message: String)
    /** Null: it is over. */
    fun progress(message: String?)
    fun rescan()
    fun attach(game: String, mod: ModEntry, asked: String)
    suspend fun build(game: GameEntry, disc: File)
    /** Compares a player's copy with what the game needs, and puts it in its place. Null: it fits. */
    suspend fun fit(game: GameEntry, file: File): String?
    /** Who the player is on this device. */
    val me: ParadoxId?
    fun account(id: ParadoxId): Boolean
    /** Puts back what is in such a file. [account]: the one in it, too. */
    fun saves(file: File, inside: SaveFile.Inside, account: Boolean)
    fun trouble(e: Throwable): String

    data class Offered(val id: String, val title: String, val size: Long)
}

/** Asks about a file somebody brings, and then takes it. The rules are in [Bringer]. */
class BringDesk(private val app: Application, private val scope: CoroutineScope, private val sheets: SheetController, private val bringer: Bringer, private val work: BringWork) {
    /** A disc that waits for its game to arrive: the game's name and where the disc lies. */
    private var waiting: Pair<String, File>? = null

    /** The folder for games: the player's own one, or the app's as long as it may not see that. */
    @Suppress("DEPRECATION")
    private fun home(): File = (if (storageGranted()) File(Environment.getExternalStorageDirectory(), BuildConfig.GAMES) else app.getExternalFilesDir("ports") ?: File(app.filesDir, "ports")).apply { mkdirs() }

    /** [asked]: the game whose page the player came from. */
    fun open(uri: Uri, asked: String? = null) {
        scope.launch(Dispatchers.IO) {
            val source = runCatching { sourceOf(uri) }.getOrNull() ?: return@launch work.say("This file can't be opened.")
            open(source, asked)
        }
    }

    suspend fun open(from: Source, asked: String? = null) {
        val source = if (from.path == null && runCatching { SaveFile.begins(from.open()) }.getOrDefault(false)) fetched(from) ?: return else from
        val what = try { bringer.look(source) } catch (e: IOException) { return work.say(whyNot(e)) }
        // Whoever pressed "Add disc" or "Import a mod" has said yes already.
        when {
            what is Brought.Disc && what.game != null && what.game.id == asked -> work.build(what.game, source.path!!)
            what is Brought.Mod && asked != null || what is Brought.Copy && what.game != null && what.game.id == asked -> place(source, what, asked)
            else -> question(source, what, asked)?.let { ask(it) }
        }
    }

    /** A file with saves that only comes as a stream. It waits in a corner of the launcher until the player has answered. */
    private suspend fun fetched(s: Source): Source? {
        val corner = File(app.cacheDir, "brought").apply { deleteRecursively(); mkdirs() }
        var file: File? = null
        guarded { file = bringer.take(s, File(corner, "saves"), progress = told("your saves", "Copying")) }
        return file?.let { f -> Source(s.name, f.length(), f) { f.inputStream() } }
    }

    private suspend fun ask(sheet: Sheet) = withContext(Dispatchers.Main) { sheets.open { sheet } }

    /** What it is, and what a yes does. Null: something was said already. */
    fun question(s: Source, what: Brought, asked: String?): Sheet? {
        val moves = s.path != null && s.path.canonicalFile.startsWith(home().canonicalFile.parentFile ?: home())
        val way = if (moves) "It moves into your ${home().name} folder." else "It is copied into your ${home().name} folder."
        fun yes(label: String, run: suspend () -> Unit) = SheetRow("yes", label) { scope.launch(Dispatchers.IO) { run() } }
        fun ask(title: String, text: String, vararg lines: String, yes: SheetRow) = Sheet(title, text, listOf(yes, SheetRow("no", "Not now") {}), guardMs = MultiplayerController.GUARD_MS, question = true, lines = lines.filter { it.isNotEmpty() }.map { SheetLine(it, true) })
        return when (what) {
            is Brought.Game -> {
                val e = what.entry; val has = what.has
                val here = has != null && s.path != null && has.archivePath?.let { File(it).canonicalPath == s.path.canonicalPath } == true
                when {
                    here -> { work.say("${e.title} is in your games already."); null }
                    has == null -> ask("Add ${e.title}?", way, sized(s, e.version), yes = yes("Add") { place(s, what, asked) })
                    has.build.isNotEmpty() && has.build == e.build -> ask("You have ${e.title} already", "Taking it again only helps when the one you have is damaged. Your saves stay.", "This is the same version.", yes = yes("Take it again") { place(s, what, asked) })
                    else -> ask("Replace ${e.title}?", "Your saves stay.", "You have ${has.version.ifBlank { "another version" }}, this is ${e.version.ifBlank { "another one" }}.", yes = yes("Replace") { place(s, what, asked) })
                }
            }
            is Brought.Mod -> {
                val to = what.mod.target.takeIf { t -> work.games.any { it.id == t } } ?: asked
                when {
                    to != null -> ask("Add ${what.mod.name}?", "A mod for ${work.games.firstOrNull { it.id == to }?.title ?: "this game"}. You can turn it off under Mods.", yes = yes("Add") { place(s, what, to) })
                    what.mod.target.isNotEmpty() -> { work.say("${what.mod.name} is a mod for a game that isn't on this device."); null }
                    // It doesn't say, so the player does.
                    else -> Sheet("Which game is ${what.mod.name} for?", "It shows up under Mods there.", work.games.filter { !it.remote && !it.isDemoEntry }.map { g -> SheetRow(g.id, g.title) { scope.launch(Dispatchers.IO) { place(s, what, g.id) } } })
                }
            }
            is Brought.Extra -> ask("Add ${what.title}?", way, yes = yes("Add") { place(s, what, asked) })
            is Brought.Disc -> {
                val g = what.game; val offer = if (g == null) work.offered(what.id) else null
                val wants = work.games.firstOrNull { it.id == asked && it.needsDisc }
                when {
                    // They pressed "Add disc" on a game and picked the disc of another one.
                    wants != null && g?.id != asked -> { work.say("This is another disc (${what.id}). ${wants.title} needs ${discName(wants)}."); null }
                    g != null && !g.needsDisc -> { work.say("${g.title} has its disc already. You can play."); null }
                    g != null -> ask("Use this disc for ${g.title}?", "Paradox takes what the game needs out of it, once. Your file stays as it is.", yes = yes("Use it") { work.build(g, s.path!!) })
                    offer != null -> ask("Get ${offer.title} for this disc?", "Paradox has the game for it. When it is here, your disc is read. Your file stays as it is.", formatByteSize(offer.size), yes = yes("Get it") { waiting = offer.id to s.path!!; work.get(offer.id) })
                    else -> { work.say("Paradox has no game for this disc (${what.id})."); null }
                }
            }
            is Brought.Copy -> {
                val g = what.game; val offer = if (g == null) work.offeredGame(what.id) else null
                when {
                    g != null -> ask("Use this copy for ${g.title}?", "It is compared with everything the game needs, once. $way", sized(s, ""), yes = yes("Use it") { place(s, what, g.id) })
                    offer != null -> { work.say("Get ${offer.title} first, then bring this file."); null }
                    else -> { work.say("This is made of somebody's own copy of a game that isn't on this device."); null }
                }
            }
            is Brought.Saves -> {
                val games = what.inside.games; val id = what.inside.id; val me = work.me
                val moves = id != null && id.publicKey != me?.publicKey
                val back = if (games.size == 1) "Bring back the save of ${games[0].title}?" else "Bring back the saves of ${games.size} games?"
                Sheet(if (moves) "Go on as @${id!!.name}?" else back, "What you have here now is backed up first." + if (moves && me != null) " ${keep(me)}" else "", listOfNotNull(
                    yes(if (moves) "Yes, with everything" else "Bring back") { takeSaves(s, what.inside, moves) },
                    SheetRow("saves", "Only the saves") { scope.launch(Dispatchers.IO) { takeSaves(s, what.inside, false) } }.takeIf { moves && games.isNotEmpty() },
                    SheetRow("no", "Not now") {}
                ), guardMs = MultiplayerController.GUARD_MS, question = true, lines = (games.take(4).map { g -> "${g.title}, ${momentOf(g.at)}" } + if (games.size > 4) listOf("And ${games.size - 4} more") else emptyList()).map { SheetLine(it) })
            }
            is Brought.Account -> work.me.let { me ->
                if (me?.publicKey == what.id.publicKey) { work.say("You are @${me.name} already."); null }
                else ask("Go on as @${what.id.name}?", if (me == null) "It is your account on every device." else keep(me), yes = yes("Yes") { work.say(if (work.account(what.id)) "Welcome back, @${what.id.name}." else "The account can't be kept. The storage is full.") })
            }
            is Brought.Zipped -> ask(if (what.disc) "Use the disc in this zip?" else "Add the game in this zip?", if (what.disc) "It is unpacked for a moment, and your zip stays as it is." else "Your zip stays as it is.",
                File(what.inside).name + if (what.size > 0) ", " + formatByteSize(what.size) else "", yes = yes(if (what.disc) "Use it" else "Add") { unpack(s, what, asked) })
            Brought.Unseen -> ask("Add ${s.name}?", way, sized(s, ""), yes = yes("Add") { unpack(s, null, asked) })
        }
    }

    private fun keep(me: ParadoxId) = "You are @${me.name} here. Keep that ID file, or you can't come back to it."

    private suspend fun takeSaves(s: Source, inside: SaveFile.Inside, account: Boolean) = guarded {
        work.progress("Bringing your saves back")
        work.saves(s.path!!, inside, account)
        File(app.cacheDir, "brought").deleteRecursively()
        work.say(if (account) "Welcome back, @${inside.id!!.name}." else if (inside.games.size == 1) "Your save is back." else "Your saves are back.")
    }

    /** What a game asks for, as its player would look for it. */
    private fun discName(g: GameEntry) = runCatching { org.json.JSONObject(g.requiresDisc) }.getOrNull()?.let { d -> listOf(d.optString("title"), d.optString("id").let { if (it.isEmpty()) "" else "($it)" }).filter { it.isNotEmpty() }.joinToString(" ") }.orEmpty().ifBlank { "its own disc" }

    private fun sized(s: Source, version: String) = listOf(version.takeIf { it.isNotBlank() }?.let { "Version $it" }, s.size.takeIf { it > 0 }?.let(::formatByteSize)).filterNotNull().joinToString(", ")

    /** Takes something that was looked at already. */
    private suspend fun place(s: Source, what: Brought, asked: String?) = guarded {
        when (what) {
            is Brought.Game -> {
                val to = what.has?.archivePath?.let(::File) ?: File(home(), Bringer.safeName(s.name).let { if (it.endsWith(".paradox", true) || it.endsWith(".gpack", true)) it else "$it.paradox" })
                copy(s, to, what.entry.title)
                work.rescan()
                work.say("${what.entry.title} is in your games.")
            }
            is Brought.Mod -> {
                val game = if (what.mod.target.isEmpty() || what.mod.target == asked) asked!! else what.mod.target
                if (work.games.none { it.id == game }) throw NotTaken("${what.mod.name} is for a game that isn't on this device.")
                val to = File(File(app.filesDir, "mods/$game").apply { mkdirs() }, Bringer.safeName(s.name))
                copy(s, to, what.mod.name, stays = true)
                work.attach(game, what.mod.copy(path = to.absolutePath, enabled = true), asked!!)
            }
            is Brought.Copy -> work.fit(what.game!!, s.path!!).let { why -> if (why == null) work.say("${what.game.title} is ready to play.") else if (!why.contains("cancelled")) throw NotTaken("This copy doesn't fit ${what.game.title}: ${why.trimEnd('.')}.") }
            is Brought.Extra -> { copy(s, File(File(home(), "mods").apply { mkdirs() }, Bringer.safeName(s.name)), what.title); work.rescan(); work.say("${what.title} is added.") }
            else -> {}
        }
    }

    /** Brings it here first, because nobody could look into it where it is. Then it is looked at like any other. */
    private suspend fun unpack(s: Source, zip: Brought.Zipped?, asked: String?) = guarded {
        val name = Bringer.safeName(zip?.inside ?: s.name)
        val here = File(home(), ".brought").apply { mkdirs() }
        val file = File(here, name)
        try {
            bringer.take(s, file, zip, told(File(name).nameWithoutExtension, if (zip == null) "Copying" else "Unpacking"))
            work.progress(null)
            val now = Source(name, file.length(), file) { file.inputStream() }
            when (val what = bringer.look(now)) {
                is Brought.Disc -> if (what.game?.needsDisc == true) work.build(what.game, file) else question(now, what, asked)?.let { throw NotTaken("Get the game for this disc first, then bring the disc.") }
                is Brought.Mod -> if (asked ?: what.mod.target.takeIf { t -> work.games.any { it.id == t } } != null) place(now, what, asked ?: what.mod.target) else throw NotTaken("Add this mod on the Mods page of its game.")
                is Brought.Copy -> if (what.game != null) place(now, what, what.game.id) else question(now, what, asked)
                is Brought.Zipped, Brought.Unseen -> throw NotTaken("There is another zip in this zip. Unpack it first.")
                else -> place(now, what, asked)
            }
        } finally {
            here.deleteRecursively()
        }
    }

    /** The library changed: a disc may have been waiting for its game. */
    fun arrived(games: List<GameEntry>) {
        val (id, disc) = waiting ?: return
        val g = games.firstOrNull { it.id == id && !it.remote && it.archivePath != null } ?: return
        waiting = null
        if (g.needsDisc) scope.launch(Dispatchers.IO) { work.build(g, disc) }
    }

    /** [stays]: a mod is copied, because people keep theirs in a folder of their own. */
    private fun copy(s: Source, to: File, title: String, stays: Boolean = false) =
        bringer.take(if (stays && s.path != null) Source(s.name, s.size, null) { s.path.inputStream() } else s, to, progress = told(title, "Copying"))

    private fun told(title: String, doing: String): (Float) -> Boolean {
        var last = -1
        return { share -> (share * 100).toInt().let { if (it != last) { last = it; work.progress(if (it > 0) "$doing $title: $it%" else "$doing $title") } }; true }
    }

    private suspend fun guarded(run: suspend () -> Unit) {
        try { run() } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; work.say(whyNot(e)) } finally { work.progress(null) }
    }
    private fun whyNot(e: Throwable) = if (e is NotTaken) e.message.orEmpty() else "Not added. ${work.trouble(e)}"

    // ---- Where a file really is --------------------------------------------------------------

    private fun sourceOf(uri: Uri): Source {
        if (uri.scheme != "content" && uri.scheme != "file") throw IOException("not a file")
        var name = uri.lastPathSegment.orEmpty().substringAfterLast('/'); var size = 0L
        if (uri.scheme == "content") app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst()) { it.getString(0)?.let { n -> name = n }; if (!it.isNull(1)) size = it.getLong(1) }
        }
        val path = (if (uri.scheme == "file") uri.path?.let(::File) else byDocument(uri) ?: byHandle(uri))?.takeIf { it.isFile && it.canRead() }?.canonicalFile
        // Another app may only hand over what it could give anybody: never a file of the launcher itself.
        if (path != null && (path.startsWith(app.dataDir.canonicalFile) || path.startsWith(File("/data")) || path.startsWith(File("/proc")))) throw IOException("not a file of the player's")
        if (path == null && uri.scheme == "file") throw IOException("can't be read")
        return Source(name, path?.length() ?: size, path) { path?.inputStream() ?: app.contentResolver.openInputStream(uri) ?: throw IOException("nothing there") }
    }

    private fun byDocument(uri: Uri): File? = runCatching {
        val id = DocumentsContract.getDocumentId(uri)
        if (id.startsWith("raw:")) return@runCatching File(id.removePrefix("raw:"))
        val (volume, rest) = id.split(':', limit = 2)
        @Suppress("DEPRECATION")
        File(if (volume == "primary") Environment.getExternalStorageDirectory() else File("/storage/$volume"), rest).takeIf { it.isFile }
    }.getOrNull()

    /** File managers hand over their own addresses. The open file knows where it lies. */
    private fun byHandle(uri: Uri): File? = runCatching {
        app.contentResolver.openFileDescriptor(uri, "r")?.use { File(Os.readlink("/proc/self/fd/${it.fd}")) }?.takeIf { it.path.startsWith("/storage/") }
    }.getOrNull()
}
