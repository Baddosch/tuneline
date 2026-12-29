package com.example.model

import com.example.ui.theme.eraHexForYear
import com.example.ui.theme.eraLabelForYear

enum class DeckSource {
    BUILT_IN,
    YOUTUBE_MUSIC,
    SPOTIFY,
    DEEZER,
    APPLE_MUSIC,
    CSV_TEXT;

    val isCustom: Boolean get() = this != BUILT_IN
}

data class Song(
    val id: String,
    val title: String,
    val artist: String,
    val year: Int,
    val youtubeVideoId: String? = null,
    val previewUrl: String? = null,
    val artworkUrl: String? = null,
    val deezerTrackId: Long? = null,
    val itunesTrackId: Long? = null
) {
    val decade: Int get() = (year / 10) * 10
    val eraHex: String get() = eraHexForYear(year)
    val eraLabel: String get() = eraLabelForYear(year)
}

data class PlaylistDeck(
    val id: String,
    val name: String,
    val subtitle: String,
    val accentHex: String,
    val badgeIcon: String,
    val source: DeckSource,
    val sourceUrl: String? = null,
    val songs: List<Song>
) {
    val minYear: Int get() = songs.minOfOrNull { it.year } ?: 1939
    val maxYear: Int get() = songs.maxOfOrNull { it.year } ?: 2026
}

enum class GamePhase {
    LOBBY,
    TURN_ACTIVE,
    TURN_REVEALED,
    GAME_OVER
}

enum class GameMode {
    CLASSIC,
    BATTLE
}

data class PlayerState(
    val id: String,
    val name: String,
    val avatarColor: String,
    val avatarEmoji: String,
    val timeline: List<Song> = emptyList(),
    val missedCards: List<Song> = emptyList(),
    val bonusPoints: Int = 0,
    val correctPlacements: Int = 0,
    val connected: Boolean = true
)

data class BattleSubmission(
    val playerId: String,
    val slotIndex: Int,
    val elapsedMs: Long
)

data class BattlePlayerOutcome(
    val playerId: String,
    val playerName: String,
    val avatarEmoji: String,
    val avatarColor: String,
    val placedSlotIndex: Int?,
    val correctPlacement: Boolean,
    val timedOut: Boolean,
    val elapsedMs: Long?,
    val speedRank: Int?,
    val bonusPointsEarned: Int
)

data class BattleRevealResult(
    val song: Song,
    val outcomes: List<BattlePlayerOutcome>
)

data class RevealResult(
    val song: Song,
    val playerId: String,
    val playerName: String,
    val placedSlotIndex: Int?,
    val correctPlacement: Boolean,
    val timedOut: Boolean,
    val titleBonusAwarded: Boolean = false,
    val artistBonusAwarded: Boolean = false,
    val insertedAtIndex: Int? = null
) {
    val bonusPointsEarned: Int
        get() = (if (titleBonusAwarded) 1 else 0) +
            (if (artistBonusAwarded) 1 else 0) +
            (if (titleBonusAwarded && artistBonusAwarded) 1 else 0)
}

data class GameSettings(
    val gameMode: GameMode = GameMode.CLASSIC,
    val targetCards: Int = 10,
    val turnDurationSec: Int = 45, // 0 = no limit
    val snippetDurationSec: Int = 30,
    val allowActivePlayerBonusCheck: Boolean = true,
    val selectedDecades: Set<Int> = emptySet(), // empty = all decades
    val serverPort: Int = 8080,
    val keepScreenOn: Boolean = true,
    val autoPlayOnTurnStart: Boolean = true
)

data class TurnTimerState(
    val enabled: Boolean = false,
    val totalMs: Long = 0L,
    val remainingMs: Long = 0L,
    val running: Boolean = false
)

enum class AudioStatus {
    IDLE,
    LOADING,
    PLAYING,
    PAUSED,
    FINISHED,
    ERROR
}

enum class AudioEngine {
    ITUNES_PREVIEW,
    YOUTUBE_EMBED
}

data class AudioPlaybackState(
    val status: AudioStatus = AudioStatus.IDLE,
    val songId: String? = null,
    val positionMs: Long = 0L,
    val durationMs: Long = 30_000L,
    val engine: AudioEngine = AudioEngine.ITUNES_PREVIEW,
    val fallbackYoutubeId: String? = null,
    val errorMessage: String? = null
)

data class GameState(
    val phase: GamePhase = GamePhase.LOBBY,
    val activeDeckId: String = "deck_alltime",
    val activeDeckName: String = "All-Time Kult-Hits (1939–2026)",
    val totalSongsInDeck: Int = 300,
    val remainingSongsInDeck: Int = 300,
    val players: List<PlayerState> = emptyList(),
    val activePlayerIndex: Int = 0,
    val roundNumber: Int = 1,
    val currentMysterySong: Song? = null,
    val pendingSlotIndex: Int? = null,
    val reveal: RevealResult? = null,
    val battleSubmissions: Map<String, BattleSubmission> = emptyMap(),
    val battleReveal: BattleRevealResult? = null,
    val timer: TurnTimerState = TurnTimerState(),
    val settings: GameSettings = GameSettings(),
    val winnerIds: List<String> = emptyList(),
    val wonByTieBreaker: Boolean = false,
    val statusBanner: String? = null,
    val stateVersion: Long = 1L
) {
    val activePlayer: PlayerState?
        get() = players.getOrNull(activePlayerIndex)

    val isFinalRound: Boolean
        get() = settings.gameMode == GameMode.CLASSIC &&
            phase != GamePhase.LOBBY &&
            phase != GamePhase.GAME_OVER &&
            players.any { it.timeline.size >= settings.targetCards }
}

data class ImportProgress(
    val isImporting: Boolean = false,
    val stage: String = "",
    val processed: Int = 0,
    val total: Int = 0,
    val errorMessage: String? = null,
    val lastImportedDeckName: String? = null,
    val infoNote: String? = null
)
