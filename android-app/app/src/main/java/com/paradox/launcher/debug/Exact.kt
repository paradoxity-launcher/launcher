// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.debug

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.system.Os
import android.system.OsConstants
import com.paradox.launcher.BuildConfig
import com.paradox.launcher.driver.BootCrash
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.runner.StartProblem
import java.util.Locale

/**
 * What exactly went wrong, in the words of the machine. It stands small below what the player is told, so that a photo of the screen is enough
 * for whoever helps. No folders, no addresses.
 */
object Exact {
    private const val LONG = 170
    private val CRASH = Regex("crash-.*\\.txt")
    private val JAVA = Regex("hs_err.*\\.log")
    private val FOLDERS = Regex("""(?:/[\w.+%@~ -]+)+/""")
    private val ADDRESS = Regex("""\b(?:https?://\S+|\d{1,3}(?:\.\d{1,3}){3}(?::\d+)?)""")
    private val PART = Regex("""at [A-Z]+/([a-z0-9_]+)@""")
    /** The system's own parts stand on top of every crash and say nothing. */
    private val SYSTEM = setOf("libc.so", "libart.so", "linker64", "libc++_shared.so", "libsigchain.so", "libdl.so", "")

    /** How [game]'s last run ended. [by]: what it ran with. */
    fun of(ctx: Context, game: GameEntry, end: BootCrash, by: String): List<String> {
        val files = runCatching { CrashFiles.of(ctx, game).filter { it.lastModified() >= end.at } }.getOrDefault(emptyList())
        fun text(name: Regex) = files.firstOrNull { name.matches(it.name) }?.let { runCatching { String(CrashFiles.end(it)) }.getOrNull() }
        val log = text(Regex("latest\\.log"))
        val e = exit(ctx, end.at)
        val trace = if (Build.VERSION.SDK_INT >= 31 && e?.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) runCatching { e.traceInputStream?.use { it.readBytes() } }.getOrNull() else null
        val told = text(JAVA)?.let(::java) ?: text(CRASH)?.let(::report)
        val cause = told ?: trace?.let(::native) ?: log?.let(::loud)
        val said = end.words.takeIf { it.isNotBlank() }?.let { clean("It said: ${StartProblem.of(it).details}") }
        return listOfNotNull(
            if (end.seen) cause else said,
            if (end.seen) said else cause,
            e?.let { "Android: ${DebugLog.reason(it.reason)} ${it.status}" + if (it.description.isNullOrBlank()) "" else ", ${clean(it.description!!)}" },
            if (told == null) log?.let(::last) else null,
            memory(ctx, end.free, (e?.rss ?: 0) / 1024),
            listOf(game.title, game.version).filter { it.isNotBlank() }.joinToString(" ") + ", $by" + if (end.driver == "stock_vulkan") "" else ", driver ${end.driver}"
        ) + device()
    }

    fun device() = "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}" + (if (Build.VERSION.SDK_INT >= 31) ", ${Build.SOC_MODEL}" else "") +
        ", ${runCatching { Os.sysconf(OsConstants._SC_PAGESIZE) / 1024 }.getOrDefault(0)} KB pages, launcher ${BuildConfig.VERSION_NAME}"

    /** [freeMb]: when the game began, [usedMb]: when it ended. */
    private fun memory(ctx: Context, freeMb: Long, usedMb: Long): String {
        val m = ActivityManager.MemoryInfo().also { ctx.getSystemService(ActivityManager::class.java)?.getMemoryInfo(it) }
        return "Memory: ${gb(m.totalMem / 1_048_576)}" + (if (freeMb > 0) ", ${gb(freeMb)} free at the start" else "") + (if (usedMb > 0) ", ${gb(usedMb)} used by the game" else "")
    }

    private fun gb(mb: Long) = "%.1f GB".format(Locale.US, mb / 1024.0)

    private fun exit(ctx: Context, since: Long): ApplicationExitInfo? = if (Build.VERSION.SDK_INT < 30) null else runCatching {
        ctx.getSystemService(ActivityManager::class.java)?.getHistoricalProcessExitReasons(ctx.packageName, 0, 8)?.firstOrNull { it.processName.endsWith(":port_runner") && it.timestamp >= since }
    }.getOrNull()

    /** Java's record of its own crash: the signal or its own complaint, the part it happened in, and which thread it was. */
    internal fun java(text: String): String? {
        val all = text.lineSequence().take(400).toList()
        val head = all.filter { it.startsWith("#") }.map { it.removePrefix("#").trim() }
        val thread = all.firstOrNull { it.startsWith("Current thread") }?.substringAfter('"', "")?.substringBefore('"')?.takeIf { it.isNotEmpty() }?.let { ", thread \"$it\"" }.orEmpty()
        head.firstOrNull { it.startsWith("Native memory allocation") || it.startsWith("Out of Memory") }?.let { return clean("Java: no memory left. $it$thread") }
        val i = head.indexOfFirst { it.startsWith("A fatal error has been detected") }
        if (i < 0) return null
        val what = head.drop(i + 1).filter { it.isNotEmpty() }.takeWhile { !it.startsWith("JRE version") }.joinToString(" ")
            .replace(Regex(",? (?:at )?(?:pc|pid|tid)=\\w+"), "")
        val where = head.getOrNull(head.indexOf("Problematic frame:").let { if (it < 0) -1 else it + 1 })?.replace(Regex(" +"), " ").orEmpty()
        return clean("Java: $what" + (if (where.isEmpty()) "" else " in $where") + thread)
    }

