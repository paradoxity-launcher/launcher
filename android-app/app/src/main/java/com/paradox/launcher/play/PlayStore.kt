// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.play

import com.paradox.launcher.model.AchievementItem
import com.paradox.launcher.settings.Tune
import com.paradox.launcher.settings.Tuned
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

/**
 * What playing leaves behind, in `filesDir/play`. The game runs in its own process and may end at
 * any moment, so each file has one writer:
 *
 * - `<game>.launch.json`: the launcher, right before a start. The game's process reads it.
 * - `<game>.<time>.log`: the game's process, one line per event, never rewritten. A line cut off by
 *   a crash is ignored, everything before it counts.
 * - `<game>.kept.json`: the launcher, what it made of the logs.
 */
class PlayFiles(filesDir: File) {
    val dir = File(filesDir, "play")
    /** The id itself where it can be a file name; else made safe, with something of the original so two never meet. */
    private fun name(id: String): String {
        val safe = id.replace(Regex("[^A-Za-z0-9_-]"), "_").take(80)
        return if (safe == id) id else safe + "-" + Integer.toHexString(id.hashCode())
    }
    fun launch(id: String) = File(dir, name(id) + ".launch.json")
    fun kept(id: String) = File(dir, name(id) + ".kept.json")
    fun log(id: String, at: Long) = File(dir, "${name(id)}.$at.log")
    fun startOf(log: File): Long = log.name.removeSuffix(".log").substringAfterLast('.').toLongOrNull() ?: 0
    val anyLogs: Boolean get() = dir.list().orEmpty().any { it.endsWith(".log") }
    fun logs(id: String): List<File> = dir.listFiles { f -> f.name.startsWith(name(id) + ".") && f.name.endsWith(".log") }.orEmpty().sortedBy { it.name }

    companion object {
        /** Whole or not at all, also when the process dies halfway. */
        fun writeWhole(file: File, text: String) {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + "." + System.nanoTime() + ".tmp")
            try {
                FileOutputStream(tmp).use { it.write(text.toByteArray(Charsets.UTF_8)); it.fd.sync() }
                if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
            } finally { tmp.delete() }
        }

        fun readJson(file: File): JSONObject? = runCatching { JSONObject(file.readText()) }.getOrNull()
    }
}

/** One thing that happened while a game ran. */
sealed interface PlayEvent {
    /** The game showed its first picture: these settings work. */
    data object Picture : PlayEvent
    data class Unlock(val id: String, val title: String, val points: Int, val at: Long) : PlayEvent
    /** Time in front of the player, since the last one of these. */
    data class Time(val seconds: Int) : PlayEvent
    data class Measured(val pace: Pace) : PlayEvent
    /** A setting changed in the menu over the game. */
    data class Changed(val tune: Tune) : PlayEvent
    /** The player wants [game] started when this one is gone: itself again, or a friend's. [plain]: without its mods. */
    data class Next(val game: String, val plain: Boolean, val at: Long, /** To play in this friend's game. */ val visit: String = "") : PlayEvent

    /** The last line of a game that was left in order. One that crashed doesn't get to it. */
    data object Left : PlayEvent

    fun toJson(): JSONObject = when (this) {
        Left -> JSONObject().put("e", "left")
        Picture -> JSONObject().put("e", "picture")
        is Unlock -> JSONObject().put("e", "unlock").put("id", id).put("title", title).put("points", points).put("at", at)
        is Time -> JSONObject().put("e", "time").put("s", seconds)
        is Measured -> JSONObject().put("e", "pace").put("pictures", pace.pictures).put("s", pace.seconds).put("low", pace.low)
        is Changed -> JSONObject().put("e", "tune").put("tune", tune.toJson())
        is Next -> JSONObject().put("e", "next").put("game", game).put("plain", plain).put("at", at).put("visit", visit)
    }

    companion object {
        fun of(o: JSONObject): PlayEvent? = when (o.optString("e")) {
            "left" -> Left
            "picture" -> Picture
            "unlock" -> o.optString("id").takeIf { it.isNotBlank() }?.let { Unlock(it, o.optString("title"), o.optInt("points"), o.optLong("at")) }
            "time" -> Time(o.optInt("s").coerceIn(0, 24 * 3600))
            "pace" -> Measured(Pace(o.optDouble("pictures", 0.0), o.optDouble("s", 0.0), o.optInt("low"))).takeIf { it.pace.seconds > 0 && it.pace.pictures.isFinite() }
            "tune" -> o.optJSONObject("tune")?.let(Tune::of)?.let(::Changed)
            "next" -> o.optString("game").takeIf { it.isNotBlank() }?.let { Next(it, o.optBoolean("plain"), o.optLong("at"), o.optString("visit")) }
            else -> null
        }
    }
}

