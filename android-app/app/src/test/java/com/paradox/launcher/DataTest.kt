// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.data.ProfileStore
import com.paradox.launcher.data.StoredGame
import com.paradox.launcher.credits.Credit
import com.paradox.launcher.credits.CreditStore
import com.paradox.launcher.places.CreditWall
import com.paradox.launcher.gpack.GpackReader
import com.paradox.launcher.gpack.ModHome
import com.paradox.launcher.model.ButtonGlyphStyle
import com.paradox.launcher.model.DisplayFit
import com.paradox.launcher.model.GameProfile
import com.paradox.launcher.model.LookSource
import com.paradox.launcher.model.ModEntry
import com.paradox.launcher.model.ProfileKeys
import com.paradox.launcher.runner.LaunchConfig
import com.paradox.launcher.runner.SurfaceFit
import com.paradox.launcher.settings.conflictFor
import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DataTest {

    // ---- Profiles: inheritance + persistence ---------------------------------------------------

    @Test fun overridesSurviveAGlobalChange() {
        val global = GameProfile(fpsCap = 60, stickDeadzone = 0.15f)
        val game = ProfileStore.effective(global, mapOf(ProfileKeys.FPS to 30))
        assertEquals(30, game.fpsCap)
        assertEquals(setOf(ProfileKeys.FPS), game.overrides)

        // New global default: the overridden key stays, inherited keys follow.
        val stored = game.overrides.associateWith { ProfileStore.value(game, it) }
        val again = ProfileStore.effective(global.copy(fpsCap = 45, stickDeadzone = 0.25f), stored)
        assertEquals(30, again.fpsCap)
        assertEquals(0.25f, again.stickDeadzone, 0f)
    }

    @Test fun globalProfileKeepsNestedValuesThroughPrefs() {
        val global = GameProfile(
            customEnvVars = mapOf("MESA_DEBUG" to "1"), portTweaks = mapOf("r_fov" to "95"),
            confirmButton = com.paradox.launcher.model.ConfirmButton.RIGHT, fpsCap = 40
        )
        // Stored as a string in prefs, read back on the next start.
        val back = ProfileStore.decodeProfile(JSONObject(ProfileStore.encodeProfile(global).toString()))
        assertEquals(mapOf("MESA_DEBUG" to "1"), back.customEnvVars)
        assertEquals(mapOf("r_fov" to "95"), back.portTweaks)
        assertEquals(com.paradox.launcher.model.ConfirmButton.RIGHT, back.confirmButton)
        assertEquals(40, back.fpsCap)
        assertTrue(back.overrides.isEmpty())
    }

    @Test fun halfWrittenProfilesAreTidiedUp() {
        val dir = Files.createTempDirectory("profiles").toFile()
        val store = ProfileStore(dir)
        store.save("game", StoredGame(playtimeMinutes = 7))
        val now = System.currentTimeMillis()
        val old = java.io.File(dir, "game.json.1.tmp").apply { writeText(""); setLastModified(now - 2 * 60 * 60 * 1000L) }
        val fresh = java.io.File(dir, "game.json.2.tmp").apply { writeText("{") }
        store.tidy(now)
        assertFalse(old.exists())
        assertTrue(fresh.exists())   // another save may still be writing it
        assertEquals(7, store.load("game").playtimeMinutes)
    }

    @Test fun profileRoundTripsThroughDisk() {
        val dir = Files.createTempDirectory("profiles").toFile()
        val store = ProfileStore(dir)
        val mods = listOf(ModEntry("hd", "HD Pack", "1.2", "me", "/x/hd.paradox", true, 3, 99, listOf("a", "b"), isGlyphPack = false),
            ModEntry("gl", "Glyphs", "1", "me", "/x/gl.paradox", false, isGlyphPack = true))
        val saved = StoredGame(
            overrides = mapOf(ProfileKeys.SCALE to 0.75f, ProfileKeys.LAYOUT to ButtonGlyphStyle.NINTENDO.name, ProfileKeys.ENV to mapOf("A" to "1")),
            favorite = true, playtimeMinutes = 42, lastPlayedEpochMs = 123L, mods = mods
        )
        store.save("green/lantern", saved)
        val back = store.load("green/lantern")
        assertEquals(42, back.playtimeMinutes)
        assertTrue(back.favorite)
        assertEquals(mods, back.mods)
        val p = ProfileStore.effective(GameProfile(), back.overrides)
        assertEquals(0.75f, p.resolutionScale, 1e-6f)
        assertEquals(ButtonGlyphStyle.NINTENDO, p.buttonLayout)
        assertEquals(mapOf("A" to "1"), p.customEnvVars)
        dir.deleteRecursively()
    }

    // ---- .paradox / .gpack reader -----------------------------------------------------------

    private fun pack(magic: ByteArray, meta: JSONObject, name: String, dir: File) = TestPacks.write(File(dir, name), meta, magic)

    @Test fun readerAcceptsBothMagicsAndRejectsGarbage() {
        val dir = Files.createTempDirectory("packs").toFile()
        val meta = JSONObject().put("id", "gl").put("title", "Green Lantern").put("synopsis", "Ring.").put("release_year", 2011)
        val newPack = GpackReader.inspectArchive(pack(GpackReader.MAGIC_PARADOX, meta, "gl.paradox", dir))
        assertNotNull(newPack)
        assertEquals("Green Lantern", newPack!!.title)
        assertEquals("Ring.", newPack.synopsis)
        assertEquals(2011, newPack.releaseYear)
        assertNotNull(GpackReader.inspectArchive(pack(GpackReader.MAGIC_GPACK, meta, "old.gpack", dir)))

        val garbage = File(dir, "bad.paradox").apply { writeBytes(ByteArray(200) { 7 }) }
        assertNull(GpackReader.inspectArchive(garbage))
        // A corrupted CRC is rejected too.
        val broken = pack(GpackReader.MAGIC_PARADOX, meta, "broken.paradox", dir).apply {
            val b = readBytes(); b[20] = 1; writeBytes(b)
        }
        assertNull(GpackReader.inspectArchive(broken))

        assertTrue(GpackReader.isPackName("A.PARADOX") && GpackReader.isPackName("b.gpack"))
        assertTrue(!GpackReader.isPackName("c.zip"))
        dir.deleteRecursively()
    }

    @Test fun dataOnlyGameIsListedWithoutNativeLaunch() {
        val dir = Files.createTempDirectory("archiveOnly").toFile()
        try {
            val meta = JSONObject().put("id", "sample").put("title", "Sample")
                .put("entry_lib", "").put("entry_symbol", "")
            val game = GpackReader.inspectArchive(pack(GpackReader.MAGIC_PARADOX, meta, "sample.paradox", dir))!!
            assertTrue(game.archiveOnly)
            assertTrue(!game.copy(remote = true).archiveOnly)
            assertTrue(!game.copy(entryLib = "lib/arm64-v8a/libgame.so").archiveOnly)
        } finally { dir.deleteRecursively() }
    }

    @Test fun embeddedArtIsUnpackedOnce() {
        val dir = Files.createTempDirectory("art").toFile()
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 1, 2, 3, 4)
        // The blob sits after the QuickMeta JSON; its offset is only known once the JSON size is.
        fun build(): File {
            var offset = 100L
            while (true) {
                val meta = JSONObject().put("id", "gl").put("title", "GL")
                    .put("art", JSONObject().put("cover", JSONObject().put("offset", offset).put("len", png.size).put("mime", "image/png")))
                val f = pack(GpackReader.MAGIC_PARADOX, meta, "gl.paradox", dir)
                if (f.length() == offset) return f.apply { appendBytes(png) }
                offset = f.length()
            }
        }
        val f = build()
        GpackReader.artDir = File(dir, "cache")
        val entry = GpackReader.inspectArchive(f)!!
        val cover = File(entry.coverImagePath!!)
        assertTrue(cover.name.endsWith(".png"))
        assertTrue(cover.readBytes().contentEquals(png))
        // Without a cache folder (or with a bad blob) the reader still lists the game.
        GpackReader.artDir = null
        assertNull(GpackReader.inspectArchive(f)!!.coverImagePath)
        dir.deleteRecursively()
    }

    /** A pack with [blobs] behind what `port.json` says, each in its art slot. */
    private fun packWith(dir: File, name: String, meta: JSONObject, vararg blobs: Pair<String, ByteArray>): File {
        var offsets = List(blobs.size) { 100L }
        while (true) {
            val art = JSONObject()
            blobs.forEachIndexed { i, (slot, bytes) -> art.put(slot, JSONObject().put("offset", offsets[i]).put("len", bytes.size).put("mime", "image/png")) }
            val f = pack(GpackReader.MAGIC_PARADOX, meta.put("art", art), name, dir)
            val right = blobs.runningFold(f.length()) { at, (_, bytes) -> at + bytes.size }.dropLast(1)
            if (right == offsets) return f.apply { blobs.forEach { appendBytes(it.second) } }
            offsets = right
        }
    }

    /**
     * On 2026-12-31 Android emptied the launcher's cache while it was open, because the storage was nearly full. The copy of the button pictures
     * lay there, and the next game had bare buttons. So there is no copy any more.
     */
    @Test fun thePicturesOfTheTouchButtonsComeStraightOutOfThePack() {
        val dir = Files.createTempDirectory("touch").toFile()
        val sheet = ByteArray(5000) { (it * 7).toByte() }
        val cover = ByteArray(300) { it.toByte() }
        val skin = JSONObject().put("scale", 3).put("pictures", JSONObject().put("disc", org.json.JSONArray(listOf(0, 0, 10, 10))))
        try {
            GpackReader.artDir = File(dir, "art")
            val f = packWith(dir, "game.paradox", JSONObject().put("id", "game").put("title", "Game").put("touch_skin", skin), "cover" to cover, "touch" to sheet)
            val game = GpackReader.inspectArchive(f)!!
            assertEquals(3, JSONObject(game.touchSkin).getInt("scale"))
            assertEquals("no copy of the sheet", listOf(File(game.coverImagePath!!).name), File(dir, "art").list()!!.toList())
            // Everything that was unpacked is gone, and nobody has looked at the pack again.
            assertTrue(File(dir, "art").deleteRecursively())
            assertTrue(GpackReader.art(f, "touch")!!.contentEquals(sheet))
            assertTrue(GpackReader.art(f, "cover")!!.contentEquals(cover))
            assertNull(GpackReader.art(f, "logo"))
            // The next look at the pack brings the others back.
            assertTrue(File(GpackReader.inspectArchive(f)!!.coverImagePath!!).readBytes().contentEquals(cover))
            // Older tools put the sheet beside the pack.
            val beside = pack(GpackReader.MAGIC_PARADOX, JSONObject().put("id", "old").put("title", "Old").put("touch_skin", skin).put("art", JSONObject().put("touch", "old_touch.png")), "old.paradox", dir)
            assertNull(GpackReader.art(beside, "touch"))
            File(dir, "old_touch.png").writeBytes(sheet)
            assertTrue(GpackReader.art(beside, "touch")!!.contentEquals(sheet))
            // A game without a sheet, one that promises a sheet it doesn't have, and no pack at all.
            assertEquals("", GpackReader.inspectArchive(pack(GpackReader.MAGIC_PARADOX, JSONObject().put("id", "x").put("title", "X").put("touch_skin", skin), "x.paradox", dir))!!.touchSkin)
            f.writeBytes(f.readBytes().dropLast(10).toByteArray())
            assertNull(GpackReader.art(f, "touch"))
            assertNull(GpackReader.art(File(dir, "none.paradox"), "touch"))
        } finally { GpackReader.artDir = null; dir.deleteRecursively() }
    }

    @Test fun picturesNoGameHasAnyMoreAreThrownAway() {
        val dir = Files.createTempDirectory("tidy").toFile()
        val art = File(dir, "art")
        try {
            GpackReader.artDir = art
            val f = packWith(dir, "game.paradox", JSONObject().put("id", "game").put("title", "Game"), "cover" to ByteArray(30), "logo" to ByteArray(40))
            val game = GpackReader.inspectArchive(f)!!
            val before = File(art, "game_cover_0.png").apply { writeBytes(ByteArray(9)) }
            val now = System.currentTimeMillis()
            GpackReader.tidyArt(listOf(game), now)
            assertTrue("somebody may just be looking at it", before.isFile)
            GpackReader.tidyArt(listOf(game), now + 25 * 60 * 60 * 1000L)
            assertFalse(before.exists())
            assertEquals(2, art.list()!!.size)
            assertTrue(File(game.coverImagePath!!).isFile && File(game.logoImagePath!!).isFile)
            GpackReader.artDir = null
            GpackReader.tidyArt(emptyList(), now)
        } finally { GpackReader.artDir = null; dir.deleteRecursively() }
    }

    @Test fun launchConfigCarriesLayoutPolicy() {
        val c = com.paradox.launcher.runner.LaunchConfig(
            layoutAuto = true,
            confirmRight = true,
            resolutionScale = 0.75f,
            portHandlesSelectStart = true
        )
        val back = com.paradox.launcher.runner.LaunchConfig.fromJson(c.toJson())
        assertTrue(back.layoutAuto && back.confirmRight && back.portHandlesSelectStart)
        assertEquals(0.75f, back.resolutionScale, 1e-4f)
        assertEquals("0.75", c.environment()["PARADOX_RES_SCALE"])
        assertEquals(2, com.paradox.launcher.runner.LaunchConfig.layoutId(com.paradox.launcher.model.ButtonGlyphStyle.NINTENDO))
        assertTrue(GameProfile().portTweaks.isEmpty())
        val old = com.paradox.launcher.runner.LaunchConfig.fromJson("{}")
        assertTrue(!old.layoutAuto && !old.confirmRight && !old.portHandlesSelectStart)
        assertEquals(1.0f, old.resolutionScale, 1e-4f)
    }

    @Test fun glyphPackForTheLayoutGoesOnTop() {
        val glyphNin = ModEntry("g-nin", "Glyphs", "1", "me", "/m/gn.paradox", enabled = false, isGlyphPack = true, glyphLayout = "nintendo")
        val glyphPs = ModEntry("g-ps", "Glyphs", "1", "me", "/m/gp.paradox", enabled = false, isGlyphPack = true, glyphLayout = "playstation")
        val hd = ModEntry("hd", "HD", "1", "me", "/m/hd.paradox", enabled = true)
        val off = ModEntry("off", "Off", "1", "me", "/m/off.paradox", enabled = false)
        val mods = listOf(hd, glyphPs, off, glyphNin)
        assertEquals(listOf("/m/gn.paradox", "/m/hd.paradox"),
            com.paradox.launcher.runner.LaunchConfig.modLayers(mods, com.paradox.launcher.model.ButtonGlyphStyle.NINTENDO))
        assertEquals(listOf("/m/hd.paradox"),
            com.paradox.launcher.runner.LaunchConfig.modLayers(mods, com.paradox.launcher.model.ButtonGlyphStyle.XBOX))
        // Switch-style Confirm prefers the swapped pack, else falls back to the plain Nintendo one.
        val right = ModEntry("g-nr", "Glyphs", "1", "me", "/m/gnr.paradox", enabled = false, isGlyphPack = true, glyphLayout = "nintendo_right")
        assertEquals("/m/gnr.paradox",
            com.paradox.launcher.runner.LaunchConfig.modLayers(mods + right, com.paradox.launcher.model.ButtonGlyphStyle.NINTENDO, true).first())
        assertEquals("/m/gn.paradox",
            com.paradox.launcher.runner.LaunchConfig.modLayers(mods, com.paradox.launcher.model.ButtonGlyphStyle.NINTENDO, true).first())
    }

    @Test fun glyphLayoutAndProgressSidecarAreRead() {
        val dir = Files.createTempDirectory("glyphs").toFile()
        val g = pack(GpackReader.MAGIC_PARADOX,
            JSONObject().put("kind", "glyphs").put("id", "gl-nin").put("glyph_layout", "Nintendo"), "gn.paradox", dir)
        val m = GpackReader.inspectMod(g)!!
        assertTrue(m.isGlyphPack)
        assertEquals("nintendo", m.glyphLayout)

        val game = pack(GpackReader.MAGIC_PARADOX,
            JSONObject().put("id", "gl").put("decomp", JSONObject().put("percent", 10.0)), "gl.paradox", dir)
        assertEquals(10f, GpackReader.inspectArchive(game)!!.decompPercent!!, 0.001f)
        File(dir, "gl.progress.json").writeText(JSONObject().put("percent", 62.5).put("matched", 5).put("total", 8).toString())
        assertEquals(62.5f, GpackReader.inspectArchive(game)!!.decompPercent!!, 0.001f)
        dir.deleteRecursively()
    }

    @Test fun portSettingsAreReadAndSavedAsTweaks() {
        val dir = Files.createTempDirectory("portsettings").toFile()
        val settings = org.json.JSONArray()
            .put(JSONObject().put("key", "msaa").put("label", "Anti-aliasing").put("group", "Quality").put("default", "1")
                .put("desc", "Smooths edges.")
                .put("options", org.json.JSONArray()
                    .put(JSONObject().put("value", "1").put("label", "Off"))
                    .put(JSONObject().put("value", "4").put("label", "4x").put("impact", JSONObject().put("gpu", "high").put("battery", "med")))))
            .put(JSONObject().put("key", "bad key").put("options", org.json.JSONArray().put(JSONObject().put("value", "x"))))
            .put(JSONObject().put("key", "noopts"))
        val game = pack(GpackReader.MAGIC_PARADOX, JSONObject().put("id", "b10").put("settings", settings), "b10.paradox", dir)
        val list = GpackReader.inspectArchive(game)!!.portSettings
        assertEquals(1, list.size)
        val msaa = list.single()
        assertEquals("msaa", msaa.key)
        assertEquals("1", msaa.default)
        assertEquals("Smooths edges.", msaa.desc)
        assertEquals(3, msaa.options[1].gpu)
        assertEquals(2, msaa.options[1].battery)
        assertEquals(0, msaa.options[0].gpu)
        val impact = com.paradox.launcher.settings.SettingsCatalog.portImpact(msaa.options[1])
        assertEquals(com.paradox.launcher.settings.Level.HIGH, impact.gpu)

        // The chosen value is a port tweak: it survives the disk and reaches the launch config.
        val store = ProfileStore(dir)
        store.save("b10", StoredGame(overrides = mapOf(ProfileKeys.TWEAKS to mapOf("msaa" to "4"))))
        val p = ProfileStore.effective(GameProfile(), store.load("b10").overrides)
        assertEquals("4", p.portTweaks["msaa"])
        val json = LaunchConfig(tweaks = p.portTweaks).toJson()
        assertEquals("4", JSONObject(json).getJSONObject("tweaks").getString("msaa"))
        dir.deleteRecursively()
    }

    @Test fun modPacksAreModsNotGames() {
        val dir = Files.createTempDirectory("mods").toFile()
        val mod = pack(GpackReader.MAGIC_PARADOX,
            JSONObject().put("kind", "mod").put("id", "hd").put("name", "HD Textures").put("files", org.json.JSONArray(listOf("t/a.dds"))),
            "hd.paradox", dir)
        assertNull(GpackReader.inspectArchive(mod))
        val entry = GpackReader.inspectMod(mod)!!
        assertEquals("HD Textures", entry.name)
        assertEquals(listOf("t/a.dds"), entry.files)
        dir.deleteRecursively()
    }

    /** Seen on 2026-12-30: one game's mod stood in another one's list, because both lie in the same folder. */
    @Test fun aModShowsOnlyInItsOwnGame() {
        val dir = Files.createTempDirectory("modhome").toFile()
        val mods = File(dir, "mods").apply { mkdirs() }
        val cj = pack(GpackReader.MAGIC_PARADOX, JSONObject().put("kind", "mod").put("id", "cj").put("target_game", "tower"), "cj.paradox", mods)
        val lost = pack(GpackReader.MAGIC_PARADOX, JSONObject().put("kind", "mod").put("id", "lost"), "lost.paradox", mods)
        pack(GpackReader.MAGIC_PARADOX, JSONObject().put("kind", "glyphs").put("id", "pad"), "pad.paradox", mods)
        fun game(id: String) = GpackReader.inspectArchive(pack(GpackReader.MAGIC_PARADOX, JSONObject().put("id", id), "$id.paradox", dir))!!
        val tower = game("tower"); val craft = game("islands")
        assertEquals(setOf("cj", "pad"), tower.mods.map { it.id }.toSet())
        assertEquals(listOf("pad"), craft.mods.map { it.id })

        // What the old launcher remembered for the wrong game goes, also when the record doesn't say whose mod it is.
        val old = GpackReader.inspectMod(cj)!!.copy(enabled = true, target = "")
        assertEquals(listOf("pad"), ModHome.merge("islands", listOf(old), craft.mods).map { it.id })
        val kept = ModHome.merge("tower", listOf(old), tower.mods)
        assertEquals(listOf("cj", "pad"), kept.map { it.id })
        assertTrue(kept.first().enabled)
        assertEquals("tower", kept.first().target)

        // One that names no game stays where the player put it, and nowhere else.
        val put = GpackReader.inspectMod(lost)!!.copy(enabled = true)
        assertEquals(listOf("lost", "pad"), ModHome.merge("islands", listOf(put), craft.mods).map { it.id })
        assertTrue(ModHome.allowed(put, "islands"))
        assertFalse(ModHome.allowed(kept.first(), "islands"))

        val store = ProfileStore(dir)
        store.save("tower", StoredGame(mods = kept))
        assertEquals("tower", store.load("tower").mods.first().target)
        dir.deleteRecursively()
    }

    /** The pack made from the player's own copy has the pictures. The words are the game's. */
    @Test fun aModpackNamesItsMakers() {
        val dir = Files.createTempDirectory("credits").toFile()
        val says = JSONObject().put("folder", "credits").put("many", "mods").put("why", "They need each other.")
        val game = pack(GpackReader.MAGIC_PARADOX, JSONObject().put("id", "craft").put("content_hash", "g1").put("credits", says), "craft.paradox", dir)
        val own = GpackReader.inspectArchive(game)!!.credits!!
        assertEquals(listOf(game.absolutePath, "g1", false, "mod", "mods", "They need each other."), listOf(own.pack, own.build, own.data, own.one, own.many, own.why))
        val data = pack(GpackReader.MAGIC_PARADOX, JSONObject().put("kind", "data").put("id", "craft.data").put("content_hash", "d7").put("credits", JSONObject().put("folder", "credits")), "craft.data.paradox", dir)
        val both = GpackReader.inspectArchive(game)!!.credits!!
        assertEquals(listOf(data.absolutePath, "d7", true, "mods", "They need each other."), listOf(both.pack, both.build, both.data, both.many, both.why))
        assertNull(GpackReader.inspectArchive(pack(GpackReader.MAGIC_PARADOX, JSONObject().put("id", "plain"), "plain.paradox", dir))!!.credits)

        val read = CreditStore.read("""{"v":1,"things":[{"id":"cogs","name":"Cogs","by":"Ada, Bob","version":"6","link":"https://cogs.dev","license":"MIT","pic":"cogs.webp"},
            {"id":"ale","link":"http://plain.net","pic":"../../secret"},{"name":"no id"},{"id":"cogs","name":"twice"}]}""")
        assertEquals("Benimatic and 4 more", CreditWall.few("Benimatic, AtomicBlom, Drullkus, quadraxis, Tamaized"))
        assertEquals("Sketch Macaw & Peachy Macaw", CreditWall.few("Sketch Macaw & Peachy Macaw"))
        assertEquals("Nobody named", CreditWall.few(""))
        assertEquals(listOf(Credit("cogs", "Cogs", "Ada, Bob", "6", "https://cogs.dev", "MIT", "cogs.webp"), Credit("ale", "ale", "")), read)
        dir.deleteRecursively()
    }

    // ---- Mods pane, launch config -------------------------------------------------------------

    @Test fun conflictBadgeNamesTheModAbove() {
        val a = ModEntry("a", "A", "1", "", "", true, files = listOf("x", "y"))
        val b = ModEntry("b", "B", "1", "", "", true, files = listOf("y", "z"))
        assertNull(conflictFor(listOf(a, b), 0))
        assertTrue(conflictFor(listOf(a, b), 1)!!.contains("A"))
        assertNull(conflictFor(listOf(a.copy(enabled = false), b), 1))
    }

    @Test fun launchConfigRoundTripsAndExportsEnv() {
        val c = LaunchConfig(ButtonGlyphStyle.NINTENDO, confirmSwapped = true, fpsCap = 40,
            env = mapOf("FOO" to "1"), mods = listOf("/m/a.paradox"),
            displayFit = "INTEGER", nativeWidth = 640, nativeHeight = 480, swappedPads = listOf("pad-1"))
        val back = LaunchConfig.fromJson(c.toJson())
        assertEquals(c, back)
        assertEquals(2, back.layoutId)
        val env = back.environment()
        assertEquals("nintendo", env["PARADOX_BUTTON_LAYOUT"])
        assertEquals("1", env["PARADOX_CONFIRM_SWAPPED"])
        assertEquals("1", env["FOO"])
        assertEquals(LaunchConfig(), LaunchConfig.fromJson("not json"))
    }

    @Test fun surfaceFitStretchIntegerAndScale() {
        // 16:9 game on a 16:9 screen: Fit fills it.
        assertEquals(SurfaceFit.Size(1920, 1080), SurfaceFit.view(1920, 1080, 1280, 720, DisplayFit.FIT))
        // 4:3 game: pillarboxed by Fit, filled by Stretch.
        assertEquals(SurfaceFit.Size(1440, 1080), SurfaceFit.view(1920, 1080, 640, 480, DisplayFit.FIT))
        assertEquals(SurfaceFit.Size(1920, 1080), SurfaceFit.view(1920, 1080, 640, 480, DisplayFit.STRETCH))
        // 16:9 game on a 4:3 screen: letterboxed.
        assertEquals(SurfaceFit.Size(1024, 576), SurfaceFit.view(1024, 768, 1280, 720, DisplayFit.FIT))
        // Integer: largest whole multiple; falls back to Fit when even 1x doesn't fit.
        assertEquals(SurfaceFit.Size(1280, 960), SurfaceFit.view(1920, 1080, 640, 480, DisplayFit.INTEGER))
        assertEquals(SurfaceFit.Size(1280, 720), SurfaceFit.view(1920, 1080, 1280, 720, DisplayFit.INTEGER))
        assertEquals(SurfaceFit.Size(1024, 576), SurfaceFit.view(1024, 768, 1280, 720, DisplayFit.INTEGER))
        // Resolution scale shrinks the buffer, not the view.
        assertEquals(SurfaceFit.Size(1440, 810), SurfaceFit.buffer(SurfaceFit.Size(1920, 1080), 0.75f))
        assertEquals(SurfaceFit.Size(1920, 1080), SurfaceFit.buffer(SurfaceFit.Size(1920, 1080), 1f))
    }

    /** Where the look of a game's menu comes from: a look file wins over what the game brings, and the newest file over an older one. */
    @Test fun looksAreFound() {
        val dir = File(System.getProperty("java.io.tmpdir"), "paradox_looks_${System.nanoTime()}").apply { mkdirs() }
        try {
            fun meta(kind: String, build: String, more: Pair<String, String>) = JSONObject().put("kind", kind).put("content_hash", build).put(more.first, more.second)
            pack(GpackReader.MAGIC_PARADOX, meta("game", "g1", "id" to "plain").put("title", "Plain"), "plain.paradox", dir)
            pack(GpackReader.MAGIC_PARADOX, meta("game", "g2", "id" to "own").put("title", "Own").put("skin", "look"), "own.paradox", dir)
            fun of(id: String) = GpackReader.scanDirectories(listOf(dir.path)).also { assertEquals(2, it.size) }.first { it.id == id }
            assertEquals(emptyList<LookSource>(), of("plain").looks); assertEquals("g1", of("plain").wears)
            assertEquals("own.paradox" to "g2", of("own").looks.single().let { File(it.pack).name to it.build })
            pack(GpackReader.MAGIC_PARADOX, meta("look", "l1", "target_game" to "own"), "first.paradox", dir).setLastModified(1_000_000)
            assertEquals("l1", of("own").wears); assertEquals(emptyList<LookSource>(), of("plain").looks)
            pack(GpackReader.MAGIC_PARADOX, meta("look", "l2", "target_game" to "own"), "second.paradox", dir).setLastModified(2_000_000)
            assertEquals("the best first, and last what the game brings", listOf("l2", "l1", "g2"), of("own").looks.map { it.build })
            pack(GpackReader.MAGIC_PARADOX, meta("look", "l3", "target_game" to "plain"), "third.paradox", File(dir, "mods").apply { mkdirs() })
            assertEquals("l3", of("plain").wears)
        } finally { dir.deleteRecursively() }
    }
}
