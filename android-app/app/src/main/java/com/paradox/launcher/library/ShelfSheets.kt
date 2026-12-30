// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.library

import com.paradox.launcher.ParadoxViewModel
import com.paradox.launcher.model.LibraryFilter
import com.paradox.launcher.model.LibrarySort
import com.paradox.launcher.sheet.Sheet
import com.paradox.launcher.sheet.SheetRow

/** What All games shows, in which order, and a search. */
internal fun sortSheet(vm: ParadoxViewModel): Sheet {
    val st = vm.uiState.value
    return Sheet("Sort and search", rows = listOfNotNull(
        SheetRow("show", "Show", "All of your games, or only some.", st.activeFilter.label, stays = true) { vm.sheets.open { showSheet(vm) } },
        SheetRow("sort", "Sort", "Which game stands first.", st.activeSort.label, stays = true) { vm.sheets.open { orderSheet(vm) } },
        SheetRow("search", "Search", "By name, or by who made it.", st.searchQuery) { vm.editSearch() },
        if (st.searchQuery.isNotBlank()) SheetRow("clear", "Clear the search", "Shows all of them again.") { vm.setSearchQuery("") } else null
    ))
}

private fun showSheet(vm: ParadoxViewModel): Sheet {
    val now = vm.uiState.value.activeFilter
    return Sheet("Show", rows = LibraryFilter.entries.map { f ->
        SheetRow(f.name, f.label, when (f) { LibraryFilter.ALL -> "Every game on this device."; LibraryFilter.FAVORITES -> "The ones you marked in their options."; LibraryFilter.RECENT -> "The ones you have played." }, inUse = f == now) { vm.setFilter(f) }
    }, start = now.ordinal)
}

private fun orderSheet(vm: ParadoxViewModel): Sheet {
    val now = vm.uiState.value.activeSort
    return Sheet("Sort", rows = LibrarySort.entries.map { s ->
        SheetRow(s.name, s.label, when (s) { LibrarySort.TITLE -> "By name."; LibrarySort.LAST_PLAYED -> "The one you played last comes first."; LibrarySort.PLAYTIME -> "The one you played longest comes first." }, inUse = s == now) { vm.setSort(s) }
    }, start = now.ordinal)
}
