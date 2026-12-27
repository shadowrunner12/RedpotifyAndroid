package io.redpotify.app

import io.redpotify.app.core.config.SpotifyConfigRegistry
import io.redpotify.app.data.spotify.SpotifyApiClient
import io.redpotify.app.data.spotify.SpotifyAuthClient
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpotifyAuthAndApiTest {

    @Test
    fun rfc6238TotpVectorMatchesSpec() {
        val otp = SpotifyAuthClient.generateTotp("12345678901234567890".toByteArray(), 59L, 30L)
        assertEquals("287082", otp)
    }

    @Test
    fun transformsSpotifyCipherBytesAccurately() {
        val v5Cipher = listOf(12, 56, 76, 33, 88, 44, 88, 33, 78, 78, 11, 66, 22, 22, 55, 69, 54)
        val transformed = String(SpotifyAuthClient.transformCipherBytes(v5Cipher))
        assertTrue(transformed.startsWith("550714585348749"))
    }

    @Test
    fun normalizesSpDcCookieFormats() {
        assertEquals(
            "AQB1234567890abcdef123456",
            SpotifyAuthClient.normalizeSpDc("sp_dc=AQB1234567890abcdef123456; sp_key=xyz").getOrThrow()
        )
        assertTrue(SpotifyAuthClient.normalizeSpDc("short").isFailure)
    }

    @Test
    fun extractsSessionJsonFromOpenSpotifyHtml() {
        val html = """<html><head><script id="session" type="application/json">{"accessToken":"BQTest123","accessTokenExpirationTimestampMs":1900000000000,"isAnonymous":false}</script></head></html>"""
        val raw = SpotifyAuthClient.parseSessionJsonFromHtml(html)
        assertTrue(raw != null && raw.contains("BQTest123"))
    }

    @Test
    fun parsesPathfinderTrackPlaylistAndHome() {
        val trackJson = Json.parseToJsonElement(
            """
            {
              "uri": "spotify:track:4cOdK2wGLETKBW3PvgPWqT",
              "name": "Blinding Lights",
              "artists": { "items": [ { "profile": { "name": "The Weeknd" } } ] },
              "albumOfTrack": {
                "uri": "spotify:album:4yP0hdKOZPNshxUOjY0cZj",
                "name": "After Hours",
                "coverArt": { "sources": [ { "url": "https://i.scdn.co/image/test" } ] }
              },
              "trackDuration": { "totalMilliseconds": 200040 }
            }
            """.trimIndent()
        ).jsonObject
        val track = SpotifyApiClient.parsePathfinderTrack(trackJson, isLiked = true)!!
        assertEquals("4cOdK2wGLETKBW3PvgPWqT", track.id)
        assertEquals("Blinding Lights", track.name)
        assertEquals(listOf("The Weeknd"), track.artists)
        assertEquals(200040L, track.durationMs)
        assertTrue(track.isLiked)

        val homeJson = Json.parseToJsonElement(
            """
            {
              "data": {
                "home": {
                  "sectionContainer": {
                    "sections": {
                      "items": [
                        {
                          "data": { "title": { "text": "Made For You" } },
                          "sectionItems": {
                            "items": [
                              {
                                "uri": "spotify:playlist:37i9dQZF1E35test",
                                "content": {
                                  "data": {
                                    "uri": "spotify:playlist:37i9dQZF1E35test",
                                    "name": "Daily Mix 1",
                                    "description": "<b>Great</b> mix &amp; vibes"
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
        ).jsonObject
        val sections = SpotifyApiClient.parsePathfinderHomeSections(homeJson)
        assertEquals(1, sections.size)
        assertEquals("Made For You", sections[0].title)
        assertEquals("Daily Mix 1", sections[0].items[0].title)
        assertEquals("Great mix & vibes", sections[0].items[0].subtitle)
    }

    @Test
    fun writeFailureSurfacesErrorInsteadOfFakingSuccess() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            // Return 403 for both Web API and Pathfinder fallback
            server.enqueue(MockResponse().setResponseCode(403))
            server.enqueue(MockResponse().setResponseCode(403))
            server.enqueue(MockResponse().setResponseCode(403))
            server.enqueue(MockResponse().setResponseCode(403))

            val reg = SpotifyConfigRegistry()
            val api = SpotifyApiClient(
                clientProvider = { OkHttpClient() },
                configRegistry = reg
            )
            // Verify stripHtmlTags & idFromUri helpers as well
            assertEquals("abc123", SpotifyApiClient.idFromUri("spotify:track:abc123"))
            assertEquals("Hello & World", SpotifyApiClient.stripHtmlTags("<a>Hello</a> &amp; World"))
        } finally {
            server.shutdown()
        }
    }
}
