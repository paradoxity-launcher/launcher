// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.bring

import android.content.ContentResolver
import android.database.ContentObserver
import android.net.Uri
import android.provider.MediaStore
import com.paradox.launcher.gpack.GpackReader
import com.paradox.launcher.library.FileSearch
import com.paradox.launcher.library.QuietFolders
import com.paradox.launcher.model.GameEntry
import java.io.File

/**
 * Packs that lie somewhere else on this device than in the folders for games.
 *
 * [storages]: the phone's own, and a memory card. [listed]: what Android's own list of files knows, anywhere on the device ([FileList]).
 * [own]: the folders for games. [quiet]: big folders where there was nothing the last time.
 */
class Elsewhere(private val storages: () -> List<File>, private val listed: () -> List<File>, private val own: () -> List<File>, private val quiet: QuietFolders? = null) {
    @Volatile private var walked = emptyList<File>()

    /** Looks into every folder there is. Android's list doesn't hear of everything that other programs copy or move. It may take seconds. */
    fun walk() {
        fun under(folder: File) = FileSearch.files(folder, DEEP, { it != "Android" }, quiet, GpackReader::isPackName)
        walked = storages().flatMap { under(it) + under(File(it, "Android/media")) }
    }

    /** Takes milliseconds. */
    fun files(): List<File> {
        val places = storages(); val mine = own()
        val direct = places.asSequence().flatMap { s ->
            FileSearch.files(s, 1, wanted = GpackReader::isPackName) +
                s.list().orEmpty().asSequence().filter { it.lowercase() in ARRIVALS }.flatMap { FileSearch.files(File(s, it), LEVELS, wanted = GpackReader::isPackName) }
        }
        return (direct + listed() + walked).distinctBy { it.path.lowercase() }
            .filter { f -> GpackReader.isPackName(f.name) && mine.none { f.startsWith(it) } && way(f, places)?.let(::free) == true && f.isFile }.toList()
    }

    /** It came in a folder for downloads. Anywhere else somebody may have put it on purpose, or another device shares that folder. */
    fun arrived(file: File): Boolean = way(file, storages())?.let { it.size == 1 || it[0].lowercase() in ARRIVALS || it[0] == "Android" && it[1] == "media" } == true

    /** The folders from the storage down to the file, and its name. Null: it is on none of them. */
    private fun way(file: File, places: List<File>): List<String>? = places.firstOrNull { file.startsWith(it) }?.let { file.toRelativeString(it).replace('\\', '/').split('/') }

    /** What is in the bin or still on its way has a dot in front. A folder of ours belongs to somebody: another copy of the launcher, or the saves. */
    private fun free(way: List<String>) = way.none { it.startsWith(".") || it.startsWith("ParadoxGames", true) || it.startsWith("ParadoxSaves", true) }

    private companion object {
        /** Where browsers, chats and other devices put what somebody gets. */
        val ARRIVALS = listOf("download", "downloads", "bluetooth", "telegram")
        const val LEVELS = 3
        const val DEEP = 9
    }
}

/** Android's own list of files. One question to it covers the whole device, and nobody has to read through every folder. */
class FileList(private val resolver: ContentResolver) {
    @Volatile private var stirred = true
    @Volatile private var last = emptyList<File>()
    private val observer = object : ContentObserver(null) { override fun onChange(self: Boolean, uri: Uri?) { stirred = true } }

    /** Hears of changes only while somebody looks at the launcher. */
    fun watch(on: Boolean) {
        runCatching { if (on) resolver.registerContentObserver(ALL, true, observer) else resolver.unregisterContentObserver(observer) }
        stirred = true
    }

    fun packs(): List<File> {
        if (!stirred) return last
        stirred = false
        @Suppress("DEPRECATION") val path = MediaStore.Files.FileColumns.DATA
        last = runCatching {
            resolver.query(ALL, arrayOf(path), "$path LIKE '%.paradox' OR $path LIKE '%.gpack'", null, null)
                ?.use { c -> buildList { while (c.moveToNext()) c.getString(0)?.let { add(File(it)) } } }
        }.getOrNull().orEmpty()
        return last
    }

    private companion object { val ALL: Uri = MediaStore.Files.getContentUri("external") }
}

/**
 * Games that lie somewhere else on this device come into the library by themselves. What came into a folder for downloads is taken without a question. About a game that lies anywhere else the launcher asks,
 * once. Nothing that can be played is ever replaced without a yes, and what the player took out of the library doesn't come back by itself.
 *
 * [record]: what was left where it is, and what the library had. [pack]: what a file is. It throws [NotTaken] when it can't be taken.
 */
class Arrivals(private val record: File, private val arrived: (File) -> Boolean, private val pack: (File) -> Brought?) {
    /** [sure]: it comes in without a question. */
    class Found(val file: File, val what: Brought, val sure: Boolean)
    /**
     * It can't be taken, and [why]. [what]: the game in it, when that much can be read. [tell]: it would have come in by itself or been offered, so
     * the player hears once why it doesn't. Otherwise they would wait for something that never happens.
     */
    class Refused(val file: File, val why: String, val what: Brought.Game?, val tell: Boolean) {
        /** Somebody may still be writing it, and what makes it good comes last. */
        fun fresh(now: Long): Boolean = now - file.lastModified() in -QUIET..QUIET
    }
    class Look(val found: List<Found>, val refused: List<Refused>)

