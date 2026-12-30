// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.runner


import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import com.paradox.launcher.input.ControllerDetector
import com.paradox.launcher.model.ButtonGlyphStyle
import kotlin.math.abs
import kotlin.math.roundToInt

internal class RunnerGamepads {
    /** Nintendo "Right (Switch style)": the game's A/B and X/Y swap before they reach the port. */
    var swapFace = false
    /** The same for one controller, when each goes by its own labels; null = like [swapFace]. */
    var ownSwap: (InputDevice) -> Boolean? = { null }
    private val ownSwaps = HashMap<Int, Boolean?>()
    /** Stick deadzone from the game profile (the device's own flat still applies if larger). */
    var deadzone = 0f
    /** Pads (InputDevice descriptors) whose system swaps A/B by label; made positional first. */
    var swappedPads: Set<String> = emptySet()
    /** Pads the check settled; any other pad (plugged in mid-game too) goes by detection. */
    var checkedPads: Set<String> = emptySet()
    private val detectedSwap = HashMap<Int, Boolean>()

    /** The positional code for [event] after the system-swap undo and the Confirm swap. */
    fun positional(event: KeyEvent): Int {
        val dev = event.device
        val osSwapped = ControllerDetector.knownSwap(dev) ?: when {
            dev == null -> false
            dev.descriptor in swappedPads -> true
            dev.descriptor in checkedPads -> false
            else -> detectedSwap.getOrPut(dev.id) { ControllerDetector.systemSwaps(dev) }
        }
        val raw = if (osSwapped) ButtonGlyphStyle.swapFace(event.keyCode) else event.keyCode
        if (dev != null && dev.id !in ownSwaps) ownSwaps[dev.id] = ownSwap(dev)
        return if (dev?.let { ownSwaps[it.id] } ?: swapFace) ButtonGlyphStyle.swapFace(raw) else raw
    }

    private val who = PadPlayers { port, axes, controls -> NativePortBridge.nativeSetGamepad(port, axes, controls) }
    /** How many can play on this device (port.json). */
    var players by who::players
    /** A controller with a seat of its own went away or came back. */
    var onSeat: (player: Int, here: Boolean) -> Unit = { _, _ -> }
    /** Seats taken in the launcher already: nobody has to join again, and nothing is said about it. */
    private val given = HashSet<String>()
    fun expect(seats: Map<String, Int>, touch: Int) {
        given += seats.keys
        who.expect(seats)
        if (touch > 0) who.touch(touch)
    }

    /**
     * Sets the touch pad's held [TouchBits] (positional, as drawn).
     * @param exact true when the bits are already what the port should see (a port's own touch
     * layout): no Confirm swap.
     */
    fun setTouchButtons(bits: Int, exact: Boolean = false) {
        var b = bits and 0xFFFF
        if (swapFace && !exact) {   // the same Confirm swap a real pad gets in [positional]
            val south = b and TouchBits.SOUTH != 0; val east = b and TouchBits.EAST != 0
            val west = b and TouchBits.WEST != 0; val north = b and TouchBits.NORTH != 0
            b = b and (TouchBits.SOUTH or TouchBits.EAST or TouchBits.WEST or TouchBits.NORTH).inv()
            if (south) b = b or TouchBits.EAST
            if (east) b = b or TouchBits.SOUTH
            if (west) b = b or TouchBits.NORTH
            if (north) b = b or TouchBits.WEST
        }
        who.touchButtons = b
        who.touchLeftTrigger = if (bits and TouchBits.L2 != 0) 255 else 0
        who.touchRightTrigger = if (bits and TouchBits.R2 != 0) 255 else 0
        who.publish(who.touchPlayer)
    }

    private fun packAxisPair(x: Float, y: Float): Long {
        fun axis(v: Float): Long = (v.coerceIn(-1f, 1f) * if (v < 0) 32768 else 32767).roundToInt().toLong() and 0xffffL
        return axis(x) or (axis(y) shl 16)
    }

    /** The touch stick, x right / y up, -1..1 (drives the left stick). */
    fun setTouchStick(x: Float, y: Float) {
        who.touchStick = packAxisPair(x, y)
        who.publish(who.touchPlayer)
    }

    /** A port layout's second stick, x right / y up, -1..1 (drives the right stick). */
    fun setTouchAim(x: Float, y: Float) {
        who.touchAim = packAxisPair(x, y)
        who.publish(who.touchPlayer)
    }

    /** Lets go of everything (the guide opened), so the game never sees a stuck button. */
    fun releaseAll() = who.letGo()

    /** The player chose other icons, or the automatic ones again. */
    fun askSwapsAgain() = ownSwaps.clear()

    fun connect(device: InputDevice) {
        ownSwaps.clear()
        detectedSwap.remove(device.id)   // added or changed: detect again on its next press
        if (!device.supportsSource(InputDevice.SOURCE_GAMEPAD) &&
            !device.supportsSource(InputDevice.SOURCE_JOYSTICK)
        ) return
        val back = who.came(device.id, device.descriptor)
        if (!given.remove(device.descriptor) && back != null) onSeat(back, true)
        who.publish(who.playerOf(device.id))
    }

