// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.driver

import android.app.ActivityManager
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import com.paradox.launcher.model.GpuDriverEntry
import com.paradox.launcher.runner.NativePortBridge
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import kotlin.concurrent.thread

/**
 * Tries one graphics driver in a process of its own (`:driver_try`): a driver that crashes takes only that process
 * with it. The process ends after its answer, because only one driver can be loaded in the life of a process.
 */
class DriverTryService : Service() {
    override fun onBind(intent: Intent): IBinder = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(m: Message) {
            val to = m.replyTo ?: return
            val with = m.data
            thread(name = "driver try") {
                val said = NativePortBridge.tryDriver(with.getString("dir").orEmpty(), with.getString("lib").orEmpty(), applicationInfo.nativeLibraryDir, cacheDir.absolutePath,
                    File(cacheDir, "driver_try").apply { deleteRecursively(); mkdirs() }.absolutePath, with.getFloat("seconds"))
                runCatching { to.send(Message.obtain().apply { data = Bundle().apply { putString("said", said) } }) }
                Handler(Looper.getMainLooper()).postDelayed({ Process.killProcess(Process.myPid()) }, 120)
            }
        }
    }).binder
}

/** What came out of trying a driver once. [why]: "crash", "stuck", or a step of driver_try.h. Empty: it drew something. */
data class Tried(val right: Boolean, val fps: Double = 0.0, val low: Double = 0.0, val why: String = "", val grid: String = "", val about: String = "") {
    companion object {
        fun parse(text: String): Tried = runCatching {
            val o = JSONObject(text)
            if (!o.optBoolean("ok")) Tried(false, why = o.optString("why", "load"))
            else Tried(o.optBoolean("right"), o.optDouble("fps", 0.0), o.optDouble("low", 0.0), grid = o.optString("grid"),
                about = listOf(o.optString("gpu"), o.optString("driver"), o.optString("info"), "Vulkan " + o.optString("api")).filter { it.isNotBlank() }.joinToString(", "))
        }.getOrDefault(Tried(false, why = "load"))
    }

    /** How far two drivers are apart in the same scene: the mean difference of all fields, 0 to 255. */
    fun apart(other: Tried): Double {
        if (grid.length != other.grid.length || grid.isEmpty()) return 255.0
        return (grid.indices step 2).sumOf { i -> kotlin.math.abs(grid.substring(i, i + 2).toInt(16) - other.grid.substring(i, i + 2).toInt(16)) } / (grid.length / 2.0)
    }
}

/** Runs [DriverTryService] once for each driver. */
class DriverTrial(private val context: Context) {
    private fun process() = context.getSystemService(ActivityManager::class.java)?.runningAppProcesses.orEmpty().firstOrNull { it.processName.endsWith(":driver_try") }

    suspend fun once(driver: GpuDriverEntry, seconds: Float): Tried {
        val said = CompletableDeferred<Tried>()
        val answers = Messenger(object : Handler(Looper.getMainLooper()) {
            override fun handleMessage(m: Message) { said.complete(Tried.parse(m.data.getString("said").orEmpty())) }
        })
        val line = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                val ask = Message.obtain().apply {
                    replyTo = answers
                    data = Bundle().apply { putString("dir", driver.extractedDir); putString("lib", driver.libraryName); putFloat("seconds", seconds) }
                }
                runCatching { Messenger(binder).send(ask) }.onFailure { said.complete(Tried(false, why = "crash")) }
            }
            override fun onServiceDisconnected(name: ComponentName?) { said.complete(Tried(false, why = "crash")) }
        }
        try {
            if (!context.bindService(Intent(context, DriverTryService::class.java), line, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)) return Tried(false, why = "load")
            return withTimeoutOrNull((seconds * 1000).toLong() + PATIENCE_MS) { said.await() } ?: Tried(false, why = "stuck")
        } finally {
            runCatching { context.unbindService(line) }
            // The next driver needs a new process.
            var waited = 0
            while (process() != null && waited < 1_500) { delay(50); waited += 50 }
            process()?.let { Process.killProcess(it.pid); delay(200) }
        }
    }

    private companion object { const val PATIENCE_MS = 15_000L }
}
