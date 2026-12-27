package io.redpotify.app

import io.redpotify.app.data.lyrics.LrclibClient
import io.redpotify.app.data.sponsorblock.SponsorBlockClient
import io.redpotify.app.data.sponsorblock.SponsorBlockHandler
import io.redpotify.app.data.sponsorblock.SponsorSegment
import io.redpotify.app.data.youtube.TrackMatcher
import io.redpotify.app.domain.model.AudioCandidate
import io.redpotify.app.domain.model.SpotifyTrack
import io.redpotify.app.player.QueueManager
import io.redpotify.app.player.RepeatMode
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class MatchingQueueLyricsSponsorBlockTest {

    @Test
    fun trackMatcherPrefersOfficialAudioAndPenalizesLiveRemixCover() {
        val target = SpotifyTrack(
            id = "sp1",
            name = "Blinding Lights",
            artists = listOf("The Weeknd"),
            durationMs = 200_000L
        )
        val official = AudioCandidate("ytmusic", "aaaaaaaaaaa", "Blinding Lights", "The Weeknd - Topic", 200L)
        val live = AudioCandidate("youtube", "bbbbbbbbbbb", "Blinding Lights (Live at Stadium)", "FanChannel", 202L)
        val slowed = AudioCandidate("youtube", "ccccccccccc", "Blinding Lights (Slowed + Reverb)", "Vibes", 230L)
        val wrongDur = AudioCandidate("youtube", "ddddddddddd", "Blinding Lights", "The Weeknd", 500L)

        val best = TrackMatcher.pickBestCandidate(target, listOf(live, slowed, wrongDur, official))
        assertEquals("aaaaaaaaaaa", best?.videoId)
        assertTrue(TrackMatcher.scoreCandidate(target, official) > TrackMatcher.scoreCandidate(target, live))
        assertEquals(-1000, TrackMatcher.scoreCandidate(target, wrongDur))
    }

    @Test
    fun trackMatcherAllowsLiveWhenOriginalTrackIsLive() {
        val target = SpotifyTrack(
            id = "sp_live",
            name = "Hotel California (Live)",
            artists = listOf("Eagles"),
            durationMs = 390_000L
        )
        val liveCand = AudioCandidate("ytmusic", "eeeeeeeeeee", "Hotel California (Live)", "Eagles - Topic", 391L)
        assertTrue(TrackMatcher.scoreCandidate(target, liveCand) > 100)
    }

    @Test
    fun trackMatcherNormalizesPersianAndArabicCharacters() {
        assertEquals("شجریان مرغ سحر", TrackMatcher.normalizeText("شجريان - مرغ سحر (Official Audio)"))
    }

    @Test
    fun queueManagerHandlesShuffleRepeatPlayNextAndMove() {
        val q = QueueManager(Random(42))
        val tracks = (1..5).map { SpotifyTrack("id$it", "Song $it", listOf("Artist")) }
        assertEquals("id2", q.setQueue(tracks, startIndex = 1, shuffle = false)?.id)
        assertEquals("id3", q.peekNext()?.id)
        assertEquals("id3", q.next()?.id)

        val extra = SpotifyTrack("id99", "Inserted", listOf("Artist"))
        q.playNext(extra)
        assertEquals("id99", q.peekNext()?.id)

        assertEquals(RepeatMode.ALL, q.cycleRepeatMode())
        assertEquals(RepeatMode.ONE, q.cycleRepeatMode())
        assertEquals("id3", q.next(fromAutoEnd = true)?.id)

        q.toggleShuffle()
        assertTrue(q.snapshot().shuffleEnabled)
        assertEquals("id3", q.currentTrack()?.id)

        q.toggleShuffle()
        assertEquals("id3", q.currentTrack()?.id)
    }

    @Test
    fun parsesLrcTimestampsAndFetchesFromMockLrclib() = runTest {
        val lines = LrclibClient.parseLrc("[00:12.50] First line\n[01:05.125] Second line\n[ar:Artist]")
        assertEquals(2, lines.size)
        assertEquals(12_500L, lines[0].timeMs)
        assertEquals(65_125L, lines[1].timeMs)
        assertEquals(0, LrclibClient.findActiveLineIndex(lines, 15_000L))
        assertEquals(1, LrclibClient.findActiveLineIndex(lines, 70_000L))

        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"syncedLyrics":"[00:05.00] Hello Redpotify","plainLyrics":"Hello Redpotify"}"""
                )
            )
            val client = LrclibClient(clientProvider = { OkHttpClient() }, baseUrl = server.url("").toString().trimEnd('/'))
            val res = client.fetchLyrics("Hello", "Artist", "Album", 180_000L)
            assertNotNull(res)
            assertTrue(res!!.synced)
            assertEquals("Hello Redpotify", res.lines.first().text)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun sponsorBlockSkipsOnceAndSupportsUndoWithoutReSkipLoop() {
        val handler = SponsorBlockHandler()
        val seg = SponsorSegment(uuid = "u1", category = "music_offtopic", segment = listOf(10.0, 25.0))
        handler.setSegments(listOf(seg), setOf("music_offtopic"))

        val skip = handler.checkPosition(11_000L)
        assertNotNull(skip)
        assertEquals(25_000L, skip?.toPositionMs)

        // Undo returns to original position and does not re-skip the same segment
        assertEquals(11_000L, handler.undoLastSkip())
        assertNull(handler.checkPosition(11_500L))
        assertEquals(4, SponsorBlockClient.sha256Prefix("dQw4w9WgXcQ").length)
    }
}
