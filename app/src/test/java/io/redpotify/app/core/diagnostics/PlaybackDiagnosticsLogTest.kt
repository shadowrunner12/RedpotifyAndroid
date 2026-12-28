package io.redpotify.app.core.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PlaybackDiagnosticsLogTest {

    @Before
    fun setUp() {
        PlaybackDiagnosticsLog.clearLog()
        PlaybackDiagnosticsLog.clearCrash()
    }

    @Test
    fun `redact strips cookies tokens signatures and visitorData`() {
        val raw = "Cookie: SAPISID=abc123; __Secure-3PSID=secret_psid; sp_dc=my_spotify_cookie " +
            "Authorization: Bearer tok_xyz123 " +
            "https://rr1.googlevideo.com/videoplayback?id=1&sig=SIGVAL&pot=POTVAL&visitorData=VIS123 " +
            "{\"visitorData\":\"JSONVIS999\"}"

        val redacted = PlaybackDiagnosticsLog.redact(raw)

        assertFalse(redacted.contains("abc123"))
        assertFalse(redacted.contains("secret_psid"))
        assertFalse(redacted.contains("my_spotify_cookie"))
        assertFalse(redacted.contains("tok_xyz123"))
        assertFalse(redacted.contains("SIGVAL"))
        assertFalse(redacted.contains("POTVAL"))
        assertFalse(redacted.contains("VIS123"))
        assertFalse(redacted.contains("JSONVIS999"))
        assertTrue(redacted.contains("[REDACTED]"))
    }

    @Test
    fun `ring buffer caps entries and returns newest first`() {
        repeat(240) { i ->
            PlaybackDiagnosticsLog.log("TEST", "entry-$i", client = "ios", httpCode = 200, durationMs = i.toLong())
        }

        val entries = PlaybackDiagnosticsLog.getEntriesNewestFirst()
        assertEquals(220, entries.size)
        assertTrue(entries.first().contains("entry-239"))
        assertTrue(entries.first().contains("client=ios"))
        assertTrue(entries.first().contains("http=200"))
        assertTrue(entries.first().contains("239ms"))
        assertTrue(entries.last().contains("entry-20"))
    }

    @Test
    fun `shareable report includes playback header and redacted lines`() {
        PlaybackDiagnosticsLog.log("PROBE", "Cookie: SAPISID=leak_me", client = "android_vr", httpCode = 206, durationMs = 120)

        val report = PlaybackDiagnosticsLog.toShareableReport()
        assertTrue(report.contains("Redpotify Playback & Crash Log"))
        assertTrue(report.contains("PROBE"))
        assertFalse(report.contains("leak_me"))
    }
}
