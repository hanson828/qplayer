package dev.t1m3.qplayer.android.kmp

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.RoundedCorner
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import dev.t1m3.qplayer.android.kmp.files.AndroidFilePickers
import dev.t1m3.qplayer.android.kmp.fonts.AndroidLyricFontHost
import dev.t1m3.qplayer.android.kmp.lyrics.AndroidTemperaGraphics
import dev.t1m3.qplayer.android.kmp.playback.OverlayLyricWindow
import dev.t1m3.qplayer.android.kmp.playback.PlaybackService
import dev.t1m3.qplayer.app.LocalLyricFontFamily
import dev.t1m3.qplayer.app.QPlayerApp
import dev.t1m3.qplayer.app.QPlayerTheme
import dev.t1m3.qplayer.app.bridge.Insets
import dev.t1m3.qplayer.app.components.collectDerived
import dev.t1m3.qplayer.app.player.lyrics.JvmLyricScene
import dev.t1m3.qplayer.app.player.lyrics.JvmTemperaScene
import dev.t1m3.qplayer.app.rememberLyricFontFamily
import dev.t1m3.qplayer.app.rememberUiFontFamily
import dev.t1m3.qplayer.app.shell.ShellInsets
import dev.t1m3.qplayer.lyric.tempera.TemperaCompositor
import dev.t1m3.qplayer.settings.SettingsCatalog
import java.util.Locale

class MainActivity : ComponentActivity() {

    private val app get() = application as QPlayerKmpApplication

    private val temperaScene by lazy {
        JvmTemperaScene(app.bridge, { AndroidTemperaGraphics(assets, AndroidLyricFontHost.temperaTypeface()) }) {
                graphics, page, frame, dark, now ->
            drawIntoCanvas { canvas ->
                val width = size.width.toInt()
                val height = size.height.toInt()
                graphics.bind(canvas.nativeCanvas, width, height)
                try {
                    TemperaCompositor.composite(graphics, page, frame, density, width, height, dark, now) { }
                } finally {
                    graphics.unbind()
                }
            }
        }
    }