/** The game's side. Usable from any thread; a line is safe from a crash as soon as [add] returns. */
class PlayLog(private val file: File) {
    @Synchronized fun add(e: PlayEvent) {
        runCatching {
            file.parentFile?.mkdirs()
            FileOutputStream(file, true).use { it.write((e.toJson().toString() + "\n").toByteArray(Charsets.UTF_8)) }
        }
    }
}

/** An achievement the player has, kept with its text so it stays readable if the game's list changes. */
data class Unlocked(val title: String, val points: Int, val at: Long)

/** How a game ran with exactly these settings ([key]) in this version ([build]). */
data class Measurement(val key: String, val build: String, val pace: Pace)

/** The game's list with what the player has. What the game unlocked without listing it comes last. */
fun List<AchievementItem>.with(record: PlayRecord): List<AchievementItem> {
    val listed = map { a -> a.copy(unlockedAtMs = record.unlocked[a.id]?.at ?: 0L) }
    val known = mapTo(HashSet()) { it.id }
    return listed + record.unlocked.filterKeys { it !in known }.map { (id, u) -> AchievementItem(id, u.title.ifBlank { id }, "", u.points, unlockedAtMs = u.at) }
}

/** What the launcher knows from all sessions of one game. */
data class PlayRecord(
    val unlocked: Map<String, Unlocked> = emptyMap(),
    /** The newest first. */
    val measured: List<Measurement> = emptyList(),
    /** The last settings that reached the first picture. */
    val good: Tuned? = null,
    /** Seconds played that are not a whole minute yet. */
    val spareSeconds: Int = 0
) {
    /** What was measured with these settings, if it was long enough to mean something. */
    fun paceFor(key: String): Pace? = measured.firstOrNull { it.key == key }?.pace?.takeIf { it.seconds >= 60 }

    fun toJson(): JSONObject = JSONObject()
        .put("unlocked", JSONObject().apply { unlocked.forEach { (id, u) -> put(id, JSONObject().put("title", u.title).put("points", u.points).put("at", u.at)) } })
        .put("measured", JSONArray().apply { measured.forEach { m ->
            put(JSONObject().put("key", m.key).put("build", m.build).put("pictures", m.pace.pictures).put("s", m.pace.seconds).put("low", m.pace.low)) } })
        .put("spare", spareSeconds)
        .apply { good?.let { put("good", it.toJson()) } }

    companion object {
        fun of(o: JSONObject): PlayRecord {
            val u = o.optJSONObject("unlocked") ?: JSONObject()
            val m = o.optJSONArray("measured") ?: JSONArray()
            return PlayRecord(
                unlocked = u.keys().asSequence().mapNotNull { id -> u.optJSONObject(id)?.let { id to Unlocked(it.optString("title"), it.optInt("points"), it.optLong("at")) } }.toMap(),
                measured = (0 until m.length()).mapNotNull { m.optJSONObject(it) }
                    .map { Measurement(it.optString("key"), it.optString("build"), Pace(it.optDouble("pictures", 0.0), it.optDouble("s", 0.0), it.optInt("low"))) },
                good = o.optJSONObject("good")?.let(Tuned::of),
                spareSeconds = o.optInt("spare")
            )
        }

        const val KEPT_MEASUREMENTS = 8
    }
}

/** One start of a game, from its first line to its last. */
data class Session(val at: Long, val build: String, val driver: String, val seconds: Int, val pace: Pace?, /** False: it ended without saying so. */ val left: Boolean)

/** What one look at the logs brought. */
class PlayNews(
    val minutes: Int, val unlocked: List<PlayEvent.Unlock>, val changes: List<Tune>,
    /** When the newest session began that showed a picture; 0 for none. A start that failed is no playing. */
    val playedAt: Long,
    val next: PlayEvent.Next? = null,
    /** The session that is over since the last look. */
    val over: Session? = null
) {
    val reachedPicture get() = playedAt > 0
    val isEmpty get() = minutes == 0 && unlocked.isEmpty() && changes.isEmpty() && !reachedPicture && next == null && over == null
}

/** The launcher's side: writes what a start needs, reads what the game left, keeps the record. */
class PlayStore(filesDir: File) {
    val files = PlayFiles(filesDir)

    @Synchronized fun record(id: String): PlayRecord = PlayFiles.readJson(files.kept(id))?.let { runCatching { PlayRecord.of(it) }.getOrNull() } ?: PlayRecord()

    /** What another device knew. Whoever earned something has it everywhere, since the day it was earned first. */
    @Synchronized fun learn(id: String, unlocked: JSONObject) {
        val kept = PlayFiles.readJson(files.kept(id)) ?: JSONObject()
        val mine = runCatching { PlayRecord.of(kept) }.getOrDefault(PlayRecord())
        val more = PlayRecord.of(JSONObject().put("unlocked", unlocked)).unlocked.filter { (k, u) -> mine.unlocked[k].let { it == null || u.at in 1 until it.at } }
        if (more.isNotEmpty()) PlayFiles.writeWhole(files.kept(id), kept.put("unlocked", mine.copy(unlocked = mine.unlocked + more).toJson().getJSONObject("unlocked")).toString())
    }

