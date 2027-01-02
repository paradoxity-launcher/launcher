// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.settings

import android.os.Build
import android.os.Environment
import com.paradox.launcher.BuildConfig
import com.paradox.launcher.LauncherEvent
import com.paradox.launcher.ParadoxUiState
import com.paradox.launcher.ParadoxViewModel
import com.paradox.launcher.data.ProfileStore
import com.paradox.launcher.driver.DriverCatalog
import com.paradox.launcher.driver.DriverFinder
import com.paradox.launcher.driver.DriverManager
import com.paradox.launcher.hardware.DeviceTier
import com.paradox.launcher.home.HomePages
import com.paradox.launcher.model.ButtonGlyphStyle
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.GameProfile
import com.paradox.launcher.model.GpuDriverEntry
import com.paradox.launcher.model.LauncherSettings
import com.paradox.launcher.model.ProfileKeys
import com.paradox.launcher.model.UiMotion
import com.paradox.launcher.model.formatByteSize
import com.paradox.launcher.model.momentOf
import com.paradox.launcher.saves.LauncherSaves
import com.paradox.launcher.sheet.Sheet
import com.paradox.launcher.sheet.SheetRow
import com.paradox.launcher.update.AutoUpdate
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

/** The launcher's own settings. A line only gets in when something listens to it. */
fun launcherPages(st: ParadoxUiState, vm: ParadoxViewModel): List<SettingsSection> = listOf(
    SettingsSection(SectionId.LOOK, lookRows(st, vm), "Look"),
    SettingsSection(SectionId.SOUND, soundRows(st, vm)),
    SettingsSection(SectionId.CONTROLS, controlRows(st, vm)),
    SettingsSection(SectionId.PICTURE, pictureRows(st, vm)),
    SettingsSection(SectionId.LIBRARY, folderRows(st, vm), "Games"),
    SettingsSection(SectionId.SAVES, saveRows(st, vm)),
    SettingsSection(SectionId.UPDATES, updateRows(st, vm), badge = st.updates.totalUpdateCount.takeIf { it > 0 }?.toString()),
    SettingsSection(SectionId.ADVANCED, advancedRows(st, vm)),
    SettingsSection(SectionId.ABOUT, aboutRows(st, vm))
)

private fun flip(id: String, label: String, desc: String, on: Boolean, group: String? = null, set: (Boolean) -> Unit) =
    ChoiceRow(id, label, desc, listOf(Option("Off", false), Option("On", true)), if (on) 1 else 0, { set(it == 1) }, group = group)

private fun ParadoxViewModel.change(f: (LauncherSettings) -> LauncherSettings) = updateSettings(f(settings()))

private fun lookRows(st: ParadoxUiState, vm: ParadoxViewModel) = listOf(
    flip("dress", "Dress as the game", "Buttons, frames, letters and sounds come from the game. Off: every game uses the plain look of this page.", st.settings.dress) { v -> vm.change { it.copy(dress = v) } },
    listOf(UiMotion.AUTO, UiMotion.OFF, UiMotion.FULL).let { all ->
        ChoiceRow("motion", "Calm movement", "Pictures and pages change without sliding.", listOf(Option("Auto", null, text = "On for slower devices"), Option("On", null), Option("Off", null)),
            all.indexOf(st.settings.motion).coerceAtLeast(0), { i -> vm.change { it.copy(motion = all[i]) } })
    },
    flip("oled", "Pure black", "Saves power on OLED screens.", st.settings.oledPureBlack) { v -> vm.change { it.copy(oledPureBlack = v) } }
)

private fun soundRows(st: ParadoxUiState, vm: ParadoxViewModel) = listOfNotNull(
    flip("sounds", "Sound", "The sounds of the menus. Games keep their sound.", st.settings.uiSoundsEnabled) { v -> vm.change { it.copy(uiSoundsEnabled = v) } },
    // Only where something listens to it.
    if (st.settings.uiSoundsEnabled) flip("music", "Music", "The title music of the game you stay on. Quiet, and silent while you play.", st.settings.titleMusic) { v -> vm.change { it.copy(titleMusic = v) } } else null
)

