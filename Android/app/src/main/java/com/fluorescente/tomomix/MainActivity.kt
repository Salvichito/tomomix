package com.fluorescente.tomomix

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.fluorescente.tomomix.core.Gallery
import com.fluorescente.tomomix.core.GamepadInput
import com.fluorescente.tomomix.core.PageController
import com.fluorescente.tomomix.ui.ImportDialogs
import com.fluorescente.tomomix.ui.ImportStep
import com.fluorescente.tomomix.ui.Importer
import com.fluorescente.tomomix.ui.GalleryScreen
import com.fluorescente.tomomix.ui.LinkSheet
import com.fluorescente.tomomix.ui.RecordSheet
import com.fluorescente.tomomix.ui.SettingsScreen
import com.fluorescente.tomomix.ui.TomomixTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    companion object { const val EXTRA_DEVICE = "device" }

    // Game controllers play the Tama on screen (see GamepadInput). Taken
    // here, before Compose, so the D-pad doesn't move focus around instead.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        GamepadInput.onKey(event) || super.dispatchKeyEvent(event)

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
        GamepadInput.onMotion(event) || super.dispatchGenericMotionEvent(event)

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        Gallery.load()
        intent?.getStringExtra(EXTRA_DEVICE)?.let { Gallery.select(it) }
        // Only the page on screen runs, and only while the app is in front.
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                Gallery.setForeground(true)
                com.fluorescente.tomomix.core.ReminderWorker.cancel(this@MainActivity)
            }
            override fun onStop(owner: LifecycleOwner) {
                GamepadInput.releaseAll()
                Gallery.setForeground(false)
                com.fluorescente.tomomix.core.ReminderWorker.scheduleIfEnabled(this@MainActivity)
            }
        })

        setContent {
            TomomixTheme {
                var screen by remember { mutableStateOf("gallery") }
                var importStep by remember { mutableStateOf<ImportStep?>(null) }
                var linkFor by remember { mutableStateOf<PageController?>(null) }
                var recordFor by remember { mutableStateOf<PageController?>(null) }
                val scope = rememberCoroutineScope()
                val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
                val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    if (uri != null) scope.launch { importStep = Importer.read(this@MainActivity, uri) }
                }
                fun askNotifications() {
                    if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this@MainActivity,
                            Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                        notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
                val openPicker = { picker.launch(arrayOf("*/*")) }

                BackHandler(screen != "gallery") { screen = "gallery" }
                AnimatedContent(
                    screen,
                    transitionSpec = {
                        if (targetState == "settings") (slideInHorizontally(tween(320)) { it } + fadeIn()) togetherWith fadeOut(tween(200))
                        else fadeIn(tween(200)) togetherWith (slideOutHorizontally(tween(320)) { it } + fadeOut())
                    },
                    label = "nav",
                ) { s ->
                    when (s) {
                        "settings" -> SettingsScreen(onBack = { screen = "gallery" }, onImport = openPicker)
                        else -> GalleryScreen(
                            onSettings = { screen = "settings" },
                            onImport = openPicker,
                            onAddTomomix = { Gallery.addTomomix(); askNotifications() },
                            onLink = { linkFor = Gallery.current() },
                            onRecord = { recordFor = it },
                        )
                    }
                }
                ImportDialogs(
                    importStep,
                    onPick = { d, rom -> importStep = Importer.confirmOrBlock(rom, d) },
                    onInstall = { d, rom ->
                        importStep = null
                        scope.launch { Importer.install(rom, d); Gallery.deviceImported(d); askNotifications() }
                    },
                    onDismiss = { importStep = null },
                )
                linkFor?.let { LinkSheet(it) { linkFor = null } }
                recordFor?.let { RecordSheet(it) { recordFor = null } }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_DEVICE)?.let { Gallery.select(it) }
    }
}
