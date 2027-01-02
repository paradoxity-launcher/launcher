// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.debug

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.PowerManager
import com.paradox.launcher.BuildConfig
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.HardwareCapabilities
import com.paradox.launcher.play.EarlyEnd
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Debug logging and reports. With logging on, each game session's log (the launcher and the
 * game process: Android only shows an app its own logs) goes to files/debug/, newest 5 kept.
 * A report zips those with the device, settings, games and recent crashes, for the player to
 * share. Nothing is sent anywhere by the launcher itself.
 */
object DebugLog {
    private const val KEEP_SESSIONS = 5
    private const val MAX_SESSION_BYTES = 24L shl 20
    private var capture: Process? = null
    private var sessionToken = 0L
    private val stamp = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue() = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
    }

    private fun dir(ctx: Context) = File(ctx.filesDir, "debug").apply { mkdirs() }

    /** Starts saving the log of the session that begins now (logging must be on). */
    @Synchronized
    fun startSession(ctx: Context, game: GameEntry, configJson: String) {
        stopNow()
        val token = ++sessionToken
        val d = dir(ctx)
        val name = "session-${stamp.get()!!.format(Date())}-${game.id.take(40)}"
        runCatching {
            File(d, "$name.txt").writeText(buildString {
                appendLine("Game: ${game.title} (${game.id}) version ${game.version.ifBlank { "?" }} build ${game.build.take(16)}")
                appendLine("Pack: ${game.archivePath} (${game.archivePath?.let { File(it).length() } ?: 0} bytes)")
                appendLine("Data pack: ${game.dataPackPath ?: "none"}")
                appendLine("Launch config: $configJson")
            })
            // -T: only lines from now on; cap at MAX_SESSION_BYTES in the reader thread below.
            val since = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
            // Read the stream ourselves and write every chunk at once: logcat's own -f buffers
            // 4 KB blocks and loses the tail (the lines right before a crash) when stopped.
            val proc = ProcessBuilder("logcat", "-v", "threadtime", "-T", since).redirectErrorStream(true).start()
            capture = proc
            val logFile = File(d, "$name.log")
            Thread {
                runCatching {
                    FileOutputStream(logFile).use { out ->
                        val buf = ByteArray(16 * 1024)
                        var written = 0L
                        val input = proc.inputStream
                        while (written < MAX_SESSION_BYTES) {
                            val n = input.read(buf)
                            if (n < 0) break
                            val take = minOf(n.toLong(), MAX_SESSION_BYTES - written).toInt()
                            out.write(buf, 0, take)
                            written += take
                        }
                    }
                }
                stopIfToken(token)
            }.apply { isDaemon = true }.start()
        }
        prune(d)
    }

    /** Ends the session's log a few seconds later, so a crash's last lines are kept. */
    fun endSession() {
        val token = synchronized(this) { sessionToken }
        Thread {
            Thread.sleep(4000)
            stopIfToken(token)
        }.apply { isDaemon = true }.start()
    }

    @Synchronized
    private fun stopIfToken(token: Long) {
        if (sessionToken == token) stopNow()
    }

    @Synchronized
    private fun stopNow() {
        capture?.destroy()
        capture = null
    }

    private fun prune(d: File) {
        val sessions = d.listFiles { f -> f.name.startsWith("session-") }.orEmpty()
            .groupBy { it.name.substringBefore('.') }.toSortedMap().entries.toList()
        sessions.dropLast(KEEP_SESSIONS).forEach { (_, files) -> files.forEach { it.delete() } }
    }

    fun clear(ctx: Context) {
        stopNow()
        dir(ctx).listFiles()?.forEach { it.delete() }
    }

    /** Builds the report zip in cacheDir/reports and returns it. */
    fun buildReport(ctx: Context, caps: HardwareCapabilities, games: List<GameEntry>, settingsDump: Map<String, *>, loggingOn: Boolean): File {
        val out = File(ctx.cacheDir, "reports").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val model = "${Build.MANUFACTURER}-${Build.MODEL}".replace(Regex("[^A-Za-z0-9_-]"), "_").take(40)
        val zip = File(out, "paradox-report-$model-${stamp.get()!!.format(Date())}.zip")
        ZipOutputStream(zip.outputStream().buffered()).use { z ->
            fun put(name: String, bytes: ByteArray) { z.putNextEntry(ZipEntry(name)); z.write(bytes); z.closeEntry() }
            put("report.txt", summary(ctx, caps, games, settingsDump, loggingOn).toByteArray())
            put("exits.txt", exits(ctx) { name, bytes -> put(name, bytes) }.toByteArray())
            // The last few minutes of the launcher's own log (and the game's, if it ran lately).
            runCatching {
                val p = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-t", "4000").redirectErrorStream(true).start()
                try {
                    put("logcat-now.log", p.inputStream.use { it.readBytes() })
                    p.waitFor()
                } finally {
                    p.destroy()
                }
            }
            dir(ctx).listFiles()?.sortedBy { it.name }?.forEach { f -> put("sessions/${f.name}", f.readBytes()) }
            for (g in games.filter { !it.remote }) for ((i, f) in CrashFiles.of(ctx, g).withIndex()) runCatching { put("games/${g.id}/$i-${f.name}", CrashFiles.end(f)) }
        }
        return zip
    }

    private fun summary(ctx: Context, c: HardwareCapabilities, games: List<GameEntry>, settings: Map<String, *>, loggingOn: Boolean) = buildString {
        val pm = ctx.packageManager
        val power = ctx.getSystemService(PowerManager::class.java)
        appendLine("Paradox debug report  ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())}")
        appendLine("Launcher        ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        appendLine("Debug logging   ${if (loggingOn) "on" else "off (only crashes and the current log)"}")
        appendLine()
        appendLine("== Device")
        appendLine("Phone           ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE}, ${Build.PRODUCT})")
        appendLine("Brand / board   ${Build.BRAND} / ${Build.BOARD} / ${Build.HARDWARE}")
        if (Build.VERSION.SDK_INT >= 31) appendLine("SoC             ${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}")
        appendLine("SoC (detected)  ${c.socLabel}")
        appendLine("CPU             ${c.cpuCores} cores, max ${c.cpuMaxGhz?.let { "%.2f GHz".format(Locale.US, it) } ?: "?"}, ABIs ${Build.SUPPORTED_ABIS.joinToString()}")
        appendLine("GPU             ${c.gpuVendor} ${c.gpuRenderer} (${c.gpuKind}, ${c.gpuClass}, family ${c.gpuFamily})")
        appendLine("Vulkan          ${c.vulkanVersion}")
        appendLine("RAM             %.1f GB (%s)%s".format(Locale.US, c.totalRamGb, c.ramTierLabel, if (c.lowRamDevice) ", low-RAM device" else ""))
        appendLine("Display         ${c.displayResolution}, ${c.maxRefreshHz} Hz")
        appendLine("Storage         internal ${gb(c.internalFreeBytes)} free of ${gb(c.internalTotalBytes)}" +
            (c.externalSdTotalBytes?.let { ", SD ${gb(c.externalSdFreeBytes ?: 0)} free of ${gb(it)}" } ?: ""))
        appendLine("Android         ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), security patch ${Build.VERSION.SECURITY_PATCH}")
        appendLine("Build           ${Build.DISPLAY}")
        appendLine("Kernel          ${System.getProperty("os.version")}")
        appendLine("ADPF            ${if (c.supportsAdpf) "yes" else "no"}")
        appendLine("Battery         ${c.batteryPercent}%${if (c.isCharging) " charging" else ""}" +
            (if (Build.VERSION.SDK_INT >= 29) ", thermal status ${power?.currentThermalStatus}" else "") +
            ", power saver ${power?.isPowerSaveMode}")
        appendLine("Tier            ${c.detectedTier}")
        appendLine("GL ES           ${(ctx.getSystemService(ActivityManager::class.java)?.deviceConfigurationInfo?.glEsVersion) ?: "?"}")
        appendLine("Vulkan feature  level ${pm.systemAvailableFeatures.firstOrNull { it.name == "android.hardware.vulkan.level" }?.version ?: "?"}, " +
            "version 0x${Integer.toHexString(pm.systemAvailableFeatures.firstOrNull { it.name == "android.hardware.vulkan.version" }?.version ?: 0)}")
        appendLine()
        appendLine("== Games")
        for (g in games.filter { !it.remote }) {
            appendLine("${g.title} (${g.id})  version ${g.version.ifBlank { "?" }}  build ${g.build.take(16)}  " +
                "${g.archivePath?.let { File(it).length() } ?: 0} bytes" +
                (if (g.requiresDisc.isNotBlank() || g.requiresCopy.isNotBlank()) "  disc data ${if (g.dataPackPath != null) "${File(g.dataPackPath).length()} bytes" else "missing"}" else ""))
        }
        appendLine()
        appendLine("== Settings")
        for ((k, v) in settings.toSortedMap()) appendLine("$k = $v")
    }

    /** Recent process deaths (crashes, ANRs, low memory), with native crash traces as files. */
    private fun exits(ctx: Context, attach: (String, ByteArray) -> Unit) = buildString {
        if (Build.VERSION.SDK_INT < 30) { appendLine("Exit reasons need Android 11+."); return@buildString }
        val am = ctx.getSystemService(ActivityManager::class.java) ?: return@buildString
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        am.getHistoricalProcessExitReasons(ctx.packageName, 0, 16).forEachIndexed { i, e ->
            appendLine("${fmt.format(Date(e.timestamp))}  ${e.processName}  ${reason(e.reason)} (status ${e.status})  " +
                "pss ${e.pss / 1024} MB  rss ${e.rss / 1024} MB  ${e.description.orEmpty()}")
            if (e.reason == ApplicationExitInfo.REASON_CRASH_NATIVE || e.reason == ApplicationExitInfo.REASON_ANR) {
                runCatching {
                    e.traceInputStream?.use { s ->
                        val ext = if (e.reason == ApplicationExitInfo.REASON_ANR) "txt" else "pb"
                        attach("crashes/$i-${reason(e.reason)}.$ext", s.readBytes())
                        appendLine("    trace: crashes/$i-${reason(e.reason)}.$ext")
                    }
                }
            }
        }
    }

    /** Short device lines for a public issue (no paths, no settings). */
    fun deviceSummary(c: HardwareCapabilities) = buildString {
        appendLine("Launcher: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        appendLine("Phone: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
        appendLine("SoC: ${if (Build.VERSION.SDK_INT >= 31) "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}" else c.socLabel}")
        appendLine("GPU: ${c.gpuRenderer} (${c.gpuKind}, ${c.gpuClass}), Vulkan ${c.vulkanVersion}")
        appendLine("RAM: %.1f GB, display ${c.displayResolution} ${c.maxRefreshHz} Hz".format(Locale.US, c.totalRamGb))
        appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.DISPLAY}")
        append("Tier: ${c.detectedTier}")
    }

    /**
     * How the game's process ended that was started at [since]. Android writes it down a moment later, and before Android 11 not at all.
     * [within]: only when it is no longer ago than that, in milliseconds.
     */
    fun gameEnd(ctx: Context, since: Long, within: Long = Long.MAX_VALUE): EarlyEnd {
        if (Build.VERSION.SDK_INT < 30) return EarlyEnd(EarlyEnd.Kind.UNKNOWN)
        val am = ctx.getSystemService(ActivityManager::class.java)
        repeat(8) { n ->
            val e = runCatching { am?.getHistoricalProcessExitReasons(ctx.packageName, 0, 8) }.getOrNull().orEmpty()
                .firstOrNull { it.processName.endsWith(":port_runner") && it.timestamp >= since }
            if (e != null) return if (System.currentTimeMillis() - e.timestamp > within) EarlyEnd(EarlyEnd.Kind.UNKNOWN) else EarlyEnd.of(e.reason, e.status, ActivityManager.isLowMemoryKillReportSupported())
            if (n < 7) Thread.sleep(150)
        }
        return EarlyEnd(EarlyEnd.Kind.UNKNOWN)
    }

    /** The newest crash, ANR or low-memory kill the system recorded, or "". */
    fun lastCrash(ctx: Context): String {
        if (Build.VERSION.SDK_INT < 30) return ""
        val am = ctx.getSystemService(ActivityManager::class.java) ?: return ""
        val bad = setOf(ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR,
            ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE, ApplicationExitInfo.REASON_INITIALIZATION_FAILURE)
        val e = am.getHistoricalProcessExitReasons(ctx.packageName, 0, 16).firstOrNull { it.reason in bad } ?: return ""
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        return "${fmt.format(Date(e.timestamp))} ${e.processName}: ${reason(e.reason)} (status ${e.status}) ${e.description.orEmpty()}".take(600)
    }

    internal fun reason(r: Int) = when (r) {
        ApplicationExitInfo.REASON_CRASH -> "java-crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "native-crash"
        ApplicationExitInfo.REASON_ANR -> "anr"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "low-memory"
        ApplicationExitInfo.REASON_SIGNALED -> "signaled"
        ApplicationExitInfo.REASON_EXIT_SELF -> "exit"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "user-stopped"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "excessive-resources"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "dependency-died"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "permission-change"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "init-failure"
        ApplicationExitInfo.REASON_OTHER -> "other"
        else -> "reason-$r"
    }

    private fun gb(b: Long) = "%.1f GB".format(Locale.US, b / 1e9)
}
