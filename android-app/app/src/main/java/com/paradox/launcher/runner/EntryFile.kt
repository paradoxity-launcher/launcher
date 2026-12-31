// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.runner

import java.io.File

/** The library a game begins with, in the folder [programs] where its pack was unpacked. It throws when the name leads anywhere else. */
internal fun entryFile(programs: File, library: String, symbol: String): File {
    val root = programs.canonicalFile.toPath()
    require(library.startsWith("lib/arm64-v8a/") && library.endsWith(".so"))
    require(library.split('/').none { it.isEmpty() || it == "." || it == ".." })
    require('\\' !in library && '\u0000' !in library)
    require(symbol.isNotBlank() && '\u0000' !in symbol)
    return File(programs, library).canonicalFile.also { require(it.toPath().startsWith(root) && it.isFile) }
}
