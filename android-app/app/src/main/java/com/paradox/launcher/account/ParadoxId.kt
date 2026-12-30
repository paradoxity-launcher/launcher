// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.account

import com.paradox.launcher.play.PlayFiles
import org.json.JSONObject
import java.io.File
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal fun hmac(key: ByteArray, text: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(text) }

/**
 * The account: a name and a key pair, made on this device. Whoever has the private half is the
 * player, so it is only ever written to two places: the launcher's own folder, and the file the
 * player saves. It never goes into a log, a report or to a server; ours gets [publicKey].
 */
class ParadoxId private constructor(val name: String, private val secret: ByteArray, private val open: ByteArray) {
    val publicKey: String get() = Base64.getEncoder().encodeToString(open)
    val fileName: String get() = "$name$EXTENSION"

    fun sign(message: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").run {
        initSign(KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(secret)))
        update(message)
        sign()
    }

    /** A secret for one purpose, the same on every device with this file. Nobody gets from it back to the account. */
    fun keyFor(purpose: String): ByteArray = hmac(hmac("paradox id, keys, 1".toByteArray(), secret), purpose.toByteArray())

    fun renamed(to: String) = ParadoxId(to, secret, open)

    /** The ID file. The first line is for a person who opens it. */
    fun toFile(): String {
        val e = Base64.getEncoder()
        val (key, pub) = e.encodeToString(secret) to e.encodeToString(open)
        return "$NOTE\n" + JSONObject().put("paradox_id", 1).put("name", name).put("key", key).put("public", pub).put("check", check(name, key, pub)).toString() + "\n"
    }

    override fun toString() = "@$name"

    companion object {
        const val EXTENSION = ".paradox-id"
        private const val NOTE = "# This file is your Paradox account. Never send it to anyone. Keep a copy in a safe place."

        fun create(name: String): ParadoxId {
            val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
            return ParadoxId(name, pair.private.encoded, pair.public.encoded)
        }

        /** Null when the text is no ID file, is damaged, or its two halves don't belong together. */
        fun of(file: String): ParadoxId? = runCatching {
            val o = JSONObject(file.lineSequence().filterNot { it.startsWith("#") }.joinToString("\n"))
            val (name, key, pub) = Triple(o.getString("name"), o.getString("key"), o.getString("public"))
            if (o.getInt("paradox_id") != 1 || NameRules.problem(name) != null || o.getString("check") != check(name, key, pub)) return null
            val d = Base64.getDecoder()
            val id = ParadoxId(name, d.decode(key), d.decode(pub))
            val probe = "paradox".toByteArray()
            id.takeIf { verify(it.open, probe, it.sign(probe)) }
        }.getOrNull()

        fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean = runCatching {
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(publicKey)))
                update(message)
                verify(signature)
            }
        }.getOrDefault(false)

        /** Finds a file cut short or changed by accident. It is no protection against anyone. */
        private fun check(vararg parts: String) =
            MessageDigest.getInstance("SHA-256").digest(parts.joinToString("\n").toByteArray()).take(8).joinToString("") { "%02x".format(it) }
    }
}

/** Keeps the account on this device. Give it a folder that is not part of the phone's cloud backup. */
class AccountStore(folder: File) {
    private val file = File(folder, "account.id")
    fun load(): ParadoxId? = runCatching { ParadoxId.of(file.readText()) }.getOrNull()
    /** False when it could not be written: then there is no account. */
    fun save(id: ParadoxId): Boolean = runCatching { PlayFiles.writeWhole(file, id.toFile()); load() != null }.getOrDefault(false)
    fun remove() { file.delete() }
}