private fun controlRows(st: ParadoxUiState, vm: ParadoxViewModel) = buildList {
    val set = st.settings.glyphStyle
    val sure = st.controllerConfirmed
    add(ActionRow("pad", "Controller", if (st.controllerName != null && !sure) "The launcher does not know this one. Run the check once, then every sign is right." else "Run a quick check if a button does something else than its icon says.",
        run = { vm.startControllerCheck() }, value = if (st.controllerName == null) "None used yet" else if (sure) set.label else "Looks like ${set.label}", verb = "Check"))
    val known = st.controllerDescriptor != null
    val now = if (known) st.controllerSaved else if (st.settings.glyphAuto) null else set
    val styles = listOf<ButtonGlyphStyle?>(null) + ButtonGlyphStyle.entries
    add(ChoiceRow("labels", "Button icons", "Auto follows what you hold. Also sets which button confirms." + if (known) " Kept for this controller." else "",
        styles.map { if (it == null) Option("Auto", null, text = "Follows what you hold") else Option(it.label, it, pad = it) }, styles.indexOf(now).coerceAtLeast(0), { i -> vm.setButtonLabels(styles[i]) }))
    add(everyGame(ProfileKeys.TOUCH, st, vm, "Every game brings its own, made for it. Here you say when they show."))
    add(everyGame(ProfileKeys.DEADZONE, st, vm))
    add(flip("ticks", "Vibration", "A short tick when you move and press.", st.settings.ticks) { v -> vm.change { it.copy(ticks = v) } })
}

/** What every game starts from, unless it has its own. A value that differs from the preset is marked, and can go back to it. */
private fun everyGame(key: String, st: ParadoxUiState, vm: ParadoxViewModel, desc: String? = null, preset: QuickPreset? = null, loose: Boolean = false): ChoiceRow {
    val value = if (key == ProfileKeys.DRIVER) st.settings.globalDriverId else ProfileStore.value(st.settings.globalProfile, key)
    val base = preset?.values?.get(key) ?: ProfileStore.value(GameProfile(), key)
    val own = if (preset != null) loose && !SettingsCatalog.same(value, base) else !SettingsCatalog.same(value, base)
    return profileChoice(key, vm.tuneContext(st), Scope.GLOBAL, value, own, { v -> vm.setGlobalValue(key, v) }, if (own) ({ vm.setGlobalValue(key, base) }) else null, desc = desc, base = base,
        source = if (preset != null) OverrideSource.PRESET else OverrideSource.DEFAULT)
}

private const val STARTS = "Every game starts with this. Its own settings win."

private fun pictureRows(st: ParadoxUiState, vm: ParadoxViewModel): List<SettingRow> {
    val quick = SettingsCatalog.quickPresets(vm.deviceContext(st))
    val pick = vm.quickPick(null)
    val value = { key: String -> ProfileStore.value(st.settings.globalProfile, key) }
    val fits = SettingsCatalog.matchPreset(quick, pick, value)
    val from = fits ?: quick.firstOrNull { it.id == pick } ?: quick.first()
    return (listOf(quickPresetRow(quick, pick, value, null, started = from.label) { it?.let(vm::pickQuickPreset) }) +
        listOf(ProfileKeys.SCALE, ProfileKeys.FPS, ProfileKeys.POWER).map { everyGame(it, st, vm, preset = from, loose = fits == null) } + everyGame(ProfileKeys.FIT, st, vm)).map { it.inGroup(STARTS) }
}

/** A path as a player would say it. */
internal fun placeOf(path: String): String {
    val rest = path.removePrefix("/storage/").trimEnd('/')
    if (rest == path) return path
    val inside = if (rest.startsWith("emulated/")) rest.removePrefix("emulated/").substringAfter('/', "") else rest.substringAfter('/', "")
    return (if (rest.startsWith("emulated/")) "This device" else "SD card") + if (inside.isEmpty()) "" else ", $inside"
}

