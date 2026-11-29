package com.ubour.vpn.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class VpnState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    DISCONNECTING
}

enum class AppOperationMode {
    WARP_AND_ADBLOCK, // Cloudflare WARP + AdBlock (Global Cloud Tunnel)
    VPN_AND_ADBLOCK,  // Direct ByeDPI Bypass + AdBlock (Direct 100% Line Speed)
    ADBLOCK_ONLY,     // AdBlock Only (Low power DNS filtering)
    VPN_ONLY,         // Direct ByeDPI Bypass Only
    CUSTOM_VLESS      // VLESS Reality / Custom Server
}

data class TrafficStats(
    val rxBytes: Long = 0,
    val txBytes: Long = 0,
    val connectedSince: Long = 0,
    val blockedAds: Long = 0,
    val blockedTrackers: Long = 0,
    val totalRules: Int = 0,
    val elapsedSeconds: Long = 0
)

object VpnStateManager {
    private val _state = MutableStateFlow(VpnState.DISCONNECTED)
    val state: StateFlow<VpnState> = _state.asStateFlow()

    private val _stats = MutableStateFlow(TrafficStats())
    val stats: StateFlow<TrafficStats> = _stats.asStateFlow()

    private val _currentMode = MutableStateFlow(AppOperationMode.WARP_AND_ADBLOCK)
    val currentMode: StateFlow<AppOperationMode> = _currentMode.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _activeWarpEndpoint = MutableStateFlow<String?>(null)
    val activeWarpEndpoint: StateFlow<String?> = _activeWarpEndpoint.asStateFlow()

    private val _activeWarpLocation = MutableStateFlow<String?>(null)
    val activeWarpLocation: StateFlow<String?> = _activeWarpLocation.asStateFlow()

    private val _activeWarpLatencyMs = MutableStateFlow(-1L)
    val activeWarpLatencyMs: StateFlow<Long> = _activeWarpLatencyMs.asStateFlow()

    private val _isRecoveringWarp = MutableStateFlow(false)
    val isRecoveringWarp: StateFlow<Boolean> = _isRecoveringWarp.asStateFlow()

    private val _isOptimizingWarp = MutableStateFlow(false)
    val isOptimizingWarp: StateFlow<Boolean> = _isOptimizingWarp.asStateFlow()

    private val _warpProbeProgress = MutableStateFlow<Pair<Int, Int>?>(null)
    val warpProbeProgress: StateFlow<Pair<Int, Int>?> = _warpProbeProgress.asStateFlow()

    private val _statusNoticeMessage = MutableStateFlow<String?>(null)
    val statusNoticeMessage: StateFlow<String?> = _statusNoticeMessage.asStateFlow()

    fun setOperationMode(mode: AppOperationMode) {
        _currentMode.value = mode
    }

    fun setActiveWarpEndpoint(endpoint: String?) {
        _activeWarpEndpoint.value = endpoint
    }

    fun setActiveWarpLocation(location: String?) {
        _activeWarpLocation.value = location
    }

    fun setActiveWarpLatencyMs(latencyMs: Long) {
        _activeWarpLatencyMs.value = latencyMs
    }

    fun setRecoveringWarp(recovering: Boolean) {
        _isRecoveringWarp.value = recovering
    }

    fun setOptimizingWarp(optimizing: Boolean) {
        _isOptimizingWarp.value = optimizing
    }

    fun setWarpProbeProgress(progress: Pair<Int, Int>?) {
        _warpProbeProgress.value = progress
    }

    fun reportStatusNotice(message: String) {
        _statusNoticeMessage.value = message
    }

    fun clearStatusNotice() {
        _statusNoticeMessage.value = null
    }

    fun reportError(message: String) {
        _errorMessage.value = message
    }

    fun clearError() {
        _errorMessage.value = null
    }

    fun updateState(newState: VpnState) {
        _state.value = newState
        if (newState == VpnState.CONNECTING || newState == VpnState.CONNECTED) {
            _errorMessage.value = null
        }
        if (newState == VpnState.CONNECTED || newState == VpnState.DISCONNECTED) {
            _warpProbeProgress.value = null
        }
        if (newState == VpnState.DISCONNECTED) {
            _stats.value = TrafficStats()
            _activeWarpEndpoint.value = null
            _activeWarpLocation.value = null
            _activeWarpLatencyMs.value = -1L
            _isRecoveringWarp.value = false
            _isOptimizingWarp.value = false
            _warpProbeProgress.value = null
        }
    }

    fun updateStats(
        rx: Long,
        tx: Long,
        connectedSince: Long,
        blockedAds: Long = 0,
        blockedTrackers: Long = 0,
        totalRules: Int = 0
    ) {
        val elapsedSec = if (connectedSince > 0L) {
            ((System.currentTimeMillis() - connectedSince) / 1000L).coerceAtLeast(0L)
        } else {
            0L
        }
        _stats.value = TrafficStats(rx, tx, connectedSince, blockedAds, blockedTrackers, totalRules, elapsedSec)
    }
}
