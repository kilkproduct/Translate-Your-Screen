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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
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
                    dismissButton = { TextButton(onClick = {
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
                    dismissButton = { TextButton(onClick = { explainOverlay = false }) { Text("Not now") } }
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
    var installed by remember { mutableStateOf<List<PackStatus>?>(null) }
    var packLoadError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        installed = try {
            withContext(Dispatchers.IO) { app.packManager.installed() }
        } catch (failure: Exception) {
            packLoadError = failure.message ?: "Installed packs could not be read"
            emptyList()
        }
    }
    val loaded = installed
    val pairReady = loaded?.any { it.source == source && it.target == target } == true
    val activePairName = "${labels[source]} to ${labels[target]}"
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = TysSpacing.screen, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(TysSpacing.section)) {
        Card(colors = CardDefaults.cardColors(containerColor = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer)) {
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
                    label = { Text("${labels[pair.first]} to ${labels[pair.second]}") },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null) }
                )
            }
        }
        if (loaded == null) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        Button(
            onClick = if (active) onStop else onStart,
            enabled = active || pairReady,
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) {
            Icon(if (active) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = null)
            Spacer(Modifier.size(8.dp)); Text(if (active) "Stop translation" else "Start translation")
        }
        if (!active && loaded != null && !pairReady) Text("The $activePairName pack is not installed. Packs are never downloaded automatically.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (packLoadError != null) Text("Installed packs could not be read: $packLoadError", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        Text("Private by design", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text("Screen frames and recognized text stay on this device. Network access is used only when you explicitly discover or download a language pack.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("How overlays work", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text("Android does not let apps rewrite another app's framebuffer. This app composes a touch-through overlay above it; protected content may be unavailable, and textured backgrounds can be imperfectly reconstructed.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (diagnostics.lastError != null) Text("Last issue: ${diagnostics.lastError}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PackScreen(app: TysApplication, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    val progress by app.packManager.progress.collectAsState()
    var catalog by remember { mutableStateOf<List<PackEntry>>(emptyList()) }
    var installed by remember { mutableStateOf<List<PackStatus>?>(null) }
    var loading by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var downloadJob by remember { mutableStateOf<Job?>(null) }
    var importJob by remember { mutableStateOf<Job?>(null) }
    var pendingRemoval by remember { mutableStateOf<PackStatus?>(null) }
    var expandedPack by remember { mutableStateOf<String?>(null) }
    val diagnostics by app.telemetry.snapshots.collectAsState()
    val active = diagnostics.capture.startsWith("Active")
    val busy = loading || importing || progress != null
    suspend fun refresh() { installed = withContext(Dispatchers.IO) { app.packManager.installed() } }
    LaunchedEffect(Unit) { refresh() }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            importJob = scope.launch {
                error = null
                importing = true
                try {
                    withContext(Dispatchers.IO) {
                        app.closeTranslatorIfInitialized()
                        val pickedName = runCatching {
                            app.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                                val index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                                if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
                            }
                        }.getOrNull()
                        app.packManager.importArchive(uri, pickedName)
                    }
                    refresh()
                    Toast.makeText(app, "Model archive installed", Toast.LENGTH_SHORT).show()
                } catch (failure: kotlinx.coroutines.CancellationException) {
                    throw failure
                } catch (failure: Exception) {
                    error = failure.message ?: "Import failed"
                } finally {
                    importing = false
                }
            }
        }
    }
    Column(modifier.fillMaxSize().padding(horizontal = TysSpacing.screen, vertical = 12.dp)) {
        Text("Packs are separate model files. The catalog is fetched from GitHub Releases only when you ask, and an archive import reads only the file you pick.", style = MaterialTheme.typography.bodyMedium)
        if (active) Text("Stop screen translation before installing or removing a pack.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(12.dp))
        ButtonGroup(
            overflowIndicator = { menuState -> ButtonGroupDefaults.OverflowIndicator(menuState = menuState) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            clickableItem(
                onClick = {
                    scope.launch {
                        loading = true; error = null
                        try { catalog = app.packManager.discover(); refresh() }
                        catch (failure: kotlinx.coroutines.CancellationException) { throw failure }
                        catch (failure: Exception) { error = failure.message ?: "Could not load pack catalog" }
                        finally { loading = false }
                    }
                },
                label = "Check packs",
                icon = { if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Icon(Icons.Default.Refresh, contentDescription = null) },
                weight = 1f,
                enabled = !busy,
            )
            clickableItem(
                onClick = { importLauncher.launch(arrayOf("*/*")) },
                label = "Import archive",
                icon = { if (importing) LoadingIndicator(Modifier.size(18.dp)) else Icon(Icons.Default.Add, contentDescription = null) },
                weight = 1f,
                enabled = !busy,
            )
        }
        if (error != null) Text(error!!, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
        if (importing) Text("Reading the archive, checking every file, and starting the model...", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        if (progress != null) DownloadProgressCard(progress!!, onCancel = { downloadJob?.cancel() })
        if (installed == null) LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
        if (!installed.isNullOrEmpty()) {
            Text("Installed", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp, bottom = 8.dp))
            LazyColumn(modifier = Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(installed!!, key = { it.id }) { pack ->
                    InstalledPackRow(
                        pack = pack,
                        expanded = expandedPack == pack.id,
                        onToggle = { expandedPack = if (expandedPack == pack.id) null else pack.id },
                        onRemove = { pendingRemoval = pack },
                        removeEnabled = !active && !busy,
                    )
                }
            }
        }
        if (installed != null && installed!!.isEmpty()) {
            Text("No packs installed yet. Check the catalog above or import a model archive from storage.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        }
        Text("Available", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp, bottom = 8.dp))
        if (catalog.isEmpty() && !loading) Text("No packs loaded. The project has no release catalog unless a packs-index.json and pack archives are published in GitHub Releases.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(catalog, key = { it.id }) { entry ->
                Card {
                    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${languageName(entry.source)} to ${languageName(entry.target)}", fontWeight = FontWeight.SemiBold)
                            Text("${entry.version} · ${formatBytes(entry.bytes)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Button(enabled = !busy && !active, onClick = {
                            downloadJob = scope.launch {
                                error = null
                                try { app.packManager.install(entry); refresh() }
                                catch (failure: kotlinx.coroutines.CancellationException) { throw failure }
                                catch (failure: Exception) { error = failure.message ?: "Pack installation failed" }
                            }
                        }) { Icon(Icons.Default.Download, "Download ${entry.id}") }
                    }
                }
            }
        }
    }
    if (pendingRemoval != null) AlertDialog(
        onDismissRequest = { pendingRemoval = null },
        title = { Text("Remove language pack?") },
        text = { Text("${languageName(pendingRemoval!!.source)} to ${languageName(pendingRemoval!!.target)} will be removed from this device.") },
        confirmButton = { Button(enabled = !active && !busy, onClick = {
            val id = pendingRemoval!!.id
            pendingRemoval = null
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { app.closeTranslatorIfInitialized(); app.packManager.remove(id) }
                    expandedPack = null
                    refresh()
                } catch (failure: kotlinx.coroutines.CancellationException) { throw failure }
                catch (failure: Exception) { error = failure.message ?: "Could not remove pack" }
            }
        }) { Text("Remove") } },
        dismissButton = { OutlinedButton(onClick = { pendingRemoval = null }) { Text("Cancel") } }
    )
}