private fun folderRows(st: ParadoxUiState, vm: ParadoxViewModel) = buildList {
    val s = st.settings
    for (path in (s.contentPaths + s.extraContentPaths).distinct()) {
        // The one Android gives every app has a name that says nothing to a player.
        val name = if ("/Android/data/" in path) "The launcher's own folder" else path.trimEnd('/').substringAfterLast('/')
        val there = if (File(path).isDirectory) "Found" else "Not there"
        if (path in s.extraContentPaths) add(ActionRow("folder:$path", name, "Remove this folder from the list. The files in it stay.", run = { vm.removeContentFolder(path) }, value = there, sure = "Press again to remove", verb = "Remove",
            details = listOf("Where" to placeOf(path))))
        else add(InfoRow("folder:$path", name, there, if (name == "ParadoxGames") "The folder where your games are." else "Also looked at. Games in it go when the launcher is removed.", details = listOf("Where" to placeOf(path))))
    }
    add(ActionRow("addfolder", "Add folder", "Pick another folder with games in it.", run = { vm.emit(LauncherEvent.AddFolder) }))
    add(flip("arrivals", "Games from Download", "A .paradox file you download moves into your games by itself. If it lies anywhere else, Paradox asks you once.", s.takeArrivals) { vm.setTakeArrivals(it) })
    add(ActionRow("rescan", "Search this device", "Finds .paradox files anywhere on it, and moves them into your games.", run = { vm.rescanLibrary() }))
    add(ActionRow("importgame", "Add a game file", "Takes a .paradox file, a disc or a zip into your ParadoxGames folder.", run = { vm.emit(LauncherEvent.ImportGame) }))
    if (storageGranted()) add(InfoRow("storage", "All-files access", "Allowed", "Paradox can read your ParadoxGames folder."))
    else add(ActionRow("storage", "All-files access", "Paradox needs this to read your ParadoxGames folder.", run = { vm.emit(LauncherEvent.GrantStorage) }, value = "Not allowed", verb = "Allow"))
    val c = st.capabilities
    add(InfoRow("internal", "Internal storage", "${formatByteSize(c.internalFreeBytes)} free", "Of ${formatByteSize(c.internalTotalBytes)}."))
    add(if (c.externalSdPath == null) InfoRow("sd", "SD card", "None", "Games can be on a card, too.")
        else InfoRow("sd", "SD card", "${formatByteSize(c.externalSdFreeBytes ?: 0)} free", "Of ${formatByteSize(c.externalSdTotalBytes ?: 0)}."))
    if (st.unpacked > 0) add(ActionRow("unpacked", "Unpacked games", "What games have unpacked here so that they can run. Clear it for more room: their next start takes longer.", run = { vm.clearUnpacked() },
        value = formatByteSize(st.unpacked), sure = "Press again to clear", verb = "Clear"))
}

private fun saveRows(st: ParadoxUiState, vm: ParadoxViewModel) = buildList {
    val s = vm.saves
    // Without a server there is nothing to switch.
    if (st.updates.catalog?.network == null) add(InfoRow("cloud", "Cloud saves", "Not open yet", "Your saves are backed up on this device after you play."))
    else {
        add(flip("cloud", "Cloud saves", "After you play, your saves go up by themselves, and your other devices go on from there. They are locked with your account, so nobody else can read them.", s.on, set = s::turn))
        if (s.on && s.room.second > 0) add(InfoRow("cloud:room", "Room in the cloud", LauncherSaves.size(s.room), "When it gets full, older versions go first."))
    }
    add(ActionRow("saves:all", "Save all to a file", "The saves of all your games in one file.", run = { s.export(null) }))
    add(ActionRow("saves:in", "Bring saves back", "From a file you made before. What you have now is backed up first.", run = { vm.emit(LauncherEvent.ImportGame) }))
    add(ActionRow("saves:move", "Move to another device", "Takes your account along, and your saves.", run = { vm.sheets.open { s.moving() } }, opens = true))
}

