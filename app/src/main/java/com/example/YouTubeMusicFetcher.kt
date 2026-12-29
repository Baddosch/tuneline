package com.example

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * Zero-dependency YouTube Music / YouTube public playlist extractor using InnerTube WEB_REMIX browse API.
 * Used by LocalStaticWebServer (GET /__tuneline_ytm?list=<PLAYLIST_ID>) so the WebApp can import
 * public YouTube Music playlists directly without CORS restrictions or API keys.
 */
object YouTubeMusicFetcher {

    private const val MAX_TRACKS = 500
    private const val MAX_PAGES = 6
    private const val BROWSE_ENDPOINT = "https://music.youtube.com/youtubei/v1/browse?prettyPrint=false"
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    data class TrackItem(
        val title: String,
        val artist: String,
        val album: String
    )

    data class PlaylistResult(
        val title: String,
        val tracks: List<TrackItem>
    )

    fun normalizePlaylistId(raw: String): String {
        val cleaned = raw.trim().replace(Regex("[^A-Za-z0-9_-]"), "")
        return cleaned.take(120)
    }

    fun fetchPlaylist(rawPlaylistId: String): PlaylistResult {
        val playlistId = normalizePlaylistId(rawPlaylistId)
        require(playlistId.length >= 8) { "Ungültige YouTube-Music-Playlist-ID." }

        val browseId = if (playlistId.startsWith("VL")) playlistId else "VL$playlistId"
        val tracks = mutableListOf<TrackItem>()
        val seenKeys = HashSet<String>()
        var playlistTitle = ""
        var continuation: String? = null

        for (page in 0 until MAX_PAGES) {
            val requestBody = buildBrowsePayload(
                browseId = if (page == 0) browseId else null,
                continuation = continuation
            )
            val responseJson = postJson(BROWSE_ENDPOINT, requestBody)
            val root = JSONObject(responseJson)

            val parsed = parseInnerTubePage(root)
            if (playlistTitle.isEmpty() && parsed.title.isNotEmpty()) {
                playlistTitle = parsed.title
            }
            for (t in parsed.tracks) {
                val key = "${t.artist.lowercase()}::${t.title.lowercase()}"
                if (t.title.isNotEmpty() && seenKeys.add(key)) {
                    tracks.add(t)
                    if (tracks.size >= MAX_TRACKS) break
                }
            }
            continuation = parsed.nextContinuation
            if (continuation.isNullOrEmpty() || tracks.size >= MAX_TRACKS) break
        }

        return PlaylistResult(
            title = playlistTitle.ifBlank { "YouTube Music Playlist" },
            tracks = tracks
        )
    }

    fun toJson(result: PlaylistResult): String {
        val arr = JSONArray()
        for (t in result.tracks) {
            arr.put(
                JSONObject()
                    .put("title", t.title)
                    .put("artist", t.artist)
                    .put("album", t.album)
            )
        }
        return JSONObject()
            .put("ok", true)
            .put("title", result.title)
            .put("tracks", arr)
            .toString()
    }

    internal data class ParsedPage(
        val title: String,
        val tracks: List<TrackItem>,
        val nextContinuation: String?
    )

    internal fun parseInnerTubePage(root: JSONObject): ParsedPage {
        var title = ""
        val tracks = mutableListOf<TrackItem>()
        var shelfCont: String? = null
        var fallbackCont: String? = null

        fun walk(node: Any?) {
            when (node) {
                is JSONArray -> {
                    for (i in 0 until node.length()) {
                        walk(node.opt(i))
                    }
                }
                is JSONObject -> {
                    if (title.isEmpty()) {
                        node.optJSONObject("musicResponsiveHeaderRenderer")
                            ?.optJSONObject("title")
                            ?.let { tObj ->
                                val t = joinRuns(tObj)
                                if (t.isNotEmpty()) title = t
                            }
                    }
                    if (title.isEmpty()) {
                        node.optJSONObject("musicDetailHeaderRenderer")
                            ?.optJSONObject("title")
                            ?.let { tObj ->
                                val t = joinRuns(tObj)
                                if (t.isNotEmpty()) title = t
                            }
                    }
                    if (title.isEmpty()) {
                        node.optJSONObject("playlistHeaderRenderer")
                            ?.optJSONObject("title")
                            ?.let { tObj ->
                                val t = joinRuns(tObj)
                                if (t.isNotEmpty()) title = t
                            }
                    }

                    node.optJSONObject("musicResponsiveListItemRenderer")?.let { item ->
                        extractMusicResponsiveTrack(item)?.let { tracks.add(it) }
                    }
                    node.optJSONObject("playlistVideoRenderer")?.let { item ->
                        extractPlaylistVideoTrack(item)?.let { tracks.add(it) }
                    }

                    if (shelfCont == null) {
                        val c2 = node.optJSONObject("continuationEndpoint")
                            ?.optJSONObject("continuationCommand")
                            ?.optString("token").orEmpty()
                        if (c2.isNotEmpty()) shelfCont = c2
                    }
                    if (fallbackCont == null) {
                        val c1 = node.optJSONObject("nextContinuationData")?.optString("continuation").orEmpty()
                        if (c1.isNotEmpty()) fallbackCont = c1
                    }

                    val keys = node.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        if (k == "musicResponsiveListItemRenderer" || k == "playlistVideoRenderer") continue
                        walk(node.opt(k))
                    }
                }
            }
        }

