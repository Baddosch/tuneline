package com.example

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class YouTubeMusicFetcherTest {

    @Test
    fun normalizePlaylistId_stripsInvalidChars() {
        assertEquals(
            "PL4fGSI1pDJn5kI81J1fYWK5eZRl1zJ5kM",
            YouTubeMusicFetcher.normalizePlaylistId("  PL4fGSI1pDJn5kI81J1fYWK5eZRl1zJ5kM&si=xyz  ".substringBefore("&"))
        )
        assertEquals(
            "RDCLAK5uy_abc-123",
            YouTubeMusicFetcher.normalizePlaylistId("RDCLAK5uy_abc-123!@#")
        )
    }

    @Test
    fun parseInnerTubePage_extractsHeaderTracksAndContinuation() {
        val raw = """
            {
              "header": {
                "musicResponsiveHeaderRenderer": {
                  "title": { "runs": [ { "text": "Rock Klassiker" } ] }
                }
              },
              "contents": {
                "items": [
                  {
                    "musicResponsiveListItemRenderer": {
                      "flexColumns": [
                        { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "Bohemian Rhapsody" } ] } } },
                        { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "Queen" }, { "text": " • " }, { "text": "5:55" } ] } } },
                        { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "A Night at the Opera" } ] } } }
                      ]
                    }
                  },
                  {
                    "playlistVideoRenderer": {
                      "title": { "runs": [ { "text": "Nirvana - Smells Like Teen Spirit (Official Music Video)" } ] },
                      "shortBylineText": { "runs": [ { "text": "Nirvana - Topic" } ] }
                    }
                  }
                ],
                "continuations": [
                  { "nextContinuationData": { "continuation": "CONT_TOKEN_42" } }
                ]
              }
            }
        """.trimIndent()

        val parsed = YouTubeMusicFetcher.parseInnerTubePage(JSONObject(raw))
        assertEquals("Rock Klassiker", parsed.title)
        assertEquals(2, parsed.tracks.size)
        assertEquals("Bohemian Rhapsody", parsed.tracks[0].title)
        assertEquals("Queen", parsed.tracks[0].artist)
        assertEquals("A Night at the Opera", parsed.tracks[0].album)
        assertEquals("Nirvana - Smells Like Teen Spirit (Official Music Video)", parsed.tracks[1].title)
        assertEquals("Nirvana", parsed.tracks[1].artist)
        assertEquals("CONT_TOKEN_42", parsed.nextContinuation)
    }
}
