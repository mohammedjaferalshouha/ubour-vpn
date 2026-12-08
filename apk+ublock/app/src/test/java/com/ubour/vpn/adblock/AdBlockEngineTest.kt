package com.ubour.vpn.adblock

import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class AdBlockEngineTest {

    @Before
    fun setUp() {
        AdBlockEngine.loadRulesForTesting(
            listOf(
                "||doubleclick.net^",
                "||ads.example.com^",
                "0.0.0.0 tracking.com",
                "@@||whitelist-ads.com^"
            )
        )
        AdBlockEngine.resetStats()
    }

    @Test
    fun testDoHEndpointsAreBlockedByDefault() {
        // Built-in DoH providers should be blocked to prevent bypassing local DNS
        assertTrue(AdBlockEngine.isDomainBlocked("dns.google"))
        assertTrue(AdBlockEngine.isDomainBlocked("cloudflare-dns.com"))
        assertTrue(AdBlockEngine.isDomainBlocked("dns.quad9.net"))
        assertTrue(AdBlockEngine.isDomainBlocked("sub.dns.google"))
    }

    @Test
    fun testCleanDomainChecks() {
        assertFalse(AdBlockEngine.isDomainBlocked(""))
        assertFalse(AdBlockEngine.isDomainBlocked("   "))
        assertFalse(AdBlockEngine.isDomainBlocked("google.com"))
        assertFalse(AdBlockEngine.isDomainBlocked("github.com"))
        assertFalse(AdBlockEngine.isDomainBlocked("wikipedia.org"))
    }

    @Test
    fun testSubdomainHierarchicalMatching() {
        // dns.google is in blocked list
        assertTrue(AdBlockEngine.isDomainBlocked("dns.google"))
        assertTrue(AdBlockEngine.isDomainBlocked("api.dns.google"))
        assertTrue(AdBlockEngine.isDomainBlocked("v1.api.dns.google"))
        
        // Non-blocked base domains should not match
        assertFalse(AdBlockEngine.isDomainBlocked("google.com"))
        assertFalse(AdBlockEngine.isDomainBlocked("mygoogle.com"))
    }

    @Test
    fun testCheckDomainFromNativeReturnsCorrectCode() {
        // Non-blocked
        assertEquals(0, AdBlockEngine.checkDomainFromNative("example.com"))
        assertEquals(0, AdBlockEngine.checkDomainFromNative(""))

        // Blocked standard ad/doh domain (type = 1)
        val res = AdBlockEngine.checkDomainFromNative("dns.google")
        assertTrue(res == 1 || res == 2)
    }

    @Test
    fun testStatsTrackingAndReset() {
        AdBlockEngine.resetStats()
        assertEquals(0L, AdBlockEngine.totalQueries)

        AdBlockEngine.isDomainBlocked("example.com")
        assertEquals(1L, AdBlockEngine.totalQueries)

        AdBlockEngine.isDomainBlocked("dns.google")
        AdBlockEngine.resetStats()
        assertEquals(0L, AdBlockEngine.totalQueries)
        assertEquals(0L, AdBlockEngine.blockedAds)
        assertEquals(0L, AdBlockEngine.blockedTrackers)
    }

    @Test
    fun testCustomRulesAndWhitelist() {
        assertTrue(AdBlockEngine.isDomainBlocked("doubleclick.net"))
        assertTrue(AdBlockEngine.isDomainBlocked("sub.doubleclick.net"))
        assertTrue(AdBlockEngine.isDomainBlocked("ads.example.com"))
        assertTrue(AdBlockEngine.isDomainBlocked("tracking.com"))

        // Whitelisted domain (exact and hierarchical subdomain)
        assertFalse(AdBlockEngine.isDomainBlocked("whitelist-ads.com"))
        assertFalse(AdBlockEngine.isDomainBlocked("sub.whitelist-ads.com"))
    }

    @Test
    fun testHttpOptionRulesAreSkippedAndImportantIsKept() {
        AdBlockEngine.loadRulesForTesting(
            listOf(
                "||facebook.com^\$removeparam=fbclid",
                "||youtube.com^\$third-party",
                "||reddit.com^\$csp=script-src",
                "||example-ad.com^\$important",
                "||example-bad.com^/banner.js",
                "example.com##.ad-banner"
            )
        )

        assertFalse(AdBlockEngine.isDomainBlocked("facebook.com"))
        assertFalse(AdBlockEngine.isDomainBlocked("graph.facebook.com"))
        assertFalse(AdBlockEngine.isDomainBlocked("youtube.com"))
        assertFalse(AdBlockEngine.isDomainBlocked("reddit.com"))
        assertFalse(AdBlockEngine.isDomainBlocked("example-bad.com"))
        assertFalse(AdBlockEngine.isDomainBlocked("example.com"))
        assertTrue(AdBlockEngine.isDomainBlocked("example-ad.com"))
        assertTrue(AdBlockEngine.isDomainBlocked("sub.example-ad.com"))
    }

    @Test
    fun testProtectedCorePlatformsAndLocalDomainsNotBlockedWhileAdSubdomainsRemainBlocked() {
        AdBlockEngine.loadRulesForTesting(
            listOf(
                "||facebook.com^",
                "||instagram.com^",
                "||graph.instagram.com^",
                "||youtube.com^",
                "||dit.whatsapp.net^",
                "||xy.fbcdn.net^",
                "||notifications.googleapis.com^",
                "||hatch-chat-widget.local^",
                "||an.facebook.com^",
                "||ads.facebook.com^",
                "||pixel.facebook.com^",
                "||ads.youtube.com^",
                "||doubleclick.net^"
            )
        )

        // Core platforms, messaging, Meta AI, and .local domains must not be blocked
        assertFalse(AdBlockEngine.isDomainBlocked("facebook.com"))
        assertFalse(AdBlockEngine.isDomainBlocked("graph.facebook.com"))
        assertFalse(AdBlockEngine.isDomainBlocked("shortwave.facebook.com"))
        assertFalse(AdBlockEngine.isDomainBlocked("instagram.com"))
        assertFalse(AdBlockEngine.isDomainBlocked("graph.instagram.com"))
        assertFalse(AdBlockEngine.isDomainBlocked("youtube.com"))
        assertFalse(AdBlockEngine.isDomainBlocked("dit.whatsapp.net"))
        assertFalse(AdBlockEngine.isDomainBlocked("xy.fbcdn.net"))
        assertFalse(AdBlockEngine.isDomainBlocked("notifications.googleapis.com"))
        assertFalse(AdBlockEngine.isDomainBlocked("hatch-chat-widget.local"))

        // Dedicated ad and tracking subdomains must remain blocked
        assertTrue(AdBlockEngine.isDomainBlocked("an.facebook.com"))
        assertTrue(AdBlockEngine.isDomainBlocked("ads.facebook.com"))
        assertTrue(AdBlockEngine.isDomainBlocked("pixel.facebook.com"))
        assertTrue(AdBlockEngine.isDomainBlocked("ads.youtube.com"))
        assertTrue(AdBlockEngine.isDomainBlocked("doubleclick.net"))
    }
}
