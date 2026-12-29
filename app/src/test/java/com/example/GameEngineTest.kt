package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.CandidateTrack
import com.example.data.ItunesSearchClient
import com.example.data.PlaylistRepository
import com.example.data.YouTubePlaylistImporter
import com.example.engine.GameEngine
import com.example.model.AudioPlaybackState
import com.example.model.DeckSource
import com.example.model.GameMode
import com.example.model.GamePhase
import com.example.model.PlaylistDeck
import com.example.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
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
class GameEngineTest {

    private fun sampleDeck(): PlaylistDeck = PlaylistDeck(
        id = "test_deck",
        name = "Test Deck",
        subtitle = "Test",
        accentHex = "#FF4D6D",
        badgeIcon = "star",
        source = DeckSource.BUILT_IN,
        songs = listOf(
            Song("s1", "Bohemian Rhapsody", "Queen", 1975),
            Song("s2", "Purple Rain", "Prince", 1984),
            Song("s3", "Wonderwall", "Oasis", 1995),
            Song("s4", "Uptown Funk", "Bruno Mars", 2014),
            Song("s5", "Espresso", "Sabrina Carpenter", 2024),
            Song("s6", "Over the Rainbow", "Judy Garland", 1939)
        )
    )

    @Test
    fun `all nine built-in decks load with expected song counts year ranges and punk-free metal deck`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = PlaylistRepository(context)
        val decks = repo.loadAllDecks().filter { it.source == DeckSource.BUILT_IN }
        assertEquals(9, decks.size)

        val expectedCounts = mapOf(
            "deck_alltime" to 300,
            "deck_hitster_classic_de" to 308,
            "deck_pop_1950" to 300,
            "deck_rock" to 300,
            "deck_deutsch" to 300,
            "deck_party" to 300,
            "deck_pop_party_2000s" to 280,
            "deck_party_pop_1990_2020" to 280,
            "deck_alt_rock_metal" to 280
        )
        expectedCounts.forEach { (id, expected) ->
            val deck = decks.first { it.id == id }
            assertEquals("Expected $expected songs in ${deck.name}", expected, deck.songs.size)
            assertEquals("Expected unique IDs in ${deck.name}", expected, deck.songs.map { it.id }.toSet().size)
            val missingPinned = deck.songs.filter { (it.deezerTrackId ?: 0L) <= 0L }
            assertTrue(
                "All songs in ${deck.name} must have a pinned deezerTrackId (missing: ${missingPinned.take(5).map { it.title }})",
                missingPinned.isEmpty()
            )
        }

        val allTime = decks.first { it.id == "deck_alltime" }
        assertEquals(1939, allTime.minYear)
        assertEquals(2026, allTime.maxYear)

        val popDeck = decks.first { it.id == "deck_pop_1950" }
        assertTrue("Pop deck minYear should be >= 1950", popDeck.minYear >= 1950)
        assertTrue("Pop deck maxYear should be >= 2024", popDeck.maxYear >= 2024)

        val party2000s = decks.first { it.id == "deck_pop_party_2000s" }
        assertTrue("Party 2000s minYear should be >= 2000", party2000s.minYear >= 2000)
        assertTrue("Party 2000s maxYear should be <= 2025", party2000s.maxYear <= 2025)

        val party9020 = decks.first { it.id == "deck_party_pop_1990_2020" }
        assertTrue("Party 1990-2020 minYear should be >= 1990", party9020.minYear >= 1990)
        assertTrue("Party 1990-2020 maxYear should be <= 2020", party9020.maxYear <= 2020)

