// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.feel

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.util.Log
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import kotlin.coroutines.resume

/** Plays music from a file with what Android brings. Whatever goes wrong with a file ends in silence. */
class AndroidInstrument(context: Context) : TitleMusic.Instrument {
    private val audio = context.applicationContext.getSystemService(AudioManager::class.java)
    private val how = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()

    /** Our own sounds and the games are played as a game, a music app plays as media. */
    override fun free(): Boolean = runCatching { audio.activePlaybackConfigurations.none { it.audioAttributes.usage == AudioAttributes.USAGE_MEDIA } }.getOrDefault(true)

    override suspend fun open(file: File, over: () -> Unit): TitleMusic.Tune? = suspendCancellableCoroutine { c ->
        val player = MediaPlayer()
        c.invokeOnCancellation { player.release() }
        fun answer(t: TitleMusic.Tune?) { if (c.isActive) c.resume(t) else player.release() }
        runCatching {
            player.setAudioAttributes(how)
            player.setOnPreparedListener { answer(Playing(player, over)) }
            player.setOnErrorListener { _, what, more -> Log.w("Paradox", "No title music: $what $more"); if (c.isActive) { player.release(); c.resume(null) } else over(); true }
            player.setDataSource(file.path)
            player.prepareAsync()
        }.onFailure { Log.w("Paradox", "No title music", it); if (c.isActive) { player.release(); c.resume(null) } }
    }

    private inner class Playing(private val player: MediaPlayer, over: () -> Unit) : TitleMusic.Tune {
        /** Somebody starts their own music, or a call comes in: then ours is over. */
        private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(how).setOnAudioFocusChangeListener { if (it < 0) over() }.build()
        init { player.isLooping = true }

        override fun play(): Boolean {
            if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
            return runCatching { player.start() }.isSuccess
        }
        override fun pause() { runCatching { player.pause() }; audio.abandonAudioFocusRequest(focus) }
        override fun rewind() { runCatching { player.seekTo(0) } }
        override fun loud(v: Float) { runCatching { player.setVolume(v, v) } }
        override fun close() { audio.abandonAudioFocusRequest(focus); player.release() }
    }
}
