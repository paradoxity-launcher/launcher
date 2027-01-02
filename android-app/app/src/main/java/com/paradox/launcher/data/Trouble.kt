// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.data

import android.util.Log
import com.paradox.launcher.debug.Exact
import java.io.EOFException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * What went wrong, in one sentence for the player. The system's own texts name addresses, folders
 * and code, so they go into the log and never onto the screen. The app's own messages pass when
 * they are whole sentences: that is why they end with a full stop.
 */
object Trouble {
    const val OFFLINE = "No internet connection."
    const val SILENT = "The server doesn't answer. Try again later."
    const val FULL = "Not enough free space on this device."
    const val CHANGED = "The file is not the one Paradox signed, so it was refused."
    const val UNKNOWN = "Something went wrong. Try again."

    fun why(e: Throwable?): String {
        if (e != null) runCatching { Log.w("Paradox", "told the player: ${plain(e)}", e) }
        return plain(e) + exact(e)
    }

    /** What exactly, in brackets behind it, so that a photo of the message is enough for whoever helps. No addresses, no folders. */
    internal fun exact(e: Throwable?): String {
        val all = generateSequence(e) { it.cause.takeIf { c -> c !== it } }.take(6).toList()
        val said = all.mapNotNull { it.message }
        if (all.isEmpty() || said.any { isSentence(it) && it in plain(e) } || said.any { "Not enough space" in it }) return ""
        val code = said.firstNotNullOfOrNull { CODED.find(it)?.value } ?: all.last().javaClass.simpleName.ifEmpty { "unknown" }
        val more = if (plain(e) == UNKNOWN) said.lastOrNull()?.let { ": " + Exact.clean(it).take(90) }.orEmpty() else ""
        return " ($code$more)"
    }

    internal fun plain(e: Throwable?): String {
        val all = generateSequence(e) { it.cause.takeIf { c -> c !== it } }.take(6).toList()
        val said = all.mapNotNull { it.message }
        fun says(vararg words: String) = said.any { m -> words.any { m.contains(it, ignoreCase = true) } }
        return when {
            all.any { it is UnknownHostException || it is ConnectException || it is NoRouteToHostException } || says("Network is unreachable") -> OFFLINE
            all.any { it is SSLException } -> "The connection was not safe, so it was stopped."
            says("Not enough space") -> said.firstNotNullOfOrNull { NEEDS.find(it) }?.let { "Not enough free space. It ${it.value}." } ?: FULL
            says("ENOSPC", "No space left") -> FULL
            // Without the list itself there is nothing to check again: its place is gone, or isn't there yet.
            says("feed.json: HTTP 4") -> SILENT
            says("HTTP 404") -> "The file is not on the server any more. Check for updates again."
            all.any { it is SocketTimeoutException || it is EOFException || it is SocketException } || says("HTTP 5", "HTTP 4", "Server answered", "No mirror answered") -> SILENT
            says("not signed", "checksum", "does not match", "do not match", "integrity", "another certificate") -> CHANGED
            else -> said.firstOrNull(::isSentence) ?: UNKNOWN
        }
    }

    private val CODED = Regex("""(?:HTTP|answered) \d{3}|\bE[A-Z]{3,}\b""")
    private val NEEDS = Regex("needs [0-9.,]+ [A-Z]?B, [0-9.,]+ [A-Z]?B free")
    private val CODE = Regex("""[/\\<>{}=]|\bjava\b|Exception|\bnull\b|0x|errno""")
    private fun isSentence(m: String) = m.length in 8..160 && m[0].let { it.isUpperCase() || it.isDigit() } && m.endsWith('.') && !CODE.containsMatchIn(m)
}
