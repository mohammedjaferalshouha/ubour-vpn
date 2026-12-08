package com.ubour.vpn.adblock

import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer

class DnsAdBlockSimulationTest {

    companion object {
        private lateinit var dnsServer: DnsFilterServer
        private const val TEST_PORT = 15353

        @BeforeClass
        @JvmStatic
        fun setUpSimulationEnvironment() {
            AdBlockEngine.loadRulesForTesting(
                listOf(
                    "||doubleclick.net^",
                    "||googleads.g.doubleclick.net^",
                    "||pagead2.googlesyndication.com^",
                    "||partner.googleadservices.com^",
                    "||adservice.google.com^",
                    "||ads.google.com^",
                    "||admob.com^",
                    "||app-measurement.com^",
                    "||google-analytics.com^",
                    "||analytics.google.com^",
                    "||sentry.io^",
                    "||browser.sentry-cdn.com^",
                    "||bugsnag.com^",
                    "||notify.bugsnag.com^",
                    "||criteo.com^",
                    "||taboola.com^",
                    "||trc.taboola.com^",
                    "||outbrain.com^",
                    "||amazon-adsystem.com^",
                    "||an.facebook.com^",
                    "||pixel.facebook.com^",
                    "0.0.0.0 tracking-server.com",
                    "127.0.0.1 bad-analytics.net",
                    "@@||whitelist-example.com^"
                )
            )

            dnsServer = DnsFilterServer(
                upstreamDns = "1.1.1.1",
                upstreamPort = 53,
                localPort = TEST_PORT
            )
            dnsServer.start()
            Thread.sleep(200)
        }
    }

    private fun sendRawDnsQuery(domain: String): ByteArray {
        val socket = DatagramSocket()
        socket.soTimeout = 3000

        val queryPacket = buildDnsQuery(domain)
        val packet = DatagramPacket(queryPacket, queryPacket.size, InetAddress.getByName("127.0.0.1"), TEST_PORT)
        socket.send(packet)

        val buffer = ByteArray(4096)
        val responsePacket = DatagramPacket(buffer, buffer.size)
        socket.receive(responsePacket)
        socket.close()

        return responsePacket.data.copyOf(responsePacket.length)
    }

    private fun buildDnsQuery(domain: String): ByteArray {
        val buffer = ByteBuffer.allocate(512)
        buffer.putShort(0x1234.toShort())
        buffer.putShort(0x0100.toShort())
        buffer.putShort(1)
        buffer.putShort(0)
        buffer.putShort(0)
        buffer.putShort(0)

        for (part in domain.split('.')) {
            val bytes = part.toByteArray(Charsets.US_ASCII)
            buffer.put(bytes.size.toByte())
            buffer.put(bytes)
        }
        buffer.put(0.toByte())

        buffer.putShort(1)
        buffer.putShort(1)

        val result = ByteArray(buffer.position())
        buffer.flip()
        buffer.get(result)
        return result
    }

    @Test
    fun testAdDomainsBlockedThroughDnsServer() {
        val blockedDomains = listOf(
            "doubleclick.net",
            "googleads.g.doubleclick.net",
            "adservice.google.com",
            "ads.google.com",
            "pagead2.googlesyndication.com",
            "sentry.io",
            "browser.sentry-cdn.com",
            "bugsnag.com",
            "notify.bugsnag.com",
            "criteo.com",
            "taboola.com",
            "outbrain.com",
            "amazon-adsystem.com",
            "tracking-server.com",
            "bad-analytics.net",
            "dns.google",
            "cloudflare-dns.com"
        )

        for (domain in blockedDomains) {
            val response = sendRawDnsQuery(domain)
            assertTrue("Response for $domain should not be empty", response.size >= 16)
            
            val flags = ((response[2].toInt() and 0xFF) shl 8) or (response[3].toInt() and 0xFF)
            assertEquals("Response flags should indicate response", 0x8180, flags)

            val ancount = ((response[6].toInt() and 0xFF) shl 8) or (response[7].toInt() and 0xFF)
            assertEquals("Answer count should be 1 for blocked response", 1, ancount)

            val len = response.size
            assertEquals(0.toByte(), response[len - 4])
            assertEquals(0.toByte(), response[len - 3])
            assertEquals(0.toByte(), response[len - 2])
            assertEquals(0.toByte(), response[len - 1])
        }
    }

    @Test
    fun testSubdomainHierarchicalBlocking() {
        val subdomains = listOf(
            "sub.doubleclick.net",
            "ads.partner.googleadservices.com",
            "tracker.sentry.io",
            "events.bugsnag.com",
            "cdn.criteo.com"
        )

        for (sub in subdomains) {
            assertTrue("Subdomain $sub must be blocked hierarchically", AdBlockEngine.isDomainBlocked(sub))
        }
    }

