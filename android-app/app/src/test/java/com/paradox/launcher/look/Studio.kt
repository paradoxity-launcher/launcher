// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.look

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.WindowRecomposerPolicy
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.compose.ui.unit.Density
import androidx.core.content.res.ResourcesCompat
import androidx.lifecycle.ViewModelProvider
import com.paradox.launcher.MainActivity
import com.paradox.launcher.ParadoxUiState
import com.paradox.launcher.ParadoxViewModel
import com.paradox.launcher.R
import com.paradox.launcher.debug.ScreenCheck
import com.paradox.launcher.parts.Hands
import com.paradox.launcher.parts.LocalHands
import com.paradox.launcher.shell.Units
import com.paradox.launcher.skin.HouseSkin
import com.paradox.launcher.skin.Look
import com.paradox.launcher.skin.SignSet
import com.paradox.launcher.skin.SkinFolder
import java.io.File
import java.time.Duration
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowEnvironment

/** A screen to look at: its size in dp and how many dots a dp has. */
data class Screen(val name: String, val wide: Int, val high: Int, val density: Float, val touch: Boolean, val letters: Float = 1f) {
    val units: Units get() = Units.fit(wide.toFloat(), high.toFloat(), touch, letters)

    companion object {
        val TV = Screen("16x9", 1280, 720, 1f, false)
        val PHONE = Screen("20x9", 800, 360, 2f, true)
        val SQUARE = Screen("4x3", 480, 360, 2f, true)
        val HANDHELD = Screen("rp5", 914, 411, 2f, true)
        val BIG_LETTERS = Screen("big", 800, 360, 2f, true, 1.3f)
        val all = listOf(TV, PHONE, SQUARE)
    }
}

/**
 * Draws screens of the launcher on this computer, without a phone. The pictures go to `app/build/look`, and [ScreenCheck] asks the
 * same questions about each of them. How to use it: `android-app/build_apk.ps1 -Look -Only "*HomeLook*"`.
 */
object Studio {
    /** Numbers as in the app, whatever language this computer speaks ([com.paradox.launcher.ParadoxApp]). */
    init { Locale.setDefault(Locale.Category.FORMAT, Locale.US) }

    val out: File by lazy { File(System.getProperty("paradox.look.out") ?: "build/look").apply { mkdirs() } }

    /** With PARADOX_WEAR=<folder> all pages are looked at in the look of a real game, else in our own sample's. */
    val worn: File? = System.getenv("PARADOX_WEAR")?.let(::File)
    val sample: File = worn ?: File("../../tools/skin/samples/lighthouse")

    /** Every look there is: the plain one, our sample, and those of the real games where they lie. They are not part of the public source. [room]: for the letters. */
    fun looks(room: File): List<Look> {
        val read = SkinFolder(room, requireNotNull(ResourcesCompat.getFont(RuntimeEnvironment.getApplication(), R.font.archivo_regular)))
        val games = File("src/looksPrivate/assets/looks").listFiles { f: File -> File(f, "skin.json").isFile }.orEmpty().sortedBy { it.name }
        return listOf(Look(HouseSkin.skin)) + (listOf(File("../../tools/skin/samples/lighthouse")) + games).map { requireNotNull(read.read(it.name, it)) { it.name } }
    }

