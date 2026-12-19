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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Divider
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.translatescreen.capture.ScreenTranslationService
import com.translatescreen.packs.DownloadProgress
import com.translatescreen.packs.PackEntry
import com.translatescreen.packs.PackStatus
import com.translatescreen.pipeline.DiagnosticsSnapshot
import com.translatescreen.pipeline.NativeImageOps
import com.translatescreen.ui.ThemeMode
import com.translatescreen.ui.TysSpacing
import com.translatescreen.ui.TysTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Locale

private enum class AppScreen(val title: String) { HOME("Translate"), PACKS("Language packs"), SETTINGS("Settings"), DEVELOPER("Developer mode") }

@OptIn(ExperimentalMaterial3Api::class)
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
            (application as TysApplication).telemetry.update { copy(lastError = "Screen-capture consent was declined; translation did not start") }
        }
    }

    override fun onResume() {
        super.onResume()
        if (waitingForOverlay) {
            waitingForOverlay = false
            if (Settings.canDrawOverlays(this)) requestCaptureConsent()
        }
    }

    private fun requestCaptureConsent() {
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projectionLauncher.launch(manager.createScreenCaptureIntent())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as TysApplication
        val preferences = getSharedPreferences("translation", MODE_PRIVATE)
        setContent {
            var mode by remember { mutableStateOf(runCatching { ThemeMode.valueOf(preferences.getString("theme", "SYSTEM")!!) }.getOrDefault(ThemeMode.SYSTEM)) }
            var selected by remember { mutableStateOf(AppScreen.HOME) }
            var source by remember { mutableStateOf(preferences.getString("source", "zh") ?: "zh") }
            var target by remember { mutableStateOf(preferences.getString("target", "en") ?: "en") }
            var developerEnabled by remember { mutableStateOf(preferences.getBoolean("developerMode", false)) }
            var explainOverlay by remember { mutableStateOf(false) }
            var explainNotifications by remember { mutableStateOf(false) }
            val continueActivation = {
                if (Settings.canDrawOverlays(this@MainActivity)) requestCaptureConsent() else explainOverlay = true
            }
            val notificationPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                if (!granted) Toast.makeText(this@MainActivity, "Notifications were declined. Android may hide the ongoing notice; stop capture from this app or Android's active-apps panel.", Toast.LENGTH_LONG).show()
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
                                    icon = { Icon(when (destination) { AppScreen.HOME -> Icons.Default.Translate; AppScreen.PACKS -> Icons.Default.Language; else -> Icons.Default.Settings }, contentDescription = destination.title) },
                                    label = { Text(destination.title) }
                                )
                            }
                            if (developerEnabled) NavigationBarItem(
                                selected = selected == AppScreen.DEVELOPER, onClick = { selected = AppScreen.DEVELOPER },
                                icon = { Icon(Icons.Default.BugReport, contentDescription = "Developer mode") }, label = { Text("Developer") }
                            )
                        }
                    }
                ) { padding ->
                    when (selected) {
                        AppScreen.HOME -> HomeScreen(
                            diagnostics, source, target,
                            active = diagnostics.capture.startsWith("Active"),
                            onPair = { selectedSource, selectedTarget ->
                                source = selectedSource; target = selectedTarget
                                preferences.edit().putString("source", selectedSource).putString("target", selectedTarget).apply()
                            },
                            onStart = {
                                if (android.os.Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                                    explainNotifications = true
                                } else continueActivation()
                            },
                            onStop = { stopService(Intent(this, ScreenTranslationService::class.java)) },
                            modifier = Modifier.padding(padding)
                        )
                        AppScreen.PACKS -> PackScreen(app, modifier = Modifier.padding(padding))
                        AppScreen.SETTINGS -> SettingsScreen(
                            mode = mode, developerEnabled = developerEnabled,
                            onMode = { mode = it; preferences.edit().putString("theme", it.name).apply() },
                            onDeveloper = { enabled -> developerEnabled = enabled; preferences.edit().putBoolean("developerMode", enabled).apply(); if (!enabled) selected = AppScreen.SETTINGS },
                            modifier = Modifier.padding(padding)
                        )
                        AppScreen.DEVELOPER -> if (developerEnabled) DeveloperScreen(diagnostics, app, Modifier.padding(padding)) else SettingsScreen(mode, false, { mode = it }, {}, Modifier.padding(padding))
                    }
                }
                if (explainNotifications) AlertDialog(
                    onDismissRequest = { explainNotifications = false },
                    title = { Text("Show the screen-translation status?") },
                    text = { Text("Android's ongoing notification shows when screen capture is active and provides a Stop action. Allow notifications for the clearest status. If you continue without it, Android may hide the notice from the notification drawer; you can still stop capture in this app or from Android's active-apps panel.") },
                    confirmButton = { Button(onClick = {
                        explainNotifications = false
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }) { Text("Allow notifications") } },
                    dismissButton = { androidx.compose.material3.TextButton(onClick = {
                        explainNotifications = false
                        continueActivation()
                    }) { Text("Continue without") } }
                )
                if (explainOverlay) AlertDialog(
                    onDismissRequest = { explainOverlay = false },
                    title = { Text("Allow translated overlay") },
                    text = { Text("Android requires special display-over-other-apps access so translated text can be composed above another app. The overlay is configured not to receive touch input; Android may restrict pass-through under some conditions. It is only used during screen translation and cannot change the other app's pixels. Android will ask separately before screen capture begins.") },
                    confirmButton = { Button(onClick = {
                        explainOverlay = false
                        waitingForOverlay = true
                        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                    }) { Text("Continue to permission") } },
                    dismissButton = { androidx.compose.material3.TextButton(onClick = { explainOverlay = false }) { Text("Not now") } }
                )
            }
        }
    }
}

