package io.redpotify.app.data.youtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeAuthHelperTest {

    @Test
    fun parsesRawCookieHeaderAndExtractsSapisid() {
        val raw = "Cookie: SID=abc123; SAPISID=sapi_value_1; __Secure-3PAPISID=sapi_3p; PREF=f6=400"
        val res = YouTubeAuthHelper.parseCookieInput(raw)
        assertTrue(res.isSuccess)
        val parsed = res.getOrThrow()
        assertEquals("sapi_value_1", parsed.sapisid)
        assertTrue(parsed.cookieHeader.contains("SID=abc123"))
        assertTrue(parsed.cookieHeader.contains("SAPISID=sapi_value_1"))
        assertEquals(4, parsed.cookieCount)
    }

    @Test
    fun parsesNetscapeCookiesTxtIgnoringNonYouTubeDomains() {
        val txt = """
            # Netscape HTTP Cookie File
            .spotify.com	TRUE	/	TRUE	1800000000	sp_dc	secret_spotify
            .youtube.com	TRUE	/	TRUE	1800000000	__Secure-3PAPISID	netscape_3p_sapi
            #HttpOnly_.youtube.com	TRUE	/	TRUE	1800000000	SID	netscape_sid
            .google.com	TRUE	/	TRUE	1800000000	SAPISID	google_sapi
        """.trimIndent()
        val res = YouTubeAuthHelper.parseCookieInput(txt)
        assertTrue(res.isSuccess)
        val parsed = res.getOrThrow()
        assertEquals("google_sapi", parsed.sapisid)
        assertFalse(parsed.cookieHeader.contains("sp_dc"))
        assertTrue(parsed.cookieHeader.contains("SID=netscape_sid"))
        assertTrue(parsed.cookieHeader.contains("__Secure-3PAPISID=netscape_3p_sapi"))
    }

    @Test
    fun parsesCookieEditorJsonExport() {
        val json = """
            [
              {"domain": ".youtube.com", "name": "SAPISID", "value": "json_sapi"},
              {"domain": ".youtube.com", "name": "SID", "value": "json_sid"},
              {"domain": ".example.com", "name": "OTHER", "value": "ignored"}
            ]
        """.trimIndent()
        val res = YouTubeAuthHelper.parseCookieInput(json)
        assertTrue(res.isSuccess)
        val parsed = res.getOrThrow()
        assertEquals("json_sapi", parsed.sapisid)
        assertFalse(parsed.cookieHeader.contains("OTHER"))
        assertEquals(2, parsed.cookieCount)
    }

    @Test
    fun rejectsCookiesWithoutAuthSapisid() {
        val res = YouTubeAuthHelper.parseCookieInput("VISITOR_INFO1_LIVE=xyz; PREF=f6=400")
        assertTrue(res.isFailure)
    }

    @Test
    fun buildsFullSapisidHashHeader() {
        val header = "SAPISID=s1; __Secure-1PAPISID=s1p; __Secure-3PAPISID=s3p"
        val auth = YouTubeAuthHelper.buildFullAuthHeader(
            cookieHeader = header,
            fallbackSapisid = "s1",
            origin = "https://www.youtube.com",
            timestampSec = 1700000000L
        )
        assertTrue(auth.contains("SAPISIDHASH 1700000000_"))
        assertTrue(auth.contains("SAPISID1PHASH 1700000000_"))
        assertTrue(auth.contains("SAPISID3PHASH 1700000000_"))
    }

    @Test
    fun detectsSignInRequiredErrors() {
        assertTrue(YouTubeAuthHelper.isSignInRequiredError("Sign in to confirm you're not a bot"))
        assertTrue(YouTubeAuthHelper.isSignInRequiredError("InnerTube web: LOGIN_REQUIRED"))
        assertFalse(YouTubeAuthHelper.isSignInRequiredError("SocketTimeoutException"))
    }
}