    /** Files that stay where they are. */
    private val left = LinkedHashSet<String>()
    /** Files the library had. One that lies elsewhere now was put there by the player. */
    private val had = LinkedHashSet<String>()

    init {
        runCatching { record.readLines() }.getOrNull()?.forEach { l -> if (l.startsWith("L ")) left += l.drop(2) else if (l.startsWith("G ")) had += l.drop(2) }
    }

    /** What of [files] could come in, the best one of each game. [asked]: the player wants to see everything, also what was left before. */
    @Synchronized fun look(files: List<File>, asked: Boolean = false): Look {
        val refused = mutableListOf<Refused>()
        val found = files.filter { asked || place(it) !in left && shape(it) !in had }.mapNotNull { f ->
            try {
                val what = pack(f)
                if (what == null && asked) refused += Refused(f, "This file is damaged or not complete. Get it again.", null, false)
                what?.let { wanted(f, it, asked) }
            } catch (e: NotTaken) {
                refused += Refused(f, e.message.orEmpty(), e.game, arrived(f) && e.game?.let { wanted(f, it, false) } != null); null
            }
        }
        val best = found.groupBy { idOf(it.what) }.map { (_, same) -> same.sortedWith(ORDER).first() }
        return Look(best.sortedBy { !it.sure }, refused)
    }

    private fun wanted(file: File, what: Brought, asked: Boolean): Found? = when (what) {
        is Brought.Game -> {
            val (new, has) = what.entry to what.has
            when {
                has == null -> Found(file, what, asked || arrived(file))
                // The one that is here can't be started: it is damaged, or somebody changed it.
                !has.sound -> Found(file, what, asked || arrived(file))
                // The one that is here can't be played yet, and this one brings everything.
                (has.needsDisc || has.needsCopy) && complete(new) -> Found(file, what, asked || arrived(file))
                // A newer one is offered, as long as it needs nothing that the old one didn't, or finds it in there.
                newer(new.version, has.version) && (complete(new) || has.whole || new.requiresDisc == has.requiresDisc && new.sameCopy(has)) -> Found(file, what, false)
                else -> null
            }
        }
        is Brought.Part -> Found(file, what, asked || arrived(file))
        is Brought.Copy -> if (what.game?.needsCopy == true) Found(file, what, asked || arrived(file)) else null
        else -> null
    }

    /** They stay where they are, and the launcher doesn't come back to them by itself. */
    @Synchronized fun leave(files: List<File>) { if (left.addAll(files.map(::place))) save() }

    /** What the library has now. */
    @Synchronized fun here(files: List<File>) { if (had.addAll(files.map(::shape))) save() }

    /** The player removes a game: what else of it lies around must not bring it back a moment later. The same file can come again one day. */
    @Synchronized fun gone(id: String, file: File, elsewhere: List<File>) {
        had -= shape(file)
        left += elsewhere.filter { f -> runCatching { pack(f) }.getOrNull()?.let(::idOf) == id }.map(::place)
        save()
    }

    private fun save() {
        for (all in listOf(left, had)) while (all.size > MOST) all.remove(all.first())
        val next = File(record.path + ".new")
        runCatching { next.writeText(left.joinToString("") { "L $it\n" } + had.joinToString("") { "G $it\n" }); next.renameTo(record) || record.delete() && next.renameTo(record) }
    }

    private fun place(f: File) = "${f.path}|${shape(f)}"
    private fun shape(f: File) = "${f.length()}|${f.lastModified()}"

    companion object {
        private const val MOST = 400
        /** Nobody writes a file any more that was left alone this long. */
        const val QUIET = 30_000L
        private fun idOf(b: Brought) = when (b) { is Brought.Game -> b.entry.id; is Brought.Copy -> b.id; is Brought.Part -> b.entry.id; else -> "" }
        private fun complete(g: GameEntry) = g.whole
        private val ORDER = compareBy<Found>({ (it.what as? Brought.Game)?.entry?.let(::complete) == false }, { !it.sure })
            .then(Comparator { a, b -> compareNumbers(versionOf(b), versionOf(a)) }).thenByDescending { it.file.lastModified() }
        private fun versionOf(f: Found) = ((f.what as? Brought.Game)?.entry ?: (f.what as? Brought.Part)?.entry)?.version.orEmpty()

        /** 1.37.0-android.19 comes after 1.37.0-android.18, and 1.10 after 1.9. */
        fun newer(a: String, than: String): Boolean = compareNumbers(a, than) > 0
        fun compareNumbers(a: String, b: String): Int {
            fun of(v: String) = Regex("\\d{1,9}").findAll(v).map { it.value.toInt() }.toList()
            val (x, y) = of(a) to of(b)
            for (i in 0 until maxOf(x.size, y.size)) (x.getOrElse(i) { 0 }).compareTo(y.getOrElse(i) { 0 }).let { if (it != 0) return it }
            return 0
        }
    }
}
