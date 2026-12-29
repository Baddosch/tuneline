package com.example.data

import com.example.model.DeckSource
import com.example.model.ImportProgress
import com.example.model.PlaylistDeck
import com.example.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class ItunesTrackMatch(
    val title: String,
    val artist: String,
    val year: Int?,
    val previewUrl: String?,
    val artworkUrl: String?,
    val deezerTrackId: Long? = null,
    val itunesTrackId: Long? = null,
    val album: String = ""
)

data class DeezerTrackMeta(
    val year: Int?,
    val albumTitle: String,
    val artworkUrl: String?,
    val previewUrl: String?
)

internal data class CandidateTrack(
    val title: String,
    val artist: String,
    val album: String,
    val year: Int?,
    val previewUrl: String?,
    val artworkUrl: String?,
    val deezerTrackId: Long? = null,
    val itunesTrackId: Long? = null
)

class ItunesSearchClient(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()
) {
    /**
     * Exact 1-to-1 lookup for a pinned Deezer track ID -> returns a fresh, signed 30s MP3 preview URL.
     * Never performs fuzzy search, eliminating wrong-song or wrong-version playback.
     */
    suspend fun lookupDeezerTrackPreview(deezerTrackId: Long): String? = withContext(Dispatchers.IO) {
        if (deezerTrackId <= 0L) return@withContext null
        val url = "https://api.deezer.com/track/$deezerTrackId"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "TuneLineAndroid/1.0")
            .build()
        for (attempt in 0..2) {
            val body = runCatching {
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string() else null
                }
            }.getOrNull()
            if (!body.isNullOrBlank()) {
                val obj = runCatching { JSONObject(body) }.getOrNull()
                val errCode = obj?.optJSONObject("error")?.optInt("code", 0) ?: 0
                if (errCode == 4) {
                    Thread.sleep(700L * (attempt + 1))
                    continue
                }
                val preview = obj?.optString("preview")?.ifBlank { null }
                if (!preview.isNullOrBlank()) return@withContext preview
                return@withContext null
            }
            Thread.sleep(400L * (attempt + 1))
        }
        null
    }

    /**
     * Exact 1-to-1 lookup for a pinned Deezer track's release metadata (year, album, artwork, preview).
     */
    suspend fun lookupDeezerTrackInfo(deezerTrackId: Long): DeezerTrackMeta? = withContext(Dispatchers.IO) {
        if (deezerTrackId <= 0L) return@withContext null
        val url = "https://api.deezer.com/track/$deezerTrackId"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "TuneLineAndroid/1.0")
            .build()
        for (attempt in 0..1) {
            val body = runCatching {
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string() else null
                }
            }.getOrNull() ?: return@withContext null
            val obj = runCatching { JSONObject(body) }.getOrNull() ?: return@withContext null
            if (obj.optJSONObject("error")?.optInt("code", 0) == 4) {
                Thread.sleep(700L * (attempt + 1))
                continue
            }
            val trackYear = obj.optString("release_date").take(4).toIntOrNull()?.takeIf { it in 1920..2026 }
            val albumObj = obj.optJSONObject("album")
            val albumYear = albumObj?.optString("release_date")?.take(4)?.toIntOrNull()?.takeIf { it in 1920..2026 }
            val albumTitle = albumObj?.optString("title").orEmpty()
            val artwork = albumObj?.optString("cover_medium")?.ifBlank { null }
            val preview = obj.optString("preview")?.ifBlank { null }
            return@withContext DeezerTrackMeta(
                year = listOfNotNull(trackYear, albumYear).minOrNull(),
                albumTitle = albumTitle,
                artworkUrl = artwork,
                previewUrl = preview
            )
        }
        null
    }

    /**
     * Exact 1-to-1 lookup for a pinned Deezer track's release year (used during playlist import).
     */
    suspend fun lookupDeezerTrackReleaseYear(deezerTrackId: Long): Int? =
        lookupDeezerTrackInfo(deezerTrackId)?.year

    /**
     * Queries iTunes for all verified studio matches of a track and returns the earliest
     * plausible release year (filtering out compilations/Best-Of/Remasters when a regular release exists).
     */
    suspend fun findEarliestItunesReleaseYear(title: String, artist: String): Int? = withContext(Dispatchers.IO) {
        val cleanedTitle = cleanSearchTerm(title)
        val cleanedArtist = cleanSearchTerm(artist)
        val reqBaseTitle = stripVersionSuffixes(cleanedTitle).ifBlank { cleanedTitle }
        val primaryArtist = splitArtists(cleanedArtist).firstOrNull().orEmpty()
        val query = listOf(primaryArtist.ifBlank { cleanedArtist }, reqBaseTitle)
            .filter { it.isNotBlank() }
            .joinToString(" ")
        if (query.isBlank()) return@withContext null

        val candidates = queryItunes(query, country = "DE", limit = 25)
        val verified = candidates.filter { c ->
            c.year != null &&
                c.year in 1939..2026 &&
                scoreCandidate(
                    reqTitle = cleanedTitle,
                    reqArtist = cleanedArtist,
                    preferredYear = null,
                    candidate = c,
                    requirePlayablePreview = false
                ) != null
        }
        if (verified.isEmpty()) return@withContext null

        val nonCompilationYears = verified
            .filterNot { isLikelyCompilationOrRemaster(it.album, it.title) }
            .mapNotNull { it.year }
        (nonCompilationYears.minOrNull() ?: verified.mapNotNull { it.year }.minOrNull())
    }

    /**
     * Exact 1-to-1 lookup for a pinned iTunes track ID -> returns verified M4A preview URL.
     */
    suspend fun lookupItunesTrackPreview(itunesTrackId: Long): String? = withContext(Dispatchers.IO) {
        if (itunesTrackId <= 0L) return@withContext null
        for (country in listOf("DE", "US")) {
            val url = "https://itunes.apple.com/lookup?id=$itunesTrackId&country=$country"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "TuneLineAndroid/1.0")
                .build()
            val body = runCatching {
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string() else null
                }
            }.getOrNull() ?: continue
            val results = runCatching { JSONObject(body).optJSONArray("results") }.getOrNull() ?: continue
            for (i in 0 until results.length()) {
                val preview = results.optJSONObject(i)?.optString("previewUrl")?.ifBlank { null }
                if (!preview.isNullOrBlank()) return@withContext preview
            }
        }
        null
    }
    suspend fun searchTrack(
        title: String,
        artist: String,
        preferredYear: Int? = null,
        requirePlayablePreview: Boolean = false
    ): ItunesTrackMatch? = withContext(Dispatchers.IO) {
        val cleanedTitle = cleanSearchTerm(title)
        val cleanedArtist = cleanSearchTerm(artist)
        val reqBaseTitle = stripVersionSuffixes(cleanedTitle).ifBlank { cleanedTitle }
        if (reqBaseTitle.isBlank() && cleanedArtist.isBlank()) return@withContext null

        val primaryArtist = splitArtists(cleanedArtist).firstOrNull().orEmpty()

        var bestScore = Int.MIN_VALUE
        var bestCandidate: CandidateTrack? = null

        fun consider(candidates: List<CandidateTrack>) {
            for (c in candidates) {
                val sc = scoreCandidate(
                    reqTitle = cleanedTitle,
                    reqArtist = cleanedArtist,
                    preferredYear = preferredYear,
                    candidate = c,
                    requirePlayablePreview = requirePlayablePreview
                ) ?: continue
                if (sc > bestScore) {
                    bestScore = sc
                    bestCandidate = c
                }
            }
        }

        fun hasHighConfidencePlayable(): Boolean =
            bestCandidate?.previewUrl != null && bestScore >= HIGH_CONFIDENCE_THRESHOLD

        // Stage 1: Deezer public 30s MP3 preview API (high throughput: 50 req / 5s, strictly verified!)
        val fullQuery = listOf(cleanedArtist, reqBaseTitle).filter { it.isNotBlank() }.joinToString(" ")
        val deezerStructured = if (primaryArtist.isNotBlank() && reqBaseTitle.isNotBlank()) {
            "artist:\"$primaryArtist\" track:\"$reqBaseTitle\""
        } else {
            fullQuery
        }
        consider(queryDeezer(deezerStructured, limit = 15))

        // Stage 2: Plain Deezer query if structured quote syntax missed punctuation/collaboration variants
        if (!hasHighConfidencePlayable()) {
            val plainQ = listOf(primaryArtist.ifBlank { cleanedArtist }, reqBaseTitle)
                .filter { it.isNotBlank() }
                .joinToString(" ")
            if (plainQ.isNotBlank()) {
                consider(queryDeezer(plainQ, limit = 15))
            }
        }

        // Stage 3: iTunes DE storefront fallback (also supplies release year when Deezer search lacks it)
        if (!hasHighConfidencePlayable()) {
            consider(queryItunes(fullQuery, country = "DE", limit = 20))
            if (!hasHighConfidencePlayable() && primaryArtist.isNotBlank() && !primaryArtist.equals(cleanedArtist, ignoreCase = true)) {
                consider(queryItunes("$primaryArtist $reqBaseTitle", country = "DE", limit = 20))
            }
        }

        // Stage 4: iTunes US storefront fallback for rare US-catalog-only tracks
        if (!hasHighConfidencePlayable()) {
            val usQuery = listOf(primaryArtist.ifBlank { cleanedArtist }, reqBaseTitle)
                .filter { it.isNotBlank() }
                .joinToString(" ")
            consider(queryItunes(usQuery, country = "US", limit = 15))
        }

        bestCandidate?.let {
            ItunesTrackMatch(
                title = it.title,
                artist = it.artist,
                year = it.year ?: preferredYear,
                previewUrl = it.previewUrl,
                artworkUrl = it.artworkUrl,
                deezerTrackId = it.deezerTrackId,
                itunesTrackId = it.itunesTrackId,
                album = it.album
            )
        }
    }

    private fun queryItunes(query: String, country: String, limit: Int): List<CandidateTrack> {
        if (query.isBlank()) return emptyList()
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://itunes.apple.com/search?term=$encoded&country=$country&media=music&entity=song&limit=$limit"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "TuneLineAndroid/1.0")
            .build()

        val body = runCatching {
            client.newCall(request).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull() ?: return emptyList()

        val results = runCatching { JSONObject(body).optJSONArray("results") }.getOrNull()
            ?: return emptyList()

        return buildList {
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val trackName = item.optString("trackName")
                val artistName = item.optString("artistName")
                if (trackName.isBlank() || artistName.isBlank()) continue
                val albumName = item.optString("collectionName")
                val preview = item.optString("previewUrl").ifBlank { null }
                val artwork = item.optString("artworkUrl100").replace("100x100", "300x300").ifBlank { null }
                val year = item.optString("releaseDate").take(4).toIntOrNull()?.takeIf { it in 1920..2026 }
                val trackId = item.optLong("trackId", 0L).takeIf { it > 0L }
                add(CandidateTrack(trackName, artistName, albumName, year, preview, artwork, itunesTrackId = trackId))
            }
        }
    }

    private fun queryDeezer(query: String, limit: Int): List<CandidateTrack> {
        if (query.isBlank()) return emptyList()
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://api.deezer.com/search?q=$encoded&limit=$limit"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "TuneLineAndroid/1.0")
            .build()

        var jsonObj: JSONObject? = null
        for (attempt in 0..2) {
            val body = runCatching {
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string() else null
                }
            }.getOrNull()
            if (!body.isNullOrBlank()) {
                val parsed = runCatching { JSONObject(body) }.getOrNull()
                if (parsed?.optJSONObject("error")?.optInt("code", 0) == 4) {
                    Thread.sleep(900L * (attempt + 1))
                    continue
                }
                jsonObj = parsed
                break
            }
            Thread.sleep(400L * (attempt + 1))
        }

        val data = jsonObj?.optJSONArray("data") ?: return emptyList()

        return buildList {
            for (i in 0 until data.length()) {
                val item = data.optJSONObject(i) ?: continue
                val trackTitle = item.optString("title").ifBlank { item.optString("title_short") }
                val artistName = item.optJSONObject("artist")?.optString("name").orEmpty()
                val albumObj = item.optJSONObject("album")
                val albumTitle = albumObj?.optString("title").orEmpty()
                val artwork = albumObj?.optString("cover_medium")?.ifBlank { null }
                val preview = item.optString("preview").ifBlank { null }
                val deezerId = item.optLong("id", 0L).takeIf { it > 0L }
                if (trackTitle.isBlank() || artistName.isBlank()) continue
                add(CandidateTrack(trackTitle, artistName, albumTitle, null, preview, artwork, deezerTrackId = deezerId))
            }
        }
    }

    internal fun scoreCandidate(
        reqTitle: String,
        reqArtist: String,
        preferredYear: Int?,
        candidate: CandidateTrack,
        requirePlayablePreview: Boolean = true
    ): Int? {
        if (requirePlayablePreview && candidate.previewUrl.isNullOrBlank()) return null

        val reqBase = stripVersionSuffixes(reqTitle).ifBlank { reqTitle }
        val candBase = stripVersionSuffixes(candidate.title).ifBlank { candidate.title }

        val normReqBase = normalize(reqBase)
        val normCandBase = normalize(candBase)
        val normReqFull = normalize(reqTitle)
        val normCandFull = normalize(candidate.title)

        // 1. Strict Title Verification (prevents jumping to completely different songs!)
        val reqTokens = tokenize(reqBase)
        val candTokens = tokenize(candBase)
        val titleScore = when {
            normReqBase.isNotEmpty() && (normCandBase == normReqBase || normCandFull == normReqFull) -> 100
            reqTokens.size == 1 -> {
                // Single-word titles (e.g. "One", "Stay", "Time") require exact token match
                if (candTokens == reqTokens) 95 else return null
            }
            reqTokens.isNotEmpty() && candTokens.isNotEmpty() -> {
                val reqSet = reqTokens.toSet()
                val candSet = candTokens.toSet()
                val overlap = reqSet.intersect(candSet).size.toDouble()
                val recall = overlap / reqSet.size
                val precision = overlap / candSet.size
                when {
                    recall >= 0.99 && precision >= 0.65 -> 85
                    recall >= 0.75 && precision >= 0.55 -> 65
                    else -> return null
                }
            }
            else -> return null
        }

        // 2. Strict Artist Verification (check artist field + explicit feat. credit, NEVER "Org.:" or tribute!)
        val reqArtists = splitArtists(reqArtist).filterNot { it.equals("Unbekannt", ignoreCase = true) }
        val artistScore = if (reqArtists.isEmpty()) {
            40
        } else {
            val candArtists = splitArtists(candidate.artist).toMutableList()
            val featMatch = FEAT_EXTRACT_REGEX.find(candidate.title)
            if (featMatch != null) {
                candArtists.addAll(splitArtists(featMatch.groupValues[1]))
            }
            val matchedCount = reqArtists.count { ra -> candArtists.any { ca -> artistsMatch(ra, ca) } }
            if (matchedCount == 0) return null
            when {
                matchedCount == reqArtists.size -> 85
                artistsMatch(reqArtists.first(), candArtists.firstOrNull().orEmpty()) -> 75
                else -> 65
            }
        }

        // 3. Hard-reject Karaoke, Tribute, Cover, Lullaby, Sound-Alike, Backing Track fakes
        val combinedMeta = "${candidate.title} ${candidate.artist} ${candidate.album}"
        val reqCombined = "$reqTitle $reqArtist"
        if (FAKE_COVER_REGEX.containsMatchIn(combinedMeta) && !FAKE_COVER_REGEX.containsMatchIn(reqCombined)) {
            return null
        }

        // 4. Heavy penalty for alternate versions (Live, Remix, Acoustic, Instrumental, Sped Up, Medley...)
        var versionPenalty = 0
        if (ALT_VERSION_REGEX.containsMatchIn(candidate.title) && !ALT_VERSION_REGEX.containsMatchIn(reqTitle)) {
            versionPenalty -= 80
        }
        if (ALT_VERSION_REGEX.containsMatchIn(candidate.album) && !ALT_VERSION_REGEX.containsMatchIn(reqTitle)) {
            versionPenalty -= 35
        }

        // 5. Studio original cleanliness preference
        val cleanBonus = when {
            normCandFull == normReqFull -> 20
            normCandBase == normReqBase && !candidate.title.contains('(') && !candidate.title.contains('[') -> 12
            else -> 0
        }

        // 6. Release year affinity
        val yearBonus = when {
            preferredYear != null && candidate.year != null -> {
                val diff = kotlin.math.abs(candidate.year - preferredYear)
                when {
                    diff <= 1 -> 20
                    diff <= 3 -> 14
                    diff <= 8 -> 6
                    else -> 0
                }
            }
            candidate.year != null -> ((2027 - candidate.year) / 10).coerceIn(0, 10)
            else -> 0
        }

        val previewBonus = if (!requirePlayablePreview && !candidate.previewUrl.isNullOrBlank()) 50 else 0
        val total = titleScore + artistScore + versionPenalty + cleanBonus + yearBonus + previewBonus

        // Reject severely degraded mismatching versions (e.g. live remix album + weak match)
        val minAccepted = if (requirePlayablePreview) MIN_PLAYABLE_SCORE else MIN_METADATA_SCORE
        return if (total >= minAccepted) total else null
    }

    private fun artistsMatch(a1: String, a2: String): Boolean {
        val n1 = normalize(stripLeadingArticle(a1))
        val n2 = normalize(stripLeadingArticle(a2))
        if (n1.isEmpty() || n2.isEmpty()) return false
        if (n1 == n2) return true

        val stopWords = setOf("the", "die", "der", "das")
        val t1 = tokenize(a1).filterNot { it in stopWords }.toSet()
        val t2 = tokenize(a2).filterNot { it in stopWords }.toSet()
        if (t1.isEmpty() || t2.isEmpty()) return false
        val overlap = t1.intersect(t2).size.toDouble()
        return (overlap / t1.size >= 0.75 && overlap / t2.size >= 0.60)
    }

    private fun stripLeadingArticle(s: String): String =
        s.trim().replace(Regex("^(the|die|der|das)\\s+", RegexOption.IGNORE_CASE), "")

    private fun splitArtists(raw: String): List<String> =
        raw.split(ARTIST_SPLIT_REGEX)
            .map { it.trim() }
            .filter { it.isNotBlank() }

    private fun cleanSearchTerm(raw: String): String {
        return raw
            .replace(Regex("\\s*\\([^)]*(official|video|audio|lyric|hd|4k|hq|visualizer|topic|mv)[^)]*\\)", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s*\\[[^\\]]*(official|video|audio|lyric|hd|4k|hq|visualizer|topic|mv)[^\\]]*\\]", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s*-\\s*Topic$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun stripVersionSuffixes(raw: String): String {
        return raw
            .replace(VERSION_PAREN_REGEX, "")
            .replace(VERSION_DASH_REGEX, "")
            .replace(Regex("\\s*(feat\\.|ft\\.|featuring)\\s+.*$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun foldDiacritics(s: String): String {
        val pre = s.lowercase().replace("ß", "ss")
        val nfd = java.text.Normalizer.normalize(pre, java.text.Normalizer.Form.NFD)
        return DIACRITICS_REGEX.replace(nfd, "")
    }

    private fun normalize(s: String): String =
        NON_ALNUM_REGEX.replace(foldDiacritics(s), "")

    private fun tokenize(s: String): List<String> {
        val withoutApostrophes = foldDiacritics(s).replace(Regex("['’`]"), "")
        return TOKEN_SPLIT_REGEX.split(withoutApostrophes).filter { it.isNotBlank() }
    }

    internal fun normalizeTrackKey(title: String, artist: String): String {
        val baseTitle = normalize(stripVersionSuffixes(cleanSearchTerm(title)).ifBlank { title })
        val primaryArtist = normalize(stripLeadingArticle(splitArtists(cleanSearchTerm(artist)).firstOrNull().orEmpty()))
        return "$primaryArtist::$baseTitle"
    }

    internal fun cleanBaseTitle(raw: String): String =
        stripVersionSuffixes(cleanSearchTerm(raw)).ifBlank { cleanSearchTerm(raw) }

    internal fun primaryArtistName(raw: String): String =
        splitArtists(cleanSearchTerm(raw)).firstOrNull().orEmpty().ifBlank { cleanSearchTerm(raw) }

    internal fun isLikelyCompilationOrRemaster(album: String, title: String = ""): Boolean {
        val combined = "$album $title"
        return COMPILATION_OR_REMASTER_REGEX.containsMatchIn(combined)
    }

    companion object {
        private const val HIGH_CONFIDENCE_THRESHOLD = 175
        private const val MIN_PLAYABLE_SCORE = 95
        private const val MIN_METADATA_SCORE = 95

        private val DIACRITICS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")
        private val NON_ALNUM_REGEX = Regex("[^a-z0-9]")
        private val TOKEN_SPLIT_REGEX = Regex("[^a-z0-9]+")
        private val ARTIST_SPLIT_REGEX = Regex(
            "\\s*(?:&|,|/|feat\\.|ft\\.|featuring|\\bx\\b|\\band\\b|\\bund\\b|\\bmit\\b|\\bvs\\.?\\b|\\+)\\s*",
            RegexOption.IGNORE_CASE
        )
        private val FEAT_EXTRACT_REGEX = Regex("(?:feat\\.|ft\\.|featuring)\\s+([^)\\]]+)", RegexOption.IGNORE_CASE)
        private val VERSION_PAREN_REGEX = Regex(
            "\\s*[(\\[][^)\\]]*(remaster|single|album|radio|version|edit|mix|remix|live|acoustic|unplugged|feat\\.|ft\\.|featuring|mono|stereo|deluxe|bonus|original|explicit|clean|instrumental)[^)\\]]*[)\\]]",
            RegexOption.IGNORE_CASE
        )
        private val VERSION_DASH_REGEX = Regex(
            "\\s*-\\s*(remaster|single|album|radio|live|acoustic|remix|version|edit|original|20\\d\\d|19\\d\\d).*$",
            RegexOption.IGNORE_CASE
        )
        private val FAKE_COVER_REGEX = Regex(
            "\\b(karaoke|tribute|made famous|in the style of|originally performed|org\\.:?|sound-?alike|lullaby|music box|8-?bit|ringtone|backing track|minus one|kidz? bop|parody|parodie|cover version|workout|minions|chipmunks)\\b",
            RegexOption.IGNORE_CASE
        )
        private val ALT_VERSION_REGEX = Regex(
            "(\\b(remix|rmx|club mix|dub mix|dance mix|extended|mashup|megamix|medley|bootleg|hardstyle|techno|instrumental|acoustic|unplugged|piano version|guitar version|orchestral|symphonic|a ?cappella|sped up|slowed|nightcore|lo-?fi|demo|re-?recorded|commentary|interview|bassflow|radio/video mix)\\b|\\(\\s*live\\b|\\[\\s*live\\b|-\\s*live\\b|\\blive\\s+(at|in|from|version|konzert|session|olympiahalle|tour|recording|edit)\\b)",
            RegexOption.IGNORE_CASE
        )
        private val COMPILATION_OR_REMASTER_REGEX = Regex(
            "\\b(greatest hits|best of|the best|anthology|collection|essential|ultimate|remaster(?:ed)?|anniversary|deluxe edition|expanded edition|super deluxe|bravo hits|fetenhits|ballermann|now that'?s what i call|superhits|100 hits|top hits|party hits|hit-?mix|chart hits|radio hits|greatest|gold|platinum|definitive|very best|complete|singles|classics|retro|throwback|oldies|memories|80s|90s|2000s|sampler|compilation|various artists|all-?time|kult-?hits|mega ?hits|pop classics|rock classics)\\b",
            RegexOption.IGNORE_CASE
        )
    }
}

class YouTubePlaylistImporter(
    private val itunesClient: ItunesSearchClient = ItunesSearchClient(),
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
) {
    internal data class RawYouTubeItem(
        val videoId: String,
        val rawTitle: String,
        val rawChannel: String
    )

    internal data class BrowsePageResult(
        val playlistTitle: String?,
        val items: List<RawYouTubeItem>,
        val continuationTokens: List<String>
    )

    fun extractPlaylistId(input: String): String? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null
        val listParam = Regex("[?&]list=([A-Za-z0-9_-]+)").find(trimmed)?.groupValues?.get(1)
        if (!listParam.isNullOrBlank()) return listParam
        // Bare playlist ID support (e.g. PL..., OLAK5uy_..., RDCLAK...)
        if (Regex("^[A-Za-z0-9_-]{12,64}$").matches(trimmed)) return trimmed
        return null
    }

    suspend fun importPlaylist(
        rawUrl: String,
        onProgress: (ImportProgress) -> Unit
    ): Result<PlaylistDeck> = withContext(Dispatchers.IO) {
        val playlistId = extractPlaylistId(rawUrl)
            ?: return@withContext Result.failure(
                IllegalArgumentException("Kein gültiger YouTube- oder YouTube-Music-Playlist-Link erkannt (Parameter list=... fehlt).")
            )

        onProgress(
            ImportProgress(
                isImporting = true,
                stage = "Lade YouTube-Music-Playlist…",
                processed = 0,
                total = 0
            )
        )

        val (playlistTitle, rawItems) = fetchPlaylistTracks(playlistId) { loadedSoFar ->
            onProgress(
                ImportProgress(
                    isImporting = true,
                    stage = "Lade YouTube-Playlist… ($loadedSoFar Songs gefunden)",
                    processed = loadedSoFar,
                    total = 0
                )
            )
        }
            ?: return@withContext Result.failure(
                IllegalStateException("Playlist konnte nicht geladen werden. Stelle sicher, dass sie öffentlich oder nicht gelistet ist.")
            )

        if (rawItems.isEmpty()) {
            return@withContext Result.failure(
                IllegalStateException("In dieser Playlist wurden keine abspielbaren Songs gefunden.")
            )
        }

        val cappedItems = rawItems.distinctBy { it.videoId }.take(MAX_IMPORT_SONGS)
        val total = cappedItems.size
        val completed = AtomicInteger(0)

        onProgress(
            ImportProgress(
                isImporting = true,
                stage = "Ermittle Erscheinungsjahre & Hörproben…",
                processed = 0,
                total = total
            )
        )

        val semaphore = Semaphore(4)
        val deckId = "yt_${UUID.randomUUID().toString().take(8)}"

        val songs = coroutineScope {
            cappedItems.mapIndexed { idx, item ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        val (parsedArtist, parsedTitle) = parseArtistAndTitle(item.rawTitle, item.rawChannel)
                        val match = itunesClient.searchTrack(parsedTitle, parsedArtist)
                        val deezerYear = if (match?.year == null && match?.deezerTrackId != null) {
                            itunesClient.lookupDeezerTrackReleaseYear(match.deezerTrackId)
                        } else null
                        val resolvedYear = match?.year
                            ?: deezerYear
                            ?: extractYearFromTitle(item.rawTitle)
                            ?: fetchMusicBrainzYear(parsedTitle, parsedArtist)
                            ?: 2015

                        val done = completed.incrementAndGet()
                        onProgress(
                            ImportProgress(
                                isImporting = true,
                                stage = "Ermittle Erscheinungsjahre & Hörproben…",
                                processed = done,
                                total = total
                            )
                        )
                        // Avoid persisting expiring dzcdn URLs — keep permanent deezerTrackId instead!
                        val safeSavedPreview = match?.previewUrl?.takeUnless {
                            it.contains("dzcdn.net", ignoreCase = true)
                        }
                        Song(
                            id = "${deckId}_$idx",
                            title = match?.title?.takeIf { it.isNotBlank() && parsedTitle.length < 3 } ?: parsedTitle,
                            artist = parsedArtist.ifBlank { match?.artist ?: "Unbekannt" },
                            year = resolvedYear.coerceIn(1939, 2026),
                            youtubeVideoId = item.videoId,
                            previewUrl = safeSavedPreview,
                            artworkUrl = match?.artworkUrl,
                            deezerTrackId = match?.deezerTrackId,
                            itunesTrackId = match?.itunesTrackId
                        )
                    }
                }
            }.awaitAll()
        }

        val deck = PlaylistDeck(
            id = deckId,
            name = playlistTitle.ifBlank { "YouTube Music Playlist" },
            subtitle = "${songs.size} Songs importiert · YouTube Music",
            accentHex = "#EC4899",
            badgeIcon = "youtube",
            source = DeckSource.YOUTUBE_MUSIC,
            sourceUrl = "https://music.youtube.com/playlist?list=$playlistId",
            songs = songs
        )

        Result.success(deck)
    }

    internal fun fetchPlaylistTracks(
        playlistId: String,
        onPageLoaded: (Int) -> Unit = {}
    ): Pair<String, List<RawYouTubeItem>>? {
        // Primary: YouTube Music Browse API (WEB_REMIX) with full continuation pagination up to 500 songs!
        val ytmResult = fetchViaBrowseApi(
            endpoint = "https://music.youtube.com/youtubei/v1/browse?prettyPrint=false",
            origin = "https://music.youtube.com",
            clientName = "WEB_REMIX",
            clientVersion = "1.20250601.01.00",
            playlistId = playlistId,
            onPageLoaded = onPageLoaded
        )
        if (ytmResult != null && ytmResult.second.isNotEmpty()) {
            return ytmResult
        }

        // Secondary: Standard YouTube Browse API (WEB) with full continuation pagination
        val ytWebResult = fetchViaBrowseApi(
            endpoint = "https://www.youtube.com/youtubei/v1/browse?prettyPrint=false",
            origin = "https://www.youtube.com",
            clientName = "WEB",
            clientVersion = "2.20250601.00.00",
            playlistId = playlistId,
            onPageLoaded = onPageLoaded
        )
        if (ytWebResult != null && ytWebResult.second.isNotEmpty()) {
            return ytWebResult
        }

        // Tertiary: fetch YouTube playlist HTML and parse ytInitialData
        val htmlUrl = "https://www.youtube.com/playlist?list=$playlistId&hl=en"
        val req = Request.Builder()
            .url(htmlUrl)
            .header(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36"
            )
            .header("Cookie", "CONSENT=YES+cb.20230501-01-p0.en+FX+999")
            .header("Accept-Language", "en-US,en;q=0.9")
            .build()

        val html = runCatching {
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull()

        if (!html.isNullOrBlank()) {
            val parsed = parseYtInitialData(html)
            if (parsed != null && parsed.second.isNotEmpty()) {
                return parsed
            }
        }

        // Last-resort emergency fallback: YouTube public Atom/RSS feed (capped at 15 items by YouTube)
        val feedUrl = "https://www.youtube.com/feeds/videos.xml?playlist_id=$playlistId"
        val feedReq = Request.Builder()
            .url(feedUrl)
            .header("User-Agent", "TuneLineAndroid/1.0")
            .build()
        val xml = runCatching {
            client.newCall(feedReq).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull() ?: return null

        val feedTitle = Regex("<title>([^<]+)</title>").find(xml)?.groupValues?.get(1) ?: "YouTube Playlist"
        val entries = Regex("<entry>([\\s\\S]*?)</entry>").findAll(xml).mapNotNull { match ->
            val block = match.groupValues[1]
            val vid = Regex("<yt:videoId>([^<]+)</yt:videoId>").find(block)?.groupValues?.get(1) ?: return@mapNotNull null
            val title = Regex("<title>([^<]+)</title>").find(block)?.groupValues?.get(1) ?: return@mapNotNull null
            val author = Regex("<author>\\s*<name>([^<]+)</name>").find(block)?.groupValues?.get(1) ?: ""
            RawYouTubeItem(vid, decodeXmlEntities(title), decodeXmlEntities(author))
        }.toList()

        return if (entries.isNotEmpty()) decodeXmlEntities(feedTitle) to entries else null
    }

    private fun fetchViaBrowseApi(
        endpoint: String,
        origin: String,
        clientName: String,
        clientVersion: String,
        playlistId: String,
        onPageLoaded: (Int) -> Unit
    ): Pair<String, List<RawYouTubeItem>>? {
        val contextObj = JSONObject().put(
            "client",
            JSONObject()
                .put("clientName", clientName)
                .put("clientVersion", clientVersion)
                .put("hl", "en")
                .put("gl", "DE")
        )

        val browseId = if (playlistId.startsWith("VL")) playlistId else "VL$playlistId"
        val collected = LinkedHashMap<String, RawYouTubeItem>()
        val seenTokens = HashSet<String>()
        var resolvedTitle: String? = null

        var payload = JSONObject()
            .put("context", contextObj)
            .put("browseId", browseId)

        for (page in 1..MAX_BROWSE_PAGES) {
            val bodyStr = postJson(endpoint, origin, payload.toString()) ?: break
            val root = runCatching { JSONObject(bodyStr) }.getOrNull() ?: break
            val parsed = parseBrowsePageJson(root)

            if (resolvedTitle.isNullOrBlank() && !parsed.playlistTitle.isNullOrBlank()) {
                resolvedTitle = parsed.playlistTitle
            }
            for (item in parsed.items) {
                if (!collected.containsKey(item.videoId)) {
                    collected[item.videoId] = item
                }
            }
            onPageLoaded(collected.size)

            if (collected.size >= MAX_IMPORT_SONGS) break

            val nextToken = parsed.continuationTokens.firstOrNull { it.isNotBlank() && it !in seenTokens }
                ?: break
            seenTokens.add(nextToken)
            payload = JSONObject()
                .put("context", contextObj)
                .put("continuation", nextToken)
        }

        if (collected.isEmpty()) return null
        return (resolvedTitle?.ifBlank { null } ?: "YouTube Music Playlist") to collected.values.toList()
    }

    private fun postJson(url: String, origin: String, jsonBody: String): String? {
        val req = Request.Builder()
            .url(url)
            .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36"
            )
            .header("Origin", origin)
            .header("Referer", "$origin/")
            .header("Accept-Language", "en-US,en;q=0.9")
            .build()

        return runCatching {
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull()
    }

    internal fun parseBrowsePageJson(root: JSONObject): BrowsePageResult {
        val items = mutableListOf<RawYouTubeItem>()
        val tokens = mutableListOf<String>()
        var title: String? = root.optJSONObject("metadata")
            ?.optJSONObject("playlistMetadataRenderer")
            ?.optString("title")
            ?.ifBlank { null }
            ?: root.optJSONObject("header")
                ?.optJSONObject("playlistHeaderRenderer")
                ?.optJSONObject("title")
                ?.let { extractRunsOrSimpleText(it) }
                ?.ifBlank { null }

        fun walk(node: Any?) {
            when (node) {
                is JSONObject -> {
                    if (title.isNullOrBlank()) {
                        node.optJSONObject("musicResponsiveHeaderRenderer")?.let { hdr ->
                            val t = extractRunsOrSimpleText(hdr.optJSONObject("title")).trim()
                            if (t.isNotBlank()) title = t
                        }
                        node.optJSONObject("musicDetailHeaderRenderer")?.let { hdr ->
                            val t = extractRunsOrSimpleText(hdr.optJSONObject("title")).trim()
                            if (t.isNotBlank()) title = t
                        }
                    }

                    val musicItem = node.optJSONObject("musicResponsiveListItemRenderer")
                    if (musicItem != null) {
                        extractMusicResponsiveItem(musicItem)?.let { items.add(it) }
                        return
                    }

                    val videoItem = node.optJSONObject("playlistVideoRenderer")
                    if (videoItem != null) {
                        val videoId = videoItem.optString("videoId")
                        val itemTitle = extractRunsOrSimpleText(videoItem.optJSONObject("title"))
                        val channel = extractRunsOrSimpleText(videoItem.optJSONObject("shortBylineText"))
                        if (isValidYouTubeItem(videoId, itemTitle)) {
                            items.add(RawYouTubeItem(videoId, itemTitle, channel))
                        }
                        return
                    }

                    node.optJSONObject("continuationCommand")?.optString("token")?.takeIf { it.isNotBlank() }?.let {
                        tokens.add(it)
                    }
                    node.optJSONObject("nextContinuationData")?.optString("continuation")?.takeIf { it.isNotBlank() }?.let {
                        tokens.add(it)
                    }

                    val keys = node.keys()
                    while (keys.hasNext()) {
                        walk(node.opt(keys.next()))
                    }
                }
                is JSONArray -> {
                    for (i in 0 until node.length()) {
                        walk(node.opt(i))
                    }
                }
            }
        }

        walk(root)
        return BrowsePageResult(title, items, tokens.distinct())
    }

    private fun extractMusicResponsiveItem(renderer: JSONObject): RawYouTubeItem? {
        val videoId = renderer.optJSONObject("playlistItemData")?.optString("videoId")?.ifBlank { null }
            ?: renderer.optJSONObject("overlay")
                ?.optJSONObject("musicItemThumbnailOverlayRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("musicPlayButtonRenderer")
                ?.optJSONObject("playNavigationEndpoint")
                ?.optJSONObject("watchEndpoint")
                ?.optString("videoId")
                ?.ifBlank { null }
            ?: return null

        val flexCols = renderer.optJSONArray("flexColumns") ?: return null
        val titleObj = flexCols.optJSONObject(0)
            ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
            ?.optJSONObject("text")
        val itemTitle = extractRunsOrSimpleText(titleObj).trim()
        if (!isValidYouTubeItem(videoId, itemTitle)) return null

        val artistRuns = flexCols.optJSONObject(1)
            ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
            ?.optJSONObject("text")
            ?.optJSONArray("runs")
        val artist = buildString {
            if (artistRuns != null) {
                for (i in 0 until artistRuns.length()) {
                    val txt = artistRuns.optJSONObject(i)?.optString("text") ?: ""
                    if (txt.contains("•")) break
                    append(txt)
                }
            }
        }.trim()

        return RawYouTubeItem(videoId, itemTitle, artist)
    }

    private fun isValidYouTubeItem(videoId: String, title: String): Boolean =
        videoId.isNotBlank() &&
            title.isNotBlank() &&
            !title.equals("[Deleted video]", ignoreCase = true) &&
            !title.equals("[Private video]", ignoreCase = true) &&
            !title.equals("Deleted video", ignoreCase = true) &&
            !title.equals("Private video", ignoreCase = true)

    private fun parseYtInitialData(html: String): Pair<String, List<RawYouTubeItem>>? {
        val marker = "var ytInitialData = "
        val startIdx = html.indexOf(marker).takeIf { it >= 0 }
            ?: html.indexOf("window[\"ytInitialData\"] = ").takeIf { it >= 0 }
            ?: return null
        val jsonStart = html.indexOf('{', startIdx)
        if (jsonStart < 0) return null

        val jsonText = extractBalancedJson(html, jsonStart) ?: return null
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null

        val page = parseBrowsePageJson(root)
        return (page.playlistTitle ?: "YouTube Music Playlist") to page.items
    }

    private fun extractBalancedJson(source: String, start: Int): String? {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until source.length) {
            val ch = source[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
            } else {
                when (ch) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return source.substring(start, i + 1)
                    }
                }
            }
        }
        return null
    }

    private fun extractRunsOrSimpleText(obj: JSONObject?): String {
        if (obj == null) return ""
        val simple = obj.optString("simpleText")
        if (simple.isNotBlank()) return simple
        val runs = obj.optJSONArray("runs") ?: return ""
        return buildString {
            for (i in 0 until runs.length()) {
                append(runs.optJSONObject(i)?.optString("text") ?: "")
            }
        }
    }

    companion object {
        const val MAX_IMPORT_SONGS = 500
        private const val MAX_BROWSE_PAGES = 15
    }

    internal fun parseArtistAndTitle(rawTitle: String, rawChannel: String): Pair<String, String> {
        val cleanedChannel = rawChannel
            .replace(Regex("\\s*-\\s*Topic$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("VEVO$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s*Official$", RegexOption.IGNORE_CASE), "")
            .trim()

        val cleanedTitle = rawTitle
            .replace(Regex("\\s*\\([^)]*(official|video|audio|lyric|hd|4k|hq|visualizer|mv)[^)]*\\)", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s*\\[[^\\]]*(official|video|audio|lyric|hd|4k|hq|visualizer|mv)[^\\]]*\\]", RegexOption.IGNORE_CASE), "")
            .trim()

        val separators = listOf(" - ", " – ", " — ", " | ")
        for (sep in separators) {
            if (cleanedTitle.contains(sep)) {
                val parts = cleanedTitle.split(sep, limit = 2)
                if (parts[0].isNotBlank() && parts[1].isNotBlank()) {
                    return parts[0].trim() to parts[1].trim()
                }
            }
        }
        return cleanedChannel.ifBlank { "Unbekannt" } to cleanedTitle
    }

    internal fun extractYearFromTitle(raw: String): Int? {
        return Regex("\\b(19[3-9][0-9]|20[0-1][0-9]|202[0-9])\\b").find(raw)?.groupValues?.get(1)?.toIntOrNull()
    }

    internal fun fetchMusicBrainzYear(title: String, artist: String): Int? {
        val q = URLEncoder.encode("recording:\"$title\" AND artist:\"$artist\"", "UTF-8")
        val url = "https://musicbrainz.org/ws/2/recording/?query=$q&fmt=json&limit=3"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "TuneLineAndroid/1.0 (https://tuneline.local)")
            .build()
        val body = runCatching {
            client.newCall(req).execute().use { if (it.isSuccessful) it.body?.string() else null }
        }.getOrNull() ?: return null

        val recordings = runCatching { JSONObject(body).optJSONArray("recordings") }.getOrNull() ?: return null
        val years = mutableListOf<Int>()
        for (i in 0 until recordings.length()) {
            val rec = recordings.optJSONObject(i) ?: continue
            val firstDate = rec.optString("first-release-date")
            firstDate.take(4).toIntOrNull()?.takeIf { it in 1939..2026 }?.let { years.add(it) }
        }
        return years.minOrNull()
    }

    private fun decodeXmlEntities(input: String): String =
        input.replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
}
