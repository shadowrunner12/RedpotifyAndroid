package io.redpotify.app

import io.redpotify.app.data.export.PlaylistTransferManager
import io.redpotify.app.domain.model.SpotifyTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistTransferTest {

    @Test
    fun roundTripsJsonAndM3uPlaylistExports() {
        val tracks = listOf(
            SpotifyTrack("4cOdK2wGLETKBW3PvgPWqT", "Never Gonna Give You Up", listOf("Rick Astley"), durationMs = 213_000L),
            SpotifyTrack("0VjIjW4GlUZAMYd2vXMi3b", "Blinding Lights", listOf("The Weeknd"), durationMs = 200_000L)
        )

        val jsonText = PlaylistTransferManager.exportToJson("My Mix", "Desc", tracks)
        val fromJson = PlaylistTransferManager.importFromText(jsonText).getOrThrow()
        assertEquals("My Mix", fromJson.name)
        assertEquals(2, fromJson.tracks.size)
        assertEquals("0VjIjW4GlUZAMYd2vXMi3b", fromJson.tracks[1].id)

        val m3uText = PlaylistTransferManager.exportToM3u("Road Trip", tracks)
        assertTrue(m3uText.contains("#EXTM3U"))
        val fromM3u = PlaylistTransferManager.importFromText(m3uText).getOrThrow()
        assertEquals("Road Trip", fromM3u.name)
        assertEquals(2, fromM3u.tracks.size)
        assertEquals("Blinding Lights", fromM3u.tracks[1].name)
        assertEquals(listOf("The Weeknd"), fromM3u.tracks[1].artists)
    }
}