@Composable
private fun HomeScreen(
    diagnostics: DiagnosticsSnapshot, source: String, target: String, active: Boolean,
    onPair: (String, String) -> Unit, onStart: () -> Unit, onStop: () -> Unit, modifier: Modifier = Modifier
) {
    val pairs = listOf("zh" to "en", "en" to "zh", "es" to "zh")
    val labels = mapOf("zh" to "Chinese", "en" to "English", "es" to "Spanish")
    val context = LocalContext.current
    val app = context.applicationContext as TysApplication
    var installed by remember { mutableStateOf(emptyList<PackStatus>()) }
    LaunchedEffect(Unit) { installed = withContext(Dispatchers.IO) { app.packManager.installed() } }
    val pairReady = installed.any { it.source == source && it.target == target }
    val activePairName = "${labels[source]} → ${labels[target]}"
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = TysSpacing.screen, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(TysSpacing.section)) {
        Card(colors = CardDefaults.cardColors(containerColor = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)) {
            Column(Modifier.fillMaxWidth().padding(TysSpacing.screen), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (active) "Translation is running" else "Translation is off", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text(if (active) "Screen capture and local processing are active. Stop from this app or the ongoing notification." else "Choose a language pair, install its pack, then grant capture and overlay access.", style = MaterialTheme.typography.bodyMedium)
            }
        }
        Text("Language pair", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            pairs.forEach { pair ->
                FilterChip(
                    selected = source == pair.first && target == pair.second,
                    onClick = { if (!active) onPair(pair.first, pair.second) },
                    label = { Text("${labels[pair.first]}  →  ${labels[pair.second]}") },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null) }
                )
            }
        }
        Button(
            onClick = if (active) onStop else onStart,
            enabled = active || pairReady,
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) {
            Icon(if (active) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = null)
            Spacer(Modifier.size(8.dp)); Text(if (active) "Stop translation" else "Start translation")
        }
        if (!active && !pairReady) Text("The $activePairName pack is not installed. Packs are never downloaded automatically.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Private by design", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text("Screen frames and recognized text stay on this device. Network access is used only when you explicitly discover or download a language pack.", style = MaterialTheme.typography.bodySmall)
            }
        }
        Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("How overlays work", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text("Android does not let apps rewrite another app's framebuffer. This app composes a touch-through overlay above it; protected content may be unavailable, and textured backgrounds can be imperfectly reconstructed.", style = MaterialTheme.typography.bodySmall)
            }
        }
        if (diagnostics.lastError != null) Text("Last issue: ${diagnostics.lastError}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun PackScreen(app: TysApplication, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    val progress by app.packManager.progress.collectAsState()
    var catalog by remember { mutableStateOf<List<PackEntry>>(emptyList()) }
    var installed by remember { mutableStateOf(emptyList<PackStatus>()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var downloadJob by remember { mutableStateOf<Job?>(null) }
    var pendingRemoval by remember { mutableStateOf<PackStatus?>(null) }
    val diagnostics by app.telemetry.snapshots.collectAsState()
    val active = diagnostics.capture.startsWith("Active")
    suspend fun refresh() { installed = withContext(Dispatchers.IO) { app.packManager.installed() } }
    LaunchedEffect(Unit) { refresh() }
    Column(modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 12.dp)) {
        Text("Packs are separate model downloads. Discovery contacts GitHub Releases only after you tap below.", style = MaterialTheme.typography.bodyMedium)
        if (active) Text("Stop screen translation before installing or removing a pack.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(12.dp))
        Button(onClick = {
            scope.launch {
                loading = true; error = null
                try { catalog = app.packManager.discover(); refresh() }
                catch (failure: kotlinx.coroutines.CancellationException) { throw failure }
                catch (failure: Exception) { error = failure.message ?: "Could not load pack catalog" }
                finally { loading = false }
            }
        }, enabled = !loading && progress == null) {
            if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Icon(Icons.Default.Refresh, null)
            Spacer(Modifier.size(8.dp)); Text("Check available packs")
        }
        if (error != null) Text(error!!, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
        if (progress != null) DownloadProgressCard(progress!!, onCancel = { downloadJob?.cancel() })
        if (installed.isNotEmpty()) {
            Text("Installed", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp, bottom = 8.dp))
            LazyColumn(modifier = Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(installed, key = { it.id }) { pack ->
                    Card { Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${languageName(pack.source)} → ${languageName(pack.target)}", fontWeight = FontWeight.SemiBold)
                            Text("${pack.version} · ${formatBytes(pack.storageBytes)}", style = MaterialTheme.typography.bodySmall)
                        }
                        OutlinedButton(enabled = !active && progress == null, onClick = { pendingRemoval = pack }) { Icon(Icons.Default.DeleteOutline, "Remove ${pack.id}") }
                    } }
                }
            }
        }
        Text("Available", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp, bottom = 8.dp))
        if (catalog.isEmpty() && !loading) Text("No packs loaded. The project has no release catalog unless a packs-index.json and pack archives are published in GitHub Releases.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(catalog, key = { it.id }) { entry ->
                Card { Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${languageName(entry.source)} → ${languageName(entry.target)}", fontWeight = FontWeight.SemiBold)
                        Text("${entry.version} · ${formatBytes(entry.bytes)}", style = MaterialTheme.typography.bodySmall)
                    }
                    Button(enabled = progress == null && !loading && !active, onClick = {
                        downloadJob = scope.launch {
                            error = null
                            try { app.packManager.install(entry); refresh() }
                            catch (failure: kotlinx.coroutines.CancellationException) { throw failure }
                            catch (failure: Exception) { error = failure.message ?: "Pack installation failed" }
                        }
                    }) { Icon(Icons.Default.Download, "Download ${entry.id}") }
                } }
            }
        }
    }
    if (pendingRemoval != null) AlertDialog(
        onDismissRequest = { pendingRemoval = null },
        title = { Text("Remove language pack?") },
        text = { Text("${languageName(pendingRemoval!!.source)} → ${languageName(pendingRemoval!!.target)} will be removed from this device.") },
        confirmButton = { Button(enabled = !active && progress == null, onClick = {
            val id = pendingRemoval!!.id
            pendingRemoval = null
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { app.closeTranslatorIfInitialized(); app.packManager.remove(id) }
                    refresh()
                } catch (failure: kotlinx.coroutines.CancellationException) { throw failure }
                catch (failure: Exception) { error = failure.message ?: "Could not remove pack" }
            }
        }) { Text("Remove") } },
        dismissButton = { OutlinedButton(onClick = { pendingRemoval = null }) { Text("Cancel") } }
    )
}

