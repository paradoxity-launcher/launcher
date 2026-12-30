// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.feel

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.SystemClock
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.View
import com.paradox.launcher.skin.HouseSkin
import com.paradox.launcher.skin.Look
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Plays the launcher's voice and the sounds of the games in front. The voice is worked out once and kept as small files. A sound that isn't
 * ready yet is silent: sound can never stop the launcher.
 */
class PoolSpeaker(context: Context, /** Games are switched here. Over a running one nobody does. */ private val row: Boolean = true) : Speaker {
    private val app = context.applicationContext
    private val voice = File(app.cacheDir, "voice")
    private var pool: SoundPool? = null
    private val ids = ConcurrentHashMap<String, Int>()
    private val ready = ConcurrentHashMap.newKeySet<Int>()
    /** Where the tick is felt. Android's own switch for it counts. */
    @Volatile var hand: View? = null

    /** The player's own switch for the tick. */
    @Volatile var ticks = true

    /** Off gives the memory back. */
    @Volatile var on = false; private set

    /** Reads or makes the files, so never on the main thread. */
    @Synchronized
    fun turn(on: Boolean) {
        if (on == this.on) return
        this.on = on
        if (!on) { pool?.release(); pool = null; ids.clear(); ready.clear(); return }
        runCatching {
            // The media volume, like the games.
            val sound = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            pool = SoundPool.Builder().setMaxStreams(6).setAudioAttributes(sound).build().also { p -> p.setOnLoadCompleteListener { _, id, bad -> if (bad == 0) ready += id } }
            val made = HashSet<String>()
            fun own(name: String, of: String = "", sound: () -> FloatArray) { file("$VERSION-$name$of.wav", sound).let { made += it.name; pool?.run { ids[name] = load(it.path, 1) } } }
            // Two recorded hits can come with the app. The notes are always ours.
            if (row) for ((part, strikes) in listOf<Pair<String, (Int) -> List<Strike>>>("pass" to Struck::pass, "land" to Struck::land)) {
                val hit = runCatching { app.assets.open("voice/$part.wav").use { it.readBytes() } }.getOrNull()?.let { Struck.read(it) to "-%08x".format(it.contentHashCode()) }
                val real = hit?.first
                for (n in 0 until Struck.NOTES) if (real == null) own("$part$n") { Struck.sound(strikes(n)) } else own("$part$n", hit.second) { Struck.on(real, n, strikes(n)) }
            }
            // The sound of something earned can be a recording too. A game that has its own plays that one.
            val earned = runCatching { app.assets.openFd("voice/popup.ogg").use { pool?.load(it, 1) } }.getOrNull()
            for ((name, strikes) in Struck.house) if (name == "popup" && earned != null) ids[name] = earned else own(name) { Struck.sound(strikes) }
            if (row) voice.listFiles()?.filter { it.name !in made }?.forEach { it.delete() }
        }.onFailure { Log.w("ParadoxSfx", "No interface sounds on this device", it) }
    }

    /** Made once, then it lies in the cache. */
    private fun file(name: String, sound: () -> FloatArray): File = File(voice, name).also { file ->
        if (file.isFile) return@also
        voice.mkdirs()
        val part = File(voice, "$name.part")
        part.writeBytes(Struck.wav(sound()))
        part.renameTo(file)
    }

    /** The sounds of a game whose menu can come up next. */
    @Synchronized
    fun learn(look: Look) {
        val p = pool ?: return
        val folder = look.folder ?: return
        if (look.id == HouseSkin.ID) return
        for ((name, file) in look.skin.sounds) ids.computeIfAbsent("${look.id}/$name") { p.load(File(folder, file).path, 1) }
    }

    @Synchronized
    fun forget(look: String) { ids.keys.filter { it.startsWith("$look/") }.forEach { k -> ids.remove(k)?.let { ready -= it; pool?.unload(it) } } }

    private var last = ""
    private var lastAt = 0L

    override fun say(sound: String, left: Float, right: Float) {
        val id = ids[sound] ?: return
        // Two parts of the app answer to one press: that is still one sound.
        val now = SystemClock.uptimeMillis()
        if (sound == last && now - lastAt < 40) return
        last = sound; lastAt = now
        if (id in ready) runCatching { pool?.play(id, left, right, if (sound == "move") 0 else 1, 0, 1f) }
    }

    override fun tick(how: Tick) {
        if (ticks) hand?.performHapticFeedback(when (how) { Tick.LIGHT -> HapticFeedbackConstants.CLOCK_TICK; Tick.FIRM -> HapticFeedbackConstants.KEYBOARD_TAP; Tick.CLEAR -> HapticFeedbackConstants.CONTEXT_CLICK })
    }

    private companion object {
        /** Another number when the voice changes. Files of an older one are thrown away. */
        const val VERSION = 1
    }
}
