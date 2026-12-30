// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.saves

import com.paradox.launcher.account.hmac
import com.paradox.launcher.runner.NativePortBridge
import com.paradox.launcher.social.hex
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.SecureRandom
import java.util.zip.Deflater
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** What a version in the cloud says about itself. Only the player can read it. */
data class SaveLid(
    val at: Long, val device: String, val minutes: Int, val bytes: Long,
    /** Stands for all files with everything in them. Equal means: the same save. */
    val content: String,
    /** Stands for the achievements that came along. */
    val goals: String,
    /** The pieces with the list of files. */
    val index: List<String>,
    /** The saves this one came out of, the oldest first, each as the start of its [content]. So one that is only older is told apart from one that went another way. */
    val past: List<String> = emptyList()
) {
    fun toJson(): JSONObject = JSONObject().put("v", 2).put("at", at).put("device", device.take(40)).put("minutes", minutes).put("bytes", bytes)
        .put("content", content).put("goals", goals).put("index", JSONArray(index)).put("past", JSONArray(past))

    companion object {
        /** Null for one a newer launcher made in a way we don't know. */
        fun of(o: JSONObject): SaveLid? {
            if (o.optInt("v") != 2) return null
            fun list(a: JSONArray) = List(a.length()) { a.getString(it) }
            return SaveLid(o.getLong("at"), o.optString("device"), o.optInt("minutes"), o.optLong("bytes"), o.getString("content"), o.optString("goals"), list(o.getJSONArray("index")), list(o.optJSONArray("past") ?: JSONArray()))
        }
    }
}

/**
 * Locks saves before they leave the device. The key comes out of the player's ID file, so the same
 * file opens them on any device, and nobody else can, our server neither. A piece is named after what
 * is in it, with the key in between: equal pieces are sent once, and a name tells nobody anything.
 */
class SaveKey(master: ByteArray) {
    private val games = hmac(master, "games".toByteArray())
    private val names = hmac(master, "names".toByteArray())
    private val locks = hmac(master, "locks".toByteArray())
    private val lids = hmac(master, "lids".toByteArray())

    class Piece(val name: String, val box: ByteArray)

    /** Which game it is, for the server: a number. */
    fun game(id: String): String = hex(hmac(games, id.toByteArray()).copyOf(NAME))

    fun lock(plain: ByteArray, from: Int = 0, size: Int = plain.size - from, level: Int = BEST): Piece {
        val packed = pack(if (from == 0) plain else plain.copyOfRange(from, from + size), size, level)
        val name = hmac(names, packed).copyOf(NAME)
        // This key exists for exactly these bytes, so the number that must never repeat can stand still.
        return Piece(hex(name), gcm(Cipher.ENCRYPT_MODE, hmac(locks, name), ByteArray(12), name).doFinal(packed))
    }

    /** Throws when it is damaged, or not what was asked for. */
    fun open(name: String, box: ByteArray): ByteArray {
        val n = bytes(name)
        return unpack(gcm(Cipher.DECRYPT_MODE, hmac(locks, n), ByteArray(12), n).doFinal(box))
    }

    fun lockLid(game: String, lid: SaveLid): ByteArray {
        val b = lid.toJson().toString().toByteArray()
        val number = ByteArray(12).also(SecureRandom()::nextBytes)
        return number + gcm(Cipher.ENCRYPT_MODE, lids, number, game.toByteArray()).doFinal(pack(b, b.size, BEST))
    }

    fun openLid(game: String, box: ByteArray): SaveLid? = runCatching {
        SaveLid.of(JSONObject(String(unpack(gcm(Cipher.DECRYPT_MODE, lids, box.copyOf(12), game.toByteArray()).doFinal(box, 12, box.size - 12)))))
    }.getOrNull()

    private fun gcm(mode: Int, key: ByteArray, number: ByteArray, about: ByteArray): Cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, number))
        updateAAD(about)
    }

    private fun bytes(hex: String): ByteArray {
        if (hex.length != NAME * 2) throw IOException("not a name")
        return ByteArray(NAME) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    /** One byte says how: 2 Zstandard, 1 Deflate where there is no native library, 0 as it is, because it didn't get smaller. */
    private fun pack(b: ByteArray, size: Int, level: Int): ByteArray {
        NativePortBridge.squeeze(b, size, level)?.let { return byteArrayOf(2) + it }
        val d = Deflater(Deflater.BEST_COMPRESSION, true)
        try {
            d.setInput(b, 0, size); d.finish()
            val out = ByteArray(size + 1)
            out[0] = 1
            val n = if (size == 0) 0 else d.deflate(out, 1, size)
            return if (d.finished() && n < size) out.copyOf(n + 1) else byteArrayOf(0) + b.copyOf(size)
        } finally { d.end() }
    }

    private fun unpack(b: ByteArray): ByteArray {
        if (b.isEmpty()) throw IOException("empty")
        when (b[0].toInt()) {
            0 -> return b.copyOfRange(1, b.size)
            2 -> return NativePortBridge.expand(b, 1, MOST) ?: throw IOException("damaged")
        }
        val i = Inflater(true)
        try {
            i.setInput(b, 1, b.size - 1)
            val out = ByteArrayOutputStream(b.size * 3)
            val part = ByteArray(16 * 1024)
            while (!i.finished()) {
                val n = i.inflate(part)
                if (n == 0 && (i.needsInput() || i.needsDictionary())) throw IOException("cut short")
                out.write(part, 0, n)
                if (out.size() > MOST) throw IOException("too long")
            }
            return out.toByteArray()
        } finally { i.end() }
    }

    companion object {
        private const val NAME = 16
        /** Nothing is that long. */
        private const val MOST = 16 shl 20
        /** Zstandard's levels. A phone packs one to two megabytes a second with the best one, and unpacks both equally fast. */
        const val BEST = 19
        const val QUICK = 9
    }
}
