package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.R
import com.example.engine.NextTurnPreview
import com.example.model.AudioEngine
import com.example.model.AudioPlaybackState
import com.example.model.AudioStatus
import com.example.model.BattleRevealResult
import com.example.model.GameMode
import com.example.model.GamePhase
import com.example.model.GameState
import com.example.model.PlayerState
import com.example.server.ServerStatus
import com.example.ui.components.HiddenYouTubeFallbackPlayer
import com.example.ui.theme.PopBlue
import com.example.ui.theme.PopCoral
import com.example.ui.theme.PopEmerald
import com.example.ui.theme.PopGold
import com.example.ui.theme.PopInkPrimary
import com.example.ui.theme.eraColorForYear
import com.example.utils.QrCodeGenerator

@Composable
fun StageScreen(
    gameState: GameState,
    nextTurnPreview: NextTurnPreview?,
    serverStatus: ServerStatus,
    audioState: AudioPlaybackState,
    onToggleServer: () -> Unit,
    onRefreshNetwork: () -> Unit,
    onOpenLocalBrowser: () -> Unit,
    onSelectGameMode: (GameMode) -> Unit,
    onStartGame: () -> Unit,
    onRestartGame: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onReplaySnippet: () -> Unit,
    onSkipSong: () -> Unit,
    onToggleTitleBonus: () -> Unit,
    onToggleArtistBonus: () -> Unit,
    onNextTurn: () -> Unit,
    onReturnToLobby: () -> Unit,
    onRemovePlayer: (String) -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var showQrExpanded by remember(gameState.phase) {
        mutableStateOf(gameState.phase == GamePhase.LOBBY)
    }

    // Hidden spoiler-free YouTube fallback player if active track uses YouTube embed
    if (audioState.engine == AudioEngine.YOUTUBE_EMBED && gameState.phase == GamePhase.TURN_ACTIVE) {
        HiddenYouTubeFallbackPlayer(
            videoId = audioState.fallbackYoutubeId,
            isPlaying = audioState.status == AudioStatus.PLAYING
        )
    }

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 1. Hero Header & Server Status Strip
            item {
                ServerStatusHeaderCard(
                    gameState = gameState,
                    serverStatus = serverStatus,
                    showQrExpanded = showQrExpanded,
                    onToggleQr = { showQrExpanded = !showQrExpanded },
                    onToggleServer = onToggleServer,
                    onRefreshNetwork = onRefreshNetwork,
                    onOpenLocalBrowser = onOpenLocalBrowser,
                    onCopyUrl = {
                        val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cb.setPrimaryClip(ClipData.newPlainText("TuneLine URL", serverStatus.lanUrl))
                        onShowMessage("Link kopiert: ${serverStatus.lanUrl}")
                    }
                )
            }

            // 2. Phase-specific Host Stage
            when (gameState.phase) {
                GamePhase.LOBBY -> {
                    item {
                        LobbyHostCard(
                            gameState = gameState,
                            onSelectGameMode = onSelectGameMode,
                            onStartGame = onStartGame,
                            onRemovePlayer = onRemovePlayer
                        )
                    }
                }
                GamePhase.TURN_ACTIVE -> {
                    if (gameState.timer.enabled) {
                        item {
                            HostCountdownTimelineCard(
                                remainingMs = gameState.timer.remainingMs,
                                totalMs = gameState.timer.totalMs,
                                running = gameState.timer.running
                            )
                        }
                    }
                    item {
                        ActiveMysteryAudioStage(
                            gameState = gameState,
                            audioState = audioState,
                            onTogglePlayPause = onTogglePlayPause,
                            onReplaySnippet = onReplaySnippet,
                            onSkipSong = onSkipSong,
                            onReturnToLobby = onReturnToLobby
                        )
                    }
                }
                GamePhase.TURN_REVEALED -> {
                    item {
                        HostRevealStageCard(
                            gameState = gameState,
                            nextTurnPreview = nextTurnPreview,
                            onSelectGameMode = onSelectGameMode,
                            onToggleTitleBonus = onToggleTitleBonus,
                            onToggleArtistBonus = onToggleArtistBonus,
                            onNextTurn = onNextTurn,
                            onReplaySnippet = onReplaySnippet
                        )
                    }
                }
                GamePhase.GAME_OVER -> {
                    item {
                        HostVictoryCard(
                            gameState = gameState,
                            onSelectGameMode = onSelectGameMode,
                            onReturnToLobby = onReturnToLobby,
                            onStartNewRound = onRestartGame
                        )
                    }
                }
            }

            // 3. Compact Live Standings when game is active
            if (gameState.phase == GamePhase.TURN_ACTIVE || gameState.phase == GamePhase.TURN_REVEALED) {
                item {
                    LiveStandingsCard(gameState = gameState)
                }
            }

            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun ServerStatusHeaderCard(
    gameState: GameState,
    serverStatus: ServerStatus,
    showQrExpanded: Boolean,
    onToggleQr: () -> Unit,
    onToggleServer: () -> Unit,
    onRefreshNetwork: () -> Unit,
    onOpenLocalBrowser: () -> Unit,
    onCopyUrl: () -> Unit
) {
    val qrBitmap: Bitmap? = remember(serverStatus.lanUrl) {
        if (serverStatus.isRunning && serverStatus.lanUrl.isNotBlank()) {
            QrCodeGenerator.generate(serverStatus.lanUrl, 480)
        } else null
    }
    val previewPainter = if (LocalInspectionMode.current) {
        painterResource(R.drawable.img_tuneline_hero_1798448837226)
    } else null

    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            if (gameState.phase == GamePhase.LOBBY) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 7f)
                ) {
                    AsyncImage(
                        model = R.drawable.img_tuneline_hero_1798448837226,
                        contentDescription = stringResource(R.string.hero_banner_desc),
                        placeholder = previewPainter,
                        error = previewPainter,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(Color.Transparent, Color.White.copy(alpha = 0.88f))
                                )
                            )
                    )
                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (serverStatus.isRunning) PopEmerald else PopCoral
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.Wifi,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = if (serverStatus.isRunning) "WLAN-Webserver aktiv" else "Webserver gestoppt",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color.White
                                )
                            }
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f)
                        ) {
                            Text(
                                text = "${gameState.players.size} Spieler",
                                style = MaterialTheme.typography.labelMedium,
                                color = PopInkPrimary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                }
            }

            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (serverStatus.isRunning) serverStatus.lanUrl else "Server nicht gestartet",
                            style = MaterialTheme.typography.titleMedium,
                            color = if (serverStatus.isRunning) PopBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Aktives Deck: ${gameState.activeDeckName} (${gameState.totalSongsInDeck} Songs)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = onToggleQr,
                            modifier = Modifier.testTag("toggle_qr_button")
                        ) {
                            Icon(
                                Icons.Rounded.QrCode2,
                                contentDescription = "QR-Code ein- oder ausblenden",
                                tint = if (showQrExpanded) PopCoral else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = onToggleServer,
                            modifier = Modifier.testTag("toggle_server_button")
                        ) {
                            Icon(
                                Icons.Rounded.PowerSettingsNew,
                                contentDescription = if (serverStatus.isRunning) "Server stoppen" else "Server starten",
                                tint = if (serverStatus.isRunning) PopEmerald else PopCoral
                            )
                        }
                    }
                }

                if (showQrExpanded && serverStatus.isRunning) {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.background,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (qrBitmap != null) {
                                Surface(
                                    shape = RoundedCornerShape(18.dp),
                                    color = Color.White,
                                    shadowElevation = 2.dp
                                ) {
                                    Image(
                                        bitmap = qrBitmap.asImageBitmap(),
                                        contentDescription = stringResource(R.string.qr_code_desc),
                                        modifier = Modifier
                                            .padding(12.dp)
                                            .size(196.dp)
                                    )
                                }
                            }
                            Text(
                                text = stringResource(R.string.scan_qr_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = onCopyUrl,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("copy_url_button")
                                ) {
                                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Kopieren")
                                }
                                OutlinedButton(
                                    onClick = onRefreshNetwork,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("refresh_ip_button")
                                ) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("WLAN")
                                }
                            }
                            FilledTonalButton(
                                onClick = onOpenLocalBrowser,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("open_local_browser_button")
                            ) {
                                Icon(Icons.Rounded.Language, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.open_web_ui))
                            }
                        }
                    }
                } else if (serverStatus.isRunning) {
                    FilledTonalButton(
                        onClick = onOpenLocalBrowser,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("open_local_browser_compact")
                    ) {
                        Icon(Icons.Rounded.Language, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.open_web_ui))
                    }
                }
            }
        }
    }
}

