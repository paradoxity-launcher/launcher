// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.data

import com.paradox.launcher.model.ButtonGlyphStyle
import com.paradox.launcher.model.ConfirmButton
import com.paradox.launcher.model.DisplayFit
import com.paradox.launcher.model.GameProfile
import com.paradox.launcher.model.ModEntry
import com.paradox.launcher.model.PowerProfile
import com.paradox.launcher.model.PresentMode
import com.paradox.launcher.model.ProfileKeys
import com.paradox.launcher.model.TouchMode
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject

/** What persists per game: overridden settings, favourite, playtime, last played, mod order. */
data class StoredGame(
    val overrides: Map<String, Any?> = emptyMap(),
    val favorite: Boolean = false,
    val playtimeMinutes: Int = 0,
    val lastPlayedEpochMs: Long = 0L,
    val mods: List<ModEntry> = emptyList()
)

/**
 * `filesDir/profiles/<gameId>.json`. Only overridden keys are stored, so changing a global
 * default reaches every game that inherits it (Steam Deck style).
 */
class ProfileStore(private val dir: File) {

    init {
        dir.mkdirs()
    }

    /** Removes half-written files, left when the app was closed in the middle of a save. Never on the main thread. */
    fun tidy(now: Long = System.currentTimeMillis()) {
        dir.listFiles { f -> f.name.endsWith(".tmp") && now - f.lastModified() > HALF_WRITTEN_MS }?.forEach { it.delete() }
    }

    private fun lockFor(gameId: String): Any =
        writeLocks.computeIfAbsent(gameId.replace(Regex("[^A-Za-z0-9._-]"), "_")) { Any() }

    private fun file(gameId: String) = File(dir, gameId.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".json")

    fun load(gameId: String): StoredGame {
        val f = file(gameId)
        if (!f.isFile) return StoredGame()
        return runCatching { decode(JSONObject(f.readText())) }.getOrElse {
            val bak = File(f.path + ".bak")
            if (bak.isFile) runCatching { decode(JSONObject(bak.readText())) }.getOrDefault(StoredGame())
            else StoredGame()
        }
    }

    fun save(gameId: String, game: StoredGame) = synchronized(lockFor(gameId)) {
        val f = file(gameId)
        val tmp = File(f.path + ".${System.nanoTime()}.tmp")
        val bak = File(f.path + ".bak")
        val payload = encode(game).toString(2).toByteArray(Charsets.UTF_8)
        try {
            FileOutputStream(tmp).use { out ->
                out.write(payload)
                out.fd.sync()
            }
            if (!tmp.renameTo(f)) {
                val existed = f.exists()
                if (existed) {
                    bak.delete()
                    if (!f.renameTo(bak)) throw IOException("Could not back up ${f.name} before replacing.")
                }
                if (!tmp.renameTo(f)) {
                    if (existed && bak.exists()) bak.renameTo(f)
                    throw IOException("Could not replace ${f.name}.")
                }
                if (existed) bak.delete()
            }
        } finally {
            tmp.delete()
        }
    }

