package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.DeckSource
import com.example.model.GamePhase
import com.example.model.ImportProgress
import com.example.model.PlaylistDeck
import com.example.model.Song
import com.example.ui.components.PlaylistImporterCard
import com.example.ui.theme.PopCoral
import com.example.ui.theme.PopEmerald
import com.example.ui.theme.eraColorForYear

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistsScreen(
    decks: List<PlaylistDeck>,
    activeDeckId: String,
    gamePhase: GamePhase,
    importProgress: ImportProgress,
    onSelectDeck: (String) -> Unit,
    onImportUrl: (String) -> Unit,
    onImportCsvOrText: (rawContent: String, customDeckName: String?) -> Unit,
    onClearImportStatus: () -> Unit,
    onDeleteCustomDeck: (String) -> Unit,
    onUpdateSongYear: (deckId: String, songId: String, newYear: Int) -> Unit,
    modifier: Modifier = Modifier
) {
    var inspectingDeck by remember { mutableStateOf<PlaylistDeck?>(null) }
    var editingSong by remember { mutableStateOf<Pair<String, Song>?>(null) }

    val builtInDecks = remember(decks) { decks.filter { it.source == DeckSource.BUILT_IN } }
    val customDecks = remember(decks) { decks.filter { it.source.isCustom } }

    // Keep inspectingDeck fresh when year edits happen
    val currentInspectDeck = inspectingDeck?.let { insp -> decks.find { it.id == insp.id } }

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 1. Universal Multi-Platform Playlist Importer Card (Spotify, YouTube, Deezer, Apple Music, CSV/Text)
            item {
                PlaylistImporterCard(
                    importProgress = importProgress,
                    onImportUrl = onImportUrl,
                    onImportCsvOrText = onImportCsvOrText,
                    onClearImportStatus = onClearImportStatus
                )
            }

            // 2. Imported Custom Playlists (all sources)
            if (customDecks.isNotEmpty()) {
                item {
                    Text(
                        text = "Deine importierten Playlists (${customDecks.size})",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                items(customDecks, key = { it.id }) { deck ->
                    DeckCard(
                        deck = deck,
                        isActive = deck.id == activeDeckId,
                        onSelect = { onSelectDeck(deck.id) },
                        onInspect = { inspectingDeck = deck },
                        onDelete = { onDeleteCustomDeck(deck.id) }
                    )
                }
            }

            // 3. Built-in Themed Decks
            item {
                val totalBuiltInSongs = remember(builtInDecks) { builtInDecks.sumOf { it.songs.size } }
                Column(modifier = Modifier.padding(top = 4.dp)) {
                    Text(
                        text = "Kuratierte Themen-Decks (${builtInDecks.size})",
                        style = MaterialTheme.typography.titleLarge
                    )
                    Text(
                        text = "$totalBuiltInSongs handverlesene Hits aus allen Jahrzehnten (1939–2026)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            items(builtInDecks, key = { it.id }) { deck ->
                DeckCard(
                    deck = deck,
                    isActive = deck.id == activeDeckId,
                    onSelect = { onSelectDeck(deck.id) },
                    onInspect = { inspectingDeck = deck },
                    onDelete = null
                )
            }

            item { Spacer(Modifier.height(16.dp)) }
        }
    }

    // Song Inspector Bottom Sheet
    if (currentInspectDeck != null) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        var searchQuery by remember { mutableStateOf("") }
        val filtered = remember(currentInspectDeck.songs, searchQuery) {
            if (searchQuery.isBlank()) currentInspectDeck.songs
            else currentInspectDeck.songs.filter {
                it.title.contains(searchQuery, ignoreCase = true) ||
                    it.artist.contains(searchQuery, ignoreCase = true) ||
                    it.year.toString().contains(searchQuery)
            }
        }

        ModalBottomSheet(
            onDismissRequest = { inspectingDeck = null },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(currentInspectDeck.name, style = MaterialTheme.typography.headlineSmall)
                Text(
                    text = "${currentInspectDeck.songs.size} Songs · ${currentInspectDeck.minYear}–${currentInspectDeck.maxYear}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (gamePhase == GamePhase.TURN_ACTIVE) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Color(0xFFFFF3D6),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "Spoiler-Hinweis: Gerade läuft eine Runde! Zeige diese Liste nicht den Mitspielern.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF92400E),
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Titel, Interpret oder Jahr suchen…") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(420.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 24.dp)
                ) {
                    items(filtered, key = { it.id }) { song ->
                        SongInspectRow(
                            song = song,
                            canEditYear = currentInspectDeck.source.isCustom,
                            onEditClick = { editingSong = currentInspectDeck.id to song }
                        )
                    }
                }
            }
        }
    }

    // Inline Year Edit Dialog for Custom Imported Playlist Tracks
    editingSong?.let { (deckId, song) ->
        var yearInput by remember(song.id) { mutableStateOf(song.year.toString()) }
        AlertDialog(
            onDismissRequest = { editingSong = null },
            title = { Text("Erscheinungsjahr anpassen") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${song.title} – ${song.artist}", style = MaterialTheme.typography.bodyMedium)
                    OutlinedTextField(
                        value = yearInput,
                        onValueChange = { yearInput = it.filter { ch -> ch.isDigit() }.take(4) },
                        label = { Text("Jahr (1939–2026)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val parsed = yearInput.toIntOrNull()
                        if (parsed != null && parsed in 1900..2026) {
                            onUpdateSongYear(deckId, song.id, parsed)
                            editingSong = null
                        }
                    }
                ) {
                    Text("Speichern")
                }
            },
            dismissButton = {
                TextButton(onClick = { editingSong = null }) {
                    Text("Abbrechen")
                }
            }
        )
    }
}