@Composable
private fun LobbyHostCard(
    gameState: GameState,
    onSelectGameMode: (GameMode) -> Unit,
    onStartGame: () -> Unit,
    onRemovePlayer: (String) -> Unit
) {
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Spieler in der Lobby", style = MaterialTheme.typography.titleLarge)
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Text(
                        text = "${gameState.players.size} bereit",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                    )
                }
            }

            // Quick Mode Selector (Classic vs Battle)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = gameState.settings.gameMode == GameMode.CLASSIC,
                    onClick = { onSelectGameMode(GameMode.CLASSIC) },
                    label = { Text("🎲 Klassisch") },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("lobby_mode_classic")
                )
                FilterChip(
                    selected = gameState.settings.gameMode == GameMode.BATTLE,
                    onClick = { onSelectGameMode(GameMode.BATTLE) },
                    label = { Text("⚔️ Battle-Modus") },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("lobby_mode_battle")
                )
            }

            if (gameState.players.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.background,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text("Noch keine Mitspieler verbunden", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Lasst eure Freunde den QR-Code oben scannen – oder tippe auf „Im Browser mitspielen“, um direkt selbst beizutreten.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    gameState.players.forEach { player ->
                        PlayerLobbyRow(player = player, onRemove = { onRemovePlayer(player.id) })
                    }
                }
            }

            val timerLabel = if (gameState.settings.turnDurationSec > 0) {
                "${gameState.settings.turnDurationSec}s Zugzeit"
            } else "Ohne Zeitlimit"
            val modeLabel = if (gameState.settings.gameMode == GameMode.BATTLE) {
                "Battle (alle gleichzeitig)"
            } else "Klassisch"

            Text(
                text = "Modus: $modeLabel · Ziel ${gameState.settings.targetCards} Karten · $timerLabel · ${gameState.settings.snippetDurationSec}s Hörprobe",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Button(
                onClick = onStartGame,
                enabled = gameState.players.isNotEmpty(),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .testTag("start_game_button")
            ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.start_game), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun PlayerLobbyRow(player: PlayerState, onRemove: () -> Unit) {
    val badgeColor = remember(player.avatarColor) {
        runCatching { Color(android.graphics.Color.parseColor(player.avatarColor)) }.getOrDefault(PopCoral)
    }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.background,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(badgeColor),
                contentAlignment = Alignment.Center
            ) {
                Text(player.avatarEmoji, fontSize = 18.sp)
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = player.name,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = onRemove,
                modifier = Modifier.testTag("remove_player_${player.id}")
            ) {
                Icon(
                    Icons.Rounded.Close,
                    contentDescription = "${player.name} entfernen",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun HostCountdownTimelineCard(
    remainingMs: Long,
    totalMs: Long,
    running: Boolean
) {
    val progress = (remainingMs.toFloat() / totalMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
    val secs = ((remainingMs + 999L) / 1000L).coerceAtLeast(0L)
    val barColor by animateColorAsState(
        targetValue = when {
            !running -> MaterialTheme.colorScheme.outline
            secs <= 5 -> PopCoral
            secs <= 10 -> PopGold
            else -> PopBlue
        },
        label = "timerBarColor"
    )

    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.5.dp, barColor.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (running) "ZUG-ZEITACHSE (SYNCHRON FÜR ALLE)" else "TIMER WARTET AUF SONG…",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = if (running) "${secs} s" else "⏳ ${secs} s",
                    style = MaterialTheme.typography.titleLarge,
                    color = if (running) barColor else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            LinearProgressIndicator(
                progress = { progress },
                color = barColor,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(12.dp)
                    .clip(RoundedCornerShape(999.dp))
            )
        }
    }
}

@Composable
private fun ActiveMysteryAudioStage(
    gameState: GameState,
    audioState: AudioPlaybackState,
    onTogglePlayPause: () -> Unit,
    onReplaySnippet: () -> Unit,
    onSkipSong: () -> Unit,
    onReturnToLobby: () -> Unit
) {
    val activePlayer = gameState.activePlayer
    val infiniteTransition = rememberInfiniteTransition(label = "vinylSpin")
    val spinAngle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 5500, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "angle"
    )

    Card(
        shape = RoundedCornerShape(26.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.5.dp, PopCoral.copy(alpha = 0.35f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 3.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            val isBattle = gameState.settings.gameMode == GameMode.BATTLE
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Text(
                        text = if (isBattle) {
                            "⚔️ BATTLE · RUNDE ${gameState.roundNumber}"
                        } else {
                            "RUNDE ${gameState.roundNumber} · ${activePlayer?.avatarEmoji ?: "🎧"} ${activePlayer?.name ?: ""} IST DRAN"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                    )
                }
                if (isBattle) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0xFFDDF7EC),
                        border = BorderStroke(1.dp, PopEmerald)
                    ) {
                        Text(
                            text = "Eingeloggt: ${gameState.battleSubmissions.size}/${gameState.players.size}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color(0xFF047857),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                } else if (gameState.isFinalRound) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0xFFFFF3D6),
                        border = BorderStroke(1.dp, PopGold)
                    ) {
                        Text(
                            text = "FINALE RUNDE",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color(0xFF92400E),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
            }

            if (!gameState.statusBanner.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
                ) {
                    Text(
                        text = gameState.statusBanner,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }

            // Spoiler-Free Mystery Vinyl Graphic
            Box(
                modifier = Modifier
                    .size(132.dp)
                    .rotate(if (audioState.status == AudioStatus.PLAYING) spinAngle else 0f)
                    .clip(CircleShape)
                    .background(
                        Brush.sweepGradient(
                            colors = listOf(PopInkPrimary, Color(0xFF312E81), PopCoral, Color(0xFF8B5CF6), PopInkPrimary)
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(CircleShape)
                        .background(Color.White),
                    contentAlignment = Alignment.Center
                ) {
                    if (audioState.status == AudioStatus.LOADING) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(28.dp),
                            strokeWidth = 3.dp,
                            color = PopCoral
                        )
                    } else {
                        Text(
                            text = "?",
                            style = MaterialTheme.typography.headlineLarge,
                            color = PopInkPrimary
                        )
                    }
                }
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "Geheimer Song läuft am Host",
                    style = MaterialTheme.typography.titleLarge
                )
                Text(
                    text = when (audioState.status) {
                        AudioStatus.LOADING -> "Lade 30-Sekunden-Ausschnitt…"
                        AudioStatus.PLAYING -> if (isBattle) {
                            "Spoilerfrei · Alle sortieren gleichzeitig ein (${gameState.battleSubmissions.size}/${gameState.players.size} eingeloggt)"
                        } else {
                            "Spoilerfrei · ${activePlayer?.name ?: "Spieler"} ordnet im Browser ein"
                        }
                        AudioStatus.PAUSED -> "Ausschnitt pausiert"
                        AudioStatus.FINISHED -> "Ausschnitt beendet – tippe auf Nochmal zum Wiederholen"
                        AudioStatus.ERROR -> audioState.errorMessage ?: "Hörprobe nicht verfügbar"
                        AudioStatus.IDLE -> "Bereit zum Abspielen"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (audioState.status == AudioStatus.ERROR) PopCoral else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Audio Snippet Progress
            val audioProgress = (audioState.positionMs.toFloat() / audioState.durationMs.coerceAtLeast(1L).toFloat())
                .coerceIn(0f, 1f)
            LinearProgressIndicator(
                progress = { audioProgress },
                color = PopCoral,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(999.dp))
            )

            // Playback Controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onTogglePlayPause,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .weight(1.3f)
                        .height(52.dp)
                        .testTag("host_play_pause_button")
                ) {
                    Icon(
                        imageVector = if (audioState.status == AudioStatus.PLAYING) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = null
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(if (audioState.status == AudioStatus.PLAYING) "Pause" else "Abspielen")
                }

                FilledTonalButton(
                    onClick = onReplaySnippet,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp)
                        .testTag("host_replay_button")
                ) {
                    Icon(Icons.Rounded.Replay, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Nochmal")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onSkipSong,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("host_skip_song_button")
                ) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Anderen Song")
                }
                OutlinedButton(
                    onClick = onReturnToLobby,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("host_back_lobby_button")
                ) {
                    Text("Beenden")
                }
            }
        }
    }
}

@Composable
private fun HostRevealStageCard(
    gameState: GameState,
    nextTurnPreview: NextTurnPreview?,
    onSelectGameMode: (GameMode) -> Unit,
    onToggleTitleBonus: () -> Unit,
    onToggleArtistBonus: () -> Unit,
    onNextTurn: () -> Unit,
    onReplaySnippet: () -> Unit
) {
    val battleReveal = gameState.battleReveal
    if (battleReveal != null) {
        HostBattleRevealCard(
            battleReveal = battleReveal,
            roundNumber = gameState.roundNumber,
            currentMode = gameState.settings.gameMode,
            nextTurnPreview = nextTurnPreview,
            onSelectGameMode = onSelectGameMode,
            onNextTurn = onNextTurn,
            onReplaySnippet = onReplaySnippet
        )
        return
    }
    val reveal = gameState.reveal ?: return
    val eraColor = eraColorForYear(reveal.song.year)

    Card(
        shape = RoundedCornerShape(26.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.5.dp, eraColor.copy(alpha = 0.5f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 3.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (reveal.correctPlacement) Color(0xFFDDF7EC) else Color(0xFFFFE5EA)
                ) {
                    Text(
                        text = when {
                            reveal.correctPlacement -> "RICHTIG EINGEREIHT!"
                            reveal.timedOut -> "ZEIT ABGELAUFEN!"
                            else -> "KNAPP DANEBEN!"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        color = if (reveal.correctPlacement) Color(0xFF047857) else Color(0xFFC9184A),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
                IconButton(
                    onClick = onReplaySnippet,
                    modifier = Modifier.testTag("reveal_replay_button")
                ) {
                    Icon(Icons.Rounded.Replay, contentDescription = "Ausschnitt nochmal anhören")
                }
            }

            // Colorful Revealed Era Card
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = eraColor,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = Color.White.copy(alpha = 0.24f)
                        ) {
                            Text(
                                text = reveal.song.eraLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                        Text(
                            text = if (reveal.correctPlacement) "${reveal.playerName} behält die Karte" else "Karte abgelegt",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White.copy(alpha = 0.9f)
                        )
                    }
                    Text(
                        text = reveal.song.year.toString(),
                        style = MaterialTheme.typography.displayLarge,
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(
                        text = reveal.song.title,
                        style = MaterialTheme.typography.headlineSmall,
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = reveal.song.artist,
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White.copy(alpha = 0.92f)
                    )
                }
            }

            // Host Bonus Point Controls
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.background,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Rounded.Star, contentDescription = null, tint = PopGold, modifier = Modifier.size(20.dp))
                            Text("Extrapunkte (${reveal.playerName})", style = MaterialTheme.typography.titleSmall)
                        }
                        Text(
                            text = "+${reveal.bonusPointsEarned} Pkt.",
                            style = MaterialTheme.typography.titleSmall,
                            color = Color(0xFFB45309)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        BonusConfirmButton(
                            label = "Titel (+1)",
                            checked = reveal.titleBonusAwarded,
                            onClick = onToggleTitleBonus,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("host_bonus_title_button")
                        )
                        BonusConfirmButton(
                            label = "Interpret (+1)",
                            checked = reveal.artistBonusAwarded,
                            onClick = onToggleArtistBonus,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("host_bonus_artist_button")
                        )
                    }
                    if (reveal.titleBonusAwarded && reveal.artistBonusAwarded) {
                        Text(
                            text = "Perfekt-Bonus aktiv: Beides richtig = +3 Extrapunkte!",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color(0xFFB45309)
                        )
                    }
                }
            }

            if (nextTurnPreview != null) {
                HostNextUpBanner(preview = nextTurnPreview)
                if (!nextTurnPreview.gameEndsNext) {
                    QuickModeSwitcherRow(
                        selectedMode = gameState.settings.gameMode,
                        onSelectGameMode = onSelectGameMode,
                        label = "Nächste Runde als:",
                        testTagPrefix = "reveal_mode"
                    )
                }
            }

            Button(
                onClick = onNextTurn,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .testTag("host_next_turn_button")
            ) {
                val btnText = when {
                    nextTurnPreview?.gameEndsNext == true -> "Zur Siegerehrung"
                    gameState.settings.gameMode == GameMode.BATTLE -> "Nächste Runde (Battle)"
                    else -> stringResource(R.string.next_turn)
                }
                Text(btnText, style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.width(8.dp))
                Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null)
            }
        }
    }
}

