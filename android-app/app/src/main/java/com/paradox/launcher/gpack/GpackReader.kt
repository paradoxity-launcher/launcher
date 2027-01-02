// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.gpack

import com.paradox.launcher.bring.Arrivals
import com.paradox.launcher.library.FileSearch
import com.paradox.launcher.library.QuietFolders
import com.paradox.launcher.model.AchievementItem
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.GameProfile
import com.paradox.launcher.model.GpackProfileKind
import com.paradox.launcher.model.LookSource
import com.paradox.launcher.model.CreditsSource
import com.paradox.launcher.model.ModEntry
import com.paradox.launcher.model.MultiplayerInfo
import com.paradox.launcher.model.PortNumber
import com.paradox.launcher.model.PortSetting
import com.paradox.launcher.model.PortSettingOption
import com.paradox.launcher.model.TuningPreset
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import org.json.JSONObject

/**
 * Pure-Kotlin reader for `.paradox` v1 archives (ex-`.gpack`): an 80-byte binary header with
 * magic `PARADOX\0` (legacy `GPACK01\0` still accepted), CRC32 and QuickMeta JSON.
 * Matches `format.rs` byte-for-byte, so scanning hundreds of archives on internal/microSD
 * storage takes milliseconds with zero JNI overhead.
 */
object GpackReader {

    val MAGIC_PARADOX: ByteArray = "PARADOX".toByteArray(Charsets.US_ASCII) + 0
    val MAGIC_GPACK: ByteArray = "GPACK01".toByteArray(Charsets.US_ASCII) + 0
    private const val HEADER_SIZE = 80
    private const val MAX_ART_BYTES = 32L shl 20
    private const val DAY = 24 * 60 * 60 * 1000L

    /**
     * Where art embedded in packs is unpacked to (set once by the app; null: embedded art unused). Never a place that Android
     * clears by itself: the launcher remembers where the pictures are.
     */
    @Volatile var artDir: File? = null

    /**
     * One art slot of QuickMeta `art`, as a file: an embedded blob `{offset, len, mime}` (copied once to
     * [artDir]) or, from older tools, a path next to the pack.
     */
    fun artPath(pack: File, art: JSONObject?, slot: String): String? {
        if (art == null) return null
        art.optJSONObject(slot)?.let { blob -> return embeddedArt(pack, blob, slot) }
        val rel = art.optString(slot).takeIf { it.isNotBlank() } ?: return null
        return File(pack.parentFile, rel).takeIf { it.isFile }?.absolutePath
    }

    /** What is in one art slot, straight out of the pack: for what a game must never be without, because a copy of it could be gone. */
    fun art(pack: File, slot: String): ByteArray? = runCatching {
        val art = readQuickMeta(pack)?.second?.optJSONObject("art") ?: return null
        art.optJSONObject(slot)?.let { return bytesOf(pack, it) }
        art.optString(slot).takeIf { it.isNotBlank() }?.let { File(pack.parentFile, it) }?.takeIf { it.length() in 1..MAX_ART_BYTES }?.readBytes()
    }.getOrNull()

    private fun bytesOf(pack: File, blob: JSONObject): ByteArray? {
        val offset = blob.optLong("offset", -1)
        val len = blob.optLong("len", 0)
        if (offset < HEADER_SIZE || len <= 0 || len > MAX_ART_BYTES || offset + len > pack.length()) return null
        return ByteArray(len.toInt()).also { bytes -> RandomAccessFile(pack, "r").use { raf -> raf.seek(offset); raf.readFully(bytes) } }
    }

    /**
     * Throws away the pictures no game has any more: every version of a game brings its own. Only what has been lying there for a day:
     * somebody may be looking at a pack that is not one of the games yet.
     */
    fun tidyArt(games: List<GameEntry>, now: Long = System.currentTimeMillis()) {
        val used = games.flatMapTo(HashSet()) { listOfNotNull(it.coverImagePath, it.fanartImagePath, it.logoImagePath) }
        artDir?.listFiles()?.forEach { if (it.absolutePath !in used && now - it.lastModified() > DAY) it.delete() }
    }