        val altMetal = decks.first { it.id == "deck_alt_rock_metal" }
        val bannedPunkArtists = setOf(
            "green day", "blink-182", "the offspring", "sum 41", "ramones",
            "sex pistols", "the clash", "bad religion", "nofx", "rise against",
            "good charlotte", "simple plan", "my chemical romance", "fall out boy",
            "paramore", "die toten hosen", "die ärzte", "die aerzte", "broilers",
            "billy talent", "pennywise", "rancid", "misfits", "dead kennedys", "anti-flag"
        )
        altMetal.songs.forEach { song ->
            val artistLower = song.artist.lowercase()
            assertFalse(
                "Alt Rock & Metal deck must not contain punk artist: ${song.artist}",
                bannedPunkArtists.any { banned -> artistLower.contains(banned) }
            )
        }
    }

    @Test
    fun `each player starts with one card earliest starter begins and mystery song stays spoiler-free`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val engine = GameEngine(scope, { _, _ -> }, {})
            engine.setActiveDeck(sampleDeck())
            engine.joinPlayer("Lena", "#FF4D6D", "🎧")
            engine.joinPlayer("Max", "#3A86FF", "🎸")

            val started = engine.startGame()
            assertTrue(started.isSuccess)

            val st = engine.state.value
            assertEquals(GamePhase.TURN_ACTIVE, st.phase)
            assertEquals(1, st.players[0].timeline.size)
            assertEquals(1, st.players[1].timeline.size)

            // Earliest starter card year must start at index 0
            val activePlayer = st.activePlayer!!
            val otherPlayer = st.players.first { it.id != activePlayer.id }
            assertEquals(st.players[0].id, activePlayer.id)
            assertTrue(
                "Starter (${activePlayer.timeline[0].year}) must have <= year than other (${otherPlayer.timeline[0].year})",
                activePlayer.timeline[0].year <= otherPlayer.timeline[0].year
            )

            // Anti-spoiler check: client JSON during TURN_ACTIVE must NOT contain the mystery song title
            val mystery = st.currentMysterySong!!
            val clientJson = engine.buildClientStateJson(activePlayer.id, AudioPlaybackState())
            assertFalse("Mystery song title must not leak in TURN_ACTIVE JSON", clientJson.contains(mystery.title))

            // Non-active player cannot place
            val wrongPlayerRes = engine.placeCard(otherPlayer.id, 0)
            assertTrue(wrongPlayerRes.isFailure)

            // Active player places card correctly based on starter year
            val starterYear = activePlayer.timeline[0].year
            val correctSlot = if (mystery.year <= starterYear) 0 else 1
            val placeRes = engine.placeCard(activePlayer.id, correctSlot)
            assertTrue(placeRes.isSuccess)
            assertTrue(placeRes.getOrThrow()!!.correctPlacement)
            assertEquals(2, engine.state.value.players[0].timeline.size)
            assertEquals(GamePhase.TURN_REVEALED, engine.state.value.phase)

            // Bonus confirmation awards +3 for both title and artist
            engine.setBonusConfirmation(null, titleGuessed = true, artistGuessed = true)
            assertEquals(3, engine.state.value.players[0].bonusPoints)

            // Toggling artist off reduces bonus cleanly to +1
            engine.setBonusConfirmation(null, titleGuessed = true, artistGuessed = false)
            assertEquals(1, engine.state.value.players[0].bonusPoints)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `fair final round lets all players finish round and uses bonus points as tie-breaker`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val engine = GameEngine(scope, { _, _ -> }, {})
            engine.setActiveDeck(sampleDeck())
            engine.updateSettings(engine.state.value.settings.copy(targetCards = 2, turnDurationSec = 45))
            engine.joinPlayer("Anna", "#FF4D6D", "🎧")
            engine.joinPlayer("Ben", "#3A86FF", "🎸")
            assertTrue(engine.startGame().isSuccess)

            // Turn 1: Player 0 places correctly -> reaches targetCards (2)
            val st1 = engine.state.value
            val p0 = st1.players[0]
            val p1 = st1.players[1]
            val song1 = st1.currentMysterySong!!
            val slot1 = if (song1.year <= p0.timeline[0].year) 0 else 1
            assertTrue(engine.placeCard(p0.id, slot1).isSuccess)
            assertTrue(engine.state.value.isFinalRound)
            engine.setBonusConfirmation(null, titleGuessed = true, artistGuessed = false) // +1 bonus

            // Calling nextTurn must NOT end mid-round: Player 1 still gets an equal turn!
            assertTrue(engine.nextTurn(null).isSuccess)
            val st2 = engine.state.value
            assertEquals(GamePhase.TURN_ACTIVE, st2.phase)
            assertEquals(p1.id, st2.activePlayer?.id)
            assertTrue(st2.isFinalRound)

            // Turn 2: Player 1 also places correctly -> tied at 2 cards, wins tie-breaker with +3 bonus!
            val song2 = st2.currentMysterySong!!
            val slot2 = if (song2.year <= p1.timeline[0].year) 0 else 1
            assertTrue(engine.placeCard(p1.id, slot2).isSuccess)
            engine.setBonusConfirmation(null, titleGuessed = true, artistGuessed = true) // +3 bonus

            // End of round -> now GAME_OVER with tie-breaker won by Player 1
            assertTrue(engine.nextTurn(null).isSuccess)
            val finalState = engine.state.value
            assertEquals(GamePhase.GAME_OVER, finalState.phase)
            assertTrue(finalState.wonByTieBreaker)
            assertEquals(listOf(p1.id), finalState.winnerIds)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `turn timer waits until audio plays resets on skip and previewSlot supports null`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val engine = GameEngine(scope, { _, _ -> }, {})
            engine.setActiveDeck(sampleDeck())
            engine.updateSettings(engine.state.value.settings.copy(turnDurationSec = 45))
            engine.joinPlayer("Lena", "#FF4D6D", "🎧")
            engine.joinPlayer("Max", "#3A86FF", "🎸")
            assertTrue(engine.startGame().isSuccess)

            val st = engine.state.value
            val activeId = st.activePlayer!!.id
            val firstSongId = st.currentMysterySong!!.id

            // Timer waits until host confirms audio playback
            assertTrue(st.timer.enabled)
            assertFalse(st.timer.running)

            engine.onAudioStartedPlaying(firstSongId)
            assertTrue(engine.state.value.timer.running)

            // Preview slot sets and clears cleanly
            engine.previewSlot(activeId, 1)
            assertEquals(1, engine.state.value.pendingSlotIndex)
            engine.previewSlot(activeId, null)
            assertNull(engine.state.value.pendingSlotIndex)

            // Skipping draws a new song for the SAME player and pauses/resets timer
            assertTrue(engine.skipCurrentSong("Song nicht abspielbar – neuer Song wird geladen…").isSuccess)
            val skippedState = engine.state.value
            assertEquals(activeId, skippedState.activePlayer?.id)
            assertFalse(skippedState.currentMysterySong?.id == firstSongId)
            assertFalse(skippedState.timer.running)
            assertEquals(45_000L, skippedState.timer.remainingMs)
            assertEquals("Song nicht abspielbar – neuer Song wird geladen…", skippedState.statusBanner)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `extractPlaylistId parses YouTube Music and standard URLs`() {
        val importer = YouTubePlaylistImporter()
        assertEquals(
            "PL1234567890abcdef",
            importer.extractPlaylistId("https://music.youtube.com/playlist?list=PL1234567890abcdef&si=xyz")
        )
        assertEquals(
            "OLAK5uy_n0123456789",
            importer.extractPlaylistId("https://www.youtube.com/watch?v=abc&list=OLAK5uy_n0123456789")
        )
        assertNull(importer.extractPlaylistId("https://example.com/not-a-playlist"))
    }

    @Test
    fun `track matcher rejects wrong songs covers and prefers studio originals over live or remix`() {
        val client = ItunesSearchClient()

        // 1. Completely different song by same artist MUST be rejected
        assertNull(
            client.scoreCandidate(
                reqTitle = "Kogong",
                reqArtist = "Mark Forster",
                preferredYear = 2017,
                candidate = CandidateTrack("Weiter (Right Now)", "Mark Forster", "TAPE", 2016, "https://x/1.m4a", null)
            )
        )

        // 2. Instrumental cover crediting "Org.: Sportfreunde Stiller" in title MUST be rejected
        assertNull(
            client.scoreCandidate(
                reqTitle = "'54, '74, '90, 2006",
                reqArtist = "Sportfreunde Stiller",
                preferredYear = 2006,
                candidate = CandidateTrack(
                    "54, 74, 90, 2006 (Instrumental - Guitar - Org.: Sportfreunde Stiller)",
                    "BERLIN SOUND PROJECT",
                    "Guitar Covers",
                    2006,
                    "https://x/2.m4a",
                    null
                )
            )
        )

        // 3. Single-word title "One" must NOT match "Someone Like You"
        assertNull(
            client.scoreCandidate(
                reqTitle = "One",
                reqArtist = "U2",
                preferredYear = 1991,
                candidate = CandidateTrack("Someone Like You", "U2", "Test", 1991, "https://x/3.m4a", null)
            )
        )

        // 4. Studio original MUST decisively outscore Live and Remix versions
        val studioScore = client.scoreCandidate(
            reqTitle = "Skandal im Sperrbezirk",
            reqArtist = "Spider Murphy Gang",
            preferredYear = 1981,
            candidate = CandidateTrack("Skandal im Sperrbezirk", "Spider Murphy Gang", "Dolce Vita", 1981, "https://x/4.m4a", null)
        )
        val liveScore = client.scoreCandidate(
            reqTitle = "Skandal im Sperrbezirk",
            reqArtist = "Spider Murphy Gang",
            preferredYear = 1981,
            candidate = CandidateTrack("Skandal im Sperrbezirk (Live In Der Olympiahalle München)", "Spider Murphy Gang", "40 Jahre Rock'n'Roll (Live)", 2007, "https://x/5.m4a", null)
        )
        assertTrue("Studio original must be accepted", studioScore != null && studioScore >= 180)
        assertTrue("Live version must be rejected or far lower than studio", liveScore == null || liveScore < studioScore!! - 80)

        // 5. Reversed collaboration order & "Live Is Life" title both match cleanly
        val collabScore = client.scoreCandidate(
            reqTitle = "Komet",
            reqArtist = "Udo Lindenberg & Apache 207",
            preferredYear = 2023,
            candidate = CandidateTrack("Komet", "Apache 207 & Udo Lindenberg", "Gartenstadt", 2023, "https://x/6.m4a", null)
        )
        assertTrue("Reversed artist order should score high", collabScore != null && collabScore >= 180)

        val liveIsLifeScore = client.scoreCandidate(
            reqTitle = "Live Is Life",
            reqArtist = "Opus",
            preferredYear = 1984,
            candidate = CandidateTrack("Live is Life", "Opus", "Live Is Life", 1984, "https://x/7.m4a", null)
        )
        assertTrue("'Live Is Life' must not be falsely penalized as a live concert recording", liveIsLifeScore != null && liveIsLifeScore >= 180)
    }

    @Test
    fun `battle mode shares starter waits for all players and awards scaled speed bonus points`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            // Case A: 2 players -> faster correct gets +1, slower correct gets 0
            var fakeNow = 10_000L
            val engine2 = GameEngine(scope, { _, _ -> }, {}, clockNowMs = { fakeNow })
            engine2.setActiveDeck(sampleDeck())
            engine2.updateSettings(engine2.state.value.settings.copy(gameMode = GameMode.BATTLE, targetCards = 5))
            val pA = engine2.joinPlayer("Anna", "#FF4D6D", "🎧")
            val pB = engine2.joinPlayer("Ben", "#3A86FF", "🎸")
            assertTrue(engine2.startGame().isSuccess)

            val st2 = engine2.state.value
            assertEquals(GameMode.BATTLE, st2.settings.gameMode)
            assertEquals(st2.players[0].timeline[0].id, st2.players[1].timeline[0].id)

            val mystery2 = st2.currentMysterySong!!
            val starterYear2 = st2.players[0].timeline[0].year
            val correctSlot2 = if (mystery2.year <= starterYear2) 0 else 1

            fakeNow = 12_000L
            engine2.onAudioStartedPlaying(mystery2.id)

            // Ben submits first (1.2s) -> still TURN_ACTIVE waiting for Anna
            fakeNow = 13_200L
            assertTrue(engine2.placeCard(pB.id, correctSlot2).isSuccess)
            assertEquals(GamePhase.TURN_ACTIVE, engine2.state.value.phase)
            assertEquals(1, engine2.state.value.battleSubmissions.size)

            // Anna submits second (4.5s) -> now TURN_REVEALED
            fakeNow = 16_500L
            assertTrue(engine2.placeCard(pA.id, correctSlot2).isSuccess)
            val rev2 = engine2.state.value.battleReveal
            assertEquals(GamePhase.TURN_REVEALED, engine2.state.value.phase)
            assertNotNull(rev2)

            val outBen = rev2!!.outcomes.first { it.playerId == pB.id }
            val outAnna = rev2.outcomes.first { it.playerId == pA.id }
            assertEquals(1, outBen.bonusPointsEarned)
            assertEquals(1, outBen.speedRank)
            assertEquals(0, outAnna.bonusPointsEarned)
            assertEquals(2, outAnna.speedRank)
            assertEquals(1, engine2.state.value.players.first { it.id == pB.id }.bonusPoints)
            assertEquals(0, engine2.state.value.players.first { it.id == pA.id }.bonusPoints)

            // Case B: 4 players -> top 3 fastest correct get +3, +2, +1; 4th wrong gets 0 & missedCard
            var fakeNow4 = 50_000L
            val engine4 = GameEngine(scope, { _, _ -> }, {}, clockNowMs = { fakeNow4 })
            engine4.setActiveDeck(sampleDeck())
            engine4.updateSettings(engine4.state.value.settings.copy(gameMode = GameMode.BATTLE, targetCards = 5))
            val q1 = engine4.joinPlayer("P1", "#FF4D6D", "🎧")
            val q2 = engine4.joinPlayer("P2", "#3A86FF", "🎸")
            val q3 = engine4.joinPlayer("P3", "#2EC4B6", "🔥")
            val q4 = engine4.joinPlayer("P4", "#FFBE0B", "⚡")
            assertTrue(engine4.startGame().isSuccess)

            val st4 = engine4.state.value
            val mystery4 = st4.currentMysterySong!!
            val starterYear4 = st4.players[0].timeline[0].year
            val correct4 = if (mystery4.year <= starterYear4) 0 else 1
            val wrong4 = if (correct4 == 0) 1 else 0

            fakeNow4 = 51_000L
            engine4.onAudioStartedPlaying(mystery4.id)

            // q4 submits fastest (0.5s) but WRONG -> 0 bonus, goes into missedCards
            fakeNow4 = 51_500L
            assertTrue(engine4.placeCard(q4.id, wrong4).isSuccess)
            // q2 fastest correct (1.0s) -> +3
            fakeNow4 = 52_000L
            assertTrue(engine4.placeCard(q2.id, correct4).isSuccess)
            // q1 2nd fastest correct (2.5s) -> +2
            fakeNow4 = 53_500L
            assertTrue(engine4.placeCard(q1.id, correct4).isSuccess)
            // q3 3rd fastest correct (4.0s) -> +1
            fakeNow4 = 55_000L
            assertTrue(engine4.placeCard(q3.id, correct4).isSuccess)

            val rev4 = engine4.state.value.battleReveal!!
            assertEquals(3, rev4.outcomes.first { it.playerId == q2.id }.bonusPointsEarned)
            assertEquals(2, rev4.outcomes.first { it.playerId == q1.id }.bonusPointsEarned)
            assertEquals(1, rev4.outcomes.first { it.playerId == q3.id }.bonusPointsEarned)
            assertEquals(0, rev4.outcomes.first { it.playerId == q4.id }.bonusPointsEarned)
            assertFalse(rev4.outcomes.first { it.playerId == q4.id }.correctPlacement)

            val q4Player = engine4.state.value.players.first { it.id == q4.id }
            assertEquals(1, q4Player.missedCards.size)
            assertEquals(mystery4.id, q4Player.missedCards[0].id)

            // Case C: 3 players -> +2, +1, 0
            var fakeNow3 = 80_000L
            val engine3 = GameEngine(scope, { _, _ -> }, {}, clockNowMs = { fakeNow3 })
            engine3.setActiveDeck(sampleDeck())
            engine3.updateSettings(engine3.state.value.settings.copy(gameMode = GameMode.BATTLE, targetCards = 5))
            val r1 = engine3.joinPlayer("A", "#FF4D6D", "🎧")
            val r2 = engine3.joinPlayer("B", "#3A86FF", "🎸")
            val r3 = engine3.joinPlayer("C", "#2EC4B6", "🔥")
            assertTrue(engine3.startGame().isSuccess)
            val m3 = engine3.state.value.currentMysterySong!!
            val c3 = if (m3.year <= engine3.state.value.players[0].timeline[0].year) 0 else 1
            fakeNow3 = 81_000L
            engine3.onAudioStartedPlaying(m3.id)
            fakeNow3 = 82_000L; engine3.placeCard(r1.id, c3)
            fakeNow3 = 83_000L; engine3.placeCard(r2.id, c3)
            fakeNow3 = 84_000L; engine3.placeCard(r3.id, c3)
            val rev3 = engine3.state.value.battleReveal!!
            assertEquals(2, rev3.outcomes.first { it.playerId == r1.id }.bonusPointsEarned)
            assertEquals(1, rev3.outcomes.first { it.playerId == r2.id }.bonusPointsEarned)
            assertEquals(0, rev3.outcomes.first { it.playerId == r3.id }.bonusPointsEarned)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `missed cards are recorded in classic mode and serialized only at GAME_OVER`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val engine = GameEngine(scope, { _, _ -> }, {})
            engine.setActiveDeck(sampleDeck())
            engine.updateSettings(engine.state.value.settings.copy(targetCards = 2))
            engine.joinPlayer("Lena", "#FF4D6D", "🎧")
            engine.joinPlayer("Max", "#3A86FF", "🎸")
            assertTrue(engine.startGame().isSuccess)

            // Player 0 places WRONG -> recorded in missedCards
            val st1 = engine.state.value
            val p0 = st1.players[0]
            val p1 = st1.players[1]
            val m1 = st1.currentMysterySong!!
            val wrongSlot = if (m1.year <= p0.timeline[0].year) 1 else 0
            val res1 = engine.placeCard(p0.id, wrongSlot)
            assertTrue(res1.isSuccess)
            assertFalse(res1.getOrThrow()!!.correctPlacement)
            assertEquals(1, engine.state.value.players[0].missedCards.size)
            assertEquals(m1.id, engine.state.value.players[0].missedCards[0].id)

            // During TURN_REVEALED (not GAME_OVER), missedCards list should stay empty in client JSON
            val revealPlayers = JSONObject(engine.buildClientStateJson(p0.id, AudioPlaybackState())).getJSONArray("players")
            val revealP0 = (0 until revealPlayers.length()).map { revealPlayers.getJSONObject(it) }.first { it.getString("id") == p0.id }
            assertEquals(1, revealP0.getInt("missedCount"))
            assertEquals(0, revealP0.getJSONArray("missedCards").length())

            // Next turn: Player 1 places CORRECT -> reaches targetCards (2) on last player of round
            assertTrue(engine.nextTurn(null).isSuccess)
            val st2 = engine.state.value
            val m2 = st2.currentMysterySong!!
            val correctSlot = if (m2.year <= p1.timeline[0].year) 0 else 1
            assertTrue(engine.placeCard(p1.id, correctSlot).isSuccess)
            assertTrue(engine.nextTurn(null).isSuccess)
            assertEquals(GamePhase.GAME_OVER, engine.state.value.phase)

            // At GAME_OVER, missedCards MUST be populated in client JSON for end-of-game timeline review
            val gameOverPlayers = JSONObject(engine.buildClientStateJson(p0.id, AudioPlaybackState())).getJSONArray("players")
            val gameOverP0 = (0 until gameOverPlayers.length()).map { gameOverPlayers.getJSONObject(it) }.first { it.getString("id") == p0.id }
            val missedArr = gameOverP0.getJSONArray("missedCards")
            assertEquals(1, missedArr.length())
            assertEquals(m1.title, missedArr.getJSONObject(0).getString("title"))
            assertEquals(m1.year, missedArr.getJSONObject(0).getInt("year"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `battle mode allows repositioning locked card and recalculates elapsed speed bonus time`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            var fakeNow = 10_000L
            val engine = GameEngine(scope, { _, _ -> }, {}, clockNowMs = { fakeNow })
            engine.setActiveDeck(sampleDeck())
            engine.updateSettings(engine.state.value.settings.copy(gameMode = GameMode.BATTLE, targetCards = 5))
            val pA = engine.joinPlayer("Anna", "#FF4D6D", "🎧")
            val pB = engine.joinPlayer("Ben", "#3A86FF", "🎸")
            assertTrue(engine.startGame().isSuccess)

            val st = engine.state.value
            val mystery = st.currentMysterySong!!
            val starterYear = st.players[0].timeline[0].year
            val correctSlot = if (mystery.year <= starterYear) 0 else 1
            val wrongSlot = if (correctSlot == 0) 1 else 0

            fakeNow = 12_000L
            engine.onAudioStartedPlaying(mystery.id)

            // Anna locks in first at +1.5s into wrongSlot -> still TURN_ACTIVE, JSON exposes her slot & time
            fakeNow = 13_500L
            assertTrue(engine.placeCard(pA.id, wrongSlot).isSuccess)
            assertEquals(GamePhase.TURN_ACTIVE, engine.state.value.phase)
            val jsonAfterFirst = JSONObject(engine.buildClientStateJson(pA.id, AudioPlaybackState())).getJSONObject("battle")
            assertTrue(jsonAfterFirst.getBoolean("mySubmitted"))
            assertEquals(wrongSlot, jsonAfterFirst.getInt("mySubmittedSlot"))
            assertEquals(1500L, jsonAfterFirst.getLong("myElapsedMs"))

            // Anna drags her face-down card to correctSlot at +4.0s -> stays TURN_ACTIVE, slot & elapsedMs update!
            fakeNow = 16_000L
            assertTrue(engine.placeCard(pA.id, correctSlot).isSuccess)
            assertEquals(GamePhase.TURN_ACTIVE, engine.state.value.phase)
            val subA = engine.state.value.battleSubmissions[pA.id]!!
            assertEquals(correctSlot, subA.slotIndex)
            assertEquals(4000L, subA.elapsedMs)

            // Ben submits at +2.5s (faster than Anna's updated 4.0s!) -> reveals immediately and Ben gets +1 speed bonus
            fakeNow = 14_500L
            assertTrue(engine.placeCard(pB.id, correctSlot).isSuccess)
            assertEquals(GamePhase.TURN_REVEALED, engine.state.value.phase)
            val rev = engine.state.value.battleReveal!!
            val outA = rev.outcomes.first { it.playerId == pA.id }
            val outB = rev.outcomes.first { it.playerId == pB.id }
            assertTrue(outA.correctPlacement)
            assertTrue(outB.correctPlacement)
            assertEquals(4000L, outA.elapsedMs)
            assertEquals(2500L, outB.elapsedMs)
            assertEquals(1, outB.bonusPointsEarned)
            assertEquals(0, outA.bonusPointsEarned)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `classic reveal nextUp preview and one-tap mode switching between rounds and game over work seamlessly`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val engine = GameEngine(scope, { _, _ -> }, {})
            engine.setActiveDeck(sampleDeck())
            engine.updateSettings(engine.state.value.settings.copy(gameMode = GameMode.CLASSIC, targetCards = 2))
            val p1 = engine.joinPlayer("Lena", "#FF4D6D", "🎧")
            val p2 = engine.joinPlayer("Max", "#3A86FF", "🎸")

            // Lobby mode switching works
            assertTrue(engine.setGameMode(GameMode.BATTLE).isSuccess)
            assertEquals(GameMode.BATTLE, engine.state.value.settings.gameMode)
            assertTrue(engine.setGameMode(GameMode.CLASSIC).isSuccess)
            assertEquals(GameMode.CLASSIC, engine.state.value.settings.gameMode)

            assertTrue(engine.startGame().isSuccess)

            // Mode switching is blocked during TURN_ACTIVE
            assertTrue(engine.setGameMode(GameMode.BATTLE).isFailure)
            val activeJson = JSONObject(engine.buildClientStateJson(p1.id, AudioPlaybackState()))
            assertFalse(activeJson.getBoolean("canSwitchMode"))

            // First player places a card -> TURN_REVEALED
            val st1 = engine.state.value
            val firstPlayer = st1.players[0]
            val secondPlayer = st1.players[1]
            val m1 = st1.currentMysterySong!!
            val wrongSlot1 = if (m1.year <= firstPlayer.timeline[0].year) 1 else 0
            assertTrue(engine.placeCard(firstPlayer.id, wrongSlot1).isSuccess)

            // Next-Up preview in Classic points to secondPlayer
            val revealJson = JSONObject(engine.buildClientStateJson(secondPlayer.id, AudioPlaybackState()))
            assertTrue(revealJson.getBoolean("canSwitchMode"))
            val nextUp = revealJson.getJSONObject("nextUp")
            assertFalse(nextUp.getBoolean("gameEndsNext"))
            assertEquals("CLASSIC", nextUp.getString("nextGameMode"))
            assertEquals(secondPlayer.id, nextUp.getString("playerId"))

            // Switch to BATTLE mid-reveal -> keeps Classic reveal intact, updates nextUp to BATTLE!
            assertTrue(engine.setGameMode(GameMode.BATTLE, firstPlayer.id).isSuccess)
            assertNotNull(engine.state.value.reveal)
            val switchedRevealJson = JSONObject(engine.buildClientStateJson(secondPlayer.id, AudioPlaybackState()))
            assertEquals("BATTLE", switchedRevealJson.getJSONObject("nextUp").getString("nextGameMode"))

            // Advance to next turn -> starts a BATTLE turn while preserving all existing timelines & points!
            assertTrue(engine.nextTurn(firstPlayer.id).isSuccess)
            assertEquals(GamePhase.TURN_ACTIVE, engine.state.value.phase)
            assertEquals(GameMode.BATTLE, engine.state.value.settings.gameMode)

            // Both players place correctly in Battle -> both reach targetCards (2) -> gameEndsNext == true!
            val battleSong = engine.state.value.currentMysterySong!!
            val slotFirst = if (battleSong.year <= engine.state.value.players[0].timeline[0].year) 0 else 1
            val slotSecond = if (battleSong.year <= engine.state.value.players[1].timeline[0].year) 0 else 1
            assertTrue(engine.placeCard(firstPlayer.id, slotFirst).isSuccess)
            assertTrue(engine.placeCard(secondPlayer.id, slotSecond).isSuccess)
            assertEquals(GamePhase.TURN_REVEALED, engine.state.value.phase)
            val endPreview = engine.getNextTurnPreview()
            assertNotNull(endPreview)
            assertTrue(endPreview!!.gameEndsNext)

            // Advance -> GAME_OVER, switch back to CLASSIC, then direct restartGame() jumps right into TURN_ACTIVE!
            assertTrue(engine.nextTurn(null).isSuccess)
            assertEquals(GamePhase.GAME_OVER, engine.state.value.phase)
            assertTrue(engine.setGameMode(GameMode.CLASSIC).isSuccess)
            assertTrue(engine.restartGame().isSuccess)
            assertEquals(GamePhase.TURN_ACTIVE, engine.state.value.phase)
            assertEquals(GameMode.CLASSIC, engine.state.value.settings.gameMode)
            assertEquals(1, engine.state.value.players[0].timeline.size)
            assertEquals(1, engine.state.value.players[1].timeline.size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `youtube browse api parser extracts music playlist tracks and continuation token up to 500 cap`() {
        assertEquals(500, YouTubePlaylistImporter.MAX_IMPORT_SONGS)
        val importer = YouTubePlaylistImporter()
        val sampleBrowseJson = JSONObject(
            """
            {
              "header": {
                "musicResponsiveHeaderRenderer": {
                  "title": { "runs": [ { "text": "Christmas Party 242" } ] }
                }
              },
              "contents": {
                "twoColumnBrowseResultsRenderer": {
                  "secondaryContents": {
                    "sectionListRenderer": {
                      "contents": [
                        {
                          "musicPlaylistShelfRenderer": {
                            "contents": [
                              {
                                "musicResponsiveListItemRenderer": {
                                  "playlistItemData": { "videoId": "E8gmARGvPlI" },
                                  "flexColumns": [
                                    {
                                      "musicResponsiveListItemFlexColumnRenderer": {
                                        "text": { "runs": [ { "text": "Last Christmas" } ] }
                                      }
                                    },
                                    {
                                      "musicResponsiveListItemFlexColumnRenderer": {
                                        "text": { "runs": [ { "text": "Wham!" }, { "text": " • " }, { "text": "1984" } ] }
                                      }
                                    }
                                  ]
                                }
                              },
                              {
                                "continuationItemRenderer": {
                                  "continuationEndpoint": {
                                    "continuationCommand": {
                                      "token": "NEXT_PAGE_TOKEN_101"
                                    }
                                  }
                                }
                              }
                            ]
                          }
                        }
                      ]
                    }
                  }
                }
              }
            }
            """.trimIndent()
        )
        val parsed = importer.parseBrowsePageJson(sampleBrowseJson)
        assertEquals("Christmas Party 242", parsed.playlistTitle)
        assertEquals(1, parsed.items.size)
        assertEquals("E8gmARGvPlI", parsed.items[0].videoId)
        assertEquals("Last Christmas", parsed.items[0].rawTitle)
        assertEquals("Wham!", parsed.items[0].rawChannel)
        assertEquals(listOf("NEXT_PAGE_TOKEN_101"), parsed.continuationTokens)
    }
}