@Composable
private fun HostBattleRevealCard(
    battleReveal: BattleRevealResult,
    roundNumber: Int,
    currentMode: GameMode,
    nextTurnPreview: NextTurnPreview?,
    onSelectGameMode: (GameMode) -> Unit,
    onNextTurn: () -> Unit,
    onReplaySnippet: () -> Unit
) {
    val eraColor = eraColorForYear(battleReveal.song.year)
    val correctCount = battleReveal.outcomes.count { it.correctPlacement }
    val totalCount = battleReveal.outcomes.size

    Card(
        shape = RoundedCornerShape(26.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.5.dp, eraColor.copy(alpha = 0.5f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 3.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (correctCount > 0) Color(0xFFDDF7EC) else Color(0xFFFFE5EA)
                ) {
                    Text(
                        text = "⚔️ BATTLE RUNDE $roundNumber · $correctCount/$totalCount RICHTIG",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (correctCount > 0) Color(0xFF047857) else Color(0xFFC9184A),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
                IconButton(
                    onClick = onReplaySnippet,
                    modifier = Modifier.testTag("reveal_replay_button")
                ) {
                    Icon(Icons.Rounded.Replay, contentDescription = "Ausschnitt nochmal anhören")
                }
            }

            Surface(
                shape = RoundedCornerShape(22.dp),
                color = eraColor,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color.White.copy(alpha = 0.24f)
                    ) {
                        Text(
                            text = battleReveal.song.eraLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                    Text(
                        text = battleReveal.song.year.toString(),
                        style = MaterialTheme.typography.displayLarge,
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(
                        text = battleReveal.song.title,
                        style = MaterialTheme.typography.headlineSmall,
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = battleReveal.song.artist,
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White.copy(alpha = 0.92f)
                    )
                }
            }

            // Battle Round Outcomes List
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.background,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Runden-Ergebnis & Speed-Bonus", style = MaterialTheme.typography.titleSmall)
                    battleReveal.outcomes.forEach { o ->
                        val secText = o.elapsedMs?.let {
                            String.format(java.util.Locale.GERMAN, "%.1f s", it / 1000.0)
                        } ?: "Zeit um"
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (o.correctPlacement) Color(0xFFDDF7EC) else Color(0xFFF1F5F9)
                                )
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = if (o.correctPlacement) "✓" else "✕",
                                    fontWeight = FontWeight.ExtraBold,
                                    color = if (o.correctPlacement) Color(0xFF047857) else Color(0xFFC9184A)
                                )
                                Text(
                                    text = "${o.avatarEmoji} ${o.playerName}",
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = secText,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (o.bonusPointsEarned > 0) {
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = Color(0xFFFFF3D6)
                                    ) {
                                        Text(
                                            text = "+${o.bonusPointsEarned} ⭐",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = Color(0xFF92400E),
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (nextTurnPreview != null) {
                HostNextUpBanner(preview = nextTurnPreview)
                if (!nextTurnPreview.gameEndsNext) {
                    QuickModeSwitcherRow(
                        selectedMode = currentMode,
                        onSelectGameMode = onSelectGameMode,
                        label = "Nächste Runde als:",
                        testTagPrefix = "battle_reveal_mode"
                    )
                }
            }

            Button(
                onClick = onNextTurn,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .testTag("host_next_turn_button")
            ) {
                val btnText = when {
                    nextTurnPreview?.gameEndsNext == true -> "Zur Siegerehrung"
                    currentMode == GameMode.CLASSIC -> "Nächster Zug (Klassisch)"
                    else -> "Nächste Runde"
                }
                Text(btnText, style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.width(8.dp))
                Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null)
            }
        }
    }
}

@Composable
private fun HostNextUpBanner(preview: NextTurnPreview) {
    val bgColor = when {
        preview.gameEndsNext -> Color(0xFFFFF3D6)
        preview.nextGameMode == GameMode.BATTLE -> Color(0xFFF3E8FF)
        else -> Color(0xFFE0F2FE)
    }
    val textColor = when {
        preview.gameEndsNext -> Color(0xFF92400E)
        preview.nextGameMode == GameMode.BATTLE -> Color(0xFF6D28D9)
        else -> Color(0xFF0369A1)
    }
    val label = when {
        preview.gameEndsNext -> "🏆 Danach: Siegerehrung!"
        preview.nextGameMode == GameMode.BATTLE -> "⚔️ Nächste Runde: Alle gleichzeitig (Battle)"
        preview.nextPlayer != null -> "⚡ Als Nächstes dran: ${preview.nextPlayer.avatarEmoji} ${preview.nextPlayer.name}"
        else -> "Nächster Zug bereit"
    }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = bgColor,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = textColor,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
        )
    }
}

@Composable
private fun QuickModeSwitcherRow(
    selectedMode: GameMode,
    onSelectGameMode: (GameMode) -> Unit,
    label: String,
    testTagPrefix: String
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = selectedMode == GameMode.CLASSIC,
                onClick = { onSelectGameMode(GameMode.CLASSIC) },
                label = { Text("🎲 Klassisch") },
                modifier = Modifier
                    .weight(1f)
                    .testTag("${testTagPrefix}_classic")
            )
            FilterChip(
                selected = selectedMode == GameMode.BATTLE,
                onClick = { onSelectGameMode(GameMode.BATTLE) },
                label = { Text("⚔️ Battle") },
                modifier = Modifier
                    .weight(1f)
                    .testTag("${testTagPrefix}_battle")
            )
        }
    }
}