@Composable
private fun DownloadProgressCard(progress: DownloadProgress, onCancel: () -> Unit) {
    val fraction = if (progress.total > 0) (progress.received.toFloat() / progress.total).coerceIn(0f, 1f) else 0f
    Card(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Downloading ${progress.id} · ${formatBytes(progress.received)} / ${formatBytes(progress.total)}")
            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = onCancel) { Text("Cancel download") }
        }
    }
}

@Composable
private fun SettingsScreen(mode: ThemeMode, developerEnabled: Boolean, onMode: (ThemeMode) -> Unit, onDeveloper: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(TysSpacing.screen), verticalArrangement = Arrangement.spacedBy(TysSpacing.section)) {
        Text("Appearance", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ThemeMode.entries.forEach { option -> FilterChip(selected = mode == option, onClick = { onMode(option) }, label = { Text(option.name.lowercase().replaceFirstChar { it.titlecase() }) }) }
        }
        Divider()
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Developer mode", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text("Show live pipeline, memory, stage timing and backend diagnostics. Disabled by default.", style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = developerEnabled, onCheckedChange = onDeveloper)
        }
        Divider()
        Text("Translation preferences", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text("Frame sampling and tile sensitivity use conservative built-in defaults. Automatic pack downloads are disabled.", style = MaterialTheme.typography.bodyMedium)
        Text("Privacy", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text("No telemetry, analytics, accounts, ads, cloud OCR or cloud translation are included. The only app network requests are explicit GitHub Releases catalog and pack requests.", style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun DeveloperScreen(snapshot: DiagnosticsSnapshot, app: TysApplication, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var installedPacks by remember { mutableStateOf(emptyList<PackStatus>()) }
    LaunchedEffect(app) {
        installedPacks = withContext(Dispatchers.IO) { app.packManager.installed() }
        while (true) { app.telemetry.sampleMemory(); delay(1_000) }
    }
    var benchmark by remember { mutableStateOf<String?>(null) }
    val payload = remember { mutableStateOf("") }
    var exportResult by remember { mutableStateOf<String?>(null) }
    val documentLauncher = androidx.activity.compose.rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) runCatching {
            context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(payload.value) } ?: error("Could not open export destination")
            exportResult = "Diagnostics saved. Screenshots and recognized text are not included."
        }.onFailure { exportResult = "Export failed: ${it.message ?: "storage error"}" }
    }
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Live runtime diagnostics", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text("Installed language models", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        if (installedPacks.isEmpty()) Text("No compatible packs are installed.", style = MaterialTheme.typography.bodySmall)
        installedPacks.forEach { pack -> DiagnosticRow("${languageName(pack.source)} → ${languageName(pack.target)}", "${pack.version} · ${formatBytes(pack.storageBytes)}") }
        DiagnosticRow("Screen capture", snapshot.capture)
        DiagnosticRow("Change detection", snapshot.changeDetection)
        DiagnosticRow("Text detection", snapshot.textDetection)
        DiagnosticRow("Recognition", snapshot.recognition)
        DiagnosticRow("Layout", snapshot.layout)
        DiagnosticRow("Translation", snapshot.translation)
        DiagnosticRow("Mask reconstruction", snapshot.reconstruction)
        DiagnosticRow("Rendering", snapshot.rendering)
        DiagnosticRow("Inference backend", snapshot.activeBackend)
        DiagnosticRow("Device / accelerators", "${snapshot.acceleratorAvailability}; see model backend above; per-operator placement is not exposed")
        DiagnosticRow("Frames captured / processed / dropped", "${snapshot.framesCaptured} / ${snapshot.framesProcessed} / ${snapshot.framesDropped}")
        DiagnosticRow("Detected translated blocks", snapshot.regionsDetected.toString())
        DiagnosticRow("Frame pipeline time (excludes capture/draw)", "${snapshot.endToEndMs} ms")
        DiagnosticRow("Current / peak process PSS", "${formatBytes(snapshot.currentRamBytes)} / ${formatBytes(snapshot.peakRamBytes)}")
        snapshot.stageMs.toSortedMap().forEach { (name, ms) -> DiagnosticRow("$name latency", "$ms ms") }
        DiagnosticRow("CPU utilization", "Not sampled")
        DiagnosticRow("GPU/NPU utilization", "Not exposed by this implementation")
        if (snapshot.lastError != null) Text("Runtime issue: ${snapshot.lastError}", color = MaterialTheme.colorScheme.error)
        Button(onClick = {
            scope.launch(Dispatchers.Default) {
                try {
                    val width = 256; val height = 256
                    val old = ByteArray(width * height * 4)
                    val changed = old.clone()
                    for (y in 120..135) for (x in 120..135) changed[(y * width + x) * 4] = 255.toByte()
                    repeat(3) { NativeImageOps.changedRegions(changed, old, width, height, 32, 18) }
                    val samples = (0 until 12).map {
                        val start = System.nanoTime(); val result = NativeImageOps.changedRegions(changed, old, width, height, 32, 18)
                        check(result.isNotEmpty()); (System.nanoTime() - start) / 1_000_000.0
                    }.sorted()
                    val median = samples[samples.size / 2]
                    withContext(Dispatchers.Main) { benchmark = "${"%.3f".format(Locale.ROOT, median)} ms median · Rust change detector · synthetic 256×256 RGBA frame, 12 measured runs" }
                } catch (error: Exception) {
                    withContext(Dispatchers.Main) { benchmark = "Benchmark failed: ${(error.message ?: error.javaClass.simpleName).take(140)}" }
                } catch (error: LinkageError) {
                    withContext(Dispatchers.Main) { benchmark = "Benchmark unavailable: native Rust library was not loaded" }
                }
            }
        }) { Text("Run change-detection benchmark") }
        if (benchmark != null) Text(benchmark!!, style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = {
            payload.value = JSONObject().apply {
                put("format", "tys-diagnostics-v1")
                put("capturedAt", System.currentTimeMillis())
                put("capture", snapshot.capture); put("changeDetection", snapshot.changeDetection)
                put("textDetection", snapshot.textDetection); put("recognition", snapshot.recognition)
                put("translation", snapshot.translation); put("reconstruction", snapshot.reconstruction); put("rendering", snapshot.rendering)
                put("activeBackend", snapshot.activeBackend); put("framesCaptured", snapshot.framesCaptured)
                put("framesProcessed", snapshot.framesProcessed); put("framesDropped", snapshot.framesDropped); put("regionsDetected", snapshot.regionsDetected)
                put("currentPssBytes", snapshot.currentRamBytes); put("peakPssBytes", snapshot.peakRamBytes); put("endToEndMs", snapshot.endToEndMs)
                put("stageLatencyMs", JSONObject(snapshot.stageMs))
                put("containsScreenshots", false); put("containsRecognizedText", false)
            }.toString(2)
            exportResult = null
            documentLauncher.launch("translate-your-screen-diagnostics.json")
        }) { Text("Export privacy-safe diagnostics") }
        if (exportResult != null) Text(exportResult!!, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun DiagnosticRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(value, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

private fun languageName(code: String) = when (code) { "zh" -> "Chinese"; "en" -> "English"; "es" -> "Spanish"; else -> code }
private fun formatBytes(value: Long): String = when {
    value >= 1024L * 1024 * 1024 -> "%.1f GB".format(Locale.ROOT, value / (1024.0 * 1024 * 1024))
    value >= 1024L * 1024 -> "%.1f MB".format(Locale.ROOT, value / (1024.0 * 1024))
    value >= 1024 -> "%.0f KB".format(Locale.ROOT, value / 1024.0)
    else -> "$value B"
}
