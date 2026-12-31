// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.runner

import com.paradox.launcher.model.ButtonGlyphStyle
import org.json.JSONArray
import org.json.JSONObject

/**
 * Everything a launch needs beyond the legacy extras, as ONE JSON string, so future settings
 * never change the intent (or, in Phase 3, the JNI) signature again.
 */
data class LaunchConfig(
    val buttonLayout: ButtonGlyphStyle = ButtonGlyphStyle.XBOX,
    val confirmSwapped: Boolean = false,
    val stickDeadzone: Float = 0.15f,
    val adpf: Boolean = true,
    val sustained: Boolean = true,
    /** Battery saver: ask the system to prefer efficient cores (API 35+). */
    val preferEfficiency: Boolean = false,
    val fpsCap: Int = 60,
    val resolutionScale: Float = 1.0f,
    /** Port uses Select + Start itself (e.g. an in-game settings menu): pass them through, all four of Select, Start, L1 and R1 open the Paradox menu. */
    val portHandlesSelectStart: Boolean = false,
    val env: Map<String, String> = emptyMap(),
    val tweaks: Map<String, String> = emptyMap(),
    /** Enabled mod packs, highest priority first (mounted as VFS layers by host SDK v3). */
    val mods: List<String> = emptyList(),
    val locale: String = "",
    /** FIT / STRETCH / INTEGER ([com.paradox.launcher.model.DisplayFit] name). */
    val displayFit: String = "FIT",
    /** AUTO / ON / OFF ([com.paradox.launcher.model.TouchMode] name). */
    val touchMode: String = "AUTO",
    /** Play was pressed with a finger: without a controller, the touch buttons are there from the first picture. */
    val byTouch: Boolean = false,
    val nativeWidth: Int = 1280,
    val nativeHeight: Int = 720,
    /** InputDevice descriptors whose system swaps A/B by label (found by the controller check). */
    val swappedPads: List<String> = emptyList(),
    /** Descriptors the controller check settled: the runner never re-detects their swap. */
    val checkedPads: List<String> = emptyList(),
    /** The layout follows the pad in use (no per-game override, global Auto on). */
    val layoutAuto: Boolean = false,
    /** Confirm button set to Right (Switch style): applies whenever the layout is Nintendo. */
    val confirmRight: Boolean = false,
    /** How many can play on this device, each with a controller (port.json `multiplayer`). */
    val localPlayers: Int = 1,
    /** The pack's pad pictures: an extracted sprite sheet and its `touch_skin` map (JSON). */
    val touchSkinPath: String = "",
    val touchSkin: String = "",
    /** The game's disc data pack (`<pack>.data.paradox`), mounted below every mod. */
    val dataPack: String = "",
    /** What [dataPack] was when this device built it; the host refuses anything else. */
    val dataPackRoot: String = "",
    /** Top-level keys a port reads with get_setting (device.*, bench, bench_result). */
    val extra: Map<String, String> = emptyMap(),
    /** The launcher's sounds, so the menu over the game matches it. */
    val sounds: Boolean = true,
    val reduceMotion: Boolean = false,
    /** When the launcher started this session: names its log ([com.paradox.launcher.play.PlayFiles]). */
    val playAt: Long = 0L,
    /** How long the very first start takes, as the pack says. 0: nobody said. */
    val startSeconds: Int = 0,
    /** The pad in use at the start prints Start and Select as shapes ([com.paradox.launcher.input.Handhelds.printsShapes]). */
    val padShapes: Boolean = false,
    /** The colours the launcher has now ([com.paradox.launcher.model.ParadoxThemeKind], [com.paradox.launcher.model.NintendoColors]). */
    val nintendo: String = "BIT16",
    /** Where ParadoxNet is ([com.paradox.launcher.social.NetAddress]), or blank. */
    val network: String = "",
    /** What is not the newest version ([com.paradox.launcher.update.UpdatesState.allBehind]), so it isn't played with others. Asked once, at the start: what comes out while the game runs waits. */
    val behind: Set<String> = emptySet(),
    /** Seats taken in the launcher already: controllers (descriptors) by player, counted from 0, and who plays by touch. */
    val seats: Map<String, Int> = emptyMap(),
    val touchSeat: Int = 0,
    /** Friends' names given to guests. Only for the menu: the game doesn't get them. */
    val seatNames: Map<Int, String> = emptyMap(),
    /** The friend whose game this start is a visit to, or blank. The game doesn't get the name either. */
    val visit: String = "",
    /** The game goes to friends and comes back without a new start ([com.paradox.launcher.model.MultiplayerInfo.live]). */
    val live: Boolean = false,
    /** What friends call this player, without the @. Only a game that is played with others gets it, as `player_name`. */
    val player: String = "",
    /** The saves may go to the cloud while the game rests: what this device is called there. Blank: they stay here ([com.paradox.launcher.saves.RunnerSaves]). */
    val cloud: String = "",
    /** What of them goes there, as the game's `port.json` says it ([com.paradox.launcher.saves.SaveScope]). */
    val cloudIn: String = "",
    /** Told to the game as `cloud_saves`, so that it can say of its own saves which ones stay on this device. */
    val clouds: Boolean = false,
    /** How long it was played before this start. */
    val minutes: Int = 0,
    /** Games wear their own look, and which version of this one runs. */
    val dress: Boolean = true,
    val build: String = "",
    /** The tick that is felt with a press. */
    val ticks: Boolean = true
) {
    /** SDK v3 layout ids: XBOX 0 / PLAYSTATION 1 / NINTENDO 2. */
    val layoutId: Int get() = layoutId(buttonLayout)

    fun toJson(): String = JSONObject().apply {
        put("button_layout", buttonLayout.name.lowercase())
        put("button_layout_id", layoutId)
        put("confirm_swapped", confirmSwapped)
        put("stick_deadzone", stickDeadzone.toDouble())
        put("adpf", adpf)
        put("sustained", sustained)
        put("prefer_efficiency", preferEfficiency)
        put("fps_cap", fpsCap)
        put("resolution_scale", resolutionScale.toDouble())
        put("port_handles_select_start", portHandlesSelectStart)
        put("env", JSONObject(env))
        put("tweaks", JSONObject(tweaks))
        put("mods", JSONArray(mods))
        put("locale", locale)
        put("display_fit", displayFit)
        put("ui_touch", touchMode)
        put("ui_by_touch", byTouch)
        put("native_width", nativeWidth)
        put("native_height", nativeHeight)
        put("swapped_pads", JSONArray(swappedPads))
        put("checked_pads", JSONArray(checkedPads))
        put("layout_auto", layoutAuto)
        put("confirm_right", confirmRight)
        put("local_players", localPlayers)
        put("touch_skin_path", touchSkinPath)
        put("data_pack", dataPack)
        put("data_pack_root", dataPackRoot)
        put("touch_skin", touchSkin)
        // Top level for the port's get_setting (never overriding core keys); "extra" again so fromJson keeps them.
        extra.forEach { (k, v) -> if (!has(k)) put(k, v) }
        put("extra", JSONObject(extra))
        put("ui_sounds", sounds)
        put("ui_reduce_motion", reduceMotion)
        put("play_at", playAt)
        put("start_seconds", startSeconds)
        put("ui_pad_shapes", padShapes)
        put("ui_nintendo", nintendo)
        put("ui_network", network)
        put("ui_behind", JSONArray(behind.toList()))
        put("ui_seats", JSONObject(seats))
        put("ui_touch_seat", touchSeat)
        put("ui_seat_names", JSONObject(seatNames.mapKeys { it.key.toString() }))
        put("ui_visit", visit)
        put("ui_live", live)
        put("player_name", player)
        put("ui_cloud", cloud)
        put("ui_cloud_in", cloudIn)
        put("cloud_saves", clouds)
        put("ui_minutes", minutes)
        put("ui_dress", dress)
        put("ui_build", build)
        put("ui_ticks", ticks)
    }.toString()

    /** What the game itself gets: nothing about the player's friends, nor about other games. */
    fun forGame(): String = copy(seatNames = emptyMap(), visit = "", cloud = "", cloudIn = "", behind = emptySet()).toJson()

    /** Environment the port sees before its library is loaded (user env vars win). */
    fun environment(): Map<String, String> = linkedMapOf(
        "PARADOX_BUTTON_LAYOUT" to buttonLayout.name.lowercase(),
        "PARADOX_CONFIRM_SWAPPED" to if (confirmSwapped) "1" else "0",
        "PARADOX_FPS_CAP" to fpsCap.toString(),
        "PARADOX_RES_SCALE" to resolutionScale.toString(),
        "PARADOX_LAUNCH_CONFIG" to forGame()
    ) + env

    companion object {
        /**
         * Mod layers for a launch, highest priority first: the glyph pack for [layout] (on top, so
         * button art always matches the pad), then the enabled mods in the player's order.
         * With Confirm on the right, a Nintendo pad uses the `nintendo_right` pack (the game's A is
         * then the red A on the right), falling back to plain `nintendo`.
         */
        fun modLayers(
            mods: List<com.paradox.launcher.model.ModEntry>,
            layout: ButtonGlyphStyle,
            confirmSwapped: Boolean = false
        ): List<String> {
            val want = layout.name.lowercase()
            val keys = if (layout == ButtonGlyphStyle.NINTENDO && confirmSwapped) listOf("nintendo_right", want) else listOf(want)
            val glyphs = keys.firstNotNullOfOrNull { k -> mods.firstOrNull { it.isGlyphPack && it.glyphLayout == k } }
            return listOfNotNull(glyphs?.path) + mods.filter { it.enabled && !it.isGlyphPack }.map { it.path }
        }

        /** SDK v3 layout ids: XBOX 0 / PLAYSTATION 1 / NINTENDO 2. */
        fun layoutId(style: ButtonGlyphStyle): Int = when (style) {
            ButtonGlyphStyle.XBOX -> 0
            ButtonGlyphStyle.PLAYSTATION -> 1
            ButtonGlyphStyle.NINTENDO -> 2
        }

        fun fromJson(raw: String?): LaunchConfig {
            if (raw.isNullOrBlank()) return LaunchConfig()
            return runCatching {
                val o = JSONObject(raw)
                fun map(key: String): Map<String, String> =
                    o.optJSONObject(key)?.let { m -> m.keys().asSequence().associateWith { m.optString(it) } } ?: emptyMap()
                LaunchConfig(
                    buttonLayout = runCatching { ButtonGlyphStyle.valueOf(o.optString("button_layout", "xbox").uppercase()) }
                        .getOrDefault(ButtonGlyphStyle.XBOX),
                    confirmSwapped = o.optBoolean("confirm_swapped", false),
                    stickDeadzone = o.optDouble("stick_deadzone", 0.15).toFloat(),
                    adpf = o.optBoolean("adpf", true),
                    sustained = o.optBoolean("sustained", true),
                    preferEfficiency = o.optBoolean("prefer_efficiency", false),
                    fpsCap = o.optInt("fps_cap", 60),
                    resolutionScale = o.optDouble("resolution_scale", 1.0).toFloat(),
                    portHandlesSelectStart = o.optBoolean("port_handles_select_start", false),
                    env = map("env"),
                    tweaks = map("tweaks"),
                    mods = o.optJSONArray("mods")?.let { a -> List(a.length()) { a.optString(it) } } ?: emptyList(),
                    locale = o.optString("locale", ""),
                    displayFit = o.optString("display_fit", "FIT"),
                    touchMode = o.optString("ui_touch", "AUTO"),
                    byTouch = o.optBoolean("ui_by_touch", false),
                    nativeWidth = o.optInt("native_width", 1280),
                    nativeHeight = o.optInt("native_height", 720),
                    swappedPads = o.optJSONArray("swapped_pads")?.let { a -> List(a.length()) { a.optString(it) } } ?: emptyList(),
                    checkedPads = o.optJSONArray("checked_pads")?.let { a -> List(a.length()) { a.optString(it) } } ?: emptyList(),
                    layoutAuto = o.optBoolean("layout_auto", false),
                    confirmRight = o.optBoolean("confirm_right", false),
                    localPlayers = o.optInt("local_players", 1),
                    touchSkinPath = o.optString("touch_skin_path", ""),
                    touchSkin = o.optString("touch_skin", ""),
                    dataPack = o.optString("data_pack", ""),
                    dataPackRoot = o.optString("data_pack_root", ""),
                    extra = map("extra"),
                    sounds = o.optBoolean("ui_sounds", true),
                    reduceMotion = o.optBoolean("ui_reduce_motion", false),
                    playAt = o.optLong("play_at", 0L),
                    startSeconds = o.optInt("start_seconds", 0),
                    padShapes = o.optBoolean("ui_pad_shapes", false),
                    nintendo = o.optString("ui_nintendo", "BIT16"),
                    network = o.optString("ui_network", ""),
                    behind = o.optJSONArray("ui_behind")?.let { l -> (0 until l.length()).map(l::getString).toSet() }.orEmpty(),
                    seats = map("ui_seats").mapNotNull { (k, v) -> v.toIntOrNull()?.let { k to it } }.toMap(),
                    touchSeat = o.optInt("ui_touch_seat", 0),
                    seatNames = map("ui_seat_names").mapNotNull { (k, v) -> k.toIntOrNull()?.let { it to v } }.toMap(),
                    visit = o.optString("ui_visit"), live = o.optBoolean("ui_live"), player = o.optString("player_name"), cloud = o.optString("ui_cloud"), cloudIn = o.optString("ui_cloud_in"), clouds = o.optBoolean("cloud_saves"), minutes = o.optInt("ui_minutes"),
                dress = o.optBoolean("ui_dress", true), build = o.optString("ui_build"), ticks = o.optBoolean("ui_ticks", true)
                )
            }.getOrDefault(LaunchConfig())
        }
    }
}