private fun updateRows(st: ParadoxUiState, vm: ParadoxViewModel) = buildList {
    val u = st.updates
    if (!u.configured) { add(InfoRow("upd:none", "Update source", "None", "This version of the launcher has no update source.")); return@buildList }
    val news = vm.news(st)
    if (news.isNotEmpty()) add(ActionRow("upd:news", if (news.size == 1) "What is new" else "What is new in ${news.size} updates", "Everything that changed since your version, and one button to get it.", run = { vm.shell.news() }, verb = "Show"))
    for (n in news) {
        val run = u.running == n.id
        val waits = n.id in u.waiting
        val ready = n.launcher && u.launcherReady
        val why = u.troubles[n.id]
        val part = if (run) u.progress?.fraction ?: 0f else null
        add(ActionRow("upd:${n.id}", n.title, when {
            run -> "Press to pause. Your saves are not touched, and the old version stays playable until the new one is complete."
            waits -> "Another download goes first. This one follows by itself."
            why != null -> "Not updated. $why"
            else -> "Only the changed parts download. Saves are backed up first and never touched." +
                (u.forGame(n.id)?.takeIf { it.installed != null && it.entry.asksMoreThan(it.installed) }?.let { if (it.part) " The game in your file is used for it." else " This version needs ${it.entry.asked}, once." } ?: "")
        }, run = { if (run) vm.pauseLoading() else vm.load(listOf(n.id)) },
            enabled = !waits && !u.installing, value = if (run) HomePages.percent(part ?: 0f) else if (waits) "Waiting" else if (ready) "Ready" else formatByteSize(n.bytes), part = part,
            verb = if (run) "Pause" else if (n.id in u.resumable) "Continue" else if (ready) "Install" else "Update",
            details = if (n.from.isBlank() || n.to.isBlank()) emptyList() else listOf("Version" to "${n.from} to ${n.to}")))
    }
    if (u.launcher?.foreignSigner == true) add(InfoRow("upd:other", "Paradoxity Launcher", "Not possible",
        "The new version was signed by somebody else than yours, so Android refuses it. Ask where you got this one. Back up your saves before you remove it."))
    add(ActionRow("upd:check", "Check for updates", (u.error?.let { "Could not look. $it " } ?: "") + if (u.lastChecked > 0) "Last checked ${momentOf(u.lastChecked)}." else "Not checked yet.",
        run = { vm.checkForUpdates(true) }, enabled = !u.checking, value = if (u.checking) "Checking" else if (u.error != null) "Failed" else null, verb = "Check"))
    add(flip("upd:auto", "Check automatically", "Looks for updates when Paradox starts.", st.settings.autoUpdateCheck) { vm.setAutoUpdateCheck(it) })
    add(flip("upd:games", "Update games automatically", "On Wi-Fi, up to ${formatByteSize(AutoUpdate.MOST)} each, and never while you play. Your saves are backed up first.", st.settings.autoUpdateGames) { vm.setAutoUpdateGames(it) })
    val fine = st.allGames.filter { g -> !g.remote && !g.isDemoEntry && u.catalog?.entries?.any { it.id == g.id } == true && u.forGame(g.id) == null }
    if (u.catalog != null) add(InfoRow("upd:ok", "Up to date", "${fine.size + if (u.launcher == null) 1 else 0}", "What needs no update.",
        details = listOfNotNull(if (u.launcher == null) "Paradoxity Launcher" to BuildConfig.VERSION_NAME else null) + fine.map { it.title to it.version.ifBlank { "Installed" } }))
    add(if (storageGranted()) InfoRow("upd:vault", "Save backups", "On", "Backed up after each session and before updates, into your ParadoxSaves folder.")
        else InfoRow("upd:vault", "Save backups", "Only in the app", "Allow access to your files under Games. Then the copies also go into your ParadoxSaves folder, where they stay when Paradox is removed."))
    add(InfoRow("upd:source", "Update source", u.host, "Every file is checked before it is used. Nothing about you or your device is sent."))
}

