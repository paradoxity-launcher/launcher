// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.input

import android.content.Context
import android.os.Build
import android.view.InputDevice
import com.paradox.launcher.model.ButtonGlyphStyle

/**
 * Works out which labels are printed on a controller's face buttons.
 *
 * Android key codes are positional (`BUTTON_A` is always the bottom button), so the label set
 * must come from the device's identity, never from presses. Order: user's saved choice →
 * vendor ID → device name → built-in device table → Xbox (unconfirmed).
 */
object ControllerDetector {

    const val VENDOR_MICROSOFT = 0x045E
    const val VENDOR_SONY = 0x054C
    const val VENDOR_NINTENDO = 0x057E
    const val VENDOR_8BITDO = 0x2DC8
    /**
     * Retroid's built-in pads (Pocket 5, Mini, Flip 2); the printed labels are Nintendo's (A right,
     * B bottom). "Controller style" in Retroid's settings picks the codes:
     * - Retroid Pocket (default): "Retroid Pocket Controller", product 0x3001, codes BY LABEL —
     *   the right button (A) sends BUTTON_A, the bottom one (B) sends BUTTON_B.
     * - XBox: renamed "Xbox Wireless Controller", product 0x3002, codes BY POSITION — the bottom
     *   button sends BUTTON_A like an Xbox pad.
     * Source: libretro retroarch-joypad-autoconfig android/Retroid_Pocket_5.cfg (input_a_btn = 96)
     * and Retroid_Pocket_5_Xbox.cfg (input_a_btn = 97); RetroArch's A is the right button (facts only).
     * Paradox used to have these the wrong way round, so the printed B confirmed.
     */
    const val VENDOR_RETROID = 0x2022
    const val PRODUCT_RETROID_XBOX_MODE = 0x3002
    /** AYN (Odin, Thor): the same idea as Retroid, by product id. */
    const val VENDOR_AYN = 0x2020
    const val PRODUCT_AYN = 0x0111
    const val PRODUCT_AYN_XBOX_MODE = 0x0112

    /** [osSwapped]: the system already sends A/B/X/Y by label, so codes are made positional first. */
    data class Result(val style: ButtonGlyphStyle, val confirmed: Boolean, val source: String, val osSwapped: Boolean = false, val shapes: Boolean = false)

    /** Pure classification (unit-tested). */
    fun classify(
        vendorId: Int,
        name: String,
        isExternal: Boolean,
        manufacturer: String,
        model: String,
        productId: Int = 0,
        brand: String = ""
    ): Result {
        val own = builtIn(manufacturer, model, brand)
        // Before the name rules: in Xbox mode a Retroid pad calls itself "Xbox Wireless Controller",
        // but the labels printed on it are still Nintendo's. Retroid's firmware also stamps its own
        // vendor/product onto other pads plugged into the handheld (one of them reports a USB pad as
        // "USB Gamepad" 0x2022:0x3001), so the vendor only counts with one of the built-in pad's names.
        // A real Xbox pad next to the handheld's own one keeps its name and is an Xbox pad.
        if (vendorId == VENDOR_RETROID && isRetroidPadName(name) && !(isExternal && "xbox" in name.lowercase())) {
            return Result(ButtonGlyphStyle.NINTENDO, true, "vendor", systemSwaps(vendorId, productId, name))
        }
        aynSwap(vendorId, productId, name, own)?.let { return Result(ButtonGlyphStyle.NINTENDO, true, "vendor", it) }
        // Before vendor and name: many built-in pads pose as an Xbox or a Sony one.
        if (!isExternal && own != null) return Result(own, true, "device")
        when (vendorId) {
            VENDOR_MICROSOFT -> return Result(ButtonGlyphStyle.XBOX, true, "vendor")
            VENDOR_SONY -> return Result(ButtonGlyphStyle.PLAYSTATION, true, "vendor")
            VENDOR_NINTENDO -> return Result(ButtonGlyphStyle.NINTENDO, true, "vendor")
            VENDOR_8BITDO -> return Result(ButtonGlyphStyle.NINTENDO, true, "vendor")
        }
        val n = name.lowercase()
        when {
            "dualsense" in n || "dualshock" in n || n.startsWith("wireless controller") || "playstation" in n ->
                return Result(ButtonGlyphStyle.PLAYSTATION, true, "name")
            "pro controller" in n || "joy-con" in n || "joycon" in n || "switch" in n ->
                return Result(ButtonGlyphStyle.NINTENDO, true, "name")
            "xbox" in n || "x-box" in n -> return Result(ButtonGlyphStyle.XBOX, true, "name")
            "retroid" in n -> return Result(ButtonGlyphStyle.NINTENDO, true, "name")
        }
        return Result(ButtonGlyphStyle.XBOX, false, "default")
    }

    /** The names Retroid's built-in pad uses: its own, or "Xbox Wireless Controller" in Xbox mode. */
    fun isRetroidPadName(name: String): Boolean {
        val n = name.lowercase()
        return "retroid" in n || "retro station" in n || "xbox" in n
    }

    /** Built-in pads by device identity. */
    fun builtIn(manufacturer: String, model: String, brand: String = ""): ButtonGlyphStyle? = Handhelds.labels(manufacturer, brand, model)

    /**
     * True for the pad that is part of a known handheld. Android calls most of them external (a
     * Retroid Pocket 5 does), so that alone says nothing. A handheld always has its own pad: when
     * there is one, that is it. Of several it is the first, leaving out the ones that are clearly not.
     */
    fun isBuiltInPad(device: InputDevice, known: Boolean): Boolean {
        if (Build.VERSION.SDK_INT >= 29 && !device.isExternal) return true
        if (!known) return false
        val pads = InputDevice.getDeviceIds().sorted().mapNotNull { InputDevice.getDevice(it) }.filter { isGamepad(it) }
        return firstOwn(pads.map { Pad(it.id, it.vendorId, it.name.orEmpty()) }) == device.id
    }

