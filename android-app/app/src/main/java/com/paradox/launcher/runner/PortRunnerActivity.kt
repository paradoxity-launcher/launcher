// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.runner

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Typeface
import android.hardware.input.InputManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.system.Os
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.Surface
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.paradox.launcher.BuildConfig
import com.paradox.launcher.R
import com.paradox.launcher.account.MeStore
import com.paradox.launcher.audio.Sfx
import com.paradox.launcher.debug.Exact
import com.paradox.launcher.driver.DriverManager
import com.paradox.launcher.feel.Feel
import com.paradox.launcher.feel.PoolSpeaker
import com.paradox.launcher.gpack.GpackReader
import com.paradox.launcher.ingame.Control
import com.paradox.launcher.ingame.GameMenu
import com.paradox.launcher.ingame.GameMenuHost
import com.paradox.launcher.ingame.Leaving
import com.paradox.launcher.ingame.MenuStart
import com.paradox.launcher.ingame.Table
import com.paradox.launcher.input.ControllerDetector
import com.paradox.launcher.input.Controls
import com.paradox.launcher.input.HoldRepeater
import com.paradox.launcher.input.KeyboardSticks
import com.paradox.launcher.input.Layer
import com.paradox.launcher.input.Layers
import com.paradox.launcher.input.stickKey
import com.paradox.launcher.keyboard.KeyboardController
import com.paradox.launcher.keyboard.PrefsKeyboardMemory
import com.paradox.launcher.keyboard.TextRequest
import com.paradox.launcher.library.Unpacked
import com.paradox.launcher.model.ButtonGlyphStyle
import com.paradox.launcher.model.DisplayFit
import com.paradox.launcher.model.GameProfile
import com.paradox.launcher.model.NintendoColors
import com.paradox.launcher.model.TouchMode
import com.paradox.launcher.model.whenOf
import com.paradox.launcher.moments.Moments
import com.paradox.launcher.parts.Act
import com.paradox.launcher.parts.Hands
import com.paradox.launcher.play.Expect
import com.paradox.launcher.play.PlayEvent
import com.paradox.launcher.play.PlaySession
import com.paradox.launcher.play.PlayStore
import com.paradox.launcher.saves.RunnerSaves
import com.paradox.launcher.saves.SaveLid
import com.paradox.launcher.saves.SaveScope
import com.paradox.launcher.settings.Tune
import com.paradox.launcher.sheet.SheetController
import com.paradox.launcher.shell.Said
import com.paradox.launcher.skin.LocalSkin
import com.paradox.launcher.skin.Look
import com.paradox.launcher.skin.SignSet
import com.paradox.launcher.skin.SkinFolder
import com.paradox.launcher.skin.SkinPlace
import com.paradox.launcher.social.GameRef
import com.paradox.launcher.social.Hailed
import com.paradox.launcher.social.LauncherPeople
import com.paradox.launcher.social.NetAddress
import com.paradox.launcher.social.NetNames
import com.paradox.launcher.social.NetPlayer
import com.paradox.launcher.social.NetRoom
import com.paradox.launcher.social.ParadoxNetwork
import com.paradox.launcher.social.NearWay
import com.paradox.launcher.social.PlayLink
import com.paradox.launcher.social.Social
import com.paradox.launcher.ui.buttons.PadButtonPainter
import com.paradox.launcher.update.UpdatesState
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Runs one game, in a process of its own (`:port_runner`), so a crash never takes the launcher with
 * it. It mounts the pack, gives the game a surface, the controllers and the touch buttons, and lays
 * the Paradox menu ([GameMenu]) over it. It never talks to the launcher: what it needs was written
 * before the start, and what happens goes into the session's log ([PlaySession]).
 */
class PortRunnerActivity : ComponentActivity(), GameMenuHost, NativePortBridge.GameAsks {

    private lateinit var driverManager: DriverManager
    private var launchConfig = LaunchConfig()
    private lateinit var gameId: String
    private lateinit var gameTitle: String
    private lateinit var driverName: String
    private lateinit var start: MenuStart
    private lateinit var play: PlaySession
    private lateinit var power: PowerControl
    private lateinit var beganPower: Power

    /** The launcher's own sounds, and those of the game's look. */
    private val speaker by lazy { PoolSpeaker(this, row = false) }
    private val feel by lazy { Feel(speaker) }

    // ---- The menu and its input --------------------------------------------------------------

    private val layers = Layers()
    private val sheets by lazy { SheetController(feel, layers, SystemClock::uptimeMillis) }
    private val keyboard by lazy {
        KeyboardController(feel, PrefsKeyboardMemory(getSharedPreferences("keyboard", MODE_PRIVATE), gameId)).also { k -> k.onClose = { layers.close(k) } }
    }
    private val sticks by lazy { KeyboardSticks({ keyboard }, layers) }
    private val hold by lazy { HoldRepeater(lifecycleScope) }
    /** Everything that stands over the game's picture. */
    private val over by lazy { OverGame(gameTitle, feel, sheets, keyboard) }
    private val menu: GameMenu? get() = over.menu
    /** The direction the stick stands for in the menu. -1: still held from the game, so not counted yet. */
    private var heldStick = 0
    private val seenDown = HashSet<Int>()
    /** Select (or Back) and Start held together open the menu on pads without a Home button. */
    private val chord = HashSet<Int>()
    /** The player's finger, not a pad, was used last. */
    private var touchUsed by mutableStateOf(false)

    // ---- The game ----------------------------------------------------------------------------

    private var displayFit by mutableStateOf(DisplayFit.FIT)
    private var problem by mutableStateOf<StartProblem?>(null)
    private val nintendo by lazy { runCatching { NintendoColors.valueOf(launchConfig.nintendo) }.getOrDefault(NintendoColors.BIT16) }
    private var ownsMount by mutableStateOf(false)
    private var firstFramePresented = false
    /** How fast the game runs lately, without what jumps. */
    private var steady = 0f
    private var currentSurface: Surface? = null
    private var pendingExecDir: File? = null
    private var pendingEntryLib: String = ""
    private var pendingEntrySymbol: String = ""
    private var entryRunning = false
    private var launchAttempted = false
    private var exitRequested = false
    /** False while the game runs with a power mode it was not started with: that says nothing about its speed. */
    private var paceCounts = true

    // ---- Touch buttons -----------------------------------------------------------------------

    private var touchMode by mutableStateOf(TouchMode.AUTO)
    /** On-screen pad: shown on a touch, hidden as soon as a real pad is used. */
    private var touchVisible by mutableStateOf(false)
    /** The port's own touch controls for the current game screen (SDK v5), or null. */
    private var portTouch by mutableStateOf<PortTouchLayout?>(null)
    /** The touch that revealed the pad is not passed on (it would press whatever is under it). */
    private var swallowTouch = false
    /** Fingers on the screen now. A pad used while one is down hides the touch pad only once they lift,
     *  so a held touch button (or the stick) keeps working alongside the real pad. */
    private var touchFingers = 0
    private var touchHidePending by mutableStateOf(false)
    /** For a game that reads the fingers itself (SDK v8). */
    private val fingers = RawTouches(NativePortBridge::touch)

    /** The pack's pad pictures, decoded once (after onCreate has read the launch config), straight out of the pack. */
    private val touchSkin: TouchSkin? by lazy {
        TouchSkin.load(launchConfig.touchSkin) { GpackReader.art(File(intent.getStringExtra(EXTRA_ARCHIVE_PATH).orEmpty()), "touch") }
    }

    /** Where the player put this game's touch controls. */
    private val touchStore by lazy { TouchPlaceStore(filesDir, gameId) }
    private var touchPlaces by mutableStateOf(TouchPlaces())
    private val touchEditor by lazy {
        TouchEditor(feel, { over.said = Said("This one opens the menu", "You can move it, but it has to stay.") }) { places ->
            touchPlaces = places
            lifecycleScope.launch(Dispatchers.IO) { touchStore.save(places) }
            layers.close(touchEditorLayer)
            NativePortBridge.setMenuOpen(false)
            gameText?.let(::typeForGame)
        }
    }
    private val touchEditorLayer: Layer get() = touchEditor
    /** The game's own controls as they were when the player began to move them. */
    private var editedTouch: PortTouchLayout? = null
    private var screenSize = 0f to 0f

