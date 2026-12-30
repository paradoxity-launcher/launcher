// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.settings

import com.paradox.launcher.data.ProfileStore
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.GameProfile
import com.paradox.launcher.model.ProfileKeys
import com.paradox.launcher.model.TuningPreset
import org.json.JSONObject

/** One change to a game's settings. The launcher and the menu over a game make the same ones. */
sealed interface Tune {
    /** One of the launcher's settings ([ProfileKeys]), for this game only. */
    data class Set(val key: String, val value: Any?) : Tune
    data class Reset(val key: String) : Tune
    /** One of the game's own settings. */
    data class SetOwn(val key: String, val value: String) : Tune
    data class ResetOwn(val key: String) : Tune
    /** The game's own preset; null is Auto. */
    data class Preset(val id: String?) : Tune
    /** The launcher's preset; null is "same as your other games". */
    data class Quick(val id: String?) : Tune
    data object ResetAll : Tune

    fun toJson(): JSONObject = when (this) {
        is Set -> JSONObject().put("do", "set").put("key", key).put("value", value ?: JSONObject.NULL)
        is Reset -> JSONObject().put("do", "reset").put("key", key)
        is SetOwn -> JSONObject().put("do", "own").put("key", key).put("value", value)
        is ResetOwn -> JSONObject().put("do", "resetOwn").put("key", key)
        is Preset -> JSONObject().put("do", "preset").put("value", id ?: JSONObject.NULL)
        is Quick -> JSONObject().put("do", "quick").put("value", id ?: JSONObject.NULL)
        ResetAll -> JSONObject().put("do", "resetAll")
    }

    companion object {
        /** Null for anything this version does not know. */
        fun of(o: JSONObject): Tune? {
            val key = o.optString("key")
            val value = o.opt("value")?.takeIf { it != JSONObject.NULL }
            return when (o.optString("do")) {
                "set" -> Set(key, value).takeIf { key in ProfileKeys.all }
                "reset" -> Reset(key).takeIf { key in ProfileKeys.all }
                "own" -> if (key.isEmpty() || value == null) null else SetOwn(key, value.toString())
                "resetOwn" -> ResetOwn(key)
                "preset" -> Preset(value?.toString())
                "quick" -> Quick(value?.toString())
                "resetAll" -> ResetAll
                else -> null
            }
        }
    }
}

/** What one game is set to: its profile, and which presets were picked. */
data class Tuned(val profile: GameProfile, val preset: String? = null, val quick: String? = null) {
    /** Only what differs from the defaults of all games. */
    fun toJson(): JSONObject = JSONObject()
        .put("overrides", ProfileStore.encodeOverrides(profile.overrides.associateWith { ProfileStore.value(profile, it) }))
        .put("preset", preset ?: JSONObject.NULL).put("quick", quick ?: JSONObject.NULL)

    /** The same picks on top of these [defaults]. */
    fun over(defaults: GameProfile) = copy(profile = ProfileStore.effective(defaults, profile.overrides.associateWith { ProfileStore.value(profile, it) }))

    companion object {
        fun of(o: JSONObject, defaults: GameProfile = GameProfile()): Tuned = Tuned(
            ProfileStore.effective(defaults, ProfileStore.decodeOverrides(o.optJSONObject("overrides") ?: JSONObject())),
            o.optString("preset").takeIf { !o.isNull("preset") && it.isNotEmpty() },
            o.optString("quick").takeIf { !o.isNull("quick") && it.isNotEmpty() })
    }

    /** The game's own settings the player changed. */
    val own: Map<String, String> get() = if (ProfileKeys.TWEAKS in profile.overrides) profile.portTweaks else emptyMap()

    /** How many things are set for this game only. */
    val changes: Int get() = profile.overrides.count { it != ProfileKeys.TWEAKS } + own.size + if (preset != null) 1 else 0
}

/**
 * All rules about a game's settings: what a preset sets, what counts as changed, what reaches the
 * game. No screen, no files, no state: a change goes in, the new settings come out.
 */
