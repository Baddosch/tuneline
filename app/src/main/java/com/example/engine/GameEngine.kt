package com.example.engine

import com.example.model.AudioPlaybackState
import com.example.model.BattlePlayerOutcome
import com.example.model.BattleRevealResult
import com.example.model.BattleSubmission
import com.example.model.GameMode
import com.example.model.GamePhase
import com.example.model.GameSettings
import com.example.model.GameState
import com.example.model.PlayerState
import com.example.model.PlaylistDeck
import com.example.model.RevealResult
import com.example.model.Song
import com.example.model.TurnTimerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class NextTurnPreview(
    val gameEndsNext: Boolean,
    val nextGameMode: GameMode,
    val nextPlayer: PlayerState?
)

class GameEngine(
    private val scope: CoroutineScope,
    private val onTurnSongChanged: (Song?, Boolean) -> Unit,
    private val onStateChanged: () -> Unit,
    private val clockNowMs: () -> Long = { System.currentTimeMillis() },
    private val onSettingsChanged: (GameSettings) -> Unit = {}
) {
    private val lock = Any()
    private val _state = MutableStateFlow(GameState())
    val state: StateFlow<GameState> = _state.asStateFlow()

    private var drawPile: MutableList<Song> = mutableListOf()
    private var activeDeck: PlaylistDeck? = null
    private var timerJob: Job? = null
    private var turnDeadlineMs: Long = 0L
    private var turnStartedAtMs: Long = 0L
    private var turnAudioStartedAtMs: Long = 0L

    private val defaultColors = listOf(
        "#FF4D6D", "#3A86FF", "#10B981", "#F59E0B",
        "#8B5CF6", "#EC4899", "#0EA5E9", "#F97316"
    )
    private val defaultEmojis = listOf("🎧", "🎸", "🎤", "🎹", "🥁", "🎺", "💿", "⭐")

    fun setActiveDeck(deck: PlaylistDeck) {
        synchronized(lock) {
            activeDeck = deck
            val filtered = filterSongsByDecades(deck.songs, _state.value.settings.selectedDecades)
            updateStateLocked {
                it.copy(
                    activeDeckId = deck.id,
                    activeDeckName = deck.name,
                    totalSongsInDeck = filtered.size,
                    remainingSongsInDeck = if (it.phase == GamePhase.LOBBY) filtered.size else it.remainingSongsInDeck
                )
            }
        }
    }

    fun updateSettings(newSettings: GameSettings) {
        synchronized(lock) {
            val filteredCount = activeDeck?.let { filterSongsByDecades(it.songs, newSettings.selectedDecades).size }
                ?: _state.value.totalSongsInDeck
            updateStateLocked {
                it.copy(
                    settings = newSettings,
                    totalSongsInDeck = filteredCount,
                    remainingSongsInDeck = if (it.phase == GamePhase.LOBBY) filteredCount else it.remainingSongsInDeck
                )
            }
        }
    }

    /**
     * Quick 1-tap mode switch between CLASSIC and BATTLE.
     * Allowed in LOBBY, GAME_OVER, and between rounds during TURN_REVEALED.
     */
    fun setGameMode(mode: GameMode, requesterPlayerId: String? = null): Result<Unit> {
        var persistedSettings: GameSettings? = null
        synchronized(lock) {
            val current = _state.value
            if (current.phase == GamePhase.TURN_ACTIVE) {
                return Result.failure(IllegalStateException("Während eines laufenden Zugs kann der Modus nicht gewechselt werden."))
            }
            if (current.phase == GamePhase.TURN_REVEALED && requesterPlayerId != null && !current.settings.allowActivePlayerBonusCheck) {
                return Result.failure(IllegalStateException("Nur der Host kann den Modus zwischen den Runden wechseln."))
            }
            if (current.settings.gameMode == mode) {
                return Result.success(Unit)
            }
            val updated = current.settings.copy(gameMode = mode)
            persistedSettings = updated
            updateStateLocked { it.copy(settings = updated) }
        }
        persistedSettings?.let { onSettingsChanged(it) }
        return Result.success(Unit)
    }

    fun restartGame(): Result<Unit> {
        val phase = _state.value.phase
        if (phase != GamePhase.GAME_OVER && phase != GamePhase.LOBBY) {
            return Result.failure(IllegalStateException("Neustart nur in der Lobby oder nach Spielende möglich."))
        }
        return startGame()
    }

    fun joinPlayer(
        rawName: String,
        avatarColor: String?,
        avatarEmoji: String?,
        existingPlayerId: String? = null
    ): PlayerState {
        synchronized(lock) {
            val cleanName = rawName.trim().take(24).ifBlank { "Spieler ${_state.value.players.size + 1}" }
            val current = _state.value

            // Reconnect existing player if ID matches
            if (!existingPlayerId.isNullOrBlank()) {
                val existing = current.players.find { it.id == existingPlayerId }
                if (existing != null) {
                    val updated = existing.copy(
                        name = cleanName,
                        avatarColor = avatarColor?.ifBlank { null } ?: existing.avatarColor,
                        avatarEmoji = avatarEmoji?.ifBlank { null } ?: existing.avatarEmoji,
                        connected = true
                    )
                    updateStateLocked { st ->
                        st.copy(players = st.players.map { if (it.id == existing.id) updated else it })
                    }
                    return updated
                }
            }

            // Reconnect by case-insensitive name if already in lobby/game
            val byName = current.players.find { it.name.equals(cleanName, ignoreCase = true) }
            if (byName != null) {
                val updated = byName.copy(connected = true)
                updateStateLocked { st ->
                    st.copy(players = st.players.map { if (it.id == byName.id) updated else it })
                }
                return updated
            }

            val index = current.players.size
            val starterTimeline = if (current.phase != GamePhase.LOBBY && drawPile.isNotEmpty()) {
                listOf(drawPile.removeAt(0))
            } else {
                emptyList()
            }

            val newPlayer = PlayerState(
                id = "p_${UUID.randomUUID().toString().take(8)}",
                name = cleanName,
                avatarColor = avatarColor?.takeIf { it.startsWith("#") } ?: defaultColors[index % defaultColors.size],
                avatarEmoji = avatarEmoji?.takeIf { it.isNotBlank() } ?: defaultEmojis[index % defaultEmojis.size],
                timeline = starterTimeline,
                connected = true
            )

            updateStateLocked { st ->
                st.copy(
                    players = st.players + newPlayer,
                    remainingSongsInDeck = if (st.phase == GamePhase.LOBBY) st.remainingSongsInDeck else drawPile.size
                )
            }
            return newPlayer
        }
    }

    fun removePlayer(playerId: String) {
        synchronized(lock) {
            val current = _state.value
            val idx = current.players.indexOfFirst { it.id == playerId }
            if (idx < 0) return
            val remaining = current.players.filterNot { it.id == playerId }
            val remainingSubmissions = current.battleSubmissions - playerId
            if (remaining.isEmpty()) {
                timerJob?.cancel()
                updateStateLocked {
                    it.copy(
                        phase = GamePhase.LOBBY,
                        players = emptyList(),
                        activePlayerIndex = 0,
                        currentMysterySong = null,
                        pendingSlotIndex = null,
                        reveal = null,
                        battleSubmissions = emptyMap(),
                        battleReveal = null,
                        timer = TurnTimerState(),
                        winnerIds = emptyList(),
                        wonByTieBreaker = false,
                        statusBanner = null
                    )
                }
                onTurnSongChanged(null, false)
                return
            }

            val newActiveIdx = when {
                idx < current.activePlayerIndex -> current.activePlayerIndex - 1
                idx == current.activePlayerIndex -> current.activePlayerIndex % remaining.size
                else -> current.activePlayerIndex
            }
            updateStateLocked {
                it.copy(
                    players = remaining,
                    activePlayerIndex = newActiveIdx.coerceIn(0, remaining.lastIndex),
                    battleSubmissions = remainingSubmissions
                )
            }

            // If in Battle mode and all remaining players have now submitted, reveal immediately
            val updated = _state.value
            if (updated.settings.gameMode == GameMode.BATTLE &&
                updated.phase == GamePhase.TURN_ACTIVE &&
                remaining.all { it.id in updated.battleSubmissions }
            ) {
                timerJob?.cancel()
                resolveBattleRoundLocked(updated.battleSubmissions, timedOutMissing = false)
            }
        }
    }

    fun startGame(): Result<Unit> {
        val songToPlay: Song?
        val autoPlay: Boolean
        synchronized(lock) {
            val current = _state.value
            val deck = activeDeck
                ?: return Result.failure(IllegalStateException("Keine Playlist ausgewählt."))
            if (current.players.isEmpty()) {
                return Result.failure(IllegalStateException("Mindestens 1 Spieler muss in der Lobby sein."))
            }

            val isBattle = current.settings.gameMode == GameMode.BATTLE
            val pool = filterSongsByDecades(deck.songs, current.settings.selectedDecades).shuffled().toMutableList()
            val neededMinimum = if (isBattle) 2 else current.players.size + 1
            if (pool.size < neededMinimum) {
                return Result.failure(
                    IllegalStateException("Zu wenige Songs im aktiven Filter (${pool.size}). Bitte mehr Jahrzehnte aktivieren.")
                )
            }

            val orderedPlayers: List<PlayerState>
            val bannerText: String
            val totalPoolCount: Int

            if (isBattle) {
                // Battle mode: every player starts with the exact same starter card
                val sharedStarter = pool.removeAt(0)
                orderedPlayers = current.players.map { player ->
                    player.copy(
                        timeline = listOf(sharedStarter),
                        missedCards = emptyList(),
                        bonusPoints = 0,
                        correctPlacements = 0
                    )
                }
                bannerText = "Battle-Modus! Alle starten mit ${sharedStarter.year} – sortiert gleichzeitig ein!"
                totalPoolCount = pool.size + 1
            } else {
                // Classic mode: deal 1 individual starter card to each player
                val initializedPlayers = current.players.map { player ->
                    val starterCard = pool.removeAt(0)
                    player.copy(
                        timeline = listOf(starterCard),
                        missedCards = emptyList(),
                        bonusPoints = 0,
                        correctPlacements = 0
                    )
                }

                // Earliest starter card year begins (random tie-break if tied)
                val earliestYear = initializedPlayers.minOf { it.timeline.first().year }
                val earliestCandidates = initializedPlayers.indices.filter {
                    initializedPlayers[it].timeline.first().year == earliestYear
                }
                val startIndex = earliestCandidates.random()
                orderedPlayers = initializedPlayers.drop(startIndex) + initializedPlayers.take(startIndex)
                val startingPlayer = orderedPlayers.first()
                bannerText = "${startingPlayer.name} beginnt – früheste Startkarte ($earliestYear)!"
                totalPoolCount = pool.size + orderedPlayers.size
            }

            val firstMystery = pool.removeAt(0)
            drawPile = pool

            timerJob?.cancel()
            turnStartedAtMs = clockNowMs()
            turnAudioStartedAtMs = 0L

            val turnSec = current.settings.turnDurationSec
            val timerState = if (turnSec > 0) {
                TurnTimerState(
                    enabled = true,
                    totalMs = turnSec * 1000L,
                    remainingMs = turnSec * 1000L,
                    running = false
                )
            } else {
                TurnTimerState(enabled = false)
            }

            updateStateLocked {
                it.copy(
                    phase = GamePhase.TURN_ACTIVE,
                    players = orderedPlayers,
                    activePlayerIndex = 0,
                    roundNumber = 1,
                    currentMysterySong = firstMystery,
                    pendingSlotIndex = null,
                    reveal = null,
                    battleSubmissions = emptyMap(),
                    battleReveal = null,
                    remainingSongsInDeck = drawPile.size,
                    totalSongsInDeck = totalPoolCount,
                    timer = timerState,
                    winnerIds = emptyList(),
                    wonByTieBreaker = false,
                    statusBanner = bannerText
                )
            }

            songToPlay = firstMystery
            autoPlay = current.settings.autoPlayOnTurnStart
        }
        onTurnSongChanged(songToPlay, autoPlay)
        return Result.success(Unit)
    }

    /**
     * Marks exact audio playback start (for Battle reaction time measurement) and starts
     * the turn countdown once the host confirms audio playback has actually begun.
     */
    fun onAudioStartedPlaying(songId: String?) {
        synchronized(lock) {
            val current = _state.value
            if (current.phase != GamePhase.TURN_ACTIVE) return
            if (songId == null || current.currentMysterySong?.id != songId) return

            if (turnAudioStartedAtMs == 0L) {
                turnAudioStartedAtMs = clockNowMs()
            }

            if (!current.timer.enabled || current.timer.running) return

            val durationToRun = current.timer.remainingMs.coerceAtLeast(1000L)
            updateStateLocked {
                it.copy(timer = it.timer.copy(running = true))
            }
            startTurnTimerLocked(durationToRun)
        }
    }

    fun previewSlot(playerId: String, slotIndex: Int?) {
        synchronized(lock) {
            val current = _state.value
            if (current.phase != GamePhase.TURN_ACTIVE) return
            if (current.settings.gameMode == GameMode.BATTLE) return
            val active = current.activePlayer ?: return
            if (active.id != playerId) return
            val clamped = slotIndex?.coerceIn(0, active.timeline.size)
            if (clamped == current.pendingSlotIndex) return
            updateStateLocked { it.copy(pendingSlotIndex = clamped) }
        }
    }

    fun placeCard(playerId: String, slotIndex: Int): Result<RevealResult?> {
        synchronized(lock) {
            val current = _state.value
            if (current.phase != GamePhase.TURN_ACTIVE) {
                return Result.failure(IllegalStateException("Aktuell kann keine Karte eingeordnet werden."))
            }
            val song = current.currentMysterySong
                ?: return Result.failure(IllegalStateException("Keine aktive Karte."))

            if (current.settings.gameMode == GameMode.BATTLE) {
                val player = current.players.find { it.id == playerId }
                    ?: return Result.failure(IllegalStateException("Spieler nicht gefunden."))
                val clamped = slotIndex.coerceIn(0, player.timeline.size)
                val refStart = if (turnAudioStartedAtMs > 0L) turnAudioStartedAtMs else turnStartedAtMs
                val elapsedMs = (clockNowMs() - refStart).coerceAtLeast(0L)
                // Repositioning while waiting for other players updates both the locked slot AND elapsedMs!
                val updatedSubs = current.battleSubmissions + (playerId to BattleSubmission(playerId, clamped, elapsedMs))

                if (updatedSubs.size >= current.players.size) {
                    timerJob?.cancel()
                    resolveBattleRoundLocked(updatedSubs, timedOutMissing = false)
                } else {
                    updateStateLocked {
                        it.copy(battleSubmissions = updatedSubs)
                    }
                }
                return Result.success(null)
            }

            val active = current.activePlayer
                ?: return Result.failure(IllegalStateException("Kein aktiver Spieler."))
            if (active.id != playerId) {
                return Result.failure(IllegalStateException("Nur ${active.name} darf diese Karte einordnen."))
            }

            timerJob?.cancel()
            val result = resolvePlacementLocked(active, song, slotIndex, timedOut = false)
            return Result.success(result)
        }
    }

    /**
     * Scaled speed bonus points for Battle Mode (awarded only to correct placements,
     * sorted fastest-first):
     * - 1 player: none
     * - 2 players: [+1]
     * - 3 players: [+2, +1]
     * - 4+ players: [+3, +2, +1] (capped at top 3)
     */
    fun computeBattleSpeedBonuses(playerCount: Int): List<Int> = when {
        playerCount <= 1 -> emptyList()
        playerCount == 2 -> listOf(1)
        playerCount == 3 -> listOf(2, 1)
        else -> listOf(3, 2, 1)
    }

    fun setBonusConfirmation(
        requesterPlayerId: String?,
        titleGuessed: Boolean,
        artistGuessed: Boolean
    ): Result<Unit> {
        synchronized(lock) {
            val current = _state.value
            if (current.phase != GamePhase.TURN_REVEALED) {
                return Result.failure(IllegalStateException("Extrapunkte können nur nach der Auflösung vergeben werden."))
            }
            val reveal = current.reveal ?: return Result.failure(IllegalStateException("Keine Auflösung aktiv."))

            // Permission check: Host (requesterPlayerId == null) is always allowed;
            // active player is allowed when allowActivePlayerBonusCheck is enabled.
            if (requesterPlayerId != null) {
                if (!current.settings.allowActivePlayerBonusCheck || requesterPlayerId != reveal.playerId) {
                    return Result.failure(IllegalStateException("Nur der Host oder der aktive Spieler darf Extrapunkte bestätigen."))
                }
            }

            val updatedReveal = reveal.copy(
                titleBonusAwarded = titleGuessed,
                artistBonusAwarded = artistGuessed
            )
            val delta = updatedReveal.bonusPointsEarned - reveal.bonusPointsEarned

            val updatedPlayers = current.players.map { p ->
                if (p.id == reveal.playerId) {
                    p.copy(bonusPoints = (p.bonusPoints + delta).coerceAtLeast(0))
                } else {
                    p
                }
            }

            updateStateLocked {
                it.copy(
                    players = updatedPlayers,
                    reveal = updatedReveal
                )
            }
            return Result.success(Unit)
        }
    }

    fun nextTurn(requesterPlayerId: String? = null): Result<Unit> {
        var nextSong: Song? = null
        var autoPlay = true
        synchronized(lock) {
            val current = _state.value
            if (current.phase != GamePhase.TURN_REVEALED) {
                return Result.failure(IllegalStateException("Aktuell ist kein Zug zur Übergabe bereit."))
            }

            val wasBattleTurn = current.battleReveal != null
            val nextIsBattle = current.settings.gameMode == GameMode.BATTLE
            if (wasBattleTurn) {
                if (requesterPlayerId != null && !current.settings.allowActivePlayerBonusCheck) {
                    return Result.failure(IllegalStateException("Nur der Host kann die nächste Runde starten."))
                }
            } else {
                val reveal = current.reveal
                if (requesterPlayerId != null && reveal != null) {
                    if (!current.settings.allowActivePlayerBonusCheck && requesterPlayerId != reveal.playerId) {
                        return Result.failure(IllegalStateException("Nur der Host kann den nächsten Zug starten."))
                    }
                }
            }

            val nextIdxClassic = (current.activePlayerIndex + 1) % current.players.size
            val roundCompleted = wasBattleTurn || nextIdxClassic == 0
            val targetReached = current.players.any { it.timeline.size >= current.settings.targetCards }

            if ((roundCompleted && targetReached) || drawPile.isEmpty()) {
                timerJob?.cancel()
                val sorted = sortLeaderboard(current.players)
                val top = sorted.firstOrNull()
                val playersAtTopCards = if (top != null) {
                    sorted.filter { it.timeline.size == top.timeline.size }
                } else emptyList()
                val winners = if (top != null) {
                    playersAtTopCards.filter { it.bonusPoints == top.bonusPoints }.map { it.id }
                } else emptyList()
                val decidedByTieBreaker = playersAtTopCards.size > 1 && winners.size < playersAtTopCards.size

                updateStateLocked {
                    it.copy(
                        phase = GamePhase.GAME_OVER,
                        currentMysterySong = null,
                        pendingSlotIndex = null,
                        battleSubmissions = emptyMap(),
                        timer = TurnTimerState(),
                        winnerIds = winners,
                        wonByTieBreaker = decidedByTieBreaker,
                        statusBanner = null
                    )
                }
                onTurnSongChanged(null, false)
                return Result.success(Unit)
            }

            timerJob?.cancel()
            turnStartedAtMs = clockNowMs()
            turnAudioStartedAtMs = 0L

            val nextIdx = when {
                nextIsBattle -> 0
                wasBattleTurn -> 0
                else -> nextIdxClassic
            }
            val nextRound = if (nextIsBattle || wasBattleTurn || nextIdxClassic == 0) {
                current.roundNumber + 1
            } else {
                current.roundNumber
            }
            val drawn = drawPile.removeAt(0)
            val turnSec = current.settings.turnDurationSec
            val timerState = if (turnSec > 0) {
                TurnTimerState(
                    enabled = true,
                    totalMs = turnSec * 1000L,
                    remainingMs = turnSec * 1000L,
                    running = false
                )
            } else {
                TurnTimerState(enabled = false)
            }

            val finalRoundBanner = if (!nextIsBattle && targetReached) {
                "Finale Runde! Alle kommen noch gleich oft dran."
            } else null

            updateStateLocked {
                it.copy(
                    phase = GamePhase.TURN_ACTIVE,
                    activePlayerIndex = nextIdx,
                    roundNumber = nextRound,
                    currentMysterySong = drawn,
                    pendingSlotIndex = null,
                    reveal = null,
                    battleSubmissions = emptyMap(),
                    battleReveal = null,
                    remainingSongsInDeck = drawPile.size,
                    timer = timerState,
                    statusBanner = finalRoundBanner
                )
            }
            nextSong = drawn
            autoPlay = current.settings.autoPlayOnTurnStart
        }
        onTurnSongChanged(nextSong, autoPlay)
        return Result.success(Unit)
    }

    fun skipCurrentSong(reason: String? = null): Result<Unit> {
        var drawnSong: Song? = null
        var autoPlay = true
        synchronized(lock) {
            val current = _state.value
            if (current.phase != GamePhase.TURN_ACTIVE) {
                return Result.failure(IllegalStateException("Kein laufender Zug."))
            }
            if (drawPile.isEmpty()) {
                return Result.failure(IllegalStateException("Keine weiteren Songs im Stapel."))
            }
            timerJob?.cancel()
            turnStartedAtMs = clockNowMs()
            turnAudioStartedAtMs = 0L

            val drawn = drawPile.removeAt(0)
            val turnSec = current.settings.turnDurationSec
            val timerState = if (turnSec > 0) {
                TurnTimerState(
                    enabled = true,
                    totalMs = turnSec * 1000L,
                    remainingMs = turnSec * 1000L,
                    running = false
                )
            } else {
                TurnTimerState(enabled = false)
            }

            updateStateLocked {
                it.copy(
                    currentMysterySong = drawn,
                    pendingSlotIndex = null,
                    battleSubmissions = emptyMap(),
                    remainingSongsInDeck = drawPile.size,
                    timer = timerState,
                    statusBanner = reason ?: it.statusBanner
                )
            }
            drawnSong = drawn
            autoPlay = true
        }
        onTurnSongChanged(drawnSong, autoPlay)
        return Result.success(Unit)
    }

    fun returnToLobby() {
        synchronized(lock) {
            timerJob?.cancel()
            turnStartedAtMs = 0L
            turnAudioStartedAtMs = 0L
            val resetPlayers = _state.value.players.map {
                it.copy(
                    timeline = emptyList(),
                    missedCards = emptyList(),
                    bonusPoints = 0,
                    correctPlacements = 0
                )
            }
            val filteredCount = activeDeck?.let { filterSongsByDecades(it.songs, _state.value.settings.selectedDecades).size }
                ?: _state.value.totalSongsInDeck
            updateStateLocked {
                it.copy(
                    phase = GamePhase.LOBBY,
                    players = resetPlayers,
                    activePlayerIndex = 0,
                    roundNumber = 1,
                    currentMysterySong = null,
                    pendingSlotIndex = null,
                    reveal = null,
                    battleSubmissions = emptyMap(),
                    battleReveal = null,
                    remainingSongsInDeck = filteredCount,
                    timer = TurnTimerState(),
                    winnerIds = emptyList(),
                    wonByTieBreaker = false,
                    statusBanner = null
                )
            }
        }
        onTurnSongChanged(null, false)
    }

    private fun startTurnTimerLocked(durationMs: Long) {
        timerJob?.cancel()
        turnDeadlineMs = clockNowMs() + durationMs
        timerJob = scope.launch {
            while (isActive) {
                delay(500)
                var timedOut = false
                synchronized(lock) {
                    val cur = _state.value
                    if (cur.phase != GamePhase.TURN_ACTIVE || !cur.timer.enabled) return@launch
                    val rem = (turnDeadlineMs - clockNowMs()).coerceAtLeast(0L)
                    if (rem <= 0L) {
                        if (cur.settings.gameMode == GameMode.BATTLE) {
                            resolveBattleRoundLocked(cur.battleSubmissions, timedOutMissing = true)
                            timedOut = true
                        } else {
                            val active = cur.activePlayer
                            val song = cur.currentMysterySong
                            if (active != null && song != null) {
                                resolvePlacementLocked(
                                    activePlayer = active,
                                    song = song,
                                    slotIndex = cur.pendingSlotIndex,
                                    timedOut = true
                                )
                                timedOut = true
                            }
                        }
                    } else {
                        updateStateLocked {
                            it.copy(timer = it.timer.copy(remainingMs = rem, running = true))
                        }
                    }
                }
                if (timedOut) break
            }
        }
    }

    private fun resolveBattleRoundLocked(
        submissions: Map<String, BattleSubmission>,
        timedOutMissing: Boolean
    ) {
        val current = _state.value
        val song = current.currentMysterySong ?: return

        data class Eval(
            val player: PlayerState,
            val slotIndex: Int?,
            val correct: Boolean,
            val timedOut: Boolean,
            val elapsedMs: Long?,
            val orderIdx: Int
        )

        val evals = current.players.mapIndexed { idx, player ->
            val sub = submissions[player.id]
            if (sub == null) {
                Eval(
                    player = player,
                    slotIndex = null,
                    correct = false,
                    timedOut = timedOutMissing,
                    elapsedMs = null,
                    orderIdx = idx
                )
            } else {
                val tl = player.timeline
                val slot = sub.slotIndex.coerceIn(0, tl.size)
                val prevYear = if (slot > 0) tl[slot - 1].year else Int.MIN_VALUE
                val nextYear = if (slot < tl.size) tl[slot].year else Int.MAX_VALUE
                val ok = song.year in prevYear..nextYear
                Eval(
                    player = player,
                    slotIndex = slot,
                    correct = ok,
                    timedOut = false,
                    elapsedMs = sub.elapsedMs,
                    orderIdx = idx
                )
            }
        }

        // Rank correct solvers by reaction time (fastest first)
        val bonusTable = computeBattleSpeedBonuses(current.players.size)
        val correctSorted = evals
            .filter { it.correct }
            .sortedWith(compareBy<Eval> { it.elapsedMs ?: Long.MAX_VALUE }.thenBy { it.orderIdx })

        val speedRankByPlayer = mutableMapOf<String, Int>()
        val bonusByPlayer = mutableMapOf<String, Int>()
        correctSorted.forEachIndexed { rankIdx, ev ->
            speedRankByPlayer[ev.player.id] = rankIdx + 1
            bonusByPlayer[ev.player.id] = bonusTable.getOrElse(rankIdx) { 0 }
        }

        val updatedPlayers = evals.map { ev ->
            val p = ev.player
            if (ev.correct && ev.slotIndex != null) {
                val updatedTl = p.timeline.toMutableList().apply { add(ev.slotIndex, song) }
                p.copy(
                    timeline = updatedTl,
                    correctPlacements = p.correctPlacements + 1,
                    bonusPoints = p.bonusPoints + (bonusByPlayer[p.id] ?: 0)
                )
            } else {
                p.copy(
                    missedCards = p.missedCards + song
                )
            }
        }

        val outcomes = evals
            .map { ev ->
                BattlePlayerOutcome(
                    playerId = ev.player.id,
                    playerName = ev.player.name,
                    avatarEmoji = ev.player.avatarEmoji,
                    avatarColor = ev.player.avatarColor,
                    placedSlotIndex = ev.slotIndex,
                    correctPlacement = ev.correct,
                    timedOut = ev.timedOut,
                    elapsedMs = ev.elapsedMs,
                    speedRank = speedRankByPlayer[ev.player.id],
                    bonusPointsEarned = bonusByPlayer[ev.player.id] ?: 0
                )
            }
            .sortedWith(
                compareByDescending<BattlePlayerOutcome> { it.correctPlacement }
                    .thenBy { it.elapsedMs ?: Long.MAX_VALUE }
                    .thenBy { it.playerName.lowercase() }
            )

        val battleReveal = BattleRevealResult(song = song, outcomes = outcomes)

        updateStateLocked {
            it.copy(
                phase = GamePhase.TURN_REVEALED,
                players = updatedPlayers,
                pendingSlotIndex = null,
                reveal = null,
                battleSubmissions = emptyMap(),
                battleReveal = battleReveal,
                timer = it.timer.copy(remainingMs = 0L, running = false)
            )
        }
    }

    private fun resolvePlacementLocked(
        activePlayer: PlayerState,
        song: Song,
        slotIndex: Int?,
        timedOut: Boolean
    ): RevealResult {
        val timeline = activePlayer.timeline
        val clampedSlot = slotIndex?.coerceIn(0, timeline.size)

        val isCorrect = if (clampedSlot == null) {
            false
        } else {
            val prevYear = if (clampedSlot > 0) timeline[clampedSlot - 1].year else Int.MIN_VALUE
            val nextYear = if (clampedSlot < timeline.size) timeline[clampedSlot].year else Int.MAX_VALUE
            song.year in prevYear..nextYear
        }

        val updatedTimeline = if (isCorrect && clampedSlot != null) {
            timeline.toMutableList().apply { add(clampedSlot, song) }
        } else {
            timeline
        }

        val reveal = RevealResult(
            song = song,
            playerId = activePlayer.id,
            playerName = activePlayer.name,
            placedSlotIndex = clampedSlot,
            correctPlacement = isCorrect,
            timedOut = timedOut && clampedSlot == null,
            insertedAtIndex = if (isCorrect) clampedSlot else null
        )

        val updatedPlayers = _state.value.players.map { p ->
            if (p.id == activePlayer.id) {
                p.copy(
                    timeline = updatedTimeline,
                    missedCards = if (isCorrect) p.missedCards else p.missedCards + song,
                    correctPlacements = p.correctPlacements + if (isCorrect) 1 else 0
                )
            } else p
        }

        updateStateLocked {
            it.copy(
                phase = GamePhase.TURN_REVEALED,
                players = updatedPlayers,
                pendingSlotIndex = null,
                reveal = reveal,
                battleReveal = null,
                timer = it.timer.copy(remainingMs = 0L, running = false)
            )
        }
        return reveal
    }

    private fun filterSongsByDecades(songs: List<Song>, selectedDecades: Set<Int>): List<Song> {
        if (selectedDecades.isEmpty()) return songs
        return songs.filter { song ->
            val bucket = if (song.year < 1950) 1940 else (song.year / 10) * 10
            bucket in selectedDecades
        }
    }

    fun sortLeaderboard(players: List<PlayerState>): List<PlayerState> =
        players.sortedWith(
            compareByDescending<PlayerState> { it.timeline.size }
                .thenByDescending { it.bonusPoints }
                .thenBy { it.name.lowercase() }
        )

    private fun updateStateLocked(transform: (GameState) -> GameState) {
        val next = transform(_state.value)
        _state.value = next.copy(stateVersion = next.stateVersion + 1)
        onStateChanged()
    }

    fun getNextTurnPreview(st: GameState = _state.value): NextTurnPreview? {
        if (st.phase != GamePhase.TURN_REVEALED || st.players.isEmpty()) return null
        val wasBattleTurn = st.battleReveal != null
        val nextIdxClassic = (st.activePlayerIndex + 1) % st.players.size
        val roundCompleted = wasBattleTurn || nextIdxClassic == 0
        val targetReached = st.players.any { it.timeline.size >= st.settings.targetCards }
        val gameEndsNext = (roundCompleted && targetReached) || st.remainingSongsInDeck <= 0
        if (gameEndsNext) {
            return NextTurnPreview(
                gameEndsNext = true,
                nextGameMode = st.settings.gameMode,
                nextPlayer = null
            )
        }
        val nextMode = st.settings.gameMode
        if (nextMode == GameMode.BATTLE) {
            return NextTurnPreview(
                gameEndsNext = false,
                nextGameMode = GameMode.BATTLE,
                nextPlayer = null
            )
        }
        val nextIdx = if (wasBattleTurn) 0 else nextIdxClassic
        return NextTurnPreview(
            gameEndsNext = false,
            nextGameMode = GameMode.CLASSIC,
            nextPlayer = st.players.getOrNull(nextIdx)
        )
    }

    /**
     * Builds the client-facing JSON state.
     * STRICT ANTI-SPOILER GUARANTEE: While phase == TURN_ACTIVE, the mystery song's
     * title, artist, and year are NEVER serialized into this payload.
     */
    fun buildClientStateJson(viewerPlayerId: String?, audioState: AudioPlaybackState): String {
        val st = _state.value
        val root = JSONObject()
        root.put("version", st.stateVersion)
        root.put("phase", st.phase.name)
        root.put("gameMode", st.settings.gameMode.name)
        root.put("canSwitchMode", st.phase != GamePhase.TURN_ACTIVE)
        root.put("activeDeckName", st.activeDeckName)
        root.put("totalSongsInDeck", st.totalSongsInDeck)
        root.put("remainingSongsInDeck", st.remainingSongsInDeck)
        root.put("roundNumber", st.roundNumber)
        root.put("isFinalRound", st.isFinalRound)
        root.put("statusBanner", st.statusBanner ?: JSONObject.NULL)
        root.put("wonByTieBreaker", st.wonByTieBreaker)
        root.put("activePlayerId", st.activePlayer?.id ?: JSONObject.NULL)
        root.put("activePlayerName", st.activePlayer?.name ?: JSONObject.NULL)
        root.put("pendingSlotIndex", st.pendingSlotIndex ?: JSONObject.NULL)
        root.put("mysteryCardReady", st.phase == GamePhase.TURN_ACTIVE && st.currentMysterySong != null)

        val nextPreview = getNextTurnPreview(st)
        if (nextPreview != null) {
            val nextObj = JSONObject()
            nextObj.put("gameEndsNext", nextPreview.gameEndsNext)
            nextObj.put("nextGameMode", nextPreview.nextGameMode.name)
            nextObj.put("playerId", nextPreview.nextPlayer?.id ?: JSONObject.NULL)
            nextObj.put("playerName", nextPreview.nextPlayer?.name ?: JSONObject.NULL)
            nextObj.put("avatarEmoji", nextPreview.nextPlayer?.avatarEmoji ?: JSONObject.NULL)
            nextObj.put("avatarColor", nextPreview.nextPlayer?.avatarColor ?: JSONObject.NULL)
            root.put("nextUp", nextObj)
        } else {
            root.put("nextUp", JSONObject.NULL)
        }

        // Settings
        val settingsObj = JSONObject()
        settingsObj.put("gameMode", st.settings.gameMode.name)
        settingsObj.put("targetCards", st.settings.targetCards)
        settingsObj.put("turnDurationSec", st.settings.turnDurationSec)
        settingsObj.put("snippetDurationSec", st.settings.snippetDurationSec)
        settingsObj.put("allowActivePlayerBonusCheck", st.settings.allowActivePlayerBonusCheck)
        root.put("settings", settingsObj)

        // Battle status
        val battleObj = JSONObject()
        val submittedArr = JSONArray()
        for (pid in st.battleSubmissions.keys) {
            submittedArr.put(pid)
        }
        val mySub = viewerPlayerId?.let { st.battleSubmissions[it] }
        battleObj.put("submittedPlayerIds", submittedArr)
        battleObj.put("submittedCount", st.battleSubmissions.size)
        battleObj.put("totalPlayers", st.players.size)
        battleObj.put("mySubmitted", mySub != null)
        battleObj.put("mySubmittedSlot", mySub?.slotIndex ?: JSONObject.NULL)
        battleObj.put("myElapsedMs", mySub?.elapsedMs ?: JSONObject.NULL)
        root.put("battle", battleObj)

        // Synchronized turn countdown timeline
        val timerObj = JSONObject()
        timerObj.put("enabled", st.timer.enabled)
        timerObj.put("totalMs", st.timer.totalMs)
        timerObj.put("remainingMs", st.timer.remainingMs)
        timerObj.put("running", st.timer.running)
        timerObj.put("serverNowMs", clockNowMs())
        root.put("timer", timerObj)

        // Host Audio Status (no spoilers!)
        val audioObj = JSONObject()
        audioObj.put("status", audioState.status.name)
        audioObj.put("positionMs", audioState.positionMs)
        audioObj.put("durationMs", audioState.durationMs)
        audioObj.put("errorMessage", audioState.errorMessage ?: JSONObject.NULL)
        root.put("audio", audioObj)

        // Players with their personal open timelines
        val playersArr = JSONArray()
        for (p in st.players) {
            val pObj = JSONObject()
            pObj.put("id", p.id)
            pObj.put("name", p.name)
            pObj.put("avatarColor", p.avatarColor)
            pObj.put("avatarEmoji", p.avatarEmoji)
            pObj.put("bonusPoints", p.bonusPoints)
            pObj.put("cardCount", p.timeline.size)
            pObj.put("missedCount", p.missedCards.size)
            pObj.put("connected", p.connected)
            pObj.put("isActive", st.settings.gameMode == GameMode.CLASSIC && p.id == st.activePlayer?.id)
            pObj.put("battleSubmitted", p.id in st.battleSubmissions)
            pObj.put("isMe", p.id == viewerPlayerId)
            val cardsArr = JSONArray()
            for (c in p.timeline) {
                cardsArr.put(songToJson(c))
            }
            pObj.put("timeline", cardsArr)

            val missedArr = JSONArray()
            if (st.phase == GamePhase.GAME_OVER) {
                for (m in p.missedCards) {
                    missedArr.put(songToJson(m))
                }
            }
            pObj.put("missedCards", missedArr)
            playersArr.put(pObj)
        }
        root.put("players", playersArr)

        // Leaderboard order
        val boardArr = JSONArray()
        for (p in sortLeaderboard(st.players)) {
            boardArr.put(p.id)
        }
        root.put("leaderboardOrder", boardArr)

        val winnersArr = JSONArray()
        for (w in st.winnerIds) winnersArr.put(w)
        root.put("winnerIds", winnersArr)

        // Classic Shared Reveal (only populated in TURN_REVEALED)
        if (st.phase == GamePhase.TURN_REVEALED && st.reveal != null) {
            val r = st.reveal
            val rObj = JSONObject()
            rObj.put("song", songToJson(r.song))
            rObj.put("playerId", r.playerId)
            rObj.put("playerName", r.playerName)
            rObj.put("placedSlotIndex", r.placedSlotIndex ?: JSONObject.NULL)
            rObj.put("correctPlacement", r.correctPlacement)
            rObj.put("timedOut", r.timedOut)
            rObj.put("titleBonusAwarded", r.titleBonusAwarded)
            rObj.put("artistBonusAwarded", r.artistBonusAwarded)
            rObj.put("bonusPointsEarned", r.bonusPointsEarned)
            rObj.put("insertedAtIndex", r.insertedAtIndex ?: JSONObject.NULL)
            root.put("reveal", rObj)
        } else {
            root.put("reveal", JSONObject.NULL)
        }

        // Battle Shared Reveal (only populated in TURN_REVEALED in BATTLE mode)
        if (st.phase == GamePhase.TURN_REVEALED && st.battleReveal != null) {
            val br = st.battleReveal
            val brObj = JSONObject()
            brObj.put("song", songToJson(br.song))
            val outArr = JSONArray()
            for (o in br.outcomes) {
                val oObj = JSONObject()
                oObj.put("playerId", o.playerId)
                oObj.put("playerName", o.playerName)
                oObj.put("avatarEmoji", o.avatarEmoji)
                oObj.put("avatarColor", o.avatarColor)
                oObj.put("placedSlotIndex", o.placedSlotIndex ?: JSONObject.NULL)
                oObj.put("correctPlacement", o.correctPlacement)
                oObj.put("timedOut", o.timedOut)
                oObj.put("elapsedMs", o.elapsedMs ?: JSONObject.NULL)
                oObj.put("speedRank", o.speedRank ?: JSONObject.NULL)
                oObj.put("bonusPointsEarned", o.bonusPointsEarned)
                outArr.put(oObj)
            }
            brObj.put("outcomes", outArr)
            root.put("battleReveal", brObj)
        } else {
            root.put("battleReveal", JSONObject.NULL)
        }

        return root.toString()
    }

    private fun songToJson(song: Song): JSONObject = JSONObject().apply {
        put("id", song.id)
        put("title", song.title)
        put("artist", song.artist)
        put("year", song.year)
        put("eraHex", song.eraHex)
        put("eraLabel", song.eraLabel)
    }
}