    data class Pad(val id: Int, val vendorId: Int, val name: String)

    fun firstOwn(pads: List<Pad>): Int? {
        if (pads.size == 1) return pads[0].id
        pads.firstOrNull { "retroid" in it.name.lowercase() }?.let { return it.id }
        return pads.firstOrNull { p ->
            p.vendorId !in listOf(VENDOR_SONY, VENDOR_NINTENDO, VENDOR_8BITDO) && listOf("dualsense", "dualshock", "pro controller", "joy-con", "8bitdo").none { it in p.name.lowercase() }
        }?.id
    }

    /** AYN's two modes: true = by label ("Odin" style), false = by position ("Xbox" style). */
    fun aynSwap(vendorId: Int, productId: Int, name: String, labels: ButtonGlyphStyle?): Boolean? = when {
        vendorId != VENDOR_AYN || labels != ButtonGlyphStyle.NINTENDO -> null
        productId == PRODUCT_AYN_XBOX_MODE -> false
        // The firmware puts 0x0111 on other pads too, so the name has to fit.
        productId == PRODUCT_AYN && "odin" in name.lowercase() -> true
        else -> null
    }

    private fun thisDevice() = Handhelds.labels(Build.MANUFACTURER.orEmpty(), Build.BRAND.orEmpty(), Build.MODEL.orEmpty())

    /** This handheld's own pad has a triangle and a small square for Start and Select. */
    val ownPadShapes: Boolean by lazy { Handhelds.printsShapes(Build.MANUFACTURER.orEmpty(), Build.BRAND.orEmpty(), Build.MODEL.orEmpty()) }

    /**
     * What known firmware does with face buttons: true = by label, false = by position,
     * null = not a pad we know (ask the controller check). Wins over saved values.
     */
    fun knownSwap(vendorId: Int, productId: Int, name: String): Boolean? {
        if (vendorId != VENDOR_RETROID || !isRetroidPadName(name)) return null
        val xboxMode = productId == PRODUCT_RETROID_XBOX_MODE || "xbox" in name.lowercase()
        return !xboxMode
    }

    fun knownSwap(device: InputDevice?): Boolean? =
        device?.let { knownSwap(it.vendorId, it.productId, it.name.orEmpty()) ?: aynSwap(it.vendorId, it.productId, it.name.orEmpty(), thisDevice()) }

    /** Pads whose firmware is known to send face buttons by label rather than by position. */
    fun systemSwaps(vendorId: Int, productId: Int, name: String): Boolean = knownSwap(vendorId, productId, name) == true

    fun systemSwaps(device: InputDevice): Boolean = knownSwap(device) == true

    fun isGamepad(device: InputDevice?): Boolean {
        if (device == null || device.isVirtual) return false
        val s = device.sources
        return (s and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (s and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
    }

    /** The buttons of the handheld itself. */
    fun isOwn(device: InputDevice) = isBuiltInPad(device, thisDevice() != null)

    fun detect(context: Context, device: InputDevice): Result {
        val own = isOwn(device)
        val shapes = own && ownPadShapes
        ControllerStore(context).get(device.descriptor)?.let { return Result(it.style, true, "saved", knownSwap(device) ?: it.osSwapped, shapes) }
        return classify(device.vendorId, device.name.orEmpty(), !own, Build.MANUFACTURER.orEmpty(), Build.MODEL.orEmpty(), device.productId, Build.BRAND.orEmpty()).copy(shapes = shapes)
    }
}

/** Per-controller choices from the one-press controller check, keyed by InputDevice.descriptor. */
class ControllerStore(context: Context) {
    private val prefs = context.getSharedPreferences("paradox_controllers", Context.MODE_PRIVATE)

    data class Entry(val style: ButtonGlyphStyle, val osSwapped: Boolean)

    fun get(descriptor: String?): Entry? {
        if (descriptor == null) return null
        val raw = prefs.getString(descriptor, null) ?: return null
        val parts = raw.split('|')
        val style = runCatching { ButtonGlyphStyle.valueOf(parts[0]) }.getOrNull() ?: return null
        return Entry(style, parts.getOrNull(1) == "1")
    }

    fun put(descriptor: String, entry: Entry) {
        prefs.edit().putString(descriptor, "${entry.style.name}|${if (entry.osSwapped) 1 else 0}").apply()
    }

    fun clear(descriptor: String) {
        prefs.edit().remove(descriptor).apply()
    }

    /** Descriptors the check (or "This controller is…") has settled. */
    fun descriptors(): Set<String> = prefs.all.keys.filter { !it.startsWith(SKIP) }.toSet()

    /** Descriptors whose system already swaps A/B by label. */
    fun swappedDescriptors(): Set<String> = prefs.all.entries
        .filter { (k, v) -> !k.startsWith(SKIP) && (v as? String)?.endsWith("|1") == true }
        .map { it.key }
        .toSet()

    /** The user skipped the controller check for this pad; don't offer it again. */
    fun markSkipped(descriptor: String) {
        prefs.edit().putBoolean(SKIP + descriptor, true).apply()
    }

    fun wasSkipped(descriptor: String): Boolean = prefs.getBoolean(SKIP + descriptor, false)

    private companion object {
        const val SKIP = "skip:"
    }
}
