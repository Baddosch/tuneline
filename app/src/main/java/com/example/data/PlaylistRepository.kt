package com.example.data

import android.content.Context
import com.example.model.DeckSource
import com.example.model.GameMode
import com.example.model.GameSettings
import com.example.model.PlaylistDeck
import com.example.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class PlaylistRepository(private val context: Context) {

    private val customDecksFile = File(context.filesDir, "custom_playlists.json")
    private val prefs = context.getSharedPreferences("tuneline_settings", Context.MODE_PRIVATE)

    suspend fun loadAllDecks(): List<PlaylistDeck> = withContext(Dispatchers.IO) {
        val builtIn = listOf(
            loadBuiltInDeck(
                id = "deck_alltime",
                assetName = "decks/deck_alltime.json",
                name = "All-Time Kult-Hits",
                subtitle = "300 legendäre Songs von 1939 bis 2026",
                accentHex = "#FF4D6D",
                badgeIcon = "star"
            ),
            loadBuiltInDeck(
                id = "deck_hitster_classic_de",
                assetName = "decks/deck_hitster_classic_de.json",
                name = "Hitster Classic (DE)",
                subtitle = "308 Kult-Klassiker der deutschen Classic-Edition",
                accentHex = "#F59E0B",
                badgeIcon = "classic"
            ),
            loadBuiltInDeck(
                id = "deck_pop_1950",
                assetName = "decks/deck_pop_1950.json",
                name = "Pop-Hits 1950–Heute",
                subtitle = "300 große Pop-Hits aus acht Jahrzehnten (1950–2026)",
                accentHex = "#EC4899",
                badgeIcon = "pop"
            ),
            loadBuiltInDeck(
                id = "deck_rock",
                assetName = "decks/deck_rock.json",
                name = "Rock, Punk & Metal",
                subtitle = "300 Gitarren-Hymnen aus 8 Jahrzehnten",
                accentHex = "#F97316",
                badgeIcon = "bolt"
            ),
            loadBuiltInDeck(
                id = "deck_deutsch",
                assetName = "decks/deck_deutsch.json",
                name = "Deutsch-Pop, Schlager & NDW",
                subtitle = "300 deutschsprachige Klassiker & Hits",
                accentHex = "#0EA5E9",
                badgeIcon = "music"
            ),
            loadBuiltInDeck(
                id = "deck_party",
                assetName = "decks/deck_party.json",
                name = "Party, Disco & Dancefloor",
                subtitle = "300 Tanz- & Club-Evergreens quer durch die Zeit",
                accentHex = "#8B5CF6",
                badgeIcon = "disc"
            ),
            loadBuiltInDeck(
                id = "deck_pop_party_2000s",
                assetName = "decks/deck_pop_party_2000s.json",
                name = "Pop Party Hits 2000er",
                subtitle = "280 Pop- & Party-Hits von 2000 bis heute",
                accentHex = "#D946EF",
                badgeIcon = "party2000"
            ),
            loadBuiltInDeck(
                id = "deck_party_pop_1990_2020",
                assetName = "decks/deck_party_pop_1990_2020.json",
                name = "Party Pop Hits 1990–2020",
                subtitle = "280 Party-Pop & Dancefloor-Knaller aus drei Jahrzehnten",
                accentHex = "#14B8A6",
                badgeIcon = "party90"
            ),
            loadBuiltInDeck(
                id = "deck_alt_rock_metal",
                assetName = "decks/deck_alt_rock_metal.json",
                name = "Alternative Rock & Metal",
                subtitle = "280 reine Alternative-Rock- & Metal-Hymnen (ohne Punk)",
                accentHex = "#EF4444",
                badgeIcon = "metal"
            )
        )
        val custom = loadCustomDecks()
        builtIn + custom
    }

    private fun loadBuiltInDeck(
        id: String,
        assetName: String,
        name: String,
        subtitle: String,
        accentHex: String,
        badgeIcon: String
    ): PlaylistDeck {
        val jsonStr = context.assets.open(assetName).bufferedReader().use { it.readText() }
        val arr = JSONArray(jsonStr)
        val songs = ArrayList<Song>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            songs.add(
                Song(
                    id = "${id}_$i",
                    title = obj.getString("t"),
                    artist = obj.getString("a"),
                    year = obj.getInt("y"),
                    previewUrl = obj.optString("p").ifBlank { null },
                    deezerTrackId = obj.optLong("d", 0L).takeIf { it > 0L },
                    itunesTrackId = obj.optLong("i", 0L).takeIf { it > 0L }
                )
            )
        }
        return PlaylistDeck(
            id = id,
            name = name,
            subtitle = subtitle,
            accentHex = accentHex,
            badgeIcon = badgeIcon,
            source = DeckSource.BUILT_IN,
            songs = songs
        )
    }

    private fun loadCustomDecks(): List<PlaylistDeck> {
        if (!customDecksFile.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(customDecksFile.readText())
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val songsArr = obj.getJSONArray("songs")
                    val songs = buildList {
                        for (j in 0 until songsArr.length()) {
                            val s = songsArr.getJSONObject(j)
                            add(
                                Song(
                                    id = s.getString("id"),
                                    title = s.getString("title"),
                                    artist = s.getString("artist"),
                                    year = s.getInt("year"),
                                    youtubeVideoId = s.optString("youtubeVideoId").ifBlank { null },
                                    previewUrl = s.optString("previewUrl").ifBlank { null },
                                    artworkUrl = s.optString("artworkUrl").ifBlank { null },
                                    deezerTrackId = s.optLong("deezerTrackId", 0L).takeIf { it > 0L },
                                    itunesTrackId = s.optLong("itunesTrackId", 0L).takeIf { it > 0L }
                                )
                            )
                        }
                    }
                    val sourceName = obj.optString("source", DeckSource.YOUTUBE_MUSIC.name)
                    val parsedSource = runCatching { DeckSource.valueOf(sourceName) }
                        .getOrDefault(DeckSource.YOUTUBE_MUSIC)
                        .takeIf { it.isCustom } ?: DeckSource.YOUTUBE_MUSIC
                    val defaultIcon = when (parsedSource) {
                        DeckSource.SPOTIFY -> "spotify"
                        DeckSource.DEEZER -> "deezer"
                        DeckSource.APPLE_MUSIC -> "apple"
                        DeckSource.CSV_TEXT -> "csv"
                        else -> "youtube"
                    }
                    add(
                        PlaylistDeck(
                            id = obj.getString("id"),
                            name = obj.getString("name"),
                            subtitle = obj.optString("subtitle", "${songs.size} importierte Songs"),
                            accentHex = obj.optString("accentHex", "#EC4899"),
                            badgeIcon = obj.optString("badgeIcon", defaultIcon).ifBlank { defaultIcon },
                            source = parsedSource,
                            sourceUrl = obj.optString("sourceUrl").ifBlank { null },
                            songs = songs
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    suspend fun saveCustomDeck(deck: PlaylistDeck): List<PlaylistDeck> = withContext(Dispatchers.IO) {
        val current = loadCustomDecks().filterNot { it.id == deck.id } + deck
        writeCustomDecks(current)
        loadAllDecks()
    }

    suspend fun deleteCustomDeck(deckId: String): List<PlaylistDeck> = withContext(Dispatchers.IO) {
        val current = loadCustomDecks().filterNot { it.id == deckId }
        writeCustomDecks(current)
        loadAllDecks()
    }

    suspend fun updateSongYearInCustomDeck(
        deckId: String,
        songId: String,
        newYear: Int
    ): List<PlaylistDeck> = withContext(Dispatchers.IO) {
        val updated = loadCustomDecks().map { deck ->
            if (deck.id != deckId) deck
            else deck.copy(
                songs = deck.songs.map { song ->
                    if (song.id == songId) song.copy(year = newYear.coerceIn(1900, 2026)) else song
                }
            )
        }
        writeCustomDecks(updated)
        loadAllDecks()
    }

    private fun writeCustomDecks(decks: List<PlaylistDeck>) {
        val root = JSONArray()
        for (deck in decks) {
            val obj = JSONObject()
            obj.put("id", deck.id)
            obj.put("name", deck.name)
            obj.put("subtitle", deck.subtitle)
            obj.put("accentHex", deck.accentHex)
            obj.put("badgeIcon", deck.badgeIcon)
            obj.put("source", deck.source.name)
            obj.put("sourceUrl", deck.sourceUrl ?: "")
            val songsArr = JSONArray()
            for (s in deck.songs) {
                val sObj = JSONObject()
                sObj.put("id", s.id)
                sObj.put("title", s.title)
                sObj.put("artist", s.artist)
                sObj.put("year", s.year)
                sObj.put("youtubeVideoId", s.youtubeVideoId ?: "")
                sObj.put("previewUrl", s.previewUrl ?: "")
                sObj.put("artworkUrl", s.artworkUrl ?: "")
                sObj.put("deezerTrackId", s.deezerTrackId ?: 0L)
                sObj.put("itunesTrackId", s.itunesTrackId ?: 0L)
                songsArr.put(sObj)
            }
            obj.put("songs", songsArr)
            root.put(obj)
        }
        customDecksFile.writeText(root.toString())
    }

    fun loadSettings(): GameSettings {
        val decadesRaw = prefs.getStringSet("selected_decades", emptySet()) ?: emptySet()
        val modeRaw = prefs.getString("game_mode", GameMode.CLASSIC.name)
        val gameMode = runCatching { GameMode.valueOf(modeRaw ?: GameMode.CLASSIC.name) }
            .getOrDefault(GameMode.CLASSIC)
        return GameSettings(
            gameMode = gameMode,
            targetCards = prefs.getInt("target_cards", 10),
            turnDurationSec = prefs.getInt("turn_duration_sec", 45),
            snippetDurationSec = prefs.getInt("snippet_duration_sec", 30),
            allowActivePlayerBonusCheck = prefs.getBoolean("allow_active_bonus", true),
            selectedDecades = decadesRaw.mapNotNull { it.toIntOrNull() }.toSet(),
            serverPort = prefs.getInt("server_port", 8080),
            keepScreenOn = prefs.getBoolean("keep_screen_on", true),
            autoPlayOnTurnStart = prefs.getBoolean("auto_play_on_turn_start", true)
        )
    }

    fun saveSettings(settings: GameSettings) {
        prefs.edit()
            .putString("game_mode", settings.gameMode.name)
            .putInt("target_cards", settings.targetCards)
            .putInt("turn_duration_sec", settings.turnDurationSec)
            .putInt("snippet_duration_sec", settings.snippetDurationSec)
            .putBoolean("allow_active_bonus", settings.allowActivePlayerBonusCheck)
            .putStringSet("selected_decades", settings.selectedDecades.map { it.toString() }.toSet())
            .putInt("server_port", settings.serverPort)
            .putBoolean("keep_screen_on", settings.keepScreenOn)
            .putBoolean("auto_play_on_turn_start", settings.autoPlayOnTurnStart)
            .apply()
    }
}
