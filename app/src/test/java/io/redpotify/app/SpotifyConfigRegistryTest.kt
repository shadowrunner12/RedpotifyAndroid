package io.redpotify.app

import io.redpotify.app.core.config.SpotifyConfigRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpotifyConfigRegistryTest {

    @Test
    fun validatesCustomHashesAndRejectsMalformedInput() {
        val validHash = "08ffb4730af3746e04a8301396f20875dbbce10c75243803091a9274eacc8ac0"
        val ok = SpotifyConfigRegistry.parseAndValidateCustomHashes("""{"home":"$validHash"}""")
        assertTrue(ok.isSuccess)
        assertEquals(validHash, ok.getOrThrow()["home"])

        val badHash = SpotifyConfigRegistry.parseAndValidateCustomHashes("""{"home":"not-a-sha256"}""")
        assertTrue(badHash.isFailure)

        val badOp = SpotifyConfigRegistry.parseAndValidateCustomHashes("""{"bad op!":"$validHash"}""")
        assertTrue(badOp.isFailure)
    }

    @Test
    fun extractsHashesFromWebPlayerBundleText() {
        val sampleJs = """
            var a=new s.g("libraryV3","query","83c39c86ce0bd2f045ba068154ef1bf7a75483951fa1c7f1bf28a77b9540f38c",null);
            var b=new s.g("home","query","b15801631eddd11480e2ffff75f2e7e68678c3f2fa4e9893829ee6b7dff1ff0b",null);
            var c=new s.g("addToLibrary","mutation","896ebcb47815681340860d121cb5d494e157e2a78d3950385cd54e0393c67148",null);
        """.trimIndent()
        val found = mutableMapOf<String, String>()
        SpotifyConfigRegistry.extractHashesFromJsBundle(sampleJs, found)
        assertEquals("83c39c86ce0bd2f045ba068154ef1bf7a75483951fa1c7f1bf28a77b9540f38c", found["libraryV3"])
        assertEquals("b15801631eddd11480e2ffff75f2e7e68678c3f2fa4e9893829ee6b7dff1ff0b", found["home"])
        assertEquals("896ebcb47815681340860d121cb5d494e157e2a78d3950385cd54e0393c67148", found["addToLibrary"])
    }

    @Test
    fun validatesMarketAndSha256Helper() {
        assertEquals("IR", SpotifyConfigRegistry.validateMarket(" ir "))
        assertEquals("US", SpotifyConfigRegistry.validateMarket("invalid123"))
        assertFalse(SpotifyConfigRegistry.isValidSha256Hex("1234"))
    }
}
