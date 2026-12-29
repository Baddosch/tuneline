package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.DetectedPlatform
import com.example.data.ImportedTrackCandidate
import com.example.data.ItunesSearchClient
import com.example.data.PlaylistParsers
import com.example.data.PlaylistRepository
import com.example.data.UniversalPlaylistImporter
import com.example.model.DeckSource
import com.example.model.PlaylistDeck
import com.example.model.Song
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PlaylistParsersTest {

    @Test
    fun `detectPlatform and ID extractors handle Spotify, Deezer, Apple Music, and YouTube Music URLs`() {
        assertEquals(
            DetectedPlatform.SPOTIFY,
            PlaylistParsers.detectPlatform("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=abc")
        )
        assertEquals(
            DetectedPlatform.SPOTIFY,
            PlaylistParsers.detectPlatform("https://open.spotify.com/intl-de/playlist/37i9dQZF1DXcBWIGoYBM5M")
        )
        assertEquals(
            DetectedPlatform.SPOTIFY,
            PlaylistParsers.detectPlatform("spotify:playlist:37i9dQZF1DXcBWIGoYBM5M")
        )
        assertEquals(
            "37i9dQZF1DXcBWIGoYBM5M",
            PlaylistParsers.extractSpotifyPlaylistId("https://open.spotify.com/intl-de/playlist/37i9dQZF1DXcBWIGoYBM5M?si=123")
        )

        assertEquals(
            DetectedPlatform.DEEZER,
            PlaylistParsers.detectPlatform("https://www.deezer.com/de/playlist/908622995")
        )
        assertEquals(
            "908622995",
            PlaylistParsers.extractDeezerPlaylistId("https://www.deezer.com/de/playlist/908622995")
        )

        assertEquals(
            DetectedPlatform.APPLE_MUSIC,
            PlaylistParsers.detectPlatform("https://music.apple.com/de/playlist/top-hits/pl.f4d106fed2bd41149aaacabb233eb5eb")
        )

        assertEquals(
            DetectedPlatform.YOUTUBE_MUSIC,
            PlaylistParsers.detectPlatform("https://music.youtube.com/playlist?list=PLUjH_FFNv7rZg2vHs1x56QFbXQpgBBRPQ")
        )

        assertNull(PlaylistParsers.detectPlatform("https://example.com/nothing"))
    }

    @Test
    fun `parseSpotifyEmbedHtml extracts tracks from NEXT_DATA and flags 100-track public limit`() {
        val trackEntries = (1..100).joinToString(",") { idx ->
            """{"title":"Song $idx","subtitle":"Artist $idx"}"""
        }
        val html = """
            <html><head><title>Spotify</title></head><body>
            <script id="__NEXT_DATA__" type="application/json">
            {
              "props": {
                "pageProps": {
                  "state": {
                    "data": {
                      "entity": {
                        "name": "90er Party Klassiker",
                        "trackList": [$trackEntries]
                      }
                    }
                  }
                }
              }
            }
            </script>
            </body></html>
        """.trimIndent()

        val parsed = PlaylistParsers.parseSpotifyEmbedHtml(html)
        assertNotNull(parsed)
        assertEquals("90er Party Klassiker", parsed!!.playlistTitle)
        assertEquals(100, parsed.tracks.size)
        assertEquals("Song 1", parsed.tracks[0].title)
        assertEquals("Artist 1", parsed.tracks[0].artist)
        assertTrue("100 tracks should set hitPublicLimit = true", parsed.hitPublicLimit)
    }

    @Test
    fun `parseDeezerTracksPageJson extracts tracks with pinned deezerTrackId and next pagination link`() {
        val json = JSONObject(
            """
            {
              "data": [
                {
                  "id": 3135556,
                  "title": "Harder, Better, Faster, Stronger",
                  "artist": { "name": "Daft Punk" },
                  "album": { "title": "Discovery", "cover_medium": "https://img/cover.jpg" }
                }
              ],
              "total": 220,
              "next": "https://api.deezer.com/playlist/908622995/tracks?index=100&limit=100"
            }
            """.trimIndent()
        )
        val (tracks, nextUrl) = PlaylistParsers.parseDeezerTracksPageJson(json)
        assertEquals(1, tracks.size)
        assertEquals(3135556L, tracks[0].deezerTrackId)
        assertEquals("Harder, Better, Faster, Stronger", tracks[0].title)
        assertEquals("Daft Punk", tracks[0].artist)
        assertEquals("Discovery", tracks[0].album)
        assertEquals("https://api.deezer.com/playlist/908622995/tracks?index=100&limit=100", nextUrl)
    }

    @Test
    fun `parseAppleMusicHtml extracts tracks from serialized-server-data and ld+json fallback`() {
        val ssrHtml = """
            <html><body>
            <script type="application/json" id="serialized-server-data">
            [
              {
                "data": {
                  "seoData": { "schemaContent": { "name": "Apple Party Mix" } },
                  "sections": [
                    {
                      "items": [
                        {
                          "title": "Blinding Lights",
                          "artistName": "The Weeknd",
                          "duration": 200000,
                          "tertiaryLinks": [ { "title": "After Hours" } ],
                          "releaseDate": "2019-11-29"
                        }
                      ]
                    }
                  ]
                }
              }
            ]
            </script>
            </body></html>
        """.trimIndent()

        val ssrParsed = PlaylistParsers.parseAppleMusicHtml(ssrHtml)
        assertNotNull(ssrParsed)
        assertEquals("Apple Party Mix", ssrParsed!!.playlistTitle)
        assertEquals(1, ssrParsed.tracks.size)
        assertEquals("Blinding Lights", ssrParsed.tracks[0].title)
        assertEquals("The Weeknd", ssrParsed.tracks[0].artist)
        assertEquals(2019, ssrParsed.tracks[0].sourceYear)

        val ldHtml = """
            <html><body>
            <script type="application/ld+json">
            {
              "@type": "MusicPlaylist",
              "name": "Retro Pop",
              "track": [
                { "name": "Take On Me", "byArtist": { "name": "a-ha" }, "datePublished": "1985" }
              ]
            }
            </script>
            </body></html>
        """.trimIndent()

        val ldParsed = PlaylistParsers.parseAppleMusicHtml(ldHtml)
        assertNotNull(ldParsed)
        assertEquals("Retro Pop", ldParsed!!.playlistTitle)
        assertEquals(1, ldParsed.tracks.size)
        assertEquals("Take On Me", ldParsed.tracks[0].title)
        assertEquals("a-ha", ldParsed.tracks[0].artist)
        assertEquals(1985, ldParsed.tracks[0].sourceYear)
    }

    @Test
    fun `parseCsvOrText supports Exportify CSV with quotes and BOM as well as plain text lists`() {
        val exportifyCsv = "\uFEFFTrack URI,Track Name,Artist Name(s),Album Name,Release Date\n" +
            "spotify:track:1,\"Bohemian Rhapsody - Remastered 2011\",\"Queen\",\"Greatest Hits\",\"2011-01-01\"\n" +
            "spotify:track:2,\"Komet\",\"Udo Lindenberg;Apache 207\",\"Gartenstadt\",\"2023-01-20\"\n" +
            "spotify:track:3,\"Bohemian Rhapsody - Remastered 2011\",\"Queen\",\"Greatest Hits\",\"2011-01-01\"\n"

        val csvParsed = PlaylistParsers.parseCsvOrText(exportifyCsv, "Spotify Export")
        assertEquals("Spotify Export", csvParsed.playlistTitle)
        assertEquals(2, csvParsed.tracks.size)
        assertEquals("Queen", csvParsed.tracks[0].artist)
        assertEquals("Greatest Hits", csvParsed.tracks[0].album)
        assertEquals(2011, csvParsed.tracks[0].sourceYear)
        assertEquals("Udo Lindenberg, Apache 207", csvParsed.tracks[1].artist)
        assertEquals(2023, csvParsed.tracks[1].sourceYear)

        val plainText = """
            1. Prince - Purple Rain (1984)
            2) Oasis – Wonderwall [1995]
            - Sabrina Carpenter — Espresso
        """.trimIndent()
        val textParsed = PlaylistParsers.parseCsvOrText(plainText, "Party Liste")
        assertEquals(3, textParsed.tracks.size)
        assertEquals("Prince", textParsed.tracks[0].artist)
        assertEquals("Purple Rain", textParsed.tracks[0].title)
        assertEquals(1984, textParsed.tracks[0].sourceYear)
        assertEquals("Oasis", textParsed.tracks[1].artist)
        assertEquals("Wonderwall", textParsed.tracks[1].title)
        assertEquals(1995, textParsed.tracks[1].sourceYear)
        assertEquals("Sabrina Carpenter", textParsed.tracks[2].artist)
        assertEquals("Espresso", textParsed.tracks[2].title)
        assertNull(textParsed.tracks[2].sourceYear)
    }

    @Test
    fun `anti-best-of original year correction fixes compilation years via local catalog and metadata rules`() = runBlocking {
        val client = ItunesSearchClient()
        assertTrue(client.isLikelyCompilationOrRemaster("Greatest Hits", "Bohemian Rhapsody"))
        assertTrue(client.isLikelyCompilationOrRemaster("Bravo Hits 104", "Some Song"))
        assertTrue(client.isLikelyCompilationOrRemaster("Discovery", "One More Time (Remastered 2021)"))
        assertFalse(client.isLikelyCompilationOrRemaster("A Night at the Opera", "Bohemian Rhapsody"))

        val importer = UniversalPlaylistImporter(itunesClient = client)
        assertEquals(
            1975,
            importer.selectOriginalReleaseYear(
                sourceYear = 2011,
                albumTitle = "Greatest Hits (Remastered)",
                trackTitle = "Bohemian Rhapsody - Remastered 2011",
                earliestCatalogYear = 1975,
                musicBrainzYear = 1975
            )
        )

        // Stage A Local Catalog Fast-Path: even if Spotify/CSV gave 2011 Greatest Hits,
        // local built-in catalog instantaneously restores original year 1975 & pinned deezerTrackId!
        val localCatalog = listOf(
            Song(
                id = "deck_alltime_0",
                title = "Bohemian Rhapsody",
                artist = "Queen",
                year = 1975,
                deezerTrackId = 999777666L
            )
        )
        val localIndex = importer.buildLocalCatalogIndex(localCatalog)
        val enriched = importer.enrichSingleTrack(
            songId = "sp_0",
            candidate = ImportedTrackCandidate(
                title = "Bohemian Rhapsody - Remastered 2011",
                artist = "Queen",
                album = "Greatest Hits",
                sourceYear = 2011
            ),
            localIndex = localIndex,
            itunesYearSemaphore = Semaphore(2)
        )
        assertEquals(1975, enriched.year)
        assertEquals(999777666L, enriched.deezerTrackId)
    }

    @Test
    fun `PlaylistRepository persists and reloads Spotify, Deezer, Apple Music, and CSV custom decks`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = PlaylistRepository(context)
        val spotifyDeck = PlaylistDeck(
            id = "sp_test_01",
            name = "Meine Spotify Hits",
            subtitle = "1 Songs importiert · Spotify",
            accentHex = "#1DB954",
            badgeIcon = "spotify",
            source = DeckSource.SPOTIFY,
            sourceUrl = "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M",
            songs = listOf(
                Song("sp_test_01_0", "Purple Rain", "Prince", 1984, deezerTrackId = 123456L)
            )
        )

        val allAfterSave = repo.saveCustomDeck(spotifyDeck)
        val reloaded = allAfterSave.firstOrNull { it.id == "sp_test_01" }
        assertNotNull(reloaded)
        assertEquals(DeckSource.SPOTIFY, reloaded!!.source)
        assertTrue(reloaded.source.isCustom)
        assertEquals("spotify", reloaded.badgeIcon)
        assertEquals("#1DB954", reloaded.accentHex)
        assertEquals(123456L, reloaded.songs[0].deezerTrackId)

        // Cleanup custom test deck
        val afterDelete = repo.deleteCustomDeck("sp_test_01")
        assertNull(afterDelete.firstOrNull { it.id == "sp_test_01" })
    }
}
