package com.translatescreen.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PrivacyTip
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Tonal container that groups one settings section. */
@Composable
private fun SettingsCard(padding: Int = 16, content: @Composable () -> Unit) {
    androidx.compose.material3.Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(
                horizontal = if (padding == 0) 0.dp else TysSpacing.section,
                vertical = if (padding == 0) 0.dp else TysSpacing.section,
            ),
            verticalArrangement = Arrangement.spacedBy(if (padding == 0) 0.dp else 10.dp),
        ) { content() }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsScreen(
    mode: ThemeMode,
    developerEnabled: Boolean,
    onMode: (ThemeMode) -> Unit,
    onDeveloper: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showLicenses by remember { mutableStateOf(false) }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = TysSpacing.screen, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        SectionHeader("Appearance")
        SettingsCard {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                ThemeMode.entries.forEachIndexed { index, option ->
                    SegmentedButton(
                        selected = mode == option,
                        onClick = { onMode(option) },
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = ThemeMode.entries.size),
                    ) { Text(option.name.lowercase().replaceFirstChar { it.titlecase() }) }
                }
            }
            Text(
                "System follows your device setting. Colors use the app's own palette in light and dark.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SectionHeader("Developer")
        SettingsCard {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.BugReport, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Developer mode", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Show live pipeline, memory, stage timing and backend diagnostics. Disabled by default.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = developerEnabled, onCheckedChange = onDeveloper)
            }
        }

        SectionHeader("Translation")
        SettingsCard {
            Text(
                "Frame sampling and tile sensitivity use conservative built-in defaults tuned for readability over speed. Language packs are never downloaded automatically; the app fetches a catalog only when you press Check packs.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }

        SectionHeader("Privacy")
        SettingsCard(padding = 0) {
            ListItem(
                headlineContent = { Text("Offline by default") },
                supportingContent = {
                    Text("No telemetry, analytics, accounts, ads, cloud OCR or cloud translation. Network use is limited to explicit pack catalog and download actions.")
                },
                leadingContent = { Icon(Icons.Default.Shield, contentDescription = null) },
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ListItem(
                headlineContent = { Text("Open-source licenses") },
                supportingContent = { Text("SentencePiece, Transformers and ONNX Runtime notices") },
                leadingContent = { Icon(Icons.Default.Info, contentDescription = null) },
            )
            TextButton(onClick = { showLicenses = true }, modifier = Modifier.padding(start = 4.dp)) { Text("View license notices") }
        }

        Spacer(Modifier.height(24.dp))
    }

    if (showLicenses) {
        AlertDialog(
            onDismissRequest = { showLicenses = false },
            title = { Text("Open-source licenses") },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("SentencePiece (Kotlin port)", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Copyright Google Inc. and the SentencePiece authors. Licensed under the Apache License, Version 2.0. Ported to Kotlin for this app; see licenses/NOTICE.md.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text("Hugging Face Transformers reference decoding", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Reference beam-search semantics derived from the Transformers library, Copyright Hugging Face, Inc., licensed under Apache License 2.0.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text("ONNX Runtime", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Copyright Microsoft Corporation. Licensed under the MIT License. Bundled as the ONNX Runtime Android AAR.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
            confirmButton = { TextButton(onClick = { showLicenses = false }) { Text("Close") } },
        )
    }
}
