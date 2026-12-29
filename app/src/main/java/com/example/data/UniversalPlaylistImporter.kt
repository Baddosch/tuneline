package com.example.data

import com.example.model.DeckSource
import com.example.model.ImportProgress
import com.example.model.PlaylistDeck
import com.example.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class ImportedDeckResult(
    val deck: PlaylistDeck,
    val infoNote: String? = null
)

/**
 * Universal Multi-Platform Playlist Importer supporting:
 * - Spotify (public embed metadata without login, up to 100 tracks + helpful CSV hint)
 * - Deezer (public API with full offset pagination up to 500 tracks)
 * - Apple Music (public SSR HTML / LD+JSON up to 500 tracks)
 * - YouTube Music / YouTube (WEB_REMIX Browse API pagination up to 500 tracks)
 * - CSV / Plain Text (Exportify, Soundiiz, TuneMyMusic, or "Artist - Title" lists up to 500 tracks)
 *
 * Includes a 3-stage Original Release Year & Studio Preview enrichment pipeline:
 * Stage A: 0ms lookup against TuneLine's verified 9 built-in decks (1,765+ iconic originals).
 * Stage B: Studio track resolution (Deezer / iTunes) for pinned preview IDs & album metadata.
 * Stage C: Anti-Best-Of year correction (detects Greatest Hits / Best Of / Remasters and checks
 *          earliest iTunes studio release + MusicBrainz first-release-date).
 */
