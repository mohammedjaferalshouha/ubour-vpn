package com.ubour.vpn.core

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidLogicTest {

    @Test
    fun diagnosticLogRedactsSensitiveTokensAndPrivateKeys() {
        val raw = """cfg={"private_key": "abc123SecretKey=="} url=https://ex.com?access_token=myToken99&token=xyz"""
        val sanitized = DiagnosticLogManager.sanitizeSensitiveText(raw)
        assertFalse(sanitized.contains("abc123SecretKey=="))
        assertFalse(sanitized.contains("myToken99"))
        assertFalse(sanitized.contains("xyz"))
        assertTrue(sanitized.contains("[REDACTED]"))
    }

    @Test
    fun diagnosticLogAppendClearAndCoreTailWorkWithoutContext() {
        DiagnosticLogManager.clearLogs()
        DiagnosticLogManager.i("UnitTest", "First event")
        DiagnosticLogManager.appendCoreLine("WARN core warning sample")
        assertTrue(DiagnosticLogManager.getLineCount() >= 2)
        assertTrue(DiagnosticLogManager.getFormattedLogs().contains("First event"))
        assertEquals(listOf("WARN core warning sample"), DiagnosticLogManager.getRecentCoreTail())

        DiagnosticLogManager.clearLogs()
        assertTrue(DiagnosticLogManager.getRecentCoreTail().isEmpty())
    }

    @Test
    fun diagnosticLogStripsAnsiAndThrottlesDuplicateCoreErrors() {
        DiagnosticLogManager.clearLogs()
        val raw = "\u001B[31mERROR\u001B[0m[0052] endpoint/wireguard[warp-ep]: write udp 0.0.0.0:34321: sendmsg: network is unreachable"
        DiagnosticLogManager.appendCoreLine(raw)
        DiagnosticLogManager.appendCoreLine("\u001B[31mERROR\u001B[0m[0053] endpoint/wireguard[warp-ep]: write udp 0.0.0.0:34321: sendmsg: network is unreachable")
        DiagnosticLogManager.appendCoreLine("\u001B[31mERROR\u001B[0m[0054] endpoint/wireguard[warp-ep]: write udp 0.0.0.0:34321: sendmsg: network is unreachable")
        val text = DiagnosticLogManager.getFormattedLogs()
        assertFalse(text.contains("\u001B"))
        assertTrue(text.contains("ERROR[0052] endpoint/wireguard"))
        assertFalse(text.contains("ERROR[0054]"))
    }

    @Test
    fun vpnOnlyRulesRejectDotPort853BeforePrivateDirectBypass() {
        val rules = SingboxManager.buildVpnOnlyRouteRules()
        var dotRejectIdx = -1
        var privateDirectIdx = -1
        for (i in 0 until rules.length()) {
            val obj = rules.getJSONObject(i)
            val ports = obj.optJSONArray("port")
            if (obj.optString("action") == "reject" && ports != null && ports.length() == 1 && ports.optInt(0) == 853) {
                dotRejectIdx = i
            }
            if (obj.optBoolean("ip_is_private", false) && obj.optString("outbound") == "direct") {
                privateDirectIdx = i
            }
        }
        assertTrue(dotRejectIdx in 0 until privateDirectIdx)
    }

    @Test
    fun buildRouteRulesScopesHijackDnsAndBypassesPrivateIps() {
        val rules: JSONArray = SingboxManager.buildRouteRules(
            enableAdBlock = true,
            outboundTag = "warp-ep",
            rejectQuic = false
        )

        var hijackInbound: JSONArray? = null
        var privateDirectFound = false
        var hijackIndex = -1
        var privateIndex = -1
        var finalRuleIndex = -1

        for (i in 0 until rules.length()) {
            val obj = rules.getJSONObject(i)
            if (obj.optString("action") == "hijack-dns") {
                hijackIndex = i
                hijackInbound = obj.optJSONArray("inbound")
            }
            if (obj.optBoolean("ip_is_private", false) && obj.optString("outbound") == "direct") {
                privateDirectFound = true
                privateIndex = i
            }
            if (obj.optString("outbound") == "warp-ep") {
                finalRuleIndex = i
            }
        }

        assertTrue(hijackInbound != null && hijackInbound.length() == 1 && hijackInbound.getString(0) == "socks-in")
        assertTrue(privateDirectFound)
        assertTrue(hijackIndex in 0 until privateIndex)
        assertTrue(privateIndex in 0 until finalRuleIndex)
    }
}