private fun advancedRows(st: ParadoxUiState, vm: ParadoxViewModel) = buildList {
    val s = st.settings
    val c = st.capabilities
    add(ActionRow("driver", "GPU driver", "What every game uses, unless it has its own.", run = { vm.sheets.open { driverSheet(vm) } }, value = vm.resolvedGlobalDriver(st).name, opens = true))
    val cache = SettingsCatalog.cacheNumber(c.autoVfsCacheMb, c.totalRamGb)
    val named = SettingsCatalog.CACHE_MB.map {
        Option(if (it == 0) "Auto" else "$it MB", it, SettingsCatalog.cacheImpact(if (it == 0) c.autoVfsCacheMb else it, c.totalRamGb), if (it == 0) "${c.autoVfsCacheMb} MB on this device" else "")
    }
    val at = named.indexOfFirst { it.value == s.vfsCacheBudgetMb }
    fun setCache(mb: Int) = vm.change { it.copy(vfsCacheBudgetMb = mb) }
    add(ChoiceRow("cache", "Loading cache", "More memory, fewer pauses while loading.", if (at >= 0) named else named + Option("${s.vfsCacheBudgetMb} MB", s.vfsCacheBudgetMb, cache.impact(s.vfsCacheBudgetMb)),
        if (at >= 0) at else named.size, pick = { i -> named.getOrNull(i)?.let { setCache(it.value as Int) } }, number = spec(cache, s.vfsCacheBudgetMb) { setCache(it as Int) }, levels = named.size))
    add(everyGame(ProfileKeys.HUD, st, vm))
    add(ActionRow("shaders", "Clear graphics cache", "Fixes a wrong picture after a driver change. Each game's next start takes longer.", run = { vm.clearAllShaderCaches() }))
    add(flip("debuglog", "Save game logs", "Turn it on, play until something breaks, then report the problem.", s.debugLog) { v -> vm.change { it.copy(debugLog = v) } })
    add(ActionRow("debug:send", "Report a problem", "Puts device details, settings, crashes and logs into one file you can share.", run = { vm.sendDebugReport() }))
    if (BuildConfig.ISSUES_REPO.startsWith("https://github.com/")) add(ActionRow("debug:github", "Report on GitHub", "Opens a public page in your browser, already filled in.", run = { vm.reportOnGithub() }))
    add(ActionRow("debug:clear", "Delete game logs", "Removes the saved logs.", run = { vm.clearDebugLogs() }, sure = "Press again to delete"))
    // Without a server there is nobody to share it with.
    if (vm.numbers.possible) {
        add(flip("numbers", "Share how games run", "After a game: how fast it ran, how it ended, your chip and graphics driver. Never your name.", vm.numbers.on) { vm.numbers.turn(it) })
        if (vm.numbers.last != null) add(ActionRow("numbers:last", "What was sent last", "Everything that went out after your last game.", run = { vm.sheets.open(vm.numbers::sent) }, opens = true))
    }
    add(flip("developer", "Developer options", "For people who make games for Paradox.", s.developerOptions) { vm.setDeveloperOptions(it) })
    if (s.developerOptions) {
        add(flip("bridge", "Developer bridge", "Accepts new builds and starts from a computer, and shows more under About this game.", s.developerBridge) { v -> vm.change { it.copy(developerBridge = v) } })
        val tiers = listOf<DeviceTier?>(null) + DeviceTier.entries
        add(ChoiceRow("tier", "Test as another device", "Changes Auto, the estimates and the launcher's own effects.",
            tiers.map { t -> Option(t?.let(::phoneClass) ?: "This device", t, text = if (t == null) phoneClass(c.detectedTier) else "") }, tiers.indexOf(s.deviceClass).coerceAtLeast(0), pick = { i -> vm.change { it.copy(deviceClass = tiers[i]) } }))
    }
}