class UniversalPlaylistImporter(
    private val itunesClient: ItunesSearchClient = ItunesSearchClient(),
    private val youtubeImporter: YouTubePlaylistImporter = YouTubePlaylistImporter(itunesClient),
    private val localCatalogProvider: () -> List<Song> = { emptyList() },
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
) {
    private val musicBrainzMutex = Mutex()
    private var lastMusicBrainzCallMs: Long = 0L

    suspend fun importFromUrl(
        rawUrl: String,
        onProgress: (ImportProgress) -> Unit
    ): Result<ImportedDeckResult> = withContext(Dispatchers.IO) {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Bitte füge einen Playlist-Link ein."))
        }

        // Resolve short links (spotify.link, deezer.page.link, link.deezer.com) before platform parsing
        val resolvedUrl = if (isShortRedirectUrl(trimmed)) {
            onProgress(ImportProgress(isImporting = true, stage = "Löse Kurzlink auf…"))
            resolveFinalUrl(trimmed) ?: trimmed
        } else {
            trimmed
        }

        val platform = PlaylistParsers.detectPlatform(resolvedUrl)
            ?: return@withContext Result.failure(
                IllegalArgumentException(
                    "Link nicht erkannt. Unterstützt werden Spotify-, YouTube-Music-, Deezer- und Apple-Music-Playlists."
                )
            )

        onProgress(
            ImportProgress(
                isImporting = true,
                stage = "Lade Songs von ${platform.displayName}…"
            )
        )

        val payloadResult: Result<ParsedPlaylistPayload> = when (platform) {
            DetectedPlatform.SPOTIFY -> fetchSpotifyPlaylist(resolvedUrl)
            DetectedPlatform.DEEZER -> fetchDeezerPlaylist(resolvedUrl) { loaded ->
                onProgress(
                    ImportProgress(
                        isImporting = true,
                        stage = "Lade Deezer-Playlist… ($loaded Songs gefunden)",
                        processed = loaded
                    )
                )
            }
            DetectedPlatform.APPLE_MUSIC -> fetchAppleMusicPlaylist(resolvedUrl)
            DetectedPlatform.YOUTUBE_MUSIC -> fetchYouTubePlaylist(resolvedUrl) { loaded ->
                onProgress(
                    ImportProgress(
                        isImporting = true,
                        stage = "Lade YouTube-Playlist… ($loaded Songs gefunden)",
                        processed = loaded
                    )
                )
            }
        }

        val payload = payloadResult.getOrElse { return@withContext Result.failure(it) }
        if (payload.tracks.isEmpty()) {
            return@withContext Result.failure(
                IllegalStateException("In dieser ${platform.displayName}-Playlist wurden keine Songs gefunden.")
            )
        }

        val deckIdPrefix = when (platform) {
            DetectedPlatform.SPOTIFY -> "sp"
            DetectedPlatform.DEEZER -> "dz"
            DetectedPlatform.APPLE_MUSIC -> "am"
            DetectedPlatform.YOUTUBE_MUSIC -> "yt"
        }
        val deckId = "${deckIdPrefix}_${UUID.randomUUID().toString().take(8)}"

        val enriched = enrichTracks(
            deckId = deckId,
            candidates = payload.tracks.take(PlaylistParsers.MAX_IMPORT_SONGS),
            onProgress = onProgress
        )

        val deck = PlaylistDeck(
            id = deckId,
            name = payload.playlistTitle.ifBlank { "${platform.displayName} Playlist" },
            subtitle = "${enriched.size} Songs importiert · ${platform.displayName}",
            accentHex = platform.accentHex,
            badgeIcon = platform.badgeIcon,
            source = platform.deckSource,
            sourceUrl = resolvedUrl,
            songs = enriched
        )

        val infoNote = if (platform == DetectedPlatform.SPOTIFY && payload.hitPublicLimit) {
            "Hinweis: Spotify liefert ohne Login max. 100 Songs pro Link. Für größere Playlists nutze einfach den Reiter „CSV / Text“ (z. B. via Exportify)."
        } else null

        Result.success(ImportedDeckResult(deck = deck, infoNote = infoNote))
    }

    suspend fun importFromCsvOrText(
        rawContent: String,
        customDeckName: String?,
        onProgress: (ImportProgress) -> Unit
    ): Result<ImportedDeckResult> = withContext(Dispatchers.IO) {
        val fallbackName = customDeckName?.trim().takeUnless { it.isNullOrBlank() } ?: "Eigene Playlist"
        val payload = PlaylistParsers.parseCsvOrText(rawContent, fallbackName)
        if (payload.tracks.isEmpty()) {
            return@withContext Result.failure(
                IllegalArgumentException(
                    "Keine Songs erkannt. Füge eine Exportify-CSV oder Zeilen im Format „Interpret - Titel“ ein."
                )
            )
        }

        val deckId = "csv_${UUID.randomUUID().toString().take(8)}"
        val enriched = enrichTracks(
            deckId = deckId,
            candidates = payload.tracks.take(PlaylistParsers.MAX_IMPORT_SONGS),
            onProgress = onProgress
        )

        val deck = PlaylistDeck(
            id = deckId,
            name = payload.playlistTitle,
            subtitle = "${enriched.size} Songs importiert · CSV / Text",
            accentHex = "#0EA5E9",
            badgeIcon = "csv",
            source = DeckSource.CSV_TEXT,
            sourceUrl = null,
            songs = enriched
        )

        Result.success(ImportedDeckResult(deck = deck, infoNote = null))
    }

    private fun fetchSpotifyPlaylist(url: String): Result<ParsedPlaylistPayload> {
        val playlistId = PlaylistParsers.extractSpotifyPlaylistId(url)
            ?: return Result.failure(
                IllegalArgumentException("Kein gültiger Spotify-Playlist-Link erkannt (z. B. open.spotify.com/playlist/...).")
            )

        val embedUrl = "https://open.spotify.com/embed/playlist/$playlistId"
        val html = fetchHtml(embedUrl)
            ?: return Result.failure(
                IllegalStateException(
                    "Spotify-Playlist konnte nicht geladen werden. Stelle sicher, dass sie in Spotify auf „Öffentlich“ gestellt ist."
                )
            )

        val parsed = PlaylistParsers.parseSpotifyEmbedHtml(html)
            ?: return Result.failure(
                IllegalStateException(
                    "Diese Spotify-Playlist ist privat, leer oder existiert nicht – bitte in Spotify auf „Öffentlich“ stellen."
                )
            )

        return Result.success(parsed)
    }

    private fun fetchDeezerPlaylist(
        url: String,
        onPageLoaded: (Int) -> Unit
    ): Result<ParsedPlaylistPayload> {
        val playlistId = PlaylistParsers.extractDeezerPlaylistId(url)
            ?: return Result.failure(
                IllegalArgumentException("Kein gültiger Deezer-Playlist-Link erkannt (z. B. deezer.com/de/playlist/...).")
            )

        val metaBody = fetchJson("https://api.deezer.com/playlist/$playlistId")
            ?: return Result.failure(
                IllegalStateException("Deezer-Playlist konnte nicht geladen werden. Prüfe, ob sie öffentlich ist.")
            )
        val metaObj = runCatching { JSONObject(metaBody) }.getOrNull()
        if (metaObj == null || metaObj.has("error")) {
            return Result.failure(
                IllegalStateException("Diese Deezer-Playlist ist privat oder existiert nicht.")
            )
        }
        val playlistTitle = metaObj.optString("title").ifBlank { "Deezer Playlist" }

        val collected = LinkedHashMap<String, ImportedTrackCandidate>()
        var nextUrl: String? = "https://api.deezer.com/playlist/$playlistId/tracks?index=0&limit=100"
        var pageCount = 0

        while (nextUrl != null && collected.size < PlaylistParsers.MAX_IMPORT_SONGS && pageCount < 12) {
            pageCount++
            val body = fetchJson(nextUrl) ?: break
            val root = runCatching { JSONObject(body) }.getOrNull() ?: break
            if (root.has("error")) break

            val (pageTracks, next) = PlaylistParsers.parseDeezerTracksPageJson(root)
            if (pageTracks.isEmpty()) break
            for (t in pageTracks) {
                val key = t.deezerTrackId?.toString() ?: "${t.artist.lowercase()}::${t.title.lowercase()}"
                if (!collected.containsKey(key)) {
                    collected[key] = t
                }
            }
            onPageLoaded(collected.size)
            nextUrl = next
        }

        if (collected.isEmpty()) {
            // Fallback to embedded tracks.data on the playlist metadata payload
            val embeddedTracks = metaObj.optJSONObject("tracks")?.let {
                PlaylistParsers.parseDeezerTracksPageJson(it).first
            }.orEmpty()
            for (t in embeddedTracks) {
                val key = t.deezerTrackId?.toString() ?: "${t.artist.lowercase()}::${t.title.lowercase()}"
                collected.putIfAbsent(key, t)
            }
        }

        if (collected.isEmpty()) {
            return Result.failure(IllegalStateException("In dieser Deezer-Playlist wurden keine Songs gefunden."))
        }

        return Result.success(
            ParsedPlaylistPayload(
                playlistTitle = playlistTitle,
                tracks = collected.values.toList().take(PlaylistParsers.MAX_IMPORT_SONGS)
            )
        )
    }

    private fun fetchAppleMusicPlaylist(url: String): Result<ParsedPlaylistPayload> {
        val html = fetchHtml(url)
            ?: return Result.failure(
                IllegalStateException("Apple-Music-Playlist konnte nicht geladen werden. Stelle sicher, dass der Link öffentlich ist.")
            )

        val parsed = PlaylistParsers.parseAppleMusicHtml(html)
            ?: return Result.failure(
                IllegalStateException(
                    "In dieser Apple-Music-Playlist konnten keine Songs ausgelesen werden. Alternativ kannst du die Titelliste über „CSV / Text“ importieren."
                )
            )

        return Result.success(parsed)
    }

    private fun fetchYouTubePlaylist(
        url: String,
        onPageLoaded: (Int) -> Unit
    ): Result<ParsedPlaylistPayload> {
        val playlistId = youtubeImporter.extractPlaylistId(url)
            ?: return Result.failure(
                IllegalArgumentException("Kein gültiger YouTube- oder YouTube-Music-Playlist-Link erkannt (Parameter list=... fehlt).")
            )

        val (playlistTitle, rawItems) = youtubeImporter.fetchPlaylistTracks(playlistId, onPageLoaded)
            ?: return Result.failure(
                IllegalStateException("YouTube-Playlist konnte nicht geladen werden. Stelle sicher, dass sie öffentlich oder nicht gelistet ist.")
            )

        val tracks = rawItems.distinctBy { it.videoId }.take(PlaylistParsers.MAX_IMPORT_SONGS).map { item ->
            val (artist, title) = youtubeImporter.parseArtistAndTitle(item.rawTitle, item.rawChannel)
            ImportedTrackCandidate(
                title = title,
                artist = artist,
                sourceYear = youtubeImporter.extractYearFromTitle(item.rawTitle),
                youtubeVideoId = item.videoId
            )
        }

        return Result.success(
            ParsedPlaylistPayload(
                playlistTitle = playlistTitle.ifBlank { "YouTube Music Playlist" },
                tracks = tracks
            )
        )
    }

    /**
     * 3-Stage Enrichment & Anti-Best-Of Original Release Year Pipeline.
     */
    internal suspend fun enrichTracks(
        deckId: String,
        candidates: List<ImportedTrackCandidate>,
        onProgress: (ImportProgress) -> Unit
    ): List<Song> {
        val localIndex = buildLocalCatalogIndex(localCatalogProvider())
        val total = candidates.size
        val completed = AtomicInteger(0)

        onProgress(
            ImportProgress(
                isImporting = true,
                stage = "Prüfe Original-Jahre & Hörproben…",
                processed = 0,
                total = total
            )
        )

        val semaphore = Semaphore(4)
        val itunesYearSemaphore = Semaphore(2)

        return coroutineScope {
            candidates.mapIndexed { idx, candidate ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        val song = enrichSingleTrack(
                            songId = "${deckId}_$idx",
                            candidate = candidate,
                            localIndex = localIndex,
                            itunesYearSemaphore = itunesYearSemaphore
                        )
                        val done = completed.incrementAndGet()
                        onProgress(
                            ImportProgress(
                                isImporting = true,
                                stage = "Prüfe Original-Jahre & Hörproben…",
                                processed = done,
                                total = total
                            )
                        )
                        song
                    }
                }
            }.awaitAll()
        }
    }

    internal suspend fun enrichSingleTrack(
        songId: String,
        candidate: ImportedTrackCandidate,
        localIndex: Map<String, Song>,
        itunesYearSemaphore: Semaphore
    ): Song {
        val cleanTitle = itunesClient.cleanBaseTitle(candidate.title).ifBlank { candidate.title }
        val primaryArtist = itunesClient.primaryArtistName(candidate.artist)
        val catalogKey = itunesClient.normalizeTrackKey(candidate.title, candidate.artist)

        // Stage A: Instant 0ms lookup against our 1,765+ verified built-in original songs!
        val localHit = localIndex[catalogKey]
        if (localHit != null) {
            return Song(
                id = songId,
                title = localHit.title,
                artist = localHit.artist,
                year = localHit.year,
                youtubeVideoId = candidate.youtubeVideoId,
                previewUrl = localHit.previewUrl,
                artworkUrl = candidate.artworkUrl ?: localHit.artworkUrl,
                deezerTrackId = localHit.deezerTrackId ?: candidate.deezerTrackId,
                itunesTrackId = localHit.itunesTrackId
            )
        }

        // Stage B: Studio Track & Preview Pinning
        var deezerTrackId: Long? = candidate.deezerTrackId
        var itunesTrackId: Long? = null
        var safePreviewUrl: String? = null
        var artworkUrl: String? = candidate.artworkUrl
        var candidateAlbum = candidate.album
        var candidateYear: Int? = candidate.sourceYear?.takeIf { it in 1939..2026 }

        if (deezerTrackId != null) {
            // Track came directly from Deezer -> fetch 1-to-1 metadata without fuzzy search
            val meta = itunesClient.lookupDeezerTrackInfo(deezerTrackId)
            if (meta != null) {
                if (meta.albumTitle.isNotBlank() && candidateAlbum.isBlank()) {
                    candidateAlbum = meta.albumTitle
                }
                if (meta.artworkUrl != null && artworkUrl == null) {
                    artworkUrl = meta.artworkUrl
                }
                candidateYear = minValidYear(candidateYear, meta.year)
            }
        } else {
            val match = itunesClient.searchTrack(candidate.title, candidate.artist)
            if (match != null) {
                deezerTrackId = match.deezerTrackId
                itunesTrackId = match.itunesTrackId
                artworkUrl = artworkUrl ?: match.artworkUrl
                if (match.album.isNotBlank() && candidateAlbum.isBlank()) {
                    candidateAlbum = match.album
                }
                safePreviewUrl = match.previewUrl?.takeUnless { it.contains("dzcdn.net", ignoreCase = true) }
                candidateYear = minValidYear(candidateYear, match.year)

                if (candidateYear == null && deezerTrackId != null) {
                    val dzMeta = itunesClient.lookupDeezerTrackInfo(deezerTrackId)
                    if (dzMeta != null) {
                        if (dzMeta.albumTitle.isNotBlank() && candidateAlbum.isBlank()) {
                            candidateAlbum = dzMeta.albumTitle
                        }
                        candidateYear = minValidYear(candidateYear, dzMeta.year)
                    }
                }
            }
        }

        // Stage C: Anti-Best-Of Original Release Year Correction
        val looksLikeCompilation = itunesClient.isLikelyCompilationOrRemaster(candidateAlbum, candidate.title)
        val shouldVerifyOriginalYear = looksLikeCompilation || candidateYear == null

        if (shouldVerifyOriginalYear && primaryArtist.isNotBlank()) {
            val earliestItunes = itunesYearSemaphore.withPermit {
                itunesClient.findEarliestItunesReleaseYear(cleanTitle, primaryArtist)
            }
            candidateYear = minValidYear(candidateYear, earliestItunes)

            // If explicitly flagged as a Compilation/Best-Of/Remaster (or still missing year),
            // verify against MusicBrainz first-release-date (rate-limited to 1 req/s).
            if (looksLikeCompilation || candidateYear == null) {
                val mbYear = fetchMusicBrainzYearThrottled(cleanTitle, primaryArtist)
                candidateYear = minValidYear(candidateYear, mbYear)
            }
        }

        val finalYear = (candidateYear ?: 2015).coerceIn(1939, 2026)

        return Song(
            id = songId,
            title = cleanTitle.ifBlank { candidate.title },
            artist = candidate.artist.ifBlank { "Unbekannt" },
            year = finalYear,
            youtubeVideoId = candidate.youtubeVideoId,
            previewUrl = safePreviewUrl,
            artworkUrl = artworkUrl,
            deezerTrackId = deezerTrackId,
            itunesTrackId = itunesTrackId
        )
    }

    internal fun buildLocalCatalogIndex(songs: List<Song>): Map<String, Song> {
        val index = HashMap<String, Song>(songs.size)
        for (s in songs) {
            val key = itunesClient.normalizeTrackKey(s.title, s.artist)
            val existing = index[key]
            // Prefer earliest verified original release year when duplicates appear across built-in decks
            if (existing == null || s.year < existing.year) {
                index[key] = s
            }
        }
        return index
    }

    internal fun selectOriginalReleaseYear(
        sourceYear: Int?,
        albumTitle: String,
        trackTitle: String,
        earliestCatalogYear: Int?,
        musicBrainzYear: Int?
    ): Int? {
        val validSource = sourceYear?.takeIf { it in 1939..2026 }
        val validEarliest = earliestCatalogYear?.takeIf { it in 1939..2026 }
        val validMb = musicBrainzYear?.takeIf { it in 1939..2026 }
        val isComp = itunesClient.isLikelyCompilationOrRemaster(albumTitle, trackTitle)

        // When album is a compilation/Best-Of/Remaster, prefer earliest verified studio year over source year
        if (isComp) {
            val verifiedOriginal = listOfNotNull(validEarliest, validMb).minOrNull()
            if (verifiedOriginal != null) return verifiedOriginal
        }
        return listOfNotNull(validSource, validEarliest, validMb).minOrNull()
    }

    private fun minValidYear(a: Int?, b: Int?): Int? {
        val va = a?.takeIf { it in 1939..2026 }
        val vb = b?.takeIf { it in 1939..2026 }
        return listOfNotNull(va, vb).minOrNull()
    }

    private suspend fun fetchMusicBrainzYearThrottled(title: String, artist: String): Int? {
        return musicBrainzMutex.withLock {
            val now = System.currentTimeMillis()
            val waitMs = 1_050L - (now - lastMusicBrainzCallMs)
            if (waitMs > 0) delay(waitMs)
            lastMusicBrainzCallMs = System.currentTimeMillis()
            youtubeImporter.fetchMusicBrainzYear(title, artist)
        }
    }

    private fun isShortRedirectUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("spotify.link/") ||
            lower.contains("deezer.page.link/") ||
            lower.contains("link.deezer.com/")
    }

    private fun resolveFinalUrl(url: String): String? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", DESKTOP_USER_AGENT)
            .build()
        return runCatching {
            client.newCall(req).execute().use { resp ->
                resp.request.url.toString()
            }
        }.getOrNull()
    }

    private fun fetchHtml(url: String): String? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", DESKTOP_USER_AGENT)
            .header("Accept-Language", "de-DE,de;q=0.9,en-US;q=0.8,en;q=0.7")
            .build()
        return runCatching {
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull()
    }

    private fun fetchJson(url: String): String? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "TuneLineAndroid/1.0")
            .build()
        return runCatching {
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull()
    }

    companion object {
        private const val DESKTOP_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36"
    }
}
