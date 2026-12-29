package com.example.data

import com.example.model.DeckSource
import org.json.JSONArray
import org.json.JSONObject

enum class DetectedPlatform(
    val displayName: String,
    val accentHex: String,
    val badgeIcon: String,
    val deckSource: DeckSource
) {
    SPOTIFY("Spotify", "#1DB954", "spotify", DeckSource.SPOTIFY),
    YOUTUBE_MUSIC("YouTube Music", "#FF4D6D", "youtube", DeckSource.YOUTUBE_MUSIC),
    DEEZER("Deezer", "#A238FF", "deezer", DeckSource.DEEZER),
    APPLE_MUSIC("Apple Music", "#FA243C", "apple", DeckSource.APPLE_MUSIC)
}

data class ImportedTrackCandidate(
    val title: String,
    val artist: String,
    val album: String = "",
    val sourceYear: Int? = null,
    val deezerTrackId: Long? = null,
    val youtubeVideoId: String? = null,
    val artworkUrl: String? = null
)

data class ParsedPlaylistPayload(
    val playlistTitle: String,
    val tracks: List<ImportedTrackCandidate>,
    val hitPublicLimit: Boolean = false
)

/**
 * Pure, framework-independent URL detection and playlist payload parsers for:
 * - Spotify public embed HTML (`__NEXT_DATA__`)
 * - Deezer public playlist tracks API JSON
 * - Apple Music public playlist HTML (`serialized-server-data` + `application/ld+json` fallback)
 * - CSV (Exportify, Soundiiz, TuneMyMusic, German/English headers) & plain-text song lists
 */
object PlaylistParsers {

    const val MAX_IMPORT_SONGS = 500
    const val SPOTIFY_PUBLIC_LIMIT = 100

