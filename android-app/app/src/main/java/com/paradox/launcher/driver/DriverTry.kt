// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.driver

import android.content.Context
import android.os.Bundle
import com.paradox.launcher.model.GpuDriverEntry
import com.paradox.launcher.runner.NativePortBridge
import com.paradox.launcher.runner.OneShot
import com.paradox.launcher.runner.OneShotService
import org.json.JSONObject
import java.io.File

/** Tries one graphics driver in a process of its own (`:driver_try`): only one can be loaded in the life of a process, and one that crashes takes only that with it. */
class DriverTryService : OneShotService() {
    override fun work(with: Bundle): Bundle = Bundle().apply {
        putString("said", NativePortBridge.tryDriver(with.getString("dir").orEmpty(), with.getString("lib").orEmpty(), applicationInfo.nativeLibraryDir, cacheDir.absolutePath,
            File(cacheDir, "driver_try").apply { deleteRecursively(); mkdirs() }.absolutePath, with.getFloat("seconds")))
    }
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
class DriverTrial(context: Context) {
    private val own = OneShot(context, DriverTryService::class.java, ":driver_try")

    suspend fun once(driver: GpuDriverEntry, seconds: Float): Tried {
        val with = Bundle().apply { putString("dir", driver.extractedDir); putString("lib", driver.libraryName); putFloat("seconds", seconds) }
        return when (val a = own.ask(with, (seconds * 1000).toLong() + PATIENCE_MS)) {
            is OneShot.Answer.Said -> Tried.parse(a.what.getString("said").orEmpty())
            OneShot.Answer.Gone -> Tried(false, why = "crash")
            OneShot.Answer.Late -> Tried(false, why = "stuck")
            OneShot.Answer.Never -> Tried(false, why = "load")
        }
    }

    private companion object { const val PATIENCE_MS = 15_000L }
}
