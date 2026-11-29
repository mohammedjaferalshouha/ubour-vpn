package com.ubour.vpn.service

import com.ubour.vpn.core.AppOperationMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class VpnIpv6HelperTest {

    @Test
    fun testGlobalUnicastIpv6Detection() {
        assertTrue(UbourVpnService.isGlobalUnicastIpv6(InetAddress.getByName("2a01:9700:52c2:8e01::1")))
        assertTrue(UbourVpnService.isGlobalUnicastIpv6(InetAddress.getByName("2606:4700::6810:7b60")))

        assertFalse(UbourVpnService.isGlobalUnicastIpv6(InetAddress.getByName("10.182.139.240")))
        assertFalse(UbourVpnService.isGlobalUnicastIpv6(InetAddress.getByName("fe80::2012:55ff:fe45:7bbe")))
        assertFalse(UbourVpnService.isGlobalUnicastIpv6(InetAddress.getByName("fd00:10:10::10")))
        assertFalse(UbourVpnService.isGlobalUnicastIpv6(InetAddress.getByName("::1")))
        assertFalse(UbourVpnService.isGlobalUnicastIpv6(InetAddress.getByName("::")))
    }

    @Test
    fun testHasUsableGlobalIpv6RequiresGlobalAddressAndDefaultRoute() {
        val ipv4Only = listOf(InetAddress.getByName("10.182.139.240"))
        val linkLocalOnly = listOf(InetAddress.getByName("fe80::1"), InetAddress.getByName("10.182.139.240"))
        val dualStack = listOf(
            InetAddress.getByName("192.168.1.34"),
            InetAddress.getByName("fe80::2012:55ff:fe45:7bbe"),
            InetAddress.getByName("2a01:9700:52c2:8e01:9ff0:e7b:ec99:eb07")
        )

        assertFalse(UbourVpnService.hasUsableGlobalIpv6(ipv4Only, hasDefaultIpv6Route = false))
        assertFalse(UbourVpnService.hasUsableGlobalIpv6(ipv4Only, hasDefaultIpv6Route = true))
        assertFalse(UbourVpnService.hasUsableGlobalIpv6(linkLocalOnly, hasDefaultIpv6Route = true))
        assertFalse(UbourVpnService.hasUsableGlobalIpv6(dualStack, hasDefaultIpv6Route = false))
        assertTrue(UbourVpnService.hasUsableGlobalIpv6(dualStack, hasDefaultIpv6Route = true))
    }

    @Test
    fun testShouldEnableTunIpv6PerOperationMode() {
        // WARP disables TUN IPv6 so apps route directly over the verified IPv4 WARP tunnel without AAAA stalls
        assertFalse(UbourVpnService.shouldEnableTunIpv6(AppOperationMode.WARP_AND_ADBLOCK, physicalHasIpv6 = false))
        assertFalse(UbourVpnService.shouldEnableTunIpv6(AppOperationMode.WARP_AND_ADBLOCK, physicalHasIpv6 = true))
        assertTrue(UbourVpnService.shouldEnableTunIpv6(AppOperationMode.CUSTOM_VLESS, physicalHasIpv6 = false))

        // Direct / ByeDPI / AdBlock-only modes must mirror underlying network IPv6 availability
        assertFalse(UbourVpnService.shouldEnableTunIpv6(AppOperationMode.VPN_AND_ADBLOCK, physicalHasIpv6 = false))
        assertFalse(UbourVpnService.shouldEnableTunIpv6(AppOperationMode.ADBLOCK_ONLY, physicalHasIpv6 = false))
        assertFalse(UbourVpnService.shouldEnableTunIpv6(AppOperationMode.VPN_ONLY, physicalHasIpv6 = false))

        assertTrue(UbourVpnService.shouldEnableTunIpv6(AppOperationMode.VPN_AND_ADBLOCK, physicalHasIpv6 = true))
        assertTrue(UbourVpnService.shouldEnableTunIpv6(AppOperationMode.ADBLOCK_ONLY, physicalHasIpv6 = true))
        assertTrue(UbourVpnService.shouldEnableTunIpv6(AppOperationMode.VPN_ONLY, physicalHasIpv6 = true))
    }
}