/** The graphics drivers of this device: its own, open ones that fit it, and files the player adds. */
fun driverSheet(vm: ParadoxViewModel): Sheet {
    val st = vm.uiState.value
    val now = vm.resolvedGlobalDriver(st).id
    val chip = vm.chip(st)
    val offered = DriverCatalog.forChip(chip)
    fun about(d: GpuDriverEntry) = when {
        d.isStock -> "Came with your device."
        d.own -> listOf("Your file", d.version).filter { it.isNotBlank() }.joinToString(". ")
        else -> DriverCatalog.all.firstOrNull { it.id == d.id }?.let { "${it.state}, by ${it.by}. ${it.note}" } ?: "By ${d.vendor}."
    }
    return Sheet("GPU driver", "What every game uses, unless it has its own.", buildList {
        add(SheetRow("find", "Find the best one", if (offered.isEmpty()) "Measures the drivers you have." else "Tries every driver that fits your device. About a minute.", stays = true) { vm.sheets.open { finderSheet(vm) } })
        for (d in st.drivers) add(SheetRow(d.id, d.name, about(d), inUse = d.id == now) { vm.setGlobalValue(ProfileKeys.DRIVER, d.id) })
        for (o in offered.filter { o -> st.drivers.none { it.id == o.id } }) add(SheetRow("get:${o.id}", "${o.name} ${o.version}", "${o.state}, by ${o.by}. ${o.note}", formatByteSize(o.size)) { vm.installCatalogDriver(o.id) })
        if (offered.isEmpty()) add(SheetRow("none", "Open drivers", DriverCatalog.noneReason(chip.kind, vm.deviceContext(st).gpuLabel), "None", stays = true, info = true))
        add(SheetRow("own", "Add a driver file", "A zip you got somewhere else. It runs inside your games, so only take one from people you trust.") { vm.pickDriver() })
        for (d in st.drivers.filter { !it.isStock }) add(SheetRow("drop:${d.id}", "Remove ${d.name}", "Games that use it go back to the system driver.", danger = true, sure = "Press again to remove") { vm.deleteDriver(d.id) })
    }, start = 1 + st.drivers.indexOfFirst { it.id == now }.coerceAtLeast(0))
}

/** Draws the same scene with every driver, and then says which one is the best here. Nothing changes until the player says so. */
fun finderSheet(vm: ParadoxViewModel, game: GameEntry? = null, f: DriverFinder = vm.driverFinder): Sheet {
    val best = f.lines.firstOrNull { it.id == f.best }
    val gain = f.gain
    fun state(l: DriverFinder.Line) = when (l.now) {
        DriverFinder.Now.WAITS -> "Waiting"
        DriverFinder.Now.LOADS -> "Downloading ${(l.share * 100).toInt()}%"
        DriverFinder.Now.TRIES -> "Trying"
        DriverFinder.Now.RIGHT -> "${l.fps.roundToInt()} FPS"
        DriverFinder.Now.WRONG -> "Wrong picture"
        DriverFinder.Now.FAILS -> "Does not start"
        DriverFinder.Now.MISSED -> "Not downloaded"
    }
    val text = when {
        f.running -> "Every driver draws the same scene twice."
        f.lines.isEmpty() -> "Gets every open driver that fits your device, lets each one draw the same scene, and tells you which is the best. About a minute. Games are not touched."
        best == null -> "Stopped. Nothing was changed."
        best.id == DriverManager.SYSTEM -> "Your device's own driver is the best one here."
        gain == null -> "${best.name} is the best one here. Your device's own draws wrong pictures."
        else -> "${best.name} is $gain% faster here than your device's own."
    }
    return Sheet("Find the best driver", text, buildList {
        if (f.running) add(SheetRow("stop", "Stop", "Nothing is changed.", stays = true) { f.stop() })
        else {
            if (best != null) add(SheetRow("use", if (best.id == (if (game == null) vm.resolvedGlobalDriver() else vm.resolveDriver(game)).id) "Keep ${best.name.replaceFirstChar { it.lowercase() }.takeIf { best.id == DriverManager.SYSTEM } ?: best.name}" else "Use ${best.name.replaceFirstChar { it.lowercase() }.takeIf { best.id == DriverManager.SYSTEM } ?: best.name}",
                if (game != null) "Only for ${game.title}." else "For every game that has no driver of its own.") { vm.useBestDriver(game?.id) })
            add(SheetRow("start", if (f.lines.isEmpty()) "Start" else "Try again", "Downloads a few MB for each driver.", stays = true) { f.start() })
        }
        // Until all were tried the order stays, so that nothing jumps around while somebody reads.
        val lines = if (f.running) f.lines else f.lines.sortedByDescending { if (it.now == DriverFinder.Now.RIGHT) it.fps else 0.0 }
        for (l in lines) add(SheetRow("line:${l.id}", l.name, if (l.by.isEmpty()) "" else "By ${l.by}", state(l), inUse = !f.running && l.id == f.best, info = true, stays = true))
    })
}

