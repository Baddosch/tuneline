package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.model.GameMode
import com.example.model.GameSettings
import com.example.ui.theme.eraColorForYear

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: GameSettings,
    filteredSongCount: Int,
    onUpdateSettings: ((GameSettings) -> GameSettings) -> Unit,
    modifier: Modifier = Modifier
) {
    val decadeOptions = listOf(
        1940 to "30er/40er",
        1950 to "50er",
        1960 to "60er",
        1970 to "70er",
        1980 to "80er",
        1990 to "90er",
        2000 to "2000er",
        2010 to "2010er",
        2020 to "2020–26"
    )

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 0. Game Mode (Classic vs Battle)
            item {
                SettingsSectionCard(
                    title = "Spielmodus",
                    subtitle = if (settings.gameMode == GameMode.BATTLE) {
                        "Alle starten mit derselben Karte, sortieren jeden Song gleichzeitig ein und decken gemeinsam auf. Die schnellsten Richtigen holen gestaffelte Speed-Extrapunkte."
                    } else {
                        "Klassisch reihum: Jeder Spieler ist abwechselnd dran und ordnet seinen eigenen Song ein."
                    }
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = settings.gameMode == GameMode.CLASSIC,
                            onClick = { onUpdateSettings { it.copy(gameMode = GameMode.CLASSIC) } },
                            label = { Text("🎲 Klassisch (Reihum)") },
                            modifier = Modifier.testTag("setting_mode_classic")
                        )
                        FilterChip(
                            selected = settings.gameMode == GameMode.BATTLE,
                            onClick = { onUpdateSettings { it.copy(gameMode = GameMode.BATTLE) } },
                            label = { Text("⚔️ Battle (Gleichzeitig)") },
                            modifier = Modifier.testTag("setting_mode_battle")
                        )
                    }
                }
            }

            // 1. Target Cards to Win
            item {
                SettingsSectionCard(
                    title = "Zielkarten zum Gewinnen",
                    subtitle = "Wer zuerst diese Anzahl Karten in seiner Zeitachse liegen hat, gewinnt."
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(5, 6, 8, 10, 12).forEach { count ->
                            FilterChip(
                                selected = settings.targetCards == count,
                                onClick = { onUpdateSettings { it.copy(targetCards = count) } },
                                label = { Text("$count Karten") },
                                modifier = Modifier.testTag("setting_target_$count")
                            )
                        }
                    }
                }
            }

            // 2. Turn Time Limit (Countdown Timeline Bar)
            item {
                SettingsSectionCard(
                    title = "Zug-Maximaldauer (Countdown-Zeitachse)",
                    subtitle = "Läuft synchron auf allen Displays herunter. Bei 0 s wird die Karte automatisch aufgelöst."
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(
                            30 to "30 Sek.",
                            45 to "45 Sek.",
                            60 to "60 Sek.",
                            90 to "90 Sek.",
                            0 to "Ohne Limit"
                        ).forEach { (sec, label) ->
                            FilterChip(
                                selected = settings.turnDurationSec == sec,
                                onClick = { onUpdateSettings { it.copy(turnDurationSec = sec) } },
                                label = { Text(label) },
                                modifier = Modifier.testTag("setting_turn_timer_$sec")
                            )
                        }
                    }
                }
            }

            // 3. Snippet Playback Duration
            item {
                SettingsSectionCard(
                    title = "Länge des Song-Ausschnitts",
                    subtitle = "Maximale Abspieldauer der Hörprobe am Host-Gerät pro Song."
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(15, 20, 30).forEach { sec ->
                            FilterChip(
                                selected = settings.snippetDurationSec == sec,
                                onClick = { onUpdateSettings { it.copy(snippetDurationSec = sec) } },
                                label = { Text("$sec Sekunden") },
                                modifier = Modifier.testTag("setting_snippet_$sec")
                            )
                        }
                    }
                }
            }

            // 4. Optional Decade Era Filter
            item {
                SettingsSectionCard(
                    title = "Jahrzehnt-Filter ($filteredSongCount Songs aktiv)",
                    subtitle = "Leer lassen für alle Jahrzehnte, oder gezielt einzelne Äras auswählen."
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        decadeOptions.forEach { (decade, label) ->
                            val selected = decade in settings.selectedDecades
                            val eraColor = eraColorForYear(decade)
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    onUpdateSettings { cur ->
                                        val next = if (decade in cur.selectedDecades) {
                                            cur.selectedDecades - decade
                                        } else {
                                            cur.selectedDecades + decade
                                        }
                                        cur.copy(selectedDecades = next)
                                    }
                                },
                                label = { Text(label) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = eraColor,
                                    selectedLabelColor = Color.White
                                ),
                                modifier = Modifier.testTag("setting_decade_$decade")
                            )
                        }
                    }
                    if (settings.selectedDecades.isNotEmpty()) {
                        TextButton(
                            onClick = { onUpdateSettings { it.copy(selectedDecades = emptySet()) } }
                        ) {
                            Text("Alle Jahrzehnte aktivieren")
                        }
                    }
                }
            }

            // 5. Bonus & Host Controls
            item {
                SettingsSectionCard(
                    title = "Extrapunkte & Host-Verhalten",
                    subtitle = "Feineinstellungen für eure Spielrunde."
                ) {
                    SettingsToggleRow(
                        title = "Aktiver Spieler bestätigt Extrapunkte selbst",
                        subtitle = "Erlaubt dem Spieler am Zug, Titel/Interpret-Extrapunkte und „Nächster Zug“ direkt im Browser zu tippen.",
                        checked = settings.allowActivePlayerBonusCheck,
                        onCheckedChange = { v -> onUpdateSettings { it.copy(allowActivePlayerBonusCheck = v) } },
                        testTag = "switch_active_bonus"
                    )
                    SettingsToggleRow(
                        title = "Song bei Zugstart automatisch abspielen",
                        subtitle = "Startet den Ausschnitt am Host sofort, wenn der nächste Spieler dran ist.",
                        checked = settings.autoPlayOnTurnStart,
                        onCheckedChange = { v -> onUpdateSettings { it.copy(autoPlayOnTurnStart = v) } },
                        testTag = "switch_auto_play"
                    )
                    SettingsToggleRow(
                        title = "Bildschirm beim Hosten aktiv lassen",
                        subtitle = "Verhindert Standby, solange der lokale Webserver läuft.",
                        checked = settings.keepScreenOn,
                        onCheckedChange = { v -> onUpdateSettings { it.copy(keepScreenOn = v) } },
                        testTag = "switch_keep_screen"
                    )
                }
            }

            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    subtitle: String,
    content: @Composable () -> Unit
) {
    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            content()
        }
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}