    private fun embeddedArt(pack: File, blob: JSONObject, slot: String): String? {
        val dir = artDir ?: return null
        val offset = blob.optLong("offset", -1)
        val len = blob.optLong("len", 0)
        val ext = when (blob.optString("mime")) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            "video/mp4" -> "mp4"
            else -> "jpg"
        }
        // Keyed by the pack's identity, so an edited pack (paradox art set) gets fresh files.
        val key = Integer.toHexString("${pack.absolutePath}|${pack.length()}|${pack.lastModified()}|$offset".hashCode())
        val out = File(dir, "${pack.nameWithoutExtension.take(40)}_${slot}_$key.$ext")
        if (out.isFile && out.length() == len) return out.absolutePath
        return runCatching {
            val bytes = bytesOf(pack, blob) ?: return null
            dir.mkdirs()
            val tmp = File(dir, out.name + ".tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(out)) {
                tmp.delete()
                return null
            }
            out.absolutePath
        }.getOrNull()
    }

    /** True for both pack extensions (`.paradox`, legacy `.gpack`). */
    fun isPackName(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext == "paradox" || ext == "gpack"
    }

    /** True when [header] starts with either accepted magic. */
    fun hasPackMagic(header: ByteArray): Boolean {
        fun starts(m: ByteArray) = header.size >= m.size && m.indices.all { header[it] == m[it] }
        return starts(MAGIC_PARADOX) || starts(MAGIC_GPACK)
    }

    /**
     * A file kept beside a pack: `<game id><suffix>` (what the launcher writes, so a pack renamed or
     * re-downloaded under another name still finds it), else `<pack name><suffix>`.
     */
    fun sideCar(dir: File?, id: String, pack: File, suffix: String): String? = dir?.let { d ->
        listOf(dataName(id) + suffix, pack.nameWithoutExtension + suffix).distinct().map { File(d, it) }.firstOrNull { it.isFile }?.absolutePath
    }

    /** 2 for a pack that stores repeated content once (disc data since launcher 0.2), 1 for the others. */
    fun packVersion(file: File): Int = runCatching {
        RandomAccessFile(file, "r").use { it.seek(8); it.read() or (it.read() shl 8) }
    }.getOrDefault(0)

    /** A game id as a file name. */
    fun dataName(id: String): String = id.map { if (it.isLetterOrDigit() || it == '_' || it == '-') it else '_' }.joinToString("")

    /** Validates magic, CRC and version; returns (profileId, QuickMeta JSON) or null. */
    fun readQuickMeta(file: File): Pair<Int, JSONObject>? {
        if (!file.isFile || file.length() < HEADER_SIZE) return null
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val headerBytes = ByteArray(HEADER_SIZE)
                raf.readFully(headerBytes)
                if (!hasPackMagic(headerBytes)) return null

                // Verify IEEE CRC-32 over bytes 0..76.
                val bb = ByteBuffer.wrap(headerBytes).order(ByteOrder.LITTLE_ENDIAN)
                val storedCrc = bb.getInt(76)
                val crc = CRC32().apply { update(headerBytes, 0, 76) }.value.toInt()
                if (storedCrc != crc) return null

                val version = bb.getShort(8).toInt() and 0xFFFF
                if (version !in 1..2) return null

                val profileId = bb.get(10).toInt() and 0xFF
                val metaOffset = bb.getLong(56)
                val metaLen = bb.getInt(64)
                if (metaOffset <= 0 || metaLen <= 0 || metaOffset + metaLen > file.length()) return null

                val metaBuf = ByteArray(metaLen)
                raf.seek(metaOffset)
                raf.readFully(metaBuf)
                profileId to JSONObject(String(metaBuf, Charsets.UTF_8))
            }
        }.getOrNull()
    }

    /** A `kind: "mod"` / `"glyphs"` pack as a mod entry (disabled until the user turns it on). */
    fun inspectMod(file: File): ModEntry? {
        val (_, json) = readQuickMeta(file) ?: return null
        val kind = json.optString("kind", "game")
        if (kind != "mod" && kind != "glyphs") return null
        val files = json.optJSONArray("files")?.let { a -> List(a.length()) { a.optString(it) } } ?: emptyList()
        return ModEntry(
            id = json.optString("id", file.nameWithoutExtension),
            name = json.optString("name", json.optString("title", file.nameWithoutExtension)),
            version = json.optString("version", "1.0"),
            author = json.optString("author", "Unknown"),
            path = file.absolutePath,
            enabled = false,
            fileCount = json.optInt("file_count", files.size),
            sizeBytes = file.length(),
            files = files,
            isGlyphPack = kind == "glyphs",
            glyphLayout = json.optString("glyph_layout").takeIf { it.isNotBlank() }?.lowercase(),
            target = json.optString("target_game")
        )
    }

    /** A look file (`kind: "look"`): the id of its game, and where the look lies. */
    fun inspectLook(file: File): Pair<String, LookSource>? {
        val json = readQuickMeta(file)?.second?.takeIf { it.optString("kind") == "look" } ?: return null
        val game = json.optString("target_game").ifBlank { return null }
        return game to LookSource(file.absolutePath, json.optString("content_hash"))
    }

    /** Where the look of a game can come from, the best first: look files, the newest before the older ones, and last what the [game]'s own pack brings. */
    private fun inOrder(files: List<Pair<String, LookSource>>, id: String, game: String, own: List<LookSource>): List<LookSource> =
        (files.filter { it.first == id }.map { it.second } + own).distinct().sortedWith(compareBy<LookSource> { it.pack == game }.thenByDescending { File(it.pack).lastModified() })

    fun inspectArchive(file: File): GameEntry? {
        val (profileId, json) = readQuickMeta(file) ?: return null
        if (json.optString("kind", "game") != "game") return null
        return runCatching {
            val id = json.optString("id", file.nameWithoutExtension)
            val title = json.optString("title", file.nameWithoutExtension)
            val parentDir = file.parentFile
            val coverFile = listOf("${file.nameWithoutExtension}.jpg", "${file.nameWithoutExtension}.png", "cover.jpg", "cover.png")
                .mapNotNull { name -> parentDir?.let { File(it, name) } }
                .firstOrNull { it.isFile }
            val fanartFile = listOf("${file.nameWithoutExtension}_fanart.jpg", "${file.nameWithoutExtension}_hero.jpg", "fanart.jpg", "fanart.png")
                .mapNotNull { name -> parentDir?.let { File(it, name) } }
                .firstOrNull { it.isFile }

            val palette = derivePalette(id)
            val art = json.optJSONObject("art")
            // A tool on the PC may push `<pack name>.progress.json` so progress updates without a repack.
            val decomp = readProgressSidecar(file) ?: json.optJSONObject("decomp")
            val modsDir = parentDir?.let { File(it, "mods") }
            val beside = modsDir?.listFiles()?.filter { isPackName(it.name) && it.isFile }.orEmpty()
            val sideloaded = beside.mapNotNull { inspectMod(it) }.filter { ModHome.found(it, id) }
            val touchSkin = json.optJSONObject("touch_skin")?.takeIf { art?.has("touch") == true }
            val dataPack = sideCar(parentDir, id, file, ".data.paradox")
            GameEntry(
                id = id,
                title = title,
                subtitle = "",
                engine = json.optString("engine", "C++ Native Port"),
                graphicsApi = json.optString("graphics_api", "Vulkan"),
                entryLib = json.optString("entry_lib", "lib/arm64-v8a/libgame.so"),
                entrySymbol = json.optString("entry_symbol", "SDL_main"),
                recommendedDriver = json.optString("recommended_driver", "turnip"),
                archivePath = file.absolutePath,
                archiveProfile = GpackProfileKind.fromId(profileId),
                originalRawBytes = json.optLong("original_raw_bytes", file.length()),
                packedBytes = json.optLong("archive_file_bytes", file.length()),
                dedupSavedBytes = json.optLong("dedup_saved_bytes", 0L),
                transcodeSavedBytes = json.optLong("transcode_saved_bytes", 0L),
                fileCount = json.optInt("file_count", 0),
                uniqueChunks = json.optInt("unique_chunks", 0),
                synopsis = json.optString("synopsis", ""),
                developer = json.optString("developer", "").ifBlank { "Native Port" },
                releaseYear = json.optInt("release_year", 0).takeIf { it > 0 } ?: 2026,
                playtimeMinutes = 0,
                lastPlayedEpochMs = 0L,
                isFavorite = false,
                isDemoEntry = false,
                coverPrimaryColor = palette.first,
                coverSecondaryColor = palette.second,
                // Side-car images override art embedded in the pack.
                coverImagePath = coverFile?.absolutePath ?: artPath(file, art, "cover"),
                fanartImagePath = fanartFile?.absolutePath ?: artPath(file, art, "fanart"),
                achievements = readAchievements(json),
                profile = GameProfile(),
                mods = sideloaded,
                decompPercent = decomp?.optDouble("percent", Double.NaN)?.takeIf { !it.isNaN() }?.toFloat(),
                nativeWidth = json.optInt("native_width", 0).coerceAtLeast(0),   // 0: the port draws at the screen's own shape (fills it)
                nativeHeight = json.optInt("native_height", 0).coerceAtLeast(0),
                multiplayer = readMultiplayer(json),
                portSettings = readPortSettings(json),
                tuningPresets = readTuning(json),
                hasBenchmark = json.optJSONObject("tuning")?.optBoolean("benchmark", false) == true,
                // Both or neither: a sheet without its map (or the reverse) draws nothing.
                touchSkin = touchSkin?.toString().orEmpty(),
                version = json.optString("version", ""),
                build = json.optString("content_hash", ""),
                looks = inOrder(beside.mapNotNull(::inspectLook), id, file.absolutePath,
                    if (json.optString("skin").isBlank()) emptyList() else listOf(LookSource(file.absolutePath, json.optString("content_hash")))),
                makesSkin = json.optBoolean("makes_skin", false),
                group = json.optString("group", ""),
                variant = json.optString("variant", ""),
                requiresDisc = json.optJSONObject("requires_disc")?.toString() ?: "",
                requiresCopy = json.optJSONObject("requires_copy")?.toString() ?: "",
                cloud = json.optJSONObject("cloud")?.toString() ?: json.optString("cloud"),
                needsMemoryGb = json.optJSONObject("needs")?.optInt("memory_gb", 0)?.coerceAtLeast(0) ?: 0,
                startSeconds = json.optInt("start_seconds", 0).coerceIn(0, 1200),
                colour = colour(json.optString("touch_accent")),
                lessMemory = json.optJSONObject("needs")?.optBoolean("less_memory") == true,
                needsRoomMb = json.optJSONObject("needs")?.optInt("room_mb", 0)?.coerceAtLeast(0) ?: 0,
                dataPackPath = dataPack,
                dataPackOld = dataPack != null && packVersion(File(dataPack)) == 1,
                logoImagePath = sideCar(parentDir, id, file, "_logo.png") ?: artPath(file, art, "logo"),
                credits = readCredits(file, json, dataPack?.let(::File))
            )
        }.getOrNull()
    }

    /** port.json `credits`: who made what the game is made of. The pack made from the player's own copy has the pictures, so it comes first. */
    private fun readCredits(file: File, json: JSONObject, data: File?): CreditsSource? {
        fun of(o: JSONObject?) = o?.optJSONObject("credits")?.takeIf { it.optString("folder").isNotBlank() }
        val own = of(json)
        val theirs = data?.let { readQuickMeta(it)?.second }
        val from = if (of(theirs) != null) theirs else if (own != null) json else return null
        fun word(name: String, else_: String) = own?.optString(name).orEmpty().ifBlank { of(theirs)?.optString(name).orEmpty() }.trim().take(200).ifEmpty { else_ }
        val inData = from !== json
        return CreditsSource((if (inData) data!! else file).absolutePath, from!!.optString("content_hash"), inData, word("one", "mod"), word("many", "mods"), word("why", ""))
    }

    /**
     * port.json `settings`: `[{key, label, group, desc?, default, options: [{value, label, impact?}]}]`.
     * Values are strings (numbers are kept as written); entries without a key or options are skipped.
     */
    fun readTuning(json: JSONObject): List<TuningPreset> {
        val list = json.optJSONObject("tuning")?.optJSONArray("presets") ?: return emptyList()
        return (0 until list.length()).mapNotNull { i ->
            val p = list.optJSONObject(i) ?: return@mapNotNull null
            val id = p.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val m = p.optJSONObject("settings") ?: JSONObject()
            TuningPreset(
                id = id, label = p.optString("label", id),
                minGpu = p.optInt("min_gpu", 0), minCpu = p.optInt("min_cpu", 0),
                settings = m.keys().asSequence().associateWith { m.optString(it) }
            )
        }
    }

    /** port.json `number`: `{"unit": "px", "step": 128, "usual": [256, 8192], "per": 1}`; unusable ones are ignored. */
    private fun readNumber(o: JSONObject): PortNumber? {
        val usual = o.optJSONArray("usual") ?: return null
        val lo = usual.optInt(0, 0)
        val hi = usual.optInt(1, 0)
        val per = o.optDouble("per", 1.0)
        if (lo < 0 || hi <= lo || !per.isFinite() || per <= 0.0) return null
        return PortNumber(o.optString("unit", ""), o.optInt("step", 1).coerceAtLeast(1), lo, hi, per)
    }

    fun readPortSettings(json: JSONObject): List<PortSetting> {
        val arr = json.optJSONArray("settings") ?: return emptyList()
        fun level(o: JSONObject?, name: String): Int = when (o?.optString(name, "")?.lowercase()) {
            "low", "1" -> 1
            "med", "medium", "2" -> 2
            "high", "3" -> 3
            else -> 0
        }
        return (0 until arr.length()).mapNotNull { i ->
            val s = arr.optJSONObject(i) ?: return@mapNotNull null
            val key = s.optString("key", "").trim()
            val opts = s.optJSONArray("options") ?: return@mapNotNull null
            if (key.isEmpty() || !key.matches(Regex("[A-Za-z0-9_.-]+"))) return@mapNotNull null
            val options = (0 until opts.length()).mapNotNull { j ->
                val o = opts.optJSONObject(j) ?: return@mapNotNull null
                val value = o.opt("value")?.toString() ?: return@mapNotNull null
                val impact = o.optJSONObject("impact")
                PortSettingOption(
                    value = value, label = o.optString("label", value),
                    gpu = level(impact, "gpu"), cpu = level(impact, "cpu"),
                    battery = level(impact, "battery"), ram = level(impact, "ram"),
                    text = o.optString("text", "").trim()
                )
            }
            if (options.isEmpty()) return@mapNotNull null
            PortSetting(
                key = key,
                label = s.optString("label", key),
                group = s.optString("group", ""),
                desc = s.optString("desc", ""),
                default = s.opt("default")?.toString() ?: options.first().value,
                options = options,
                section = s.optString("section", "").trim(),
                note = s.optString("note", "").trim(),
                number = s.optJSONObject("number")?.let(::readNumber),
                live = s.optBoolean("live", false)
            )
        }
    }

    /** port.json `achievements`: `[{id, title, text, points, hidden?, icon?}]`. Without an id or a title it is skipped. */
    fun readAchievements(json: JSONObject): List<AchievementItem> {
        val arr = json.optJSONArray("achievements") ?: return emptyList()
        return (0 until arr.length().coerceAtMost(500)).mapNotNull { i ->
            val a = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = a.optString("id").trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val title = a.optString("title").trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            AchievementItem(id, title, a.optString("text", a.optString("description")).trim(), a.optInt("points", 0).coerceIn(0, 1000),
                hidden = a.optBoolean("hidden", false), icon = a.optString("icon").trim().lowercase())
        }.distinctBy { it.id }
    }

    /** port.json `multiplayer: {max_players, modes: ["local", "lan", "online"], live}`; absent or < 2 players = single-player. */
    fun readMultiplayer(json: JSONObject): MultiplayerInfo? {
        val mp = json.optJSONObject("multiplayer") ?: return null
        val max = mp.optInt("max_players", 0)
        if (max < 2) return null
        val modes = mp.optJSONArray("modes")?.let { a -> List(a.length()) { a.optString(it).lowercase() } }?.filter { it.isNotBlank() }
        return MultiplayerInfo(max, modes ?: emptyList(), mp.optBoolean("live"))
    }

    /** `<pack name>.progress.json` next to the pack: `{"percent": 62.5, "matched": .., "total": ..}`. */
    fun readProgressSidecar(pack: File): JSONObject? {
        val parent = pack.parentFile ?: return null
        val side = File(parent, pack.nameWithoutExtension + ".progress.json")
        if (!side.isFile || side.length() > 64 * 1024) return null
        return runCatching { JSONObject(side.readText()) }.getOrNull()?.takeIf { it.has("percent") }
    }

    /** Every pack in [paths] and in the folders there, two levels deep. [quiet]: big folders without any. */
    fun filesIn(paths: List<String>, quiet: QuietFolders? = null): List<File> =
        paths.flatMap { FileSearch.files(File(it), 3, { name -> name != "mods" }, quiet, ::isPackName) }

    fun scanDirectories(paths: List<String>, quiet: QuietFolders? = null): List<GameEntry> = read(filesIn(paths, quiet))

    /**
     * The games in these files. When several files hold the same game, the one counts that can be played: nobody refuses it ([refused], only asked
     * then), and nothing is missing for it. Of those the newest, and of the same version the first.
     */
    fun read(files: List<File>, refused: (File) -> Boolean = { false }): List<GameEntry> {
        val all = LinkedHashMap<String, MutableList<GameEntry>>()
        val looks = mutableListOf<Pair<String, LookSource>>()
        files.forEach { file ->
            val game = inspectArchive(file)
            if (game == null) inspectLook(file)?.let { looks += it } else all.getOrPut(game.id) { mutableListOf() } += game
        }
        val found = all.values.map { same -> if (same.size == 1) same[0] else same.sortedWith(compareBy<GameEntry>({ it.archiveOnly || refused(File(it.archivePath!!)) }, { !it.whole && it.dataPackPath == null })
            .then { a, b -> Arrivals.compareNumbers(b.version, a.version) })[0] }
        return if (looks.isEmpty()) found else found.map { it.copy(looks = inOrder(looks, it.id, it.archivePath.orEmpty(), it.looks)) }
    }

    /** `#RRGGBB` as a number, and 0 for anything else. */
    fun colour(text: String?): Int = if (text != null && COLOUR.matches(text)) (0xFF000000L or text.substring(1).toLong(16)).toInt() else 0
    private val COLOUR = Regex("#[0-9a-fA-F]{6}")

    fun derivePalette(seed: String): Pair<Long, Long> {
        val palettes = listOf(
            0xFF00E676L to 0xFF004D40L,
            0xFF00B0FFL to 0xFF0D47A1L,
            0xFFFF6D00L to 0xFF4E342EL,
            0xFFD500F9L to 0xFF311B92L,
            0xFFFF1744L to 0xFF4A0E1EL,
            0xFF1DE9B6L to 0xFF00363AL
        )
        val idx = (seed.hashCode() and 0x7FFFFFFF) % palettes.size
        return palettes[idx]
    }
}
