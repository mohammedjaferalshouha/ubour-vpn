package com.ubour.vpn.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnRouteExclusionTest {

    private fun isRoutedIntoTunnel(routes: List<UbourVpnService.CidrNode>, ip: String): Boolean {
        val target = UbourVpnService.ipToLong(ip)
        return routes.any { it.containsIp(target) }
    }

    @Test
    fun excludesPrivateAndLanRangesWhilePreservingTunDnsAndPublicIps() {
        val routes = UbourVpnService.computeIpv4RoutesExcludingPrivate()

        // Synthetic TUN local IP and TUN DNS MUST stay routed into TUN
        assertTrue(isRoutedIntoTunnel(routes, "10.10.10.10"))
        assertTrue(isRoutedIntoTunnel(routes, "10.10.10.11"))

        // Private / LAN / Link-local / Multicast / Broadcast MUST bypass TUN
        assertFalse(isRoutedIntoTunnel(routes, "192.168.1.1"))
        assertFalse(isRoutedIntoTunnel(routes, "192.168.0.254"))
        assertFalse(isRoutedIntoTunnel(routes, "10.0.0.1"))
        assertFalse(isRoutedIntoTunnel(routes, "10.10.10.1"))
        assertFalse(isRoutedIntoTunnel(routes, "172.16.0.1"))
        assertFalse(isRoutedIntoTunnel(routes, "172.31.255.254"))
        assertFalse(isRoutedIntoTunnel(routes, "169.254.1.10"))
        assertFalse(isRoutedIntoTunnel(routes, "224.0.0.251"))
        assertFalse(isRoutedIntoTunnel(routes, "255.255.255.255"))

        // Public DNS & Cloudflare & external IPs MUST route through TUN
        assertTrue(isRoutedIntoTunnel(routes, "1.1.1.1"))
        assertTrue(isRoutedIntoTunnel(routes, "8.8.8.8"))
        assertTrue(isRoutedIntoTunnel(routes, "9.9.9.9"))
        assertTrue(isRoutedIntoTunnel(routes, "94.140.14.14"))
        assertTrue(isRoutedIntoTunnel(routes, "162.159.192.1"))
        assertTrue(isRoutedIntoTunnel(routes, "188.114.96.1"))
        assertTrue(isRoutedIntoTunnel(routes, "172.64.155.1"))
        assertTrue(isRoutedIntoTunnel(routes, "192.0.2.1"))
    }
}
