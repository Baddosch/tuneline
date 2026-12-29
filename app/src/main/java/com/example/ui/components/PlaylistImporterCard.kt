package com.example.ui.components

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.DetectedPlatform
import com.example.data.PlaylistParsers
import com.example.model.ImportProgress
import com.example.ui.theme.PopBlue
import com.example.ui.theme.PopCoral

private enum class ImportModeTab {
    LINK,
    CSV_TEXT
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlaylistImporterCard(
    importProgress: ImportProgress,
    onImportUrl: (String) -> Unit,
    onImportCsvOrText: (rawContent: String, customDeckName: String?) -> Unit,
    onClearImportStatus: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var activeTab by rememberSaveable { mutableStateOf(ImportModeTab.LINK) }
    var playlistUrl by rememberSaveable { mutableStateOf("") }
    var csvDeckName by rememberSaveable { mutableStateOf("") }
    var csvText by rememberSaveable { mutableStateOf("") }
    var fileLoadError by remember { mutableStateOf<String?>(null) }

    val detectedPlatform = remember(playlistUrl) { PlaylistParsers.detectPlatform(playlistUrl) }
    val recognizedCsvCount = remember(csvText) {
        if (csvText.isBlank()) 0 else PlaylistParsers.parseCsvOrText(csvText).tracks.size
    }

    val accentColor = when {
        activeTab == ImportModeTab.CSV_TEXT -> PopBlue
        detectedPlatform != null -> parseHexColor(detectedPlatform.accentHex, PopCoral)
        else -> PopCoral
    }

    // Zero-permission Android Storage Access Framework file picker (Play Policy compliant)
    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        fileLoadError = null
        if (importProgress.errorMessage != null) onClearImportStatus()
        val readResult = readUtf8TextFromUri(context, uri)
        readResult.onSuccess { (fileName, content) ->
            csvText = content
            if (csvDeckName.isBlank() && !fileName.isNullOrBlank()) {
                csvDeckName = fileName
                    .removeSuffix(".csv")
                    .removeSuffix(".CSV")
                    .removeSuffix(".txt")
                    .removeSuffix(".TXT")
                    .replace('_', ' ')
                    .trim()
            }
        }.onFailure { err ->
            fileLoadError = err.message ?: "Datei konnte nicht gelesen werden."
        }
    }

    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.5.dp, accentColor.copy(alpha = 0.42f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Card Header
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(accentColor.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (activeTab == ImportModeTab.CSV_TEXT) Icons.Rounded.Description else Icons.Rounded.QueueMusic,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(24.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.yt_import_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                    Text(
                        text = "Original-Erscheinungsjahre & Studio-Hörproben werden automatisch geprüft",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // 2-Tab Mode Switcher ("Link einfügen" | "CSV / Text")
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.background,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ImportTabPill(
                        label = "Playlist-Link",
                        selected = activeTab == ImportModeTab.LINK,
                        accentColor = accentColor,
                        enabled = !importProgress.isImporting,
                        onClick = { activeTab = ImportModeTab.LINK },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("import_tab_url")
                    )
                    ImportTabPill(
                        label = "CSV / Text",
                        selected = activeTab == ImportModeTab.CSV_TEXT,
                        accentColor = PopBlue,
                        enabled = !importProgress.isImporting,
                        onClick = { activeTab = ImportModeTab.CSV_TEXT },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("import_tab_csv")
                    )
                }
            }

            if (activeTab == ImportModeTab.LINK) {
                // Supported Platform Badges (lights up automatically when URL matches!)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    DetectedPlatform.entries.forEach { platform ->
                        val isMatch = detectedPlatform == platform
                        val pColor = parseHexColor(platform.accentHex, PopCoral)
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (isMatch) pColor else pColor.copy(alpha = 0.10f),
                            border = BorderStroke(
                                width = if (isMatch) 0.dp else 1.dp,
                                color = if (isMatch) Color.Transparent else pColor.copy(alpha = 0.25f)
                            )
                        ) {
                            Text(
                                text = if (isMatch) "✓ ${platform.displayName}" else platform.displayName,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (isMatch) FontWeight.Bold else FontWeight.SemiBold,
                                color = if (isMatch) Color.White else pColor,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = playlistUrl,
                    onValueChange = {
                        playlistUrl = it
                        if (importProgress.errorMessage != null) onClearImportStatus()
                    },
                    label = { Text("Spotify, YouTube, Deezer oder Apple Music Link") },
                    placeholder = { Text("https://open.spotify.com/playlist/...") },
                    leadingIcon = { Icon(Icons.Rounded.Link, contentDescription = null) },
                    trailingIcon = {
                        if (playlistUrl.isNotEmpty() && !importProgress.isImporting) {
                            IconButton(onClick = { playlistUrl = "" }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Eingabe löschen")
                            }
                        }
                    },
                    singleLine = true,
                    enabled = !importProgress.isImporting,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("yt_playlist_url_input")
                )
            } else {
                // Tab 2: CSV / Plain Text Import (Exportify, Soundiiz, or "Artist - Title" lines up to 500)
                Text(
                    text = "Für große Spotify-Playlists (>100 Songs, z. B. Exportify-CSV) oder eigene Songlisten im Format „Interpret - Titel“ (bis 500 Songs).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedButton(
                    onClick = {
                        filePickerLauncher.launch(
                            arrayOf(
                                "text/csv",
                                "text/comma-separated-values",
                                "text/plain",
                                "text/*",
                                "application/vnd.ms-excel"
                            )
                        )
                    },
                    enabled = !importProgress.isImporting,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("pick_csv_file_button")
                ) {
                    Icon(Icons.Rounded.FileOpen, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("CSV- oder TXT-Datei wählen")
                }

                OutlinedTextField(
                    value = csvDeckName,
                    onValueChange = { csvDeckName = it },
                    label = { Text("Name der Playlist (optional)") },
                    placeholder = { Text("z. B. Meine Spotify Party-Hits") },
                    singleLine = true,
                    enabled = !importProgress.isImporting,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("csv_deck_name_input")
                )

                OutlinedTextField(
                    value = csvText,
                    onValueChange = {
                        csvText = it
                        fileLoadError = null
                        if (importProgress.errorMessage != null) onClearImportStatus()
                    },
                    label = { Text("CSV-Inhalt oder Titelliste einfügen") },
                    placeholder = { Text("Queen - Bohemian Rhapsody\nPrince - Purple Rain (1984)\n…") },
                    minLines = 3,
                    maxLines = 6,
                    enabled = !importProgress.isImporting,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("csv_text_input")
                )

                if (csvText.isNotBlank()) {
                    val countColor = if (recognizedCsvCount > 0) Color(0xFF047857) else MaterialTheme.colorScheme.error
                    Text(
                        text = if (recognizedCsvCount > 0) {
                            "✓ $recognizedCsvCount Songs erkannt (max. ${PlaylistParsers.MAX_IMPORT_SONGS})"
                        } else {
                            "Keine gültigen Song-Zeilen erkannt"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = countColor,
                        fontWeight = FontWeight.Bold
                    )
                }

                if (!fileLoadError.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = fileLoadError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            }

            // Shared Progress Bar
            if (importProgress.isImporting) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val pct = if (importProgress.total > 0) {
                        importProgress.processed.toFloat() / importProgress.total.toFloat()
                    } else null
                    if (pct != null) {
                        LinearProgressIndicator(
                            progress = { pct.coerceIn(0f, 1f) },
                            color = accentColor,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(RoundedCornerShape(999.dp))
                        )
                    } else {
                        LinearProgressIndicator(
                            color = accentColor,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(RoundedCornerShape(999.dp))
                        )
                    }
                    Text(
                        text = if (importProgress.total > 0) {
                            "${importProgress.stage} (${importProgress.processed}/${importProgress.total})"
                        } else importProgress.stage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Error Banner
            if (!importProgress.errorMessage.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = importProgress.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            // Success Banner
            if (!importProgress.lastImportedDeckName.isNullOrBlank() && !importProgress.isImporting) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFFDDF7EC),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Erfolgreich importiert: ${importProgress.lastImportedDeckName}",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFF047857),
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            // Optional Non-Blocking Info Note (e.g., Spotify 100-song public limit hint -> quick switch to CSV)
            if (!importProgress.infoNote.isNullOrBlank() && !importProgress.isImporting) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFFFFF3D6),
                    border = BorderStroke(1.dp, Color(0xFFFCD34D)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.Rounded.Info,
                                contentDescription = null,
                                tint = Color(0xFF92400E),
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = importProgress.infoNote,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF92400E)
                            )
                        }
                        if (activeTab == ImportModeTab.LINK) {
                            TextButton(
                                onClick = { activeTab = ImportModeTab.CSV_TEXT },
                                modifier = Modifier.align(Alignment.End)
                            ) {
                                Text("Zum CSV-Import wechseln →", color = Color(0xFF92400E))
                            }
                        }
                    }
                }
            }