    companion object {
        private const val HALF_WRITTEN_MS = 60 * 60 * 1000L
        private val writeLocks = ConcurrentHashMap<String, Any>()
        /** Effective profile: global defaults with this game's overrides applied. */
        fun effective(global: GameProfile, overrides: Map<String, Any?>): GameProfile {
            var p = global.copy(overrides = overrides.keys)
            for ((k, v) in overrides) p = apply(p, k, v)
            return p
        }

        /** Reads one key's value from a profile (inverse of [apply]). */
        fun value(p: GameProfile, key: String): Any? = when (key) {
            ProfileKeys.DRIVER -> p.driverId
            ProfileKeys.SCALE -> p.resolutionScale
            ProfileKeys.FPS -> p.fpsCap
            ProfileKeys.PRESENT -> p.presentMode.name
            ProfileKeys.TURBO -> p.gpuTurbo
            ProfileKeys.HUD -> p.showPerfHud
            ProfileKeys.ADPF -> p.adpfEnabled
            ProfileKeys.ENV -> p.customEnvVars
            ProfileKeys.TWEAKS -> p.portTweaks
            ProfileKeys.LAYOUT -> p.buttonLayout?.name
            ProfileKeys.CONFIRM -> p.confirmButton.name
            ProfileKeys.DEADZONE -> p.stickDeadzone
            ProfileKeys.FIT -> p.displayFit.name
            ProfileKeys.POWER -> p.powerMode.name
            ProfileKeys.TOUCH -> p.touchMode.name
            else -> null
        }

        @Suppress("UNCHECKED_CAST")
        fun apply(p: GameProfile, key: String, v: Any?): GameProfile = runCatching {
            when (key) {
                ProfileKeys.DRIVER -> p.copy(driverId = v as String)
                ProfileKeys.SCALE -> p.copy(resolutionScale = (v as Number).toFloat())
                ProfileKeys.FPS -> p.copy(fpsCap = (v as Number).toInt())
                ProfileKeys.PRESENT -> p.copy(presentMode = PresentMode.valueOf(v as String))
                ProfileKeys.TURBO -> p.copy(gpuTurbo = v as Boolean)
                ProfileKeys.HUD -> p.copy(showPerfHud = v as Boolean)
                ProfileKeys.ADPF -> p.copy(adpfEnabled = v as Boolean)
                ProfileKeys.ENV -> p.copy(customEnvVars = v as Map<String, String>)
                ProfileKeys.TWEAKS -> p.copy(portTweaks = v as Map<String, String>)
                ProfileKeys.LAYOUT -> p.copy(buttonLayout = (v as String?)?.let { ButtonGlyphStyle.valueOf(it) })
                ProfileKeys.CONFIRM -> p.copy(confirmButton = ConfirmButton.valueOf(v as String))
                ProfileKeys.DEADZONE -> p.copy(stickDeadzone = (v as Number).toFloat())
                ProfileKeys.FIT -> p.copy(displayFit = DisplayFit.valueOf(v as String))
                ProfileKeys.POWER -> p.copy(powerMode = PowerProfile.valueOf(v as String))
                ProfileKeys.TOUCH -> p.copy(touchMode = TouchMode.valueOf(v as String))
                else -> p
            }
        }.getOrDefault(p)

        /**
         * The global profile as stored in prefs (`global_profile`), one entry per key. Nested
         * objects (env vars, tweaks) go through [fromJson] so [apply] sees Maps, not JSONObjects.
         */
        fun encodeProfile(p: GameProfile): JSONObject = JSONObject().apply {
            ProfileKeys.all.forEach { k -> put(k, toJson(value(p, k))) }
        }

        fun decodeProfile(o: JSONObject): GameProfile =
            effective(GameProfile(), migrateLegacy(o.keys().asSequence().associateWith { fromJson(o.get(it)) }))
                .copy(overrides = emptySet())

        /**
         * GPU turbo and ADPF used to be separate switches; Power mode now decides both. A stored
         * `gpuTurbo = true` without a power mode becomes Performance, and the old keys are dropped.
         */
        fun migrateLegacy(overrides: Map<String, Any?>): Map<String, Any?> {
            if (ProfileKeys.TURBO !in overrides && ProfileKeys.ADPF !in overrides) return overrides
            val out = overrides - ProfileKeys.TURBO - ProfileKeys.ADPF
            return if (overrides[ProfileKeys.TURBO] == true && ProfileKeys.POWER !in overrides) {
                out + (ProfileKeys.POWER to PowerProfile.PERFORMANCE.name)
            } else out
        }

        fun encode(g: StoredGame): JSONObject = JSONObject().apply {
            put("version", 1)
            put("favorite", g.favorite)
            put("playtimeMinutes", g.playtimeMinutes)
            put("lastPlayed", g.lastPlayedEpochMs)
            put("overrides", encodeOverrides(g.overrides))
            put("mods", JSONArray().apply {
                g.mods.forEach { m ->
                    put(JSONObject().apply {
                        put("id", m.id); put("name", m.name); put("version", m.version); put("author", m.author)
                        put("path", m.path); put("enabled", m.enabled); put("fileCount", m.fileCount)
                        put("sizeBytes", m.sizeBytes); put("files", JSONArray(m.files)); put("glyphs", m.isGlyphPack)
                        m.glyphLayout?.let { put("glyph_layout", it) }
                        if (m.target.isNotBlank()) put("target", m.target)
                    })
                }
            })
        }

        fun decode(o: JSONObject): StoredGame {
            val overrides = decodeOverrides(o.optJSONObject("overrides") ?: JSONObject())
            val mods = o.optJSONArray("mods")?.let { arr ->
                (0 until arr.length()).map { i ->
                    val m = arr.getJSONObject(i)
                    ModEntry(
                        id = m.optString("id"), name = m.optString("name"), version = m.optString("version"),
                        author = m.optString("author"), path = m.optString("path"), enabled = m.optBoolean("enabled", true),
                        fileCount = m.optInt("fileCount"), sizeBytes = m.optLong("sizeBytes"),
                        files = m.optJSONArray("files")?.let { f -> (0 until f.length()).map { f.getString(it) } } ?: emptyList(),
                        isGlyphPack = m.optBoolean("glyphs", false),
                        glyphLayout = m.optString("glyph_layout").takeIf { it.isNotBlank() },
                        target = m.optString("target")
                    )
                }
            } ?: emptyList()
            return StoredGame(
                overrides = overrides,
                favorite = o.optBoolean("favorite"),
                playtimeMinutes = o.optInt("playtimeMinutes"),
                lastPlayedEpochMs = o.optLong("lastPlayed"),
                mods = mods
            )
        }

        fun encodeOverrides(o: Map<String, Any?>): JSONObject = JSONObject().apply { for ((k, v) in o) put(k, toJson(v)) }

        fun decodeOverrides(o: JSONObject): Map<String, Any?> =
            migrateLegacy(o.keys().asSequence().associateWith { fromJson(o.get(it)) })

        private fun toJson(v: Any?): Any = when (v) {
            null -> JSONObject.NULL
            is Map<*, *> -> JSONObject().apply { v.forEach { (k, x) -> put(k.toString(), x?.toString()) } }
            else -> v
        }

        private fun fromJson(v: Any?): Any? = when (v) {
            JSONObject.NULL -> null
            is JSONObject -> v.keys().asSequence().associateWith { v.optString(it) }
            else -> v
        }
    }
}
