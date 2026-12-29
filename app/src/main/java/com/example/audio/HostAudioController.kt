package com.example.audio

import android.media.AudioAttributes
import android.media.MediaPlayer
import com.example.data.ItunesSearchClient
import com.example.model.AudioEngine
import com.example.model.AudioPlaybackState
import com.example.model.AudioStatus
import com.example.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class HostAudioController(
    private val scope: CoroutineScope,
    private val cacheDir: File,
    private val itunesClient: ItunesSearchClient = ItunesSearchClient(),
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
) {
    private val _playbackState = MutableStateFlow(AudioPlaybackState())
    val playbackState: StateFlow<AudioPlaybackState> = _playbackState.asStateFlow()

    private val previewUrlCache = ConcurrentHashMap<String, String>()
    private var mediaPlayer: MediaPlayer? = null
    private var loadJob: Job? = null
    private var progressJob: Job? = null
    private var currentSong: Song? = null
    private var currentSnippetLimitMs: Long = 30_000L

    fun prepareAndPlay(song: Song, snippetDurationSec: Int, autoPlay: Boolean = true) {
        stopInternal()
        currentSong = song
        currentSnippetLimitMs = (snippetDurationSec.coerceIn(10, 60) * 1000L)

        loadJob = scope.launch {
            _playbackState.value = AudioPlaybackState(
                status = AudioStatus.LOADING,
                songId = song.id,
                positionMs = 0L,
                durationMs = currentSnippetLimitMs,
                engine = AudioEngine.ITUNES_PREVIEW
            )

            val resolvedUrl = resolvePlayableUrl(song)

            if (currentSong?.id != song.id) return@launch

            if (!resolvedUrl.isNullOrBlank()) {
                downloadAndStartMediaPlayer(song.id, resolvedUrl, autoPlay)
            } else if (!song.youtubeVideoId.isNullOrBlank()) {
                _playbackState.value = AudioPlaybackState(
                    status = if (autoPlay) AudioStatus.PLAYING else AudioStatus.PAUSED,
                    songId = song.id,
                    positionMs = 0L,
                    durationMs = currentSnippetLimitMs,
                    engine = AudioEngine.YOUTUBE_EMBED,
                    fallbackYoutubeId = song.youtubeVideoId
                )
                if (autoPlay) startYoutubeProgressTicker(song.id)
            } else {
                _playbackState.value = AudioPlaybackState(
                    status = AudioStatus.ERROR,
                    songId = song.id,
                    durationMs = currentSnippetLimitMs,
                    engine = AudioEngine.ITUNES_PREVIEW,
                    errorMessage = "Keine Hörprobe gefunden (Internet prüfen oder anderen Song ziehen)."
                )
            }
        }
    }

    /**
     * Deterministic preview resolution order:
     * 1. Exact pinned Deezer track ID (/track/{id} -> always fresh, 1-to-1 verified studio MP3)
     * 2. Exact pinned iTunes track ID (/lookup?id={id} -> always exact verified studio M4A)
     * 3. Non-expiring saved previewUrl (e.g. Apple CDN audio-ssl.itunes.apple.com)
     * 4. Strict live search fallback (for legacy custom decks without pinned IDs)
     */
    private suspend fun resolvePlayableUrl(song: Song): String? {
        // 1. Pinned Deezer track ID (fetches fresh signed preview URL every time - never stale!)
        song.deezerTrackId?.takeIf { it > 0L }?.let { did ->
            val fresh = itunesClient.lookupDeezerTrackPreview(did)
            if (!fresh.isNullOrBlank()) return fresh
        }

        // 2. Pinned iTunes track ID
        song.itunesTrackId?.takeIf { it > 0L }?.let { iid ->
            val fresh = itunesClient.lookupItunesTrackPreview(iid)
            if (!fresh.isNullOrBlank()) return fresh
        }

        // 3. Direct non-expiring preview URL (avoid stale dzcdn signed links)
        song.previewUrl?.takeIf {
            it.isNotBlank() && !it.contains("dzcdn.net", ignoreCase = true)
        }?.let { return it }

        // 4. Cached non-expiring URL from this session
        previewUrlCache[song.id]?.takeIf {
            it.isNotBlank() && !it.contains("dzcdn.net", ignoreCase = true)
        }?.let { return it }

        // 5. Strict live search fallback
        val match = itunesClient.searchTrack(
            title = song.title,
            artist = song.artist,
            preferredYear = song.year,
            requirePlayablePreview = true
        )
        return match?.previewUrl?.also { url ->
            if (!url.contains("dzcdn.net", ignoreCase = true)) {
                previewUrlCache[song.id] = url
            }
        }
    }

    /**
     * Downloads the small ~400KB 30-second audio preview via OkHttp into app cache first,
     * then plays from the local file with MediaPlayer. This avoids Android Stagefright
     * HTTPS/redirect/TLS playback issues across real phones and emulators.
     */
    private suspend fun downloadAndStartMediaPlayer(songId: String, url: String, autoPlay: Boolean) {
        withContext(Dispatchers.IO) {
            runCatching {
                val ext = if (url.contains(".mp3", ignoreCase = true)) "mp3" else "m4a"
                val safeId = songId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
                val localFile = File(cacheDir, "tuneline_v2_${safeId}_${url.hashCode().toUInt()}.$ext")

                if (!localFile.exists() || localFile.length() < 4096L) {
                    val req = Request.Builder()
                        .url(url)
                        .header("User-Agent", "TuneLineAndroid/1.0")
                        .build()
                    httpClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            error("HTTP ${resp.code}")
                        }
                        val bodyBytes = resp.body?.bytes() ?: error("Leere Audiodatei")
                        localFile.writeBytes(bodyBytes)
                    }
                }

                if (currentSong?.id != songId) return@runCatching

                val mp = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    setDataSource(localFile.absolutePath)
                    setVolume(1.0f, 1.0f)
                    setOnCompletionListener {
                        progressJob?.cancel()
                        _playbackState.value = _playbackState.value.copy(
                            status = AudioStatus.FINISHED,
                            positionMs = _playbackState.value.durationMs
                        )
                    }
                    setOnErrorListener { _, _, _ ->
                        progressJob?.cancel()
                        _playbackState.value = _playbackState.value.copy(
                            status = AudioStatus.ERROR,
                            errorMessage = "Audiowiedergabe fehlgeschlagen – tippe auf Nochmal oder Anderen Song."
                        )
                        true
                    }
                    prepare()
                }

                if (currentSong?.id != songId) {
                    mp.release()
                    return@runCatching
                }

                mediaPlayer = mp
                val actualDuration = mp.duration.toLong().coerceAtLeast(1000L)
                val effectiveLimit = minOf(actualDuration, currentSnippetLimitMs)
                if (autoPlay) {
                    mp.start()
                    _playbackState.value = AudioPlaybackState(
                        status = AudioStatus.PLAYING,
                        songId = songId,
                        positionMs = 0L,
                        durationMs = effectiveLimit,
                        engine = AudioEngine.ITUNES_PREVIEW
                    )
                    startMediaProgressTicker(songId, effectiveLimit)
                } else {
                    _playbackState.value = AudioPlaybackState(
                        status = AudioStatus.PAUSED,
                        songId = songId,
                        positionMs = 0L,
                        durationMs = effectiveLimit,
                        engine = AudioEngine.ITUNES_PREVIEW
                    )
                }
            }.onFailure {
                val fallbackYt = currentSong?.youtubeVideoId
                if (!fallbackYt.isNullOrBlank()) {
                    _playbackState.value = AudioPlaybackState(
                        status = if (autoPlay) AudioStatus.PLAYING else AudioStatus.PAUSED,
                        songId = songId,
                        positionMs = 0L,
                        durationMs = currentSnippetLimitMs,
                        engine = AudioEngine.YOUTUBE_EMBED,
                        fallbackYoutubeId = fallbackYt
                    )
                    if (autoPlay) startYoutubeProgressTicker(songId)
                } else {
                    _playbackState.value = AudioPlaybackState(
                        status = AudioStatus.ERROR,
                        songId = songId,
                        durationMs = currentSnippetLimitMs,
                        errorMessage = "Audio konnte nicht geladen werden (${it.localizedMessage ?: "Netzwerkfehler"})."
                    )
                }
            }
        }
    }

    private fun startMediaProgressTicker(songId: String, limitMs: Long) {
        progressJob?.cancel()
        progressJob = scope.launch(Dispatchers.Main) {
            while (isActive) {
                val mp = mediaPlayer ?: break
                val playing = runCatching { mp.isPlaying }.getOrDefault(false)
                if (!playing) break
                val pos = runCatching { mp.currentPosition.toLong() }.getOrDefault(0L)
                if (pos >= limitMs) {
                    runCatching { mp.pause() }
                    _playbackState.value = _playbackState.value.copy(
                        status = AudioStatus.FINISHED,
                        positionMs = limitMs
                    )
                    break
                }
                _playbackState.value = _playbackState.value.copy(
                    status = AudioStatus.PLAYING,
                    songId = songId,
                    positionMs = pos,
                    durationMs = limitMs
                )
                delay(200)
            }
        }
    }

    private fun startYoutubeProgressTicker(songId: String) {
        progressJob?.cancel()
        progressJob = scope.launch(Dispatchers.Main) {
            val start = System.currentTimeMillis()
            while (isActive && _playbackState.value.status == AudioStatus.PLAYING && _playbackState.value.songId == songId) {
                val elapsed = System.currentTimeMillis() - start
                if (elapsed >= currentSnippetLimitMs) {
                    _playbackState.value = _playbackState.value.copy(
                        status = AudioStatus.FINISHED,
                        positionMs = currentSnippetLimitMs
                    )
                    break
                }
                _playbackState.value = _playbackState.value.copy(positionMs = elapsed)
                delay(250)
            }
        }
    }

    fun togglePlayPause() {
        val state = _playbackState.value
        val song = currentSong ?: return
        when (state.engine) {
            AudioEngine.ITUNES_PREVIEW -> {
                val mp = mediaPlayer
                if (mp == null) {
                    prepareAndPlay(song, (currentSnippetLimitMs / 1000L).toInt(), autoPlay = true)
                    return
                }
                runCatching {
                    if (mp.isPlaying) {
                        mp.pause()
                        progressJob?.cancel()
                        _playbackState.value = state.copy(status = AudioStatus.PAUSED)
                    } else {
                        if (state.status == AudioStatus.FINISHED || mp.currentPosition >= state.durationMs - 300) {
                            mp.seekTo(0)
                        }
                        mp.start()
                        _playbackState.value = state.copy(status = AudioStatus.PLAYING)
                        startMediaProgressTicker(song.id, state.durationMs)
                    }
                }
            }
            AudioEngine.YOUTUBE_EMBED -> {
                if (state.status == AudioStatus.PLAYING) {
                    progressJob?.cancel()
                    _playbackState.value = state.copy(status = AudioStatus.PAUSED)
                } else {
                    _playbackState.value = state.copy(status = AudioStatus.PLAYING, positionMs = 0L)
                    startYoutubeProgressTicker(song.id)
                }
            }
        }
    }

    fun replay() {
        val song = currentSong ?: return
        val state = _playbackState.value
        if (state.engine == AudioEngine.ITUNES_PREVIEW && mediaPlayer != null) {
            runCatching {
                mediaPlayer?.seekTo(0)
                mediaPlayer?.start()
                _playbackState.value = state.copy(status = AudioStatus.PLAYING, positionMs = 0L)
                startMediaProgressTicker(song.id, state.durationMs)
            }.onFailure {
                prepareAndPlay(song, (currentSnippetLimitMs / 1000L).toInt(), autoPlay = true)
            }
        } else {
            prepareAndPlay(song, (currentSnippetLimitMs / 1000L).toInt(), autoPlay = true)
        }
    }

    fun stop() {
        stopInternal()
        currentSong = null
        _playbackState.value = AudioPlaybackState()
    }

    private fun stopInternal() {
        loadJob?.cancel()
        progressJob?.cancel()
        runCatching {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        }
        mediaPlayer = null
    }

    fun release() {
        stop()
    }
}