            // Primary Import CTA Button
            val ctaEnabled = if (activeTab == ImportModeTab.LINK) {
                playlistUrl.isNotBlank() && !importProgress.isImporting
            } else {
                recognizedCsvCount > 0 && !importProgress.isImporting
            }
            val ctaText = when {
                importProgress.isImporting -> "Importiere…"
                activeTab == ImportModeTab.CSV_TEXT -> {
                    if (recognizedCsvCount > 0) "$recognizedCsvCount Songs importieren" else "CSV / Text importieren"
                }
                detectedPlatform != null -> "${detectedPlatform.displayName}-Playlist importieren"
                else -> stringResource(R.string.yt_import_button)
            }

            Button(
                onClick = {
                    if (activeTab == ImportModeTab.LINK) {
                        onImportUrl(playlistUrl)
                    } else {
                        onImportCsvOrText(csvText, csvDeckName.ifBlank { null })
                    }
                },
                enabled = ctaEnabled,
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = accentColor),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag("yt_import_button")
            ) {
                Icon(Icons.Rounded.QueueMusic, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(ctaText)
            }
        }
    }
}

@Composable
private fun ImportTabPill(
    label: String,
    selected: Boolean,
    accentColor: Color,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) accentColor else Color.Transparent,
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                color = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun parseHexColor(hex: String, fallback: Color): Color =
    runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrDefault(fallback)

private fun readUtf8TextFromUri(context: Context, uri: Uri): Result<Pair<String?, String>> = runCatching {
    val maxBytes = 2 * 1024 * 1024 // 2 MB safety cap
    var displayName: String? = null
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0) displayName = cursor.getString(idx)
        }
    }
    val bytes = context.contentResolver.openInputStream(uri)?.use { stream ->
        val raw = stream.readBytes()
        if (raw.size > maxBytes) {
            throw IllegalArgumentException("Datei ist zu groß (maximal 2 MB erlaubt).")
        }
        raw
    } ?: throw IllegalStateException("Datei konnte nicht geöffnet werden.")

    displayName to bytes.toString(Charsets.UTF_8)
}