    /** A game's own crash report: what it was doing, the innermost reason, and whose code it went through. */
    internal fun report(text: String): String? {
        val lines = text.lines()
        val d = lines.indexOfFirst { it.startsWith("Description:") }
        if (d < 0) return null
        val trace = lines.drop(d + 1).dropWhile { it.isBlank() }.takeWhile { !it.startsWith("A detailed walkthrough") && !it.startsWith("-- ") }
        val at = trace.indexOfLast { it.startsWith("Caused by:") }.coerceAtLeast(0)
        val failed = lines.firstOrNull { it.trim().startsWith("Failure message:") }?.substringAfter("Failure message:")?.trim()
        val through = trace.drop(at).mapNotNull { PART.find(it)?.groupValues?.get(1) }.distinct().take(3)
        return clean(listOf(lines[d].removePrefix("Description:").trim(), failed ?: trace.getOrNull(at)?.removePrefix("Caused by:")?.trim().orEmpty(), through.joinToString(", "))
            .filter { it.isNotEmpty() }.joinToString(" | "))
    }

    /** The last line of a log that says by itself that it is the end. */
    internal fun loud(log: String) = log.lineSequence().lastOrNull { "/FATAL]" in it || "OutOfMemoryError" in it }?.let { clean("Log: ${step(it)}") }

    /** What it did last. */
    internal fun last(log: String) = log.lineSequence().lastOrNull { it.startsWith("[") }?.let { clean("Last step: ${step(it)}") }

    /** What it says first, and who says it behind that: the time and the thread help nobody on a photo. */
    private fun step(line: String): String {
        val m = Regex("""^((?:\[[^]]*]\s*)+):?\s*(\S.*)$""").find(line.trim()) ?: return line.trim()
        val who = Regex("""\[([^]]*)]""").findAll(m.groupValues[1]).last().groupValues[1].substringBefore('/').substringAfterLast('.').trim()
        return m.groupValues[2] + if (who.isEmpty() || ':' in who) "" else " ($who)"
    }

    /** Android's record of a crash in a native part: the signal, what was said, the thread, and the first part that isn't the system's own. */
    internal fun native(bytes: ByteArray): String? = runCatching {
        val t = Fields(bytes, 0, bytes.size)
        val thread = t.parts(16).firstOrNull { it.number(1) == t.number(6) }?.part(2)
        val where = thread?.parts(4).orEmpty().map { it.text(6).substringAfterLast('/') to it.text(4) }.let { l -> l.firstOrNull { it.first !in SYSTEM } ?: l.firstOrNull() }
        val said = listOfNotNull(t.part(10)?.text(2), t.text(14).ifEmpty { null }, where?.let { "in ${it.first}" + if (it.second.isEmpty()) "" else " (${it.second})" }, thread?.text(2)?.let { "thread \"$it\"" })
        if (said.isEmpty()) null else clean("Crash: ${said.joinToString(", ")}")
    }.getOrNull()

    internal fun clean(s: String) = s.replace(ADDRESS, "").replace(FOLDERS, "").replace(Regex("\\s+"), " ").trim().let { if (it.length <= LONG) it else it.take(LONG - 1) + "\u2026" }

    /** Just enough of protobuf to read a few fields. */
    private class Fields(val b: ByteArray, from: Int, to: Int) {
        private val numbers = HashMap<Int, Long>()
        private val ranges = HashMap<Int, MutableList<IntRange>>()
        private var p = from

        init {
            while (p < to) {
                val key = varint()
                val field = (key ushr 3).toInt()
                when ((key and 7).toInt()) {
                    0 -> numbers[field] = varint()
                    1 -> p += 8
                    2 -> { val n = varint().toInt(); require(n >= 0 && n <= to - p); ranges.getOrPut(field) { ArrayList() }.add(p until p + n); p += n }
                    5 -> p += 4
                    else -> error("not a field")
                }
            }
        }

        private fun varint(): Long {
            var v = 0L
            var s = 0
            while (true) { val x = b[p++].toInt(); v = v or ((x and 127).toLong() shl s); if (x >= 0) return v; s += 7 }
        }

        fun number(f: Int) = numbers[f] ?: 0L
        fun text(f: Int) = ranges[f]?.first()?.let { String(b, it.first, it.last + 1 - it.first) }.orEmpty()
        fun parts(f: Int) = ranges[f].orEmpty().map { Fields(b, it.first, it.last + 1) }
        fun part(f: Int) = parts(f).firstOrNull()
    }
}