@Composable
private fun DeckCard(
    deck: PlaylistDeck,
    isActive: Boolean,
    onSelect: () -> Unit,
    onInspect: () -> Unit,
    onDelete: (() -> Unit)?
) {
    val accentColor = remember(deck.accentHex) {
        runCatching { Color(android.graphics.Color.parseColor(deck.accentHex)) }.getOrDefault(PopCoral)
    }
    val icon: ImageVector = when (deck.badgeIcon) {
        "star" -> Icons.Rounded.Star
        "classic" -> Icons.Rounded.Album
        "pop" -> Icons.Rounded.Star
        "party2000" -> Icons.Rounded.Star
        "party90" -> Icons.Rounded.Album
        "bolt" -> Icons.Rounded.Bolt
        "metal" -> Icons.Rounded.Bolt
        "disc" -> Icons.Rounded.Album
        "youtube" -> Icons.Rounded.PlayCircle
        "spotify" -> Icons.Rounded.GraphicEq
        "deezer" -> Icons.Rounded.LibraryMusic
        "apple" -> Icons.Rounded.Album
        "csv" -> Icons.Rounded.Description
        else -> Icons.Rounded.MusicNote
    }

    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            width = if (isActive) 2.5.dp else 1.dp,
            color = if (isActive) accentColor else MaterialTheme.colorScheme.outline
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect)
            .testTag("deck_card_${deck.id}")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(accentColor),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(26.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = deck.name,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (isActive) {
                            Icon(
                                Icons.Rounded.CheckCircle,
                                contentDescription = "Aktives Deck",
                                tint = PopEmerald,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Text(
                        text = deck.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (onDelete != null) {
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.testTag("delete_deck_${deck.id}")
                    ) {
                        Icon(
                            Icons.Rounded.Delete,
                            contentDescription = "Playlist löschen",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = accentColor.copy(alpha = 0.14f)
                    ) {
                        Text(
                            text = "${deck.songs.size} Songs",
                            style = MaterialTheme.typography.labelMedium,
                            color = accentColor,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            text = "${deck.minYear}–${deck.maxYear}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }

                OutlinedButton(
                    onClick = onInspect,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.testTag("inspect_deck_${deck.id}")
                ) {
                    Text(
                        text = if (deck.source.isCustom) "Prüfen / Jahre" else "Songs ansehen",
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
        }
    }
}

@Composable
private fun SongInspectRow(
    song: Song,
    canEditYear: Boolean,
    onEditClick: () -> Unit
) {
    val eraColor = eraColorForYear(song.year)
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.background,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = eraColor
            ) {
                Text(
                    text = song.year.toString(),
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = song.title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = song.artist,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (canEditYear) {
                IconButton(onClick = onEditClick) {
                    Icon(
                        Icons.Rounded.Edit,
                        contentDescription = "Erscheinungsjahr bearbeiten",
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}