    fun disconnect(deviceId: Int) {
        ownSwaps.clear()
        detectedSwap.remove(deviceId)   // ids are reused; a mode switch re-adds the pad
        who.went(deviceId)?.let { onSeat(it, false) }
    }

    /** Player 1's controllers decide which buttons the tips show. */
    fun isFirstPlayer(deviceId: Int) = who.playerOf(deviceId) == 0
    fun firstPlayersPad(last: Int): Int? = who.padOf(0, last)
    fun playerOf(deviceId: Int) = who.playerOf(deviceId)
    val touchPlayer get() = who.touchPlayer
    fun taken(player: Int) = who.taken(player)
    fun couldJoin(deviceId: Int) = who.couldJoin(deviceId)
    fun free() = who.free()
    fun sit(deviceId: Int, player: Int) = who.sit(deviceId, player)
    fun touch(player: Int) = who.touch(player)
    fun leave(player: Int) = who.leave(player)

    fun key(event: KeyEvent, down: Boolean): Boolean {
        if (!event.isFromSource(InputDevice.SOURCE_GAMEPAD) &&
            !(event.isFromSource(InputDevice.SOURCE_DPAD) &&
                event.device?.supportsSource(InputDevice.SOURCE_GAMEPAD) == true)
        ) return false
        val code = positional(event)
        val flag = when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> 0x0001
            KeyEvent.KEYCODE_DPAD_DOWN -> 0x0002
            KeyEvent.KEYCODE_DPAD_LEFT -> 0x0004
            KeyEvent.KEYCODE_DPAD_RIGHT -> 0x0008
            KeyEvent.KEYCODE_BUTTON_START -> 0x0010
            KeyEvent.KEYCODE_BUTTON_SELECT -> 0x0020
            // Only treat Back as Select on pads that lack a dedicated Select key (e.g. older Android pads).
            // Handhelds like the Retroid Pocket 5 have both Select and Back; keeping Back free lets it open Paradox Guide.
            KeyEvent.KEYCODE_BACK -> if (event.device?.hasKeys(KeyEvent.KEYCODE_BUTTON_SELECT)?.firstOrNull() == true) return false else 0x0020
            KeyEvent.KEYCODE_BUTTON_THUMBL -> 0x0040
            KeyEvent.KEYCODE_BUTTON_THUMBR -> 0x0080
            KeyEvent.KEYCODE_BUTTON_L1 -> 0x0100
            KeyEvent.KEYCODE_BUTTON_R1 -> 0x0200
            KeyEvent.KEYCODE_BUTTON_A -> 0x1000
            KeyEvent.KEYCODE_BUTTON_B -> 0x2000
            KeyEvent.KEYCODE_BUTTON_X -> 0x4000
            KeyEvent.KEYCODE_BUTTON_Y -> 0x8000
            KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2 -> 0
            else -> return false
        }
        val pad = who.pad(event.deviceId)
        when (event.keyCode) {
            KeyEvent.KEYCODE_BUTTON_L2 -> pad.leftTriggerKey = down
            KeyEvent.KEYCODE_BUTTON_R2 -> pad.rightTriggerKey = down
            else -> pad.buttons = if (down) pad.buttons or flag else pad.buttons and flag.inv()
        }
        who.publish(pad.player)
        return true
    }

    fun motion(event: MotionEvent): Boolean {
        if (!event.isFromSource(InputDevice.SOURCE_JOYSTICK) ||
            event.actionMasked != MotionEvent.ACTION_MOVE
        ) return false
        val pad = who.pad(event.deviceId)
        fun stick(axis: Int, invert: Boolean = false): Long {
            val value = event.getAxisValue(axis)
            val flat = maxOf(event.device?.getMotionRange(axis, event.source)?.flat ?: 0f, deadzone)
            val centered = if (abs(value) <= flat) 0f else value.coerceIn(-1f, 1f)
            val signed = if (invert) -centered else centered
            return (signed * if (signed < 0) 32768 else 32767).roundToInt().toLong() and 0xffffL
        }
        fun trigger(axis: Int, fallback: Int): Int =
            (maxOf(event.getAxisValue(axis), event.getAxisValue(fallback))
                .coerceIn(0f, 1f) * 255).roundToInt()

        pad.axes = stick(MotionEvent.AXIS_X) or (stick(MotionEvent.AXIS_Y, true) shl 16) or
            (stick(MotionEvent.AXIS_Z) shl 32) or (stick(MotionEvent.AXIS_RZ, true) shl 48)
        pad.leftTrigger = trigger(MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE)
        pad.rightTrigger = trigger(MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS)
        val hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X)
        val hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
        val horizontal = if (hatX < -0.5f) 4 else if (hatX > 0.5f) 8 else 0
        val vertical = if (hatY < -0.5f) 1 else if (hatY > 0.5f) 2 else 0
        pad.hat = horizontal or vertical
        who.publish(pad.player)
        return true
    }
}