private fun aboutRows(st: ParadoxUiState, vm: ParadoxViewModel): List<SettingRow> {
    val c = st.capabilities
    val made = "Made with"
    return listOfNotNull(
        InfoRow("ver", "Paradoxity Launcher", BuildConfig.VERSION_NAME, if (BuildConfig.OWN) "Your own build. It also starts games nobody signed, so keep it for yourself. It doesn't update by itself." else "Games on your phone that look and feel like themselves."),
        InfoRow("tier", "Your device", phoneClass(st.tier), if (st.settings.deviceClass != null) "Set in Developer options. Yours is: ${phoneClass(c.detectedTier)}." else "Used for Auto and for the estimates."),
        InfoRow("gpu", "GPU", c.gpuFamily, c.gpuRenderer),
        InfoRow("soc", "Chip", c.socLabel.ifBlank { "Unknown" }, "${c.cpuCores} cores" + (c.cpuMaxGhz?.let { ", up to %.2f\u00a0GHz".format(Locale.US, it) } ?: "") + "."),
        InfoRow("ram", "Memory", "%.1f\u00a0GB".format(Locale.US, c.totalRamGb), c.ramTierLabel),
        InfoRow("vk", "Vulkan", c.vulkanVersion, "What games draw with."),
        InfoRow("display", "Display", "${c.displayResolution}, ${c.maxRefreshHz}\u00a0Hz"),
        InfoRow("android", "Android", "API ${c.androidApiLevel}"),
        InfoRow("fonts", "Letters", "Archivo", "By Omnibus-Type. Games bring their own letters.", group = made),
        InfoRow("sounds", "Sounds", BuildConfig.SOUND_CREDIT, "Made with ElevenLabs. A game's sounds come from that game.", group = made).takeIf { BuildConfig.SOUND_CREDIT.isNotEmpty() },
        ActionRow("sources", "Open source", "The launcher is open source, under the GPL 3.0. Here is its licence, and everybody whose work is inside.", run = { vm.shell.sources() }, value = "${vm.sources.all.size}", verb = "Show", group = made)
    ) + st.updates.catalog?.links.orEmpty().mapIndexed { i, l ->
        ActionRow("link:$i", l.title, "Opens in your browser.", run = { vm.openLink(l.url) }, value = l.url.removePrefix("https://").substringBefore('/'), verb = "Open", group = "Links")
    }
}

/** The ways to bring a game here. */
fun addRows(vm: ParadoxViewModel): List<SettingRow> {
    val more = vm.shell.missing
    return listOf(
        ActionRow("list", "From the games list", "The games made for this launcher. They load while you look around, and wait while you play.", run = { vm.shell.catalog() }, value = if (more > 0) "$more to add" else null, verb = "Show"),
        ActionRow("file", "From a file", "A .paradox file, your disc, or a zip with one of them. Paradox looks what it is, then asks you.", run = { vm.emit(LauncherEvent.ImportGame) }),
        ActionRow("look", "Search this device", "Finds .paradox files anywhere on it. What you download comes in by itself.", run = { vm.rescanLibrary() }),
        ActionRow("folder", "Add folder", "Pick another folder with games in it.", run = { vm.emit(LauncherEvent.AddFolder) })
    )
}

fun phoneClass(t: DeviceTier) = when (t) {
    DeviceTier.LOW -> "Entry level"
    DeviceTier.MID -> "Mid range"
    DeviceTier.HIGH -> "Fast"
}

fun storageGranted(): Boolean = Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()
