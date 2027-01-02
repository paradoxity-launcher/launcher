// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.update

import com.paradox.launcher.gpack.GpackReader
import com.paradox.launcher.model.GameEntry
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import org.json.JSONObject

/**
 * Where updates come from: the feed's address and the publisher's public key, both built into
 * the launcher (`paradox.feed.url` / `paradox.feed.key` in android-app/local.properties).
 * Only catalogs signed by that key are trusted, so the host and any mirror or CDN in front of it
 * can change nothing.
 */
data class FeedConfig(val url: String, val publicKey: String) {
    /** The list may lie in several places, written with a space between them. When the first doesn't answer, the next one is asked. */
    val addresses: List<String> = url.split(' ', ',', '\n').filter { it.isNotBlank() }
    val configured: Boolean get() = addresses.isNotEmpty() && publicKey.isNotBlank()

    /** Base URLs ending in '/', the main one first, and the feed file's name. */
    val bases: List<String> = addresses.map {
        when {
            it.endsWith(".json") -> it.substring(0, it.lastIndexOf('/') + 1)
            it.endsWith("/") -> it
            else -> "$it/"
        }
    }.distinct()
    val base: String get() = bases.firstOrNull().orEmpty()
    val feedName: String get() = addresses.firstOrNull()?.takeIf { it.endsWith(".json") }?.substringAfterLast('/') ?: "feed.json"
    /** Host shown in the launcher (no path). */
    val host: String get() = runCatching { URL(base).host }.getOrDefault(url)
}

data class CatalogEntry(
    val id: String,
    val kind: String,
    val title: String,
    val version: String,
    /** Content hash of the build (what an installed pack's QuickMeta `content_hash` is compared with). */
    val build: String,
    val size: Long,
    val sha256: String,
    val pack: String,
    val index: String,
    val indexSize: Long,
    val indexSha256: String,
    val notes: String,
    val targetGame: String,
    /** First 16 characters of an older build → download size of the update from it. */
    val updatesFrom: Map<String, Long>,
    /** The launcher's own APK ([kind] `launcher`): its Android versionCode. */
    val versionCode: Long = 0L,
    /** The launcher's own APK: SHA-256 of each signer's certificate (hex, sorted). */
    val signers: List<String> = emptyList(),
    /** Where this game's files are when they don't lie beside the list: base addresses ending in '/'. */
    val at: List<String> = emptyList(),
    /** Versions of one game share a `group`; `variant` names this one. */
    val group: String = "",
    val variant: String = "",
    val links: List<FeedLink> = emptyList(),
    /** Cover, wide picture and logo as feed files (slot to file), for games not installed yet. Videos are not shown, so none is fetched. */
    val art: Map<String, ArtRef> = emptyMap(),
    /** What changed in each version, newest first (empty in feeds from before it existed). */
    val history: List<Release> = emptyList(),
    /** The disc its player brings, as it is printed on it. A disc finds its game by this. */
    val disc: String = "",
    /** What its player brings from a PC. "Islands 1.4" */
    val copy: String = "",
    /** Earlier versions of that copy which the launcher renews by itself, and how much it loads from the makers for that. */
    val follows: Map<String, Long> = emptyMap(),
    /** The game's own colour, 0 for none ([com.paradox.launcher.model.GameEntry.colour]). */
    val colour: Int = 0
) {
    val isLauncher: Boolean get() = kind == LauncherUpdate.KIND

    /** Its file is not enough: the player brings a disc or a copy. */
    val asks: Boolean get() = disc.isNotEmpty() || copy.isNotEmpty()
    /** What that is, in the words of a sentence. */
    val asked: String get() = if (disc.isNotEmpty()) "your own disc image" else if (copy.isNotEmpty()) "your own $copy from a PC" else ""

    /** This version wants another disc or copy than the one [mine] was made with. Until the player brings it, nobody can play. */
    fun asksMoreThan(mine: GameEntry): Boolean =
        disc.isNotEmpty() && "\"$disc\"" !in mine.requiresDisc || copy.isNotEmpty() && (mine.requiresCopy.isBlank() || copy != mine.copyName && mine.copyName !in follows)

    /** What comes from the makers of the game beside [downloadFrom], for a player who has [mine]. */
    fun fromMakers(mine: GameEntry?): Long = if (mine == null || mine.requiresCopy.isBlank() || copy == mine.copyName) 0L else follows[mine.copyName] ?: 0L

    /** Bytes to download for a player who has [installedBuild] (the full size if unknown). */
    fun downloadFrom(installedBuild: String?): Long =
        installedBuild?.take(16)?.let { updatesFrom[it] } ?: size

    /** Index of [installedBuild] in this feed (the publisher keeps old indexes). */
    fun indexPathFor(installedBuild: String): String =
        index.substring(0, index.lastIndexOf('/') + 1) + installedBuild.take(16) + ".pidx"
}