    fun detectPlatform(rawInput: String): DetectedPlatform? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase()
        return when {
            lower.contains("open.spotify.com") ||
                lower.contains("play.spotify.com") ||
                lower.contains("spotify.link") ||
                lower.startsWith("spotify:playlist:") -> DetectedPlatform.SPOTIFY

            lower.contains("deezer.com") ||
                lower.contains("deezer.page.link") ||
                lower.contains("link.deezer.com") -> DetectedPlatform.DEEZER

            (lower.contains("music.apple.com") || lower.contains("itunes.apple.com")) &&
                lower.contains("/playlist/") -> DetectedPlatform.APPLE_MUSIC

            lower.contains("youtube.com") ||
                lower.contains("youtu.be") ||
                lower.contains("list=") ||
                Regex("^(PL|OLAK5uy_|RDCLAK)[A-Za-z0-9_-]{8,64}$").matches(trimmed) -> DetectedPlatform.YOUTUBE_MUSIC

            else -> null
        }
    }

    fun extractSpotifyPlaylistId(rawInput: String): String? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null
        Regex("spotify:playlist:([A-Za-z0-9]{15,32})", RegexOption.IGNORE_CASE)
            .find(trimmed)?.groupValues?.get(1)?.let { return it }
        Regex("open\\.spotify\\.com/(?:intl-[a-z-]+/)?(?:embed/)?playlist/([A-Za-z0-9]{15,32})", RegexOption.IGNORE_CASE)
            .find(trimmed)?.groupValues?.get(1)?.let { return it }
        Regex("/playlist/([A-Za-z0-9]{15,32})", RegexOption.IGNORE_CASE)
            .find(trimmed)?.groupValues?.get(1)?.let { return it }
        return null
    }

    fun extractDeezerPlaylistId(rawInput: String): String? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null
        Regex("deezer\\.com/(?:[a-z]{2}/)?playlist/(\\d+)", RegexOption.IGNORE_CASE)
            .find(trimmed)?.groupValues?.get(1)?.let { return it }
        Regex("/playlist/(\\d+)", RegexOption.IGNORE_CASE)
            .find(trimmed)?.groupValues?.get(1)?.let { return it }
        return null
    }

    /**
     * Parses a Spotify public embed HTML page (`https://open.spotify.com/embed/playlist/{id}`).
     * Supports both `props.pageProps.state.data.entity.trackList` (current embed schema) and
     * `props.initialState.tracks.items` fallback.
     */
    fun parseSpotifyEmbedHtml(html: String): ParsedPlaylistPayload? {
        val nextDataJson = extractScriptContentById(html, "__NEXT_DATA__") ?: return null
        val root = runCatching { JSONObject(nextDataJson) }.getOrNull() ?: return null

        val entity = root.optJSONObject("props")
            ?.optJSONObject("pageProps")
            ?.optJSONObject("state")
            ?.optJSONObject("data")
            ?.optJSONObject("entity")

        var playlistTitle = entity?.optString("name")?.ifBlank { null }
            ?: entity?.optString("title")?.ifBlank { null }
            ?: extractMetaTag(html, "og:title")?.removeSuffix(" - playlist by Spotify")?.trim()?.ifBlank { null }
            ?: "Spotify Playlist"

        val tracks = mutableListOf<ImportedTrackCandidate>()

        val trackList = entity?.optJSONArray("trackList")
        if (trackList != null && trackList.length() > 0) {
            for (i in 0 until trackList.length()) {
                val item = trackList.optJSONObject(i) ?: continue
                val title = item.optString("title").ifBlank { item.optString("name") }.trim()
                if (title.isBlank()) continue

                val artist = extractSpotifyArtists(item)
                val albumObj = item.optJSONObject("album")
                val albumName = albumObj?.optString("name").orEmpty().trim()
                val year = extractYearFromDateString(item.optString("releaseDate"))
                    ?: extractYearFromDateString(albumObj?.optString("releaseDate"))
                val artwork = albumObj?.optJSONArray("images")?.optJSONObject(0)?.optString("url")?.ifBlank { null }
                    ?: item.optString("imageUrl").ifBlank { null }

                tracks.add(
                    ImportedTrackCandidate(
                        title = title,
                        artist = artist.ifBlank { "Unbekannt" },
                        album = albumName,
                        sourceYear = year,
                        artworkUrl = artwork
                    )
                )
            }
        }

        // Fallback layout: props.initialState.tracks.items
        if (tracks.isEmpty()) {
            val items = root.optJSONObject("props")
                ?.optJSONObject("initialState")
                ?.optJSONObject("tracks")
                ?.optJSONArray("items")
            if (items != null) {
                for (i in 0 until items.length()) {
                    val wrap = items.optJSONObject(i) ?: continue
                    val t = wrap.optJSONObject("track") ?: wrap
                    val title = t.optString("name").ifBlank { t.optString("title") }.trim()
                    if (title.isBlank()) continue
                    val artist = extractSpotifyArtists(t)
                    val albumObj = t.optJSONObject("album")
                    val albumName = albumObj?.optString("name").orEmpty().trim()
                    val year = extractYearFromDateString(albumObj?.optString("release_date"))
                        ?: extractYearFromDateString(albumObj?.optString("releaseDate"))
                    val artwork = albumObj?.optJSONArray("images")?.optJSONObject(0)?.optString("url")?.ifBlank { null }
                    tracks.add(
                        ImportedTrackCandidate(
                            title = title,
                            artist = artist.ifBlank { "Unbekannt" },
                            album = albumName,
                            sourceYear = year,
                            artworkUrl = artwork
                        )
                    )
                }
            }
        }

        if (tracks.isEmpty()) return null
        playlistTitle = decodeHtmlEntities(playlistTitle).trim().ifBlank { "Spotify Playlist" }
        return ParsedPlaylistPayload(
            playlistTitle = playlistTitle,
            tracks = tracks.take(MAX_IMPORT_SONGS),
            hitPublicLimit = tracks.size >= SPOTIFY_PUBLIC_LIMIT
        )
    }

    private fun extractSpotifyArtists(item: JSONObject): String {
        val artistsArr = item.optJSONArray("artists")
        if (artistsArr != null && artistsArr.length() > 0) {
            val names = mutableListOf<String>()
            for (j in 0 until artistsArr.length()) {
                val entry = artistsArr.opt(j)
                when (entry) {
                    is JSONObject -> entry.optString("name").trim().takeIf { it.isNotBlank() }?.let { names.add(it) }
                    is String -> entry.trim().takeIf { it.isNotBlank() }?.let { names.add(it) }
                }
            }
            if (names.isNotEmpty()) return names.joinToString(", ")
        }
        val subtitle = item.optString("subtitle").trim()
        if (subtitle.isNotBlank()) {
            return subtitle
                .replace('\u00A0', ' ')
                .replace(Regex("\\s*[•·]\\s*"), ", ")
                .trim()
        }
        return ""
    }

    /**
     * Parses a page from Deezer's public playlist tracks endpoint (`https://api.deezer.com/playlist/{id}/tracks`).
     * Returns the parsed tracks and the optional `next` pagination URL.
     */
    fun parseDeezerTracksPageJson(root: JSONObject): Pair<List<ImportedTrackCandidate>, String?> {
        val data = root.optJSONArray("data") ?: return emptyList<ImportedTrackCandidate>() to null
        val list = mutableListOf<ImportedTrackCandidate>()
        for (i in 0 until data.length()) {
            val item = data.optJSONObject(i) ?: continue
            val title = item.optString("title").ifBlank { item.optString("title_short") }.trim()
            val artist = item.optJSONObject("artist")?.optString("name").orEmpty().trim()
            if (title.isBlank() || artist.isBlank()) continue
            val albumObj = item.optJSONObject("album")
            val albumTitle = albumObj?.optString("title").orEmpty().trim()
            val artwork = albumObj?.optString("cover_medium")?.ifBlank { null }
            val deezerId = item.optLong("id", 0L).takeIf { it > 0L }
            val year = extractYearFromDateString(item.optString("release_date"))
                ?: extractYearFromDateString(albumObj?.optString("release_date"))
            list.add(
                ImportedTrackCandidate(
                    title = title,
                    artist = artist,
                    album = albumTitle,
                    sourceYear = year,
                    deezerTrackId = deezerId,
                    artworkUrl = artwork
                )
            )
        }
        val nextUrl = root.optString("next").ifBlank { null }
        return list to nextUrl
    }

    /**
     * Parses a public Apple Music playlist HTML page (`https://music.apple.com/.../playlist/...`).
     * Primary: `<script type="application/json" id="serialized-server-data">`.
     * Fallback: `<script type="application/ld+json">` (`MusicPlaylist`).
     */
    fun parseAppleMusicHtml(html: String): ParsedPlaylistPayload? {
        var playlistTitle: String? = null
        val tracks = mutableListOf<ImportedTrackCandidate>()
        val seenKeys = HashSet<String>()

        fun addUnique(title: String, artist: String, album: String = "", year: Int? = null) {
            val cleanTitle = decodeHtmlEntities(title).trim()
            val cleanArtist = decodeHtmlEntities(artist).trim()
            if (cleanTitle.isBlank()) return
            val key = "${cleanArtist.lowercase()}::${cleanTitle.lowercase()}"
            if (seenKeys.add(key)) {
                tracks.add(
                    ImportedTrackCandidate(
                        title = cleanTitle,
                        artist = cleanArtist.ifBlank { "Unbekannt" },
                        album = decodeHtmlEntities(album).trim(),
                        sourceYear = year
                    )
                )
            }
        }

        // Primary: Apple Music SSR serialized-server-data
        val ssrRaw = extractScriptContentById(html, "serialized-server-data")
        if (!ssrRaw.isNullOrBlank()) {
            val trimmed = ssrRaw.trim()
            val parsedRoot: Any? = when {
                trimmed.startsWith("[") -> runCatching { JSONArray(trimmed) }.getOrNull()
                trimmed.startsWith("{") -> runCatching { JSONObject(trimmed) }.getOrNull()
                else -> null
            }

            fun walk(node: Any?) {
                when (node) {
                    is JSONObject -> {
                        if (playlistTitle.isNullOrBlank()) {
                            node.optJSONObject("seoData")
                                ?.optJSONObject("schemaContent")
                                ?.optString("name")
                                ?.trim()
                                ?.takeIf { it.isNotBlank() }
                                ?.let { playlistTitle = it }
                        }

                        // Track lockup items typically carry `title` + `artistName` (or `subtitleLinks`)
                        val itemTitle = node.optString("title").trim()
                        val artistName = node.optString("artistName").trim().ifBlank {
                            extractAppleSubtitleLinks(node.optJSONArray("subtitleLinks"))
                        }
                        val looksLikeTrack = itemTitle.isNotBlank() && artistName.isNotBlank() && (
                            node.has("artistName") ||
                                node.has("duration") ||
                                node.has("trackNumber") ||
                                node.optString("contentDescriptor").contains("song", ignoreCase = true) ||
                                node.optJSONObject("contentDescriptor")?.optString("kind")
                                    ?.equals("song", ignoreCase = true) == true
                            )
                        if (looksLikeTrack) {
                            val album = node.optJSONArray("tertiaryLinks")
                                ?.optJSONObject(0)
                                ?.optString("title")
                                .orEmpty()
                            val year = extractYearFromDateString(node.optString("releaseDate"))
                            addUnique(itemTitle, artistName, album, year)
                            return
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
            walk(parsedRoot)
        }

        // Fallback: application/ld+json MusicPlaylist schema
        if (tracks.isEmpty()) {
            val ldRegex = Regex(
                "<script[^>]*type=[\"']application/ld\\+json[\"'][^>]*>([\\s\\S]*?)</script>",
                RegexOption.IGNORE_CASE
            )
            ldRegex.findAll(html).forEach { match ->
                val rawJson = match.groupValues[1].trim()
                val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return@forEach
                if (playlistTitle.isNullOrBlank()) {
                    obj.optString("name").trim().takeIf { it.isNotBlank() }?.let { playlistTitle = it }
                }
                val trackArr = obj.optJSONArray("track") ?: return@forEach
                for (i in 0 until trackArr.length()) {
                    val t = trackArr.optJSONObject(i) ?: continue
                    val title = t.optString("name").trim()
                    val artist = when (val by = t.opt("byArtist")) {
                        is JSONObject -> by.optString("name")
                        is JSONArray -> (0 until by.length())
                            .mapNotNull { by.optJSONObject(it)?.optString("name")?.ifBlank { null } }
                            .joinToString(", ")
                        is String -> by
                        else -> ""
                    }
                    val album = t.optJSONObject("inAlbum")?.optString("name").orEmpty()
                    val year = extractYearFromDateString(t.optString("datePublished"))
                    addUnique(title, artist, album, year)
                }
            }
        }

        if (tracks.isEmpty()) return null
        val finalTitle = decodeHtmlEntities(
            playlistTitle
                ?: extractMetaTag(html, "og:title")?.replace(Regex("\\s+on Apple Music$", RegexOption.IGNORE_CASE), "")
                ?: "Apple Music Playlist"
        ).trim().ifBlank { "Apple Music Playlist" }

        return ParsedPlaylistPayload(
            playlistTitle = finalTitle,
            tracks = tracks.take(MAX_IMPORT_SONGS),
            hitPublicLimit = false
        )
    }

    private fun extractAppleSubtitleLinks(arr: JSONArray?): String {
        if (arr == null || arr.length() == 0) return ""
        val names = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val t = arr.optJSONObject(i)?.optString("title")?.trim()
            if (!t.isNullOrBlank()) names.add(t)
        }
        return names.joinToString(", ")
    }

    /**
     * Parses Exportify / Soundiiz / TuneMyMusic CSV files OR plain-text song lists (`Artist - Title`).
     * Deduplicates and caps at [MAX_IMPORT_SONGS] (500).
     */
    fun parseCsvOrText(
        rawContent: String,
        fallbackName: String = "Eigene Playlist"
    ): ParsedPlaylistPayload {
        val cleaned = rawContent.removePrefix("\uFEFF").replace("\r\n", "\n").replace("\r", "\n")
        val nonEmptyLines = cleaned.lineSequence().map { it.trim() }.filter { it.isNotBlank() }.toList()
        if (nonEmptyLines.isEmpty()) {
            return ParsedPlaylistPayload(fallbackName.ifBlank { "Eigene Playlist" }, emptyList())
        }

        val firstLine = nonEmptyLines.first()
        val detectedDelimiter = detectCsvDelimiter(firstLine)
        val parsedTracks = if (detectedDelimiter != null && looksLikeCsvHeader(firstLine, detectedDelimiter)) {
            parseCsvWithHeaders(cleaned, detectedDelimiter)
        } else {
            parsePlainTextLines(nonEmptyLines)
        }

        val seen = HashSet<String>()
        val unique = mutableListOf<ImportedTrackCandidate>()
        for (t in parsedTracks) {
            val key = "${t.artist.lowercase().trim()}::${t.title.lowercase().trim()}"
            if (t.title.isNotBlank() && seen.add(key)) {
                unique.add(t)
                if (unique.size >= MAX_IMPORT_SONGS) break
            }
        }

        return ParsedPlaylistPayload(
            playlistTitle = fallbackName.trim().ifBlank { "Eigene Playlist" },
            tracks = unique,
            hitPublicLimit = false
        )
    }

    private fun detectCsvDelimiter(headerLine: String): Char? {
        val candidates = listOf(',', ';', '\t')
        var best: Char? = null
        var bestCount = 0
        for (ch in candidates) {
            val count = headerLine.count { it == ch }
            if (count > bestCount) {
                bestCount = count
                best = ch
            }
        }
        return if (bestCount >= 1) best else null
    }

    private fun looksLikeCsvHeader(line: String, delimiter: Char): Boolean {
        val cols = parseCsvLine(line, delimiter).map { normalizeHeader(it) }
        val hasTitle = cols.any { it in TITLE_HEADERS }
        val hasArtist = cols.any { it in ARTIST_HEADERS }
        return hasTitle && hasArtist
    }

    private fun parseCsvWithHeaders(content: String, delimiter: Char): List<ImportedTrackCandidate> {
        val rows = parseAllCsvRows(content, delimiter)
        if (rows.size < 2) return emptyList()

        val headers = rows.first().map { normalizeHeader(it) }
        val titleCol = headers.indexOfFirst { it in TITLE_HEADERS }
        val artistCol = headers.indexOfFirst { it in ARTIST_HEADERS }
        if (titleCol < 0 || artistCol < 0) return emptyList()

        val albumCol = headers.indexOfFirst { it in ALBUM_HEADERS }
        val yearCol = headers.indexOfFirst { it in YEAR_HEADERS }

        val out = mutableListOf<ImportedTrackCandidate>()
        for (i in 1 until rows.size) {
            val row = rows[i]
            val title = row.getOrNull(titleCol)?.trim().orEmpty()
            val rawArtist = row.getOrNull(artistCol)?.trim().orEmpty()
            if (title.isBlank() && rawArtist.isBlank()) continue
            // Exportify separates multiple artists with ";" inside the CSV field -> normalize to ", "
            val artist = rawArtist
                .replace(Regex("\\s*;\\s*"), ", ")
                .trim()
                .ifBlank { "Unbekannt" }
            val album = if (albumCol >= 0) row.getOrNull(albumCol)?.trim().orEmpty() else ""
            val year = if (yearCol >= 0) extractYearFromDateString(row.getOrNull(yearCol)) else null
            if (title.isNotBlank()) {
                out.add(
                    ImportedTrackCandidate(
                        title = title,
                        artist = artist,
                        album = album,
                        sourceYear = year
                    )
                )
            }
        }
        return out
    }

    private fun parsePlainTextLines(lines: List<String>): List<ImportedTrackCandidate> {
        val out = mutableListOf<ImportedTrackCandidate>()
        val separators = listOf(" - ", " – ", " — ", " | ", "\t")
        for (rawLine in lines) {
            var line = rawLine
                .replace(Regex("^\\s*(?:\\d+[.)]|[-•*])\\s+"), "")
                .trim()
            if (line.isBlank()) continue

            // Optional trailing year: "(1984)" or "[1984]"
            var explicitYear: Int? = null
            val yearMatch = Regex("\\s*[(\\[](19[3-9][0-9]|20[0-1][0-9]|202[0-9])[)\\]]\\s*$").find(line)
            if (yearMatch != null) {
                explicitYear = yearMatch.groupValues[1].toIntOrNull()
                line = line.removeRange(yearMatch.range).trim()
            }

            var artist = ""
            var title = ""
            for (sep in separators) {
                if (line.contains(sep)) {
                    val parts = line.split(sep, limit = 2)
                    if (parts[0].isNotBlank() && parts[1].isNotBlank()) {
                        artist = parts[0].trim()
                        title = parts[1].trim()
                        break
                    }
                }
            }
            // Fallback: comma-separated "Artist, Title" (without header)
            if (title.isBlank() && line.contains(",")) {
                val parts = line.split(",", limit = 2)
                if (parts[0].isNotBlank() && parts[1].isNotBlank()) {
                    artist = parts[0].trim()
                    title = parts[1].trim()
                }
            }
            if (title.isBlank()) {
                title = line
                artist = "Unbekannt"
            }

            if (title.isNotBlank()) {
                out.add(
                    ImportedTrackCandidate(
                        title = title,
                        artist = artist.ifBlank { "Unbekannt" },
                        sourceYear = explicitYear
                    )
                )
            }
        }
        return out
    }

    /**
     * RFC-4180 compliant multi-line CSV parser supporting quoted fields and escaped `""` quotes.
     */
    private fun parseAllCsvRows(content: String, delimiter: Char): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var currentRow = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < content.length) {
            val ch = content[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < content.length && content[i + 1] == '"') {
                        field.append('"')
                        i++
                    } else {
                        inQuotes = false
                    }
                } else {
                    field.append(ch)
                }
            } else {
                when (ch) {
                    '"' -> inQuotes = true
                    delimiter -> {
                        currentRow.add(field.toString())
                        field.setLength(0)
                    }
                    '\n' -> {
                        currentRow.add(field.toString())
                        field.setLength(0)
                        if (currentRow.any { it.isNotBlank() }) {
                            rows.add(currentRow)
                        }
                        currentRow = mutableListOf()
                    }
                    else -> field.append(ch)
                }
            }
            i++
        }
        if (field.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow.add(field.toString())
            if (currentRow.any { it.isNotBlank() }) {
                rows.add(currentRow)
            }
        }
        return rows
    }

    private fun parseCsvLine(line: String, delimiter: Char): List<String> =
        parseAllCsvRows(line, delimiter).firstOrNull().orEmpty()

    private fun normalizeHeader(raw: String): String =
        raw.lowercase()
            .replace("\uFEFF", "")
            .replace(Regex("[^a-z0-9äöüß]"), "")

    internal fun extractYearFromDateString(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        return Regex("(19[3-9][0-9]|20[0-1][0-9]|202[0-9])").find(raw)?.groupValues?.get(1)?.toIntOrNull()
    }

    private fun extractScriptContentById(html: String, scriptId: String): String? {
        val idPattern = Regex(
            "<script[^>]*\\bid\\s*=\\s*[\"']${Regex.escape(scriptId)}[\"'][^>]*>([\\s\\S]*?)</script>",
            RegexOption.IGNORE_CASE
        )
        return idPattern.find(html)?.groupValues?.get(1)?.trim()
    }

    private fun extractMetaTag(html: String, property: String): String? {
        val p1 = Regex(
            "<meta[^>]*property=[\"']${Regex.escape(property)}[\"'][^>]*content=[\"']([^\"']+)[\"']",
            RegexOption.IGNORE_CASE
        ).find(html)?.groupValues?.get(1)
        if (!p1.isNullOrBlank()) return p1
        return Regex(
            "<meta[^>]*content=[\"']([^\"']+)[\"'][^>]*property=[\"']${Regex.escape(property)}[\"']",
            RegexOption.IGNORE_CASE
        ).find(html)?.groupValues?.get(1)
    }

    private fun decodeHtmlEntities(input: String): String =
        input.replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&#x27;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")

    private val TITLE_HEADERS = setOf(
        "trackname", "track", "title", "song", "songname", "name", "titel", "lied"
    )
    private val ARTIST_HEADERS = setOf(
        "artistnames", "artistname", "artist", "artists", "interpret", "künstler", "kuenstler", "band"
    )
    private val ALBUM_HEADERS = setOf(
        "albumname", "album"
    )
    private val YEAR_HEADERS = setOf(
        "releasedate", "albumreleasedate", "year", "jahr", "releaseyear", "erscheinungsjahr", "date"
    )
}
