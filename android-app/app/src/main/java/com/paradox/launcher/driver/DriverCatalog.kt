// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.driver

import android.content.Context
import android.os.Build
import com.paradox.launcher.hardware.GpuKind
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * One open graphics driver of the list. The file is pinned by size and SHA-256: a changed or swapped
 * upload is refused, never installed.
 */
data class CatalogDriver(
    val id: String,
    val name: String,
    val version: String,
    /** Who made it, and where its source is. */
    val by: String,
    val page: String,
    val url: String,
    val size: Long,
    val sha256: String,
    /** "Stable", "Beta" or "Experimental". */
    val state: String,
    val note: String,
    val gpu: Set<GpuKind>,
    /** The number in the chip's name. */
    val from: Int = 0,
    val to: Int = 0,
    /** Words in the chip's name, instead of a number. */
    val only: List<String> = emptyList(),
    /** Only for phones of these companies. */
    val makers: List<String> = emptyList(),
    /** It needs the graphics library of newer phones, see [DriverCatalog.hasStableMapper]. */
    val mapper: Boolean = false,
    /** The oldest Android it runs on. */
    val api: Int = 28
) {
    fun fits(chip: Chip): Boolean {
        if (chip.kind !in gpu || chip.android < api || mapper && !chip.mapper) return false
        if (makers.isNotEmpty() && makers.none { it.equals(chip.maker, true) }) return false
        if (to > 0 && chip.number !in from..to) return false
        return only.isEmpty() || only.any { Regex("\\b${Regex.escape(it)}\\b", RegexOption.IGNORE_CASE).containsMatchIn(chip.name) }
    }
}

/** What has to be known of a phone to choose a driver for it. */
data class Chip(val kind: GpuKind, val name: String, val maker: String, val android: Int, val mapper: Boolean) {
    val number: Int get() = Regex("(\\d{3})").find(name)?.value?.toIntOrNull() ?: 0

    companion object {
        fun here(kind: GpuKind, renderer: String) = Chip(kind, renderer, Build.MANUFACTURER.orEmpty(), Build.VERSION.SDK_INT, DriverCatalog.hasStableMapper)
    }
}

/**
 * The open drivers the launcher offers: `assets/drivers.json`, or the newer list of the signed feed, so that a new
 * driver needs no new launcher. `tools/drivers.py` checks and pins the files; what may stand there is written in it.
 */
object DriverCatalog {
    @Volatile var all: List<CatalogDriver> = emptyList(); private set
    @Volatile private var of = 0L

    fun load(context: Context) = runCatching { take(JSONObject(context.assets.open("drivers.json").bufferedReader().use { it.readText() })) }

    /** Takes [list] when it is newer than the one in use. */
    @Synchronized fun take(list: JSONObject?) {
        val drivers = list?.let(::parse).orEmpty()
        if (drivers.isEmpty() || list!!.optLong("of") <= of) return
        of = list.optLong("of"); all = drivers
    }

    fun parse(list: JSONObject): List<CatalogDriver> = (list.optJSONArray("drivers") ?: JSONArray()).let { a -> List(a.length()) { a.optJSONObject(it) } }.filterNotNull().mapNotNull { o ->
        fun words(key: String, most: Int) = o.optString(key).trim().take(most)
        fun many(key: String) = (o.optJSONArray(key) ?: JSONArray()).let { a -> List(a.length()) { a.optString(it) } }.filter { it.isNotBlank() }
        CatalogDriver(
            id = o.optString("id"), name = words("name", 40), version = words("version", 24), by = words("by", 40), page = o.optString("page"),
            url = o.optString("url"), size = o.optLong("size"), sha256 = o.optString("sha256").lowercase(Locale.US),
            state = words("state", 16), note = words("note", 160),
            gpu = many("gpu").mapNotNull { k -> GpuKind.entries.firstOrNull { it.name.equals(k, true) } }.toSet(),
            from = o.optInt("from"), to = o.optInt("to"), only = many("only"), makers = many("makers"), mapper = o.optBoolean("mapper"), api = o.optInt("api", 28)
        ).takeIf { d ->
            Regex("[a-z0-9_.-]{3,40}").matches(d.id) && !d.id.startsWith(DriverManager.OWN) && d.name.isNotEmpty() && d.gpu.isNotEmpty() &&
                d.url.startsWith("https://") && d.size in 100_000..DriverManager.LARGEST && Regex("[0-9a-f]{64}").matches(d.sha256)
        }
    }.distinctBy { it.id }

    fun forChip(chip: Chip): List<CatalogDriver> = all.filter { it.fits(chip) }

    /**
     * PanVK shows frames through Android's stable-C graphics mapper (`mapper.<name>.so`,
     * AIMapper). Phones whose vendor software predates it (vendor API below 35, i.e. launched
     * before Android 15) only have the older HIDL mapper: the driver loads but cannot create
     * screen buffers, and the game cannot start (seen on an Exynos 1380).
     */
    val hasStableMapper: Boolean by lazy {
        val files = runCatching {
            listOf("/vendor/lib64/hw", "/vendor/lib/hw").any { dir ->
                File(dir).list()?.any { it.startsWith("mapper.") && it.endsWith(".so") } == true
            }
        }.getOrDefault(false)
        files || vendorApiLevel() >= 35
    }

    private fun vendorApiLevel(): Int {
        fun prop(k: String) = runCatching {
            Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, k) as String
        }.getOrNull()?.toIntOrNull() ?: 0
        // 202404-style values (Android 15+) count as 35.
        return listOf("ro.vendor.api_level", "ro.board.api_level", "ro.board.first_api_level")
            .map { prop(it) }.maxOf { if (it >= 202404) 35 else it }
    }

    /** Why there is none for this chip, in one line. */
    fun noneReason(kind: GpuKind, gpuLabel: String): String = when (kind) {
        GpuKind.XCLIPSE -> "The open driver for Samsung's Xclipse needs Android 14 or newer."
        GpuKind.ADRENO -> "Open drivers need an Adreno 600 or newer."
        GpuKind.MALI, GpuKind.IMMORTALIS -> "The open Mali drivers don't know this chip yet, or need a phone that came with Android 15."
        else -> "Nobody has made an open driver for $gpuLabel yet."
    } + " If you have a driver file for it, add it yourself."
}