/** A file of the feed checked by size and SHA-256 before use. */
data class ArtRef(val path: String, val size: Long, val sha256: String) {
    val ext: String get() = path.substringAfterLast('.', "jpg").lowercase().takeIf { it in setOf("jpg", "png", "webp", "mp4") } ?: "jpg"
}

data class Catalog(val serial: Long, val mirrors: List<String>, val entries: List<CatalogEntry>, val links: List<FeedLink> = emptyList(),
    /** Where players meet, once there is such a place. */ val network: com.paradox.launcher.social.NetAddress? = null,
    /** A newer list of open graphics drivers than the one in the app. */ val drivers: JSONObject? = null,
    /** The address it came from just now. Empty for the one kept on the device. */ val from: String = "",
    /** Games that are on their way. */ val soon: List<Soon> = emptyList())

/** A game that is announced and can't be loaded yet. It is shown with the words "Coming soon". [notes]: one sentence about it. */
data class Soon(val id: String, val title: String, val notes: String = "", val colour: Int = 0) {
    companion object {
        private val ID = Regex("[a-z0-9_-]{1,64}")
        fun parse(a: org.json.JSONArray?): List<Soon> = if (a == null) emptyList() else List(a.length()) { a.optJSONObject(it) }
            .mapNotNull { o -> o?.let { Soon(it.optString("id"), it.optString("title").trim().take(60), it.optString("notes").trim().take(200), GpackReader.colour(it.optString("colour"))) } }
            .filter { ID.matches(it.id) && it.title.isNotEmpty() }.distinctBy { it.id }.take(8)
    }
}

/** A publisher's link (signed with the catalog). Opened in the system browser, never fetched here. */
data class FeedLink(val title: String, val url: String) {
    companion object {
        fun parse(a: org.json.JSONArray?): List<FeedLink> = if (a == null) emptyList() else List(a.length()) { a.optJSONObject(it) }
            .mapNotNull { o -> o?.let { FeedLink(it.optString("title").take(40), it.optString("url")) } }
            .filter { it.title.isNotBlank() && it.url.startsWith("https://") }
            .take(8)
    }
}

class FeedException(message: String) : IOException(message)

/** Reads files and byte ranges from a feed. [base] is the feed's own address or a mirror. */
interface FeedTransport {
    fun get(base: String, rel: String): ByteArray
    /** Opens exactly [len] bytes from [offset] of [rel]. */
    fun openRange(base: String, rel: String, offset: Long, len: Long): InputStream
}

/**
 * Plain HTTPS with no cookies, no identifiers and a generic user agent: the host sees an
 * address and the files asked for, nothing else.
 */
class HttpTransport(private val connectTimeoutMs: Int = 10_000, private val readTimeoutMs: Int = 30_000) : FeedTransport {
    private fun open(url: String, range: String?): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = connectTimeoutMs
        c.readTimeout = readTimeoutMs
        c.useCaches = false
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "Paradox")
        c.setRequestProperty("Accept-Encoding", "identity")
        if (range != null) c.setRequestProperty("Range", range)
        return c
    }

    override fun get(base: String, rel: String): ByteArray {
        val c = open(base + rel, null)
        try {
            val code = c.responseCode
            if (code != 200) throw FeedException("${base + rel}: HTTP $code")
            return c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }

    /** Where an address led the last time. The files of a release on GitHub lie behind a second one, and asking for that with every piece would double the time. */
    private val behind = ConcurrentHashMap<String, String>()

    override fun openRange(base: String, rel: String, offset: Long, len: Long): InputStream {
        val url = base + rel
        val range = "bytes=$offset-${offset + len - 1}"
        fun fits(code: Int) = code == 206 || (code == 200 && offset == 0L)
        // Such an address works for some minutes only. When it has gone stale, the first one names the next.
        val known = behind[url]?.let { there ->
            open(there, range).let { c ->
                if (runCatching { fits(c.responseCode) }.getOrDefault(false)) c else { c.disconnect(); behind.remove(url, there); null }
            }
        }
        val c = known ?: open(url, range)
        if (known == null) {
            val code = c.responseCode
            if (!fits(code)) {
                c.disconnect()
                throw FeedException("$url: HTTP $code to a range request")
            }
            val there = c.url.toString()
            if (there != url) behind[url] = there
        }
        val body = c.inputStream
        return object : InputStream() {
            override fun read(): Int = body.read()
            override fun read(b: ByteArray, off: Int, l: Int): Int = body.read(b, off, l)
            override fun close() { runCatching { body.close() }; c.disconnect() }
        }
    }
}

