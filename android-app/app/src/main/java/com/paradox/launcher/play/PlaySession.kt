// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.play

import android.os.SystemClock
import com.paradox.launcher.model.AchievementItem
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** One session, in the game's process: what is unlocked, how fast it runs, how long it is played. */
class PlaySession(filesDir: File, gameId: String, at: Long, limit: Int) {
    private val files = PlayFiles(filesDir)
    /** What the launcher wrote for this start. */
    val launch: JSONObject = PlayFiles.readJson(files.launch(gameId))?.takeIf { it.optLong("at") == at } ?: JSONObject()
    private val log = if (at > 0) PlayLog(files.log(gameId, at)) else null
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "PlayLog").apply { isDaemon = true } }
    private val pace = PaceMeter(limit)
    private var since = 0L
    private var lastTick = 0L
    private var before = 0L

    /** So long this session is played, in seconds. */
    val seconds: Int get() = ((before + if (since == 0L) 0L else SystemClock.elapsedRealtime() - since) / 1000).toInt()


    @Volatile var achievements: List<AchievementItem> = achievementsOf(launch.optJSONArray("achievements"))
        private set

    fun add(e: PlayEvent) {
        val l = log ?: return
        runCatching { writer.execute { l.add(e) } }
    }

    /** Any thread. Null when the player has it already, so nothing pops up twice. */
    @Synchronized fun unlock(id: String, title: String, points: Int): AchievementItem? {
        val key = id.ifBlank { title }
        if (key.isBlank()) return null
        val known = achievements.firstOrNull { it.id == key }
        if (known?.unlocked == true) return null
        val now = System.currentTimeMillis()
        // The game's own list has the better text; the call may only carry the id.
        val item = (known ?: AchievementItem(key, title.ifBlank { key }, "", points.coerceIn(0, 1000))).copy(unlockedAtMs = now)
        achievements = if (known == null) achievements + item else achievements.map { if (it.id == key) item else it }
        add(PlayEvent.Unlock(key, item.title, item.gamerscore, now))
        return item
    }

    /** About twice a second. [counts] is false while a menu lies over the game. */
    fun frames(shown: Long, ms: Long, counts: Boolean): Int = pace.add(shown, ms, counts)

    fun resume() { since = SystemClock.elapsedRealtime(); lastTick = since }

    /** Every half second or so: writes the played time now and then, so a crash costs little of it. */
    fun tick() {
        if (since == 0L) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastTick >= TICK_MS) { lastTick = now; keep(now) }
    }

    fun pause() {
        if (since == 0L) return
        keep(SystemClock.elapsedRealtime())
        since = 0L
    }

    private fun keep(now: Long) {
        val new = ((now - since) / 1000).toInt()
        if (new > 0) { since += new * 1000L; before += new * 1000L; add(PlayEvent.Time(new)) }
        pace.take()?.let { add(PlayEvent.Measured(it)) }
    }

    /** Before the process ends: everything is on the disk when this returns. */
    fun close() {
        pause()
        add(PlayEvent.Left)
        writer.shutdown()
        runCatching { writer.awaitTermination(1, TimeUnit.SECONDS) }
    }

    companion object {
        private const val TICK_MS = 30_000L

        fun toJson(list: List<AchievementItem>): JSONArray = JSONArray().apply {
            list.forEach { a -> put(JSONObject().put("id", a.id).put("title", a.title).put("text", a.description).put("points", a.gamerscore)
                .put("hidden", a.hidden).put("icon", a.icon).put("at", a.unlockedAtMs)) }
        }

        fun achievementsOf(arr: JSONArray?): List<AchievementItem> = (0 until (arr?.length() ?: 0)).mapNotNull { arr!!.optJSONObject(it) }.map {
            AchievementItem(it.optString("id"), it.optString("title"), it.optString("text"), it.optInt("points"), it.optBoolean("hidden"), it.optString("icon"), it.optLong("at"))
        }
    }
}
