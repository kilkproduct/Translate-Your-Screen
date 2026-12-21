package com.translatescreen

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.core.content.ContextCompat
import com.translatescreen.capture.ScreenTranslationService
import com.translatescreen.packs.PackStatus
import com.translatescreen.pipeline.DiagnosticsSnapshot
import com.translatescreen.pipeline.SessionState
import com.translatescreen.ui.DeveloperScreen
import com.translatescreen.ui.HomeScreen
import com.translatescreen.ui.PackScreen
import com.translatescreen.ui.SettingsScreen
import com.translatescreen.ui.ThemeMode
import com.translatescreen.ui.TysTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class AppScreen(val title: String) {
    HOME("Translate"),
    PACKS("Language packs"),
    SETTINGS("Settings"),
    DEVELOPER("Developer mode"),
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
class MainActivity : ComponentActivity() {
    private var waitingForOverlay = false

    private val projectionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val service = Intent(this, ScreenTranslationService::class.java).apply {
                action = ScreenTranslationService.ACTION_START
                putExtra(ScreenTranslationService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenTranslationService.EXTRA_PROJECTION_DATA, result.data)
            }
            ContextCompat.startForegroundService(this, service)
        } else {
            (application as TysApplication).telemetry.transitionSession(SessionState.STOPPED)
            (application as TysApplication).telemetry.update {
                copy(lastError = "Screen-capture consent was declined; translation did not start")
            }
        }
    }

    override fun onStart() {
        super.onStart()
        (application as TysApplication).activityVisible = true
    }

    override fun onStop() {
        (application as TysApplication).activityVisible = false
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (waitingForOverlay) {
            waitingForOverlay = false
            if (Settings.canDrawOverlays(this)) requestCaptureConsent()
        }
    }

    private fun requestCaptureConsent() {
        (application as TysApplication).telemetry.transitionSession(SessionState.REQUESTING_PERMISSION)
        (application as TysApplication).telemetry.update { copy(lastError = null) }
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projectionLauncher.launch(manager.createScreenCaptureIntent())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as TysApplication
        val preferences = getSharedPreferences("translation", MODE_PRIVATE)

        setContent {
            var mode by remember {
                mutableStateOf(runCatching { ThemeMode.valueOf(preferences.getString("theme", "SYSTEM")!!) }.getOrDefault(ThemeMode.SYSTEM))
            }
            var selected by remember { mutableStateOf(AppScreen.HOME) }
            var source by remember { mutableStateOf(preferences.getString("source", "zh") ?: "zh") }
            var target by remember { mutableStateOf(preferences.getString("target", "en") ?: "en") }
            var developerEnabled by remember { mutableStateOf(preferences.getBoolean("developerMode", false)) }
            var explainOverlay by remember { mutableStateOf(false) }
            var explainNotifications by remember { mutableStateOf(false) }
            // First inventory read runs during composition so the home screen
            // never shows a transient "unknown" state to UI tests or the user;
            // the coroutine below re-reads it off the main thread.
            val initialPacks = remember { runCatching { app.packManager.installed() }.getOrNull() }
            var installedPacks by remember { mutableStateOf<List<PackStatus>?>(initialPacks) }
            var packError by remember { mutableStateOf<String?>(if (initialPacks == null) "Installed packs could not be read" else null) }

            LaunchedEffect(Unit) {
                installedPacks = try {
                    withContext(Dispatchers.IO) { app.packManager.installed() }
                } catch (failure: Exception) {
                    packError = failure.message ?: "Installed packs could not be read"
                    emptyList()
                }
            }

            val continueActivation = {
                if (Settings.canDrawOverlays(this@MainActivity)) requestCaptureConsent() else explainOverlay = true
            }
            val notificationPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                if (!granted) {
                    Toast.makeText(
                        this@MainActivity,
                        "Notifications were declined. Android may hide the ongoing notice; stop capture from this app or Android's active-apps panel.",
                        Toast.LENGTH_LONG,
                    ).show()
                }
                continueActivation()
            }
            val diagnostics by app.telemetry.snapshots.collectAsState()

            TysTheme(mode) {
                Scaffold(
                    topBar = { TopAppBar(title = { Text(selected.title, fontWeight = FontWeight.SemiBold) }) },
                    bottomBar = {
                        NavigationBar {
                            listOf(AppScreen.HOME, AppScreen.PACKS, AppScreen.SETTINGS).forEach { destination ->
                                NavigationBarItem(
                                    selected = selected == destination,
                                    onClick = { selected = destination },
                                    icon = {
                                        Icon(
                                            when (destination) {
                                                AppScreen.HOME -> Icons.Default.Translate
                                                AppScreen.PACKS -> Icons.Default.Language
                                                else -> Icons.Default.Settings
                                            },
                                            contentDescription = destination.title,
                                        )
                                    },
                                    label = { Text(destination.title) },
                                )
                            }
                            if (developerEnabled) {
                                NavigationBarItem(
                                    selected = selected == AppScreen.DEVELOPER,
                                    onClick = { selected = AppScreen.DEVELOPER },
                                    icon = { Icon(Icons.Default.BugReport, contentDescription = "Developer mode") },
                                    label = { Text("Developer") },
                                )
                            }
                        }
                    },
                ) { padding ->
                    when (selected) {
                        AppScreen.HOME -> HomeScreen(
                            diagnostics = diagnostics,
                            source = source,
                            target = target,
                            active = diagnostics.sessionActive,
                            packInstalled = installedPacks?.any { it.source == source && it.target == target },
                            packsError = packError,
                            onPair = { selectedSource, selectedTarget ->
                                source = selectedSource
                                target = selectedTarget
                                preferences.edit().putString("source", selectedSource).putString("target", selectedTarget).apply()
                            },
                            onStart = {
                                if (android.os.Build.VERSION.SDK_INT >= 33 &&
                                    ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) !=
                                    android.content.pm.PackageManager.PERMISSION_GRANTED
                                ) {
                                    explainNotifications = true
                                } else {
                                    continueActivation()
                                }
                            },
                            onStop = { stopService(Intent(this, ScreenTranslationService::class.java)) },
                            onOpenPacks = { selected = AppScreen.PACKS },
                            modifier = Modifier.padding(padding),
                        )
                        AppScreen.PACKS -> PackScreen(
                            app = app,
                            diagnostics = diagnostics,
                            onOpenSettings = { selected = AppScreen.SETTINGS },
                            onInventoryChanged = { packs -> installedPacks = packs },
                            modifier = Modifier.padding(padding),
                        )
                        AppScreen.SETTINGS -> SettingsScreen(
                            mode = mode,
                            developerEnabled = developerEnabled,
                            onMode = {
                                mode = it
                                preferences.edit().putString("theme", it.name).apply()
                            },
                            onDeveloper = { enabled ->
                                developerEnabled = enabled
                                preferences.edit().putBoolean("developerMode", enabled).apply()
                                if (!enabled) selected = AppScreen.SETTINGS
                            },
                            modifier = Modifier.padding(padding),
                        )
                        AppScreen.DEVELOPER -> if (developerEnabled) {
                            DeveloperScreen(diagnostics, app, Modifier.padding(padding))
                        } else {
                            SettingsScreen(
                                mode = mode,
                                developerEnabled = false,
                                onMode = { mode = it },
                                onDeveloper = {},
                                modifier = Modifier.padding(padding),
                            )
                        }
                    }
                }

                if (explainNotifications) {
                    AlertDialog(
                        onDismissRequest = { explainNotifications = false },
                        title = { Text("Show the screen-translation status?") },
                        text = {
                            Text(
                                "The ongoing notification shows while capture is active and gives you a Stop action. " +
                                    "Without notifications, Android may hide it; you can still stop capture from this app " +
                                    "or the active-apps panel.",
                            )
                        },
                        confirmButton = {
                            Button(onClick = {
                                explainNotifications = false
                                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }) { Text("Allow notifications") }
                        },
                        dismissButton = {
                            TextButton(onClick = {
                                explainNotifications = false
                                continueActivation()
                            }) { Text("Continue without notifications") }
                        },
                    )
                }
                if (explainOverlay) {
                    AlertDialog(
                        onDismissRequest = { explainOverlay = false },
                        title = { Text("Allow translated overlay") },
                        text = {
                            Text(
                                "Android needs display-over-other-apps access to draw translations above another app. " +
                                    "The overlay ignores touch input, though Android can restrict pass-through. It only " +
                                    "appears during translation and cannot change the other app's pixels. Screen capture " +
                                    "is requested separately.",
                            )
                        },
                        confirmButton = {
                            Button(onClick = {
                                explainOverlay = false
                                waitingForOverlay = true
                                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                            }) { Text("Continue to permission") }
                        },
                        dismissButton = {
                            TextButton(onClick = { explainOverlay = false }) { Text("Not now") }
                        },
                    )
                }
            }
        }
    }
}
