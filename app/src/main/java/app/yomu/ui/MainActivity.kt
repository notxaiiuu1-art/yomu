package app.yomu.ui

import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.yomu.Yomu
import app.yomu.core.CrashLog
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import app.yomu.ui.screens.HomeScreen
import androidx.compose.animation.SharedTransitionLayout
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

class MainActivity : ComponentActivity() {

    private val navigator = Navigator(HomeScreen())
    /** The animated Y on a cold start (setting "Intro-Animation"). */
    private var showIntro by androidx.compose.runtime.mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        applyHighRefreshRate()
        askForNotifications()
        openFromIntent(intent)
        showIntro = savedInstanceState == null && Yomu.prefs.introAnimation.get()
        // Look for a new Yomu version at most twice a day.
        if (savedInstanceState == null && Yomu.prefs.autoUpdateCheck.get() &&
            System.currentTimeMillis() - Yomu.prefs.lastUpdateCheck.get() > 12 * 60 * 60 * 1000L
        ) {
            lifecycleScope.launch { app.yomu.core.AppUpdate.check(quiet = true) }
        }

        setContent {
            YomuTheme {
                CompositionLocalProvider(LocalNavigator provides navigator) {
                    val current = navigator.current
                    BackHandler(enabled = navigator.stack.size > 1) { navigator.pop() }

                    LaunchedEffect(current) { applyImmersive(current.immersive) }

                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                        val depth = remember { IntArray(1) }
                        SharedTransitionLayout {
                        CompositionLocalProvider(LocalSharedScope provides this) {
                        AnimatedContent(
                            targetState = current,
                            transitionSpec = {
                                val forward = navigator.stack.size >= depth[0]
                                depth[0] = navigator.stack.size
                                if (forward) {
                                    (slideInHorizontally { it / 4 } + fadeIn()) togetherWith fadeOut()
                                } else {
                                    fadeIn() togetherWith (slideOutHorizontally { it / 4 } + fadeOut())
                                }
                            },
                            label = "nav",
                        ) { screen ->
                            CompositionLocalProvider(LocalNavAnimScope provides this) { screen.Content() }
                        }
                        }
                        }
                        if (showIntro) Intro { showIntro = false }
                        UpdateDialog()
                        CrashReport()
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        openFromIntent(intent)
    }

    override fun onStop() {
        super.onStop()
        // Progress is written in batches; make sure nothing is lost when the app goes away.
        Yomu.library.flush()
        ContinueWidget.update(this)
    }

    /** A "new chapters" notification was tapped: open that comic. */
    private fun openFromIntent(intent: android.content.Intent?) {
        intent?.data?.let { uri ->
            if (app.yomu.core.AniList.handleRedirect(uri)) {
                intent.data = null
                return
            }
        }
        val sourceId = intent?.getLongExtra(EXTRA_SOURCE, 0L) ?: return
        val url = intent.getStringExtra(EXTRA_URL) ?: return
        if (sourceId == 0L) return
        val manga = eu.kanade.tachiyomi.source.model.SManga.create().apply {
            this.url = url
            title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
            thumbnail_url = Yomu.library.favorite(sourceId, url)?.thumbnail
        }
        val resume = intent.getBooleanExtra(EXTRA_RESUME, false)
        intent.removeExtra(EXTRA_SOURCE)
        // On a cold start the extensions may not be loaded yet.
        lifecycleScope.launch {
            if (Yomu.extensions.installed.value.isEmpty()) Yomu.extensions.loadInstalled()
            navigator.push(app.yomu.ui.screens.MangaScreen(sourceId, manga, resume = resume))
        }
    }

    private val notificationPermission =
        registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }

    /** Asked once, so new-chapter and download notifications can be shown. */
    private fun askForNotifications() {
        if (Yomu.prefs.askedNotifications.get()) return
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED) return
        Yomu.prefs.askedNotifications.set(true)
        notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    /** After a crash, shows what went wrong once, with a button to copy it. */
    @androidx.compose.runtime.Composable
    private fun CrashReport() {
        var report by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(CrashLog.read()) }
        val text = report ?: return
        androidx.compose.material3.AlertDialog(
            onDismissRequest = {
                CrashLog.clear()
                report = null
            },
            title = { androidx.compose.material3.Text("Yomu ist abgestürzt") },
            text = {
                androidx.compose.foundation.layout.Column(
                    Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()),
                ) {
                    androidx.compose.material3.Text(
                        "Mach einen Screenshot oder kopiere den Text und schick ihn an Claude, dann kann der Fehler behoben werden.\n",
                    )
                    androidx.compose.foundation.text.selection.SelectionContainer {
                        androidx.compose.material3.Text(
                            text,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        )
                    }
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    val clipboard = getSystemService(android.content.ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Yomu Absturz", text))
                    android.widget.Toast.makeText(this, "Kopiert", android.widget.Toast.LENGTH_SHORT).show()
                }) { androidx.compose.material3.Text("Kopieren") }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = {
                    CrashLog.clear()
                    report = null
                }) { androidx.compose.material3.Text("Schließen") }
            },
        )
    }

    /** The Pixel 8a panel goes up to 120 Hz; ask for it so scrolling stays buttery. */
    private fun applyHighRefreshRate() {
        if (!Yomu.prefs.force120Hz.get()) return
        val display = display ?: return
        val current = display.mode
        val best = display.supportedModes
            .filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
            .maxByOrNull { it.refreshRate } ?: return
        window.attributes = window.attributes.also { it.preferredDisplayModeId = best.modeId }
    }

    private fun applyImmersive(on: Boolean) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (on) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
            if (Yomu.prefs.keepScreenOn.get()) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (navigator.current.immersive && Yomu.prefs.volumeKeys.get()) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    volumeEvents.tryEmit(1)
                    return true
                }
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    volumeEvents.tryEmit(-1)
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    companion object {
        const val EXTRA_SOURCE = "yomu.source"
        const val EXTRA_URL = "yomu.url"
        const val EXTRA_TITLE = "yomu.title"
        const val EXTRA_RESUME = "yomu.resume"

        private val volumeEvents = MutableSharedFlow<Int>(extraBufferCapacity = 4)

        /** +1 = next page, -1 = previous page. */
        val volumeKeys: SharedFlow<Int> = volumeEvents
    }
}
