// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.play

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import com.paradox.launcher.driver.DriverManager
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.HardwareCapabilities
import com.paradox.launcher.social.NetNames
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * What one game that ended tells us, when the player agreed: how fast it ran on which chip and driver, and how it ended.
 * Everything that is sent is in here. No name, no account, no device, no time. The server adds it up at once
 * (the server refuses anything else).
 */
data class GameNumbers(
    val app: Int, val game: String, val build: String, val chip: String, val driver: String, val android: Int, val memory: Int,
    /** In steps of five. Null: too short to say. */
    val fps: Int?, val low: Int?,
    /** One of [TIMES]. */
    val time: Int, val end: GameEnd
) {
    fun toJson(): JSONObject = JSONObject().put("app", app).put("game", game).put("build", build).put("chip", chip).put("driver", driver)
        .put("android", android).put("memory", memory).put("fps", fps).put("low", low).put("time", time).put("end", end.ordinal)

    /** The same for the player to read. [driverName]: what a driver of the list is called. */
    fun words(title: String, driverName: (String) -> String? = { null }): List<Pair<String, String>> {
        fun steps(n: Int?) = if (n == null) "Too short to say" else if (n == STEPS - 1) "${n * 5} or more" else "${n * 5} to ${n * 5 + 4}"
        return listOf("Game" to title, "Chip" to chip, "Graphics driver" to when (driver) { OWN -> "The device's own"; FILE -> "A file of yours"; NONE -> "The game uses none"; else -> driverName(driver) ?: driver },
            "Memory" to "$memory GB", "Android" to "API $android", "Launcher" to "$app", "FPS" to steps(fps), "FPS in slow moments" to steps(low), "Played" to TIMES[time], "How it ended" to end.words)
    }

    companion object {
        private const val STEPS = 25
        private const val OWN = "own"; private const val FILE = "file"; private const val NONE = "none"
        private val TIMES = listOf("Under 5 minutes", "5 to 20 minutes", "20 minutes to an hour", "More than an hour")

        /** Null: there is nothing to learn from it, such as a game somebody only looked into. */
        fun of(game: GameEntry, s: Session, end: GameEnd, c: HardwareCapabilities, app: Int): GameNumbers? {
            if (s.seconds < 60 && end == GameEnd.LEFT) return null
            fun step(n: Int) = (n / 5).coerceIn(0, STEPS - 1)
            return GameNumbers(app, NetNames.gameCode(game.id), NetNames.buildCode(s.build), clean(c.socLabel.ifBlank { c.gpuRenderer }), when {
                !game.usesDriver -> NONE
                s.driver == DriverManager.SYSTEM || s.driver.isBlank() -> OWN
                // The name of a file is the player's business.
                s.driver.startsWith(DriverManager.OWN) -> FILE
                else -> clean(s.driver)
            }, c.androidApiLevel.coerceIn(28, 60), c.totalRamGb.roundToInt().coerceIn(1, 64), s.pace?.let { step(it.fps) }, s.pace?.let { step(it.low) },
                when { s.seconds < 300 -> 0; s.seconds < 1200 -> 1; s.seconds < 3600 -> 2; else -> 3 }, end)
        }

        private fun clean(s: String) = s.replace("(TM)", "").map { if (it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in " ._+()-") it else ' ' }.joinToString("").trim().replace(Regex(" +"), " ").take(32).trim().ifEmpty { "Unknown" }
    }
}

/** In the order of the server. */
enum class GameEnd(val words: String) {
    LEFT("You closed it"), FAULT("A fault in the game"), CRASH("It crashed"), MEMORY("No memory was left"), HUNG("It no longer answered"), OTHER("The system closed it");

    /** One process that ended, as Android wrote it down. */
    class Exit(val process: String, val at: Long, val why: Int)

    companion object {
        /** For a game that began at [since] and never said goodbye. */
        fun of(context: Context, since: Long): GameEnd {
            if (Build.VERSION.SDK_INT < 30) return OTHER
            return of(context.getSystemService(ActivityManager::class.java)?.getHistoricalProcessExitReasons(context.packageName, 0, 16).orEmpty().map { Exit(it.processName, it.timestamp, it.reason) }, since)
        }

        @RequiresApi(30) internal fun of(all: List<Exit>, since: Long): GameEnd =
            // Several games may have come and gone since. This one was the first to end after it began.
            when (all.filter { it.process.endsWith(":port_runner") && it.at >= since }.minByOrNull { it.at }?.why) {
                ApplicationExitInfo.REASON_CRASH -> FAULT
                ApplicationExitInfo.REASON_CRASH_NATIVE -> CRASH
                ApplicationExitInfo.REASON_LOW_MEMORY -> MEMORY
                ApplicationExitInfo.REASON_ANR -> HUNG
                // Swiped away.
                ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_EXIT_SELF -> LEFT
                else -> OTHER
            }
    }
}