    @Test
    fun testCleanDomainsNotBlocked() {
        val cleanDomains = listOf(
            "google.com",
            "github.com",
            "wikipedia.org",
            "microsoft.com",
            "whitelist-example.com"
        )

        for (domain in cleanDomains) {
            assertFalse("Clean domain $domain must NOT be blocked", AdBlockEngine.isDomainBlocked(domain))
        }
    }

    @Test
    fun testDnsCacheHitAndTransactionIdRewriting() {
        dnsServer.clearCache()
        val q1 = buildDnsQuery("example.com")
        q1[0] = 0x11.toByte()
        q1[1] = 0x22.toByte()

        // Build synthetic upstream A-record response (TTL = 180s, IP = 93.184.216.34)
        val respBuf = ByteBuffer.allocate(q1.size + 16)
        respBuf.put(q1[0])
        respBuf.put(q1[1])
        respBuf.put(0x81.toByte())
        respBuf.put(0x80.toByte())
        respBuf.putShort(1)
        respBuf.putShort(1)
        respBuf.putShort(0)
        respBuf.putShort(0)
        respBuf.put(q1, 12, q1.size - 12)
        respBuf.put(0xC0.toByte())
        respBuf.put(0x0C.toByte())
        respBuf.putShort(1)
        respBuf.putShort(1)
        respBuf.putInt(180)
        respBuf.putShort(4)
        respBuf.put(byteArrayOf(93.toByte(), 184.toByte(), 216.toByte(), 34.toByte()))
        val upstreamResp = respBuf.array()

        assertNull(dnsServer.getCachedResponseForQuery(q1))
        dnsServer.cacheUpstreamResponse(q1, upstreamResp)

        val q2 = buildDnsQuery("EXAMPLE.COM")
        q2[0] = 0x5A.toByte()
        q2[1] = 0x6B.toByte()

        val cached = dnsServer.getCachedResponseForQuery(q2)
        assertNotNull("Expected DNS cache hit for case-insensitive matching query", cached)
        assertEquals(0x5A.toByte(), cached!![0])
        assertEquals(0x6B.toByte(), cached[1])
        assertEquals(34.toByte(), cached[cached.size - 1])
    }

    @Test
    fun testServFailFastResponseGeneration() {
        val query = buildDnsQuery("timeout.example.com")
        query[0] = 0x33.toByte()
        query[1] = 0x44.toByte()
        val servFail = dnsServer.createServFailResponse(query)
        assertNotNull(servFail)
        assertEquals(0x33.toByte(), servFail!![0])
        assertEquals(0x44.toByte(), servFail[1])
        val rcode = servFail[3].toInt() and 0x0F
        assertEquals("Expected RCODE=2 (SERVFAIL)", 2, rcode)
    }

    @Test
    fun testIpv6NoDataResponseWhenBlockIpv6QueriesEnabled() {
        val aaaaQuery = buildDnsQuery("messenger.com")
        // Set QTYPE = 28 (AAAA)
        aaaaQuery[aaaaQuery.size - 4] = 0x00.toByte()
        aaaaQuery[aaaaQuery.size - 3] = 28.toByte()

        dnsServer.setBlockIpv6Queries(false)
        assertNull(dnsServer.resolveIpv6NoDataResponse(aaaaQuery))

        dnsServer.setBlockIpv6Queries(true)
        val noData = dnsServer.resolveIpv6NoDataResponse(aaaaQuery)
        assertNotNull("Expected immediate NODATA response for AAAA query when blockIpv6Queries=true", noData)
        val rcode = noData!![3].toInt() and 0x0F
        val anCount = ((noData[6].toInt() and 0xFF) shl 8) or (noData[7].toInt() and 0xFF)
        assertEquals("Expected RCODE=0 (NOERROR)", 0, rcode)
        assertEquals("Expected ANCOUNT=0 (NODATA)", 0, anCount)

        // Type A (1) query must not be intercepted by resolveIpv6NoDataResponse
        val aQuery = buildDnsQuery("messenger.com")
        assertNull(dnsServer.resolveIpv6NoDataResponse(aQuery))

        // Type HTTPS/SVCB (65) query must NOT be intercepted so HTTP/3 & TLS parameters work
        val httpsQuery = buildDnsQuery("graph.facebook.com")
        httpsQuery[httpsQuery.size - 4] = 0x00.toByte()
        httpsQuery[httpsQuery.size - 3] = 65.toByte()
        assertNull(dnsServer.resolveIpv6NoDataResponse(httpsQuery))

        dnsServer.setBlockIpv6Queries(false)
    }
}
