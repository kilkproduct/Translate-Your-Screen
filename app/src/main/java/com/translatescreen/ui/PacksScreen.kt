package com.translatescreen.ui

import android.widget.Toast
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.translatescreen.TysApplication
import com.translatescreen.packs.DownloadProgress
import com.translatescreen.packs.PackEntry
import com.translatescreen.packs.PackStatus
import com.translatescreen.pipeline.DiagnosticsSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Language-pack manager: discovery, download, SAF archive import, installed
 * inventory with details and removal. Every action is a real pack operation.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun PackScreen(
    app: TysApplication,
    diagnostics: DiagnosticsSnapshot,
    onOpenSettings: () -> Unit,
    onInventoryChanged: (List<PackStatus>) -> Unit,
    modifier: Modifier = Modifier,
) {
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
    val active = diagnostics.capture.startsWith("Active")
    val busy = loading || importing || progress != null

    suspend fun refresh() {
        val current = withContext(Dispatchers.IO) { app.packManager.installed() }
        installed = current
        onInventoryChanged(current)
    }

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
                } catch (failure: CancellationException) {
                    throw failure
                } catch (failure: Exception) {
                    error = failure.message ?: "Import failed"
                } finally {
                    importing = false
                }
            }
        }
    }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = TysSpacing.screen, vertical = 12.dp)) {
        Text(
            "Packs are separate model files. The catalog is fetched from GitHub Releases only when you ask, and an archive import reads only the file you pick.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (active) {
            Text(
                "Stop screen translation before installing or removing a pack.",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }

        Spacer(Modifier.height(12.dp))
        ButtonGroup(
            overflowIndicator = { menuState -> ButtonGroupDefaults.OverflowIndicator(menuState = menuState) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            clickableItem(
                onClick = {
                    scope.launch {
                        loading = true; error = null
                        try {
                            catalog = app.packManager.discover(); refresh()
                        } catch (failure: CancellationException) {
                            throw failure
                        } catch (failure: Exception) {
                            error = failure.message ?: "Could not load pack catalog"
                        } finally {
                            loading = false
                        }
                    }
                },
                label = "Check packs",
                icon = {
                    if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Default.Refresh, contentDescription = null)
                },
                weight = 1f,
                enabled = !busy,
            )
            clickableItem(
                onClick = { importLauncher.launch(arrayOf("*/*")) },
                label = "Import archive",
                icon = {
                    if (importing) LoadingIndicator(Modifier.size(18.dp))
                    else Icon(Icons.Default.FolderOpen, contentDescription = null)
                },
                weight = 1f,
                enabled = !busy,
            )
        }

        if (error != null) {
            Text(error!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
        }
        if (importing) {
            Text(
                "Reading the archive, checking every file, and starting the model…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        if (progress != null) {
            DownloadProgressRow(progress!!, onCancel = { downloadJob?.cancel() })
        }

        SectionHeader("Installed", caption = installed?.let { "${it.size}" } ?: null)
        when {
            installed == null -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 10.dp))
            installed!!.isEmpty() -> EmptyState(
                icon = Icons.Default.Storage,
                headline = "No packs installed",
                detail = "Check the catalog above or import a model archive from storage. Packs are never downloaded automatically.",
                action = {
                    TextButton(onClick = onOpenSettings) { Text("Review privacy settings") }
                },
            )
            else -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                installed!!.forEach { pack ->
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

        SectionHeader("Available", caption = if (catalog.isEmpty()) null else "${catalog.size}")
        if (catalog.isEmpty() && !loading) {
            EmptyState(
                icon = Icons.Default.Download,
                headline = "No catalog loaded",
                detail = "The project publishes a packs-index.json and pack archives in GitHub Releases. Press Check packs to fetch the catalog now.",
            )
        }
        if (catalog.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                catalog.forEach { entry ->
                    CatalogRow(
                        entry = entry,
                        installedNow = installed?.any { it.id == entry.id } == true,
                        enabled = !busy && !active,
                        onDownload = {
                            downloadJob = scope.launch {
                                error = null
                                try {
                                    app.packManager.install(entry); refresh()
                                } catch (failure: CancellationException) {
                                    throw failure
                                } catch (failure: Exception) {
                                    error = failure.message ?: "Pack installation failed"
                                }
                            }
                        },
                    )
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    if (pendingRemoval != null) {
        AlertDialog(
            onDismissRequest = { pendingRemoval = null },
            title = { Text("Remove language pack?") },
            text = { Text("${languageName(pendingRemoval!!.source)} to ${languageName(pendingRemoval!!.target)} will be removed from this device.") },
            confirmButton = {
                androidx.compose.material3.Button(
                    enabled = !active && !busy,
                    onClick = {
                        val id = pendingRemoval!!.id
                        pendingRemoval = null
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    app.closeTranslatorIfInitialized()
                                    app.packManager.remove(id)
                                }
                                expandedPack = null
                                refresh()
                            } catch (failure: CancellationException) {
                                throw failure
                            } catch (failure: Exception) {
                                error = failure.message ?: "Could not remove pack"
                            }
                        }
                    },
                ) { Text("Remove") }
            },
            dismissButton = { OutlinedButton(onClick = { pendingRemoval = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun InstalledPackRow(
    pack: PackStatus,
    expanded: Boolean,
    onToggle: () -> Unit,
    onRemove: () -> Unit,
    removeEnabled: Boolean,
) {
    androidx.compose.material3.Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                RowGlyph(Icons.Default.Language)
                Spacer(Modifier.width(4.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        pack.displayName ?: "${languageName(pack.source)} to ${languageName(pack.target)}",
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        "${pack.version} · ${formatBytes(pack.storageBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                StatusPill("Installed", PillTone.Positive)
                IconButton(onClick = onToggle) {
                    Icon(
                        if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = if (expanded) "Hide details" else "Show details",
                    )
                }
                if (removeEnabled) {
                    IconButton(onClick = onRemove) {
                        Icon(Icons.Default.Delete, contentDescription = "Remove ${pack.id}", tint = MaterialTheme.colorScheme.error)
                    }
                }
            }
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    KeyValueRow("Format", pack.format)
                    KeyValueRow("Storage", formatBytes(pack.storageBytes))
                    KeyValueRow("Engine", engineDescription(pack.format))
                    KeyValueRow(
                        "Decoding",
                        if (pack.format == "tys-marian-mt-v1") "Beam search · 6 beams · length penalty 1.0 · no-repeat 3-grams"
                        else "Greedy single pass · 256 token cap",
                    )
                    Text(
                        pack.id,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(6.dp))
                }
            }
        }
    }
}

@Composable
private fun CatalogRow(entry: PackEntry, installedNow: Boolean, enabled: Boolean, onDownload: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RowGlyph(Icons.Default.Language)
        Column(Modifier.weight(1f)) {
            Text(
                "${languageName(entry.source)} to ${languageName(entry.target)}",
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
            )
            Text(
                "${entry.version} · ${formatBytes(entry.bytes)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (installedNow) {
            StatusPill("Installed", PillTone.Positive)
        } else {
            IconButton(onClick = onDownload, enabled = enabled) {
                Icon(Icons.Default.Download, contentDescription = "Download ${entry.id}", tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun DownloadProgressRow(progress: DownloadProgress, onCancel: () -> Unit) {
    val fraction = if (progress.total > 0) (progress.received.toFloat() / progress.total).coerceIn(0f, 1f) else 0f
    androidx.compose.material3.Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val action = if (progress.id == "import") "Preparing import" else "Downloading ${progress.id}"
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("$action · ${formatBytes(progress.received)} of ${formatBytes(progress.total)}", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = onCancel) { Text("Cancel") }
            }
            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
        }
    }
}

private fun engineDescription(format: String) = when (format) {
    "tys-marian-mt-v1" -> "MarianMT int8 ONNX on the ONNX Runtime CPU execution provider"
    else -> "Single-pass ONNX wordpiece model on the ONNX Runtime CPU execution provider"
}
