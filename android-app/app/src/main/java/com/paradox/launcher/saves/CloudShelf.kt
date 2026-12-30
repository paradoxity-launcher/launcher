// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.saves

import com.paradox.launcher.social.NetPipe
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.IOException
import java.util.Base64

/** A version that lies in the cloud, still locked. */
class CloudHead(val game: String, val n: Int, val lid: ByteArray)

/** The player's own shelf on the server. It holds locked pieces and knows nothing about them. One thread at a time. */
interface CloudShelf : Closeable {
    /** The newest version of every game. */
    fun all(): List<CloudHead>
    /** All versions of one game, the newest first. */
    fun versions(game: String): List<CloudHead>
    /** Which of these pieces are not there yet. */
    fun lack(names: Collection<String>): Set<String>
    fun piece(name: String, box: ByteArray)
    /** A new version, after its pieces. [after]: the number of the one it follows. Answers "ok", or why not. */
    fun put(game: String, after: Int, pieces: Collection<String>, lid: ByteArray): String
    fun get(name: String): ByteArray
    fun drop(game: String)
    /** How much the player has there, and may have. In bytes. */
    val used: Long
    val most: Long
}

/** The real one, over a connection of its own. */
class NetShelf(private val pipe: NetPipe) : CloudShelf {
    private val b = ByteArray(NetPipe.MOST)
    override var used = 0L; private set
    override var most = 0L; private set

    private fun say(what: String, vararg with: Pair<String, Any>) {
        val text = JSONObject().put("t", what).apply { with.forEach { (k, v) -> put(k, v) } }.toString().toByteArray()
        pipe.write(text, text.size)
    }

    /** Everything up to the end of the answer. */
    private fun hear(each: (JSONObject) -> Unit = {}): String {
        while (true) {
            val o = JSONObject(String(b, 0, pipe.readInto(b)))
            if (o.getString("t") != "re") { each(o); continue }
            if (o.optLong("most") > 0) { used = o.optLong("used"); most = o.optLong("most") }
            return o.getString("re")
        }
    }

    private fun heads(): List<CloudHead> = buildList {
        val re = hear { o -> add(CloudHead(o.getString("game"), o.getInt("n"), Base64.getDecoder().decode(o.getString("lid")))) }
        if (re != "ok") throw IOException(re)
    }

    override fun all(): List<CloudHead> { say("all"); return heads() }
    override fun versions(game: String): List<CloudHead> { say("game", "game" to game); return heads() }

    override fun lack(names: Collection<String>): Set<String> {
        say("lack", "names" to JSONArray(names))
        val o = JSONObject(String(b, 0, pipe.readInto(b)))
        val l = o.optJSONArray("names") ?: throw IOException(o.optString("re"))
        return (0 until l.length()).mapTo(HashSet(), l::getString)
    }

    override fun piece(name: String, box: ByteArray) {
        val m = ByteArray(1 + name.length / 2 + box.size)
        m[0] = 1
        for (i in 0 until name.length / 2) m[1 + i] = name.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        box.copyInto(m, 1 + name.length / 2)
        pipe.write(m, m.size)
    }

    override fun put(game: String, after: Int, pieces: Collection<String>, lid: ByteArray): String {
        say("put", "game" to game, "after" to after, "pieces" to JSONArray(pieces), "lid" to Base64.getEncoder().encodeToString(lid))
        return hear()
    }

    override fun get(name: String): ByteArray {
        say("get", "name" to name)
        val n = pipe.readInto(b)
        if (b[0].toInt() != 1) throw IOException(JSONObject(String(b, 0, n)).optString("re"))
        return b.copyOfRange(17, n)
    }

    override fun drop(game: String) { say("drop", "game" to game); hear() }
    override fun close() = pipe.close()
}