    // ---- Controllers -------------------------------------------------------------------------

    private val gamepads = RunnerGamepads()
    private var inputManager: InputManager? = null
    /** The layout on screen and in the port: follows the pad in use when the layout is Auto. */
    private var layoutAuto = false
    private var currentLayout by mutableStateOf(ButtonGlyphStyle.XBOX)
    private var currentSwap by mutableStateOf(false)
    private var padShapes by mutableStateOf(false)
    private var lastPadId = -1
    /** Whether a press on another controller asks to join. */
    private val joining = JoinOffer()
    private val me by lazy { MeStore(this, getSharedPreferences("paradox_prefs", MODE_PRIVATE)).load() }
    private val inputListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) {
            inputManager?.getInputDevice(deviceId)?.let {
                gamepads.connect(it)
                if (gamepads.isFirstPlayer(deviceId)) followLayout(it)
                menu?.players?.look()
            }
        }
        override fun onInputDeviceChanged(deviceId: Int) = onInputDeviceAdded(deviceId)
        override fun onInputDeviceRemoved(deviceId: Int) { gamepads.disconnect(deviceId); joining.gone(deviceId); menu?.players?.look() }
    }

    private val moments by lazy { Moments(File(filesDir, "moments")) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enterImmersiveMode()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        driverManager = DriverManager(this)
        gameId = intent.getStringExtra(EXTRA_GAME_ID) ?: "unknown_port"
        gameTitle = intent.getStringExtra(EXTRA_GAME_TITLE) ?: "Game"
        val archivePath = intent.getStringExtra(EXTRA_ARCHIVE_PATH) ?: ""
        val driverId = intent.getStringExtra(EXTRA_DRIVER_ID) ?: "stock_vulkan"
        driverName = intent.getStringExtra(EXTRA_DRIVER_NAME) ?: "System driver"
        val driverDir = intent.getStringExtra(EXTRA_DRIVER_DIR) ?: ""
        val driverLib = intent.getStringExtra(EXTRA_DRIVER_LIB) ?: ""
        val presentMode = intent.getStringExtra(EXTRA_PRESENT_MODE) ?: "mailbox"
        val fpsCap = intent.getIntExtra(EXTRA_FPS_CAP, 60)
        val resScale = intent.getFloatExtra(EXTRA_RES_SCALE, 1.0f)
        val cacheMb = intent.getIntExtra(EXTRA_CACHE_MB, 80)
        val gpuTurbo = intent.getBooleanExtra(EXTRA_GPU_TURBO, false)
        over.counter = intent.getBooleanExtra(EXTRA_SHOW_HUD, false)
        launchConfig = LaunchConfig.fromJson(intent.getStringExtra(EXTRA_LAUNCH_CONFIG))
        onlineChanged()   // a visit is one before the game's first step: it must never touch its own save
        play = PlaySession(filesDir, gameId, launchConfig.playAt, fpsCap)
        load = LongLoad("", -1, launchConfig.playAt)
        start = MenuStart.of(play.launch.optJSONObject("menu") ?: JSONObject())
        over.four = launchConfig.portHandlesSelectStart
        over.stop = ::askToStop
        over.loads = ::loaded
        layers.open(waiting)
        dressUp()
        layoutAuto = launchConfig.layoutAuto
        currentLayout = launchConfig.buttonLayout
        currentSwap = launchConfig.confirmSwapped
        padShapes = launchConfig.padShapes
        gamepads.swapFace = currentSwap
        gamepads.deadzone = launchConfig.stickDeadzone
        gamepads.swappedPads = launchConfig.swappedPads.toSet()
        gamepads.checkedPads = launchConfig.checkedPads.toSet()
        gamepads.players = launchConfig.localPlayers
        gamepads.ownSwap = { pad -> if (layoutAuto) ControllerDetector.detect(this, pad).style.confirmOnRight && launchConfig.confirmRight else null }
        gamepads.onSeat = { player, here ->
            val whose = if (player > 0) "Player ${player + 1}'s controller" else "The controller"
            feel.play(if (here) Sfx.CONFIRM else Sfx.NO)
            over.said = if (here) Said("$whose is back") else Said("$whose is gone", "Connect it again to go on.")
            menu?.look()
        }
        displayFit = runCatching { DisplayFit.valueOf(launchConfig.displayFit) }.getOrDefault(DisplayFit.FIT)
        touchMode = runCatching { TouchMode.valueOf(launchConfig.touchMode) }.getOrDefault(TouchMode.AUTO)
        touchUsed = launchConfig.byTouch
        touchVisible = launchConfig.byTouch && InputDevice.getDeviceIds().none { ControllerDetector.isGamepad(InputDevice.getDevice(it)) }
        // The port reads its layout, launch config and user env vars before its library loads.
        launchConfig.environment().forEach { (k, v) -> runCatching { Os.setenv(k, v, true) } }

        // Crash Guard: write sentinel before initializing native driver/VFS.
        driverManager.markBooting(gameId, driverId)
        beganPower = Power(gpuTurbo, launchConfig.sustained, launchConfig.adpf, launchConfig.preferEfficiency)
        power = PowerControl(this, launchConfig.fpsCap, beganPower).also { it.prepare() }

        val cowSaveDir = File(filesDir, "saves/$gameId").apply { mkdirs() }
        val execCacheDir = Unpacked(this).of(gameId)
        val shaderCacheDir = File(cacheDir, "shaders/$gameId/$driverId").apply { mkdirs() }
        pendingExecDir = execCacheDir
        pendingEntryLib = intent.getStringExtra(EXTRA_ENTRY_LIB).orEmpty()
        pendingEntrySymbol = intent.getStringExtra(EXTRA_ENTRY_SYMBOL).orEmpty()

        val canMount = NativePortBridge.isNativeHostLoaded && archivePath.isNotEmpty() && File(archivePath).isFile
        lifecycleScope.launch { makeMenu(File(archivePath)) }
        lifecycleScope.launch { network.room.collect { onlineGame.seat(it); onlineChanged() } }
        lifecycleScope.launch { network.refused.collect { onlineGame.refused(it); onlineChanged() } }
        lifecycleScope.launch { network.state.collect { onlineGame.network(it.open); goesOver(it); onlineChanged() } }
        lifecycleScope.launch { combine(network.waits, network.state) { w, s -> if (w) s.waitsFor(onlineGame.view.with, gameId) else "" }.distinctUntilChanged().collect { if (onlineGame.visit) { onlineGame.waits(it); onlineChanged() } } }
        lifecycleScope.launch { network.state.map { it.open }.distinctUntilChanged().collectLatest { if (it) cloud?.online()?.let(::wentOn) } }
        lifecycleScope.launch { sheets.state.collect { if (asked && it.isEmpty()) { asked = false; if (!menuOpen) closed() } } }
        if (launchConfig.visit.isNotEmpty()) network.visit(launchConfig.visit)
        lifecycleScope.launch { touchPlaces = withContext(Dispatchers.IO) { touchStore.load() } }
        if (canMount) lifecycleScope.launch {
            val status = withContext(Dispatchers.IO) {
                // SDK v3: tweaks, settings and mod layers come from this JSON (older hosts ignore it).
                NativePortBridge.setLaunchConfig(launchConfig.forGame())
                NativePortBridge.nativeMountAndPrepare(
                    gameId = gameId,
                    archivePath = archivePath,
                    cowSaveDir = cowSaveDir.absolutePath,
                    execCacheDir = execCacheDir.absolutePath,
                    driverName = driverName,
                    driverDir = driverDir,
                    driverLib = driverLib,
                    hookDir = applicationInfo.nativeLibraryDir,
                    tempDir = cacheDir.absolutePath,
                    shaderCacheDir = shaderCacheDir.absolutePath,
                    presentMode = presentMode,
                    cacheBudgetBytes = cacheMb.toLong() * 1024L * 1024L,
                    gpuTurbo = gpuTurbo,
                    hudEnabled = over.counter
                )
            }
            val mounted = status.startsWith("OK |")
            if (isDestroyed || exitRequested) {
                if (mounted) NativePortBridge.nativeUnmount()
                driverManager.clearBootingMark()
                return@launch
            }
            if (!mounted) {
                driverManager.clearBootingMark()
                fail(status)
                return@launch
            }
            ownsMount = true
            power.running = true
            NativePortBridge.asks = this@PortRunnerActivity
            NativePortBridge.achievementListener = { id, title, points ->
                play.unlock(id, title, points)?.let { a ->
                    runOnUiThread { menu?.run { hails.earned(a, play.achievements.indexOfFirst { it.id == a.id }); look() }; keepMoment(a.id) }
                }
            }
            inputManager = getSystemService(InputManager::class.java)?.also { manager ->
                manager.registerInputDeviceListener(inputListener, Handler(Looper.getMainLooper()))
                val touchSeat = if (touchMode == TouchMode.OFF) 0 else launchConfig.touchSeat
                gamepads.expect(launchConfig.seats, touchSeat)
                manager.inputDeviceIds.forEach { id -> manager.getInputDevice(id)?.let(gamepads::connect) }
                if (touchSeat > 0) seated()
            }
            currentSurface?.let { NativePortBridge.nativeSetSurface(it) }
            maybeStartPort()
        } else {
            driverManager.clearBootingMark()
            fail(if (NativePortBridge.isNativeHostLoaded) "missing file: $archivePath" else "native host not loaded")
        }

        setContent {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                Watch()
                if (canMount) GamePicture(displayFit, launchConfig.nativeWidth, launchConfig.nativeHeight, resScale) { surface ->
                    currentSurface = surface
                    if (ownsMount) {
                        NativePortBridge.nativeSetSurface(surface)
                        maybeStartPort()
                    }
                }
                Over()
            }
        }
        waitForLook()
    }

    /** The picture of the moment something was achieved. It stays on this device. */
    private fun keepMoment(goal: String) {
        val from = currentSurface?.takeIf { it.isValid && over.playing } ?: return
        // In the shape the game has on the screen.
        val (w, h) = if (displayFit == DisplayFit.STRETCH) screenSize else launchConfig.nativeWidth.toFloat() to launchConfig.nativeHeight.toFloat()
        if (w < 1 || h < 1) return
        val shot = runCatching { Bitmap.createBitmap(Moments.WIDE, (Moments.WIDE * h / w).roundToInt().coerceIn(180, Moments.WIDE), Bitmap.Config.ARGB_8888) }.getOrNull() ?: return
        // The copy is made by the graphics chip and ends on another thread: the game never waits for it.
        runCatching {
            PixelCopy.request(from, shot, { done ->
                if (done == PixelCopy.SUCCESS) lifecycleScope.launch(Dispatchers.IO) { if (moments.keep(gameId, goal) { shot.compress(Bitmap.CompressFormat.JPEG, Moments.QUALITY, it) }) withContext(Dispatchers.Main) { menu?.look() } }
            }, Handler(Looper.getMainLooper()))
        }
    }

    // ---- The game's look ---------------------------------------------------------------------

    private var dressed = false
    /** The look as soon as it is read, for the game's threads: one that asks for its buttons early waits, or it would get those of the house. */
    private val looked = CompletableFuture<Look>()

    /** The look and the sounds are read beside the start of the game, never before it. */
    private fun dressUp() {
        speaker.ticks = launchConfig.ticks
        speaker.hand = window.decorView
        lifecycleScope.launch {
            val look = withContext(Dispatchers.IO) { runCatching(::look).getOrNull() } ?: Look.HOUSE
            over.look = look
            feel.look = look
            looked.complete(look)
            dressed = true
            withContext(Dispatchers.IO) { speaker.turn(launchConfig.sounds); speaker.learn(look) }
        }
    }

    private fun look(): Look? {
        if (!launchConfig.dress) return null
        val folder = SkinPlace.of(File(filesDir, "skins"), gameId, launchConfig.build, BuildConfig.DEBUG || BuildConfig.TRIAL) ?: return null
        val reader = SkinFolder(File(cacheDir, "letters"), runCatching { ResourcesCompat.getFont(this, R.font.archivo_regular) }.getOrNull() ?: Typeface.DEFAULT)
        // Of the big pictures only the one for the loading: over a game the pages are only dark.
        return reader.read(gameId, folder)?.also { look -> look.walls = reader.walls(look) { it == look.skin.loading.back } }
    }

    /** What the launcher shows stays until the look is there: a second at most, and the game doesn't wait for it. */
    private fun waitForLook() {
        val since = SystemClock.uptimeMillis()
        val content = findViewById<View>(android.R.id.content)
        content.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (!dressed && SystemClock.uptimeMillis() - since < 1000) return false
                content.viewTreeObserver.removeOnPreDrawListener(this)
                return true
            }
        })
    }

    // ---- Before the first picture ------------------------------------------------------------

    /** Until somebody plays, the buttons are ours: Back and Start ask whether to stop. */
    private val waiting = object : Layer {
        override fun press(code: Int): Boolean { Act.of(code).let { if (it == Act.BACK || it == Act.OPTIONS) askToStop() }; return true }
        override fun again(code: Int) = true
    }
    /** The question whether to stop is open. */
    private var asking = false

    private fun askToStop() {
        if (over.playing || problem != null || sheets.counts || sheets.top != null) return
        asking = true
        sheets.open { Leaving.stop(onlineView.with.takeIf { onlineGame.visit }, over.began, sheets::back) { driverManager.clearBootingMark(); exitPort() } }   // stopped by the player: nothing was wrong with the start
    }

    private val times by lazy { LongLoad.Times(getSharedPreferences("starts", MODE_PRIVATE), gameId, launchConfig.startSeconds) }
    /** What is loading right now. The start is the first one. */
    private var load: LongLoad? = null
    /** The game itself said that it loads, and will say when it is done. */
    private var says = false
    /** For how long the game has shown even pictures behind the loading picture. */
    private var hiddenMs = 0L

    /** How far it is: of a visit the game says so. */
    private fun loaded(): Float = if (onlineView.percent >= 0) onlineView.percent / 100f else load?.let { times.part(it, System.currentTimeMillis()) } ?: 0f

    override fun loading(on: Boolean, part: Int, words: String) = runOnUiThread {
        val now = System.currentTimeMillis()
        val was = load
        says = on
        hiddenMs = 0
        if (on) {
            // The start stays the start, whatever the game calls it.
            if (was != null && (was.words == words || !over.began)) load = was.copy(part = part)
            else { was?.let { times.done(it, now) }; load = LongLoad(words, part, now) }
            over.words = if (over.began) words else ""
        } else if (over.began) { was?.let { times.done(it, now) }; load = null }
        plays()
    }

    /** A game that never says it is done would stay hidden for ever. Whoever draws this long has something to show. */
    private fun notForEver(fps: Int, ms: Long) {
        if (!says || over.playing) { hiddenMs = 0; return }
        hiddenMs = if (fps >= 15) hiddenMs + ms else 0
        if (hiddenMs < HIDDEN_MOST) return
        Log.w("ParadoxPort", "the game never said that it is done loading")
        loading(false, -1, "")
    }

    /** The game has a picture and nothing left to load, and a visitor is in it: from now on somebody plays. */
    private fun plays() {
        val now = firstFramePresented && !says && onlineView.cover == null && onlineView.over == null && problem == null
        if (now == over.playing) return
        over.playing = now
        // Covered again: the buttons are ours until the game is back, or until it has ended.
        if (!now) { if (problem == null && onlineView.over == null) layers.open(waiting); return }
        if (asking) sheets.closeAll()
        asking = false
        layers.close(waiting)
        if (over.began) return
        over.began = true
        play.add(PlayEvent.Picture)
        load?.let { if (!onlineGame.visit) times.done(it, System.currentTimeMillis()) }
        load = null
    }

    /** Reads the pack's own settings the way the launcher does, and builds the menu from both. */
    private suspend fun makeMenu(pack: File) {
        val read = withContext(Dispatchers.IO) { runCatching { GpackReader.inspectArchive(pack) }.getOrNull() }
        // The launcher may know the game under a nicer name than its pack.
        val game = (read ?: MenuStart.card(gameId, gameTitle)).copy(id = gameId, title = gameTitle)
        over.menu = GameMenu(
            game, start, MenuStart.tunedOf(play.launch, start), live = game.portSettings.filter { it.live }.map { it.key }.toSet(), achievements = { play.achievements }, network = network,
            feel = feel, layers = layers, sheets = sheets, scope = lifecycleScope, host = this, table = table, names = launchConfig.seatNames, me = { me },
            look = { over.look }, moments = { moments.of(gameId, play.achievements) }
        )
        waitingSettings.forEach { (k, v) -> menu?.reported(k, v) }
        waitingSettings.clear()
    }

    // ---- What the screen shows ---------------------------------------------------------------

    /** Looks at the game twice a second: first picture, speed, the wish to quit. */
    @Composable
    private fun Watch() {
        LaunchedEffect(Unit) {
            var lastFrameCount = 0L
            var lastSampleTime = SystemClock.elapsedRealtime()
            while (true) {
                // The loading picture goes as soon as there is something else to see.
                delay(if (firstFramePresented) 500 else 80)
                if (!ownsMount) continue
                val frames = NativePortBridge.nativePresentedFrames()
                checkFirstFrame(frames)
                if (!firstFramePresented) { sayPlaying(); if (NativePortBridge.nativeHasExitRequest() && onlineGame.view.over == null) { exitPort(); break }; continue }
                val now = SystemClock.elapsedRealtime()
                val counts = paceCounts && !menuOpen && over.playing
                val fps = play.frames(frames - lastFrameCount, now - lastSampleTime, counts)
                notForEver(fps, now - lastSampleTime)
                if (counts && fps > 0) steady = if (steady == 0f) fps.toFloat() else steady * 0.8f + fps * 0.2f
                if (over.counter) over.fps = fps
                play.tick()
                power.worked(frames - lastFrameCount, now - lastSampleTime, NativePortBridge.workTime())
                sayPlaying()
                lastFrameCount = frames
                lastSampleTime = now
                if (NativePortBridge.nativeHasExitRequest() && onlineGame.view.over == null) {
                    exitPort()
                    break
                }
            }
        }
        LaunchedEffect(Unit) {
            // The port changes its touch controls with the game's screen: follow quickly.
            var known = -1L
            while (true) {
                delay(80)
                if (!ownsMount) continue
                val version = NativePortBridge.touchLayoutVersion()
                if (version != known) {
                    known = version
                    portTouch = PortTouchLayout.parse(NativePortBridge.touchLayout())
                    over.speed = portTouch?.speed
                }
            }
        }
    }

    /** Everything over the game's picture, from below: its own touch buttons, then ours. */
    @Composable
    private fun BoxWithConstraintsScope.Over() {
        val menu = over.menu
        val online = onlineView
        TouchViewport { NativePortBridge.setTouchViewport(it) }

        // The touch buttons are the game's own, laid out for the screen it is on. A game that brings none gets none.
        val shown = ownsMount && (touchMode == TouchMode.ON || (touchMode == TouchMode.AUTO && touchVisible))
        // The game names them in player 1's tips, and keeps what it draws clear of them, whoever's they are.
        val whose = menu?.players?.shown.let { if (shown) gamepads.touchPlayer + 1 else 0 }
        LaunchedEffect(whose) { NativePortBridge.setTouchPlayer(whose) }
        val watching = settled(online.watching, false)
        val port = portTouch
        val moving = touchEditor.state.collectAsState().value != null
        val wide = maxWidth.value
        val high = maxHeight.value
        screenSize = wide to high
        val pad = remember(port, touchPlaces, wide, high) { port?.placed(touchPlaces, wide, high) }
        val none = sheets.state.collectAsState().value.isEmpty()
        val plays = over.playing && !menuOpen && !keyboard.open && !moving
        // A game that asked for them gets the fingers that land on none of its buttons. This lies below them, and stays when they change.
        if (port?.touch == true && plays && none && !watching && ownsMount && touchMode != TouchMode.OFF) OpenScreen(fingers)
        if (pad != null && plays) CompositionLocalProvider(LocalTouchOff provides watching, LocalSkin provides over.look) {
            // A thumb that pushes a stick away from the edge must not count as Android's Back. The menu has its own button or its handle here.
            Box(if (shown) Modifier.fillMaxSize().systemGestureExclusion() else Modifier.fillMaxSize()) {
                PortTouchControls(pad, touchSkin, showControls = shown, watching = watching, fading = touchMode == TouchMode.AUTO && touchHidePending,
                    onButtons = { gamepads.setTouchButtons(it, exact = true) }, onStick = { x, y -> gamepads.setTouchStick(x, y) }, onAim = { x, y -> gamepads.setTouchAim(x, y) }, onGuide = { menu?.open() })
            }
        }
        val opens = pad?.controls?.any { it.guide } == true
        SideEffect {
            over.handle = shown && !moving && !opens
            over.way = if (touchMode == TouchMode.OFF) OverGame.Way.BACK else if (opens || pad == null && touchSkin?.resolve("guide", null) != null) OverGame.Way.BUTTON else OverGame.Way.HANDLE
        }

        val hands = remember(currentLayout, touchUsed, padShapes) { Hands(SignSet.of(currentLayout), touchUsed, padShapes) }
        if (moving) TouchEditorScreen(touchEditor, hands, launchConfig.reduceMotion, over.look) { places ->
            editedTouch?.let { own -> PortTouchControls(own.copy(cue = null, page = null, pointer = null).placed(places, wide, high, all = true), touchSkin, showControls = true, fading = false, onButtons = {}, onStick = { _, _ -> }, onAim = { _, _ -> }, onGuide = {}) }
        }
        OverGameView(over, hands, launchConfig.reduceMotion)

        // Why it didn't start, or why a visit is over, is the last thing here: whoever closes that is back in the launcher.
        val ended = problem != null || online.over != null
        LaunchedEffect(none, ended) { if (ended && none) exitPort() }
    }

    /** The game did not start: say why, and offer the way back. */
    private fun fail(status: String) {
        val p = StartProblem.of(status)
        val which = "$gameTitle ${intent.getStringExtra(EXTRA_GAME_VERSION).orEmpty()}".trim()
        val exact = listOf(Exact.clean(p.details), which, Exact.device())
        sheets.closeAll()
        sheets.open {
            Leaving.failed(gameTitle, p.text, ::exitPort, { driverManager.toldWhy(report = true); exitPort() }, {
                getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Paradox", "Game: $which ($gameId)\nDriver: $driverName\n${p.details}\n${exact.last()}"))
                feel.ok()
                over.said = Said("Copied")
            }, exact)
        }
        problem = p
        driverManager.toldWhy()
        plays()
    }

    // ---- What the menu asks for --------------------------------------------------------------

    private val menuOpen: Boolean get() = menu?.open == true

    override fun opened() {
        // Buttons held right now must not stay down in the game.
        if (ownsMount) gamepads.releaseAll()
        NativePortBridge.setMenuOpen(true)
        hold.release()
        heldStick = -1
    }

    override fun closed() {
        // What was typed in the menu goes with it; what the game asked for waits until now.
        if (!gameTypes) keyboard.finish(false)
        NativePortBridge.setMenuOpen(false)
        hold.release()
        heldStick = 0
        gameText?.let(::typeForGame)
    }

    override fun use(before: GameProfile, now: GameProfile) {
        over.counter = now.showPerfHud
        displayFit = now.displayFit
        gamepads.deadzone = now.stickDeadzone
        if (now.touchMode != before.touchMode) useTouch(now.touchMode)
        if (now.buttonLayout != before.buttonLayout) useLayout(now.buttonLayout)
        if (now.powerMode != before.powerMode) {
            val p = Power.of(now.powerMode)
            power.use(p)
            paceCounts = p == beganPower
        }
    }

    override fun useOwn(key: String, value: String) = NativePortBridge.setTweak(key, value)
    override fun keep(change: Tune) = play.add(PlayEvent.Changed(change))
    override fun quit() = exitPort()
    override val with: String get() = onlineView.with
    override val behind: Set<String> get() = launchConfig.behind
    override val visit: Boolean get() = onlineView.visit
    override fun next(gameId: String, visit: String) {
        if (launchConfig.live && firstFramePresented && gameId == this.gameId && visit.isNotEmpty()) return goTo(visit)
        play.add(PlayEvent.Next(gameId, start.plain && gameId == this.gameId && visit.isEmpty(), System.currentTimeMillis(), visit))
        exitPort()
    }
    override val minutes: Int get() = play.seconds / 60
    override val speed: Expect? get() = steady.takeIf { it > 0 && paceCounts }?.let { Expect(it.roundToInt(), true) }
    override fun say(said: Said) { over.said = said }
    /** A page the game shows instead of its buttons has none to move. */
    private fun movable(): PortTouchLayout? = screenSize.let { (w, h) -> portTouch?.takeIf { it.controlsFor(w, h).isNotEmpty() } }
    override val movesTouch: Boolean get() = portTouch?.own == true || movable() != null
    override fun moveTouch() {
        if (portTouch?.own == true) return NativePortBridge.askToMove()
        val (w, h) = screenSize
        val own = movable() ?: return
        editedTouch = own
        touchEditor.open(own.controlsFor(w, h), w, h, touchPlaces)
        if (ownsMount) gamepads.releaseAll()
        NativePortBridge.setMenuOpen(true)
        layers.open(touchEditor)
    }
    override fun type(request: TextRequest, result: (String?) -> Unit) {
        keyboard.ask(request, touchUsed, result)
        layers.open(keyboard)
    }

    // ---- What the game asks for (SDK v6). These come on the game's threads -----------------------

    /** A text the game needs, waiting for the menu to close. */
    private var gameText: TextRequest? = null
    /** The keyboard that is open belongs to the game. */
    private var gameTypes = false
    /** Settings the game reported before the menu was ready. */
    private val waitingSettings = ArrayList<Pair<String, String>>()
    private val painter by lazy { PadButtonPainter(applicationContext, nintendo) }

    override fun text(request: TextRequest) = runOnUiThread { if (menuOpen || touchEditor.state.value != null) gameText = request else typeForGame(request) }

    private fun typeForGame(request: TextRequest) {
        gameText = null
        if (ownsMount) gamepads.releaseAll()
        gameTypes = true
        keyboard.ask(request, touchUsed) { text -> gameTypes = false; NativePortBridge.textResult(text) }
        layers.open(keyboard)
    }

    override fun textCancel() = runOnUiThread { gameText = null; if (gameTypes) keyboard.finish(false) }
    override fun settingChanged(key: String, value: String) = runOnUiThread {
        // A button in the game itself leads to the player's friends.
        if (key == OPEN_MENU) { if (over.playing) menu?.open(friends = value == "friends") }
        else menu?.reported(key, value) ?: run { waitingSettings += key to value }
    }
    override fun buttonIcon(bits: Int, height: Int): IntArray? =
        GameButtons.icon(bits, height, currentLayout, currentSwap, padShapes, runCatching { looked.get(3, TimeUnit.SECONDS) }.getOrDefault(Look.HOUSE), painter)
    override fun buttonName(bits: Int): String = GameButtons.name(bits, currentLayout, currentSwap, padShapes)

    // ---- Controller layout: follows the pad in use (Auto), live into the port (SDK v3) ----------

    /** Called for a newly connected pad and for the first key from a different pad. */
    private fun followLayout(device: InputDevice) {
        if (!ControllerDetector.isGamepad(device)) return
        val pad = ControllerDetector.detect(this, device)
        if (!layoutAuto) { setLayout(currentLayout, pad.shapes); return }
        lastPadId = device.id
        setLayout(pad.style, pad.shapes)
    }

    // ---- Who plays with what ----------------------------------------------------------------

    private val table = object : Table {
        override val seats get() = launchConfig.localPlayers
        override val last get() = lastPadId.takeIf { it >= 0 }

        override fun controls() = Controls.all(this@PortRunnerActivity, gamepads.touchPlayer.takeIf { touchMode != TouchMode.OFF }, gamepads::playerOf)

        override fun taken(player: Int) = away(player) != null || if (onlineView.visit) player == mine else gamepads.taken(player)
        override val mine get() = if (onlineView.visit) 1 else 0
        override fun away(player: Int) = onlineView.with.takeIf { it.isNotEmpty() && player == 1 - mine }
        override val sends get() = !onlineView.visit
        override fun sendAway() = network.stand()
        override fun give(control: Control, player: Int) {
            if (control.touch) gamepads.touch(player) else gamepads.sit(control.id, player)
            seated()
        }
        override fun leave(player: Int) { gamepads.leave(player); seated() }
    }

    private fun control(d: InputDevice) = Controls.of(this, d, gamepads.playerOf(d.id))

    /** Somebody took a seat or left one: the tips follow player 1, the touch buttons whoever has them. */
    private fun seated() {
        val own = gamepads.firstPlayersPad(lastPadId)?.let(InputDevice::getDevice)
        if (layoutAuto) own?.let(::followLayout)
        if (touchMode != TouchMode.AUTO) return
        // Someone else's touch buttons stay. Player 1 without a controller plays by touch.
        if (gamepads.touchPlayer > 0 || own == null) { touchHidePending = false; touchVisible = true }
    }

    /** Start on another controller joins. True when the game must not hear this button. */
    private fun joins(event: KeyEvent): Boolean {
        val menu = menu ?: return false
        if (launchConfig.localPlayers < 2 || !over.playing || !ControllerDetector.isGamepad(event.device)) return false
        val now = SystemClock.uptimeMillis()
        val start = event.keyCode == KeyEvent.KEYCODE_BUTTON_START
        if (layers.any && !menu.seated) { joining.used(event.deviceId, now); return false }
        val could = gamepads.couldJoin(event.deviceId)
        val player = gamepads.free()
        if (menu.seated && start && player == null && gamepads.playerOf(event.deviceId) == 0 && event.deviceId != lastPadId) { feel.no(); over.said = Said(if (launchConfig.localPlayers == 4) "All four seats are taken" else "Every seat is taken"); return true }
        // On the page with the seats Start takes one at once: that is what the page says.
        val answer = if (menu.seated) (if (start && could) JoinOffer.Answer.JOIN else JoinOffer.Answer.PASS) else joining.press(event.deviceId, start, could, now)
        if (answer == JoinOffer.Answer.PASS || player == null) return false
        if (answer == JoinOffer.Answer.JOIN) {
            gamepads.sit(event.deviceId, player)
            seated()
            menu.look()
            menu.hails.say(Hailed(seat = player, title = "Player ${player + 1} is in", text = control(event.device).label))
        } else menu.hails.say(Hailed(seat = player, title = "Want to play too?", text = "Press Start to be player ${player + 1}", ms = JoinOffer.SHOW_MS))
        return answer != JoinOffer.Answer.ASK
    }

    /** The player's pick in the menu; null follows the controller again. */
    private fun useLayout(style: ButtonGlyphStyle?) {
        layoutAuto = style == null
        gamepads.askSwapsAgain()
        if (style != null) setLayout(style)
        else InputDevice.getDevice(lastPadId)?.let(::followLayout) ?: setLayout(start.context.glyphStyle)
    }

    private fun setLayout(style: ButtonGlyphStyle, shapes: Boolean = padShapes) {
        val swap = style.confirmOnRight && launchConfig.confirmRight
        if (style == currentLayout && swap == currentSwap && shapes == padShapes) return
        currentLayout = style
        padShapes = shapes
        if (swap != currentSwap) {
            // Buttons held under the old mapping would otherwise stick under the new one.
            if (ownsMount) gamepads.releaseAll()
            layers.forget()
            currentSwap = swap
            gamepads.swapFace = swap
        }
        if (ownsMount) NativePortBridge.setButtonLayout(LaunchConfig.layoutId(style), swap)
    }

    // ---- The network -------------------------------------------------------------------------

    /** The same account as the launcher's, which is not online while a game is in front. */
    private val network by lazy {
        val prefs = getSharedPreferences("paradox_prefs", MODE_PRIVATE)
        ParadoxNetwork(lifecycleScope, { prefs.getString(LauncherPeople.WORK, null) }, {}, {
            // Every game here, so a friend's shows its name. This one's achievements too.
            NetNames((start.games.map { GameRef(it.id, it.title) } + GameRef(gameId, gameTitle)).distinctBy { it.id })
        }, { from, text ->
            runOnUiThread { menu?.hails?.say(Hailed(from, title = "@$from", text = text)) }
        })
    }

    private fun online(on: Boolean) {
        val to = NetAddress.of(launchConfig.network) ?: return
        val prefs = getSharedPreferences("paradox_prefs", MODE_PRIVATE)
        val me = MeStore(this, prefs)
        network.be(to.takeIf { on }, me.id?.let { NetPlayer(it, me.load().face, prefs.getBoolean(LauncherPeople.HIDDEN, false)) }, UpdatesState.LAUNCHER in launchConfig.behind)
        if (on) sayPlaying()
    }

    // ---- The cloud while the game runs ---------------------------------------------------------

    private val cloud by lazy {
        val me = MeStore(this, getSharedPreferences("paradox_prefs", MODE_PRIVATE)).id
        if (me == null || launchConfig.cloud.isBlank()) null
        else RunnerSaves(filesDir, gameId, launchConfig.cloud, { launchConfig.minutes + play.seconds / 60 }, me, { PlayStore(filesDir).record(gameId).toJson().getJSONObject("unlocked") }, lifecycleScope, network::shelf, SaveScope.of(launchConfig.cloudIn))
    }

    /** What the game saved goes up before the device sleeps, so that another one can go on. */
    private suspend fun rest() {
        val saves = cloud?.takeIf { network.state.value.open } ?: return
        val awake = getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "paradox:save")
        runCatching { awake?.acquire(RunnerSaves.REST_MS + 1_000) }
        try { saves.rest() } finally { runCatching { awake?.release() } }
    }

    /** The question stands over the running game, which waits for the answer. */
    private var asked = false

    private fun wentOn(save: SaveLid) {
        if (exitRequested || asked) return
        asked = true
        if (!menuOpen) opened()
        sheets.open { Leaving.wentOn(gameTitle, whenOf(save.at), { cloud?.take(); next(gameId, "") }, sheets::back) }
    }

    /** What friends see: this game, its version, and whether there is a place beside the player. */
    private fun sayPlaying() {
        val game = menu?.game ?: return
        val online = game.multiplayer?.online == true
        val free = online && gameId !in launchConfig.behind && !onlineGame.visit && (onlineGame.role == 1 || (firstFramePresented && !gamepads.taken(1) && NativePortBridge.net.listens()))
        network.play(gameId, if (free) 2 else 0, if (online) game.build else "")
    }

    // ---- A friend on another device ------------------------------------------------------------

    private var meets: OnlineGame? = null
    private val onlineGame get() = meets ?: meet(launchConfig.visit)
    private fun meet(host: String) = OnlineGame(host, launchConfig.live) { n -> menu?.hails?.say(Hailed(n.who, title = n.title, text = n.text, bye = !n.good)) }.also { meets = it }

    /** The friend whose invite was taken in the middle of this game. It goes over as soon as theirs is there. */
    private var soon = ""

    private fun goesOver(s: Social) {
        val host = soon.takeIf { it.isNotEmpty() && s.open } ?: return
        if (s.hasPlace(host, gameId)) return goTo(host)
        if (s.goesTo(host)) return
        soon = ""
        onlineGame.waits("")
        // Taken back, or they never started the game. If the player changed their mind, they know.
        if (s.person(host) != null) menu?.hails?.say(Hailed(host, title = "@$host did not start the game", text = "You play on here", bye = true))
    }

    /** The running game goes over to a friend's. It saves its own and closes it by itself. */
    private fun goTo(host: String) {
        menu?.close(sound = false)
        // Their game may still be loading. Nobody has to look at an empty page for that: the own one goes on until then.
        if (network.state.value.let { it.goesTo(host) && !it.hasPlace(host, gameId) }) {
            soon = host
            onlineGame.waits("Waiting for @$host")
            return onlineChanged()
        }
        soon = ""
        // First the visit, so that whoever was here before is no news any more.
        meet(host).network(network.state.value.open)
        lifecycleScope.launch {
            if (network.room.value != null) network.leaveRoom()
            network.visit(host)
            sayPlaying()
            onlineChanged()
        }
    }

    /** The visit is over, and the game is the player's own again. [why]: what they don't know yet. */
    private fun comeHome(why: String = "") {
        val host = onlineView.with
        meet("").network(network.state.value.open)
        network.stand()
        if (why.isNotEmpty()) menu?.hails?.say(Hailed(host, title = "You are out of @$host's game", text = why, bye = true))
        onlineChanged()
        sayPlaying()
    }
    override val goHome: (() -> Unit)? get() = if (launchConfig.live && onlineView.visit) ({ menu?.close(); comeHome() }) else null

    private var onlineView: OnlineView get() = over.online; set(v) { over.online = v }
    private var way: PlayLink? = null
    private var wayTo: NetRoom? = null
    private val wifi by lazy { QuickWifi(this) }

    override fun netReport(json: String) {
        val r = NetReport.of(json) ?: return
        runOnUiThread {
            onlineGame.heard(r)
            // The game has let go of the friend: so does the network.
            if (r.state == "ended" && !onlineGame.visit) network.stand()
            onlineChanged()
        }
    }

    /** Brings the game, the connection and the screen to what [onlineGame] says now. */
    private fun onlineChanged() {
        val v = onlineGame.view
        val before = onlineView
        if (v != before) onlineView = v
        if (v.with != before.with) NativePortBridge.playsWith(v.with)
        NativePortBridge.netRole(onlineGame.role)
        val room = network.room.value.takeIf { onlineGame.role != 0 }
        if (room != wayTo) {
            way?.close()
            wayTo = room
            val home = room?.takeIf { it.near.isNotEmpty() }?.let { NearWay(it, network::near, network::theirs, NativePortBridge.net::listens) }
            way = room?.let { PlayLink(it, NativePortBridge.net, home) { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY) } }
        }
        if (v.with != before.with) {
            // The second place is theirs: nobody here can take it meanwhile.
            gamepads.players = if (v.with.isEmpty()) launchConfig.localPlayers else 1
            menu?.players?.look()
        }
        wifi.hold(room != null)
        plays()
        if (v.over != null && before.over == null) { if (launchConfig.live && entryRunning) comeHome(v.over) else visitOver(v.over, v.again) }
    }

    private fun visitOver(why: String, again: Boolean) {
        driverManager.clearBootingMark()   // nothing was wrong with the start
        if (keyboard.state.value != null) keyboard.finish(false)
        if (touchEditor.state.value != null) touchEditor.close()
        menu?.close(sound = false)
        sheets.closeAll()
        if (ownsMount) gamepads.releaseAll()
        feel.no()
        val host = onlineView.with
        sheets.open { Leaving.out(host, why, ::exitPort, if (again) ({ next(gameId, host) }) else null) }
    }

    // ---- Life --------------------------------------------------------------------------------

    private var leaving: kotlinx.coroutines.Job? = null

    override fun onResume() {
        super.onResume()
        enterImmersiveMode()
        power.resume()
        play.resume()
        leaving?.cancel()
        online(true)
    }

    override fun onStart() {
        super.onStart()
        if (firstFramePresented) driverManager.away(false)
    }

    override fun onStop() {
        super.onStop()
        if (firstFramePresented && !exitRequested) driverManager.away(true)
    }

    override fun onPause() {
        play.pause()
        fingers.stop()
        // Together with a friend a short call or message must not end it: they see that this player is away.
        leaving = if (exitRequested) { online(false); null } else lifecycleScope.launch {
            if (onlineGame.role != 0) delay(AWAY_MS) else rest()
            online(false)
        }
        if (ownsMount) gamepads.releaseAll()
        power.pause()
        hold.release()
        layers.forget()
        chord.clear()
        menu?.rest()
        super.onPause()
    }

    override fun onDestroy() {
        NativePortBridge.setGpuTurbo(false)
        NativePortBridge.achievementListener = null
        NativePortBridge.asks = null
        inputManager?.unregisterInputDeviceListener(inputListener)
        inputManager = null
        way?.close()
        wifi.hold(false)
        kotlin.concurrent.thread { speaker.turn(false) }
        if (!entryRunning) unmountPort()
        play.close()
        super.onDestroy()
        // A session is over, whether the player left or the game ended by itself: its process goes with it. The next start gets a fresh one
        // (games keep things in memory that don't survive a second start), and the launcher sees that nothing runs any more: only then it says
        // why a game closed before its first picture, takes the saves and goes on with what waited for the game.
        if (launchAttempted && (exitRequested || isFinishing)) {
            driverManager.endsInOrder()
            android.os.Process.killProcess(android.os.Process.myPid())
        }
    }

    private fun maybeStartPort() {
        if (!ownsMount || launchAttempted || isDestroyed || exitRequested) return
        if (currentSurface == null) return
        val execDir = pendingExecDir ?: return
        launchAttempted = true
        startPort(execDir, pendingEntryLib, pendingEntrySymbol)
    }

    private fun exitPort() {
        if (exitRequested) return
        exitRequested = true
        checkFirstFrame()   // only a presented frame says that the start was fine
        if (firstFramePresented) driverManager.endsInOrder()   // from here on the player has left, whatever happens while it ends
        if (onlineGame.visit) driverManager.clearBootingMark()   // left while joining: nothing failed
        if (wayTo == null && !network.waits.value) { finish(); return }
        // A goodbye, so the other one doesn't wait for this player to come (back).
        lifecycleScope.launch { kotlinx.coroutines.withTimeoutOrNull(800) { network.leaveRoom() }; finish() }
    }

    private fun checkFirstFrame(frames: Long = NativePortBridge.nativePresentedFrames()) {
        if (!firstFramePresented && frames > 0) {
            firstFramePresented = true
            driverManager.pictured()
            plays()
        }
    }

    private fun startPort(execDir: File, entryLib: String, entrySymbol: String) {
        val entry = runCatching { entryFile(execDir, entryLib, entrySymbol) }.getOrElse {
            fail("missing file: $entryLib")
            return
        }
        entryRunning = true
        kotlin.concurrent.thread(name = "ParadoxPortLauncher") {
            // The port's entry (and, for SDL_main-style ports, its render loop) runs on this
            // thread, so the performance hints are about it.
            power.gameThread(android.os.Process.myTid())
            val error = runCatching {
                NativePortBridge.nativeRunPort(entry.absolutePath, entryLib, entrySymbol)
            }.getOrElse { it.message ?: "Native launch failed" }
            runOnUiThread {
                checkFirstFrame()
                entryRunning = false
                if (error == null && firstFramePresented) driverManager.endsInOrder()
                if (isDestroyed || error == null) {
                    // A port that returns before any frame (e.g. its renderer could not start
                    // on this driver) keeps the boot mark, so the launcher's guard reverts it.
                    unmountPort()
                    onlineGame.gameOver()
                    onlineChanged()
                    if (!isDestroyed && onlineGame.view.over == null) finish()
                } else {
                    fail(error)
                }
            }
        }
    }

    private fun unmountPort() {
        if (!ownsMount) return
        ownsMount = false
        power.running = false
        NativePortBridge.nativeUnmount()
    }

    // ---- On-screen pad ---------------------------------------------------------------------

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) touchUsed = true
        touchFingers = when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_MOVE -> ev.pointerCount
            MotionEvent.ACTION_POINTER_UP -> ev.pointerCount - 1
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> 0
            else -> touchFingers
        }
        if (touchFingers > 0 && touchHidePending && ev.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            touchHidePending = false   // touched again: the pad stays
        }
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && touchMode == TouchMode.AUTO && !touchVisible && ownsMount &&
            over.playing && !layers.any
        ) {
            touchVisible = true
            swallowTouch = !forTheGame(ev)
        }
        if (swallowTouch) {
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) swallowTouch = false
            return true
        }
        val handled = super.dispatchTouchEvent(ev)
        if (touchFingers == 0 && touchHidePending) hideTouchControls()
        return handled
    }

    /** A game that reads the fingers itself also gets the one that brings its buttons back, unless one of them will be right there. */
    private fun forTheGame(ev: MotionEvent): Boolean {
        val own = portTouch?.takeIf { it.touch } ?: return false
        val (w, h) = screenSize
        val dp = resources.displayMetrics.density
        if (own.placed(touchPlaces, w, h).covers(ev.x / dp, ev.y / dp)) return false
        NativePortBridge.setTouchPlayer(gamepads.touchPlayer + 1)   // whose finger it is, before the finger itself
        return true
    }

    private fun useTouch(mode: TouchMode) {
        touchMode = mode
        touchHidePending = false
        if (mode == TouchMode.ON) touchVisible = true
        if (mode == TouchMode.OFF) hideTouchControls()
    }

    private fun hideTouchControls() {
        if (!touchVisible) return
        if (touchMode == TouchMode.ON) return
        if (touchFingers > 0 && touchMode == TouchMode.AUTO) {   // never cut off a held touch control: hide when the fingers lift
            touchHidePending = true
            return
        }
        touchHidePending = false
        touchVisible = false
        if (ownsMount) {
            gamepads.setTouchButtons(0)
            gamepads.setTouchStick(0f, 0f)
            gamepads.setTouchAim(0f, 0f)
        }
    }

    /** A real stick, trigger or HAT pushed past a light touch (not drift or noise). */
    private fun padMoved(event: MotionEvent): Boolean {
        if (!event.isFromSource(InputDevice.SOURCE_JOYSTICK) || event.actionMasked != MotionEvent.ACTION_MOVE) return false
        val axes = intArrayOf(
            MotionEvent.AXIS_X, MotionEvent.AXIS_Y, MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ,
            MotionEvent.AXIS_HAT_X, MotionEvent.AXIS_HAT_Y, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_RTRIGGER
        )
        return axes.any { kotlin.math.abs(event.getAxisValue(it)) > 0.4f }
    }

    // ---- Buttons -----------------------------------------------------------------------------

    private val directions = setOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT)
    private val repeats = directions + setOf(KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2)
    /** What the menu may use. Anything else (volume, screenshots) always goes to Android. */
    private val menuKeys = directions + setOf(
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_MENU,
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y,
        KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1,
        KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2, KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR
    )

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        if (!down && event.action != KeyEvent.ACTION_UP) return super.dispatchKeyEvent(event)
        val key = event.keyCode
        // Only a controller of whoever plays by touch puts the touch buttons away.
        if (down && ControllerDetector.isGamepad(event.device) && gamepads.playerOf(event.deviceId) == gamepads.touchPlayer) {
            touchUsed = false
            if (touchVisible) hideTouchControls()
        }
        if (layoutAuto && down && event.deviceId != lastPadId && gamepads.isFirstPlayer(event.deviceId)) event.device?.let(::followLayout)
        if (down && event.repeatCount == 0 && joins(event)) return true
        if (key == KeyEvent.KEYCODE_BUTTON_MODE) {
            // Home closes one thing at a time: an open keyboard first.
            if (down && event.repeatCount == 0) { if (keyboard.state.value != null) keyboard.finish(false) else if (touchEditor.state.value != null) touchEditor.close() else if (over.playing) menu?.toggle() else askToStop() }
            return true
        }
        if (typed(event, down)) return true
        val code = gamepads.positional(event)
        if (code in menuKeys && toMenu(event, code, down)) return true
        // Dispatch before Android or Compose can turn a gameplay key into a click.
        if (ownsMount && gamepads.key(event, down)) return true
        when (event.keyCode) {
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B,
            KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y -> return true
        }
        return super.dispatchKeyEvent(event)
    }

    /** A connected keyboard types straight into the open text or the Custom window. */
    private fun typed(event: KeyEvent, down: Boolean): Boolean {
        val key = event.keyCode
        val pad = key in menuKeys && key != KeyEvent.KEYCODE_ENTER
        if (keyboard.state.value != null) {
            if (keyboard.state.value?.phone == true && !pad && key != KeyEvent.KEYCODE_ESCAPE) return false
            return !pad && down && keyboard.hardware(key, event.unicodeChar)
        }
        if (!sheets.counts) return false
        val digit = if (key in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9) key - KeyEvent.KEYCODE_NUMPAD_0 + KeyEvent.KEYCODE_0 else key
        if (digit !in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 && digit != KeyEvent.KEYCODE_DEL) return false
        if (down) sheets.press(digit)
        return true
    }

    /** True when the menu (or a window in it) has this button, so the game must not hear of it. */
    private fun toMenu(event: KeyEvent, code: Int, down: Boolean): Boolean {
        if (!down) {
            chord -= chordKey(event)
            // After a touch Android keeps the first direction press for itself; only its end arrives.
            if (!seenDown.remove(code) && code in directions && layers.any) pressMenu(code)
            menu?.release(code)
            hold.release(code)
            return layers.up(code)
        }
        seenDown += code
        if (event.repeatCount > 0) return layers.any
        if (pressMenu(code)) return true
        chordKey(event).let { if (it != 0) chord += it }
        if (!opensMenu()) return false
        menu?.open()
        return menuOpen
    }

    private fun pressMenu(code: Int): Boolean {
        if (!layers.down(code)) return false
        if (code in repeats) {
            var again = false
            hold.press(code) { if (again) layers.repeat(code) else again = true }
        }
        return true
    }

    /** Which button of the combination this is. Pads without a Select use Back. */
    private fun chordKey(event: KeyEvent): Int = when (event.keyCode) {
        KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_START -> event.keyCode
        KeyEvent.KEYCODE_BACK -> if (event.device?.hasKeys(KeyEvent.KEYCODE_BUTTON_SELECT)?.firstOrNull() == true) 0 else KeyEvent.KEYCODE_BUTTON_SELECT
        else -> 0
    }

    /** Select and Start; all four with L1 and R1 when the game uses Select and Start itself. */
    private fun opensMenu(): Boolean = KeyEvent.KEYCODE_BUTTON_SELECT in chord && KeyEvent.KEYCODE_BUTTON_START in chord &&
        (!launchConfig.portHandlesSelectStart || (KeyEvent.KEYCODE_BUTTON_L1 in chord && KeyEvent.KEYCODE_BUTTON_R1 in chord))

    /** Android's Back and Menu, when the game did not take them. While the menu is open they never get here. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode != KeyEvent.KEYCODE_MENU && keyCode != KeyEvent.KEYCODE_BACK) return super.onKeyDown(keyCode, event)
        if (event == null || event.repeatCount == 0) { if (over.playing) menu?.open() else askToStop() }
        return true
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        val pad = ControllerDetector.isGamepad(event.device) && gamepads.playerOf(event.deviceId) == gamepads.touchPlayer
        if (pad && (touchVisible || touchUsed) && padMoved(event)) { touchUsed = false; if (touchVisible) hideTouchControls() }
        if (layoutAuto && event.deviceId != lastPadId && gamepads.isFirstPlayer(event.deviceId) && event.isFromSource(InputDevice.SOURCE_JOYSTICK)) event.device?.let(::followLayout)
        if (!layers.any) return (ownsMount && gamepads.motion(event)) || super.onGenericMotionEvent(event)
        if (!event.isFromSource(InputDevice.SOURCE_JOYSTICK) || event.actionMasked != MotionEvent.ACTION_MOVE) return super.onGenericMotionEvent(event)
        sticks.feed(event)
        val key = stickKey(event)
        when {
            heldStick == -1 -> if (key == 0) heldStick = 0
            key != heldStick -> {
                if (heldStick != 0) { hold.release(heldStick); layers.up(heldStick) }
                heldStick = key
                if (key != 0) pressMenu(key)
            }
        }
        return true
    }

    private fun enterImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    companion object {
        /** How long a friend waits for whoever has another app in front. */
        private const val AWAY_MS = 180_000L
        /** A game that draws even pictures for so long behind the loading picture has forgotten to say that it is done. */
        private const val HIDDEN_MOST = 240_000L
        /** What a game reports with `report_setting` when one of its own buttons opens the menu. Value: "friends" or nothing. */
        private const val OPEN_MENU = "menu.open"
        const val EXTRA_GAME_ID = "game_id"
        const val EXTRA_GAME_TITLE = "game_title"
        const val EXTRA_GAME_VERSION = "game_version"
        const val EXTRA_ENGINE = "engine"
        const val EXTRA_ARCHIVE_PATH = "archive_path"
        const val EXTRA_ENTRY_LIB = "entry_lib"
        const val EXTRA_ENTRY_SYMBOL = "entry_symbol"
        const val EXTRA_DRIVER_ID = "driver_id"
        const val EXTRA_DRIVER_NAME = "driver_name"
        const val EXTRA_DRIVER_DIR = "driver_dir"
        const val EXTRA_DRIVER_LIB = "driver_lib"
        const val EXTRA_PRESENT_MODE = "present_mode"
        const val EXTRA_FPS_CAP = "fps_cap"
        const val EXTRA_RES_SCALE = "res_scale"
        const val EXTRA_CACHE_MB = "cache_mb"
        const val EXTRA_GPU_TURBO = "gpu_turbo"
        const val EXTRA_SHOW_HUD = "show_hud"
        /** One JSON string: layout, confirm swap, deadzone, env, tweaks, mods… ([LaunchConfig]). */
        const val EXTRA_LAUNCH_CONFIG = "launch_config"

        fun createIntent(
            context: Context,
            gameId: String,
            gameTitle: String,
            engine: String,
            archivePath: String,
            entryLib: String,
            entrySymbol: String,
            driverId: String,
            driverName: String,
            driverDir: String,
            driverLib: String,
            presentMode: String,
            fpsCap: Int,
            resScale: Float,
            cacheMb: Int,
            gpuTurbo: Boolean,
            showHud: Boolean,
            config: LaunchConfig = LaunchConfig(),
            version: String = ""
        ): Intent = Intent(context, PortRunnerActivity::class.java).apply {
            putExtra(EXTRA_LAUNCH_CONFIG, config.toJson())
            putExtra(EXTRA_GAME_ID, gameId)
            putExtra(EXTRA_GAME_TITLE, gameTitle)
            putExtra(EXTRA_GAME_VERSION, version)
            putExtra(EXTRA_ENGINE, engine)
            putExtra(EXTRA_ARCHIVE_PATH, archivePath)
            putExtra(EXTRA_ENTRY_LIB, entryLib)
            putExtra(EXTRA_ENTRY_SYMBOL, entrySymbol)
            putExtra(EXTRA_DRIVER_ID, driverId)
            putExtra(EXTRA_DRIVER_NAME, driverName)
            putExtra(EXTRA_DRIVER_DIR, driverDir)
            putExtra(EXTRA_DRIVER_LIB, driverLib)
            putExtra(EXTRA_PRESENT_MODE, presentMode)
            putExtra(EXTRA_FPS_CAP, fpsCap)
            putExtra(EXTRA_RES_SCALE, resScale)
            putExtra(EXTRA_CACHE_MB, cacheMb)
            putExtra(EXTRA_GPU_TURBO, gpuTurbo)
            putExtra(EXTRA_SHOW_HUD, showHud)
        }
    }
}
