// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.ingame

import com.paradox.launcher.data.ProfileStore
import com.paradox.launcher.hardware.DeviceTier
import com.paradox.launcher.model.ButtonGlyphStyle
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.GpackProfileKind
import com.paradox.launcher.model.GpuDriverEntry
import com.paradox.launcher.settings.DeviceContext
import com.paradox.launcher.settings.GameTuner
import com.paradox.launcher.settings.TuneContext
import com.paradox.launcher.settings.Tuned
import org.json.JSONArray
import org.json.JSONObject

/**
 * What only the launcher knows and the menu over a game shows. It is written once, before the game
 * starts: the game's process never has to ask the launcher, which Android may have closed by then.
 * What the game itself says (its settings, its presets) is read from its pack, as the launcher does.
 */
class MenuStart(
    val tuner: GameTuner,
    val context: TuneContext,
    /** The driver every game uses, by name. */
    val defaultDriver: String,
    /** Covers and titles, for what friends play. */
    val games: List<GameEntry> = emptyList(),
    /** Started with "Play without mods": a restart does the same. */
    val plain: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject()
        .put("defaults", ProfileStore.encodeProfile(tuner.defaults)).put("gpu", tuner.gpuScore).put("cpu", tuner.cpuScore)
        .put("device", tuner.device.let { d ->
            JSONObject().put("tier", d.tier.name).put("hz", d.maxRefreshHz).put("ram", d.ramGb).put("gpu", d.gpuLabel).put("w", d.screenW).put("h", d.screenH)
        })
        .put("drivers", JSONArray(context.drivers.map {
            JSONObject().put("id", it.id).put("name", it.name).put("version", it.version).put("stock", it.isStock).put("adreno", it.requiresAdreno)
        }))
        .put("glyphs", context.glyphStyle.name)
        .put("defaultDriver", defaultDriver).put("plain", plain)
        .put("games", JSONArray(games.map {
            JSONObject().put("id", it.id).put("title", it.title).put("cover", it.coverImagePath ?: "").put("ratio", it.coverRatio.toDouble())
                .put("color", it.coverPrimaryColor).put("color2", it.coverSecondaryColor).put("logo", it.logoImagePath ?: "").put("api", it.graphicsApi)
        }))

    companion object {
        /** Anything missing falls back to a value that shows no nonsense. */
        fun of(o: JSONObject): MenuStart {
            val d = o.optJSONObject("device") ?: JSONObject()
            val device = DeviceContext(
                tier = runCatching { DeviceTier.valueOf(d.optString("tier")) }.getOrDefault(DeviceTier.MID),
                maxRefreshHz = d.optInt("hz", 60), ramGb = d.optDouble("ram", 4.0), gpuLabel = d.optString("gpu"),
                screenW = d.optInt("w", 1920), screenH = d.optInt("h", 1080)
            )
            return MenuStart(
                tuner = GameTuner(ProfileStore.decodeProfile(o.optJSONObject("defaults") ?: JSONObject()), device, o.optInt("gpu"), o.optInt("cpu")),
                context = TuneContext(device,
                    o.optJSONArray("drivers").objects().map { GpuDriverEntry(it.optString("id"), it.optString("name"), it.optString("version"), "", "", "", it.optBoolean("adreno"), it.optBoolean("stock")) },
                    runCatching { ButtonGlyphStyle.valueOf(o.optString("glyphs")) }.getOrDefault(ButtonGlyphStyle.XBOX)),
                defaultDriver = o.optString("defaultDriver"), plain = o.optBoolean("plain"),
                games = o.optJSONArray("games").objects().map { card(it.optString("id"), it.optString("title"), it) }
            )
        }

        fun tunedOf(launch: JSONObject, start: MenuStart): Tuned = Tuned.of(launch.optJSONObject("tuned") ?: JSONObject(), start.tuner.defaults)

        private fun JSONArray?.objects(): List<JSONObject> = (0 until (this?.length() ?: 0)).mapNotNull { this!!.optJSONObject(it) }

        /** Only as much of a game as its name and cover need. */
        fun card(id: String, title: String, o: JSONObject = JSONObject()) = GameEntry(
            id = id, title = title, subtitle = "", engine = "", graphicsApi = o.optString("api"), entryLib = "", entrySymbol = "", recommendedDriver = "",
            archivePath = null, archiveProfile = GpackProfileKind.LOSSLESS, originalRawBytes = 0, packedBytes = 0, dedupSavedBytes = 0, transcodeSavedBytes = 0, fileCount = 0, uniqueChunks = 0,
            synopsis = "", developer = "", releaseYear = 0, playtimeMinutes = 0, lastPlayedEpochMs = 0, isFavorite = false, isDemoEntry = false,
            coverPrimaryColor = o.optLong("color"), coverSecondaryColor = o.optLong("color2"),
            coverImagePath = o.optString("cover").ifBlank { null }, logoImagePath = o.optString("logo").ifBlank { null }, coverRatio = o.optDouble("ratio", 2.0 / 3).toFloat()
        )
    }
}
