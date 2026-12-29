package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.audio.HostAudioController
import com.example.data.ItunesSearchClient
import com.example.data.PlaylistRepository
import com.example.data.UniversalPlaylistImporter
import com.example.data.YouTubePlaylistImporter
import com.example.engine.GameEngine
import com.example.model.AudioPlaybackState
import com.example.model.AudioStatus
import com.example.model.DeckSource
import com.example.model.GameMode
import com.example.model.GamePhase
import com.example.model.GameSettings
import com.example.model.GameState
import com.example.model.ImportProgress
import com.example.model.PlaylistDeck
import com.example.server.LocalWebServer
import com.example.server.ServerStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class HostViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = PlaylistRepository(application)
    private val itunesClient = ItunesSearchClient()
    private val youtubeImporter = YouTubePlaylistImporter(itunesClient)
    private val universalImporter = UniversalPlaylistImporter(
        itunesClient = itunesClient,
        youtubeImporter = youtubeImporter,
        localCatalogProvider = {
            _decks.value
                .filter { it.source == DeckSource.BUILT_IN }
                .flatMap { it.songs }
        }
    )
    private val audioController = HostAudioController(viewModelScope, application.cacheDir, itunesClient)

    private val _decks = MutableStateFlow<List<PlaylistDeck>>(emptyList())
    val decks: StateFlow<List<PlaylistDeck>> = _decks.asStateFlow()

    private val _serverStatus = MutableStateFlow(ServerStatus())
    val serverStatus: StateFlow<ServerStatus> = _serverStatus.asStateFlow()

    private val _importProgress = MutableStateFlow(ImportProgress())
    val importProgress: StateFlow<ImportProgress> = _importProgress.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    val audioState: StateFlow<AudioPlaybackState> = audioController.playbackState

    private var webServer: LocalWebServer? = null
    private var consecutiveAutoSkips: Int = 0
    private var lastAutoSkippedSongId: String? = null

    val gameEngine: GameEngine = GameEngine(
        scope = viewModelScope,
        onTurnSongChanged = { song, autoPlay ->
            if (song != null) {
                audioController.prepareAndPlay(
                    song = song,
                    snippetDurationSec = gameEngine.state.value.settings.snippetDurationSec,
                    autoPlay = autoPlay
                )
            } else {
                audioController.stop()
            }
        },
        onStateChanged = {
            webServer?.broadcastState()
        },
        onSettingsChanged = { updated ->
            repository.saveSettings(updated)
        }
    )

    val gameState: StateFlow<GameState> = gameEngine.state

    init {
        val savedSettings = repository.loadSettings()
        gameEngine.updateSettings(savedSettings)

        webServer = LocalWebServer(
            context = application,
            scope = viewModelScope,
            gameEngine = gameEngine,
            audioController = audioController,
            onStatusChanged = { status -> _serverStatus.value = status }
        )

        viewModelScope.launch {
            val loaded = repository.loadAllDecks()
            _decks.value = loaded
            loaded.firstOrNull()?.let { gameEngine.setActiveDeck(it) }
            webServer?.start(savedSettings.serverPort)
        }

        // Broadcast audio status updates to connected browser clients,
        // gate the turn countdown until audio actually plays, and auto-skip unplayable songs
        viewModelScope.launch {
            var lastStatusName = ""
            var lastSongId: String? = null
            audioController.playbackState.collect { st ->
                val changed = st.status.name != lastStatusName || st.songId != lastSongId
                if (changed) {
                    lastStatusName = st.status.name
                    lastSongId = st.songId
                    webServer?.broadcastState()
                }

                when (st.status) {
                    AudioStatus.PLAYING -> {
                        consecutiveAutoSkips = 0
                        lastAutoSkippedSongId = null
                        gameEngine.onAudioStartedPlaying(st.songId)
                    }
                    AudioStatus.ERROR -> {
                        val gs = gameState.value
                        val currentSongId = gs.currentMysterySong?.id
                        if (
                            gs.phase == GamePhase.TURN_ACTIVE &&
                            st.songId != null &&
                            st.songId == currentSongId &&
                            st.songId != lastAutoSkippedSongId
                        ) {
                            lastAutoSkippedSongId = st.songId
                            if (consecutiveAutoSkips < 5 && gs.remainingSongsInDeck > 0) {
                                consecutiveAutoSkips++
                                val msg = "Song nicht abspielbar – neuer Song wird geladen…"
                                showToast(msg)
                                gameEngine.skipCurrentSong(reason = msg)
                            } else {
                                showToast("Hörprobe konnte nicht geladen werden – bitte Internet prüfen oder Song überspringen.")
                            }
                        }
                    }
                    else -> Unit
                }
            }
        }
    }

    fun toggleServer() {
        val current = _serverStatus.value
        if (current.isRunning) {
            webServer?.stop()
        } else {
            webServer?.start(gameState.value.settings.serverPort)
        }
    }

    fun refreshNetwork() {
        webServer?.refreshLanAddress()
        showToast("WLAN-Adresse aktualisiert")
    }

    fun selectDeck(deckId: String) {
        val deck = _decks.value.find { it.id == deckId } ?: return
        gameEngine.setActiveDeck(deck)
        showToast("Deck gewählt: ${deck.name}")
    }

    fun importPlaylistUrl(url: String) {
        if (_importProgress.value.isImporting) return
        viewModelScope.launch {
            _importProgress.value = ImportProgress(isImporting = true, stage = "Prüfe Playlist-Link…")
            val result = universalImporter.importFromUrl(url) { progress ->
                _importProgress.value = progress
            }
            result.onSuccess { imported ->
                val deck = imported.deck
                val updated = repository.saveCustomDeck(deck)
                _decks.value = updated
                gameEngine.setActiveDeck(deck)
                _importProgress.value = ImportProgress(
                    isImporting = false,
                    lastImportedDeckName = "${deck.name} (${deck.songs.size} Songs)",
                    infoNote = imported.infoNote
                )
                showToast("Playlist „${deck.name}“ geladen & aktiviert!")
            }.onFailure { err ->
                _importProgress.value = ImportProgress(
                    isImporting = false,
                    errorMessage = err.message ?: "Playlist konnte nicht importiert werden."
                )
            }
        }
    }

    fun importCsvOrTextPlaylist(rawContent: String, customDeckName: String?) {
        if (_importProgress.value.isImporting) return
        viewModelScope.launch {
            _importProgress.value = ImportProgress(isImporting = true, stage = "Lese CSV / Titelliste ein…")
            val result = universalImporter.importFromCsvOrText(rawContent, customDeckName) { progress ->
                _importProgress.value = progress
            }
            result.onSuccess { imported ->
                val deck = imported.deck
                val updated = repository.saveCustomDeck(deck)
                _decks.value = updated
                gameEngine.setActiveDeck(deck)
                _importProgress.value = ImportProgress(
                    isImporting = false,
                    lastImportedDeckName = "${deck.name} (${deck.songs.size} Songs)",
                    infoNote = imported.infoNote
                )
                showToast("Playlist „${deck.name}“ geladen & aktiviert!")
            }.onFailure { err ->
                _importProgress.value = ImportProgress(
                    isImporting = false,
                    errorMessage = err.message ?: "CSV / Textliste konnte nicht importiert werden."
                )
            }
        }
    }

    fun clearImportStatus() {
        _importProgress.value = ImportProgress()
    }

    fun deleteCustomDeck(deckId: String) {
        viewModelScope.launch {
            val updated = repository.deleteCustomDeck(deckId)
            _decks.value = updated
            if (gameState.value.activeDeckId == deckId) {
                updated.firstOrNull()?.let { gameEngine.setActiveDeck(it) }
            }
            showToast("Playlist gelöscht")
        }
    }

    fun updateSongYear(deckId: String, songId: String, newYear: Int) {
        viewModelScope.launch {
            val updated = repository.updateSongYearInCustomDeck(deckId, songId, newYear)
            _decks.value = updated
            if (gameState.value.activeDeckId == deckId) {
                updated.find { it.id == deckId }?.let { gameEngine.setActiveDeck(it) }
            }
            showToast("Jahr auf $newYear aktualisiert")
        }
    }

    fun startGame() {
        consecutiveAutoSkips = 0
        lastAutoSkippedSongId = null
        gameEngine.startGame().onFailure {
            showToast(it.message ?: "Spiel konnte nicht gestartet werden")
        }
    }

    fun nextTurn() {
        consecutiveAutoSkips = 0
        lastAutoSkippedSongId = null
        gameEngine.nextTurn(requesterPlayerId = null).onFailure {
            showToast(it.message ?: "Fehler beim Zugwechsel")
        }
    }

    fun skipCurrentSong() {
        consecutiveAutoSkips = 0
        lastAutoSkippedSongId = null
        gameEngine.skipCurrentSong("Neuer Song wird geladen…").onFailure {
            showToast(it.message ?: "Kein weiterer Song verfügbar")
        }
    }

    fun setGameMode(mode: GameMode) {
        gameEngine.setGameMode(mode, requesterPlayerId = null).onFailure {
            showToast(it.message ?: "Modus konnte nicht gewechselt werden")
        }
    }

    fun restartGame() {
        consecutiveAutoSkips = 0
        lastAutoSkippedSongId = null
        gameEngine.restartGame().onFailure {
            showToast(it.message ?: "Neustart fehlgeschlagen")
        }
    }

    fun returnToLobby() {
        consecutiveAutoSkips = 0
        lastAutoSkippedSongId = null
        gameEngine.returnToLobby()
    }

    fun removePlayer(playerId: String) {
        gameEngine.removePlayer(playerId)
    }

    fun togglePlayPause() {
        audioController.togglePlayPause()
    }

    fun replaySnippet() {
        audioController.replay()
    }

    fun toggleTitleBonus() {
        val rev = gameState.value.reveal ?: return
        gameEngine.setBonusConfirmation(
            requesterPlayerId = null,
            titleGuessed = !rev.titleBonusAwarded,
            artistGuessed = rev.artistBonusAwarded
        )
    }

    fun toggleArtistBonus() {
        val rev = gameState.value.reveal ?: return
        gameEngine.setBonusConfirmation(
            requesterPlayerId = null,
            titleGuessed = rev.titleBonusAwarded,
            artistGuessed = !rev.artistBonusAwarded
        )
    }

    fun updateSettings(transform: (GameSettings) -> GameSettings) {
        val updated = transform(gameState.value.settings)
        repository.saveSettings(updated)
        gameEngine.updateSettings(updated)
    }

    fun clearToast() {
        _toastMessage.value = null
    }

    fun showToast(msg: String) {
        _toastMessage.value = msg
    }

    override fun onCleared() {
        super.onCleared()
        webServer?.stop()
        audioController.release()
    }
}
