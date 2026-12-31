// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.skin

import android.content.Context
import android.os.Bundle
import android.os.Process
import com.paradox.launcher.library.Unpacked
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.runner.LaunchConfig
import com.paradox.launcher.runner.NativePortBridge
import com.paradox.launcher.runner.OneShot
import com.paradox.launcher.runner.OneShotService
import com.paradox.launcher.runner.entryFile
import org.json.JSONObject
import java.io.File

/**
 * Lets a game make the look of its page (`paradox_port_skin`), in a process of its own (`:skin_maker`). The game is mounted as for playing, but it
 * isn't started: it has no window, and the folder for its saves is an empty one.
 */
class SkinMakerService : OneShotService() {
    override fun work(with: Bundle): Bundle = Bundle().apply { putString("why", runCatching { make(with) }.getOrElse { it.toString() }) }

    private fun make(with: Bundle): String {
        // Somebody looks at the launcher meanwhile, so everything there goes first.
        Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT + 4 * Process.THREAD_PRIORITY_LESS_FAVORABLE)
        fun said(name: String) = with.getString(name).orEmpty()
        val empty = File(cacheDir, "skin_saves").apply { deleteRecursively(); mkdirs() }
        try {
            if (!NativePortBridge.isNativeHostLoaded) return "the launcher's native library is missing"
            val programs = Unpacked(this).of(said("id"))
            NativePortBridge.setLaunchConfig(LaunchConfig(dataPack = said("data"), dataPackRoot = said("root")).forGame())
            val status = NativePortBridge.nativeMountAndPrepare(said("pack"), said("id"), empty.path, programs.path, "", "", "", applicationInfo.nativeLibraryDir, cacheDir.path,
                File(empty, "shaders").path, "", 32L shl 20, gpuTurbo = false, hudEnabled = false)
            if (!status.startsWith("OK |")) return status
            val into = File(said("into"))
            val why = NativePortBridge.nativeMakeSkin(entryFile(programs, said("library"), said("symbol")).path, said("library"), said("symbol"), into.path)
            NativePortBridge.nativeUnmount()
            return why ?: "".also { packParts(said("pack"), into); packMusic(into) }
        } finally {
            empty.deleteRecursively()
        }
    }

    /** The signs of the buttons and whatever else only the pack's own look has. A pack without one: the page has those of the launcher. */
    private fun packParts(pack: String, into: File) {
        val ours = File(cacheDir, "skin_ours").apply { deleteRecursively() }
        try {
            if (NativePortBridge.packLook(pack, ours.path) == null) PackParts.add(ours, into)
        } finally {
            ours.deleteRecursively()
        }
    }

    /** A theme as a game has it takes 10 MB a minute. If it can't be packed, the look goes without it. */
    private fun packMusic(into: File) {
        val text = File(into, SkinPlace.FILE)
        val skin = JSONObject(text.readText())
        val home = skin.optJSONObject("home") ?: return
        val wav = home.optString("music").takeIf { it.endsWith(".wav") }?.let { File(into, it) } ?: return
        val packed = File(into, wav.nameWithoutExtension + ".m4a")
        if (PackedMusic.pack(wav, packed)) home.put("music", packed.name) else { packed.delete(); home.remove("music") }
        wav.delete()
        text.writeText(skin.toString())
    }
}

/** Asks [SkinMakerService] for one look at a time. */
class SkinMaker(context: Context) {
    private val own = OneShot(context, SkinMakerService::class.java, ":skin_maker")

    sealed interface Made {
        data object Done : Made
        /** The process was ended while it worked, or it fell over. */
        data object Gone : Made
        class No(val why: String) : Made
    }

    /** [root]: what the player's data was when this device built it. [into]: an empty folder. */
    suspend fun make(game: GameEntry, root: String, into: File): Made {
        val with = Bundle()
        for ((name, value) in listOf("id" to game.id, "pack" to game.archivePath.orEmpty(), "data" to game.dataPackPath.orEmpty(), "root" to root,
            "library" to game.entryLib, "symbol" to game.entrySymbol, "into" to into.path)) with.putString(name, value)
        return when (val a = own.ask(with, PATIENCE_MS)) {
            is OneShot.Answer.Said -> a.what.getString("why").orEmpty().let { if (it.isEmpty()) Made.Done else Made.No(it) }
            OneShot.Answer.Gone -> Made.Gone
            OneShot.Answer.Late -> Made.No("it took too long")
            OneShot.Answer.Never -> Made.No("Android didn't start it")
        }
    }

    /** A game starts: it gets everything the device has. */
    fun end() { own.end() }

    private companion object {
        /** A minute for the game, and the rest for unpacking its program and the music on a slow device. */
        const val PATIENCE_MS = 90_000L
    }
}
