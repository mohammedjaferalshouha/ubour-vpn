package com.ubour.vpn.warp

import org.junit.Assert.*
import org.junit.Test

class CountryManagerTest {

    @Test
    fun testAvailableLocationsNotEmpty() {
        val locations = CountryManager.AVAILABLE_LOCATIONS
        assertTrue(locations.isNotEmpty())
        assertTrue(locations.size >= 10)
    }

    @Test
    fun testGetLocationByIndex() {
        val first = CountryManager.getLocationByIndex(0)
        assertEquals("auto", first.id)

        val invalidIndex = CountryManager.getLocationByIndex(9999)
        assertEquals(CountryManager.AVAILABLE_LOCATIONS[0].id, invalidIndex.id)

        val negativeIndex = CountryManager.getLocationByIndex(-1)
        assertEquals(CountryManager.AVAILABLE_LOCATIONS[0].id, negativeIndex.id)
    }

    @Test
    fun testServerLocationProperties() {
        val loc = ServerLocation(
            id = "test_loc",
            nameArabic = "موقع تجريبي",
            flag = "🏳️",
            endpointHost = "1.2.3.4",
            endpointPort = 2408
        )
        assertEquals("test_loc", loc.id)
        assertEquals("1.2.3.4", loc.endpointHost)
        assertEquals(2408, loc.endpointPort)
        assertFalse(loc.isCustomVless)
        assertEquals(-1, loc.pingMs)
    }

    @Test
    fun testWarpConfigDefaults() {
        val config = WarpConfig(
            privateKey = "priv123",
            publicKey = "pub123"
        )
        assertEquals("priv123", config.privateKey)
        assertEquals("pub123", config.publicKey)
        assertEquals("162.159.192.1", config.endpointHost)
        assertEquals(2408, config.endpointPort)
        assertEquals(3, config.reserved.size)
    }

    @Test
    fun testWarpCandidateEndpointsPrioritizationAndDeduplication() {
        val defaultList = WarpManager.buildCandidateEndpoints(null, 0)
        assertTrue(defaultList.size >= 10)
        assertEquals("162.159.195.1" to 4500, defaultList.first())
        assertTrue(defaultList.contains("188.114.96.1" to 4500))
        assertTrue(defaultList.contains("162.159.192.1" to 854))
        assertTrue(defaultList.contains("162.159.192.1" to 2408))

        val withLast = WarpManager.buildCandidateEndpoints("188.114.96.1", 4500)
        assertEquals("188.114.96.1" to 4500, withLast.first())
        assertEquals(defaultList.size, withLast.size)

        val withCustom = WarpManager.buildCandidateEndpoints("1.2.3.4", 4500)
        assertEquals("1.2.3.4" to 4500, withCustom.first())
        assertEquals(defaultList.size + 1, withCustom.size)
    }

    @Test
    fun testExpandedWarpEndpointPoolCoverage() {
        assertEquals(7, WarpManager.CANDIDATE_IPS.size)
        assertEquals(43, WarpManager.CANDIDATE_PORTS.size)

        val pool = WarpManager.DEFAULT_WARP_ENDPOINTS
        assertTrue(pool.size >= 70)
        assertEquals(pool.size, pool.distinct().size)

        val hostsInPool = pool.map { it.first }.toSet()
        val portsInPool = pool.map { it.second }.toSet()
        assertTrue(hostsInPool.containsAll(WarpManager.CANDIDATE_IPS))
        assertTrue(portsInPool.containsAll(WarpManager.CANDIDATE_PORTS))

        // First parallel batch of 8 must include all 7 Cloudflare Anycast IPv4 prefixes
        val firstBatchHosts = pool.take(8).map { it.first }.toSet()
        assertTrue(firstBatchHosts.containsAll(WarpManager.CANDIDATE_IPS))

        // First diverse sample batch of 10 must cover at least 7 distinct UDP ports
        val firstSamplePorts = pool.take(WarpManager.DIVERSE_SAMPLE_BATCH_SIZE).map { it.second }.toSet()
        assertTrue(firstSamplePorts.size >= 7)
        assertTrue(firstSamplePorts.containsAll(listOf(4500, 2408, 854, 500, 890, 1701, 51820)))
    }