@Composable
private fun BonusConfirmButton(
    label: String,
    checked: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bg = if (checked) Color(0xFFFFF3D6) else MaterialTheme.colorScheme.surface
    val borderColor = if (checked) PopGold else MaterialTheme.colorScheme.outline
    OutlinedButton(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = bg,
            contentColor = if (checked) Color(0xFF92400E) else PopInkPrimary
        ),
        border = BorderStroke(1.5.dp, borderColor),
        modifier = modifier.height(50.dp)
    ) {
        if (checked) {
            Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = PopGold, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun HostVictoryCard(
    gameState: GameState,
    onSelectGameMode: (GameMode) -> Unit,
    onReturnToLobby: () -> Unit,
    onStartNewRound: () -> Unit
) {
    val sorted = remember(gameState.players) {
        gameState.players.sortedWith(
            compareByDescending<PlayerState> { it.timeline.size }
                .thenByDescending { it.bonusPoints }
        )
    }
    Card(
        shape = RoundedCornerShape(26.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(2.dp, PopGold),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                Icons.Rounded.EmojiEvents,
                contentDescription = null,
                tint = PopGold,
                modifier = Modifier.size(56.dp)
            )
            Text("Spiel beendet!", style = MaterialTheme.typography.headlineMedium)
            if (gameState.wonByTieBreaker) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = Color(0xFFFFF3D6),
                    border = BorderStroke(1.dp, PopGold)
                ) {
                    Text(
                        text = "⭐ Entscheidung über Extrapunkte!",
                        style = MaterialTheme.typography.labelLarge,
                        color = Color(0xFF92400E),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                    )
                }
            }
            sorted.forEachIndexed { idx, p ->
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (idx == 0) Color(0xFFFFF9E6) else MaterialTheme.colorScheme.background,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("${idx + 1}.", style = MaterialTheme.typography.titleMedium)
                            Text("${p.avatarEmoji} ${p.name}", style = MaterialTheme.typography.titleMedium)
                        }
                        Text(
                            "${p.timeline.size} Karten · ⭐ ${p.bonusPoints}",
                            style = MaterialTheme.typography.labelLarge,
                            color = PopInkPrimary
                        )
                    }
                }
            }
            QuickModeSwitcherRow(
                selectedMode = gameState.settings.gameMode,
                onSelectGameMode = onSelectGameMode,
                label = "Modus für nächste Partie:",
                testTagPrefix = "victory_mode"
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onReturnToLobby,
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp)
                        .testTag("victory_lobby_button")
                ) {
                    Text("Zur Lobby")
                }
                Button(
                    onClick = onStartNewRound,
                    modifier = Modifier
                        .weight(1.3f)
                        .height(50.dp)
                        .testTag("victory_new_round_button")
                ) {
                    val modeTag = if (gameState.settings.gameMode == GameMode.BATTLE) "Battle" else "Klassisch"
                    Text("Neu ($modeTag)")
                }
            }
        }
    }
}