    /** An open screen. Time only goes on when [pass] says so. */
    class Shown(val view: View, val screen: Screen, private val clock: BroadcastFrameClock, private val touch: (MotionEvent) -> Unit = { view.dispatchTouchEvent(it) }) {
        /** One picture, [ms] later. [whole]: also what follows from it. Without that, the test stands between two pictures, where a press can come too. */
        fun pass(ms: Long, whole: Boolean = true) {
            val main = shadowOf(Looper.getMainLooper())
            main.idleFor(Duration.ofMillis(ms))
            // What changed is worked out first, then everything that waits for a picture gets its time. On a phone Compose hears of a changed
            // value by itself. Here nobody would tell it, and a screen that stood still would stay so.
            repeat(if (whole) 2 else 1) { Snapshot.sendApplyNotifications(); clock.sendFrame(SystemClock.uptimeMillis() * 1_000_000 + it); main.idle() }
        }
        /** Picture by picture, as on a real screen: for whatever moves. */
        fun play(ms: Long) { var left = ms; while (left > 0) { pass(minOf(16, left)); left -= 16 } }
        private var since = 0L
        /** A finger, at a place in units. [what]: one of MotionEvent's actions. */
        fun finger(what: Int, x: Float, y: Float) {
            val now = SystemClock.uptimeMillis()
            if (what == MotionEvent.ACTION_DOWN) since = now
            val k = screen.density * screen.units.scale
            MotionEvent.obtain(since, now, what, x * k, y * k, 0).let { touch(it); it.recycle() }
        }
        /** Down and up again, [held] ms later. */
        fun tap(x: Float, y: Float, held: Long = 60) { finger(MotionEvent.ACTION_DOWN, x, y); play(held); finger(MotionEvent.ACTION_UP, x, y); play(32) }
        /** Pushes from one place to another in [ms], and lets go. */
        fun push(x: Float, y: Float, toX: Float, toY: Float = y, ms: Long = 160, letGo: Boolean = true) {
            finger(MotionEvent.ACTION_DOWN, x, y)
            val steps = (ms / 16).toInt().coerceAtLeast(1)
            for (i in 1..steps) { play(16); finger(MotionEvent.ACTION_MOVE, x + (toX - x) * i / steps, y + (toY - y) * i / steps) }
            if (letGo) { finger(MotionEvent.ACTION_UP, toX, toY); play(32) }
        }
        /** Where some words stand, in units. */
        fun words(what: String): Pair<Float, Float> {
            val k = screen.density * screen.units.scale
            picture()
            val all = ScreenCheck(view, k, screen.units.tap).texts
            val it = all.firstOrNull { t -> t.words == what } ?: error("No \"$what\" on the screen, only: ${all.joinToString { t -> t.words }}")
            return it.box.center.x / k to it.box.center.y / k
        }
        /** Are these words on the screen? */
        fun said(what: String): Boolean { picture(); return ScreenCheck(view, screen.density * screen.units.scale, screen.units.tap).texts.any { it.words == what } }
        fun picture(): Bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        fun save(name: String, b: Bitmap = picture()): Bitmap { File(out, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }; return b }
        /** New parts are only laid out when the screen is drawn. So it is drawn first, and a check that sees nothing at all is a mistake too. */
        // The dots of pixel letters are whole ones, so a real look with coarse letters can lie a little below the size that all others need.
        fun check(b: Bitmap = picture(), look: Look = Look.HOUSE): List<String> =
            ScreenCheck(view, screen.density * screen.units.scale, screen.units.tap) { 23.4f / (if (it == null) 1f else if (it == look.title) look.tallTitle else if (it == look.text) look.tall else 1f) }.run { problems(b).filterNot { worn != null && look.skin.pixel && "small letters" in it } + if (heard == 0) listOf("nothing on the screen can be heard") else emptyList() }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    fun show(screen: Screen, content: @Composable () -> Unit): Shown {
        // Time only moves in steps we ask for. Otherwise a picture that turns forever would never let the test go on.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val view = ComposeView(activity)
        // A clock of our own. Compose's one belongs to the first test of all and stands still in the others.
        // Main, not Main.immediate: as on a phone, what waits for a picture goes on after that picture was worked out, not in the middle of it.
        val clock = BroadcastFrameClock()
        view.setParentCompositionContext(view.createLifecycleAwareWindowRecomposer(Dispatchers.Main + clock, activity.lifecycle))
        view.setContent { CompositionLocalProvider(LocalDensity provides Density(screen.density, screen.letters), LocalHands provides Hands(SignSet.XBOX, screen.touch)) { content() } }
        val (w, h) = (screen.wide * screen.density).toInt() to (screen.high * screen.density).toInt()
        activity.setContentView(view, FrameLayout.LayoutParams(w, h))
        return Shown(view, screen, clock).also { it.pass(600) }
    }