        walk(root)
        return ParsedPage(title = title, tracks = tracks, nextContinuation = shelfCont ?: fallbackCont)
    }

    private fun extractMusicResponsiveTrack(item: JSONObject): TrackItem? {
        val flexColumns = item.optJSONArray("flexColumns") ?: return null
        val colRuns = mutableListOf<List<String>>()
        for (i in 0 until flexColumns.length()) {
            val col = flexColumns.optJSONObject(i)
                ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                ?.optJSONObject("text")
            colRuns.add(extractRunList(col))
        }
        val title = colRuns.getOrNull(0)?.joinToString("")?.trim().orEmpty()
        if (title.isEmpty()) return null

        val metaRuns = colRuns.getOrNull(1).orEmpty()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !SEPARATOR_REGEX.matches(it) && !DURATION_REGEX.matches(it) && !VIEWS_REGEX.matches(it) }
        val artist = metaRuns.firstOrNull().orEmpty()

        val albumRuns = colRuns.getOrNull(2).orEmpty()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !SEPARATOR_REGEX.matches(it) && !VIEWS_REGEX.matches(it) }
        val album = albumRuns.joinToString(" ").trim()

        return TrackItem(title = title, artist = artist, album = album)
    }

    private fun extractPlaylistVideoTrack(item: JSONObject): TrackItem? {
        val title = joinRuns(item.optJSONObject("title"))
        if (title.isEmpty()) return null
        val artist = joinRuns(item.optJSONObject("shortBylineText"))
            .replace(Regex("\\s*-\\s*Topic$", RegexOption.IGNORE_CASE), "")
            .trim()
        return TrackItem(title = title, artist = artist, album = "")
    }

    private fun joinRuns(textObj: JSONObject?): String {
        if (textObj == null) return ""
        val simple = textObj.optString("simpleText", "")
        if (simple.isNotEmpty()) return simple.trim()
        return extractRunList(textObj).joinToString("").trim()
    }

    private fun extractRunList(textObj: JSONObject?): List<String> {
        if (textObj == null) return emptyList()
        val runs = textObj.optJSONArray("runs") ?: return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until runs.length()) {
            val txt = runs.optJSONObject(i)?.optString("text", "").orEmpty()
            if (txt.isNotEmpty()) out.add(txt)
        }
        return out
    }

    private fun buildBrowsePayload(browseId: String?, continuation: String?): String {
        val client = JSONObject()
            .put("clientName", "WEB_REMIX")
            .put("clientVersion", "1.20240501.01.00")
            .put("hl", "de")
            .put("gl", "DE")
        val payload = JSONObject()
            .put("context", JSONObject().put("client", client))
        if (!browseId.isNullOrEmpty()) payload.put("browseId", browseId)
        if (!continuation.isNullOrEmpty()) payload.put("continuation", continuation)
        return payload.toString()
    }

    private fun postJson(endpoint: String, jsonBody: String): String {
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10_000
            readTimeout = 15_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Origin", "https://music.youtube.com")
            setRequestProperty("Referer", "https://music.youtube.com/")
        }
        try {
            conn.outputStream.use { os ->
                os.write(jsonBody.toByteArray(StandardCharsets.UTF_8))
                os.flush()
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.use { s ->
                BufferedReader(InputStreamReader(s, StandardCharsets.UTF_8)).readText()
            }.orEmpty()
            if (code !in 200..299) {
                throw IllegalStateException("YouTube Music antwortete mit HTTP $code.")
            }
            return body
        } finally {
            conn.disconnect()
        }
    }

    private val SEPARATOR_REGEX = Regex("^[•·,&/\\-–—\\s]+$")
    private val DURATION_REGEX = Regex("^\\d{1,2}:\\d{2}(:\\d{2})?$")
    private val VIEWS_REGEX = Regex(".*(?:Aufrufe|views|Wiedergaben|plays).*", RegexOption.IGNORE_CASE)
}