/**
 * Fetches and checks the signed catalog. [stateFile] remembers the highest catalog serial seen,
 * so a stale mirror cannot serve an older catalog and roll players back.
 */
class FeedClient(
    val config: FeedConfig,
    private val stateFile: File,
    val transport: FeedTransport = HttpTransport()
) {
    private val publicKey: PublicKey by lazy {
        val der = Base64.getDecoder().decode(config.publicKey.trim())
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der))
    }

    /** Where the files of [entry] are: its own place if the list names one. Otherwise where the list came from, then the other addresses. */
    fun bases(catalog: Catalog, entry: CatalogEntry): List<String> =
        entry.at.ifEmpty { (listOf(catalog.from) + config.bases + catalog.mirrors).filter { it.isNotEmpty() }.distinct() }

    /**
     * The newest list. The first address that has a good one counts: signed, and not older than one seen before. After the built-in
     * addresses come the mirrors the last list named, so the publisher can move to a place no launcher knew when it was built.
     */
    fun fetchCatalog(): Catalog {
        var why: Exception? = null
        for (base in (config.bases + cachedCatalog()?.mirrors.orEmpty()).distinct()) {
            try {
                val bytes = transport.get(base, config.feedName)
                val catalog = verify(bytes)
                val seen = lastSerial()
                if (catalog.serial < seen) {
                    throw FeedException("The update server sent an older catalog (${catalog.serial} < $seen); try again later.")
                }
                if (catalog.serial > seen) saveSerial(catalog.serial)
                runCatching { writeAtomic(cacheFile, bytes) }
                return catalog.copy(from = base)
            } catch (e: Exception) {
                if (why == null) why = e
            }
        }
        throw why ?: FeedException("No update server is set")
    }

    /** The feed's own copy, kept beside [stateFile] so the update list survives a restart. */
    private val cacheFile get() = File(stateFile.parentFile, "feed_cache.json")

    /** Downloads a feed file into [dir] once (named by its hash) and checks it. Null on failure. */
    fun fetchArt(ref: ArtRef, dir: File, bases: List<String> = config.bases): File? = runCatching {
        val out = File(dir, "${ref.sha256.take(32)}.${ref.ext}")
        if (out.isFile && out.length() == ref.size) return@runCatching out
        dir.mkdirs()
        val bytes = bases.firstNotNullOfOrNull { b ->
            runCatching { transport.get(b, ref.path) }.getOrNull()?.takeIf { it.size.toLong() == ref.size && hex(sha256(it)) == ref.sha256 }
        } ?: throw FeedException("${ref.path}: not there, or not the file the list names")
        val tmp = File(dir, out.name + ".part").also { it.writeBytes(bytes) }
        if (!tmp.renameTo(out)) {
            tmp.delete()
            return@runCatching null
        }
        out
    }.getOrNull()

    /**
     * The last catalog [fetchCatalog] accepted, checked again: the signature must still match this
     * launcher's key and it must not be older than the newest catalog seen. Null when there is none.
     */
    fun cachedCatalog(): Catalog? = runCatching {
        verify(cacheFile.readBytes()).takeIf { it.serial >= lastSerial() }
    }.getOrNull()

    /** Checks the signature and parses the catalog. */
    fun verify(feedJson: ByteArray): Catalog {
        val feed = JSONObject(String(feedJson, Charsets.UTF_8))
        if (feed.optString("format") != "paradox-feed-1") throw FeedException("Not a Paradox feed")
        val catalogBytes = Base64.getDecoder().decode(feed.getString("catalog"))
        val sig = Base64.getDecoder().decode(feed.getString("sig"))
        val ok = runCatching {
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(publicKey)
                update(catalogBytes)
                verify(sig)
            }
        }.getOrDefault(false)
        if (!ok) throw FeedException("The update catalog is not signed by this launcher's publisher key")
        return parseCatalog(JSONObject(String(catalogBytes, Charsets.UTF_8)))
    }

    /** The first address names the feed. The others only serve the same one. */
    private val serialKey get() = config.addresses.firstOrNull().orEmpty() + "|" + config.publicKey.take(24)

    private fun lastSerial(): Long = runCatching { JSONObject(stateFile.readText()).optLong(serialKey, 0L) }.getOrDefault(0L)

    private fun saveSerial(serial: Long) {
        val json = runCatching { JSONObject(stateFile.readText()) }.getOrDefault(JSONObject())
        json.put(serialKey, serial)
        writeAtomic(stateFile, json.toString().toByteArray())
    }

    private fun writeAtomic(file: File, bytes: ByteArray) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".partial")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    /** The piece index of [entry], checked against the signed catalog. */
    fun fetchIndex(entry: CatalogEntry, bases: List<String>): PieceIndex {
        var last: Exception? = null
        for (b in bases) {
            try {
                val bytes = transport.get(b, entry.index)
                if (bytes.size.toLong() != entry.indexSize || hex(sha256(bytes)) != entry.indexSha256) {
                    throw FeedException("Piece index does not match the signed catalog")
                }
                val idx = PieceIndex.decode(bytes)
                if (idx.fileSize != entry.size || hex(idx.fileSha256) != entry.sha256) {
                    throw FeedException("Piece index does not match the signed catalog")
                }
                return idx
            } catch (e: Exception) {
                last = e
            }
        }
        throw last ?: FeedException("No mirror answered")
    }

    companion object {
        fun parseCatalog(j: JSONObject): Catalog {
            if (j.optInt("format", 1) > 1) throw FeedException("This needs a newer launcher.")
            val mirrors = j.optJSONArray("mirrors")?.let { a ->
                List(a.length()) { a.getString(it).let { m -> if (m.endsWith("/")) m else "$m/" } }
            }.orEmpty()
            val games = j.optJSONArray("games")
            val entries = (0 until (games?.length() ?: 0)).mapNotNull { i ->
                val g = games!!.getJSONObject(i)
                val pack = g.optString("pack")
                val index = g.optString("index")
                // Paths stay inside the feed.
                if (pack.isBlank() || index.isBlank() || listOf(pack, index).any { it.contains("..") || it.startsWith("/") || it.contains("://") }) {
                    return@mapNotNull null
                }
                val from = g.optJSONObject("updates_from")
                CatalogEntry(
                    id = g.getString("id"),
                    kind = g.optString("kind", "game"),
                    title = g.optString("title", g.getString("id")),
                    version = g.optString("version"),
                    build = g.optString("build"),
                    size = g.getLong("size"),
                    sha256 = g.getString("sha256"),
                    pack = pack,
                    index = index,
                    indexSize = g.getLong("index_size"),
                    indexSha256 = g.getString("index_sha256"),
                    notes = g.optString("notes"),
                    targetGame = g.optString("target_game"),
                    updatesFrom = from?.keys()?.asSequence()?.associateWith { from.getLong(it) }.orEmpty(),
                    versionCode = g.optLong("version_code", 0L),
                    signers = g.optJSONArray("signers")?.let { a -> List(a.length()) { a.getString(it).lowercase() }.sorted() }.orEmpty(),
                    at = g.optJSONArray("at")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.endsWith("/") } }.orEmpty(),
                    group = g.optString("group"),
                    disc = g.optString("disc"),
                    copy = g.optString("copy"),
                    follows = g.optJSONObject("copy_from")?.let { f -> f.keys().asSequence().associateWith { f.optLong(it) } }.orEmpty(),
                    colour = GpackReader.colour(g.optString("colour")),
                    variant = g.optString("variant"),
                    links = FeedLink.parse(g.optJSONArray("links")),
                    history = g.optJSONArray("history")?.let { a ->
                        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { r ->
                            Release(r.optString("build").take(16), r.optString("version"), r.optLong("version_code", 0L), r.optString("notes"))
                        }
                    }.orEmpty(),
                    art = g.optJSONObject("art")?.let { a ->
                        a.keys().asSequence().filter { it != "trailer" }.mapNotNull { k ->
                            a.optJSONObject(k)?.let { o -> ArtRef(o.optString("path"), o.optLong("size"), o.optString("sha256").lowercase()) }
                                ?.takeIf { it.path.isNotBlank() && !it.path.contains("..") && it.size in 1..(64L shl 20) && it.sha256.length == 64 }
                                ?.let { k to it }
                        }.toMap()
                    }.orEmpty()
                )
            }
            return Catalog(j.optLong("serial", 0L), mirrors, entries, FeedLink.parse(j.optJSONArray("links")),
                com.paradox.launcher.social.NetAddress.of(j.optString("network")), j.optJSONObject("drivers"), soon = Soon.parse(j.optJSONArray("soon")))
        }

        fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
        fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(java.util.Locale.US, it) }
    }
}
