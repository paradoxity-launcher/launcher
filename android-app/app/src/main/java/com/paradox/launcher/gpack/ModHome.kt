// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.gpack

import com.paradox.launcher.model.ModEntry
import java.io.File

/**
 * Which game a mod belongs to. A mod names its game in `target_game`, and only that game shows it. One that names
 * none is at home only where the player put it. Button pictures that name no game are for all of them.
 */
object ModHome {
    /** Lying in the shared `mods` folder: does [game] show it? */
    fun found(mod: ModEntry, game: String): Boolean = if (mod.target.isBlank()) mod.isGlyphPack else mod.target == game

    /** Picked by the player for [game]: may it stay there? */
    fun allowed(mod: ModEntry, game: String): Boolean = mod.target.isBlank() || mod.target == game

    /**
     * What [game] shows: the stored order and on or off win, mods whose file is gone leave, new ones come last and are off.
     * A mod of another game leaves too: until 0.2.0 every game showed every mod in the folder, and remembered it.
     */
    fun merge(game: String, stored: List<ModEntry>, scanned: List<ModEntry>,
              look: (String) -> ModEntry? = { GpackReader.inspectMod(File(it)) }): List<ModEntry> {
        val kept = stored.mapNotNull { old ->
            val now = scanned.firstOrNull { it.id == old.id }
            if (now == null && !File(old.path).exists()) return@mapNotNull null
            val seen = now ?: if (old.target.isBlank()) look(old.path) else null
            old.copy(isGlyphPack = seen?.isGlyphPack ?: old.isGlyphPack, glyphLayout = seen?.glyphLayout ?: old.glyphLayout, target = seen?.target ?: old.target)
                .takeIf { allowed(it, game) }
        }
        return kept + scanned.filter { s -> kept.none { it.id == s.id } }
    }
}