    @Test
    fun testResolveCandidatesForAutoAndManualAndRecovery() {
        val manualEp = "188.114.97.1" to 4500

        val manualStart = WarpManager.resolveCandidatesForMode(
            mode = WarpSelectionMode.MANUAL,
            manualEndpoint = manualEp,
            lastWorkingEndpoint = "162.159.195.1" to 4500,
            isRecovery = false
        )
        assertEquals(listOf(manualEp), manualStart)

        val manualRecovery = WarpManager.resolveCandidatesForMode(
            mode = WarpSelectionMode.MANUAL,
            manualEndpoint = manualEp,
            lastWorkingEndpoint = "162.159.195.1" to 4500,
            deprioritizeEndpoint = manualEp,
            isRecovery = true
        )
        assertTrue(manualRecovery.isEmpty())

        val failedAuto = "162.159.195.1" to 4500
        val autoRecovery = WarpManager.resolveCandidatesForMode(
            mode = WarpSelectionMode.AUTO,
            manualEndpoint = manualEp,
            lastWorkingEndpoint = failedAuto,
            deprioritizeEndpoint = failedAuto,
            isRecovery = true
        )
        assertTrue(autoRecovery.size >= 70)
        assertNotEquals(failedAuto, autoRecovery.first())
        assertEquals(failedAuto, autoRecovery.last())
    }

    @Test
    fun testPortNoteArabicDescriptions() {
        assertTrue(WarpManager.getPortNoteArabic(4500).isNotBlank())
        assertTrue(WarpManager.getPortNoteArabic(854).isNotBlank())
        assertTrue(WarpManager.getPortNoteArabic(2408).isNotBlank())
        assertTrue(WarpManager.getPortNoteArabic(51820).isNotBlank())
        assertTrue(WarpManager.getPortNoteArabic(9999).isNotBlank())
    }

    @Test
    fun testResolveLocationFromTrace() {
        val ammanTrace = """
            fl=644f12
            h=1.1.1.1
            ip=104.28.1.1
            colo=AMM
            loc=JO
            warp=on
        """.trimIndent()
        val ammanLoc = WarpManager.resolveLocationFromTrace(ammanTrace)
        assertNotNull(ammanLoc)
        assertEquals("AMM", ammanLoc!!.coloCode)
        assertEquals("عمّان، الأردن", ammanLoc.formatDisplayArabic())

        val fraTrace = "colo=FRA\nloc=DE\nwarp=on"
        assertEquals("فرانكفورت، ألمانيا", WarpManager.resolveLocationFromTrace(fraTrace)?.formatDisplayArabic())

        val parisTrace = "colo=CDG\nloc=FR\nwarp=on"
        assertEquals("باريس، فرنسا", WarpManager.resolveLocationFromTrace(parisTrace)?.formatDisplayArabic())

        val londonTrace = "colo=LHR\nloc=GB\nwarp=on"
        assertEquals("لندن، بريطانيا", WarpManager.resolveLocationFromTrace(londonTrace)?.formatDisplayArabic())

        val nyTrace = "colo=JFK\nloc=US\nwarp=on"
        assertEquals("نيويورك، أمريكا", WarpManager.resolveLocationFromTrace(nyTrace)?.formatDisplayArabic())

        val kuwaitTrace = "colo=KWI\nloc=KW\nwarp=on"
        assertEquals("الكويت", WarpManager.resolveLocationFromTrace(kuwaitTrace)?.formatDisplayArabic())

        val fallbackCountryTrace = "colo=XYZ\nloc=JO\nwarp=on"
        assertEquals("الأردن", WarpManager.resolveLocationFromTrace(fallbackCountryTrace)?.formatDisplayArabic())

        assertNull(WarpManager.resolveLocationFromTrace(""))
        assertNull(WarpManager.resolveLocationFromTrace("warp=on"))
    }

    @Test
    fun testSortEndpointsListWorkingFirstAscendingByLatencyAndFailedAtBottom() {
        val list = mutableListOf(
            WarpEndpointStatus("162.159.195.1", 2408, "note", checkState = EndpointCheckState.FAILED, latencyMs = -1L),
            WarpEndpointStatus("162.159.195.1", 4500, "note", checkState = EndpointCheckState.WORKING, latencyMs = 190L),
            WarpEndpointStatus("188.114.96.1", 854, "note", checkState = EndpointCheckState.UNTESTED, latencyMs = -1L),
            WarpEndpointStatus("188.114.97.1", 4500, "note", checkState = EndpointCheckState.WORKING, latencyMs = 52L),
            WarpEndpointStatus("188.114.98.1", 4500, "note", checkState = EndpointCheckState.TESTING, latencyMs = -1L),
            WarpEndpointStatus("188.114.99.1", 4500, "note", checkState = EndpointCheckState.WORKING, latencyMs = 88L)
        )

        WarpManager.sortEndpointsList(list)

        assertEquals("188.114.97.1:4500", list[0].key)
        assertEquals(52L, list[0].latencyMs)
        assertEquals("188.114.99.1:4500", list[1].key)
        assertEquals(88L, list[1].latencyMs)
        assertEquals("162.159.195.1:4500", list[2].key)
        assertEquals(190L, list[2].latencyMs)
        assertEquals(EndpointCheckState.TESTING, list[3].checkState)
        assertEquals(EndpointCheckState.UNTESTED, list[4].checkState)
        assertEquals(EndpointCheckState.FAILED, list[5].checkState)
    }
}
