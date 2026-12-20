package com.translatescreen.ui

import android.Manifest
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.translatescreen.pipeline.DiagnosticsSnapshot

private data class LanguagePair(val source: String, val target: String) {
    val label get() = "${languageName(source)} to ${languageName(target)}"
}

private val AvailablePairs = listOf(
    LanguagePair("zh", "en"),
    LanguagePair("en", "zh"),
    LanguagePair("es", "zh"),
)

/**
 * Home: one status hero, a real setup checklist, the language-pair sheet and
 * the single primary action. Every state shown here is read from actual
 * permissions, installed packs and pipeline telemetry.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun HomeScreen(
    diagnostics: DiagnosticsSnapshot,
    source: String,
    target: String,
    active: Boolean,
    packInstalled: Boolean?,
    packsError: String?,
    onPair: (String, String) -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onOpenPacks: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var pairSheet by remember { mutableStateOf(false) }
    val overlayGranted = rememberPermissionState { Settings.canDrawOverlays(context) }
    val notificationsGranted = rememberPermissionState {
        android.os.Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    }
    val pair = AvailablePairs.firstOrNull { it.source == source && it.target == target }
        ?: LanguagePair(source, target)
    val pairReady = packInstalled == true

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = TysSpacing.screen, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(TysSpacing.block),
    ) {
        StatusHero(
            diagnostics = diagnostics,
            active = active,
            pair = pair,
            packReady = pairReady,
            overlayGranted = overlayGranted,
            notificationsGranted = notificationsGranted,
        )

        TysCard {
            Column(
                Modifier.fillMaxWidth().padding(TysSpacing.screen),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    "Language pair",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = { if (!active) pairSheet = true },
                    enabled = !active,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) {
                    Icon(Icons.Default.SwapHoriz, contentDescription = null)
                    Spacer(Modifier.width(10.dp))
                    Text(pair.label, style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.weight(1f))
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Change pair")
                }

                Button(
                    onClick = if (active) onStop else onStart,
                    enabled = active || pairReady,
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                ) {
                    Icon(if (active) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = null)
                    Spacer(Modifier.size(10.dp))
                    Text(if (active) "Stop translation" else "Start translation", style = MaterialTheme.typography.titleSmall)
                }
            }
        }

        if (packsError != null) {
            Text(
                "Installed packs could not be read: $packsError",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (!active && packInstalled != null && !pairReady) {
            Text(
                "The ${pair.label} pack is not installed.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        if (packInstalled == null && packsError == null) {
            Text(
                "Checking installed packs…",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }

        if (active) {
            LiveStats(diagnostics)
        } else {
            SectionHeader("Privacy")
            PrivacyNotes(onOpenPacks)
        }

        if (diagnostics.lastError != null) {
            Text(
                "Last issue: ${diagnostics.lastError}",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }

    if (pairSheet) {
        PairSheet(
            selected = pair,
            onSelect = { onPair(it.source, it.target); pairSheet = false },
            onDismiss = { pairSheet = false },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun StatusHero(
    diagnostics: DiagnosticsSnapshot,
    active: Boolean,
    pair: LanguagePair,
    packReady: Boolean,
    overlayGranted: Boolean,
    notificationsGranted: Boolean,
) {
    val running = active
    TysCard(container = if (running) MaterialTheme.colorScheme.primaryContainer else null) {
        Column(Modifier.fillMaxWidth().padding(TysSpacing.screen), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AnimatedContent(
                    targetState = active,
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                    label = "hero-state",
                ) { running ->
                    if (running) {
                        LoadingIndicator(Modifier.size(36.dp))
                    } else {
                        Icon(
                            if (packReady && overlayGranted) Icons.Default.CheckCircle else Icons.Default.SwapHoriz,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(36.dp),
                        )
                    }
                }
                Column {
                    Text(
                        when {
                            active -> "Translating your screen"
                            packReady && overlayGranted -> "Ready to translate"
                            else -> "Setup needed"
                        },
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    Text(
                        when {
                            active -> "${pair.label}, on this device"
                            packReady && overlayGranted -> "${pair.label} is installed and ready"
                            else -> "Finish the steps below, then start."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (!active) {
                SetupChecklist(
                    pairChosen = true,
                    packReady = packReady,
                    overlayGranted = overlayGranted,
                    notificationsGranted = notificationsGranted,
                )
            }
        }
    }
}

@Composable
private fun SetupChecklist(
    pairChosen: Boolean,
    packReady: Boolean,
    overlayGranted: Boolean,
    notificationsGranted: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ChecklistRow("Language pair selected", pairChosen)
        ChecklistRow("Language pack installed", packReady)
        ChecklistRow("Display-over-other-apps allowed", overlayGranted)
        ChecklistRow("Status notification allowed", notificationsGranted)
    }
}

@Composable
private fun ChecklistRow(label: String, done: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(
            if (done) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
            contentDescription = if (done) "Done" else "Pending",
            tint = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
            modifier = Modifier.size(20.dp),
        )
        Text(label, style = MaterialTheme.typography.bodyMedium, color = if (done) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun LiveStats(diagnostics: DiagnosticsSnapshot) {
    TysCard {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = TysSpacing.screen, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            StatCell("Blocks translated", diagnostics.regionsDetected.toString())
            StatCell("Frame time", if (diagnostics.framesProcessed > 0) "${diagnostics.endToEndMs} ms" else "—")
            StatCell("Processing", diagnostics.processingFps?.let { "%.1f fps".format(it) } ?: "—")
        }
    }
}

@Composable
private fun StatCell(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun PrivacyNotes(onOpenPacks: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(TysSpacing.section)) {
        NoteCard(
            title = "Stays on your device",
            body = "Screen frames and recognized text never leave this device. The network is used only for pack catalogs and downloads you start.",
            action = {
                TextButton(onClick = onOpenPacks) { Text("Get a language pack") }
            },
        )
        NoteCard(
            title = "How overlays work",
            body = "Android does not let apps edit each other's screens, so translations sit in a touch-through layer on top. Protected screens cannot be read, and textured backgrounds may not cover cleanly.",
        )
    }
}

/** Borderless explanatory block for Home's privacy notes. */
@Composable
private fun NoteCard(title: String, body: String, action: (@Composable () -> Unit)? = null) {
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
        Text(
            body,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (action != null) action()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PairSheet(selected: LanguagePair, onSelect: (LanguagePair) -> Unit, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Text(
                "Language pair",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = TysSpacing.screen, vertical = 8.dp),
            )
            AvailablePairs.forEach { option ->
                val isSelected = option == selected
                androidx.compose.material3.Surface(
                    color = if (isSelected) MaterialTheme.colorScheme.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    androidx.compose.material3.ListItem(
                        headlineContent = { Text(option.label) },
                        leadingContent = {
                            Icon(
                                if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                                contentDescription = null,
                                tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            )
                        },
                        modifier = Modifier.clickable { onSelect(option) },
                    )
                }
            }
            Text(
                "Only installed packs can translate.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = TysSpacing.screen, vertical = 10.dp),
            )
        }
    }
}

/** Re-reads [read] whenever the app resumes so granted permissions appear immediately. */
@Composable
private fun rememberPermissionState(read: () -> Boolean): Boolean {
    val context = LocalContext.current
    var state by remember { mutableStateOf(read()) }
    androidx.compose.runtime.DisposableEffect(context) {
        val activity = context as? android.app.Activity
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) state = read()
        }
        val lifecycle = (context as? androidx.lifecycle.LifecycleOwner)?.lifecycle
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }
    return state
}