class GameTuner(
    /** What every game inherits. */
    val defaults: GameProfile,
    val device: DeviceContext,
    val gpuScore: Int,
    val cpuScore: Int
) {
    fun apply(game: GameEntry, at: Tuned, change: Tune): Tuned = when (change) {
        is Tune.Set -> set(at, change.key, change.value)
        is Tune.Reset -> reset(at, change.key)
        is Tune.SetOwn -> {
            // The value it would have anyway is not a change.
            val base = activePreset(game, at)?.settings?.get(change.key) ?: game.portSettings.firstOrNull { it.key == change.key }?.default
            own(at, if (change.value == base) at.own - change.key else at.own + (change.key to change.value))
        }
        is Tune.ResetOwn -> own(at, at.own - change.key)
        is Tune.Preset -> preset(game, at, change.id)
        is Tune.Quick -> quick(at, change.id)
        Tune.ResetAll -> Tuned(defaults.copy(overrides = emptySet()))
    }

    private fun set(at: Tuned, key: String, value: Any?): Tuned {
        if (key == ProfileKeys.DRIVER && value == "global") return reset(at, key)
        val same = key != ProfileKeys.DRIVER && key != ProfileKeys.TWEAKS && SettingsCatalog.same(value, ProfileStore.value(defaults, key))
        if (same) return reset(at, key)
        return at.copy(profile = ProfileStore.apply(at.profile, key, value).copy(overrides = at.profile.overrides + key))
    }

    private fun reset(at: Tuned, key: String): Tuned {
        val kept = (at.profile.overrides - key).associateWith { ProfileStore.value(at.profile, it) }
        return at.copy(profile = ProfileStore.effective(defaults, kept))
    }

    private fun own(at: Tuned, tweaks: Map<String, String>): Tuned =
        if (tweaks.isEmpty()) (if (at.own.isEmpty()) at else reset(at, ProfileKeys.TWEAKS)) else set(at, ProfileKeys.TWEAKS, tweaks)

    /** One tap sets the whole picture, so what the player changed by hand in it goes back to the preset. */
    private fun preset(game: GameEntry, at: Tuned, id: String?): Tuned {
        val rest = at.own - presetParts(game)
        if (game.tuningPresets.isNotEmpty()) return own(at, rest).copy(preset = id)
        val s = game.portSettings.firstOrNull(PlainWords::isPreset) ?: return at
        return own(at, if (id == null || id == s.default) rest - s.key else rest + (s.key to id))
    }

    private fun quick(at: Tuned, id: String?): Tuned {
        val all = SettingsCatalog.quickPresets(device)
        val p = all.firstOrNull { it.id == id }
            ?: return all.first().values.keys.fold(at) { t, k -> reset(t, k) }.copy(quick = null)
        // Kept for this game even where it equals the default, so a new default does not change it.
        val profile = p.values.entries.fold(at.profile) { x, (k, v) -> ProfileStore.apply(x, k, v) }
        return at.copy(profile = profile.copy(overrides = at.profile.overrides + p.values.keys), quick = p.id)
    }

    /** The best preset this phone's scores meet. */
    fun predictedPreset(game: GameEntry): TuningPreset? =
        game.tuningPresets.firstOrNull { it.minGpu <= gpuScore && it.minCpu <= cpuScore } ?: game.tuningPresets.lastOrNull()

    /** What the game runs with: the player's pick, else the one that suits the phone. */
    fun activePreset(game: GameEntry, at: Tuned): TuningPreset? =
        at.preset?.let { id -> game.tuningPresets.firstOrNull { it.id == id } } ?: predictedPreset(game)

    /** The settings a game's preset sets, by key. */
    fun presetParts(game: GameEntry): Set<String> =
        if (game.tuningPresets.isNotEmpty()) game.tuningPresets.flatMap { it.settings.keys }.toSet()
        else game.portSettings.filter { s -> s.options.any { PlainWords.option(s, it.label) == PlainWords.FROM_PRESET } }.map { it.key }.toSet()

    /** What the game gets as `tweaks.<key>`. */
    fun launchTweaks(game: GameEntry, at: Tuned): Map<String, String> =
        SettingsCatalog.launchTweaks(activePreset(game, at)?.settings ?: emptyMap(), at.own) + ownTouch(game)

    /** Older packs let the player choose between the game's own touch buttons and a pad of the launcher, which is gone. */
    private fun ownTouch(game: GameEntry): Map<String, String> =
        if (game.portSettings.any { s -> s.key == TOUCH_LAYOUT && s.options.any { it.value == "game" } }) mapOf(TOUCH_LAYOUT to "game") else emptyMap()

    /** What the launcher itself applies: a game's own resolution and frame rate settings come first. */
    fun launchProfile(game: GameEntry, at: Tuned): GameProfile =
        SettingsCatalog.launchProfile(at.profile, game.portSettings, launchTweaks(game, at), device.maxRefreshHz)

    companion object { const val TOUCH_LAYOUT = "touch_layout" }
}