    /** Before a start. [extra] is anything else the menu over the game shows. */
    fun begin(id: String, at: Long, build: String, paceKey: String, tuned: Tuned, extra: JSONObject = JSONObject()) =
        PlayFiles.writeWhole(files.launch(id), extra.put("at", at).put("build", build).put("paceKey", paceKey).put("tuned", tuned.toJson()).toString())

    /**
     * Takes in what the game wrote since the last look. While the game still runs ([alive]) its log
     * stays, and only the new lines are read next time.
     */
    @Synchronized fun collect(id: String, alive: Boolean): PlayNews {
        val logs = files.logs(id)
        if (logs.isEmpty()) return PlayNews(0, emptyList(), emptyList(), 0)
        val launch = PlayFiles.readJson(files.launch(id))
        val kept = PlayFiles.readJson(files.kept(id)) ?: JSONObject()
        val read = kept.optJSONObject("read") ?: JSONObject()
        var rec = runCatching { PlayRecord.of(kept) }.getOrDefault(PlayRecord())
        var seconds = rec.spareSeconds
        val news = mutableListOf<PlayEvent.Unlock>()
        val changes = mutableListOf<Tune>()
        var playedAt = 0L
        var next: PlayEvent.Next? = null
        var over: Session? = null
        val stillOpen = JSONObject()
        val done = mutableListOf<File>()
        for (log in logs) {
            val (events, end) = readFrom(log, read.optLong(log.name, 0))
            val mine = launch?.takeIf { log == files.log(id, it.optLong("at")) }
            for (e in events) when (e) {
                PlayEvent.Picture -> {
                    playedAt = maxOf(playedAt, files.startOf(log))
                    mine?.optJSONObject("tuned")?.let(Tuned::of)?.let { rec = rec.copy(good = it) }
                }
                is PlayEvent.Unlock -> if (e.id !in rec.unlocked) {
                    rec = rec.copy(unlocked = rec.unlocked + (e.id to Unlocked(e.title, e.points, e.at)))
                    news += e
                }
                is PlayEvent.Time -> seconds += e.seconds
                is PlayEvent.Measured -> if (mine != null) rec = rec.copy(measured = measured(rec.measured, mine.optString("paceKey"), mine.optString("build"), e.pace))
                is PlayEvent.Changed -> changes += e.tune
                is PlayEvent.Next -> next = e
                PlayEvent.Left -> Unit
            }
            if (alive && log == logs.last()) stillOpen.put(log.name, end) else {
                done += log
                if (mine != null) over = whole(log, mine)
            }
        }
        rec = rec.copy(spareSeconds = seconds % 60)
        // First keep, then delete: a crash in between only reads the lines twice, and unlocks count once.
        PlayFiles.writeWhole(files.kept(id), rec.toJson().put("read", stillOpen).toString())
        done.forEach { it.delete() }
        return PlayNews(seconds / 60, news, changes, playedAt, next, over)
    }

    private fun whole(log: File, launch: JSONObject): Session {
        val all = readFrom(log, 0).first
        return Session(files.startOf(log), launch.optString("build"), launch.optString("driver"), all.sumOf { (it as? PlayEvent.Time)?.seconds ?: 0 },
            all.filterIsInstance<PlayEvent.Measured>().map { it.pace }.reduceOrNull { a, b -> a + b }, PlayEvent.Left in all)
    }

    private fun measured(old: List<Measurement>, key: String, build: String, pace: Pace): List<Measurement> {
        val before = old.firstOrNull { it.key == key && it.build == build }
        // A new version of the game runs differently: what older ones did no longer counts.
        return (listOf(Measurement(key, build, before?.pace?.plus(pace) ?: pace)) + old.filter { it.key != key && it.build == build })
            .take(PlayRecord.KEPT_MEASUREMENTS)
    }

    private fun readFrom(log: File, from: Long): Pair<List<PlayEvent>, Long> = runCatching {
        RandomAccessFile(log, "r").use { f ->
            f.seek(from.coerceIn(0, f.length()))
            val bytes = ByteArray((f.length() - f.filePointer).coerceAtMost(4L shl 20).toInt()).also(f::readFully)
            val end = bytes.lastIndexOf('\n'.code.toByte()) + 1
            val lines = String(bytes, 0, end, Charsets.UTF_8).split('\n').filter { it.isNotBlank() }
            lines.mapNotNull { l -> runCatching { PlayEvent.of(JSONObject(l)) }.getOrNull() } to from + end
        }
    }.getOrDefault(emptyList<PlayEvent>() to from)

    companion object {
        /** Names a measurement: anything that changes the speed is in it. */
        fun paceKey(vararg parts: Any?): String = Integer.toHexString(parts.joinToString("|").hashCode())
    }
}