    /** Audio-read (library scan) and notification (media controls) permissions, asked together. */
    private val permissionRequest = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        if (grants[app.audioPermission] == true) app.scanLocalMusic()
    }

    /** singleTask: a launcher widget tap on a running app arrives here, not in onCreate. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShellIntent(intent)
    }

    /** The 4x2 widget's queue button opens the app on the play queue. */
    private fun handleShellIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_QUEUE, false) != true) return
        intent.removeExtra(EXTRA_OPEN_QUEUE)
        dev.t1m3.qplayer.app.shell.ShellRequests.requestOpenQueue()
    }

    private var debugReceiver: BroadcastReceiver? = null
    private var startupFrame: StartupFrame? = null
    private var startupResumed = false

    private val reapplySystemBars = Runnable { applySystemBars() }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        val bridge = app.bridge
        applySystemBars()
        app.hostServices.attach(this)
        // Activity-result launchers must be registered before the activity starts.
        AndroidFilePickers.register(this)
        // Removing the task clears the playback listener; a new activity reinstalls it.
        app.attachPlaybackService(bridge.controller)
        PlaybackService.refreshWidgets(this, false)
        handleShellIntent(intent)
        registerDebugReceiver()
        setContent {
            // The font setting drives the UI face, as it drove the QML text.
            val fontSelection by AndroidLyricFontHost.selection.collectAsState()
            val fontRevision by AndroidLyricFontHost.revision.collectAsState()
            val selectedFont = remember(fontSelection, fontRevision) {
                AndroidLyricFontHost.uiFontFamily(fontSelection)
            }
            val uiFont = selectedFont ?: rememberUiFontFamily { file, weight -> Font(file, weight) }
            QPlayerTheme(bridge, uiFont) {
                // System bar icons follow the app's resolved theme, not the OS one.
                val settings by bridge.settings.state.collectAsState()
                val lyricSurfaceOpen by bridge.lyrics.state.collectDerived { it.lyricsOpen || it.temperaOpen }
                val config = LocalConfiguration.current
                val wantImmersive = lyricSurfaceOpen || config.orientation == Configuration.ORIENTATION_LANDSCAPE
                LaunchedEffect(
                    settings.resolvedDark,
                    lyricSurfaceOpen,
                    config.orientation,
                    config.screenWidthDp,
                    config.screenHeightDp,
                    config.uiMode,
                ) {
                    restoreSystemBars()
                }
                // Every system back press goes through the shell's back order; with
                // nothing left to close it asks the host to move the task back.
                BackHandler { bridge.navigation.pressBack() }

                val baseDensity = LocalDensity.current
                val scale = settings.int(SettingsCatalog.UI_SCALE_KEY, SettingsCatalog.UI_SCALE_DEFAULT)
                    .coerceIn(SettingsCatalog.UI_SCALE_MIN, SettingsCatalog.UI_SCALE_MAX) / 100f
                val density = remember(baseDensity, scale) {
                    if (scale == 1f) baseDensity else Density(baseDensity.density * scale, baseDensity.fontScale)
                }
                LaunchedEffect(density.density) {
                    val pixelRatio = density.density.toDouble()
                    app.ownerTasks.execute { bridge.controller.setPixelRatio(pixelRatio) }
                }
                // Convert physical safe-area pixels at the same density used to lay out the app.
                val safe = (if (wantImmersive) WindowInsets.navigationBars.union(WindowInsets.captionBar) else WindowInsets.systemBars)
                    .union(WindowInsets.displayCutout)
                val view = LocalView.current
                var cornerRadiusPx by remember { mutableIntStateOf(readScreenCornerRadiusPx(view)) }
                DisposableEffect(view, config) {
                    val refresh = { cornerRadiusPx = readScreenCornerRadiusPx(view) }
                    refresh()
                    val listener = object : View.OnAttachStateChangeListener {
                        override fun onViewAttachedToWindow(v: View) {
                            v.post(refresh)
                        }
                        override fun onViewDetachedFromWindow(v: View) = Unit
                    }
                    view.addOnAttachStateChangeListener(listener)
                    if (view.isAttachedToWindow) view.post(refresh)
                    onDispose { view.removeOnAttachStateChangeListener(listener) }
                }
                val insets = with(density) {
                    ShellInsets(
                        left = safe.getLeft(this, LayoutDirection.Ltr).toDp(),
                        top = safe.getTop(this).toDp(),
                        right = safe.getRight(this, LayoutDirection.Ltr).toDp(),
                        bottom = safe.getBottom(this).toDp(),
                        cornerRadius = if (cornerRadiusPx > 0) cornerRadiusPx.toDp() else 0.dp,
                    )
                }
                LaunchedEffect(insets) {
                    bridge.system.setInsets(
                        Insets(insets.left.value, insets.top.value, insets.right.value, insets.bottom.value),
                    )
                }
                val lyricFont = rememberLyricFontFamily(
                    fontSelection, settings.int("lyricFontWeight", 2), fontRevision,
                    custom = AndroidLyricFontHost::lyricFontFamily,
                ) { file, weight -> Font(file, weight) }
                CompositionLocalProvider(LocalDensity provides density, LocalLyricFontFamily provides lyricFont) {
                    QPlayerApp(bridge = bridge, insets = insets, lyricScene = JvmLyricScene,
                        temperaScene = temperaScene.content)
                }
            }
        }
        if (!startupPermissionsRequested) startupFrame = StartupFrame(window.decorView)
    }

    override fun onStart() {
        super.onStart()
        temperaScene.setActive(true)
    }

    override fun onStop() {
        temperaScene.setActive(false)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        app.hostServices.attach(this)
        // System overlays (permission dialogs, PiP, the install grant) can reset the bars.
        restoreSystemBars()
        // Back from the unknown-sources grant: resume the parked install without re-downloading.
        app.hostServices.updateInstaller?.resumePendingInstall()
        val controller = app.bridge.controller
        app.ownerTasks.execute {
            // Restart a decoder that an OEM focus loss paused without a matching gain,
            // then force-sync the notification; finish a QR login confirmed meanwhile.
            controller.ensurePlaying()
            if (controller.isPlaying) app.requestPlaybackRefresh()
            controller.pollQrLogin()
            if (app.settingsCore.bool(SettingsCatalog.OVERLAY_LYRIC_KEY)) {
                // Back from the overlay grant page: show the window now that it may draw.
                runOnUiThread { OverlayLyricWindow.setWanted(applicationContext, true) }
            }
        }
    }

    override fun onPostResume() {
        super.onPostResume()
        // The release check must not wait for the permission dialog or window focus.
        if (!startupUpdateCheckStarted && !isDebuggable()) {
            startupUpdateCheckStarted = true
            val controller = app.bridge.controller
            app.ownerTasks.execute { controller.checkForUpdate() }
        }
        startupResumed = true
        maybeRunStartup()
    }

    override fun onPause() {
        startupResumed = false
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applySystemBars()
            maybeRunStartup()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        restoreSystemBars()
        OverlayLyricWindow.onConfigurationChanged()
    }

    override fun onDestroy() {
        window.peekDecorView()?.removeCallbacks(reapplySystemBars)
        startupFrame?.dispose()
        startupFrame = null
        debugReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (_: IllegalArgumentException) {
            }
        }
        debugReceiver = null
        app.hostServices.detach(this)
        super.onDestroy()
    }

    private fun maybeRunStartup() {
        if (startupFrame?.drawn != true || !startupResumed || !hasWindowFocus() || isFinishing) return
        startupFrame = null
        if (startupPermissionsRequested) return
        startupPermissionsRequested = true
        requestStartupPermissions()
        val controller = app.bridge.controller
        app.ownerTasks.execute { controller.refreshPluginCatalog() }
    }

    private inner class StartupFrame(private val view: View) :
        ViewTreeObserver.OnDrawListener, View.OnAttachStateChangeListener, Runnable {
        var drawn = false
            private set
        private var drawPosted = false

        init {
            view.addOnAttachStateChangeListener(this)
            if (view.isAttachedToWindow) onViewAttachedToWindow(view)
        }

        override fun onViewAttachedToWindow(v: View) {
            v.viewTreeObserver.addOnDrawListener(this)
        }

        override fun onViewDetachedFromWindow(v: View) {
            v.removeCallbacks(this)
            val observer = v.viewTreeObserver
            if (observer.isAlive) observer.removeOnDrawListener(this)
            drawPosted = false
        }

        override fun onDraw() {
            if (drawPosted) return
            drawPosted = true
            // Leave the draw traversal before removing the listener or launching a dialog.
            view.post(this)
        }

        override fun run() {
            dispose()
            drawn = true
            app.onFirstFrameDrawn()
            maybeRunStartup()
        }

        fun dispose() {
            if (drawn) return
            view.removeOnAttachStateChangeListener(this)
            if (view.isAttachedToWindow) onViewDetachedFromWindow(view)
        }
    }

    private fun restoreSystemBars() {
        applySystemBars()
        // Some OEMs reset the bar appearance during the next decor layout.
        val decor = window.decorView
        decor.removeCallbacks(reapplySystemBars)
        decor.post(reapplySystemBars)
    }

    @Suppress("DEPRECATION")
    private fun applySystemBars() {
        val decor = window.peekDecorView() ?: return
        val bridge = app.bridge
        val lyrics = bridge.lyrics.state.value
        val lyricSurface = lyrics.lyricsOpen || lyrics.temperaOpen
        val fullscreen = lyricSurface || resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val lightBackground = !lyricSurface && !bridge.settings.state.value.resolvedDark

        WindowCompat.setDecorFitsSystemWindows(window, false)
        // HarmonyOS otherwise reserves space for the hidden status bar.
        if (fullscreen) window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        val bars = WindowCompat.getInsetsController(window, decor)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.isAppearanceLightStatusBars = lightBackground
        bars.isAppearanceLightNavigationBars = lightBackground
        if (fullscreen) bars.hide(WindowInsetsCompat.Type.statusBars()) else bars.show(WindowInsetsCompat.Type.statusBars())
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
    }

    private fun readScreenCornerRadiusPx(view: View): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val rootInsets = view.rootWindowInsets ?: window.decorView.rootWindowInsets
            if (rootInsets != null) {
                val radius = maxOf(
                    rootInsets.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius ?: 0,
                    rootInsets.getRoundedCorner(RoundedCorner.POSITION_TOP_RIGHT)?.radius ?: 0,
                    rootInsets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT)?.radius ?: 0,
                    rootInsets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_RIGHT)?.radius ?: 0,
                )
                if (radius > 0) return radius
            }
        }
        val resId = resources.getIdentifier("rounded_corner_radius", "dimen", "android")
        return if (resId != 0) resources.getDimensionPixelSize(resId) else 0
    }

    /**
     * The library scan needs the audio-read permission; Android 13+ also needs
     * POST_NOTIFICATIONS for the media notification (best-effort: playback works without).
     */
    private fun requestStartupPermissions() {
        val missing = buildList {
            if (granted(app.audioPermission)) app.scanLocalMusic() else add(app.audioPermission)
            if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (missing.isNotEmpty()) permissionRequest.launch(missing.toTypedArray())
    }

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun isDebuggable() = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    /** Debug builds: `adb shell am broadcast -a dev.t1m3.qplayer.DEBUG --es cmd status`. */
    private fun registerDebugReceiver() {
        if (debugReceiver != null || !isDebuggable()) return
        val controller = app.bridge.controller
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val cmd = intent.getStringExtra("cmd").orEmpty()
                val arg = intent.getStringExtra("arg").orEmpty()
                Log.i("qplayer.debug", "cmd=$cmd arg=$arg")
                when (cmd.lowercase(Locale.ROOT)) {
                    "recreate" -> recreate()
                    "swipe", "fling" -> debugSwipe(arg)
                    else -> app.ownerTasks.execute {
                        controller.debugCommand(cmd, arg)
                        if (cmd.equals("status", ignoreCase = true)) Log.i("qplayer.debug", controller.debugStatus())
                    }
                }
            }
        }
        ContextCompat.registerReceiver(this, receiver, IntentFilter(DEBUG_ACTION), ContextCompat.RECEIVER_EXPORTED)
        debugReceiver = receiver
    }

    /** A vertical fling across the content, `down` or (default) up. */
    private fun debugSwipe(direction: String) {
        val view = window.decorView
        val w = view.width
        val h = view.height
        if (w <= 0 || h <= 0) return
        val x = w * 0.62f
        val down = direction.trim().lowercase(Locale.ROOT) == "down"
        val y0 = if (down) h * 0.28f else h * 0.72f
        val y1 = if (down) h * 0.78f else h * 0.22f
        val start = SystemClock.uptimeMillis()
        fun send(time: Long, action: Int, y: Float) {
            val event = MotionEvent.obtain(start, time, action, x, y, 0)
            view.dispatchTouchEvent(event)
            event.recycle()
        }
        send(start, MotionEvent.ACTION_DOWN, y0)
        for (i in 1..10) send(start + i * 16L, MotionEvent.ACTION_MOVE, y0 + (y1 - y0) * i / 10f)
        send(start + 180L, MotionEvent.ACTION_UP, y1)
    }

    companion object {
        /** Boolean extra: open the play queue once the shell is up. */
        const val EXTRA_OPEN_QUEUE = "dev.t1m3.qplayer.extra.OPEN_QUEUE"
        private const val DEBUG_ACTION = "dev.t1m3.qplayer.DEBUG"

        private var startupPermissionsRequested = false
        private var startupUpdateCheckStarted = false
    }
}