@Composable
private fun InstalledPackRow(pack: PackStatus, expanded: Boolean, onToggle: () -> Unit, onRemove: () -> Unit, removeEnabled: Boolean) {
    Card {
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(pack.displayName ?: "${languageName(pack.source)} to ${languageName(pack.target)}", fontWeight = FontWeight.SemiBold)
                    Text(pack.version, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = onToggle) {
                    Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, contentDescription = if (expanded) "Hide details" else "Show details")
                }
                if (removeEnabled) IconButton(onClick = onRemove) {
                    Icon(Icons.Default.Delete, contentDescription = "Remove ${pack.id}", tint = MaterialTheme.colorScheme.error)
                }
            }
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    DetailRow("Format", pack.format)
                    DetailRow("Storage", formatBytes(pack.storageBytes))
                    DetailRow("Engine", engineDescription(pack.format))
                    if (pack.format == "tys-marian-mt-v1") {
                        DetailRow("Decoding", "Beam search with 6 beams, length penalty 1.0 and no-repeat 3-grams")
                    } else {
                        DetailRow("Decoding", "Greedy single pass with a 256 token cap")
                    }
                    Text(pack.id, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(2f), textAlign = androidx.compose.ui.text.style.TextAlign.End, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

private fun engineDescription(format: String) = when (format) {
    "tys-marian-mt-v1" -> "MarianMT int8 ONNX on the ONNX Runtime CPU execution provider"
    else -> "Single-pass ONNX wordpiece model on the ONNX Runtime CPU execution provider"
}

@Composable
private fun DownloadProgressCard(progress: DownloadProgress, onCancel: () -> Unit) {
    val fraction = if (progress.total > 0) (progress.received.toFloat() / progress.total).coerceIn(0f, 1f) else 0f
    Card(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val action = if (progress.id == "import") "Preparing import" else "Downloading ${progress.id}"
            Text("$action · ${formatBytes(progress.received)} of ${formatBytes(progress.total)}")
            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = onCancel) { Text("Cancel download") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreen(mode: ThemeMode, developerEnabled: Boolean, onMode: (ThemeMode) -> Unit, onDeveloper: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(TysSpacing.screen), verticalArrangement = Arrangement.spacedBy(TysSpacing.section)) {
        Text("Appearance", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            ThemeMode.entries.forEachIndexed { index, option ->
                SegmentedButton(
                    selected = mode == option,
                    onClick = { onMode(option) },
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = ThemeMode.entries.size),
                ) { Text(option.name.lowercase().replaceFirstChar { it.titlecase() }) }
            }
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Developer mode", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text("Show live pipeline, memory, stage timing and backend diagnostics. Disabled by default.", style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = developerEnabled, onCheckedChange = onDeveloper)
        }
        HorizontalDivider()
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
    val documentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) runCatching {
            context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(payload.value) } ?: error("Could not open export destination")
            exportResult = "Diagnostics saved. Screenshots and recognized text are not included."
        }.onFailure { exportResult = "Export failed: ${it.message ?: "storage error"}" }
    }
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(TysSpacing.screen), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Live runtime diagnostics", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text("Installed language models", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        if (installedPacks.isEmpty()) Text("No compatible packs are installed.", style = MaterialTheme.typography.bodySmall)
        installedPacks.forEach { pack -> DiagnosticRow(pack.displayName ?: "${languageName(pack.source)} to ${languageName(pack.target)}", "${pack.format} · ${formatBytes(pack.storageBytes)}") }
        HorizontalDivider()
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
        HorizontalDivider()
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
                    withContext(Dispatchers.Main) { benchmark = "${"%.3f".format(Locale.ROOT, median)} ms median · Rust change detector · synthetic 256x256 RGBA frame, 12 measured runs" }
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
