package io.redpotify.app

import io.redpotify.app.core.network.FamilyMode
import io.redpotify.app.core.network.RedpotifyDns
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class RedpotifyDnsTest {

    @Test
    fun detectsFakeDnsAndPoisonedIps() {
        assertTrue(RedpotifyDns.isFakeDns(InetAddress.getByName("198.18.0.1")))
        assertTrue(RedpotifyDns.isFakeDns(InetAddress.getByName("198.19.255.254")))
        assertFalse(RedpotifyDns.isFakeDns(InetAddress.getByName("8.8.8.8")))

        assertTrue(RedpotifyDns.isPoisonedOrPrivate(InetAddress.getByName("10.10.34.34")))
        assertTrue(RedpotifyDns.isPoisonedOrPrivate(InetAddress.getByName("10.10.34.35")))
        assertTrue(RedpotifyDns.isPoisonedOrPrivate(InetAddress.getByName("10.10.34.36")))
        assertTrue(RedpotifyDns.isPoisonedOrPrivate(InetAddress.getByName("100.64.0.1")))
        assertFalse(RedpotifyDns.isPoisonedOrPrivate(InetAddress.getByName("198.18.0.15")))
        assertFalse(RedpotifyDns.isPoisonedOrPrivate(InetAddress.getByName("142.250.185.78")))
    }

    private fun fixedDns(vararg ips: InetAddress): Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> = ips.toList()
    }

    @Test
    fun preservesFakeDnsUntouched() {
        val fakeIp = InetAddress.getByName("198.18.1.42")
        val dns = RedpotifyDns(
            systemDns = fixedDns(fakeIp),
            dohFetcher = { _, _ -> listOf(InetAddress.getByName("142.250.185.78")) }
        )
        val result = dns.lookup("rr1---sn-test.googlevideo.com")
        assertEquals(listOf(fakeIp), result)
    }

    @Test
    fun filtersIranPoisonedIpAndFallsBackToDoh() {
        val poisoned = InetAddress.getByName("10.10.34.35")
        val realIp = InetAddress.getByName("35.186.224.25")
        val dns = RedpotifyDns(
            systemDns = fixedDns(poisoned),
            dohFetcher = { _, ipv6 -> if (ipv6) emptyList() else listOf(realIp) }
        )
        val result = dns.lookup("open.spotify.com")
        assertEquals(listOf(realIp), result)
    }

    @Test
    fun rotatesAddressFamiliesCorrectly() {
        val dns = RedpotifyDns(systemDns = fixedDns(InetAddress.getByName("1.1.1.1")))
        assertEquals(FamilyMode.IPV4_ONLY, dns.mode)
        dns.rotate()
        assertEquals(FamilyMode.IPV6_ONLY, dns.mode)
        dns.rotate()
        assertEquals(FamilyMode.AUTO, dns.mode)
        dns.rotate()
        assertEquals(FamilyMode.IPV4_ONLY, dns.mode)
    }
}
