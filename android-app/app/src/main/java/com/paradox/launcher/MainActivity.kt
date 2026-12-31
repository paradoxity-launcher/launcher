// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.input.InputManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.paradox.launcher.audio.Sfx
import com.paradox.launcher.data.Trouble
import com.paradox.launcher.debug.DebugLog
import com.paradox.launcher.gpack.GpackReader
import com.paradox.launcher.hardware.HardwareCapabilityEngine
import com.paradox.launcher.input.ControllerCheck
import com.paradox.launcher.input.ControllerDetector
import com.paradox.launcher.input.HoldRepeater
import com.paradox.launcher.input.KeyboardSticks
import com.paradox.launcher.input.stickKey
import com.paradox.launcher.library.ArtSlot
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.ProfileKeys
import com.paradox.launcher.parts.Hands
import com.paradox.launcher.parts.LocalHands
import com.paradox.launcher.parts.ScreenReaderState
import com.paradox.launcher.places.CheckView
import com.paradox.launcher.runner.LaunchConfig
import com.paradox.launcher.runner.PortRunnerActivity
import com.paradox.launcher.settings.storageGranted
import com.paradox.launcher.shell.LocalRoom
import com.paradox.launcher.shell.ShellView
import com.paradox.launcher.shell.Stage
import com.paradox.launcher.skin.LocalSkin
import com.paradox.launcher.skin.SignSet
import com.paradox.launcher.ui.theme.ParadoxTokens.House
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private val viewModel: ParadoxViewModel by viewModels()
    private lateinit var hold: HoldRepeater
    private lateinit var screenReader: ScreenReaderState
    /** Pad the open controller check is about, or -1. */
    private var checkDeviceId = -1

    private var pendingLaunch: String? = null
    private var storageNagged = false
    private var modTargetGame: String? = null

    private var inputManager: InputManager? = null
    private var lastDeviceId = -1
    private val detected = HashMap<Int, ControllerDetector.Result>()
    /** Devices already considered for the controller check this session. */
    private val checkOffered = HashSet<Int>()
    private var heldStick = 0
    private val keysSeenDown = mutableSetOf<Int>()
    private var leftTouchModeAtMs = -1L

    private val modPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val gameId = modTargetGame
        if (uri != null) viewModel.bring.open(uri, gameId)
    }
    private val gamePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.bring.open(uri)
    }
    private val driverPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) viewModel.driverPicked(uri) }
    private val discPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val gameId = discTargetGame
        if (uri != null) viewModel.bring.open(uri, gameId)
    }
    private var discTargetGame: String? = null
    private var artTarget: Pair<String, ArtSlot>? = null
    private val artPicker = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val (gameId, slot) = artTarget ?: return@registerForActivityResult
        if (uri != null) viewModel.artPicked(gameId, slot, uri)
    }
    private val photoPicker = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) viewModel.people.photoPicked(uri) }
    private val idPlacePicker = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri -> viewModel.people.placePicked(uri) }
    private val savesPlacePicker = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri -> viewModel.saves.placePicked(uri) }
    private val idFilePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> viewModel.people.filePicked(uri) }
    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@registerForActivityResult
        val path = treeToPath(uri)
        if (path != null) viewModel.addContentFolder(path)
        else viewModel.showBanner("That folder isn't on local storage. Pick one on internal storage or the SD card.")
    }

    private val inputListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) {
            InputDevice.getDevice(deviceId)?.takeIf { ControllerDetector.isGamepad(it) }?.let {
                viewModel.people.seats.connect(it)
                viewModel.people.players.look()
                lastDeviceId = deviceId
                noteController(it)
            }
        }
        override fun onInputDeviceChanged(deviceId: Int) { detected.remove(deviceId) }
        override fun onInputDeviceRemoved(deviceId: Int) {
            detected.remove(deviceId)
            viewModel.people.seats.gone(deviceId)
            viewModel.people.players.look()
            // A check for a pad that was just unplugged can't be answered: close it, unmarked,
            // so it comes back when that pad is plugged in again.
            if (deviceId == checkDeviceId) {
                checkDeviceId = -1
                if (viewModel.uiState.value.controllerCheck?.done == false) viewModel.closeControllerCheck()
            }
            if (deviceId == lastDeviceId) lastDeviceId = -1
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (secondWindow()) return
        modTargetGame = savedInstanceState?.getString(STATE_MOD_TARGET)
        discTargetGame = savedInstanceState?.getString(STATE_DISC_TARGET)
        artTarget = savedInstanceState?.getString(STATE_ART_TARGET)?.let { s -> runCatching { s.substringAfter('|') to ArtSlot.valueOf(s.substringBefore('|')) }.getOrNull() }
        enterImmersiveMode()
        hold = HoldRepeater(lifecycleScope)
        viewModel.setTouchMode(window.decorView.isInTouchMode)
        window.decorView.viewTreeObserver.addOnTouchModeChangeListener { inTouchMode ->
            if (!inTouchMode) leftTouchModeAtMs = SystemClock.uptimeMillis()
            viewModel.setTouchMode(inTouchMode)
        }
        inputManager = getSystemService(InputManager::class.java)?.also {
            it.registerInputDeviceListener(inputListener, Handler(Looper.getMainLooper()))
        }
        // Label prompts from the pad that is already there (the built-in one of a handheld) at start.
        val pads = InputDevice.getDeviceIds().toList().mapNotNull { InputDevice.getDevice(it) }.filter { ControllerDetector.isGamepad(it) }
        pads.forEach(viewModel.people.seats::connect)
        pads.firstOrNull()?.let { lastDeviceId = it.id; noteController(it) }

        if (savedInstanceState == null) { handleBridgeIntent(intent); takeBrought(intent) }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.events.collect { ev ->
                    if (ev != null) {
                        viewModel.consumeEvent()
                        handleEvent(ev)
                    }
                }
            }
        }

        screenReader = ScreenReaderState(this)
        setContent {
            val state by viewModel.uiState.collectAsState()
            val s = state.settings
            // Keep the screen (and so the download) awake while an update runs.
            val updating = state.updates.running != null
            LaunchedEffect(updating) {
                if (updating) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            // Without a screen reader the semantics tree is collapsed: see ScreenReaderState.
            val reader by screenReader.active
            Box(if (reader) Modifier.fillMaxSize() else Modifier.fillMaxSize().clearAndSetSemantics { }) {
                ShellView(viewModel.shell, state, viewModel)
                state.controllerCheck?.let { check ->
                    CompositionLocalProvider(LocalSkin provides viewModel.shell.places.top.look, LocalHands provides Hands(SignSet.of(check.style), state.touchMode), LocalRoom provides if (s.oledPureBlack) Color.Black else House.room) {
                        Stage { CheckView(check, viewModel::checkPickAt, viewModel::skipControllerCheck) }
                    }
                }
            }
        }
        // Compose paints the whole screen; the window's own black fill would be one more
        // full-screen layer on every frame.
        window.setBackgroundDrawable(null)
    }

    override fun onResume() {
        super.onResume()
        viewModel.inFront = true
        enterImmersiveMode()
        screenReader.refresh()
        viewModel.refreshCapabilities()
        pendingLaunch?.let { id ->
            viewModel.onGameSessionEnded(id)
            pendingLaunch = null
        }
        if (!storageGranted() && !storageNagged) {
            storageNagged = true
            // Without any game the page in front says it, with the button for it.
            lifecycleScope.launch {
                if (viewModel.uiState.first { it.loaded }.allGames.any { !it.remote }) viewModel.showBanner("Paradox may not use your files yet. Its own page has the button for it.")
            }
        }
    }

    override fun onPause() {
        hold.release()
        viewModel.layers.forget()
        viewModel.inFront = false
        super.onPause()
    }

    /** Android tells about every change of the battery, and the state right now when this is registered. */
    private val batteryListener = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val (percent, charging) = HardwareCapabilityEngine.battery(intent)
            viewModel.onBattery(percent, charging)
        }
    }

    override fun onStart() {
        super.onStart()
        registerReceiver(batteryListener, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        viewModel.onScreen(true)
    }

    override fun onStop() {
        unregisterReceiver(batteryListener)
        viewModel.onScreen(false)
        super.onStop()
    }

    @Suppress("DEPRECATION")    // Android 14 dropped the finer levels; older phones still send them.
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW && level != TRIM_MEMORY_UI_HIDDEN) viewModel.onMemoryPressure(level >= TRIM_MEMORY_RUNNING_CRITICAL)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_MOD_TARGET, modTargetGame)
        outState.putString(STATE_DISC_TARGET, discTargetGame)
        outState.putString(STATE_ART_TARGET, artTarget?.let { "${it.second.name}|${it.first}" })
    }

    override fun onDestroy() {
        inputManager?.unregisterInputDeviceListener(inputListener)
        if (::screenReader.isInitialized) screenReader.release()
        super.onDestroy()
    }

    /**
     * There is one launcher window, at the bottom, and a running game above it. When something opens
     * the launcher again (its icon, another app), this window steps aside: the game stays as it is.
     * Only a request for a game closes it, and starts the launcher anew.
     */
    private fun secondWindow(): Boolean {
        if (isTaskRoot) return false
        val inside = getSystemService(android.app.ActivityManager::class.java).appTasks.any { t ->
            runCatching { t.taskInfo }.getOrNull()?.let { @Suppress("DEPRECATION") (it.id == taskId) && it.baseActivity?.className == MainActivity::class.java.name } == true
        }
        if (inside && intent?.action == ACTION_BRING) android.widget.Toast.makeText(this, "Close the game first, then open the file again.", android.widget.Toast.LENGTH_LONG).show()
        if (!inside || intent?.action == ACTION_OPEN_GAME) {
            // Inside: for that request. Else this is among another app's windows: open as an app of its own.
            startActivity(Intent(intent).setClass(this, MainActivity::class.java).setFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or if (inside) Intent.FLAG_ACTIVITY_CLEAR_TASK else 0))
        }
        finish()
        return true
    }

    // ---- Events from the ViewModel -----------------------------------------------------------

    private fun handleEvent(ev: LauncherEvent) {
        when (ev) {
            is LauncherEvent.Launch -> launchGame(ev.game, ev.withoutMods, ev.visit)
            is LauncherEvent.ImportMod -> {
                modTargetGame = ev.gameId
                modPicker.launch(arrayOf("*/*"))
            }
            LauncherEvent.ImportGame -> gamePicker.launch(arrayOf("*/*"))
            LauncherEvent.AddFolder -> folderPicker.launch(null)
            LauncherEvent.PickDriver -> driverPicker.launch(arrayOf("*/*"))
            is LauncherEvent.OpenUrl -> runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ev.url)).addCategory(Intent.CATEGORY_BROWSABLE))
            }.onFailure { viewModel.showBanner("No browser to open ${ev.url}") }
            is LauncherEvent.ShareReport -> runCatching {
                val uri = FileProvider.getUriForFile(this, "$packageName.reports", ev.file)
                val send = Intent(Intent.ACTION_SEND).setType("application/zip")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .putExtra(Intent.EXTRA_SUBJECT, "Paradox debug report (${Build.MANUFACTURER} ${Build.MODEL})")
                    .putExtra(Intent.EXTRA_TEXT, "Paradox debug report from a ${Build.MANUFACTURER} ${Build.MODEL}. What happened: ")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                startActivity(Intent.createChooser(send, "Send debug report"))
            }.onFailure { viewModel.showBanner("Could not share the report. ${Trouble.why(it)}") }
            is LauncherEvent.PickDisc -> {
                discTargetGame = ev.gameId
                discPicker.launch(arrayOf("*/*"))
            }
            is LauncherEvent.PickArt -> {
                artTarget = ev.gameId to ev.slot
                artPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
            LauncherEvent.PickPhoto -> photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            is LauncherEvent.SaveId -> idPlacePicker.launch(ev.fileName)
            is LauncherEvent.SaveSaves -> savesPlacePicker.launch(ev.fileName)
            LauncherEvent.OpenId -> idFilePicker.launch(arrayOf("*/*"))
            LauncherEvent.GrantStorage -> requestAllFilesAccess()
            LauncherEvent.AllowInstalls -> runCatching {
                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            }
        }
    }

    private fun requestAllFilesAccess() {
        if (Build.VERSION.SDK_INT < 30) return
        runCatching {
            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
        }.onFailure {
            runCatching { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
        }
    }

    private fun volumeFile(id: String): File {
        val volume = id.substringBefore(':')
        val rel = id.substringAfter(':', "")
        @Suppress("DEPRECATION")
        val root = if (volume.equals("primary", true)) Environment.getExternalStorageDirectory() else File("/storage/$volume")
        return File(root, rel)
    }

    /** A picked file's path on shared storage (the disc builder reads it directly, with All-files access). */
    /** `primary:ParadoxGames` → /storage/emulated/0/ParadoxGames; `ABCD-1234:x` → /storage/ABCD-1234/x. */
    private fun treeToPath(uri: Uri): String? = runCatching {
        volumeFile(DocumentsContract.getTreeDocumentId(uri)).absolutePath
    }.getOrNull()

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleBridgeIntent(intent)
        takeBrought(intent)
    }

    /** A file somebody opened with Paradox or shared to it ([com.paradox.launcher.bring.BringActivity]). Only once: the screen may be made anew. */
    private fun takeBrought(intent: Intent?) {
        if (intent?.action != ACTION_BRING) return
        val uri = intent.data ?: return
        setIntent(Intent(Intent.ACTION_MAIN))
        lifecycleScope.launch { viewModel.uiState.first { it.loaded }; viewModel.bring.open(uri) }
    }

    /** `com.paradox.action.OPEN_GAME` from a tool on the PC (adb `am start`). */
    private fun handleBridgeIntent(intent: Intent?) {
        if (intent?.action != ACTION_OPEN_GAME) return
        val id = intent.getStringExtra(EXTRA_BRIDGE_GAME_ID)?.takeIf { it.isNotBlank() } ?: return
        viewModel.openFromBridge(id, intent.getBooleanExtra(EXTRA_BRIDGE_LAUNCH, false))
    }

    private fun launchGame(game: GameEntry, withoutMods: Boolean, visit: String) {
        viewModel.sounds.play(Sfx.PLAY)
        val st = viewModel.uiState.value
        val driver = viewModel.resolveDriver(game)
        val p = viewModel.launchProfile(game)
        val layoutOverridden = ProfileKeys.LAYOUT in p.overrides
        val layout = p.buttonLayout ?: st.settings.glyphStyle
        val config = LaunchConfig(
            buttonLayout = layout,
            confirmSwapped = layout.confirmOnRight,
            stickDeadzone = p.stickDeadzone,
            adpf = p.powerMode.adpf,
            sustained = p.powerMode.sustained,
            preferEfficiency = p.powerMode.preferEfficiency,
            fpsCap = p.fpsCap,
            resolutionScale = p.resolutionScale,
            portHandlesSelectStart = game.portSettings.isNotEmpty(),
            // A game may write more into its log when the player wants logs kept.
            env = (if (st.settings.debugLog) mapOf("PARADOX_LOGS" to "1") else emptyMap()) + p.customEnvVars,
            tweaks = viewModel.launchTweaks(game),
            mods = if (withoutMods) emptyList() else LaunchConfig.modLayers(
                game.mods, layout, layout.confirmOnRight
            ),
            locale = Locale.getDefault().toLanguageTag(),
            displayFit = p.displayFit.name,
            touchMode = p.touchMode.name,
            byTouch = st.touchMode,
            nativeWidth = game.nativeWidth,
            nativeHeight = game.nativeHeight,
            swappedPads = st.osSwappedPads.toList(),
            checkedPads = viewModel.checkedPads().toList(),
            layoutAuto = p.buttonLayout == null && (layoutOverridden || st.settings.glyphAuto),
            // The layout decides Confirm now; true tells the runner that a Nintendo pad it switches to confirms on A.
            confirmRight = true,
            localPlayers = game.multiplayer?.takeIf { it.local }?.maxPlayers ?: 1,
            touchSkinPath = game.touchSkinPath,
            touchSkin = game.touchSkin,
            dataPack = game.dataPackPath.orEmpty(),
            dataPackRoot = viewModel.dataPins.rootOf(game.id),
            extra = viewModel.launchExtras(game),
            sounds = st.settings.uiSoundsEnabled,
            reduceMotion = viewModel.reduceMotion(st),
            playAt = viewModel.beginPlay(game, driver, withoutMods),
            startSeconds = game.startSeconds,
            padShapes = st.padShapes,
            network = st.updates.catalog?.network?.toString().orEmpty(),
            behind = st.updates.allBehind,
            nintendo = st.settings.nintendoColors.name,
            seats = viewModel.people.seats.seating(),
            touchSeat = viewModel.people.seats.touchSeat(),
            seatNames = viewModel.people.seatNames(),
            visit = visit,
            live = game.multiplayer?.live == true,
            player = if (game.multiplayer?.online == true) viewModel.people.name else "",
            cloud = if (visit.isEmpty()) viewModel.saves.forRunner(game.id) else "",
            cloudIn = game.cloud,
            clouds = viewModel.saves.goes(game.id),
            minutes = game.playtimeMinutes,
            dress = st.settings.dress,
            build = game.wears,
            ticks = st.settings.ticks
        )
        val intent = PortRunnerActivity.createIntent(
            context = this,
            gameId = game.id,
            gameTitle = game.title,
            engine = game.engine,
            archivePath = game.archivePath.orEmpty(),
            entryLib = game.entryLib,
            entrySymbol = game.entrySymbol,
            driverId = driver.id,
            driverName = driver.name,
            driverDir = driver.extractedDir,
            driverLib = driver.libraryName,
            presentMode = p.presentMode.envValue,
            fpsCap = p.fpsCap,
            resScale = p.resolutionScale,
            cacheMb = viewModel.effectiveVfsCacheMb(),
            gpuTurbo = p.powerMode.gpuTurbo,
            showHud = p.showPerfHud,
            config = config
        )
        pendingLaunch = game.id
        if (viewModel.settings().debugLog) DebugLog.startSession(this, game, config.toJson())
        startActivity(intent)
        viewModel.shell.leaves()
    }

    // ---- Controllers ---------------------------------------------------------------------------

    /** Glyphs follow the last controller used. Keyboards and touch never change them. */
    private fun noteDevice(deviceId: Int) {
        if (deviceId == lastDeviceId || deviceId < 0) return
        val dev = InputDevice.getDevice(deviceId) ?: return
        if (!ControllerDetector.isGamepad(dev)) return
        lastDeviceId = deviceId
        noteController(dev)
    }

    private fun noteController(dev: InputDevice) {
        val r = detected.getOrPut(dev.id) {
            ControllerDetector.detect(this, dev).also {
                // Read by sample-port/rp5_check.ps1: what the launcher decided about each pad.
                Log.i(INPUT_TAG, String.format(Locale.ROOT,
                    "pad \"%s\" vendor=0x%04x product=0x%04x external=%b -> %s (%s) confirmed=%b osSwapped=%b",
                    dev.name, dev.vendorId, dev.productId, Build.VERSION.SDK_INT < 29 || dev.isExternal,
                    it.style, it.source, it.confirmed, it.osSwapped))
            }
        }
        viewModel.onControllerUsed(dev.name ?: "Controller", r.style, r.confirmed, dev.descriptor, r.osSwapped, r.shapes, guest = viewModel.people.seats.playerOf(dev.id) > 0)
    }

    // ---- Input routing -------------------------------------------------------------------------

    private val repeatKeys = setOf(
        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1
    )

    /** They go far, and further when they are held: only in the new launcher. */
    private val farKeys = setOf(KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN)

    private val touchModeExitKeys = setOf(
        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER
    )

    private val routedKeys = touchModeExitKeys + setOf(
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B,
        KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y,
        KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1,
        KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2,
        KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_SELECT,
        KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR,
        KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE
    )

    /** Keys a real keyboard doesn't type with. */
    private val padKeys = routedKeys - setOf(KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_ESCAPE)

    /** System Back on the plain shelf leaves the app as usual; everywhere else it goes up a level. */
    private fun backLeavesApp(): Boolean = !viewModel.layers.any && viewModel.shell.atHome

    /**
     * Every pad/D-pad key goes straight to the ViewModel (Compose focus never moves an
     * invisible ring). Directions use our own hold repeater, so system key repeats are ignored.
     */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) viewModel.setTouchMode(true)
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // A connected keyboard types straight into the Custom window.
        if (viewModel.sheets.counts) {
            val key = event.keyCode.let { if (it in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9) it - KeyEvent.KEYCODE_NUMPAD_0 + KeyEvent.KEYCODE_0 else it }
            if (key in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 || key == KeyEvent.KEYCODE_DEL) {
                if (event.action == KeyEvent.ACTION_DOWN) viewModel.sheets.press(key)
                return true
            }
        }
        val typing = viewModel.keyboard.state.value
        if (typing != null) {
            // Android's own keyboard types into its field by itself; only Escape and Back are ours.
            if (typing.phone && event.keyCode !in padKeys) return super.dispatchKeyEvent(event)
            if (event.keyCode !in padKeys) {
                if (event.action == KeyEvent.ACTION_DOWN && viewModel.keyboard.hardware(event.keyCode, event.unicodeChar)) return true
                if (event.keyCode !in routedKeys) return event.unicodeChar != 0 || super.dispatchKeyEvent(event)
            }
        }
        if (event.keyCode !in routedKeys && !viewModel.shell.wants(event.keyCode)) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN) viewModel.setTouchMode(false)
        // The controller check reads raw codes: no system-swap undo, no Confirm swap.
        if (viewModel.uiState.value.controllerCheck != null) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) checkKey(event.keyCode)
            return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_BACK && backLeavesApp()) return super.dispatchKeyEvent(event)
        // Where the seats of a game are, Start takes one. The button pictures stay player 1's.
        if (event.keyCode == KeyEvent.KEYCODE_BUTTON_START && viewModel.shell.seats && ControllerDetector.isGamepad(event.device)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) viewModel.people.startPressed(event.deviceId)
            return true
        }
        noteDevice(event.deviceId)
        // The first press from an unidentified pad only opens the check.
        if (event.action == KeyEvent.ACTION_DOWN && checkOffered.add(event.deviceId)) {
            offerCheck(event.deviceId)
            if (viewModel.uiState.value.controllerCheck != null) return true
        }
        if (event.action == KeyEvent.ACTION_DOWN && viewModel.people.seats.used(event.deviceId)) viewModel.people.players.look()
        val code = positionalCode(event)
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && event.keyCode in faceKeys) {
            Log.i(INPUT_TAG, "key ${KeyEvent.keyCodeToString(event.keyCode)} -> ${KeyEvent.keyCodeToString(code)} from \"${event.device?.name}\"")
        }
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                keysSeenDown.add(code)
                if (event.repeatCount == 0) press(code)
                true
            }
            KeyEvent.ACTION_UP -> {
                // Android swallows the first D-pad DOWN after a touch to leave touch mode;
                // only the UP reaches us. Honour that press on release so it isn't lost.
                if (!keysSeenDown.remove(code) && code in touchModeExitKeys && leftTouchModeAtMs >= event.downTime) {
                    press(code)
                }
                viewModel.layers.up(launcherCode(code))
                hold.release(code)
                viewModel.shell.released(launcherCode(code))
                true
            }
            else -> super.dispatchKeyEvent(event)
        }
    }

    /** Left stick and HAT act as a D-pad, with the same hold-to-fast-forward. */
    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.isFromSource(InputDevice.SOURCE_JOYSTICK) && event.actionMasked == MotionEvent.ACTION_MOVE) {
            noteDevice(event.deviceId)
            sticks.feed(event)
            val key = stickKey(event)
            if (key != 0) viewModel.setTouchMode(false)
            if (key != heldStick) {
                if (heldStick != 0) { hold.release(heldStick); viewModel.layers.up(heldStick); viewModel.shell.released(heldStick) }
                heldStick = key
                // Many pads report the D-pad as a hat: their first push offers the check too.
                val opened = key != 0 && checkOffered.add(event.deviceId) &&
                    run { offerCheck(event.deviceId); viewModel.uiState.value.controllerCheck != null }
                if (key != 0 && !opened) press(key)
            }
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    /** Codes from a pad whose system swaps A/B by label are made positional again. */
    private fun positionalCode(event: KeyEvent): Int {
        val dev = event.device ?: return event.keyCode
        // Known firmware (Retroid's two modes) beats anything saved: old saves guessed it the wrong way round.
        val swapped = ControllerDetector.knownSwap(dev) ?: (dev.descriptor in viewModel.uiState.value.osSwappedPads)
        return ControllerCheck.positional(event.keyCode, swapped)
    }

    private fun offerCheck(deviceId: Int) {
        val dev = InputDevice.getDevice(deviceId) ?: return
        if (!ControllerDetector.isGamepad(dev)) return
        val r = detected.getOrPut(dev.id) { ControllerDetector.detect(this, dev) }
        // Vendor and name identify the labels; a guess or a device-table match can't see the system's A/B swap.
        if (r.source == "default" || r.source == "device") {
            viewModel.offerControllerCheck(dev.descriptor, dev.name ?: "Controller", r.style)
            if (viewModel.uiState.value.controllerCheck != null) checkDeviceId = deviceId
        }
    }

    private fun checkKey(code: Int) {
        val vm = viewModel
        when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT -> vm.checkPick(-1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> vm.checkPick(1)
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B,
            KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y -> vm.checkPress(code)
            KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> vm.skipControllerCheck()
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER ->
                if (vm.uiState.value.controllerCheck?.done == true) vm.closeControllerCheck()
        }
    }

    private fun press(raw: Int) {
        val st = viewModel.uiState.value
        if (st.controllerCheck != null) {
            // Left stick / HAT pick the picture.
            when (raw) {
                KeyEvent.KEYCODE_DPAD_LEFT -> viewModel.checkPick(-1)
                KeyEvent.KEYCODE_DPAD_RIGHT -> viewModel.checkPick(1)
            }
            return
        }
        // Positional key codes; on Nintendo (A on the right confirms) A/B and X/Y trade places.
        val code = launcherCode(raw)
        if (viewModel.layers.down(code)) {
            // The top layer has it (or it was held when that layer opened).
            if (raw in repeatKeys || code == KeyEvent.KEYCODE_BUTTON_X) {
                var again = false
                hold.press(raw, st.settings.repeatInitialMs) { if (again) viewModel.layers.repeat(code) else again = true }
            }
            return
        }
        val shell = viewModel.shell
        if (raw !in repeatKeys && raw !in farKeys) return shell.input(code, false)
        var again = false
        hold.press(raw, st.settings.repeatInitialMs, pace = shell.pace(code)) { shell.input(code, again); again = true }
    }

    private fun launcherCode(raw: Int): Int = viewModel.uiState.value.settings.let { it.glyphStyle.launcherKeyCode(raw, it.swapConfirm) }

    private val sticks by lazy { KeyboardSticks({ viewModel.keyboard }, viewModel.layers) }

    private fun enterImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private companion object {
        const val STATE_MOD_TARGET = "mod_target_game"
        const val STATE_DISC_TARGET = "disc_target_game"
        private const val STATE_ART_TARGET = "art_target"
    }
}

/** A link from a tool on the PC (see the manifest). */
private const val ACTION_OPEN_GAME = "com.paradox.action.OPEN_GAME"
/** Only a question comes of it, so it does no harm that every app can send it. */
internal const val ACTION_BRING = "com.paradox.action.BRING"
private const val INPUT_TAG = "ParadoxInput"
private val faceKeys = setOf(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y)
private const val EXTRA_BRIDGE_GAME_ID = "game_id"
private const val EXTRA_BRIDGE_LAUNCH = "launch"