@Composable
private fun LiveStandingsCard(gameState: GameState) {
    val sorted = remember(gameState.players) {
        gameState.players.sortedWith(
            compareByDescending<PlayerState> { it.timeline.size }
                .thenByDescending { it.bonusPoints }
        )
    }
    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Live-Zwischenstand", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Ziel: ${gameState.settings.targetCards} Karten",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            val isBattle = gameState.settings.gameMode == GameMode.BATTLE
            sorted.forEachIndexed { idx, p ->
                val isActive = !isBattle && p.id == gameState.activePlayer?.id
                val battleLocked = isBattle && gameState.phase == GamePhase.TURN_ACTIVE && p.id in gameState.battleSubmissions
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            when {
                                battleLocked -> Color(0xFFDDF7EC)
                                isActive -> Color(0xFFFFF3F6)
                                else -> MaterialTheme.colorScheme.background
                            }
                        )
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("${idx + 1}.", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("${p.avatarEmoji} ${p.name}", style = MaterialTheme.typography.titleSmall)
                        if (battleLocked) {
                            Icon(Icons.Rounded.CheckCircle, contentDescription = "Eingeloggt", tint = PopEmerald, modifier = Modifier.size(16.dp))
                        } else if (isActive) {
                            Icon(Icons.Rounded.MusicNote, contentDescription = "Am Zug", tint = PopCoral, modifier = Modifier.size(16.dp))
                        }
                    }
                    Text(
                        "${p.timeline.size} K. · ⭐ ${p.bonusPoints}",
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }
    }
}
