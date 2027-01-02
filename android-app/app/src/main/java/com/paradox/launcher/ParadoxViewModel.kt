// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import android.app.ActivityManager
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Environment
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.paradox.launcher.account.ParadoxId
import com.paradox.launcher.account.PlayerProfile
import com.paradox.launcher.audio.Sfx
import com.paradox.launcher.audio.UiSounds
import com.paradox.launcher.bring.Arrivals
import com.paradox.launcher.bring.BringDesk
import com.paradox.launcher.bring.BringWork
import com.paradox.launcher.bring.Bringer
import com.paradox.launcher.bring.Elsewhere
import com.paradox.launcher.bring.FileList
import com.paradox.launcher.bring.Lack
import com.paradox.launcher.bring.MakersFiles
import com.paradox.launcher.bring.Source
import com.paradox.launcher.credits.Credit
import com.paradox.launcher.credits.CreditList
import com.paradox.launcher.credits.CreditStore
import com.paradox.launcher.data.ProfileStore
import com.paradox.launcher.data.StoredGame
import com.paradox.launcher.data.Trouble
import com.paradox.launcher.debug.DebugLog
import com.paradox.launcher.debug.Exact
import com.paradox.launcher.driver.BootCrash
import com.paradox.launcher.driver.Chip
import com.paradox.launcher.driver.DriverCatalog
import com.paradox.launcher.driver.DriverFinder
import com.paradox.launcher.driver.DriverManager
import com.paradox.launcher.driver.DriverRefused
import com.paradox.launcher.driver.DriverTrial
import com.paradox.launcher.gpack.DataPins
import com.paradox.launcher.gpack.GpackReader
import com.paradox.launcher.gpack.WholeFiles
import com.paradox.launcher.gpack.ModHome
import com.paradox.launcher.hardware.DeviceProfile
import com.paradox.launcher.hardware.DeviceProfiles
import com.paradox.launcher.hardware.DeviceTier
import com.paradox.launcher.hardware.DeviceTiers
import com.paradox.launcher.hardware.HardwareCapabilityEngine
import com.paradox.launcher.ingame.MenuStart
import com.paradox.launcher.input.ControllerCheck
import com.paradox.launcher.input.ControllerCheckState
import com.paradox.launcher.input.ControllerDetector
import com.paradox.launcher.input.ControllerStore
import com.paradox.launcher.input.Layers
import com.paradox.launcher.keyboard.KeyboardController
import com.paradox.launcher.keyboard.PrefsKeyboardMemory
import com.paradox.launcher.keyboard.TextRequest
import com.paradox.launcher.library.FolderWatch
import com.paradox.launcher.library.ArtSlot
import com.paradox.launcher.library.FileSearch
import com.paradox.launcher.library.LauncherGameActions
import com.paradox.launcher.library.OwnArt
import com.paradox.launcher.library.QuietFolders
import com.paradox.launcher.library.Unpacked
import com.paradox.launcher.library.moreSheet
import com.paradox.launcher.media.ArtBitmapCache
import com.paradox.launcher.model.Broken
import com.paradox.launcher.model.ButtonGlyphStyle
import com.paradox.launcher.model.ConfirmButton
import com.paradox.launcher.model.CreditsSource
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.GameProfile
import com.paradox.launcher.model.GpackProfileKind
import com.paradox.launcher.model.GpuDriverEntry
import com.paradox.launcher.model.HardwareCapabilities
import com.paradox.launcher.model.LauncherSettings
import com.paradox.launcher.model.LibraryFilter
import com.paradox.launcher.model.LibrarySort
import com.paradox.launcher.model.ModEntry
import com.paradox.launcher.model.NintendoColors
import com.paradox.launcher.model.PowerProfile
import com.paradox.launcher.model.ProfileKeys
import com.paradox.launcher.model.UiMotion
import com.paradox.launcher.model.formatByteSize
import com.paradox.launcher.play.EarlyEnd
import com.paradox.launcher.play.Expect
import com.paradox.launcher.play.Fits
import com.paradox.launcher.play.PlayEvent
import com.paradox.launcher.play.PlaySession
import com.paradox.launcher.play.PlayStore
import com.paradox.launcher.play.with
import com.paradox.launcher.runner.NativePortBridge
import com.paradox.launcher.runner.StartProblem
import com.paradox.launcher.saves.CloudMark
import com.paradox.launcher.saves.CloudState
import com.paradox.launcher.saves.CloudWords
import com.paradox.launcher.saves.LauncherSaves
import com.paradox.launcher.saves.SaveFile
import com.paradox.launcher.saves.SaveVault
import com.paradox.launcher.settings.DeviceContext
import com.paradox.launcher.settings.GameTuner
import com.paradox.launcher.settings.QuickPreset
import com.paradox.launcher.settings.SettingsCatalog
import com.paradox.launcher.settings.Tune
import com.paradox.launcher.settings.TuneContext
import com.paradox.launcher.settings.Tuned
import com.paradox.launcher.settings.storageGranted
import com.paradox.launcher.sheet.Sheet
import com.paradox.launcher.sheet.SheetController
import com.paradox.launcher.sheet.SheetRow
import com.paradox.launcher.shell.Shell
import com.paradox.launcher.shell.StartClock
import com.paradox.launcher.skin.AppLooks
import com.paradox.launcher.skin.LookFiles
import com.paradox.launcher.skin.MadeLooks
import com.paradox.launcher.skin.SkinMaker
import com.paradox.launcher.skin.SkinQueue
import com.paradox.launcher.social.LauncherPeople
import com.paradox.launcher.social.MultiplayerController
import com.paradox.launcher.social.Social
import com.paradox.launcher.update.ApkFile
import com.paradox.launcher.update.ArtRef
import com.paradox.launcher.update.AutoUpdate
import com.paradox.launcher.update.Catalog
import com.paradox.launcher.update.CatalogEntry
import com.paradox.launcher.update.FeedClient
import com.paradox.launcher.update.FeedConfig
import com.paradox.launcher.update.FeedLink
import com.paradox.launcher.update.GameUpdate
import com.paradox.launcher.update.InstallResult
import com.paradox.launcher.update.LauncherInstaller
import com.paradox.launcher.update.LauncherOffer
import com.paradox.launcher.update.LauncherUpdate
import com.paradox.launcher.update.News
import com.paradox.launcher.update.PackUpdater
import com.paradox.launcher.update.SaveInfo
import com.paradox.launcher.update.UpdateCancelled
import com.paradox.launcher.update.UpdateNews
import com.paradox.launcher.update.UpdatePhase
import com.paradox.launcher.update.UpdateResult
import com.paradox.launcher.update.UpdateProgress
import com.paradox.launcher.update.UpdatesState
import java.io.File
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** A game's data pack being built from a disc image on this device. */
data class DiscBuild(val gameId: String, val image: String, val done: Long = 0L, val total: Long = 0L, val again: Boolean = false, val copy: Boolean = false,
    /** Something from the makers of the game joins the player's copy. */ val adding: Boolean = false) {
    /** What is being done, in the player's words. */
    val what: String get() = if (again) "Making it smaller" else if (adding) "Adding what is new" else if (copy) "Checking your copy" else "Reading your disc"
    val fraction: Float get() = if (total > 0) (done.toDouble() / total).toFloat().coerceIn(0f, 1f) else 0f
}

data class ParadoxUiState(
    /** Bumped when a game's graphics preset or tuning result changes (settings rows re-read it). */
    val tuningVersion: Int = 0,
    val allGames: List<GameEntry> = emptyList(),
    val filteredGames: List<GameEntry> = emptyList(),
    val activeFilter: LibraryFilter = LibraryFilter.ALL,
    val activeSort: LibrarySort = LibrarySort.TITLE,
    val searchQuery: String = "",
    val loaded: Boolean = false,
    val touchMode: Boolean = false,
    val storageMissing: Boolean = false,
    /** How much games have unpacked on this device. */
    val unpacked: Long = 0,
    /** The games the app itself has a look for. Home shows them as long as there is no game at all. They are not in [allGames]. */
    val showcase: List<GameEntry> = emptyList(),
    /** Something new came that the player has not been shown: the window opens on Home. */
    val newsWaiting: Boolean = false,
    val drivers: List<GpuDriverEntry> = emptyList(),
    val settings: LauncherSettings = LauncherSettings(),
    val capabilities: HardwareCapabilities = HardwareCapabilities(
        gpuVendor = "Detecting",
        gpuRenderer = "Detecting GPU",
        gpuFamily = "GPU",
        totalRamGb = 8.0,
        ramTierLabel = "Standard Memory",
        autoVfsCacheMb = 80,
        displayResolution = "1920×1080",
        maxRefreshHz = 60,
        internalFreeBytes = 0L,
        internalTotalBytes = 0L,
        externalSdFreeBytes = null,
        externalSdTotalBytes = null,
        externalSdPath = null,
        supportsAdpf = true,
        batteryPercent = 100,
        isCharging = false,
        androidApiLevel = 33
    ),
    val controllerName: String? = null,
    /** The pad in use prints Start and Select as a triangle and a small square. Without a pad: this handheld's own. */
    val padShapes: Boolean = ControllerDetector.ownPadShapes,
    val controllerConfirmed: Boolean = true,
    val controllerDescriptor: String? = null,
    /** The user's saved label set for the controller in use (null = Auto). */
    val controllerSaved: ButtonGlyphStyle? = null,
    /** The one-screen controller check, when open. */
    val controllerCheck: ControllerCheckState? = null,
    /** Pads whose system swaps A/B by label; their key codes are made positional again. */
    val osSwappedPads: Set<String> = emptySet(),
    val statusBanner: String? = null,
    val progressBanner: String? = null,
    val profile: PlayerProfile = PlayerProfile(),
    val social: Social = Social(),
    /** Game updates from the publisher's feed. */
    val updates: UpdatesState = UpdatesState(),
    /** A disc data pack being built (one at a time). */
    val discBuild: DiscBuild? = null,
    /** Why the copy of a game that lies in the folder doesn't fit, by the game's id. */
    val copyTroubles: Map<String, String> = emptyMap(),
    /** Games whose new parts couldn't be loaded from their makers yet, and why. */
    val copyWaits: Map<String, String> = emptyMap(),
    /** Per game: what its saves look like and where they are backed up (filled on demand). */
    val saveInfo: Map<String, SaveInfo> = emptyMap(),
    /** How it stands with the saves of each game, here and in the cloud. */
    val cloud: Map<String, CloudState> = emptyMap(),
    /** The launcher is not on screen and this phone is short on memory: pictures are let go. */
    val asleep: Boolean = false
) {
    /** Every installed version of a game (one entry for a game without a group). */
    fun versionsOf(g: GameEntry): List<GameEntry> =
        if (g.group.isBlank()) listOf(g) else allGames.filter { it.group == g.group }.sortedBy { it.variant.lowercase() }
    val tier: DeviceTier get() = settings.deviceClass ?: capabilities.detectedTier
}

/** Requests the activity fulfils (system pickers, launches, text entry). */
sealed interface LauncherEvent {
    data class Launch(val game: GameEntry, val withoutMods: Boolean, /** A friend whose game this start is a visit to. */ val visit: String = "") : LauncherEvent
    data class ImportMod(val gameId: String) : LauncherEvent
    data object ImportGame : LauncherEvent
    /** Open the file picker for a graphics driver of the player's own. */
    data object PickDriver : LauncherEvent
    data object AddFolder : LauncherEvent
    /** Open an https link from the signed feed in the system browser. */
    data class OpenUrl(val url: String) : LauncherEvent
    /** Share a debug report zip through the system share sheet. */
    data class ShareReport(val file: File) : LauncherEvent
    /** Open the file picker for a game's disc image. */
    data class PickDisc(val gameId: String) : LauncherEvent
    data class PickArt(val gameId: String, val slot: ArtSlot) : LauncherEvent
    data object PickPhoto : LauncherEvent
    /** Choose where the ID file goes. */
    data class SaveId(val fileName: String) : LauncherEvent
    data object OpenId : LauncherEvent
    /** Choose where a file with saves goes. */
    data class SaveSaves(val fileName: String) : LauncherEvent
    data object GrantStorage : LauncherEvent
    /** Android's "Install unknown apps" switch for this app (launcher updates). */
    data object AllowInstalls : LauncherEvent
}

/** A game that was gone longer ago than this, in milliseconds: the player is long doing something else. */
private const val JUST_NOW = 10 * 60_000L

/** Builds for ourselves also start with disc data that another device made. */
private val ANY_DATA = BuildConfig.DEBUG || BuildConfig.OWN

/** Free room before a game is asked for its look: for its program, unpacked, and the look. */
private const val LOOK_ROOM = 64L shl 20

/** As little as a picture or two: what a copy lacks may load over any network. More than that is for the same networks as updates. */
private const val PIECES_ANYWHERE = 4L shl 20
private const val PIECES_AGAIN = 600_000L

class ParadoxViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = app.getSharedPreferences("paradox_prefs", Context.MODE_PRIVATE)
    private val profiles = ProfileStore(File(app.filesDir, "profiles"))
    val driverManager = DriverManager(app)
    /** The sounds of whatever launcher is in front. */
    val sounds: UiSounds = object : UiSounds {
        private val now: UiSounds get() = shell.feel
        override fun play(s: Sfx) = now.play(s)
        override fun playNavigate() = now.playNavigate()
        override fun playNews() = now.playNews()
        override fun playWall() = now.playWall()
    }

    /** The launcher as the player sees it. Its start picture comes with the very first frame, long before everything is read. */
    val shell: Shell by lazy { Shell(this, app, prefs, viewModelScope) }
    /** The launcher is what the player looks at, not a game or another app. */
    var inFront = false
        set(value) { field = value; shell.front(); watchFolders(value) }

    private val _uiState = MutableStateFlow(ParadoxUiState())
    val uiState: StateFlow<ParadoxUiState> = _uiState.asStateFlow()

    private val _events = MutableStateFlow<LauncherEvent?>(null)
    val events: StateFlow<LauncherEvent?> = _events.asStateFlow()
    fun consumeEvent() { _events.value = null }
    fun emit(event: LauncherEvent) { _events.value = event }

    /** Settings load + first library scan. Declared before init {} so initialize() can set it. */
    private var initJob: Job? = null

    // Looking at the games' files: the first look starts from init {}, too.
    private val scanning = Any()
    private val folders = FolderWatch { packFiles(settings()).also { quietFolders.save() } }
    private var watching: Job? = null

    // Game updates. Declared before init {} too: initialize() reads feedConfig.
    private val feedConfig = FeedConfig(BuildConfig.FEED_URL, BuildConfig.FEED_KEY)
    private val feedClient = FeedClient(feedConfig, File(app.filesDir, "updates/feed_state.json"))
    private val updater = PackUpdater(feedClient, File(app.filesDir, "updates"))
    private val updateCancel = AtomicBoolean(false)
    /** Downloaded launcher APKs, `launcher-<versionCode>.apk`, until installed. */
    private val launcherApkDir = File(app.filesDir, "updates/launcher")
    /** SHA-256 and signer certificates of the installed APK (read once, off the main thread). */
    @Volatile private var ownApk: Pair<String, List<String>>? = null
    /** This app's id and versionCode as Android installed them. */
    val packageName: String get() = getApplication<Application>().packageName
    private val installedVersion: Pair<Long, String> by lazy {
        runCatching {
            val info = getApplication<Application>().packageManager.getPackageInfo(packageName, 0)
            info.longVersionCode to (info.versionName ?: BuildConfig.VERSION_NAME)
        }.getOrDefault(BuildConfig.VERSION_CODE.toLong() to BuildConfig.VERSION_NAME)
    }

    init {
        migrateLegacyPrefs(app)
        // The start picture asks for it before the rest of the settings is read.
        _uiState.update { it.copy(settings = it.settings.copy(motion = loadMotion())) }
        initialize()
    }

    fun settings(): LauncherSettings = _uiState.value.settings

    override fun onCleared() {
        super.onCleared()
    }

    /** First start after the rename: copy AuroraPort settings into paradox_prefs. */
    private fun migrateLegacyPrefs(app: Application) {
        if (prefs.getBoolean("migrated_from_aurora", false)) return
        val old = app.getSharedPreferences("aurora_port_prefs", Context.MODE_PRIVATE)
        val e = prefs.edit()
        for ((k, v) in old.all) {
            when (v) {
                is String -> e.putString(k, v)
                is Int -> e.putInt(k, v)
                is Boolean -> e.putBoolean(k, v)
                is Long -> e.putLong(k, v)
                is Float -> e.putFloat(k, v)
            }
        }
        e.putBoolean("migrated_from_aurora", true).apply()
    }

    private fun initialize() {
        _uiState.update { it.copy(updates = it.updates.copy(configured = feedConfig.configured, host = feedConfig.host)) }
        viewModelScope.launch { LauncherInstaller.results.collect { r -> if (r != null) onInstallResult(r) } }
        initJob = viewModelScope.launch(Dispatchers.IO) {
            StartClock.note("work begins")
            profiles.tidy()
            val app = getApplication<Application>()
            finishLauncherUpdate()
            StartClock.note("tidy")
            val caps = HardwareCapabilityEngine.probe(app)
            StartClock.note("phone known")
            DriverCatalog.load(app)
            driverManager.tidy()
            val drivers = driverManager.listDrivers()
            StartClock.note("drivers")
            var settings = loadSettings(buildDefaultContentPaths(app, caps.externalSdPath))
            // The very first start: what suits this phone instead of full resolution for everyone.
            if (prefs.all.keys.all { it == "migrated_from_aurora" }) {
                val fits = SettingsCatalog.quickPresets(deviceContext(_uiState.value.copy(capabilities = caps, settings = settings))).first()
                settings = settings.copy(globalProfile = fits.values.entries.fold(settings.globalProfile) { gp, (k, v) -> ProfileStore.apply(gp, k, v) })
                saveSettings(settings)   // or the next start would be back at full resolution
            }
            configureArt(settings.deviceClass ?: caps.detectedTier)
            StartClock.note("settings")
            quietFolders.asBefore = true
            val games = scan(settings)
            quietFolders.asBefore = false
            StartClock.note("games read")
            people.start()
            saves.start()
            _uiState.update { st ->
                st.copy(
                    allGames = games,
                    filteredGames = applyFilterAndSort(games, st.activeFilter, st.activeSort, st.searchQuery),
                    drivers = drivers,
                    settings = settings,
                    capabilities = caps,
                    profile = people.load(),
                    showcase = appLooks.all.map { away(it.games.first(), it.title).copy(looks = listOf(it.source)) },
                    // Known before the first page is there, or its buttons would change under the cursor.
                    storageMissing = !storageGranted(),
                    loaded = true
                )
            }
            withContext(Dispatchers.Main) { earlyPad?.invoke(); earlyPad = null }
            checkCopies(games)   // brought by cable while the launcher was closed. After the line above: only then is everything below in this class there
            // A choice whose driver is gone counts as the phone's own, and says so in the settings.
            backToSystemDriver { id -> id != "global" && drivers.none { it.id == id } }
            restoreCachedCatalog()
            completeCopies(games)
            skinQueue.look(games)
            updateQuietly()
            lookForNews()
            maybeAutoCheckUpdates(settings)
        }
    }

    private fun configureArt(tier: DeviceTier) {
        val am = getApplication<Application>().getSystemService(ActivityManager::class.java)
        ArtBitmapCache.configure(DeviceTiers.artCacheBytes(tier, am?.memoryClass ?: 128), tier == DeviceTier.LOW)
    }

    // ---- Derived device knobs --------------------------------------------------------------

    fun deviceContext(st: ParadoxUiState = _uiState.value): DeviceContext {
        val c = st.capabilities
        val px = Regex("""\d{3,5}""").findAll(c.displayResolution).map { it.value.toInt() }.toList()
        return DeviceContext(st.tier, c.maxRefreshHz, c.totalRamGb, c.gpuFamily,
            screenW = px.maxOrNull() ?: 1920, screenH = px.minOrNull() ?: 1080)
    }

    /** Animations off: Off, or Auto on a low-tier device. */
    fun reduceMotion(st: ParadoxUiState = _uiState.value): Boolean = when (st.settings.motion) {
        UiMotion.FULL -> false
        UiMotion.OFF -> true
        UiMotion.AUTO -> st.tier == DeviceTier.LOW
    }

    // ---- Library ---------------------------------------------------------------------------

    /** One after the other: a download that is done, a new look and a file somebody copied may all ask for it at once. */
    private fun scan(settings: LauncherSettings): List<GameEntry> = synchronized(scanning) {
        GpackReader.artDir = File(pictures, "pack_art")
        val files = packFiles(settings)
        folders.reads(files)
        val found = GpackReader.read(files) { refusalOf(it.path).isNotEmpty() || wholeFiles.damaged(it.path) }
        if (storageGranted()) GpackReader.tidyArt(found)
        quietFolders.save()
        StartClock.note("files found")
        var scanned = found.map { it.copy(refusal = refusalOf(it.archivePath)) }
        StartClock.note("files checked")
        // Without storage access the scan sees nothing, which must not count as the first look.
        if (storageGranted() && _uiState.value.discBuild == null) dropHalfDiscs(scanned)
        // The looks that came with the app are always there: for a start without any game, and for one that is still on its way.
        val looks = appLooks.all.flatMap { one -> one.games.map { it to listOf(one.source) } }.toMap() + scanned.associate { g ->
            // What a game made of the player's own copy goes before ours, so whoever builds the app with its looks inside sees what everybody sees.
            g.id to g.looks + listOfNotNull(if (g.makesSkin) madeLooks.worn(g.id, g.build) else null, appLooks.of(g.id, g.group))
        }
        val worn = lookFiles.bring(looks, tidy = storageGranted())
        scanned = scanned.map { it.copy(looks = listOfNotNull(worn[it.id])) }
        if (storageGranted()) dataPins.adoptExisting(scanned.mapNotNull { g -> g.dataPackPath?.takeIf { g.requiresCopy.isBlank() }?.let { g.id to it } })
        scanned = scanned.map { g -> g.dataPackPath?.takeIf { g.requiresCopy.isNotBlank() }?.let { g.copy(copyUnsure = !dataPins.fits(g.id, it, g.copyList)) } ?: g }
            // The game would be refused at its start, so its page says it before anybody presses Play.
            .map { g -> g.dataPackPath?.takeIf { g.requiresDisc.isNotBlank() && !ANY_DATA }?.let { g.copy(discUnsure = !dataPins.fits(g.id, it)) } ?: g }
            .map { g -> if (wholeFiles.damaged(g.archivePath)) g.copy(broken = Broken.GAME, refusal = WholeFiles.REFUSAL) else if (wholeFiles.damaged(g.ownData)) g.copy(broken = Broken.DATA) else g }
        scanned.map { mergeStored(it, settings.globalProfile) }
    }

    private fun packFiles(s: LauncherSettings) = GpackReader.filesIn((s.contentPaths + s.extraContentPaths).distinct(), quietFolders)

    /** A game that is put into the folder while the launcher is open shows up by itself. Not while a game runs: then nobody looks at the launcher. */
    private fun watchFolders(on: Boolean) {
        watching?.cancel()
        fileList.watch(on)
        if (on) watching = viewModelScope.launch(Dispatchers.IO) {
            initJob?.join()
            launch { lookElsewhere() }
            launch { walkElsewhere() }
            // Without internet the last time, or not for free: another look now and then.
            launch { while (true) { delay(PIECES_AGAIN); _uiState.value.allGames.let { renewCopies(it); completeCopies(it) } } }
            while (true) {
                folders.news()
                val st = _uiState.value
                // The launcher writes there itself, and looks at the games when it is done.
                if (st.discBuild != null || st.updates.running != null) { delay(FolderWatch.SETTLED); continue }
                val had = st.allGames.filter { !it.remote }.mapTo(HashSet()) { it.id }
                val games = scan(st.settings)
                applyScan(games)
                val new = games.filter { it.id !in had }
                if (new.size == 1) showBanner("${new[0].title} was added.") else if (new.isNotEmpty()) showBanner("${new.size} games were added.")
            }
        }
    }

    /** Only on the phone's own storage: a memory card may have been written to by a PC. */
    private val quietFolders by lazy {
        @Suppress("DEPRECATION") val own = Environment.getExternalStorageDirectory().path + "/"
        QuietFolders(File(getApplication<Application>().filesDir, "quiet_folders.txt")) { it.path.startsWith(own) }
    }

    private val appLooks by lazy { AppLooks { name -> runCatching { getApplication<Application>().assets.open(name) }.getOrNull() } }
    private val skins by lazy { File(getApplication<Application>().filesDir, "skins") }
    private val madeLooks by lazy { MadeLooks(skins, File(getApplication<Application>().noBackupFilesDir, "skin_tries.json"), BuildConfig.VERSION_CODE.toLong()) }
    private val skinMaker by lazy { SkinMaker(getApplication()) }

    /**
     * Every installed game that makes its own look has one. Beside the app's other files: from its cache Android may refuse to move anything.
     * A look needs a few megabytes, so a game that has no room yet to unpack itself for playing can make it all the same.
     */
    private val skinQueue by lazy {
        SkinQueue(viewModelScope, madeLooks, File(getApplication<Application>().noBackupFilesDir, "skin_work"),
            data = { dataPins.rootOf(it.id) }, make = { g, into -> skinMaker.make(g, dataPins.rootOf(g.id), into) }, end = skinMaker::end,
            able = { !piecesCome(it) && it.refusal.isBlank() && !it.needsDisc && !it.needsCopy && !runnerAlive() && freeRoom() > LOOK_ROOM && notGenuine(it) == null }, done = ::rescanQuietly, plain = ::staysPlain)
    }

    /** Nobody should wait for a look that never comes: once for each copy the player hears what would bring it. The game plays all the same. */
    private fun staysPlain(game: GameEntry, copy: String) {
        val told = "plain:${game.id}"
        // One from an earlier version, or from the app itself, dresses the page as well.
        if ((madeLooks.worn(game.id, game.build) ?: appLooks.of(game.id, game.group)) != null || prefs.getString(told, null) == copy) return
        viewModelScope.launch {
            _uiState.first { it.statusBanner == null }
            untilFree()
            prefs.edit().putString(told, copy).apply()
            showBanner("${game.title} plays, but the pictures for its page can't be read from your file. " + if (game.requiresCopy.isNotBlank()) "A new one from Paradox Packer has them." else "Adding your disc again may help.")
        }
    }

    private val lookFiles by lazy {
        LookFiles(skins) { pack, into -> if (AppLooks.isHere(pack)) appLooks.copy(pack, into) else NativePortBridge.packLook(pack, into) }
    }

    /** Disc data packs this device built. */
    val dataPins: DataPins by lazy {
        DataPins(File(getApplication<Application>().filesDir, "data_pins.json"), NativePortBridge::packRoot)
    }

    /** Who made what a game is made of. The player's own data pack counts when it is the one on record. */
    /** Whose work is inside the launcher, made by tools/licences.py. */
    val sources: CreditList by lazy { CreditList(CreditStore.read(shipped("list.json")), File(""), CreditsSource("", "", false, "part", "parts", "")) }
    fun licence(c: Credit): String = if (c.text.isEmpty()) c.license else shipped(c.text)
    private fun shipped(name: String): String = getApplication<Application>().assets.open("licenses/$name").bufferedReader().use { it.readText() }

    val credits: CreditStore by lazy {
        CreditStore(File(getApplication<Application>().filesDir, "credits"), viewModelScope, Dispatchers.IO) { game, from, into ->
            NativePortBridge.packCredits(from.pack, if (from.data) dataPins.rootOf(game).orEmpty() else "", into)
        }
    }

    private val wholeFiles by lazy { WholeFiles(File(getApplication<Application>().noBackupFilesDir, "damaged.txt")) { f, told -> NativePortBridge.packWhole(f.path, told) } }
    private var readingJob: Job? = null

    /**
     * [game] didn't get to its first picture. Is everything in its files as it was packed? Seconds for a big one, once for each, and it stops
     * as soon as a game starts. What is damaged is asked for again, on the game's page and in the window about the start that failed.
     */
    private fun readFiles(game: GameEntry) {
        if (readingJob?.isActive == true) return
        readingJob = viewModelScope.launch(Dispatchers.IO) {
            if (!wholeFiles.look(filesOf(game)) { isActive && !runnerAlive() }) return@launch
            applyScan(scan(settings()))
            if (sheets.top == null) showBanner("A file of ${game.title} is damaged.")
        }
    }

    private fun filesOf(g: GameEntry) = listOfNotNull(g.archivePath, g.dataPackPath).map(::File)

    /** Answers of [refusalOf] by path, size and time, so a rescan does not check every pack again. */
    private val refusals = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * For the library's display only: the host checks the pack again as it opens it. A trial build is there to look at the pages and to measure
     * them, so it shows the page of a file that it won't start, too.
     */
    private fun refusalOf(path: String?): String {
        val f = File(path ?: return "")
        if (BuildConfig.TRIAL) return ""
        return refusals.getOrPut("$path|${f.length()}|${f.lastModified()}") { NativePortBridge.packRefusal(f.path) }
    }

    /** What stops [game] from starting, as a message for the player, or null. */
    private fun startProblem(game: GameEntry): String? = notGenuine(game) ?: noRoom(game)

    private fun noRoom(game: GameEntry): String? {
        val missing = Fits.roomMissing(game.needsRoomMb * 1_048_576L, freeRoom()) { unpacked.bytes(game.id) }
        return if (missing > 0) "${game.title} has to unpack itself first. Free ${formatByteSize(missing)} on this device for it." else null
    }

    private fun freeRoom(): Long = runCatching { getApplication<Application>().noBackupFilesDir.usableSpace }.getOrDefault(Long.MAX_VALUE)

    /** Somebody changed the game or its data after they were made. As a message for the player, or null. */
    private fun notGenuine(game: GameEntry): String? {
        val why = game.archivePath?.let(NativePortBridge::packRefusal).orEmpty()
        if (why.isNotEmpty()) {
            val again = _uiState.value.updates.forGame(game.id)
            return "Not started: $why." + if (again == null) "" else if (again.part) " Its page has the original." else " Update it to get the original."
        }
        val data = game.ownData ?: return null
        return if (ANY_DATA || dataPins.fits(game.id, data)) null
        else if (game.requiresCopy.isNotBlank()) "Not started: your copy was changed after it was compared. Remove it, then add it again."
        else "Not started: its data isn't from this device. Add your disc image here, too."
    }

    private fun mergeStored(g: GameEntry, global: GameProfile): GameEntry {
        val s = profiles.load(g.id)
        val record = playStore.record(g.id)
        return g.copy(
            profile = ProfileStore.effective(global, s.overrides),
            isFavorite = s.favorite || g.isFavorite,
            playtimeMinutes = maxOf(s.playtimeMinutes, g.playtimeMinutes),
            lastPlayedEpochMs = maxOf(s.lastPlayedEpochMs, g.lastPlayedEpochMs),
            mods = ModHome.merge(g.id, s.mods, g.mods),
            play = record,
            achievements = g.achievements.with(record)
        ).let(ownArt::apply).let { it.copy(coverRatio = ArtBitmapCache.ratio(it.coverImagePath)) }
    }

    /**
     * The launcher left the screen (a game started, or another app). On a weak phone it gives its
     * pictures back, so the game gets the memory; they are read again on return.
     */
    fun onScreen(visible: Boolean) {
        people.screen(visible)
        val now = _uiState.value
        if (visible && now.loaded) maybeAutoCheckUpdates(now.settings)
        if (visible) shell.home.fetch() else shell.away()
        if (visible && installWhenAllowed) {
            installWhenAllowed = false
            if (LauncherInstaller.allowed(getApplication())) installLauncher()
        }
        val sleep = !visible && _uiState.value.tier == DeviceTier.LOW
        if (_uiState.value.asleep != sleep) _uiState.update { it.copy(asleep = sleep) }
        if (sleep) ArtBitmapCache.clear()
    }

    /** From Android whenever the battery changes while the launcher is open. */
    fun onBattery(percent: Int, charging: Boolean) = _uiState.update {
        val c = it.capabilities
        if (c.batteryPercent == percent && c.isCharging == charging) it
        else it.copy(capabilities = c.copy(batteryPercent = percent, isCharging = charging))
    }

    /** Android is short on memory. */
    fun onMemoryPressure(critical: Boolean) {
        if (critical) ArtBitmapCache.clear() else ArtBitmapCache.trim()
        shell.memoryShort()
    }

    private fun persist(g: GameEntry) {
        val overrides = g.profile.overrides.associateWith { ProfileStore.value(g.profile, it) }
        viewModelScope.launch(Dispatchers.IO) {
            profiles.save(g.id, StoredGame(overrides, g.isFavorite, g.playtimeMinutes, g.lastPlayedEpochMs, g.mods))
        }
    }

    /** onResume: battery and storage only (the GPU/CPU probe runs once per process), and what a game left. */
    fun refreshCapabilities() {
        viewModelScope.launch(Dispatchers.IO) {
            initJob?.join()
            val caps = HardwareCapabilityEngine.refresh(getApplication(), _uiState.value.capabilities)
            _uiState.update { it.copy(capabilities = caps, storageMissing = !storageGranted()) }
            measureUnpacked()
        }
        afterPlay()
    }

    /** Everywhere on this device, also what the launcher left where it was before. */
    /** Other folders count now. Only they are read again: nothing is searched for, and nothing moves. */
    private fun scanAgain() {
        viewModelScope.launch(Dispatchers.IO) { quietFolders.forget(); applyScan(scan(_uiState.value.settings)) }
    }

    /** The player searches: everything on the device counts, also what was left where it lies before. */
    fun rescanLibrary() {
        if (!storageGranted()) { emit(LauncherEvent.GrantStorage); return }
        sounds.playConfirm()
        viewModelScope.launch(Dispatchers.IO) {
            setProgressBanner("Looking for games")
            quietFolders.forget()
            applyScan(scan(_uiState.value.settings))
            elsewhere.walk()
            val look = arrivals.look(elsewhere.files(), asked = true)
            clearProgressBanner()
            val (sure, unsure) = look.found.partition { it.sure }
            val taken = sure.count { bring.arrive(it) }
            val games = _uiState.value.allGames.count { !it.remote && !it.soon && !it.isDemoEntry }
            val no = look.refused.firstOrNull { it.what != null } ?: look.refused.firstOrNull()
            when {
                unsure.isNotEmpty() -> { arrivals.leave(unsure.map { it.file }); bring.ask(unsure[0]) }
                taken > 1 -> showBanner("$taken games were added.")
                sure.isNotEmpty() -> {}   // it said so itself, or why not
                no?.what != null -> bring.refuse(look.refused.filter { it.what != null })
                no != null -> showBanner("${no.file.name} in ${bring.folderOf(no.file)}: ${no.why}")
                else -> showBanner(if (games > 0) "Nothing new. You have ${if (games == 1) "1 game" else "$games games"}." else "There are no .paradox files on this device yet.")
            }
        }
    }

    private val fileList by lazy { FileList(getApplication<Application>().contentResolver) }
    private val elsewhere by lazy {
        @Suppress("DEPRECATION") val own = Environment.getExternalStorageDirectory()
        Elsewhere({ listOfNotNull(own, _uiState.value.capabilities.externalSdPath?.let(::File)) }, fileList::packs, ::gameFolders, quietFolders)
    }
    private val arrivals by lazy { Arrivals(File(getApplication<Application>().noBackupFilesDir, "arrivals.txt"), elsewhere::arrived, bringer::pack) }
    private val around = FolderWatch { if (settings().takeArrivals && storageGranted()) elsewhere.files() else emptyList() }
    private fun gameFolders() = settings().let { s -> (s.contentPaths + s.extraContentPaths).map(::File) }

    /** What lies somewhere else on this device comes in by itself. */
    private suspend fun lookElsewhere() {
        while (true) {
            around.news()
            val files = elsewhere.files()
            around.reads(files)
            if (!settings().takeArrivals || !storageGranted()) continue
            while (_uiState.value.run { discBuild != null || updates.running != null } || runnerAlive()) delay(FolderWatch.SETTLED)
            arrivals.here(ownPacks(_uiState.value.allGames))
            val look = arrivals.look(files)
            for (f in look.found) {
                // A question waits until the player has time for it, and comes once.
                if (!f.sure) untilFree()
                if (!f.sure || !bring.arrive(f)) arrivals.leave(listOf(f.file))
                if (!f.sure) bring.ask(f)
            }
            // What would have come in, but can't: the player hears why, once. A file somebody still writes has no signature yet.
            val (fresh, no) = look.refused.filter { it.tell }.partition { it.fresh(System.currentTimeMillis()) }
            if (fresh.isNotEmpty()) viewModelScope.launch { delay(Arrivals.QUIET); around.again() }
            if (no.isNotEmpty()) {
                untilFree()
                arrivals.leave(no.map { it.file })
                no.filter { it.file.isFile }.ifEmpty { null }?.let { if (!getsOriginal(it)) bring.refuse(it) }
            }
        }
    }

    /**
     * One complete game that nobody signed: it can't be started, but the game in it is all that the original needs. So that one loads and uses
     * it, as small updates do by themselves. True: it is on its way.
     */
    private fun getsOriginal(no: List<Arrivals.Refused>): Boolean {
        val one = no.singleOrNull() ?: return false
        val game = one.what?.entry?.takeIf { it.whole } ?: return false
        val st = _uiState.value
        val offer = st.updates.forGame(game.id)?.takeIf { it.installed == null && it.entry.asks && it.downloadBytes <= AutoUpdate.MOST } ?: return false
        if ("signed" !in one.why || !st.settings.autoUpdateGames || !freeNetwork() || st.updates.running != null || st.discBuild != null) return false
        showBanner("${game.title} is on its way. It uses the game in ${one.file.name}.")
        startUpdate(offer.entry.id, one.file)
        return true
    }

    /** Until the player looks at the home screen and nothing is open over it. */
    private suspend fun untilFree() { while (layers.any || !shell.atHome || shell.start != null) delay(FolderWatch.SETTLED) }

    /** Every folder of the device, once the player has settled in: slowly, and not again for ten minutes. */
    private suspend fun walkElsewhere() {
        while (true) {
            delay(8_000)
            val since = SystemClock.elapsedRealtime() - walkedAt
            if (walkedAt != 0L && since < 600_000) delay(600_000 - since)
            if (settings().takeArrivals && storageGranted()) {
                val (thread, before) = Process.myTid().let { it to Process.getThreadPriority(it) }
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                try { elsewhere.walk(); quietFolders.save() } finally { Process.setThreadPriority(thread, before) }
            }
            walkedAt = SystemClock.elapsedRealtime()
        }
    }
    @Volatile private var walkedAt = 0L

    private fun ownPacks(games: List<GameEntry>) = games.filter { !it.remote }.flatMap { listOfNotNull(it.archivePath, it.dataPackPath) }.map(::File).filter { it.isFile }

    fun setTakeArrivals(on: Boolean) { updateSettings(settings().copy(takeArrivals = on)); around.again() }

    // ---- Game hub ----------------------------------------------------------------------------

    fun savesText(st: ParadoxUiState, g: GameEntry): String = if (g.cloudOff) "On this device" else CloudWords.short(st.cloud[g.id] ?: CloudState(CloudMark.NOTHING))

    /** How fast this game will run with its settings of now, or null when nobody knows. */
    fun expect(g: GameEntry): Expect? {
        val at = tunedOf(g)
        val t = tuner()
        val untouched = at.preset == null && at.own.isEmpty() && g.tuningPresets.isNotEmpty() &&
            t.predictedPreset(g)?.let { it.minGpu <= t.gpuScore && it.minCpu <= t.cpuScore } == true &&
            ProfileKeys.FPS !in g.profile.overrides && ProfileKeys.SCALE !in g.profile.overrides
        return Expect.of(g.play, paceKey(g), launchProfile(g).fpsCap, untouched)
    }

    /** A game's links from the signed feed (by its id, or its group's). */
    fun linksOf(st: ParadoxUiState, g: GameEntry): List<FeedLink> =
        st.updates.catalog?.entries?.firstOrNull { it.id == g.id }?.links
            ?: st.updates.catalog?.entries?.firstOrNull { g.group.isNotBlank() && it.group == g.group }?.links
            ?: emptyList()

    fun openLink(url: String) {
        if (!url.startsWith("https://")) return
        sounds.playConfirm()
        emit(LauncherEvent.OpenUrl(url))
    }

    /** Picks a version of a game: its page stands in the row from now on, and it is kept. */
    fun pickVersion(game: GameEntry) {
        sounds.playConfirm()
        if (game.group.isNotBlank()) prefs.edit().putString("variant:${game.group}", game.id).apply()
        _uiState.update {
            it.copy(filteredGames = applyFilterAndSort(it.allGames, it.activeFilter, it.activeSort, it.searchQuery))
        }
    }

    // ---- A game's options: More on its page, or its cover held ---------------------------------

    private val ownArt by lazy { OwnArt(getApplication<Application>().filesDir) }
    private val gameActions by lazy { LauncherGameActions(this, ownArt) }

    /** Small windows with a list. They lie over any screen and get the buttons. */
    val sheets by lazy { SheetController(sounds, layers, SystemClock::uptimeMillis) }

    /** [cover]: from its cover in All games, where the first button of its page can't be seen. */
    fun openMore(gameId: String, cover: Boolean = false) {
        refreshSaveInfo(gameId)
        gameActions.game(gameId)?.let(credits::want)   // for the number beside Mods
        sheets.open { moreSheet(gameId, gameActions, cover) }
    }

    fun artPicked(gameId: String, slot: ArtSlot, uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            if (ownArt.set(getApplication(), gameId, slot, uri)) { rescanQuietly(); showBanner("${slot.label} changed.") }
            else showBanner("That picture can't be read. Try another one.")
        }
    }

    fun clearArt(gameId: String) {
        viewModelScope.launch(Dispatchers.IO) { ownArt.clear(gameId); rescanQuietly() }
    }

    /** Reads the games again and says nothing about it. */
    private fun rescanQuietly() {
        val games = scan(settings())
        _uiState.update { withLibrary(it, games, it.updates.catalog) }
        skinQueue.look(games)
    }

    fun setTouchMode(touch: Boolean) {
        if (_uiState.value.touchMode != touch) _uiState.update { it.copy(touchMode = touch) }
    }

    // ---- What is new ------------------------------------------------------------------------

    fun news(st: ParadoxUiState): List<News> = UpdateNews.of(st.updates, installedVersion.first, installedVersion.second)

    fun openNews() {
        sounds.playConfirm()
        shell.news()
    }

    /** The window has shown everything there is now: it doesn't open by itself again for it. */
    fun newsSeen() {
        prefs.edit().putString("seen_news", UpdateNews.key(toShow(_uiState.value))).apply()
        _uiState.update { it.copy(newsWaiting = false) }
    }

    /** After a check, and at the start: is there something the player has not been shown? */
    private fun lookForNews() = _uiState.update { st ->
        val news = toShow(st)
        st.copy(newsWaiting = news.isNotEmpty() && st.updates.running == null && prefs.getString("seen_news", null) != UpdateNews.key(news))
    }

    /** What loads by itself, or was tried, opens no window. The number beside Settings still counts it. */
    private fun toShow(st: ParadoxUiState): List<News> {
        val quietly = byItself(st) + quiet
        return news(st).filter { it.id !in quietly }
    }

    /** What [updateAll] still has to do. The launcher goes last: installing it closes the app. */
    private var updatesLeft: List<String>
        get() = _uiState.value.updates.waiting
        set(ids) = _uiState.update { it.copy(updates = it.updates.copy(waiting = ids)) }

    /** Keeps why [id] didn't work, or forgets it. A pause is no trouble. */
    private fun troubled(id: String, e: Throwable?) = _uiState.update {
        val t = it.updates.troubles
        it.copy(updates = it.updates.copy(troubles = if (e == null || e is UpdateCancelled) t - id else t + (id to Trouble.why(e))))
    }

    // ---- Updates that load by themselves (the kit's docs/UPDATES.md) -----------------------------------

    /** Began by itself: it says when it is done, and nothing when it didn't work. */
    private val quiet: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Paused by hand. They wait until somebody picks them again. */
    private var stoppedUpdates: Set<String>
        get() = prefs.getStringSet("stopped_updates", null).orEmpty()
        set(marks) = prefs.edit().putStringSet("stopped_updates", marks).apply()

    /** Loading costs nothing here: Wi-Fi or a cable, and nobody marked it as limited. Without any network: no. */
    private fun freeNetwork(): Boolean =
        runCatching { getApplication<Application>().getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == false }.getOrDefault(false)

    private fun byItself(st: ParadoxUiState): List<String> = if (st.settings.autoUpdateGames && freeNetwork()) AutoUpdate.of(st.updates, stoppedUpdates) else emptyList()

    /** Small updates of installed games, while nothing else is going on. */
    private fun updateQuietly() {
        val st = _uiState.value
        if (!inFront || st.updates.running != null || st.updates.waiting.isNotEmpty() || st.discBuild != null || !storageGranted() || runnerAlive()) return
        val ids = byItself(st).ifEmpty { return }
        quiet += ids
        updatesLeft = ids
        nextUpdate()
    }

    fun setAutoUpdateGames(on: Boolean) {
        updateSettings(settings().copy(autoUpdateGames = on))
        if (on) updateQuietly()
    }

    /** Loads these, one after the other. What loads already goes on, and the rest waits for its turn. */
    fun load(ids: List<String>) {
        quiet -= ids.toSet()
        stoppedUpdates = stoppedUpdates.filterTo(HashSet()) { it.substringBeforeLast(' ') !in ids }
        _uiState.update { it.copy(updates = it.updates.copy(troubles = it.updates.troubles - ids.toSet())) }
        val u = _uiState.value.updates
        updatesLeft = (u.waiting + ids.filter { it != u.running }).distinct()
        if (u.running == null) nextUpdate()
    }

    /** This one was stopped for good: nothing of it stays. */
    @Volatile private var dropped: String? = null

    /**
     * A game that was on its way here isn't wanted any more: out of the line, and what has arrived of it is deleted. Nothing that is installed
     * is touched, and the others in the line go on.
     */
    fun dropDownload(id: String) {
        val u = _uiState.value.updates
        val offer = u.forGame(id)?.takeIf { it.installed == null } ?: return
        if (u.running == id) { dropped = id; return cancelUpdate() }
        _uiState.update { it.copy(updates = it.updates.run { copy(waiting = waiting - id, resumable = resumable - id, troubles = troubles - id) }) }
        viewModelScope.launch(Dispatchers.IO) { updater.resumeTarget(offer.entry)?.let { updater.discard(offer.entry, it) } }
    }

    /** Stops what loads, and everything that waits. What is here already stays. */
    fun pauseLoading() {
        val u = _uiState.value.updates
        stoppedUpdates = stoppedUpdates + (listOfNotNull(u.running) + u.waiting).mapNotNull { u.forGame(it) }.map(AutoUpdate::mark)
        updatesLeft = emptyList()
        cancelUpdate()
    }

    private fun nextUpdate() {
        // The rest of the news had to wait for what loaded by itself.
        val id = updatesLeft.firstOrNull() ?: return if (quiet.isNotEmpty()) lookForNews() else Unit
        updatesLeft = updatesLeft.drop(1)
        val u = _uiState.value.updates
        when {
            id == u.launcher?.entry?.id -> startLauncherUpdate()
            u.forGame(id) != null -> startUpdate(id)
            else -> nextUpdate()
        }
    }

    /** One update ended. One that went wrong does not hold up the others; a pause stops them all. */
    private fun updateEnded(stopped: Boolean) {
        if (stopped) { if (!pausedForPlay) updatesLeft = emptyList(); return }
        viewModelScope.launch {
            nextUpdate()
        }
    }

    // ---- Input (positional key codes, after the Confirm swap) ------------------------------

    /** Who gets the buttons: the keyboard, as long as it is open. */
    val layers = Layers()

    val keyboard by lazy {
        val store = getApplication<Application>().getSharedPreferences("keyboard", Context.MODE_PRIVATE)
        KeyboardController(sounds, PrefsKeyboardMemory(store, "launcher")).also { k -> k.onClose = { layers.close(k) } }
    }

    /** Opens the keyboard. [result] gets the text, or null when it was cancelled. */
    fun ask(request: TextRequest, result: (String?) -> Unit) {
        keyboard.ask(request, _uiState.value.touchMode, result)
        layers.open(keyboard)
    }

    // ---- Game actions ------------------------------------------------------------------------

    fun toggleMod(gameId: String, modId: String) {
        val mod = _uiState.value.allGames.firstOrNull { it.id == gameId }?.mods?.firstOrNull { it.id == modId } ?: return
        if (mod.isGlyphPack) { sounds.play(Sfx.NO); showBanner("Glyph packs follow your controller, so they turn on by themselves."); return }
        sounds.playToggle(!mod.enabled)
        updateGame(gameId) { g -> g.copy(mods = g.mods.map { if (it.id == modId) it.copy(enabled = !it.enabled) else it }) }
    }

    fun moveModUp(gameId: String, modId: String) {
        updateGame(gameId) { game ->
            val i = game.mods.indexOfFirst { it.id == modId }
            if (i <= 0) game else {
                val m = game.mods.toMutableList(); val x = m.removeAt(i); m.add(i - 1, x); game.copy(mods = m)
            }
        }
    }

    fun moveModDown(gameId: String, modId: String) {
        updateGame(gameId) { game ->
            val i = game.mods.indexOfFirst { it.id == modId }
            if (i < 0 || i >= game.mods.lastIndex) game else {
                val m = game.mods.toMutableList(); val x = m.removeAt(i); m.add(i + 1, x); game.copy(mods = m)
            }
        }
    }

    /** Deletes a mod's file. Whoever calls this has asked twice. */
    fun removeModNow(gameId: String, modId: String) {
        val mod = _uiState.value.allGames.firstOrNull { it.id == gameId }?.mods?.firstOrNull { it.id == modId && !it.isGlyphPack } ?: return
        viewModelScope.launch(Dispatchers.IO) {
            File(mod.path).delete()
            updateGame(gameId) { g -> g.copy(mods = g.mods.filterNot { it.id == modId }) }
            showBanner("Removed ${mod.name}.")
        }
    }

    fun disableAllMods(gameId: String) {
        updateGame(gameId) { it.copy(mods = it.mods.map { m -> m.copy(enabled = false) }) }
        showBanner("Every mod is off for this game.")
    }

    // ---- A game's settings (the rules are in GameTuner) --------------------------------------

    fun tuner(st: ParadoxUiState = _uiState.value) =
        GameTuner(st.settings.globalProfile, deviceContext(st), deviceProfile.gpuScore, deviceProfile.cpuScore)

    fun tuneContext(st: ParadoxUiState = _uiState.value) = TuneContext(deviceContext(st), st.drivers, st.settings.glyphStyle)

    fun tunedOf(game: GameEntry) = Tuned(game.profile, presetPick(game.id), quickPick(game.id))

    /** Applies one change to a game's settings and keeps it. */
    fun tune(gameId: String, change: Tune) {
        val st = _uiState.value
        val game = st.allGames.firstOrNull { it.id == gameId } ?: return
        val before = tunedOf(game)
        val after = tuner(st).apply(game, before, change)
        keepTuned(game, before, after)
        if (change == Tune.ResetAll) showBanner("${game.title}: every setting is back to its default.")
    }

    private fun updateGame(gameId: String, transform: (GameEntry) -> GameEntry) {
        var changed: GameEntry? = null
        _uiState.update { st ->
            val all = st.allGames.map { g -> if (g.id == gameId) transform(g).also { changed = it } else g }
            st.copy(allGames = all, filteredGames = applyFilterAndSort(all, st.activeFilter, st.activeSort, st.searchQuery, keep = st.filteredGames))
        }
        changed?.let { persist(it) }
    }

    /**
     * A tool on the PC: `am start -a com.paradox.action.OPEN_GAME --es game_id <id> [--ez launch true]`.
     * Rescans first (the pack may have just been pushed), then opens the game's page or starts it.
     * Ignored unless Settings → Advanced → Developer bridge is on.
     */
    fun openFromBridge(gameId: String, launchNow: Boolean) {
        viewModelScope.launch {
            initJob?.join()
            if (!_uiState.value.settings.developerBridge) {
                showBanner("Your PC asked to open $gameId. Turn on Settings → Advanced → Developer bridge to allow it.")
                return@launch
            }
            val games = withContext(Dispatchers.IO) { scan(_uiState.value.settings) }
            _uiState.update { st ->
                val filtered = applyFilterAndSort(games, st.activeFilter, st.activeSort, st.searchQuery)
                st.copy(
                    allGames = games,
                    filteredGames = filtered
                )
            }
            val game = games.firstOrNull { it.id == gameId }
            withContext(Dispatchers.Main) {
                when {
                    game == null -> showBanner("No game with id $gameId in the library folders.")
                    launchNow -> launch(game, false)
                    else -> shell.go(gameId)
                }
            }
        }
    }

    /** A download paused because a game started; it resumes when the game ends. */
    @Volatile private var resumeAfterPlay: String? = null
    @Volatile private var pausedForPlay = false

    /** The device has less memory than the game was made for. Asked once: it is their device, and it may well work. */
    internal fun tooSmall(game: GameEntry, then: () -> Unit): Boolean {
        val has = _uiState.value.capabilities.totalRamGb
        if (Fits.memory(game.needsMemoryGb, has) || prefs.getBoolean("small:${game.id}", false)) return false
        sheets.open {
            Sheet("${game.title} wants more memory", "It was made for devices with ${game.needsMemoryGb}\u00a0GB. This one has ${Fits.named(has)}\u00a0GB, so the game may close by itself, most of all while it loads.", listOf(
                SheetRow("no", "Not now") {},
                SheetRow("yes", "Play anyway", "You won't be asked again.") { prefs.edit().putBoolean("small:${game.id}", true).apply(); then() }), guardMs = MultiplayerController.GUARD_MS, question = true)
        }
        return true
    }

    /** [chosen]: they were asked already which save they go on with. */
    fun launch(game: GameEntry, withoutMods: Boolean, visit: String = "", chosen: Boolean = false) {
        if (game.soon) return
        if (game.remote) { load(listOf(game.id)); return }
        if (game.archiveOnly) {
            showBanner("This file holds only the game's data, so it can't be started.")
            return
        }
        _uiState.value.discBuild?.takeIf { it.gameId == game.id }?.let { sounds.play(Sfx.NO); showBanner("${it.what}. ${game.title} can be played in a moment."); return }
        if (game.needsCopy && game.refusal.isBlank()) { addDisc(game); return }
        startProblem(game)?.let { sounds.play(Sfx.NO); showBanner(it); return }
        if (game.needsDisc) { addDisc(game); return }
        if (tooSmall(game) { launch(game, withoutMods, visit, chosen) }) return
        // Two devices went on without each other: the player says which save counts, before the game writes a third one.
        if (!chosen && saves.asks(game.id)) { saves.ask(game.id) { launch(game, withoutMods, visit, true) }; return }
        // Joining is a new start, also when it was picked in the menu over a game that ran on.
        if (visit.isNotEmpty()) _uiState.value.updates.behind(game.id)?.let { sounds.play(Sfx.NO); showBanner("Update ${it.title} first. Then you can join @$visit."); return }
        if (!withoutMods) {
            val refused = game.activeMods.filter { NativePortBridge.packRefusal(it.path).isNotEmpty() }
            if (refused.isNotEmpty()) showBanner("Left out, not signed by the publisher: ${refused.joinToString { it.name }}.")
        }
        skinQueue.hold()
        // Downloads stop while a game runs (disk, CPU and network stay the game's): resumed after.
        _uiState.value.updates.running?.let { id ->
            if (resumeAfterPlay == null) resumeAfterPlay = id
            pausedForPlay = true
            cancelUpdate()
        }
        prefs.edit().putString("last_started", game.id).apply()
        shell.goes(game)
        viewModelScope.launch(Dispatchers.IO) {
            // What was played on another device since then comes first.
            if (chosen) saves.cloud.go(game.id) else if (saves.cloud.before(game.id) != com.paradox.launcher.saves.CloudReady.GO) {
                skinQueue.go()
                withContext(Dispatchers.Main) { shell.stays(); saves.ask(game.id) { launch(game, withoutMods, visit, true) } }
                return@launch
            }
            // A reinstall (or cleared data) left no saves here: bring back the newest backup first.
            val restored = runCatching { saveVault().restoreIfMissing(game.id) }
                .onFailure { Log.w("Paradox", "restoreIfMissing failed for ${game.id}", it) }
                .getOrNull()
            withContext(Dispatchers.Main) {
                if (restored != null) showBanner("Restored your ${game.title} saves from ${backupTime(restored.time)}.")
                _events.value = LauncherEvent.Launch(game, withoutMods, visit)
            }
        }
    }

    // ---- What a session leaves behind --------------------------------------------------------

    private val playStore by lazy { PlayStore(getApplication<Application>().filesDir) }

    /** Names a measurement: everything that changes how fast the game runs. */
    fun paceKey(game: GameEntry, driver: GpuDriverEntry = resolveDriver(game)): String {
        val p = launchProfile(game)
        return PlayStore.paceKey(driver.id, driver.version, p.fpsCap, p.resolutionScale, p.powerMode, launchTweaks(game).toSortedMap())
    }

    /** Right before a start: leaves the game's process what it needs. Returns the session's name. */
    fun beginPlay(game: GameEntry, driver: GpuDriverEntry, plain: Boolean): Long {
        val at = System.currentTimeMillis()
        val st = _uiState.value
        val menu = MenuStart(tuner(st), tuneContext(st), resolvedGlobalDriver(st).name, st.allGames, plain)
        runCatching {
            playStore.begin(game.id, at, game.build.ifBlank { game.version }, paceKey(game, driver), tunedOf(game),
                JSONObject().put("achievements", PlaySession.toJson(game.achievements)).put("menu", menu.toJson()).put("driver", driver.id))
        }.onFailure { Log.w("Paradox", "No play log for ${game.id}", it) }
        return at
    }

    /** Takes in what the games wrote. Safe to call at any time, also while one runs. */
    private fun collectPlay(alive: Boolean) {
        if (!playStore.files.anyLogs) return
        for (game in _uiState.value.allGames) {
            if (playStore.files.logs(game.id).isEmpty()) continue
            val news = playStore.collect(game.id, alive)
            val record = playStore.record(game.id)
            updateGame(game.id) {
                it.copy(playtimeMinutes = it.playtimeMinutes + news.minutes, lastPlayedEpochMs = maxOf(it.lastPlayedEpochMs, news.playedAt), play = record, achievements = it.achievements.with(record))
            }
            news.changes.forEach { tune(game.id, it) }
            news.next?.let { next = it }
            news.over?.let { numbers.played(game, it) }
        }
    }

    /** What the player chose in the menu over the last game: start it again, or go to a friend's. */
    @Volatile private var next: PlayEvent.Next? = null

    private suspend fun startNext() {
        val n = next ?: return
        next = null
        // Something old, from a day the launcher was closed: the player is long doing something else.
        if (System.currentTimeMillis() - n.at > 60_000) return
        // The saves are copied first, so the copy never catches a game that is writing.
        backupJob?.join()
        withContext(Dispatchers.Main) {
            _uiState.value.allGames.firstOrNull { it.id == n.game }?.let { launch(it, n.plain, n.visit) } ?: showBanner("That game is not on this device.")
        }
    }

    private var playJob: Job? = null
    @Volatile private var backupJob: Job? = null

    /**
     * Back from a game: its process may still be ending, and writes until the last moment.
     * Reads what is there at once, and the rest when it is gone.
     */
    fun afterPlay() {
        playJob?.cancel()
        playJob = viewModelScope.launch(Dispatchers.IO) {
            initJob?.join()
            var alive = driverManager.runnerAlive()
            collectPlay(alive)
            var waited = 0
            while (alive && waited < 6_000) { delay(250); waited += 250; alive = driverManager.runnerAlive() }
            if (waited > 0) collectPlay(alive)
            if (!alive) {
                crashGuard()
                if (next == null) { skinQueue.go(); updateQuietly() } else startNext()
            }
        }
    }

    /** The last start ended before its first picture: go back to what worked, say so, and offer the next try. */
    private fun crashGuard() {
        val end = driverManager.consumeBootCrash() ?: return
        if (end.report) sendDebugReport()
        val game = _uiState.value.allGames.firstOrNull { it.id == end.game } ?: return
        if (end.seen) { if (!end.told && !end.order) goneWhilePlaying(game, end); return }
        val good = game.play.good?.over(_uiState.value.settings.globalProfile)
        val now = tunedOf(game)
        val mods = game.activeMods.size
        // Said on the game's own page, and then left in order. When the process died with that page, nobody could read it.
        val start = end.words.takeIf { it.isNotBlank() }?.let(StartProblem::of)
        val ended = if (end.order) EarlyEnd(EarlyEnd.Kind.ITSELF) else DebugLog.gameEnd(getApplication(), end.at)
        val told = end.told && (end.order || ended.kind != EarlyEnd.Kind.CRASH)
        val how = if (start?.memory == true) EarlyEnd(EarlyEnd.Kind.MEMORY) else if (told) EarlyEnd(EarlyEnd.Kind.UNKNOWN) else ended
        val they = how.kind == EarlyEnd.Kind.PLAYER   // closed by the player: only what it may have hung on goes back
        val exact = exactly(game, end)   // with what it ran with, before anything goes back
        if (!they && !(how.kind == EarlyEnd.Kind.MEMORY && how.sure)) readFiles(game)
        val less = usesLess(game, how)
        val said = if (start != null && end.words.startsWith("Not started:") && start.memory.not()) start.text else how.text(game.needsMemoryGb, _uiState.value.capabilities.totalRamGb, less = less)
        val why = when {
            mods > 0 && !they -> "$said ${if (mods == 1) "A mod was on." else "$mods mods were on."}"
            good != null && !sameTuning(good, now) -> {
                keepTuned(game, now, good)
                "$said Its settings are back to the last ones that worked."
            }
            end.driver != "stock_vulkan" && how.ofTheGame && !(they && good != null) -> {
                tune(game.id, Tune.Set(ProfileKeys.DRIVER, "stock_vulkan"))
                "The graphics driver you chose could not start it on this phone, so it is back on the system driver."
            }
            told || they -> return
            else -> said
        }
        viewModelScope.launch(Dispatchers.Main) { sheets.open { early(game, why, mods > 0, exact) } }
    }

    private fun exactly(game: GameEntry, end: BootCrash): List<String> {
        val t = launchTweaks(game)
        val by = (tuner().activePreset(game, tunedOf(game))?.label ?: "no preset") + tunedOf(game).own.entries.joinToString("") { ", ${it.key} ${it.value}" } + (t["memory_ends"]?.let { ", less memory $it" } ?: "")
        return Exact.of(getApplication(), game, end, by).also { prefs.edit().putString("last_end", it.joinToString(" / ")).apply() }
    }

    /** The memory ran out, and this game can do with less: it is told so from now on ([launchTweaks]). True when that still changes something. */
    private fun usesLess(game: GameEntry, how: EarlyEnd): Boolean {
        val before = prefs.getInt("memory_ends:${game.id}", 0)
        if (!game.lessMemory || how.kind != EarlyEnd.Kind.MEMORY || before >= 2) return false
        prefs.edit().putInt("memory_ends:${game.id}", before + 1).apply()
        return true
    }

    /**
     * Somebody played, and then the game was gone. Only what Android wrote down is said: whoever left or closed it themselves hears nothing,
     * and neither does anybody when nobody knows (a phone that went off).
     */
    private fun goneWhilePlaying(game: GameEntry, end: BootCrash) {
        val how = DebugLog.gameEnd(getApplication(), end.at, JUST_NOW)
        if (!how.news) return
        if (end.away && (how.kind == EarlyEnd.Kind.MEMORY || how.kind == EarlyEnd.Kind.CLOSED)) { showBanner("Android closed ${game.title} while you were in another app."); return }
        if (!(how.kind == EarlyEnd.Kind.MEMORY && how.sure)) readFiles(game)
        val mods = game.activeMods.size
        val exact = exactly(game, end)
        val less = usesLess(game, how)
        val said = how.text(game.needsMemoryGb, _uiState.value.capabilities.totalRamGb, playing = true, less = less) + if (mods == 0) "" else if (mods == 1) " A mod was on." else " $mods mods were on."
        viewModelScope.launch(Dispatchers.Main) { sheets.open { early(game, said, mods > 0, exact, playing = true) } }
    }

    /** While it is open, its files are read ([readFiles]). When one is damaged, that is the reason, and the first button helps with it. */
    private fun early(game: GameEntry, why: String, plain: Boolean, exact: List<String>, playing: Boolean = false): Sheet {
        val now = _uiState.value.allGames.firstOrNull { it.id == game.id } ?: game
        val (said, first) = when {
            now.broken == Broken.GAME -> "A part of its file is damaged. Your saves stay." to
                _uiState.value.updates.forGame(now.id)?.let { SheetRow("again", if (it.part) "Get the original" else "Get it again",
                    formatByteSize(it.downloadBytes) + if (it.part) ". It uses the game in this file." else "") { startUpdate(now.id) } }
            now.broken == Broken.DATA && now.needsCopy -> "A part of your own file is damaged. Copy it onto this device again. Your saves stay." to
                SheetRow("again", "Choose the file") { emit(LauncherEvent.PickDisc(now.id)) }
            now.broken == Broken.DATA -> "A part of its data is damaged. It is made from your disc image once more. Your saves stay." to SheetRow("again", "Add disc") { addDisc(now) }
            else -> why to SheetRow("again", if (plain) "Play without mods" else "Play again") { launch(now, plain) }
        }
        return Sheet("${game.title} closed ${if (playing) "by itself" else "too early"}", said, listOfNotNull(
            first,
            SheetRow("report", "Report the problem", "Puts what happened into one file you can share.") { sendDebugReport() },
            SheetRow("copy", "Copy the details", "For whoever helps you.", stays = true) {
                getApplication<Application>().getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Paradox", exact.joinToString("\n")))
                showBanner("Copied")
            },
            SheetRow("back", "Back") {}
        ), guardMs = MultiplayerController.GUARD_MS, question = true, exact = exact)
    }

    /** The name of a launcher preset changes nothing by itself. */
    private fun sameTuning(a: Tuned, b: Tuned) = a.profile == b.profile && a.preset == b.preset

    private fun keepTuned(game: GameEntry, before: Tuned, after: Tuned) {
        if (after.preset != before.preset) setPresetPick(game.id, after.preset)
        if (after.quick != before.quick) rememberQuick(game.id, after.quick)
        if (after.profile != before.profile) updateGame(game.id) { it.copy(profile = after.profile) }
    }

    fun attachMod(gameId: String, mod: ModEntry, asked: String = gameId) {
        updateGame(gameId) { g -> g.copy(mods = listOf(mod) + g.mods.filterNot { it.id == mod.id }) }
        val game = _uiState.value.allGames.firstOrNull { it.id == gameId }?.title.orEmpty()
        showBanner(if (asked == gameId) "Imported ${mod.name}. It sits at the top of the mod list." else "${mod.name} is a mod for $game, so it was added there.")
    }

    // ---- Controllers ------------------------------------------------------------------------

    /** Pads whose firmware is known to swap by label (Retroid in its default mode), seen this session. */
    private val detectedSwapped = HashSet<String>()

    /** Check results first; detection only fills in pads nobody checked. */
    private fun swappedPads(store: ControllerStore): Set<String> =
        store.swappedDescriptors() + detectedSwapped.filter { store.get(it) == null }

    /** Descriptors whose A/B/X/Y swap is settled by a check, so the runner never re-detects them. */
    fun checkedPads(): Set<String> = ControllerStore(getApplication()).descriptors()

    /** A controller seen before the settings were there: loading them would undo what it changed. Main thread only. */
    private var earlyPad: (() -> Unit)? = null

    /** The controller in use changed; with Auto on, prompts switch to its labels. [guest]: not player 1's, so nothing is said about it. */
    fun onControllerUsed(
        name: String, style: ButtonGlyphStyle, confirmed: Boolean, descriptor: String? = null, osSwapped: Boolean = false, shapes: Boolean = false, guest: Boolean = false
    ) {
        val st = _uiState.value
        if (!st.loaded) { earlyPad = { onControllerUsed(name, style, confirmed, descriptor, osSwapped, shapes, guest) }; return }
        // Said only when the player changes controllers, not about the one that was there at the start.
        val changedPad = st.controllerName != null && st.controllerName != name
        val store = ControllerStore(getApplication())
        val saved = descriptor?.let { store.get(it)?.style }
        if (descriptor != null) { if (osSwapped) detectedSwapped += descriptor else detectedSwapped -= descriptor }
        // A saved choice (or check result) beats a cached guess.
        val effective = saved ?: style
        _uiState.update {
            it.copy(
                controllerName = name, controllerConfirmed = confirmed || saved != null, controllerDescriptor = descriptor,
                controllerSaved = saved, osSwappedPads = swappedPads(store), padShapes = shapes
            )
        }
        if (st.settings.glyphAuto && st.settings.glyphStyle != effective) {
            _uiState.update { it.copy(settings = it.settings.copy(glyphStyle = effective)) }
            if (changedPad && !guest) showBanner("${effective.label} controller: button prompts switched.")
        }
    }

    /** First press from a pad nobody identified (guess or device table): offer the check once. */
    fun offerControllerCheck(descriptor: String, name: String, guess: ButtonGlyphStyle) {
        val store = ControllerStore(getApplication())
        if (store.get(descriptor) != null || store.wasSkipped(descriptor)) return
        openControllerCheck(descriptor, name, guess)
    }

    /** Settings › Controls › Controller check, for the pad used last. */
    fun startControllerCheck() {
        val st = _uiState.value
        val desc = st.controllerDescriptor ?: run { showBanner("Press a button on the controller first."); return }
        openControllerCheck(desc, st.controllerName ?: "Controller", st.controllerSaved ?: st.settings.glyphStyle)
    }

    private fun openControllerCheck(descriptor: String, name: String, style: ButtonGlyphStyle) {
        if (_uiState.value.controllerCheck != null) return
        val pick = ButtonGlyphStyle.entries.indexOf(style).coerceAtLeast(0)
        _uiState.update { it.copy(controllerCheck = ControllerCheckState(descriptor, name, pick)) }
    }

    fun checkPick(delta: Int) {
        val c = _uiState.value.controllerCheck ?: return
        if (c.done) return closeControllerCheck()
        val n = ButtonGlyphStyle.entries.size
        sounds.playNavigate()
        _uiState.update { it.copy(controllerCheck = c.copy(pick = ((c.pick + delta) % n + n) % n, hint = null)) }
    }

    fun checkPickAt(index: Int) {
        val c = _uiState.value.controllerCheck ?: return
        if (c.done) return
        sounds.playNavigate()
        _uiState.update { it.copy(controllerCheck = c.copy(pick = index.coerceIn(0, ButtonGlyphStyle.entries.lastIndex), hint = null)) }
    }

    /** The press after picking a picture: A/B decides whether the system swaps; X/Y gets a hint. */
    fun checkPress(keyCode: Int) {
        val c = _uiState.value.controllerCheck ?: return
        if (c.done) return closeControllerCheck()
        val swapped = ControllerCheck.osSwapped(c.style, keyCode)
        if (swapped == null) {
            sounds.play(Sfx.NO)
            _uiState.update { it.copy(controllerCheck = c.copy(hint = "That was another one. Press the button shown above.")) }
            return
        }
        val store = ControllerStore(getApplication())
        store.put(c.descriptor, ControllerStore.Entry(c.style, swapped))
        sounds.playConfirm()
        _uiState.update {
            val current = it.controllerDescriptor == c.descriptor
            it.copy(
                controllerCheck = c.copy(osSwapped = swapped, hint = null),
                controllerSaved = if (current) c.style else it.controllerSaved,
                controllerConfirmed = if (current) true else it.controllerConfirmed,
                osSwappedPads = swappedPads(store),
                settings = if (current && it.settings.glyphAuto) it.settings.copy(glyphStyle = c.style) else it.settings
            )
        }
        viewModelScope.launch {
            delay(1800)
            if (_uiState.value.controllerCheck?.let { it.descriptor == c.descriptor && it.done } == true) closeControllerCheck()
        }
    }

    /** Select / − / Back: skipped checks are remembered so they aren't offered again. */
    fun skipControllerCheck() {
        val c = _uiState.value.controllerCheck ?: return
        if (c.done) return closeControllerCheck()
        ControllerStore(getApplication()).markSkipped(c.descriptor)
        closeControllerCheck()
        showBanner("Skipped. The settings have it again, under Controls.")
    }

    fun closeControllerCheck() {
        _uiState.update { it.copy(controllerCheck = null) }
    }

    /** "This controller is…" — saved per InputDevice.descriptor; null goes back to detection. */
    fun setControllerLabels(style: ButtonGlyphStyle?) {
        val st = _uiState.value
        val desc = st.controllerDescriptor ?: run { showBanner("Press a button on the controller first."); return }
        val store = ControllerStore(getApplication())
        // Keep what the controller check found about the system's A/B swap.
        if (style == null) store.clear(desc) else store.put(desc, ControllerStore.Entry(style, store.get(desc)?.osSwapped ?: false))
        _uiState.update { it.copy(osSwappedPads = swappedPads(store)) }
        val effective = style ?: run {
            val dev = android.view.InputDevice.getDeviceIds().asSequence()
                .mapNotNull { android.view.InputDevice.getDevice(it) }.firstOrNull { it.descriptor == desc }
            dev?.let { ControllerDetector.detect(getApplication(), it).style } ?: st.settings.glyphStyle
        }
        _uiState.update {
            it.copy(
                controllerSaved = style,
                controllerConfirmed = true,
                settings = if (it.settings.glyphAuto) it.settings.copy(glyphStyle = effective) else it.settings
            )
        }
    }

    /** Button labels row: per pad when one is known, otherwise a global force (null = Auto). */
    fun setButtonLabels(style: ButtonGlyphStyle?) {
        val st = _uiState.value
        if (st.controllerDescriptor != null) {
            if (!st.settings.glyphAuto || st.settings.globalProfile.buttonLayout != null) {
                updateSettings(st.settings.copy(glyphAuto = true, globalProfile = st.settings.globalProfile.copy(buttonLayout = null)))
            }
            setControllerLabels(style)
        } else {
            updateSettings(
                st.settings.copy(
                    glyphAuto = style == null,
                    glyphStyle = style ?: st.settings.glyphStyle,
                    globalProfile = st.settings.globalProfile.copy(buttonLayout = style)
                )
            )
        }
    }

    // ---- Global settings ----------------------------------------------------------------------

    /** A global default from the catalog. Driver and Confirm also live on LauncherSettings. */
    fun setGlobalValue(key: String, value: Any?) {
        val s = _uiState.value.settings
        val gp = ProfileStore.apply(s.globalProfile, key, value)
        updateSettings(
            when (key) {
                ProfileKeys.DRIVER -> s.copy(globalDriverId = value as? String ?: s.globalDriverId)
                ProfileKeys.CONFIRM -> s.copy(
                    confirmButton = runCatching { ConfirmButton.valueOf(value as String) }.getOrDefault(s.confirmButton),
                    globalProfile = gp
                )
                else -> s.copy(globalProfile = gp)
            }
        )
    }

    private val unpacked by lazy { Unpacked(getApplication<Application>()) }
    private fun measureUnpacked() { val n = unpacked.bytes(); _uiState.update { it.copy(unpacked = n) } }

    fun clearUnpacked() {
        viewModelScope.launch(Dispatchers.IO) {
            if (runnerAlive()) return@launch showBanner("Close the game first.")
            unpacked.clear()
            measureUnpacked()
            _uiState.update { it.copy(capabilities = HardwareCapabilityEngine.refresh(getApplication(), it.capabilities)) }
            showBanner("Done. Your games and saves stay.")
        }
    }

    fun clearAllShaderCaches() {
        viewModelScope.launch(Dispatchers.IO) {
            File(getApplication<Application>().cacheDir, "shaders").deleteRecursively()
            showBanner("Graphics cache cleared for every game.")
        }
    }

    fun setFilter(filter: LibraryFilter) {
        _uiState.update { st ->
            st.copy(activeFilter = filter, filteredGames = applyFilterAndSort(st.allGames, filter, st.activeSort, st.searchQuery))
        }
        persistFilters()
    }

    fun clearFilterAndSearch() {
        _uiState.update { st ->
            st.copy(
                activeFilter = LibraryFilter.ALL,
                searchQuery = "",
                filteredGames = applyFilterAndSort(st.allGames, LibraryFilter.ALL, st.activeSort, "")
            )
        }
        persistFilters()
    }

    fun setSort(sort: LibrarySort) {
        _uiState.update { st ->
            st.copy(activeSort = sort, filteredGames = applyFilterAndSort(st.allGames, st.activeFilter, sort, st.searchQuery))
        }
        persistFilters()
    }

    fun setSearchQuery(query: String) {
        val q = query.trim()
        _uiState.update { st ->
            st.copy(searchQuery = q, filteredGames = applyFilterAndSort(st.allGames, st.activeFilter, st.activeSort, q))
        }
    }

    fun editSearch() {
        ask(TextRequest("Search", _uiState.value.searchQuery, max = 60, hint = "Title or developer", done = "Search")) { if (it != null) setSearchQuery(it) }
    }

    private fun persistFilters() {
        val st = _uiState.value
        prefs.edit().putString("filter", st.activeFilter.name).putString("sort", st.activeSort.name).apply()
    }

    fun updateSettings(newSettings: LauncherSettings) {
        val old = _uiState.value.settings
        saveSettings(newSettings)
        _uiState.update { st ->
            // A new global default reaches every game that inherits it.
            if (old.globalProfile != newSettings.globalProfile) {
                val all = st.allGames.map { g ->
                    val stored = g.profile.overrides.associateWith { ProfileStore.value(g.profile, it) }
                    g.copy(profile = ProfileStore.effective(newSettings.globalProfile, stored))
                }
                st.copy(settings = newSettings, allGames = all,
                    filteredGames = applyFilterAndSort(all, st.activeFilter, st.activeSort, st.searchQuery, keep = st.filteredGames))
            } else st.copy(settings = newSettings)
        }
        if (old.deviceClass != newSettings.deviceClass) configureArt(_uiState.value.tier)
        if (old.showDemoEntries != newSettings.showDemoEntries || old.extraContentPaths != newSettings.extraContentPaths) scanAgain()
    }

    fun toggleFavorite(gameId: String) {
        val on = _uiState.value.allGames.firstOrNull { it.id == gameId }?.isFavorite != true
        if (on) sounds.play(Sfx.STAR) else sounds.playToggle(false)
        updateGame(gameId) { it.copy(isFavorite = !it.isFavorite) }
    }

    /** What the lists of drivers are chosen by. */
    fun chip(st: ParadoxUiState = _uiState.value) = Chip.here(st.capabilities.gpuKind, st.capabilities.gpuRenderer)

    /** Tries every driver that fits, and proposes the best one. */
    val driverFinder: DriverFinder by lazy {
        val trial = DriverTrial(getApplication())
        DriverFinder(viewModelScope, { driverManager.listDrivers() }, { DriverCatalog.forChip(chip()) },
            get = { d, share -> withContext(Dispatchers.IO) { driverManager.installCatalog(d) { done, all -> share(done / all.coerceAtLeast(1).toFloat()) }.getOrNull() } },
            attempt = trial::once,
            drop = { id -> driverManager.deleteDriver(id) })
    }

    /** Leaves the finder with what it found, or with everything as it was. */
    fun useBestDriver(game: String? = null) {
        val id = driverFinder.best ?: return
        _uiState.update { it.copy(drivers = driverManager.listDrivers()) }
        if (game == null) setGlobalValue(ProfileKeys.DRIVER, id) else tune(game, Tune.Set(ProfileKeys.DRIVER, id))
    }

    fun pickDriver() = emit(LauncherEvent.PickDriver)

    /** A driver file of the player's own. It is only used once they choose it. */
    fun driverPicked(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val resolver = getApplication<Application>().contentResolver
            val name = runCatching { resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull().orEmpty()
            runCatching { resolver.openInputStream(uri) ?: throw java.io.IOException("nothing there") }
                .mapCatching { driverManager.addOwn(name, it).getOrThrow() }
                .onSuccess { d ->
                    _uiState.update { it.copy(drivers = driverManager.listDrivers()) }
                    showBanner("${d.name} is on your list. Choose it under GPU driver.")
                }.onFailure { err -> showBanner(if (err is DriverRefused) err.message.orEmpty() else "Driver not added. ${Trouble.why(err)}") }
        }
    }

    /** Downloads an open driver for this GPU from [DriverCatalog]. */
    fun installCatalogDriver(id: String) {
        val entry = DriverCatalog.all.firstOrNull { it.id == id } ?: return
        viewModelScope.launch(Dispatchers.IO) {
            var shown = -1
            setProgressBanner("Downloading ${entry.name} ${entry.version} (${formatByteSize(entry.size)})…")
            driverManager.installCatalog(entry) { done, total ->
                val pct = (done * 100 / total.coerceAtLeast(1)).toInt()
                if (pct / 10 != shown) { shown = pct / 10; if (pct in 1..99) setProgressBanner("Downloading ${entry.name}: $pct%") }
            }.onSuccess { d ->
                clearProgressBanner()
                _uiState.update { it.copy(drivers = driverManager.listDrivers()) }
                showBanner("${d.name} ${entry.version} is here. Choose it under GPU driver, for every game or for one.")
            }.onFailure { err ->
                clearProgressBanner()
                showBanner("Driver not downloaded. ${Trouble.why(err)}")
            }
        }
    }

    /** Whatever ran with one of these drivers is back on the phone's own. */
    private fun backToSystemDriver(gone: (String) -> Boolean) {
        val st = _uiState.value
        if (gone(st.settings.globalDriverId)) updateSettings(st.settings.copy(globalDriverId = DriverManager.SYSTEM))
        st.allGames.filter { gone(it.profile.driverId) }.forEach { tune(it.id, Tune.Reset(ProfileKeys.DRIVER)) }
    }

    fun deleteDriver(driverId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            driverManager.deleteDriver(driverId)
            val updated = driverManager.listDrivers()
            backToSystemDriver { it == driverId }
            _uiState.update { it.copy(drivers = updated) }
            showBanner("The driver is gone. Games that used it are back on your device's own.")
        }
    }

    fun clearShaderCache(gameId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            File(getApplication<Application>().cacheDir, "shaders/$gameId").deleteRecursively()
            showBanner("Graphics cache cleared for this game.")
        }
    }

    fun addContentFolder(path: String) {
        val s = _uiState.value.settings
        if (path in s.extraContentPaths) return
        updateSettings(s.copy(extraContentPaths = s.extraContentPaths + path))
    }

    fun removeContentFolder(path: String) {
        val s = _uiState.value.settings
        updateSettings(s.copy(extraContentPaths = s.extraContentPaths - path))
    }

    fun resolvedGlobalDriver(st: ParadoxUiState = _uiState.value): GpuDriverEntry {
        val wantedId = st.settings.globalDriverId
        return st.drivers.firstOrNull { it.id == wantedId }
            ?: st.drivers.firstOrNull()
            ?: GpuDriverEntry("stock_vulkan", "System driver", "OS Default", "System", "", "", false, true)
    }

    fun resolveDriver(game: GameEntry): GpuDriverEntry {
        val st = _uiState.value
        val wantedId = if (game.profile.driverId == "global") st.settings.globalDriverId else game.profile.driverId
        return st.drivers.firstOrNull { it.id == wantedId }
            ?: st.drivers.firstOrNull()
            ?: GpuDriverEntry("stock_vulkan", "System driver", "OS Default", "System", "", "", false, true)
    }

    fun effectiveVfsCacheMb(): Int {
        val configured = _uiState.value.settings.vfsCacheBudgetMb
        return if (configured > 0) configured else _uiState.value.capabilities.autoVfsCacheMb
    }

    private var bannerToken = 0L

    fun showBanner(message: String) {
        val token = ++bannerToken
        _uiState.update { it.copy(statusBanner = message) }
        viewModelScope.launch {
            snapshotFlow { shell.start == null }.first { it }   // nobody can read it behind the start picture
            delay(4_200L + message.length * 22)
            if (bannerToken == token) _uiState.update { it.copy(statusBanner = null) }
        }
    }

    fun dismissBanner() {
        bannerToken++
        _uiState.update { it.copy(statusBanner = null) }
    }

    private fun setProgressBanner(message: String) {
        _uiState.update { it.copy(progressBanner = message) }
    }

    private fun clearProgressBanner() {
        _uiState.update { it.copy(progressBanner = null) }
    }

    // ---- Game updates and save backups (fields are declared above init {}) ---------------------

    /** Save backups go to /sdcard/ParadoxSaves (kept when the launcher is uninstalled); without
     *  all-files access, to the app's own external folder (removed with the app). A second app beside the
     *  player's launcher (build_apk.ps1 -Trial) has a folder of its own: theirs is neither read nor written. */
    fun saveVault(): SaveVault {
        val app = getApplication<Application>()
        @Suppress("DEPRECATION")
        val name = if (BuildConfig.TRIAL) "ParadoxSaves trial" else "ParadoxSaves"
        val root = if (storageGranted()) File(Environment.getExternalStorageDirectory(), name) else File(app.getExternalFilesDir(null) ?: app.filesDir, name)
        return SaveVault(app.filesDir, root) { id -> uiState.value.allGames.firstOrNull { it.id == id }?.cloudIn }
    }

    private fun backupTime(t: Long): String =
        SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(t))

    /** New library contents; the update list follows (an installed game may now be current). */
    private fun applyScan(games: List<GameEntry>) {
        val before = _uiState.value.allGames.filter { !it.remote }.map { Triple(it.id, it.needsDisc, it.needsCopy) }
        _uiState.update { st -> withLibrary(st, games, st.updates.catalog) }
        bring.arrived(games)
        arrivals.here(ownPacks(games))
        // Somebody's copy may have waited in Download for the game that is here now.
        if (games.filter { !it.remote }.map { Triple(it.id, it.needsDisc, it.needsCopy) } != before) around.again()
        checkCopies(games)
        completeCopies(games)
        skinQueue.look(games)
        updateQuietly()   // somebody may just have added an older version
    }

    /**
     * The library with the feed's offers: [installed] games, plus one pale entry per game the
     * feed lists that is not installed.
     */
    private fun withLibrary(st: ParadoxUiState, installed: List<GameEntry>, catalog: Catalog?): ParadoxUiState {
        val local = installed.filter { !it.remote }
        if (catalog !== st.updates.catalog) DriverCatalog.take(catalog?.drivers)
        val available = catalog?.let { UpdatesState.offers(it, local) } ?: st.updates.available
        val remote = available.filter { it.installed == null && local.none { g -> g.id == it.entry.id } }.map { remoteEntry(it) }
        // An announced game that is here already says nothing. It may still have another id here, so its name counts too.
        val soon = (catalog ?: st.updates.catalog)?.soon.orEmpty().filter { s -> (local + remote).none { it.id == s.id || it.title.equals(s.title, ignoreCase = true) } }
            .map { away(it.id, it.title).copy(synopsis = it.notes, soon = true, colour = it.colour, looks = listOfNotNull(appLooks.of(it.id, ""))) }
        val all = local + remote + soon
        val filtered = applyFilterAndSort(all, st.activeFilter, st.activeSort, st.searchQuery)
        return st.copy(
            allGames = all,
            filteredGames = filtered,
            updates = st.updates.copy(available = available, catalog = catalog ?: st.updates.catalog)
        )
    }

    /**
     * Where the pictures lie that the launcher remembers by their place. Not in the cache: Android empties that when the storage is nearly
     * full, also while the launcher is open.
     */
    private val pictures: File by lazy {
        val app = getApplication<Application>()
        // They were in the cache until 0.3.2.
        for (name in listOf("pack_art", "feed-art")) File(app.cacheDir, name).let { old ->
            if (old.isDirectory && !old.renameTo(File(app.noBackupFilesDir, name))) old.deleteRecursively()
        }
        app.noBackupFilesDir
    }

    private val feedArtDir: File get() = File(pictures, "feed-art")

    private fun cachedArt(ref: ArtRef): String? =
        File(feedArtDir, "${ref.sha256.take(32)}.${ref.ext}").takeIf { it.isFile && it.length() == ref.size }?.absolutePath

    /** Fetches the art of not-installed games (once; then it is cached), and shows it. */
    private fun fetchRemoteArt(cat: Catalog) {
        val wanted = cat.entries.filter { e -> e.kind == "game" && _uiState.value.allGames.none { it.id == e.id && !it.remote } }
            .flatMap { e -> e.art.values.filter { cachedArt(it) == null }.map { it to feedClient.bases(cat, e) } }
        if (wanted.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            if (wanted.map { (ref, bases) -> feedClient.fetchArt(ref, feedArtDir, bases) }.any { it != null }) {
                _uiState.update { st -> withLibrary(st, st.allGames, st.updates.catalog) }
            }
            // Art no catalog entry names any more.
            val live = cat.entries.flatMap { it.art.values }.map { "${it.sha256.take(32)}.${it.ext}" }.toSet()
            feedArtDir.listFiles()?.filter { it.name !in live }?.forEach { it.delete() }
        }
    }

    /** A game that is not on this device: what the shelf and the hub need to know at least. */
    private fun away(id: String, title: String): GameEntry {
        val palette = GpackReader.derivePalette(id)
        return GameEntry(
            id = id, title = title, subtitle = "", engine = "", graphicsApi = "", entryLib = "", entrySymbol = "",
            recommendedDriver = "stock_vulkan", archivePath = null, archiveProfile = GpackProfileKind.LOSSLESS,
            originalRawBytes = 0L, packedBytes = 0L, dedupSavedBytes = 0L, transcodeSavedBytes = 0L,
            fileCount = 0, uniqueChunks = 0, synopsis = "", developer = "", releaseYear = 0,
            playtimeMinutes = 0, lastPlayedEpochMs = 0L, isFavorite = false, isDemoEntry = false,
            coverPrimaryColor = palette.first, coverSecondaryColor = palette.second, remote = true
        )
    }

    /** A game the feed offers that is not installed. */
    private fun remoteEntry(o: GameUpdate): GameEntry {
        val e = o.entry
        return mergeStored(away(e.id, e.title).copy(
            packedBytes = e.size, synopsis = e.notes, coverImagePath = e.art["cover"]?.let(::cachedArt), fanartImagePath = e.art["fanart"]?.let(::cachedArt),
            version = e.version, build = e.build, colour = e.colour, group = e.group, variant = e.variant, looks = listOfNotNull(appLooks.of(e.id, e.group)),
            requiresDisc = if (e.disc.isEmpty()) "" else JSONObject().put("id", e.disc).toString(), requiresCopy = if (e.copy.isEmpty()) "" else JSONObject().put("title", e.copy).toString()
        ), settings().globalProfile)
    }

    /** The last checked catalog (signature checked again), so the update list shows right away. */
    private fun restoreCachedCatalog() {
        if (!feedConfig.configured) return
        val cat = feedClient.cachedCatalog() ?: return
        DriverCatalog.take(cat.drivers)
        val last = prefs.getLong("updates_last_check", 0L)
        val launcher = launcherOffer(cat)
        _uiState.update { st ->
            if (st.updates.catalog != null) st
            else withLibrary(st, st.allGames, cat).let { s -> s.copy(updates = s.updates.copy(lastChecked = last,
                resumable = resumableIds(cat), launcher = launcher, launcherReady = launcherReady(launcher))) }
        }
        fetchRemoteArt(cat)
    }

    /** Everything a player brings goes through here: games, mods, discs, zips. */
    val bring: BringDesk by lazy {
        BringDesk(getApplication(), viewModelScope, sheets, bringer, bringWork)
    }

    private val bringer by lazy { Bringer({ _uiState.value.allGames }, { f -> NativePortBridge.discId(f.path) }, { f -> refusalOf(f.path).let { if (it.isEmpty()) "" else "Not added: $it." } }) }

    internal val bringWork = object : BringWork {
        override val games get() = _uiState.value.allGames
        override fun offered(disc: String) = _uiState.value.updates.available.firstOrNull { it.entry.disc == disc && disc.isNotEmpty() && it.installed == null }?.entry?.let { BringWork.Offered(it.id, it.title, it.size, it.asked) }
        override fun offeredGame(id: String) = _uiState.value.updates.available.firstOrNull { it.entry.id == id && it.installed == null }?.entry?.let { BringWork.Offered(it.id, it.title, it.size, it.asked) }
        override fun wholeOf(disc: String) = _uiState.value.run { updates.catalog?.entries?.firstOrNull { it.disc == disc && disc.isNotEmpty() }?.let { e -> allGames.firstOrNull { it.id == e.id && it.whole && it.sound } } }
        override fun get(id: String, from: File?) = startUpdate(id, from)
        override suspend fun join(game: GameEntry, whole: File) = joined(game, whole)
        override suspend fun fit(game: GameEntry, file: File) = renewedCopy(game, file)
        override fun say(message: String) = showBanner(message)
        override fun progress(message: String?) = if (message == null) clearProgressBanner() else setProgressBanner(message)
        override fun rescan() = applyScan(scan(settings()))
        override val folders get() = gameFolders()
        override fun whole(file: File, told: (Float) -> Boolean) = NativePortBridge.packWhole(file.path, told)
        override fun attach(game: String, mod: ModEntry, asked: String) = attachMod(game, mod, asked)
        override suspend fun build(game: GameEntry, disc: File) = buildDataPack(game, disc)
        override val me get() = people.id
        override fun account(id: ParadoxId) = people.ready(id)
        override fun saves(file: File, inside: SaveFile.Inside, account: Boolean) = saves.take(file, inside, account)
        override fun trouble(e: Throwable) = Trouble.why(e)
    }

    /** Games with a paused or interrupted download of the catalog's current build. */
    private fun resumableIds(cat: Catalog): Set<String> =
        cat.entries.filter { updater.resumeTarget(it) != null }.mapTo(HashSet()) { it.id }

    /** Often enough that nobody misses a fix for long; the file is a few KB. */
    private val CHECK_EVERY_MS get() = 3600_000L
    private val OTHERS_CHECK_MS get() = 600_000L

    private var feedFails = 0
    private var feedRetry: Job? = null

    private fun maybeAutoCheckUpdates(settings: LauncherSettings) {
        if (!feedConfig.configured || !settings.autoUpdateCheck) return
        val last = prefs.getLong("updates_last_check", 0L)
        if (System.currentTimeMillis() - last < CHECK_EVERY_MS) return
        checkForUpdates(manual = false)
    }

    /** Before playing with others: an hour is too old to know what is the newest. Also with "Check automatically" off. */
    fun lookForOthers() {
        if (feedConfig.configured && System.currentTimeMillis() - prefs.getLong("updates_last_check", 0L) >= OTHERS_CHECK_MS) checkForUpdates(manual = false)
    }

    fun setAutoUpdateCheck(on: Boolean) = updateSettings(settings().copy(autoUpdateCheck = on))

    /** Fetches the signed catalog. Small updates of installed games follow by themselves, everything else when the player picks it. */
    fun checkForUpdates(manual: Boolean = true) {
        if (!feedConfig.configured) {
            if (manual) showBanner("This build has no update source.")
            return
        }
        if (_uiState.value.updates.checking) return
        _uiState.update { it.copy(updates = it.updates.copy(checking = true, error = null)) }
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching { feedClient.fetchCatalog() }
            val now = System.currentTimeMillis()
            result.onSuccess { cat ->
                feedFails = 0
                prefs.edit().putLong("updates_last_check", now).apply()
                val launcher = launcherOffer(cat)
                _uiState.update { st ->
                    withLibrary(st, st.allGames, cat).let { s -> s.copy(updates = s.updates.copy(
                        checking = false, lastChecked = now, error = null, resumable = resumableIds(cat),
                        launcher = launcher, launcherReady = launcherReady(launcher)
                    )) }
                }
                fetchRemoteArt(cat)
                val n = _uiState.value.updates.gameUpdateCount
                val news = listOfNotNull(
                    launcher?.takeIf { !it.foreignSigner }?.let { "${it.entry.title} ${it.entry.version}".trim() },
                    if (n > 0) "$n game update${if (n == 1) "" else "s"}" else null
                ).joinToString(" and ")
                updateQuietly()
                lookForNews()
                if (manual) showBanner(if (news.isEmpty()) "Your games are up to date." else "$news available.")
            }.onFailure { e ->
                _uiState.update { it.copy(updates = it.updates.copy(checking = false, lastChecked = now, error = Trouble.why(e))) }
                if (manual) showBanner("Could not check for updates. ${Trouble.why(e)}")
                // Started without internet: again soon. The feed also says where friends are.
                feedFails++
                feedRetry?.cancel()
                feedRetry = viewModelScope.launch { delay(15_000L shl feedFails.coerceAtMost(7)); maybeAutoCheckUpdates(settings()) }
            }
        }
    }

    /** A game lies there. A new download never takes its place, also not one that an older launcher had begun as an update of it. */
    private fun taken(file: File) = GpackReader.readQuickMeta(file) != null

    /** Folder for a game that is not installed yet: a ParadoxGames folder with room for it. */
    private fun downloadTarget(id: String, size: Long, near: File? = null): File? {
        val s = settings()
        val dirs = (s.contentPaths + s.extraContentPaths).map(::File)
            .sortedBy { if (it == near?.parentFile) 0 else if (it.name == BuildConfig.GAMES) 1 else 2 }
        for (d in dirs) {
            if (!d.exists() && d.name == BuildConfig.GAMES) d.mkdirs()
            if (d.isDirectory && d.canWrite() && d.usableSpace > size + PackUpdater.RESERVE_BYTES) {
                return File(d, PackUpdater.safeName(id) + ".paradox").let { if (taken(it)) Bringer.unused(it) else it }
            }
        }
        return null
    }

    /**
     * Updates (or downloads) a game from the feed: only missing pieces are downloaded, the old
     * pack stays playable until the new one is complete, and the game's saves are backed up first.
     *
     * [from], or the installed game when [GameUpdate.part] says so, is a file with everything in it. Ours loads beside it and then takes the game out of it.
     */
    fun startUpdate(gameId: String, from: File? = null) {
        val st = _uiState.value
        val offer = st.updates.forGame(gameId) ?: return
        val catalog = st.updates.catalog ?: return
        if (st.updates.running != null) {
            showBanner("Another download is running.")
            return
        }
        val whole = (from ?: offer.installed?.takeIf { offer.part }?.archivePath?.let(::File))?.takeIf { it.isFile } ?: wholeOf(gameId)?.takeIf { offer.installed == null }
        val installedFile = offer.installed?.takeIf { !offer.part }?.archivePath?.let(::File)?.takeIf { it.isFile }
        // A paused download of a new game continues where its partial file is.
        val begun = if (installedFile == null) updater.resumeTarget(offer.entry)?.let { at -> if (taken(at)) { updater.discard(offer.entry, at); null } else at } else null
        val target = installedFile ?: begun ?: downloadTarget(gameId, offer.entry.size, whole) ?: run {
            val why = "There is no room for it: it needs ${formatByteSize(offer.entry.size)} free."
            _uiState.update { it.copy(updates = it.updates.copy(troubles = it.updates.troubles + (gameId to why))) }
            if (gameId !in quiet) showBanner("Not updated. $why")
            return nextUpdate()
        }
        updateCancel.set(false)
        _uiState.update { it.copy(updates = it.updates.copy(running = gameId, progress = UpdateProgress(UpdatePhase.PREPARING, 0, 1))) }
        viewModelScope.launch(Dispatchers.IO) {
            if (offer.installed != null) runCatching { saveVault().backup(gameId, SaveVault.REASON_PRE_UPDATE, force = true) }
            whole?.let { keepWhole(gameId, it) }
            // Ours may be here already, from a try that ended before the game joined it.
            val here = if (whole == null) null else packFiles(settings()).firstOrNull { f ->
                f != whole && GpackReader.inspectArchive(f)?.let { it.id == gameId && it.build == offer.entry.build } == true && refusalOf(f.path).isEmpty() && !wholeFiles.damaged(f.path)
            }
            var unfit: String? = null
            val result = runCatching {
                if (here != null) UpdateResult(here, 0, 0, 0) else updater.run(
                    catalog, offer.entry, installedFile, offer.installed?.build, target,
                    onProgress = { p -> _uiState.update { s -> s.copy(updates = s.updates.copy(progress = p)) } },
                    cancelled = { updateCancel.get() },
                    // A new version may want more than the player's copy has. It is here before the old version goes.
                    ready = { new -> (whole ?: offer.installed?.takeIf { it.requiresCopy.isNotBlank() }?.dataPackPath?.let(::File))?.let { theirs ->
                        bringPieces(gameId, new, theirs, { d, t -> _uiState.update { s -> s.copy(updates = s.updates.copy(progress = UpdateProgress(UpdatePhase.DOWNLOADING, d, t))) } }) { updateCancel.get() }
                    } }
                )
            }
            val gone = dropped == gameId && result.isFailure
            dropped = null
            if (gone) { updater.discard(offer.entry, target); keepWhole(gameId, null) }
            if (whole != null && result.isSuccess) {
                val new = here ?: target
                unfit = GpackReader.inspectArchive(new)?.let { joined(it, whole) }
                // The complete one is what they play, so nothing stays of the try.
                if (unfit != null && offer.installed?.sound == true && here == null) new.delete()
            }
            val games = scan(settings())
            applyScan(games)
            val canResume = result.isFailure && !gone && updater.hasResumable(offer.entry, target)
            _uiState.update { s ->
                s.copy(updates = s.updates.copy(
                    running = null, progress = null,
                    resumable = if (canResume) s.updates.resumable + gameId else s.updates.resumable - gameId
                ))
            }
            result.onSuccess { r ->
                if (unfit != null) { if (!unfit.contains("cancelled")) bring.unfit(offer.entry.title, whole!!, unfit, offer.installed?.sound == true) else showBanner("Stopped. Nothing was changed.") }
                else showBanner(when {
                    whole != null -> "${offer.entry.title} is up to date. The game in your file was kept, and updates are small from now on."
                    installedFile == null -> "${offer.entry.title} is in your games."
                    gameId in quiet -> "${offer.entry.title} was updated${if (offer.entry.version.isBlank()) "" else " to ${offer.entry.version}"}."
                    else -> "${offer.entry.title} is up to date." + if (r.reused > r.downloaded) " Only ${formatByteSize(r.downloaded)} had to load." else ""
                })
            }.onFailure { e ->
                val wasPausedForPlay = e is UpdateCancelled && pausedForPlay
                if (!wasPausedForPlay && resumeAfterPlay == gameId) {
                    resumeAfterPlay = null
                    pausedForPlay = false
                }
                if (!wasPausedForPlay && !gone && (e is UpdateCancelled || gameId !in quiet))
                    showBanner(if (e is UpdateCancelled) "Download paused. It goes on where it stopped." else "Not updated. ${Trouble.why(e)}")
            }
            troubled(gameId, result.exceptionOrNull().takeIf { !gone })
            // It would load again at every start, and fit as little.
            if (unfit?.contains("cancelled") == false) stoppedUpdates = stoppedUpdates + AutoUpdate.mark(offer)
            if (unfit?.contains("cancelled") == false) _uiState.update { it.copy(updates = it.updates.copy(troubles = it.updates.troubles + (gameId to "The game in your file doesn't fit this version."))) }
            updateEnded(result.exceptionOrNull() is UpdateCancelled && !gone)
        }
    }

    fun cancelUpdate() = updateCancel.set(true)

    // ---- Disc data packs ---------------------------------------

    private val discExtensions = setOf("iso", "rvz", "wbfs", "ciso", "gcz", "wia", "gcm", "nfs")

    /** Where players keep disc images: checked before falling back to the file picker. */
    private fun discFolders(): List<File> {
        @Suppress("DEPRECATION")
        val roots = listOfNotNull(Environment.getExternalStorageDirectory(), _uiState.value.capabilities.externalSdPath?.let(::File))
        return roots.flatMap { r -> listOf("Download", "ParadoxGames", "ROMs", "Roms", "Games", "Wii", "").map { File(r, it) } }
    }

    /** Finds a disc image of the game (header id only, 3 folder levels), or null. */
    private fun findDiscImage(discId: String): File? {
        if (!NativePortBridge.isNativeHostLoaded) return null
        val seen = HashSet<String>()
        for (dir in discFolders()) {
            val depth = if (dir.name.isEmpty()) 1 else 3
            FileSearch.files(dir, depth, { it != "Android" }) { it.substringAfterLast('.', "").lowercase() in discExtensions }
                .filter { it.length() > 1_000_000 && seen.add(it.absolutePath) }
                .forEach { f ->
                    val id = NativePortBridge.nativeDiscProbe(f.absolutePath)?.let { raw ->
                        runCatching { JSONObject(raw).optString("game_id") }.getOrNull()
                    }
                    if (id == discId) return f
                }
        }
        return null
    }

    /** Add disc: finds the player's image, or asks for it, then builds the data pack. */
    fun addDisc(game: GameEntry) {
        if (_uiState.value.discBuild != null) return
        if (game.needsCopy && game.id in _uiState.value.copyWaits) { sounds.playConfirm(); renewCopies(_uiState.value.allGames); return }
        if (game.needsCopy) { sheets.open { _uiState.value.allGames.firstOrNull { it.id == game.id }?.takeIf { it.needsCopy }?.let(::copySheet) }; return }
        if (!storageGranted()) { emit(LauncherEvent.GrantStorage); return }
        val spec = runCatching { JSONObject(game.requiresDisc) }.getOrNull() ?: return
        sounds.playConfirm()
        viewModelScope.launch(Dispatchers.IO) {
            val image = findDiscImage(spec.optString("id"))
            if (image == null) {
                showBanner("Pick your ${spec.optString("title", game.title)} disc image (.iso, .rvz, .wbfs).")
                emit(LauncherEvent.PickDisc(game.id))
            } else {
                showBanner("Found ${spec.optString("title", game.title)} in ${image.parentFile?.name ?: "storage"}.")
                buildDataPack(game, image)
            }
        }
    }

    /** What a game made of the player's own copy still needs, and where that comes from. */
    private fun copySheet(g: GameEntry): Sheet {
        val spec = runCatching { JSONObject(g.requiresCopy) }.getOrDefault(JSONObject())
        val page = spec.optString("page").takeIf { it.startsWith("https://") }
        val first = if (g.broken == Broken.DATA) "A part of the last one is damaged, so copy it here again." else _uiState.value.copyTroubles[g.id]?.let { "The last one doesn't fit. $it" } ?: "Its files aren't ours to give."
        return Sheet("${g.title} needs your own copy", "$first Paradox Packer, a program for your PC, makes one file out of your ${g.copyName}. Bring it here.", listOfNotNull(
            SheetRow("file", "Choose the file", "${GpackReader.dataName(g.id)}.data.paradox" + spec.optLong("bytes").let { if (it > 0) ", about ${formatByteSize(it)}" else "" }) { emit(LauncherEvent.PickDisc(g.id)) },
            SheetRow("look", "Search this device", "If you have copied it here already.") { rescanLibrary() },
            page?.let { SheetRow("page", "Get Paradox Packer", it.removePrefix("https://")) { openLink(it) } },
            SheetRow("back", "Not now") {}
        ))
    }

    /** A file that lies in the games folder and nobody has compared yet: by cable, or after the game got a new version. */
    private fun checkCopies(games: List<GameEntry>) {
        if (_uiState.value.discBuild != null) return
        // The launcher was stopped while the game was joining it, or the download only finished now.
        if (_uiState.value.updates.running == null) games.firstOrNull { !it.whole && it.sound && !it.remote && (it.needsCopy || it.needsDisc) && wholeOf(it.id) != null }?.let { g ->
            viewModelScope.launch(Dispatchers.IO) {
                val whole = wholeOf(g.id) ?: return@launch
                if (!runnerAlive()) joined(g, whole).let { why -> if (why == null) showBanner("${g.title} is ready to play.") else if (!why.contains("cancelled")) bring.unfit(g.title, whole, why, false) }
            }
            return
        }
        val g = games.firstOrNull { it.copyUnsure && it.refusal.isBlank() && copySeen[it.id] != stampOf(it) } ?: return
        copySeen[g.id] = stampOf(g)
        viewModelScope.launch(Dispatchers.IO) {
            if (runnerAlive()) { copySeen.remove(g.id); return@launch }
            renewedCopy(g, File(g.dataPackPath!!))?.let { why -> if (!why.contains("cancelled") && g.id !in _uiState.value.copyWaits) showBanner("Your copy of ${g.title} doesn't fit: $why.") } ?: showBanner("${g.title} is ready to play.")
        }
    }

    // ---- What the makers of a game offer themselves (the kit's docs/UPDATES.md) -------------------------

    private val makers by lazy { MakersFiles(File(getApplication<Application>().noBackupFilesDir, "from_makers")) }

    /**
     * Loads what [theirs], the player's data or their complete game, lacks for the game in [pack]. Null: nothing can be added. Else the folder
     * it lies in, and why some of it didn't come, when the game can do without that. What it can't do without is thrown.
     */
    private fun bringPieces(id: String, pack: File, theirs: File, told: (Long, Long) -> Unit = { _, _ -> }, stop: () -> Boolean = { false }): Pair<File, Exception?>? {
        val lacks = Lack.read(NativePortBridge.copyGap(pack.path, theirs.path)) ?: return null
        // Only the player can bring that, so all of it comes with their new copy.
        if (lacks.none { it.at != null } || lacks.any { it.must && it.at == null }) return null
        val failed = makers.fetch(id, lacks.filter { it.at != null }, told, stop)
        failed.entries.firstOrNull { it.key.must }?.let { throw it.value }
        return makers.of(id) to failed.values.firstOrNull()
    }

    /** Adds [pieces] to the player's file [data], in its place. It is what it was until the last moment. Null: done. Else why not. */
    private fun addPieces(game: GameEntry, data: File, pieces: File): String? {
        val pack = game.archivePath ?: return "the game itself is missing"
        _uiState.update { it.copy(discBuild = DiscBuild(game.id, data.path, 0, data.length(), copy = true, adding = true)) }
        val poll = watchDisc()
        val spec = JSONObject().put("pack", pack).put("game", game.id).put("title", game.title).put("whole", true).put("brought", pieces.path)
        val error = runCatching { NativePortBridge.nativeDiscBuild(data.path, "", spec.toString()) }.getOrElse { it.message ?: "failed" }
        poll.cancel()
        _uiState.update { it.copy(discBuild = null) }
        // Either it is in there now, or it was not what it should be.
        if (error == null || "damaged" in error) makers.drop(game.id)
        return error
    }

    /** [takeCopy] for data that an earlier version of the game was happy with: what is new in this one is added first. */
    private suspend fun renewedCopy(game: GameEntry, data: File): String? {
        fun waits(why: String?) = _uiState.update { it.copy(copyWaits = if (why == null) it.copyWaits - game.id else it.copyWaits + (game.id to why)) }
        stopPieces.set(false)
        _uiState.update { it.copy(discBuild = DiscBuild(game.id, data.path, adding = true, copy = true)) }
        val brought = runCatching { bringPieces(game.id, File(game.archivePath!!), data, { d, t -> _uiState.update { s -> s.copy(discBuild = s.discBuild?.copy(done = d, total = t)) } }, stopPieces::get) }
        _uiState.update { it.copy(discBuild = null) }
        brought.exceptionOrNull()?.let { e -> if (e is UpdateCancelled) waits("It was stopped.") else waits(Trouble.why(e)); return Trouble.why(e) }
        waits(null)
        val pieces = brought.getOrNull()?.first?.takeIf { !it.list().isNullOrEmpty() }
        val added = pieces?.let { addPieces(game, data, it) }
        if (added?.contains("cancelled") == true) return added
        // Also when nothing could be added: it may be something the game can do without.
        val why = takeCopy(game, data)
        if (why != null && added != null) return added
        // Nothing is missing, but it still has what the new version doesn't want any more.
        if (why == null || "does not belong" !in why || pieces != null || addPieces(game, data, makers.of(game.id).apply { mkdirs() }) != null) return why
        return takeCopy(game, data)
    }
    private val stopPieces = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Another try for the games whose new parts didn't come. */
    private fun renewCopies(games: List<GameEntry>) {
        if (_uiState.value.copyWaits.isEmpty() || _uiState.value.discBuild != null) return
        _uiState.value.copyWaits.keys.forEach { copySeen.remove(it) }
        checkCopies(games)
    }

    /**
     * Small things that a copy lacks and the game can do without, such as the pictures of its page: older files don't have them. They come by themselves
     * and say nothing about it. Only the moment in which they are added is not a moment for playing.
     */
    private fun completeCopies(games: List<GameEntry>) {
        if (games.none(::piecesCome)) return
        if (!completing.compareAndSet(false, true)) { completeAgain.set(true); return }
        viewModelScope.launch(Dispatchers.IO) {
            val seen = HashSet<String>()
            try {
                while (true) {
                    val game = _uiState.value.allGames.firstOrNull { it.id !in seen && piecesCome(it) } ?: break
                    val (stamp, data) = piecesOf(game) to File(game.dataPackPath!!)
                    val lacks = Lack.read(NativePortBridge.copyGap(game.archivePath!!, data.path))?.filter { it.at != null }
                    if (lacks.isNullOrEmpty()) { prefs.edit().putString("pieces:${game.id}", stamp).apply(); continue }
                    seen += game.id
                    val bytes = lacks.sumOf { it.size }
                    if (bytes > PIECES_ANYWHERE && (bytes > AutoUpdate.MOST || !freeNetwork() || !settings().autoUpdateGames)) continue
                    val brought = runCatching { bringPieces(game.id, File(game.archivePath), data) }
                    val trouble = brought.exceptionOrNull() ?: brought.getOrNull()?.second
                    if (trouble != null) {
                        Log.w("Paradox", "${game.id} didn't get all of its pieces", trouble)
                        // Without internet they come another time. If that place hasn't got them any more, the page is made without them.
                        if (Trouble.why(trouble).let { Trouble.OFFLINE !in it && Trouble.SILENT !in it }) piecesGone += stamp
                        continue
                    }
                    while (runnerAlive() || _uiState.value.run { discBuild != null || updates.running != null }) delay(2000)
                    // Meanwhile it may have got an update or another copy.
                    val now = _uiState.value.allGames.firstOrNull { it.id == game.id }
                    if (now == null || !piecesCome(now) || piecesOf(now) != stamp || !joining.compareAndSet(false, true)) continue
                    try {
                        val why = addPieces(now, data, makers.of(game.id)) ?: takeCopy(now, data)
                        // The file has another fingerprint now. Everything that its makers offer is in it, so nobody has to look once more and the page can be made.
                        if (why == null) prefs.edit().putString("pieces:${game.id}", piecesOf(now)).apply()
                        else if (!why.contains("cancelled")) { Log.w("Paradox", "${game.id}: $why"); piecesGone += stamp }
                    } finally { joining.set(false) }
                }
            } finally {
                completing.set(false)
                if (completeAgain.getAndSet(false)) completeCopies(_uiState.value.allGames)
                skinQueue.look(_uiState.value.allGames)
            }
        }
    }
    private val completing = java.util.concurrent.atomic.AtomicBoolean(false)
    /** Something changed while it worked, so it looks once more. */
    private val completeAgain = java.util.concurrent.atomic.AtomicBoolean(false)
    /** Their makers don't offer them any more. Asked again at the next start. */
    private val piecesGone: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private fun piecesOf(g: GameEntry) = "${g.build} ${dataPins.rootOf(g.id)}"

    /** This game can be played, and nobody has looked yet whether its copy lacks something, or that is on its way. */
    private fun piecesCome(g: GameEntry): Boolean = !g.remote && g.requiresCopy.isNotBlank() && g.sound && !g.needsCopy && g.dataPackPath != null &&
        piecesOf(g).let { it !in piecesGone && prefs.getString("pieces:${g.id}", null) != it }

    /** Which file was compared with which list last, so a wrong one isn't read again and again. */
    private val copySeen = java.util.concurrent.ConcurrentHashMap<String, String>()
    private fun stampOf(g: GameEntry) = File(g.dataPackPath.orEmpty()).let { "${it.path}|${it.length()}|${it.lastModified()}|${g.copyList}" }

    /** Compares [file] with everything the game needs, then puts it in its place. Null: it fits. Else why not, and nothing was moved. */
    private suspend fun takeCopy(game: GameEntry, file: File, used: Boolean = false): String? {
        val pack = game.archivePath ?: return "the game itself is missing"
        val out = File(File(pack).parentFile, "${GpackReader.dataName(game.id)}.data.paradox")
        _uiState.update { it.copy(discBuild = DiscBuild(game.id, file.path, 0, file.length(), copy = true)) }
        val poll = watchDisc()
        val said = runCatching { NativePortBridge.copyCheck(pack, file.path) }.getOrElse { it.message ?: "failed" }
        poll.cancel()
        val why = if (!said.startsWith("=")) said else {
            val root = said.drop(1)
            if (putData(game, file, out, root, used)) { dataPins.proven(game.id, root, game.copyList); null } else "there is not enough room for it"
        }
        _uiState.update { it.copy(discBuild = null, copyTroubles = if (why == null || why.contains("cancelled")) it.copyTroubles - game.id else it.copyTroubles + (game.id to why.trimEnd('.').replaceFirstChar { c -> c.uppercase() } + ".")) }
        if (why == null) copySeen.remove(game.id)
        applyScan(scan(settings()))
        return why
    }

    /** Puts [file] at [out], where the game looks for its data, known by [root] from now on. [used]: it was the game itself, see [Bringer.settle]. */
    private fun putData(game: GameEntry, file: File, out: File, root: String, used: Boolean): Boolean = Bringer.settle(game.archivePath?.let(::File), file, out, used,
        into = { made -> made.canonicalPath == out.canonicalPath || dataPins.replace(game.id, made, out, root) },
        copy = { near -> try { bringer.take(Source(file.name, file.length(), null) { file.inputStream() }, near) { p -> setProgressBanner("Copying ${game.title}: ${(p * 100).toInt()}%"); true } } finally { clearProgressBanner() } })

    /** A file with everything in it whose game is to join ours. It is remembered until that is done, so a stop in between loses nothing. */
    private fun wholeOf(id: String): File? = prefs.getString("whole:$id", null)?.let(::File)?.takeIf { it.isFile }
    private fun keepWhole(id: String, file: File?) { prefs.edit().apply { if (file == null) remove("whole:$id") else putString("whole:$id", file.path) }.commit() }

    /**
     * [whole] has everything in it, and [game] is ours. Only the game itself stays in that file, which becomes the data of ours: as if the player had
     * brought their disc or their copy. Nothing is copied, so it takes seconds, and from then on every update is small. What doesn't fit changes nothing.
     * Null: done. Else why not.
     */
    private suspend fun joined(game: GameEntry, whole: File): String? {
        val pack = game.archivePath ?: return "the game itself is missing"
        if (refusalOf(pack).isNotEmpty()) return "the new version can't be used"
        if (!joining.compareAndSet(false, true)) return "cancelled"
        try {
            keepWhole(game.id, whole)
            // Never under a game that runs: it may be the one that is read from this file.
            while (runnerAlive()) delay(2000)
            _uiState.update { it.copy(discBuild = DiscBuild(game.id, whole.path, 0, whole.length(), copy = true)) }
            val spec = (runCatching { JSONObject(game.requiresDisc) }.getOrNull() ?: JSONObject().put("pack", pack)).put("game", game.id).put("title", game.title).put("whole", true)
            // What that file lacks for this version. Small things may come later ([completeCopies]).
            stopPieces.set(false)
            if (game.requiresCopy.isNotBlank()) runCatching { bringPieces(game.id, File(pack), whole, stop = stopPieces::get) }
                .onSuccess { if (it != null) spec.put("brought", it.first.path) }.onFailure { keepWhole(game.id, null); return if (it is UpdateCancelled) "cancelled" else Trouble.why(it) }
            val poll = watchDisc()
            val error = runCatching { NativePortBridge.nativeDiscBuild(whole.path, "", spec.toString()) }.getOrElse { it.message ?: "failed" }
            poll.cancel()
            if (spec.has("brought") && (error == null || "damaged" in error)) makers.drop(game.id)
            val why = error ?: if (game.requiresDisc.isBlank()) takeCopy(game, whole, used = true) else {
                val out = File(File(pack).parentFile, "${GpackReader.dataName(game.id)}.data.paradox")
                if (NativePortBridge.packRoot(whole.path)?.let { putData(game, whole, out, it, used = true) } == true) null else "there is not enough room for it"
            }
            keepWhole(game.id, null)
            return why
        } finally {
            _uiState.update { it.copy(discBuild = null) }
            applyScan(scan(settings()))
            joining.set(false)
        }
    }
    private val joining = java.util.concurrent.atomic.AtomicBoolean(false)

    private suspend fun buildDataPack(game: GameEntry, image: File) {
        val pack = game.archivePath?.let(::File) ?: return
        val spec = runCatching { JSONObject(game.requiresDisc) }.getOrNull() ?: return
        val want = spec.optString("id")
        val probe = NativePortBridge.nativeDiscProbe(image.absolutePath)?.let { raw ->
            runCatching { JSONObject(raw) }.getOrNull()
        }
        if (probe == null || probe.optString("game_id") != want) {
            showBanner("${image.name} is ${probe?.optString("game_id")?.let { "$it, not $want" } ?: "not a disc image"}.")
            return
        }
        // Named by game id, in the games folder: the disc image can be deleted afterwards, and the
        // pack can be renamed or re-downloaded without losing it.
        val out = File(pack.parentFile, "${GpackReader.dataName(game.id)}.data.paradox")
        val need = spec.optLong("bytes", 3L shl 30)
        if ((pack.parentFile?.usableSpace ?: 0L) < need + (256L shl 20)) {
            showBanner("Building needs ${formatByteSize(need)} free next to the game.")
            return
        }
        val error = packDisc(DiscBuild(game.id, image.absolutePath, 0, need), out, spec.put("game", game.id).put("title", game.title))
        showBanner(when {
            error == null -> "${game.title} is ready to play."
            error.contains("cancelled") -> "Stopped. Add disc starts again from the beginning."
            else -> "Could not build from ${image.name}: $error"
        })
    }

    /** What a build left when the launcher was stopped in the middle of it: up to gigabytes. */
    private fun dropHalfDiscs(games: List<GameEntry>) {
        for (dir in games.mapNotNull { it.archivePath?.let(::File)?.parentFile }.distinct()) {
            dir.listFiles { f -> f.isFile && (f.name.endsWith(".data.paradox.new") || f.name.endsWith(".data.paradox.new.partial") || f.name.endsWith(".data.paradox.partial")) }
                ?.forEach { it.delete() }
        }
    }

    /** Packs the disc data on this device again, the newer and smaller way. No disc needed. */
    fun shrinkDisc(gameId: String) {
        val st = _uiState.value
        val game = st.allGames.firstOrNull { it.id == gameId } ?: return
        val old = File(game.dataPackPath ?: return)
        if (st.discBuild != null || !game.dataPackOld) return
        if (st.updates.running != null) { showBanner("Wait until the download is done."); return }
        // Never more than the old one, and it is only taken away once the new one is finished.
        if ((old.parentFile?.usableSpace ?: 0L) < old.length() + (64L shl 20)) {
            showBanner("This needs ${formatByteSize(old.length())} free for a moment.")
            return
        }
        sounds.playConfirm()
        viewModelScope.launch(Dispatchers.IO) {
            dataPins.settle(game.id, old.path)
            val root = dataPins.rootOf(game.id)
            if (root.isEmpty()) { showBanner("This disc data was not built on this device. Remove it, then add your disc."); return@launch }
            val spec = JSONObject().put("game", game.id).put("title", game.title).put("repack", root)
            val before = old.length()
            val error = packDisc(DiscBuild(game.id, old.path, 0, before, again = true), old, spec)
            showBanner(when {
                error == null -> "Done. ${formatByteSize((before - old.length()).coerceAtLeast(0))} free again, nothing lost."
                error.contains("cancelled") -> "Stopped. Nothing was changed."
                else -> "Could not make it smaller: $error"
            })
        }
    }

    /** Shows how far the native side is with a disc or a copy, until it is cancelled. */
    private fun watchDisc() = viewModelScope.launch {
        while (true) {
            delay(500)
            val p = NativePortBridge.nativeDiscProgress()
            _uiState.update { s -> s.discBuild?.let { s.copy(discBuild = it.copy(done = p[0], total = if (p[1] > 0) p[1] else it.total)) } ?: s }
        }
    }

    /** Runs [job] into a new file and puts it at [out] when it is complete. Returns why it failed. */
    private suspend fun packDisc(job: DiscBuild, out: File, spec: JSONObject): String? {
        _uiState.update { it.copy(discBuild = job) }
        val made = File(out.path + ".new")
        val poll = watchDisc()
        val error = runCatching { NativePortBridge.nativeDiscBuild(job.image, made.absolutePath, spec.toString()) }
            .getOrElse { it.message ?: "failed" }
            ?: if (dataPins.replace(job.gameId, made, out)) null else "the new file could not be put in place"
        if (error != null) made.delete()
        poll.cancel()
        applyScan(scan(settings()))
        _uiState.update { it.copy(discBuild = null) }
        return error
    }

    /** Deletes what was made from the player's disc. Whoever calls this has asked twice. */
    fun removeDiscNow(gameId: String) {
        val g = _uiState.value.allGames.firstOrNull { it.id == gameId } ?: return
        val path = g.dataPackPath ?: return
        viewModelScope.launch(Dispatchers.IO) {
            arrivals.gone(gameId, File(path), elsewhere.files())
            val ok = File(path).delete()
            applyScan(scan(settings()))
            showBanner(when {
                !ok -> "The file could not be removed."
                g.requiresCopy.isNotBlank() -> "Your copy was removed. To play ${g.title} again, add it again."
                else -> "Its disc data was removed. To play ${g.title} again, add your disc."
            })
        }
    }

    /** Deletes the game's file. Whoever calls this has asked twice. */
    fun removeNow(gameId: String) {
        val g = _uiState.value.allGames.firstOrNull { it.id == gameId && !it.remote } ?: return
        val path = g.archivePath ?: return
        if (_uiState.value.updates.running == gameId) return showBanner("It is being updated. Pause that first.")
        viewModelScope.launch(Dispatchers.IO) {
            if (runnerAlive()) {
                showBanner("Close the game before removing it.")
                return@launch
            }
            arrivals.gone(gameId, File(path), elsewhere.files())
            val ok = File(path).delete()
            if (ok) {
                g.dataPackPath?.let { File(it).delete() }
                unpacked.clear(g.id)
                measureUnpacked()
                File(getApplication<Application>().cacheDir, "shaders/${g.id}").deleteRecursively()
            }
            // Half of an update is of no use without the game.
            if (ok) _uiState.value.updates.catalog?.entries?.firstOrNull { it.id == gameId }?.let { e -> updater.resumeTarget(e)?.let { updater.discard(e, it) } }
            val games = scan(settings())
            _uiState.update { s ->
                withLibrary(s, games, s.updates.catalog)
            }
            showBanner(if (ok) "${g.title} is removed. Your saves stay." else "The file could not be removed.")
        }
    }

    /** Zips the device facts, settings, games, recent crashes and logs, then opens the share sheet. */
    fun sendDebugReport() {
        val st = _uiState.value
        setProgressBanner("Building the debug report…")
        viewModelScope.launch(Dispatchers.IO) {
            // Whether a file is damaged is worth a few seconds.
            withTimeoutOrNull(30_000) { readingJob?.join() }
            val zip = runCatching {
                DebugLog.buildReport(getApplication(), st.capabilities, st.allGames,
                    prefs.all.filterKeys { !it.startsWith("variant:") } + wholeFiles.said(st.allGames.filter { !it.remote }.flatMap(::filesOf)), st.settings.debugLog)
            }
            clearProgressBanner()
            withContext(Dispatchers.Main) {
                zip.onSuccess { _events.value = LauncherEvent.ShareReport(it) }
                    .onFailure { showBanner("Could not make the report. ${Trouble.why(it)}") }
            }
        }
    }

    /** Opens a pre-filled GitHub issue (the player reviews it and submits with their own account). */
    fun reportOnGithub() {
        val repo = BuildConfig.ISSUES_REPO.trimEnd('/')
        if (!repo.startsWith("https://github.com/")) return
        val st = _uiState.value
        val ctx = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            val local = st.allGames.filter { !it.remote }
            val game = local.firstOrNull { it.id == prefs.getString("last_started", null) } ?: local.maxByOrNull { it.lastPlayedEpochMs }
            val gameLine = game?.let { "${it.title} ${it.version} (build ${it.build.take(12)})".trim() }.orEmpty()
            val device = DebugLog.deviceSummary(st.capabilities)
            val crash = runCatching { DebugLog.lastCrash(ctx) }.getOrDefault("")
            fun q(s: String) = URLEncoder.encode(s, "UTF-8")
            val url = "$repo/issues/new?template=bug.yml" +
                "&title=" + q("[Bug] " + (game?.title ?: "Launcher") + ": ") +
                "&game=" + q(gameLine) + "&device=" + q(device) + (if (crash.isNotBlank()) "&crash=" + q(crash) else "")
            withContext(Dispatchers.Main) { openLink(url) }
        }
    }

    fun clearDebugLogs() {
        DebugLog.clear(getApplication())
        showBanner("Debug logs deleted.")
    }

    fun cancelDiscBuild() {
        sounds.playBack()
        stopPieces.set(true)
        NativePortBridge.nativeDiscCancel()
    }

    // ---- The launcher updating itself -------------------------------------------------------

    /** SHA-256 and signers of the installed APK. Reads ~10 MB once: call off the main thread. */
    private fun ownApkInfo(): Pair<String, List<String>> = ownApk ?: run {
        val apk = File(getApplication<Application>().applicationInfo.sourceDir)
        (FeedClient.hex(LauncherUpdate.sha256(apk)) to ApkFile.read(apk).signers).also { ownApk = it }
    }

    private fun launcherOffer(cat: Catalog): LauncherOffer? {
        // The players' build would take away what an own build can, and a trial copy has another name: the update would go over the launcher beside it.
        if (BuildConfig.OWN || BuildConfig.TRIAL) return null
        val (sha, signers) = runCatching { ownApkInfo() }
            .onFailure { Log.w("Paradox", "Could not inspect own APK", it) }
            .getOrDefault("" to emptyList())
        return LauncherUpdate.offer(cat, packageName, installedVersion.first, sha.ifBlank { null }, signers)
    }

    private fun launcherApk(entry: CatalogEntry) = File(launcherApkDir, "launcher-${entry.versionCode}.apk")

    /** versionCode of a file in [launcherApkDir] (its `.partial` too), or null. */
    private fun launcherApkCode(f: File) = f.name.substringBefore(".apk").substringAfterLast("-").toLongOrNull()

    /** The offered build is downloaded and was verified: the next press installs it. */
    private fun launcherReady(offer: LauncherOffer?): Boolean = offer != null &&
        prefs.getString("launcher_apk_verified", null) == offer.entry.sha256 &&
        launcherApk(offer.entry).let { it.isFile && it.length() == offer.entry.size }

    /** At start: after an update, say so, and drop downloads this build no longer needs. */
    private fun finishLauncherUpdate() {
        val pending = prefs.getLong("launcher_pending_install", 0L)
        if (pending > 0 && installedVersion.first >= pending) {
            prefs.edit().remove("launcher_pending_install").remove("launcher_apk_verified").apply()
            showBanner("Paradoxity Launcher updated to ${installedVersion.second}.")
        }
        launcherApkDir.listFiles()?.forEach { f ->
            val code = launcherApkCode(f)
            if (code == null || code <= installedVersion.first) f.delete()
        }
    }

    /**
     * Downloads the offered launcher build (only the pieces the installed APK lacks), checks it
     * and installs it. When it is already downloaded, installs it.
     */
    fun startLauncherUpdate() {
        val st = _uiState.value
        val offer = st.updates.launcher ?: return
        val catalog = st.updates.catalog ?: return
        if (offer.foreignSigner) {
            showBanner("This launcher build is signed with another certificate; Android would refuse it.")
            return
        }
        if (st.updates.launcherReady) {
            installLauncher()
            return
        }
        if (st.updates.running != null) {
            showBanner("Another download is running.")
            return
        }
        val entry = offer.entry
        updateCancel.set(false)
        _uiState.update { it.copy(updates = it.updates.copy(running = entry.id, progress = UpdateProgress(UpdatePhase.PREPARING, 0, 1))) }
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            val target = launcherApk(entry)
            // Downloads of other builds that were never installed.
            launcherApkDir.listFiles()?.filter { launcherApkCode(it) != entry.versionCode }?.forEach { it.delete() }
            val result = runCatching {
                val (sha, signers) = ownApkInfo()
                val r = updater.run(
                    catalog, entry, File(app.applicationInfo.sourceDir), sha, target,
                    onProgress = { p -> _uiState.update { s -> s.copy(updates = s.updates.copy(progress = p)) } },
                    cancelled = { updateCancel.get() }
                )
                try {
                    LauncherUpdate.verify(target, entry, app.packageName, installedVersion.first, signers)
                } catch (e: Exception) {
                    target.delete()
                    throw e
                }
                r
            }
            result.onSuccess { prefs.edit().putString("launcher_apk_verified", entry.sha256).apply() }
            val canResume = result.isFailure && updater.hasResumable(entry, target)
            _uiState.update { s ->
                s.copy(updates = s.updates.copy(
                    running = null, progress = null, launcherReady = result.isSuccess,
                    resumable = if (canResume) s.updates.resumable + entry.id else s.updates.resumable - entry.id
                ))
            }
            result.onSuccess {
                showBanner("${entry.title} ${entry.version} is loaded. Android asks before it is installed.")
                installLauncher()
            }.onFailure { e ->
                showBanner(if (e is UpdateCancelled) "Download paused. It goes on where it stopped." else "Launcher not updated. ${Trouble.why(e)}")
            }
            troubled(entry.id, result.exceptionOrNull())
            updateEnded(result.exceptionOrNull() is UpdateCancelled)
        }
    }

    /** The player is at Android's page about installing apps. */
    private var installWhenAllowed = false

    /** Hands the downloaded launcher to Android's installer, after checking it once more. */
    fun installLauncher() {
        val st = _uiState.value
        val offer = st.updates.launcher ?: return
        if (st.updates.installing) return
        val app = getApplication<Application>()
        if (!LauncherInstaller.allowed(app)) {
            installWhenAllowed = true
            showBanner("Allow Paradox to install apps, then come back. The update goes on by itself.")
            emit(LauncherEvent.AllowInstalls)
            return
        }
        sounds.playConfirm()
        _uiState.update { it.copy(updates = it.updates.copy(installing = true)) }
        viewModelScope.launch(Dispatchers.IO) {
            val apk = launcherApk(offer.entry)
            val checked = runCatching {
                LauncherUpdate.verify(apk, offer.entry, app.packageName, installedVersion.first, ownApkInfo().second)
            }
            if (checked.isFailure) {
                apk.delete()
                prefs.edit().remove("launcher_apk_verified").apply()
                _uiState.update { it.copy(updates = it.updates.copy(installing = false, launcherReady = false)) }
                troubled(offer.entry.id, checked.exceptionOrNull())
                showBanner("Launcher not updated. ${Trouble.why(checked.exceptionOrNull())}")
                return@launch
            }
            prefs.edit().putLong("launcher_pending_install", offer.entry.versionCode).apply()
            runCatching { LauncherInstaller.install(app, apk) }
                .onSuccess { showBanner("Installing ${offer.entry.title} ${offer.entry.version}. The launcher closes while Android replaces it; open it again afterwards.") }
                .onFailure { e ->
                    _uiState.update { it.copy(updates = it.updates.copy(installing = false)) }
                    troubled(offer.entry.id, e)
                    showBanner("Launcher not updated. ${Trouble.why(e)}")
                }
        }
    }

    private fun onInstallResult(r: InstallResult) {
        LauncherInstaller.results.value = null
        when {
            r.waitingForUser -> showBanner("Confirm the launcher update in Android's dialog.")
            // Android usually closes the launcher before this arrives; the next start says so.
            r.succeeded -> _uiState.update { it.copy(updates = it.updates.copy(installing = false)) }
            else -> {
                _uiState.update { it.copy(updates = it.updates.copy(installing = false)) }
                Log.w("Paradox", "install result: ${r.message}")
                showBanner("Launcher not updated. Android did not install it.")
            }
        }
    }

    fun refreshSaveInfo(gameId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val vault = saveVault()
            val snaps = runCatching { vault.snapshots(gameId) }.getOrDefault(emptyList())
            val info = SaveInfo(vault.hasLocalSaves(gameId), snaps.size, snaps.firstOrNull()?.time)
            _uiState.update { it.copy(saveInfo = it.saveInfo + (gameId to info)) }
        }
    }

    // ---- Device tuning: graphics presets (port.json `tuning`) picked for this phone ----------------

    private val tuningPrefs = app.getSharedPreferences("paradox_tuning", Context.MODE_PRIVATE)

    /**
     * This phone's CPU/GPU scores (chip table + core types), computed once. Each game's graphics
     * preset (port.json `tuning`) comes from them before its first launch: nothing to run or watch.
     */
    val deviceProfile: DeviceProfile by lazy {
        DeviceProfiles.detect(_uiState.value.capabilities.gpuRenderer)
    }

    /** The player's own pick, or null for automatic. */
    fun presetPick(gameId: String): String? = tuningPrefs.getString("pick:$gameId", null)

    fun setPresetPick(gameId: String, id: String?) {
        tuningPrefs.edit().apply { if (id == null) remove("pick:$gameId") else putString("pick:$gameId", id) }.apply()
        _uiState.update { it.copy(tuningVersion = it.tuningVersion + 1) }
    }

    /** Port options for a launch: the active preset's values, then the player's own (which win). */
    fun launchTweaks(game: GameEntry): Map<String, String> = tuner().launchTweaks(game, tunedOf(game)) +
        prefs.getInt("memory_ends:${game.id}", 0).let { if (it > 0 && game.lessMemory) mapOf("memory_ends" to "$it") else emptyMap() }

    /** What the launcher itself applies: a game's own resolution and frame rate settings come first. */
    fun launchProfile(game: GameEntry): GameProfile = tuner().launchProfile(game, tunedOf(game))

    /** Which of the launcher's presets was picked (two can have the same values); null for the defaults of all games. */
    fun quickPick(gameId: String?): String? = tuningPrefs.getString("quick:${gameId ?: "*"}", null)

    private fun rememberQuick(gameId: String?, id: String?) =
        tuningPrefs.edit().apply { "quick:${gameId ?: "*"}".let { if (id == null) remove(it) else putString(it, id) } }.apply()

    /** The preset every game starts from. */
    fun pickQuickPreset(preset: QuickPreset) {
        rememberQuick(null, preset.id)
        val s = _uiState.value.settings
        updateSettings(s.copy(globalProfile = preset.values.entries.fold(s.globalProfile) { gp, (k, v) -> ProfileStore.apply(gp, k, v) }))
    }

    /** Off also switches off what was only reachable there. */
    fun setDeveloperOptions(on: Boolean) {
        val s = _uiState.value.settings
        updateSettings(if (on) s.copy(developerOptions = true) else s.copy(developerOptions = false, developerBridge = false, deviceClass = null))
    }

    fun launchExtras(game: GameEntry): Map<String, String> {
        val p = deviceProfile
        val m = mutableMapOf(
            "device.gpu_score" to p.gpuScore.toString(), "device.cpu_score" to p.cpuScore.toString(), "last.end" to prefs.getString("last_end", "").orEmpty(),
            "device.fast_cores" to p.fastCores.toString(), "device.soc" to p.soc
        )
        tuner().activePreset(game, tunedOf(game))?.let { m["preset"] = it.id }
        return m
    }

    /** After a play session: snapshot the game's saves if anything changed. */
    fun onGameSessionEnded(gameId: String) {
        DebugLog.endSession()
        backupJob = viewModelScope.launch(Dispatchers.IO) {
            runCatching { saveVault().backup(gameId) }
                .onFailure { Log.w("Paradox", "Auto save backup failed for $gameId", it) }
            refreshSaveInfo(gameId)
            saves.cloud.ended(gameId)
        }
        resumeAfterPlay?.let { id ->
            resumeAfterPlay = null
            viewModelScope.launch {
                // The paused download's job ends on its own; then the same download picks up.
                withTimeoutOrNull(10_000) { uiState.first { it.updates.running == null } }
                pausedForPlay = false
                startUpdate(id)
            }
        }
    }

    fun backupSaves(gameId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val snap = runCatching { saveVault().backup(gameId, SaveVault.REASON_MANUAL, force = true) }
            val saved = snap.getOrNull()
            refreshSaveInfo(gameId)
            showBanner(when {
                snap.isFailure -> "Not backed up. ${Trouble.why(snap.exceptionOrNull())}"
                saved == null -> "Nothing saved yet for this game."
                else -> saves.backedUp(gameId)
            })
        }
    }

    fun runnerAlive(): Boolean {
        val am = getApplication<Application>().getSystemService(ActivityManager::class.java) ?: return false
        return am.runningAppProcesses.orEmpty().any { it.processName.endsWith(":port_runner") }
    }

    // ---- The player and their friends (social/LauncherPeople) -----------------------------------

    val people by lazy { LauncherPeople(this, getApplication(), prefs, viewModelScope) }

    /** The backups, the cloud and files with saves (saves/LauncherSaves). */
    val numbers by lazy { com.paradox.launcher.play.LauncherNumbers(this, getApplication(), prefs, viewModelScope) }
    val saves by lazy { LauncherSaves(this, getApplication(), prefs, viewModelScope) }
    fun showCloud(all: Map<String, CloudState>) = _uiState.update { it.copy(cloud = all) }
    /** The achievements the player has in a game. */
    fun goalsOf(id: String): JSONObject = playStore.record(id).toJson().getJSONObject("unlocked")
    /** What another device knew about it. */
    fun learn(id: String, goals: JSONObject, minutes: Int) {
        playStore.learn(id, goals)
        val record = playStore.record(id)
        updateGame(id) { it.copy(playtimeMinutes = maxOf(it.playtimeMinutes, minutes), play = record, achievements = it.achievements.with(record)) }
    }
    /** Something that takes a moment. Null: it is over. */
    fun tell(message: String?) = if (message == null) clearProgressBanner() else setProgressBanner(message)

    fun showMe(p: PlayerProfile) = _uiState.update { it.copy(profile = p) }
    fun showSocial(s: Social) = _uiState.update { it.copy(social = s) }
    fun startById(id: String, visit: String = "") { _uiState.value.allGames.firstOrNull { it.id == id && !it.remote }?.let { launch(it, false, visit) } }

    // ---- What the shell asks (shell/Shell) -------------------------------------------------------

    /** One of each game: of a group's versions the one the player picked, else the one played last. */
    fun onePerGame(games: List<GameEntry>): List<GameEntry> = games.groupBy { it.groupKey }.values.map { vs ->
        if (vs.size == 1) vs[0]
        else vs.firstOrNull { it.id == prefs.getString("variant:${it.group}", null) } ?: vs.maxBy { it.lastPlayedEpochMs }
    }

    // ---- Filtering, paths, prefs ---------------------------------------------------------------

    private fun applyFilterAndSort(
        games: List<GameEntry>,
        filter: LibraryFilter,
        sort: LibrarySort,
        query: String = "",
        keep: List<GameEntry>? = null
    ): List<GameEntry> {
        // One cover per game.
        val games = onePerGame(games)
        // Editing a game must not reorder the shelf under the cursor.
        if (keep != null && keep.size == games.size && query.isBlank()) {
            val byId = games.associateBy { it.id }
            val kept = keep.mapNotNull { byId[it.id] }
            if (kept.size == keep.size) return kept
        }
        val filtered = when (filter) {
            LibraryFilter.ALL -> games
            LibraryFilter.FAVORITES -> games.filter { it.isFavorite }
            LibraryFilter.RECENT -> games.filter { it.lastPlayedEpochMs > 0L }
        }.let { list ->
            val q = query.trim().lowercase(Locale.ROOT)
            if (q.isEmpty()) list
            else list.filter { it.title.lowercase(Locale.ROOT).contains(q) || it.developer.lowercase(Locale.ROOT).contains(q) }
        }
        return when (sort) {
            LibrarySort.TITLE -> filtered.sortedBy { it.title.lowercase(Locale.ROOT) }
            LibrarySort.LAST_PLAYED -> filtered.sortedByDescending { it.lastPlayedEpochMs }
            LibrarySort.PLAYTIME -> filtered.sortedByDescending { it.playtimeMinutes }
        }
    }

    private fun buildDefaultContentPaths(app: Application, sdRoot: String?): List<String> {
        val list = mutableListOf<String>()
        app.getExternalFilesDir("ports")?.let { it.mkdirs(); list += it.absolutePath }
        @Suppress("DEPRECATION")
        val ext = Environment.getExternalStorageDirectory()
        list += File(ext, BuildConfig.GAMES).absolutePath
        if (sdRoot != null) list += File(sdRoot, BuildConfig.GAMES).absolutePath
        return list.distinct()
    }

    private inline fun <reified E : Enum<E>> pref(key: String, default: E): E =
        runCatching { enumValueOf<E>(prefs.getString(key, default.name)!!) }.getOrDefault(default)

    private fun loadMotion(): UiMotion = when {
        prefs.contains("motion") -> pref("motion", UiMotion.AUTO)
        prefs.getBoolean("reduce_motion", false) -> UiMotion.OFF
        else -> UiMotion.AUTO
    }

    private fun loadSettings(defaultPaths: List<String>): LauncherSettings {
        val raw = runCatching { JSONObject(prefs.getString("global_profile", "{}")!!) }.getOrDefault(JSONObject())
        var globalProfile = runCatching { ProfileStore.decodeProfile(raw) }.getOrDefault(GameProfile())
        // The old launcher-wide power profile becomes the global Power mode (unless turbo already did).
        if (!raw.has(ProfileKeys.POWER) && !raw.optBoolean(ProfileKeys.TURBO, false)) {
            prefs.getString("power_profile", null)?.let { old ->
                runCatching { PowerProfile.valueOf(old) }.getOrNull()?.let { globalProfile = globalProfile.copy(powerMode = it) }
            }
        }
        val extra = prefs.getString("extra_paths", "")!!.split('\n').filter { it.isNotBlank() }
        _uiState.update {
            it.copy(activeFilter = pref("filter", LibraryFilter.ALL), activeSort = pref("sort", LibrarySort.TITLE))
        }
        val glyphStyle = pref("glyph_style", ButtonGlyphStyle.XBOX)
        val glyphAuto = prefs.getBoolean("glyph_auto", true)
        // Keep globalProfile.buttonLayout synced with Global Controls -> Button layout, and drop legacy demo tweaks.
        val legacyDemoTweaks = mapOf("r_shadows" to "medium", "r_fov" to "85", "r_anisotropy" to "8x")
        globalProfile = globalProfile.copy(
            driverId = "global",
            buttonLayout = if (glyphAuto) null else glyphStyle,
            portTweaks = if (globalProfile.portTweaks == legacyDemoTweaks) emptyMap() else globalProfile.portTweaks
        )
        return LauncherSettings(
            globalDriverId = prefs.getString("global_driver", "stock_vulkan") ?: "stock_vulkan",
            glyphStyle = glyphStyle,
            glyphAuto = glyphAuto,
            confirmButton = pref("confirm_button", ConfirmButton.BOTTOM),
            nintendoColors = pref("nintendo_colors", NintendoColors.BIT16),
            oledPureBlack = prefs.getBoolean("oled_black", false),
            uiSoundsEnabled = prefs.getBoolean("ui_sounds", true),
            // Nothing moves behind the text unless the player wants it.
            debugLog = prefs.getBoolean("debug_log", false),
            vfsCacheBudgetMb = prefs.getInt("vfs_cache_mb", 0),
            contentPaths = defaultPaths,
            motion = loadMotion(),
            deviceClass = prefs.getString("device_class", null)?.let { runCatching { DeviceTier.valueOf(it) }.getOrNull() },
            repeatInitialMs = prefs.getInt("repeat_initial_ms", 290),
            developerBridge = prefs.getBoolean("developer_bridge", false),
            developerOptions = prefs.getBoolean("developer_options", prefs.getBoolean("developer_bridge", false) || prefs.contains("device_class")),
            showDemoEntries = prefs.getBoolean("demo_entries", true),
            extraContentPaths = extra,
            autoUpdateCheck = prefs.getBoolean("auto_update_check", true),
            autoUpdateGames = prefs.getBoolean("auto_update_games", true),
            takeArrivals = prefs.getBoolean("take_arrivals", true),
            globalProfile = globalProfile,
            titleMusic = prefs.getBoolean("title_music", true),
            dress = prefs.getBoolean("dress", true),
            ticks = prefs.getBoolean("ticks", true)
        )
    }

    private fun saveSettings(s: LauncherSettings) {
        val gp = ProfileStore.encodeProfile(s.globalProfile)
        val e = prefs.edit()
            .putString("global_driver", s.globalDriverId)
            .putBoolean("glyph_auto", s.glyphAuto)
            .putString("confirm_button", s.confirmButton.name)
            .putString("nintendo_colors", s.nintendoColors.name)
            .putBoolean("oled_black", s.oledPureBlack)
            .putBoolean("ui_sounds", s.uiSoundsEnabled)
            .putBoolean("debug_log", s.debugLog)
            .putInt("vfs_cache_mb", s.vfsCacheBudgetMb)
            .putString("motion", s.motion.name)
            .putInt("repeat_initial_ms", s.repeatInitialMs)
            .putBoolean("developer_bridge", s.developerBridge)
            .putBoolean("developer_options", s.developerOptions)
            .putBoolean("title_music", s.titleMusic)
            .putBoolean("dress", s.dress)
            .putBoolean("ticks", s.ticks)
            .putBoolean("demo_entries", s.showDemoEntries)
            .putBoolean("auto_update_check", s.autoUpdateCheck)
            .putBoolean("auto_update_games", s.autoUpdateGames)
            .putBoolean("take_arrivals", s.takeArrivals)
            .putString("extra_paths", s.extraContentPaths.joinToString("\n"))
            .putString("global_profile", gp.toString())
        if (!s.glyphAuto) e.putString("glyph_style", s.glyphStyle.name)
        if (s.deviceClass == null) e.remove("device_class") else e.putString("device_class", s.deviceClass.name)
        // Settings that no longer exist.
        for (k in listOf("power_profile", "vhs", "boot_sting", "layout_mode", "cover_confirm", "fanart_tinted", "reduce_motion", "look", "trailers", "trailers_new", "new_launcher", "black_start", "theme", "scanlines")) e.remove(k)
        e.apply()
    }
}