    /** The whole launcher, as the phone starts it. Its games come from the test, and it never goes online. */
    class App(val activity: MainActivity, val vm: ParadoxViewModel, private val shown: Shown) {
        val view get() = shown.view
        fun play(ms: Long) = shown.play(ms)
        fun tap(x: Float, y: Float, held: Long = 60) = shown.tap(x, y, held)
        fun push(x: Float, y: Float, toX: Float) = shown.push(x, y, toX)
        fun picture() = shown.picture()
        fun save(name: String) = shown.save(name)
        /** The launcher wears the game in front, on every page. */
        fun check(b: Bitmap = picture(), look: Look = vm.shell.places.top.look) = shown.check(b, look)

        fun down(code: Int) { send(KeyEvent.ACTION_DOWN, code) }
        fun up(code: Int) { send(KeyEvent.ACTION_UP, code) }
        /** Presses a button and lets go of it. */
        fun key(vararg codes: Int) = codes.forEach { down(it); play(48); up(it); play(48) }
        private fun send(what: Int, code: Int) { val now = SystemClock.uptimeMillis(); activity.dispatchKeyEvent(KeyEvent(now, now, what, code, 0)) }

        /** Where some words stand, in units. */
        fun words(what: String): Pair<Float, Float> = shown.words(what)
        /** Waits for work on other threads. Real time passes, but not much. */
        fun until(what: String, there: () -> Boolean) {
            val end = System.nanoTime() + 20_000_000_000
            while (!there()) { check(System.nanoTime() < end) { "Waited too long: $what" }; Thread.sleep(4); shown.pass(16) }
            play(48)
        }

        /** Waits until nothing changes any more: covers come from other threads, a moment later. */
        fun still() {
            var last = picture(); var same = 0
            until("the picture stands still") { shown.pass(60); Thread.sleep(16); val now = picture(); same = if (!vm.shell.busy && now.sameAs(last)) same + 1 else 0; last = now; same >= 4 }
        }

        /** What the launcher knows, changed by the test. */
        @Suppress("UNCHECKED_CAST")
        fun state(change: (ParadoxUiState) -> ParadoxUiState) {
            val field = ParadoxViewModel::class.java.getDeclaredField("_uiState").apply { isAccessible = true }
            (field.get(vm) as MutableStateFlow<ParadoxUiState>).update(change)
        }
    }

    /** [saved]: what the launcher finds in its settings, as if they were made before. */
    @OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
    fun app(screen: Screen, /** Until everything is read. */ wait: Boolean = true, saved: SharedPreferences.Editor.() -> Unit = {}): App {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        RuntimeEnvironment.setQualifiers("w${screen.wide}dp-h${screen.high}dp-land-${if (screen.density == 1f) "mdpi" else "xhdpi"}")
        RuntimeEnvironment.setFontScale(screen.letters)
        val app = RuntimeEnvironment.getApplication()
        // The parts of a screen only have names while a screen reader is on.
        shadowOf(app.getSystemService(AccessibilityManager::class.java)).run { setEnabled(true); setTouchExplorationEnabled(true) }
        app.getSharedPreferences("paradox_prefs", Context.MODE_PRIVATE).edit().putBoolean("migrated_from_aurora", true).putBoolean("auto_update_check", false).putLong("updates_last_check", System.currentTimeMillis()).putString("motion", "FULL").apply(saved).commit()
        ShadowEnvironment.addExternalDir("card")
        // Android keeps one maker of view models for the whole process: it would still hold the app of the test before.
        val maker = ViewModelProvider.AndroidViewModelFactory::class.java
        maker.declaredFields.filter { it.type == maker }.forEach { it.isAccessible = true; it.set(null, null) }
        val clock = BroadcastFrameClock()
        WindowRecomposerPolicy.setFactory { root -> root.createLifecycleAwareWindowRecomposer(Dispatchers.Main + clock) }
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val view = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        return App(activity, ViewModelProvider(activity)[ParadoxViewModel::class.java], Shown(view, screen, clock) { activity.dispatchTouchEvent(it) }).also { a -> if (wait) a.until("the launcher is loaded") { a.vm.uiState.value.loaded } else a.play(16) }
    }
}
