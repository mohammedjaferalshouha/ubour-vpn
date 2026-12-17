package com.ubour.vpn.service

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.net.wifi.WifiManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.ubour.vpn.R
import com.ubour.vpn.UbourApplication
import com.ubour.vpn.adblock.AdBlockEngine
import com.ubour.vpn.adblock.DnsFilterServer
import com.ubour.vpn.core.AppOperationMode
import com.ubour.vpn.core.DiagnosticLogManager
import com.ubour.vpn.core.SingboxManager
import com.ubour.vpn.core.VpnState
import com.ubour.vpn.core.VpnStateManager
import com.ubour.vpn.ui.MainActivity
import com.ubour.vpn.warp.PhysicalNetworkCandidate
import com.ubour.vpn.warp.WarpManager
import com.ubour.vpn.warp.WarpNetworkSelector
import com.ubour.vpn.warp.WarpNetworkType
import com.ubour.vpn.warp.WarpSelectionMode
import io.github.dovecoteescapee.byedpi.core.ByeDpiProxy
import io.github.dovecoteescapee.byedpi.core.TProxyService
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class UbourVpnService : VpnService() {

    private val byeDpiProxy = ByeDpiProxy()
    private var dnsFilterServer: DnsFilterServer? = null
    private var proxyJob: Job? = null
    private var statsJob: Job? = null
    private var monitorJob: Job? = null
    private var vpnInterface: ParcelFileDescriptor? = null
    private val mutex = Mutex()
    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var startTime: Long = 0
    @Volatile
    private var userStopRequested: Boolean = false
    private var currentWarpHost: String? = null
    private var currentWarpPort: Int = 0
    private var currentWarpAdBlock: Boolean = true
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val physicalNetworks = ConcurrentHashMap<Long, NetworkCapabilities>()
    private val physicalNetworkObjects = ConcurrentHashMap<Long, Network>()
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var screenStateReceiver: BroadcastReceiver? = null
    @Volatile
    private var isScreenInteractive: Boolean = true
    @Volatile
    private var screenWakeRequested: Boolean = false
    @Volatile
    private var activePhysicalNetwork: PhysicalNetworkCandidate? = null
    @Volatile
    private var pendingNetworkTransition: PhysicalNetworkCandidate? = null
    @Volatile
    private var lastNetworkEventTimeMs: Long = 0L
    @Volatile
    private var sawPhysicalNetworkLoss: Boolean = false
    @Volatile
    private var currentTunIpv6Enabled: Boolean = false
    @Volatile
    private var pendingIpv6Refresh: Boolean = false
    private var currentEffectiveMtu: Int = 1500
    private var currentSocksPort: Int = 1080
    private var currentEffectiveDns: String = DEFAULT_DNS
    private var currentSessionOpMode: AppOperationMode = AppOperationMode.WARP_AND_ADBLOCK
    @Volatile
    private var lastObservedRxBytes: Long = 0L
    @Volatile
    private var lastObservedTxBytes: Long = 0L
    @Volatile
    private var lastRxAdvanceMs: Long = 0L
    @Volatile
    private var txStalledSinceMs: Long = 0L
    @Volatile
    private var lastSteadyProbeMs: Long = 0L
    private val warpProbeBaseClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == ACTION_STOP) {
            userStopRequested = true
            SingboxManager.stopProbe()
            serviceScope.launch { stopVpn() }
            return START_NOT_STICKY
        }

        if (action == ACTION_SWITCH_FASTEST_WARP) {
            if (VpnStateManager.state.value == VpnState.CONNECTED &&
                VpnStateManager.currentMode.value == AppOperationMode.WARP_AND_ADBLOCK
            ) {
                serviceScope.launch {
                    switchToFastestWarpEndpoint()
                }
            }
            return START_STICKY
        }

        if (action == ACTION_RECONNECT_WARP) {
            cancelWarpDisconnectAlertNotification()
            if (VpnStateManager.state.value == VpnState.CONNECTED ||
                VpnStateManager.state.value == VpnState.CONNECTING
            ) {
                return START_STICKY
            }
            val prepareIntent = prepare(this)
            if (prepareIntent != null) {
                val activityIntent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    putExtra(EXTRA_AUTO_CONNECT_WARP, true)
                }
                startActivity(activityIntent)
                stopSelf()
                return START_NOT_STICKY
            }
            userStopRequested = false
            val prefs = getSharedPreferences("ubour_settings", Context.MODE_PRIVATE)
            val savedBypassMode = prefs.getInt("bypass_mode", 1)
            val savedDns = prefs.getString("selected_dns", DEFAULT_DNS) ?: DEFAULT_DNS
            val isAdBlockEnabled = prefs.getBoolean("adblock_enabled", true)
            prefs.edit().putInt("op_mode", AppOperationMode.WARP_AND_ADBLOCK.ordinal).apply()
            startForegroundNotification(getString(R.string.status_connecting))
            serviceScope.launch {
                startVpn(savedBypassMode, savedDns, AppOperationMode.WARP_AND_ADBLOCK, isAdBlockEnabled)
            }
            return START_STICKY
        }

        if (VpnStateManager.state.value == VpnState.CONNECTED) {
            return START_STICKY
        }

        val isSystemAutoStart = (intent == null || action == SERVICE_INTERFACE)
        if (isSystemAutoStart && prepare(this) != null) {
            DiagnosticLogManager.w(TAG, "System VPN start skipped: VPN permission not granted")
            stopSelf()
            return START_NOT_STICKY
        }

        userStopRequested = false
        cancelWarpDisconnectAlertNotification()

        val prefs = getSharedPreferences("ubour_settings", Context.MODE_PRIVATE)
        val savedBypassMode = prefs.getInt("bypass_mode", 1)
        val savedDns = prefs.getString("selected_dns", DEFAULT_DNS) ?: DEFAULT_DNS
        val savedOpModeOrdinal = prefs.getInt("op_mode", AppOperationMode.WARP_AND_ADBLOCK.ordinal)
        val savedAdBlockEnabled = prefs.getBoolean("adblock_enabled", true)

        val mode = if (isSystemAutoStart) savedBypassMode else intent?.getIntExtra(EXTRA_MODE, savedBypassMode) ?: savedBypassMode
        val dnsServer = if (isSystemAutoStart) savedDns else intent?.getStringExtra(EXTRA_DNS) ?: savedDns
        val opModeOrdinal = if (isSystemAutoStart) savedOpModeOrdinal else intent?.getIntExtra(EXTRA_OP_MODE, savedOpModeOrdinal) ?: savedOpModeOrdinal
        val opMode = AppOperationMode.values().getOrElse(opModeOrdinal) { AppOperationMode.WARP_AND_ADBLOCK }
        val isAdBlockEnabled = if (isSystemAutoStart) savedAdBlockEnabled else intent?.getBooleanExtra(EXTRA_ADBLOCK_ENABLED, savedAdBlockEnabled) ?: savedAdBlockEnabled

        if (isSystemAutoStart) {
            val sourceLabel = if (intent == null) "sticky_restart" else "always_on_vpn"
            DiagnosticLogManager.i(TAG, "Restoring VPN service from $sourceLabel (OpMode=$opMode, BypassMode=$mode, DNS=$dnsServer, AdBlock=$isAdBlockEnabled)")
        }

        startForegroundNotification(getString(R.string.status_connecting))
        serviceScope.launch {
            startVpn(mode, dnsServer, opMode, isAdBlockEnabled)
        }

        return START_STICKY
    }

    private suspend fun startVpn(
        bypassMode: Int,
        dnsServer: String,
        opMode: AppOperationMode,
        isAdBlockEnabled: Boolean
    ) {
        mutex.withLock {
            try {
                DiagnosticLogManager.i(TAG, "Starting VPN service (OpMode=$opMode, BypassMode=$bypassMode, DNS=$dnsServer, AdBlock=$isAdBlockEnabled)")
                VpnStateManager.updateState(VpnState.CONNECTING)
                VpnStateManager.setOperationMode(opMode)
                startForegroundNotification(getString(R.string.status_connecting))

                // Determine effective DNS:
                // In WARP_AND_ADBLOCK mode, 1.1.1.1 is used for WARP.
                // In other modes, use the configured DNS server or fallback to standard DEFAULT_DNS (8.8.8.8)
                val effectiveDns = if (opMode == AppOperationMode.WARP_AND_ADBLOCK) {
                    "1.1.1.1"
                } else {
                    if (dnsServer.isNotBlank()) dnsServer else DEFAULT_DNS
                }

                // 1. Initialize AdBlock Engine & DNS Filter Server
                AdBlockEngine.resetStats()
                val isShieldActive = (opMode == AppOperationMode.WARP_AND_ADBLOCK || 
                                     opMode == AppOperationMode.VPN_AND_ADBLOCK || 
                                     opMode == AppOperationMode.ADBLOCK_ONLY) && isAdBlockEnabled

                AdBlockEngine.isAdBlockActive = isShieldActive

                if (isShieldActive) {
                    AdBlockEngine.initialize(applicationContext)
                }
                val isWarpMode = opMode == AppOperationMode.WARP_AND_ADBLOCK
                val initialPhysicalIpv6 = hasActivePhysicalIpv6()
                val initialEnableTunIpv6 = shouldEnableTunIpv6(opMode, initialPhysicalIpv6)
                dnsFilterServer = DnsFilterServer(
                    upstreamDns = if (isWarpMode) "127.0.0.1" else effectiveDns,
                    upstreamPort = if (isWarpMode) 5354 else 53,
                    socketProtector = if (isWarpMode) null else { s -> protect(s) },
                    enableFiltering = isShieldActive,
                    tcpSocketProtector = if (isWarpMode) null else { s -> protect(s) },
                    blockIpv6Queries = !initialEnableTunIpv6
                ).apply {
                    start()
                }
                AdBlockEngine.onRulesReloaded = { dnsFilterServer?.clearCache() }
                DiagnosticLogManager.i(TAG, "DnsFilterServer started with upstream: ${if (isWarpMode) "127.0.0.1:5354" else effectiveDns} (ShieldActive=$isShieldActive, blockIpv6=${!initialEnableTunIpv6})")

                // 2. Start proxy core based on operation mode
                var socksPort = 1080
                var useSingbox = false

                when (opMode) {
                    AppOperationMode.WARP_AND_ADBLOCK -> {
                        if (!hasActivePhysicalNetwork()) {
                            throw IllegalStateException("No active internet network for WARP")
                        }
                        try {
                            WarpManager.cancelBackgroundScanForConnect()
                            WarpManager.ensureEndpointsLoaded(applicationContext)
                            val initialNetType = detectCurrentPhysicalNetwork()?.type ?: WarpNetworkType.OTHER
                            val selectionMode = WarpManager.getSelectionMode(applicationContext)
                            val manualEp = WarpManager.getManualEndpoint(applicationContext)
                            val lastEp = WarpManager.getLastWorkingEndpointForNetwork(applicationContext, initialNetType)
                                ?: WarpManager.getLastWorkingEndpoint(applicationContext)
                            val candidates = WarpManager.resolveCandidatesForMode(
                                mode = selectionMode,
                                manualEndpoint = manualEp,
                                lastWorkingEndpoint = lastEp,
                                isRecovery = false
                            )
                            val baseConfig = WarpManager.getOrRegisterConfig(context = applicationContext)
                            val isManualDirect = (selectionMode == WarpSelectionMode.MANUAL &&
                                manualEp != null &&
                                manualEp.first.isNotBlank() &&
                                manualEp.second > 0)
                            val chosen = if (isManualDirect) {
                                com.ubour.vpn.warp.WarpProbeResult(
                                    host = manualEp!!.first,
                                    port = manualEp.second,
                                    working = true,
                                    latencyMs = WarpManager.getBestKnownWorkingEndpoints(applicationContext)
                                        .firstOrNull { it.host == manualEp.first && it.port == manualEp.second }
                                        ?.latencyMs ?: -1L,
                                    locationArabic = WarpManager.getEndpointLocationArabic(
                                        applicationContext,
                                        manualEp.first,
                                        manualEp.second
                                    )
                                )
                            } else {
                                try {
                                    WarpManager.findBestWorkingEndpoint(
                                        context = applicationContext,
                                        baseConfig = baseConfig,
                                        candidates = candidates,
                                        preferQuickFirst = false,
                                        onProgress = { cur, total ->
                                            VpnStateManager.setWarpProbeProgress(cur to total)
                                        },
                                        shouldCancel = { userStopRequested }
                                    )
                                } finally {
                                    VpnStateManager.setWarpProbeProgress(null)
                                }
                            }
                            if (chosen != null && chosen.working && !userStopRequested) {
                                val candidateConfig = baseConfig.copy(
                                    endpointHost = chosen.host,
                                    endpointPort = chosen.port
                                )
                                if (SingboxManager.startWarp(applicationContext, candidateConfig, enableAdBlock = isAdBlockEnabled)) {
                                    delay(150)
                                    var traceCheck = if (SingboxManager.isRunning()) {
                                        verifyWarpTunnelConnectivityWithTrace(
                                            socksPort = SingboxManager.SOCKS_PORT,
                                            timeoutMs = 3500L,
                                            attempts = 2
                                        )
                                    } else {
                                        WarpTunnelTraceCheck(working = false)
                                    }
                                    if (traceCheck.working && !userStopRequested && !verifyWarpExternalIpv4Egress(SingboxManager.SOCKS_PORT)) {
                                        DiagnosticLogManager.w(TAG, "WARP trace succeeded on ${chosen.host}:${chosen.port} but external IPv4 egress failed; refreshing WARP registration")
                                        val refreshedConfig = try {
                                            SingboxManager.stop()
                                            WarpManager.reRegisterConfig(applicationContext, chosen.host, chosen.port)
                                                .copy(endpointHost = chosen.host, endpointPort = chosen.port)
                                        } catch (e: Exception) {
                                            DiagnosticLogManager.w(TAG, "WARP re-registration failed (${e.message}); restoring candidate config")
                                            candidateConfig
                                        }
                                        if (SingboxManager.startWarp(applicationContext, refreshedConfig, enableAdBlock = isAdBlockEnabled)) {
                                            delay(150)
                                            val postRefreshTrace = verifyWarpTunnelConnectivityWithTrace(
                                                socksPort = SingboxManager.SOCKS_PORT,
                                                timeoutMs = 3500L,
                                                attempts = 2
                                            )
                                            if (postRefreshTrace.working) {
                                                traceCheck = postRefreshTrace
                                            }
                                        }
                                    }
                                    if (traceCheck.working) {
                                        if (selectionMode == WarpSelectionMode.AUTO) {
                                            WarpManager.saveLastWorkingEndpointForNetwork(
                                                applicationContext,
                                                initialNetType,
                                                chosen.host,
                                                chosen.port
                                            )
                                        }
                                        val effectiveLoc = traceCheck.locationArabic
                                            ?: chosen.locationArabic
                                            ?: WarpManager.getEndpointLocationArabic(applicationContext, chosen.host, chosen.port)
                                        val effectiveLatency = when {
                                            chosen.latencyMs > 0L && traceCheck.latencyMs > 0L -> minOf(chosen.latencyMs, traceCheck.latencyMs)
                                            chosen.latencyMs > 0L -> chosen.latencyMs
                                            else -> traceCheck.latencyMs
                                        }
                                        WarpManager.updateEndpointRuntimeStatus(
                                            context = applicationContext,
                                            host = chosen.host,
                                            port = chosen.port,
                                            latencyMs = effectiveLatency,
                                            locationArabic = effectiveLoc,
                                            coloCode = traceCheck.coloCode ?: chosen.coloCode
                                        )
                                        currentWarpHost = chosen.host
                                        currentWarpPort = chosen.port
                                        currentWarpAdBlock = isAdBlockEnabled
                                        VpnStateManager.setActiveWarpEndpoint("${chosen.host}:${chosen.port}")
                                        VpnStateManager.setActiveWarpLocation(effectiveLoc)
                                        VpnStateManager.setActiveWarpLatencyMs(effectiveLatency)
                                        socksPort = SingboxManager.SOCKS_PORT
                                        useSingbox = true
                                        DiagnosticLogManager.i(TAG, "Sing-box WARP verified on ${chosen.host}:${chosen.port} (net=${initialNetType.prefSuffix}, mode=$selectionMode, latency=${effectiveLatency}ms, loc=$effectiveLoc, socks=$socksPort, AdBlock=$isAdBlockEnabled)")
                                    } else {
                                        SingboxManager.stop()
                                    }
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            DiagnosticLogManager.e(TAG, "Failed to start Sing-box WARP: ${e.message}", e)
                        }

                        if (!useSingbox) {
                            throw IllegalStateException("Sing-box WARP failed to start")
                        }
                    }

                    AppOperationMode.VPN_AND_ADBLOCK -> {
                        // Direct ByeDPI DPI bypass on port 1080 + Sing-box dispatcher on port 10809
                        proxyJob = serviceScope.launch(Dispatchers.IO) {
                            byeDpiProxy.startProxy(mode = bypassMode, ip = "127.0.0.1", port = 1080)
                        }
                        delay(300)

                        val started = if (isAdBlockEnabled) {
                            SingboxManager.startVpnAndAdBlock(applicationContext, byedpiPort = 1080)
                        } else {
                            SingboxManager.startVpnOnly(applicationContext, byedpiPort = 1080)
                        }
                        if (started) {
                            delay(300)
                            if (SingboxManager.isRunning()) {
                                socksPort = SingboxManager.SOCKS_PORT
                                useSingbox = true
                                DiagnosticLogManager.i(TAG, "Sing-box VPN+AdBlock dispatcher running on port $socksPort (AdBlock=$isAdBlockEnabled)")
                            }
                        }
                        if (!useSingbox) {
                            throw IllegalStateException("Sing-box VPN+AdBlock failed to start")
                        }
                    }

                    AppOperationMode.ADBLOCK_ONLY -> {
                        // AdBlock Only (Sing-box Direct routing + DNS filter on port 10809)
                        if (SingboxManager.startAdBlockOnly(applicationContext)) {
                            delay(300)
                            if (SingboxManager.isRunning()) {
                                socksPort = SingboxManager.SOCKS_PORT
                                useSingbox = true
                                DiagnosticLogManager.i(TAG, "Sing-box AdBlock Only dispatcher running on port $socksPort")
                            }
                        }
                        if (!useSingbox) {
                            throw IllegalStateException("Sing-box AdBlock Only failed to start")
                        }
                    }

                    AppOperationMode.VPN_ONLY -> {
                        // Direct ByeDPI DPI bypass with Singbox dispatcher for reliable UDP & DNS
                        proxyJob = serviceScope.launch(Dispatchers.IO) {
                            byeDpiProxy.startProxy(mode = bypassMode, ip = "127.0.0.1", port = 1080)
                        }
                        delay(300)
                        if (SingboxManager.startVpnOnly(applicationContext, byedpiPort = 1080)) {
                            delay(300)
                            if (SingboxManager.isRunning()) {
                                socksPort = SingboxManager.SOCKS_PORT
                                useSingbox = true
                                DiagnosticLogManager.i(TAG, "Sing-box VPN Only dispatcher running on port $socksPort")
                            }
                        }
                        if (!useSingbox) {
                            throw IllegalStateException("Sing-box VPN Only failed to start")
                        }
                    }

                    AppOperationMode.CUSTOM_VLESS -> {
                        // Custom VLESS Reality server on port 10809
                        val prefs = getSharedPreferences("ubour_settings", Context.MODE_PRIVATE)
                        val vlessUrl = prefs.getString("custom_vless_url", "") ?: ""
                        if (vlessUrl.isNotBlank() && SingboxManager.startVless(applicationContext, vlessUrl, enableAdBlock = isAdBlockEnabled)) {
                            delay(400)
                            if (SingboxManager.isRunning()) {
                                socksPort = SingboxManager.SOCKS_PORT
                                useSingbox = true
                                DiagnosticLogManager.i(TAG, "Sing-box VLESS proxy running on port $socksPort (AdBlock=$isAdBlockEnabled)")
                            }
                        }
                        if (!useSingbox) {
                            DiagnosticLogManager.w(TAG, "Sing-box VLESS failed. Falling back to ByeDPI on port 1080")
                            socksPort = 1080
                            proxyJob = serviceScope.launch(Dispatchers.IO) {
                                byeDpiProxy.startProxy(mode = bypassMode, ip = "127.0.0.1", port = 1080)
                            }
                            delay(300)
                        }
                    }
                }

                // 3. Prepare YAML config for hev-socks5-tunnel
                val effectiveMtu = if (opMode == AppOperationMode.WARP_AND_ADBLOCK) 1280 else 1500
                val tun2socksConfig = buildTun2SocksConfig(effectiveMtu, socksPort)

                val configFile = File(cacheDir, "tun2socks.tmp").apply {
                    writeText(tun2socksConfig)
                }

                // 4. Build VPN Interface (only enable IPv6 on TUN when supported by the tunnel or underlying network)
                val physicalHasIpv6 = hasActivePhysicalIpv6()
                val enableTunIpv6 = shouldEnableTunIpv6(opMode, physicalHasIpv6)
                dnsFilterServer?.setBlockIpv6Queries(!enableTunIpv6)
                val pfd = buildVpnInterface(
                    opMode = opMode,
                    effectiveMtu = effectiveMtu,
                    effectiveDns = effectiveDns,
                    enableIpv6 = enableTunIpv6
                )
                vpnInterface = pfd
                currentTunIpv6Enabled = enableTunIpv6
                currentEffectiveMtu = effectiveMtu
                currentSocksPort = socksPort
                currentEffectiveDns = effectiveDns
                currentSessionOpMode = opMode
                pendingIpv6Refresh = false
                DiagnosticLogManager.i(TAG, "VPN Interface established, fd: ${pfd.fd}, ipv6=$enableTunIpv6 (physicalIpv6=$physicalHasIpv6)")

                // 5. Start TProxyService (hev-socks5-tunnel)
                TProxyService.TProxyStartService(configFile.absolutePath, pfd.fd)
                DiagnosticLogManager.i(TAG, "TProxyService started on port $socksPort")

                startTime = System.currentTimeMillis()
                VpnStateManager.updateState(VpnState.CONNECTED)
                
                val statusMsg = when (opMode) {
                    AppOperationMode.WARP_AND_ADBLOCK -> {
                        val loc = VpnStateManager.activeWarpLocation.value
                        if (!loc.isNullOrBlank()) {
                            getString(R.string.status_connected_warp_location, loc)
                        } else {
                            getString(R.string.status_connected_warp)
                        }
                    }
                    AppOperationMode.VPN_AND_ADBLOCK -> getString(R.string.status_connected_full)
                    AppOperationMode.ADBLOCK_ONLY -> getString(R.string.status_connected_adblock_only)
                    AppOperationMode.VPN_ONLY -> getString(R.string.status_connected)
                    AppOperationMode.CUSTOM_VLESS -> getString(R.string.status_connected_vless)
                }
                startForegroundNotification(statusMsg)

                acquirePowerLocks()
                registerScreenStateReceiver()

                if (opMode == AppOperationMode.WARP_AND_ADBLOCK ||
                    opMode == AppOperationMode.VPN_AND_ADBLOCK ||
                    opMode == AppOperationMode.ADBLOCK_ONLY ||
                    opMode == AppOperationMode.VPN_ONLY
                ) {
                    registerUnderlyingNetworkCallback()
                }

                startStatsMonitoring()

            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DiagnosticLogManager.e(TAG, "Failed to start VPN", e)
                stopVpnLocked()
                if (opMode == AppOperationMode.WARP_AND_ADBLOCK && !userStopRequested) {
                    val mode = WarpManager.getSelectionMode(applicationContext)
                    val manualEp = WarpManager.getManualEndpoint(applicationContext)
                    if (mode == WarpSelectionMode.MANUAL && manualEp != null) {
                        VpnStateManager.reportError(
                            getString(R.string.warp_manual_connection_failed, manualEp.first, manualEp.second)
                        )
                    } else {
                        VpnStateManager.reportError(getString(R.string.warp_connection_failed))
                    }
                }
            }
        }
    }

    private suspend fun stopVpn() {
        mutex.withLock {
            stopVpnLocked()
        }
    }

    private suspend fun stopVpnLocked() {
            DiagnosticLogManager.i(TAG, "Stopping VPN service...")
            VpnStateManager.updateState(VpnState.DISCONNECTING)
            AdBlockEngine.isAdBlockActive = false
            AdBlockEngine.resetStats()
            unregisterScreenStateReceiver()
            unregisterUnderlyingNetworkCallback()
            releasePowerLocks()
            currentWarpHost = null
            currentWarpPort = 0
            currentTunIpv6Enabled = false
            pendingIpv6Refresh = false
            statsJob?.cancel()
            statsJob = null
            monitorJob?.cancel()
            monitorJob = null

            try {
                AdBlockEngine.onRulesReloaded = null
                dnsFilterServer?.stop()
                dnsFilterServer = null
            } catch (e: Exception) {
                DiagnosticLogManager.e(TAG, "Error stopping DNS filter server", e)
            }

            try {
                SingboxManager.stopProbe()
                SingboxManager.stop()
            } catch (e: Exception) {
                DiagnosticLogManager.e(TAG, "Error stopping Sing-box", e)
            }

            try {
                TProxyService.TProxyStopService()
                DiagnosticLogManager.i(TAG, "TProxyService stopped")
            } catch (e: Exception) {
                DiagnosticLogManager.e(TAG, "Error stopping TProxy", e)
            }

            try {
                File(cacheDir, "tun2socks.tmp").delete()
            } catch (e: Exception) {
                // Ignore
            }

            try {
                vpnInterface?.close()
                vpnInterface = null
                DiagnosticLogManager.i(TAG, "VPN interface closed")
            } catch (e: Exception) {
                DiagnosticLogManager.e(TAG, "Error closing VPN interface", e)
            }

            try {
                byeDpiProxy.stopProxy()
                proxyJob?.cancel()
                proxyJob = null
                DiagnosticLogManager.i(TAG, "ByeDpi proxy stopped")
            } catch (e: Exception) {
                DiagnosticLogManager.e(TAG, "Error stopping proxy", e)
            }

            VpnStateManager.updateState(VpnState.DISCONNECTED)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
    }

    private fun forceCleanupDirect() {
        unregisterScreenStateReceiver()
        unregisterUnderlyingNetworkCallback()
        releasePowerLocks()
        statsJob?.cancel()
        statsJob = null
        monitorJob?.cancel()
        monitorJob = null
        AdBlockEngine.isAdBlockActive = false
        AdBlockEngine.resetStats()
        AdBlockEngine.onRulesReloaded = null
        try { dnsFilterServer?.stop() } catch (_: Exception) {}
        dnsFilterServer = null
        try { SingboxManager.stopProbe() } catch (_: Exception) {}
        try { SingboxManager.stop() } catch (_: Exception) {}
        try { TProxyService.TProxyStopService() } catch (_: Exception) {}
        try { vpnInterface?.close() } catch (_: Exception) {}
        vpnInterface = null
        VpnStateManager.updateState(VpnState.DISCONNECTED)
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
    }

    private fun buildVpnInterface(
        opMode: AppOperationMode,
        effectiveMtu: Int,
        effectiveDns: String,
        enableIpv6: Boolean
    ): ParcelFileDescriptor {
        val builder = Builder().apply {
            setSession(getString(R.string.app_name))
            setMtu(effectiveMtu)
            addAddress("10.10.10.10", 32)
            for (routeNode in computeIpv4RoutesExcludingPrivate()) {
                try {
                    addRoute(routeNode.ipString(), routeNode.prefix)
                } catch (e: Exception) {
                    DiagnosticLogManager.w(TAG, "Failed to add IPv4 route ${routeNode.ipString()}/${routeNode.prefix}: ${e.message}")
                }
            }
            if (enableIpv6) {
                addAddress("fd00:10:10::10", 128)
                addRoute("2000::", 3)
                addRoute("fd00:10:10::10", 127)
            }

            if (opMode != AppOperationMode.CUSTOM_VLESS) {
                addDnsServer("10.10.10.11")
                if (enableIpv6) {
                    addDnsServer("fd00:10:10::11")
                }
            } else {
                addDnsServer("10.10.10.10")
                if (effectiveDns != "10.10.10.10") {
                    addDnsServer(effectiveDns)
                }
                val secondaryDns = SECONDARY_DNS_MAP[effectiveDns] ?: (if (effectiveDns != "8.8.4.4") "8.8.4.4" else "8.8.8.8")
                if (secondaryDns != effectiveDns && secondaryDns != "10.10.10.10") {
                    addDnsServer(secondaryDns)
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                setMetered(false)
            }
            addDisallowedApplication(applicationContext.packageName)

            // Add user-selected excluded apps (Split Tunneling)
            val prefs = this@UbourVpnService.getSharedPreferences("ubour_settings", Context.MODE_PRIVATE)
            val excludedApps = prefs.getStringSet("excluded_apps", null) ?: emptySet<String>()
            for (pkg in excludedApps) {
                try {
                    addDisallowedApplication(pkg)
                    DiagnosticLogManager.i(TAG, "Excluded app from VPN tunnel: $pkg")
                } catch (e: Exception) {
                    DiagnosticLogManager.w(TAG, "Failed to exclude app: $pkg", e)
                }
            }
        }
        return builder.establish() ?: throw IllegalStateException("Could not establish VPN interface")
    }

    private fun hasActivePhysicalIpv6(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val primaryNetwork = try {
            val candidates = mutableListOf<Pair<PhysicalNetworkCandidate, Network>>()
            cm.allNetworks.forEach { net ->
                val caps = cm.getNetworkCapabilities(net) ?: return@forEach
                val candidate = classifyPhysicalNetwork(net, caps) ?: return@forEach
                candidates.add(candidate to net)
            }
            val chosen = WarpNetworkSelector.selectPrimary(candidates.map { it.first })
            candidates.firstOrNull { it.first.handle == chosen?.handle }?.second
        } catch (_: Exception) {
            null
        } ?: try {
            val active = cm.activeNetwork
            val caps = active?.let { cm.getNetworkCapabilities(it) }
            if (active != null && caps != null && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                active
            } else {
                null
            }
        } catch (_: Exception) {
            null
        } ?: return false

        val lp = try {
            cm.getLinkProperties(primaryNetwork)
        } catch (_: Exception) {
            null
        } ?: return false

        val addresses = lp.linkAddresses.map { it.address }
        val hasDefaultIpv6Route = lp.routes.any { route ->
            route.isDefaultRoute && route.destination.address is Inet6Address
        }
        return hasUsableGlobalIpv6(addresses, hasDefaultIpv6Route)
    }

    private suspend fun rebuildDirectTunnelForIpv6(enableIpv6: Boolean) {
        mutex.withLock {
            if (userStopRequested || VpnStateManager.state.value != VpnState.CONNECTED) return
            if (enableIpv6 == currentTunIpv6Enabled) return
            val opMode = currentSessionOpMode
            if (opMode != AppOperationMode.VPN_AND_ADBLOCK &&
                opMode != AppOperationMode.ADBLOCK_ONLY &&
                opMode != AppOperationMode.VPN_ONLY
            ) return
            try {
                DiagnosticLogManager.i(TAG, "Rebuilding VPN tunnel for IPv6 change: $currentTunIpv6Enabled -> $enableIpv6 (OpMode=$opMode)")
                val tun2socksConfig = buildTun2SocksConfig(currentEffectiveMtu, currentSocksPort)
                val configFile = File(cacheDir, "tun2socks.tmp").apply {
                    writeText(tun2socksConfig)
                }
                try {
                    TProxyService.TProxyStopService()
                } catch (e: Exception) {
                    DiagnosticLogManager.w(TAG, "Error stopping TProxy during IPv6 rebuild: ${e.message}")
                }
                val oldInterface = vpnInterface
                val newPfd = buildVpnInterface(opMode, currentEffectiveMtu, currentEffectiveDns, enableIpv6)
                vpnInterface = newPfd
                currentTunIpv6Enabled = enableIpv6
                dnsFilterServer?.setBlockIpv6Queries(!enableIpv6)
                try {
                    oldInterface?.close()
                } catch (_: Exception) {
                }
                TProxyService.TProxyStartService(configFile.absolutePath, newPfd.fd)
                dnsFilterServer?.clearCache()
                DiagnosticLogManager.i(TAG, "VPN tunnel rebuilt cleanly, fd: ${newPfd.fd}, ipv6=$enableIpv6")
            } catch (e: Exception) {
                DiagnosticLogManager.e(TAG, "Failed to rebuild VPN tunnel for IPv6 change: ${e.message}", e)
            }
        }
    }

    private fun buildTun2SocksConfig(mtu: Int, socksPort: Int): String {
        val udpMode = if (socksPort == SingboxManager.SOCKS_PORT) "'udp'" else "'none'"
        return """
        tunnel:
          mtu: $mtu
        socks5:
          port: $socksPort
          address: 127.0.0.1
          udp: $udpMode
        misc:
          task-stack-size: 262144
          read-write-timeout: 300000
          limit-nofile: 65535
        """.trimIndent()
    }

    private fun refreshTProxyForActiveTunnel() {
        val pfd = vpnInterface ?: return
        try {
            val tun2socksConfig = buildTun2SocksConfig(currentEffectiveMtu, currentSocksPort)
            val configFile = File(cacheDir, "tun2socks.tmp").apply {
                writeText(tun2socksConfig)
            }
            try {
                TProxyService.TProxyStopService()
            } catch (e: Exception) {
                DiagnosticLogManager.w(TAG, "Error stopping TProxy during tunnel refresh: ${e.message}")
            }
            TProxyService.TProxyStartService(configFile.absolutePath, pfd.fd)
            DiagnosticLogManager.i(TAG, "Refreshed TProxyService on active VPN interface fd=${pfd.fd} port=$currentSocksPort")
        } catch (e: Exception) {
            DiagnosticLogManager.e(TAG, "Failed to refresh TProxyService: ${e.message}", e)
        }
    }

    private fun hasValidatedPhysicalNetwork(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        return try {
            cm.allNetworks.any { net ->
                val caps = cm.getNetworkCapabilities(net)
                caps != null &&
                    !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            }
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun waitForUsablePhysicalNetwork(maxWaitMs: Long = 3500L): Boolean {
        val startMs = System.currentTimeMillis()
        var sawAnyPhysical = false
        var firstPhysicalMs = 0L
        while (!userStopRequested && (System.currentTimeMillis() - startMs) < maxWaitMs) {
            if (hasValidatedPhysicalNetwork()) {
                return true
            }
            if (hasActivePhysicalNetwork()) {
                if (!sawAnyPhysical) {
                    sawAnyPhysical = true
                    firstPhysicalMs = System.currentTimeMillis()
                } else if (System.currentTimeMillis() - firstPhysicalMs >= 1200L) {
                    return true
                }
            } else {
                sawAnyPhysical = false
            }
            delay(350)
        }
        return hasActivePhysicalNetwork()
    }

    private fun hasActivePhysicalNetwork(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        return try {
            cm.allNetworks.any { net ->
                val caps = cm.getNetworkCapabilities(net)
                caps != null &&
                    !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }
        } catch (_: Exception) {
            val activeNetwork = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(activeNetwork) ?: return false
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
    }

    private fun classifyPhysicalNetwork(network: Network, caps: NetworkCapabilities): PhysicalNetworkCandidate? {
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return null
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return null
        val type = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> WarpNetworkType.ETHERNET
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> WarpNetworkType.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> WarpNetworkType.CELLULAR
            else -> WarpNetworkType.OTHER
        }
        val isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        return PhysicalNetworkCandidate(
            handle = network.networkHandle,
            type = type,
            isValidated = isValidated
        )
    }

    private fun detectCurrentPhysicalNetwork(): PhysicalNetworkCandidate? {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        return try {
            val candidates = cm.allNetworks.mapNotNull { net ->
                val caps = cm.getNetworkCapabilities(net) ?: return@mapNotNull null
                classifyPhysicalNetwork(net, caps)
            }
            WarpNetworkSelector.selectPrimary(candidates)
        } catch (_: Exception) {
            val activeNet = cm.activeNetwork ?: return null
            val caps = cm.getNetworkCapabilities(activeNet) ?: return null
            classifyPhysicalNetwork(activeNet, caps)
        }
    }

    private fun buildCurrentPhysicalCandidates(): List<PhysicalNetworkCandidate> {
        return physicalNetworks.entries.mapNotNull { (handle, caps) ->
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@mapNotNull null
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return@mapNotNull null
            val type = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> WarpNetworkType.ETHERNET
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> WarpNetworkType.WIFI
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> WarpNetworkType.CELLULAR
                else -> WarpNetworkType.OTHER
            }
            val isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            PhysicalNetworkCandidate(handle = handle, type = type, isValidated = isValidated)
        }
    }

    private fun acquirePowerLocks() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm != null && wakeLock == null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "UbourVPN::TunnelWakeLock").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } catch (e: Exception) {
            DiagnosticLogManager.w(TAG, "Could not acquire WakeLock: ${e.message}")
        }
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wm != null && wifiLock == null) {
                @Suppress("DEPRECATION")
                val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm.createWifiLock(lockMode, "UbourVPN::TunnelWifiLock").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } catch (e: Exception) {
            DiagnosticLogManager.w(TAG, "Could not acquire WifiLock: ${e.message}")
        }
    }

    private fun releasePowerLocks() {
        try {
            wakeLock?.let {
                if (it.isHeld) it.release()
            }
        } catch (_: Exception) {
        } finally {
            wakeLock = null
        }
        try {
            wifiLock?.let {
                if (it.isHeld) it.release()
            }
        } catch (_: Exception) {
        } finally {
            wifiLock = null
        }
    }

    private fun registerScreenStateReceiver() {
        unregisterScreenStateReceiver()
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            isScreenInteractive = pm?.isInteractive ?: true
            screenWakeRequested = false
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
                }
            }
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    when (intent?.action) {
                        Intent.ACTION_SCREEN_OFF -> {
                            isScreenInteractive = false
                        }
                        Intent.ACTION_SCREEN_ON -> {
                            isScreenInteractive = true
                            screenWakeRequested = true
                        }
                        PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED -> {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                                val powerMgr = getSystemService(Context.POWER_SERVICE) as? PowerManager
                                if (powerMgr?.isDeviceIdleMode == false) {
                                    screenWakeRequested = true
                                }
                            }
                        }
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(receiver, filter)
            }
            screenStateReceiver = receiver
        } catch (e: Exception) {
            DiagnosticLogManager.w(TAG, "Could not register screen state receiver: ${e.message}")
        }
    }

    private fun unregisterScreenStateReceiver() {
        val r = screenStateReceiver
        screenStateReceiver = null
        if (r != null) {
            try {
                unregisterReceiver(r)
            } catch (_: Exception) {
            }
        }
        screenWakeRequested = false
    }

    private fun updateVpnUnderlyingNetwork(candidate: PhysicalNetworkCandidate?) {
        try {
            val netObj = candidate?.let { physicalNetworkObjects[it.handle] }
            if (netObj != null) {
                setUnderlyingNetworks(arrayOf(netObj))
            } else {
                setUnderlyingNetworks(null)
            }
        } catch (_: Exception) {
        }
    }

    @Synchronized
    private fun evaluatePhysicalNetworkChange(trigger: String) {
        val candidates = buildCurrentPhysicalCandidates()
        val next = WarpNetworkSelector.selectPrimary(candidates)
        if (next == null) {
            updateVpnUnderlyingNetwork(null)
            activePhysicalNetwork = null
            pendingNetworkTransition = null
            if (!sawPhysicalNetworkLoss) {
                sawPhysicalNetworkLoss = true
                lastNetworkEventTimeMs = System.currentTimeMillis()
                DiagnosticLogManager.w(TAG, "Physical network lost ($trigger); no active physical networks remain")
                if (VpnStateManager.state.value == VpnState.CONNECTED &&
                    VpnStateManager.currentMode.value == AppOperationMode.WARP_AND_ADBLOCK &&
                    !userStopRequested
                ) {
                    startForegroundNotification(getString(R.string.status_recovering_warp))
                }
            }
            return
        }
        updateVpnUnderlyingNetwork(next)
        val prev = activePhysicalNetwork
        val changed = (prev == null) || (prev.handle != next.handle) || (prev.type != next.type) || sawPhysicalNetworkLoss
        activePhysicalNetwork = next
        if (changed) {
            sawPhysicalNetworkLoss = false
            pendingNetworkTransition = next
            lastNetworkEventTimeMs = System.currentTimeMillis()
            DiagnosticLogManager.i(
                TAG,
                "Physical network changed ($trigger): ${prev?.type?.prefSuffix}(${prev?.handle}) -> ${next.type.prefSuffix}(${next.handle}); scheduling WARP transition check"
            )
        }
    }

    private fun registerUnderlyingNetworkCallback() {
        unregisterUnderlyingNetworkCallback()
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        try {
            cm.allNetworks.forEach { net ->
                val caps = cm.getNetworkCapabilities(net)
                if (caps != null && classifyPhysicalNetwork(net, caps) != null) {
                    physicalNetworks[net.networkHandle] = caps
                    physicalNetworkObjects[net.networkHandle] = net
                }
            }
        } catch (_: Exception) {
        }
        activePhysicalNetwork = WarpNetworkSelector.selectPrimary(buildCurrentPhysicalCandidates())
        updateVpnUnderlyingNetwork(activePhysicalNetwork)
        pendingNetworkTransition = null
        sawPhysicalNetworkLoss = false

        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()

        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val caps = try {
                    cm.getNetworkCapabilities(network)
                } catch (_: Exception) {
                    null
                } ?: return
                if (classifyPhysicalNetwork(network, caps) != null) {
                    physicalNetworks[network.networkHandle] = caps
                    physicalNetworkObjects[network.networkHandle] = network
                    evaluatePhysicalNetworkChange("onAvailable")
                }
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                if (classifyPhysicalNetwork(network, networkCapabilities) != null) {
                    physicalNetworks[network.networkHandle] = networkCapabilities
                    physicalNetworkObjects[network.networkHandle] = network
                } else {
                    physicalNetworks.remove(network.networkHandle)
                    physicalNetworkObjects.remove(network.networkHandle)
                }
                evaluatePhysicalNetworkChange("onCapabilitiesChanged")
            }

            override fun onLost(network: Network) {
                physicalNetworks.remove(network.networkHandle)
                physicalNetworkObjects.remove(network.networkHandle)
                evaluatePhysicalNetworkChange("onLost")
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                if (currentSessionOpMode != AppOperationMode.WARP_AND_ADBLOCK &&
                    physicalNetworks.containsKey(network.networkHandle)
                ) {
                    pendingIpv6Refresh = true
                    lastNetworkEventTimeMs = System.currentTimeMillis()
                }
            }
        }
        try {
            cm.registerNetworkCallback(request, cb)
            networkCallback = cb
            DiagnosticLogManager.i(
                TAG,
                "Registered physical network callback (initial=${activePhysicalNetwork?.type?.prefSuffix}:${activePhysicalNetwork?.handle})"
            )
        } catch (e: Exception) {
            DiagnosticLogManager.w(TAG, "Could not register network callback: ${e.message}")
        }
    }

    private fun unregisterUnderlyingNetworkCallback() {
        val cb = networkCallback
        networkCallback = null
        if (cb != null) {
            try {
                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                cm?.unregisterNetworkCallback(cb)
            } catch (_: Exception) {
            }
        }
        physicalNetworks.clear()
        physicalNetworkObjects.clear()
        activePhysicalNetwork = null
        pendingNetworkTransition = null
        sawPhysicalNetworkLoss = false
    }

    private suspend fun handlePhysicalNetworkTransition(targetNet: PhysicalNetworkCandidate): Boolean {
        if (userStopRequested || VpnStateManager.state.value != VpnState.CONNECTED) {
            return false
        }

        waitForUsablePhysicalNetwork(maxWaitMs = 2500L)
        dnsFilterServer?.clearCache()

        val currentPair = currentWarpHost?.let { h ->
            if (currentWarpPort > 0) (h to currentWarpPort) else null
        }
        val rememberedForTarget = WarpManager.getLastWorkingEndpointForNetwork(applicationContext, targetNet.type)
        val selectionMode = WarpManager.getSelectionMode(applicationContext)
        val fastTarget = if (selectionMode == WarpSelectionMode.MANUAL) {
            currentPair ?: WarpManager.getManualEndpoint(applicationContext)
        } else {
            rememberedForTarget ?: currentPair ?: WarpManager.getLastWorkingEndpoint(applicationContext)
        }
        DiagnosticLogManager.i(
            TAG,
            "Handling physical network transition to ${targetNet.type.prefSuffix}(${targetNet.handle}): current=${currentPair?.first}:${currentPair?.second}, remembered=${rememberedForTarget?.first}:${rememberedForTarget?.second}, fastTarget=${fastTarget?.first}:${fastTarget?.second}, mode=$selectionMode"
        )

        // Fast rebind of the WireGuard UDP socket onto the newly active physical network interface
        if (fastTarget != null && hasActivePhysicalNetwork() && !userStopRequested) {
            val fastRebound = mutex.withLock {
                if (userStopRequested || VpnStateManager.state.value != VpnState.CONNECTED) {
                    return@withLock false
                }
                try {
                    val baseConfig = WarpManager.getOrRegisterConfig(applicationContext)
                    val targetCfg = baseConfig.copy(
                        endpointHost = fastTarget.first,
                        endpointPort = fastTarget.second
                    )
                    if (SingboxManager.startWarp(applicationContext, targetCfg, enableAdBlock = currentWarpAdBlock)) {
                        refreshTProxyForActiveTunnel()
                        delay(150)
                        val traceRes = if (SingboxManager.isRunning()) {
                            verifyWarpTunnelConnectivityWithTrace(
                                socksPort = SingboxManager.SOCKS_PORT,
                                timeoutMs = 2400L,
                                attempts = 2
                            )
                        } else {
                            WarpTunnelTraceCheck(working = false)
                        }
                        if (traceRes.working) {
                            currentWarpHost = fastTarget.first
                            currentWarpPort = fastTarget.second
                            val effectiveLoc = traceRes.locationArabic
                                ?: VpnStateManager.activeWarpLocation.value
                                ?: WarpManager.getEndpointLocationArabic(applicationContext, fastTarget.first, fastTarget.second)
                            if (selectionMode == WarpSelectionMode.AUTO) {
                                WarpManager.saveLastWorkingEndpointForNetwork(
                                    applicationContext,
                                    targetNet.type,
                                    fastTarget.first,
                                    fastTarget.second
                                )
                            }
                            WarpManager.updateEndpointRuntimeStatus(
                                context = applicationContext,
                                host = fastTarget.first,
                                port = fastTarget.second,
                                latencyMs = traceRes.latencyMs,
                                locationArabic = effectiveLoc,
                                coloCode = traceRes.coloCode
                            )
                            dnsFilterServer?.clearCache()
                            VpnStateManager.setActiveWarpEndpoint("${fastTarget.first}:${fastTarget.second}")
                            VpnStateManager.setActiveWarpLocation(effectiveLoc)
                            VpnStateManager.setActiveWarpLatencyMs(traceRes.latencyMs)
                            VpnStateManager.setRecoveringWarp(false)
                            val notifText = if (!effectiveLoc.isNullOrBlank()) {
                                getString(R.string.status_connected_warp_location, effectiveLoc)
                            } else {
                                getString(R.string.status_connected_warp)
                            }
                            pendingNetworkTransition = null
                            sawPhysicalNetworkLoss = false
                            screenWakeRequested = false
                            val rebindNow = System.currentTimeMillis()
                            lastRxAdvanceMs = rebindNow
                            txStalledSinceMs = 0L
                            lastSteadyProbeMs = rebindNow
                            startForegroundNotification(notifText)
                            DiagnosticLogManager.i(TAG, "Fast-rebound WARP endpoint ${fastTarget.first}:${fastTarget.second} onto ${targetNet.type.prefSuffix} (${traceRes.latencyMs}ms, loc=$effectiveLoc)")
                            return@withLock true
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    DiagnosticLogManager.w(TAG, "Fast rebind on ${targetNet.type.prefSuffix} did not succeed: ${e.message}")
                }
                false
            }
            if (fastRebound) return true
        }

        return attemptMidSessionWarpRecovery(
            reason = "network_changed_${targetNet.type.prefSuffix}",
            targetNetworkType = targetNet.type,
            deprioritizeFailedEndpoint = true
        )
    }

    private suspend fun waitForPhysicalNetworkReturnBounded(
        maxWaitMs: Long,
        contextLabel: String
    ): Boolean {
        if (hasActivePhysicalNetwork()) {
            waitForUsablePhysicalNetwork(maxWaitMs = 3500L)
            return true
        }
        // Keep TUN alive to prevent leaks, but stop Sing-box UDP loop while offline to stop network-unreachable floods
        try {
            SingboxManager.stop()
        } catch (_: Exception) {
        }
        val waitStartMs = System.currentTimeMillis()
        var lastLogSec = -1L
        while (!userStopRequested && VpnStateManager.state.value == VpnState.CONNECTED) {
            if (hasActivePhysicalNetwork()) {
                waitForUsablePhysicalNetwork(maxWaitMs = 3500L)
                return hasActivePhysicalNetwork()
            }
            val elapsedMs = System.currentTimeMillis() - waitStartMs
            if (elapsedMs >= maxWaitMs) {
                return false
            }
            val elapsedSec = elapsedMs / 1000L
            if (elapsedSec >= 15L && elapsedSec / 15L > lastLogSec) {
                lastLogSec = elapsedSec / 15L
                DiagnosticLogManager.i(TAG, "Waiting for physical network to return during $contextLabel (${elapsedSec}s/${maxWaitMs / 1000L}s)...")
            }
            delay(500)
        }
        return false
    }

    private suspend fun attemptMidSessionWarpRecovery(
        reason: String,
        targetNetworkType: WarpNetworkType? = null,
        deprioritizeFailedEndpoint: Boolean = true
    ): Boolean {
        if (userStopRequested || VpnStateManager.state.value != VpnState.CONNECTED) {
            return false
        }

        val selectionMode = WarpManager.getSelectionMode(applicationContext)
        if (selectionMode == WarpSelectionMode.MANUAL) {
            val lostHost = currentWarpHost ?: WarpManager.getManualEndpoint(applicationContext)?.first.orEmpty()
            val lostPort = if (currentWarpPort > 0) currentWarpPort else (WarpManager.getManualEndpoint(applicationContext)?.second ?: 0)
            if (lostHost.isNotBlank() && lostPort > 0) {
                VpnStateManager.setRecoveringWarp(true)
                startForegroundNotification(getString(R.string.status_recovering_warp))

                val networkAvailable = waitForPhysicalNetworkReturnBounded(
                    maxWaitMs = OFFLINE_NETWORK_WAIT_TIMEOUT_MS,
                    contextLabel = "manual WARP endpoint ($lostHost:$lostPort)"
                )

                if (networkAvailable) {
                    for (round in 1..3) {
                        if (userStopRequested || VpnStateManager.state.value != VpnState.CONNECTED) break
                        if (!hasActivePhysicalNetwork()) {
                            waitForUsablePhysicalNetwork(maxWaitMs = 4000L)
                            if (!hasActivePhysicalNetwork()) break
                        }
                        val rebound = mutex.withLock {
                            if (userStopRequested || VpnStateManager.state.value != VpnState.CONNECTED) {
                                return@withLock false
                            }
                            try {
                                val baseConfig = WarpManager.getOrRegisterConfig(applicationContext)
                                val manualCfg = baseConfig.copy(endpointHost = lostHost, endpointPort = lostPort)
                                if (SingboxManager.startWarp(applicationContext, manualCfg, enableAdBlock = currentWarpAdBlock)) {
                                    refreshTProxyForActiveTunnel()
                                    delay(150)
                                    val traceRes = if (SingboxManager.isRunning()) {
                                        verifyWarpTunnelConnectivityWithTrace(
                                            socksPort = SingboxManager.SOCKS_PORT,
                                            timeoutMs = 3200L,
                                            attempts = 2
                                        )
                                    } else {
                                        WarpTunnelTraceCheck(working = false)
                                    }
                                    if (traceRes.working) {
                                        val loc = traceRes.locationArabic
                                            ?: VpnStateManager.activeWarpLocation.value
                                            ?: WarpManager.getEndpointLocationArabic(applicationContext, lostHost, lostPort)
                                        dnsFilterServer?.clearCache()
                                        VpnStateManager.setActiveWarpEndpoint("$lostHost:$lostPort")
                                        VpnStateManager.setActiveWarpLocation(loc)
                                        VpnStateManager.setActiveWarpLatencyMs(traceRes.latencyMs)
                                        VpnStateManager.setRecoveringWarp(false)
                                        pendingNetworkTransition = null
                                        sawPhysicalNetworkLoss = false
                                        screenWakeRequested = false
                                        val recoveredNow = System.currentTimeMillis()
                                        lastRxAdvanceMs = recoveredNow
                                        txStalledSinceMs = 0L
                                        lastSteadyProbeMs = recoveredNow
                                        val notifText = if (!loc.isNullOrBlank()) {
                                            getString(R.string.status_connected_warp_location, loc)
                                        } else {
                                            getString(R.string.status_connected_warp)
                                        }
                                        startForegroundNotification(notifText)
                                        DiagnosticLogManager.i(TAG, "Manual WARP endpoint ($lostHost:$lostPort) rebound on round $round ($reason)")
                                        return@withLock true
                                    }
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                            }
                            false
                        }
                        if (rebound) return true
                        if (round < 3 && !userStopRequested) {
                            delay(1500)
                        }
                    }
                }
            }
            DiagnosticLogManager.w(TAG, "Manual WARP endpoint ($lostHost:$lostPort) lost ($reason); stopping per manual selection policy")
            VpnStateManager.setRecoveringWarp(false)
            stopVpn()
            if (!userStopRequested) {
                val errMsg = getString(R.string.warp_manual_connection_lost, lostHost, lostPort)
                VpnStateManager.reportError(errMsg)
                sendWarpDisconnectAlertNotification(errMsg)
            }
            return false
        }

        return mutex.withLock {
            if (userStopRequested || VpnStateManager.state.value != VpnState.CONNECTED) {
                return@withLock false
            }

            val failedPair = currentWarpHost?.let { h ->
                if (currentWarpPort > 0) (h to currentWarpPort) else null
            }
            DiagnosticLogManager.w(TAG, "Starting mid-session WARP auto-recovery (reason=$reason, failed=${failedPair?.first}:${failedPair?.second})")
            VpnStateManager.setRecoveringWarp(true)
            startForegroundNotification(getString(R.string.status_recovering_warp))

            val networkReturned = waitForPhysicalNetworkReturnBounded(
                maxWaitMs = OFFLINE_NETWORK_WAIT_TIMEOUT_MS,
                contextLabel = "WARP auto-recovery ($reason)"
            )

            if (userStopRequested || VpnStateManager.state.value != VpnState.CONNECTED) {
                VpnStateManager.setRecoveringWarp(false)
                return@withLock false
            }

            if (!networkReturned) {
                DiagnosticLogManager.e(TAG, "No physical network returned within ${OFFLINE_NETWORK_WAIT_TIMEOUT_MS / 1000L}s ($reason); stopping VPN cleanly and alerting user")
                VpnStateManager.setRecoveringWarp(false)
                stopVpnLocked()
                if (!userStopRequested) {
                    val errMsg = getString(R.string.warp_connection_lost)
                    VpnStateManager.reportError(errMsg)
                    sendWarpDisconnectAlertNotification(errMsg)
                }
                return@withLock false
            }

            for (round in 1..3) {
                if (userStopRequested || VpnStateManager.state.value != VpnState.CONNECTED) break
                if (!hasActivePhysicalNetwork()) {
                    val roundNetOk = waitForPhysicalNetworkReturnBounded(
                        maxWaitMs = 15_000L,
                        contextLabel = "WARP auto-recovery round $round"
                    )
                    if (!roundNetOk) break
                }

                val effectiveNetType = detectCurrentPhysicalNetwork()?.type ?: targetNetworkType ?: WarpNetworkType.OTHER
                try {
                    val baseConfig = WarpManager.getOrRegisterConfig(applicationContext)
                    val rememberedForTarget = WarpManager.getLastWorkingEndpointForNetwork(applicationContext, effectiveNetType)
                    val deprioritize = if (deprioritizeFailedEndpoint && round == 1 && rememberedForTarget != failedPair) {
                        failedPair
                    } else {
                        null
                    }
                    val preferredLast = rememberedForTarget
                        ?: WarpManager.getLastWorkingEndpoint(applicationContext)
                        ?: failedPair
                    val candidates = WarpManager.resolveCandidatesForMode(
                        mode = WarpSelectionMode.AUTO,
                        manualEndpoint = null,
                        lastWorkingEndpoint = preferredLast,
                        deprioritizeEndpoint = deprioritize,
                        isRecovery = true
                    )
                    val replacement = WarpManager.findBestWorkingEndpoint(
                        context = applicationContext,
                        baseConfig = baseConfig,
                        candidates = candidates,
                        preferQuickFirst = (rememberedForTarget != null && rememberedForTarget != failedPair),
                        maxBatches = if (round == 1) 3 else 4,
                        timeoutMs = if (round == 1) 1700L else 2200L,
                        shouldCancel = { userStopRequested }
                    )
                    if (replacement != null && replacement.working && !userStopRequested) {
                        val newConfig = baseConfig.copy(
                            endpointHost = replacement.host,
                            endpointPort = replacement.port
                        )
                        if (SingboxManager.startWarp(applicationContext, newConfig, enableAdBlock = currentWarpAdBlock)) {
                            refreshTProxyForActiveTunnel()
                            delay(150)
                            val traceCheck = if (SingboxManager.isRunning()) {
                                verifyWarpTunnelConnectivityWithTrace(
                                    socksPort = SingboxManager.SOCKS_PORT,
                                    timeoutMs = 4000L,
                                    attempts = 2
                                )
                            } else {
                                WarpTunnelTraceCheck(working = false)
                            }
                            if (traceCheck.working) {
                                WarpManager.saveLastWorkingEndpointForNetwork(
                                    applicationContext,
                                    effectiveNetType,
                                    replacement.host,
                                    replacement.port
                                )
                                val effectiveLoc = traceCheck.locationArabic
                                    ?: replacement.locationArabic
                                    ?: WarpManager.getEndpointLocationArabic(applicationContext, replacement.host, replacement.port)
                                val effectiveLat = if (traceCheck.latencyMs > 0L) traceCheck.latencyMs else replacement.latencyMs
                                WarpManager.updateEndpointRuntimeStatus(
                                    context = applicationContext,
                                    host = replacement.host,
                                    port = replacement.port,
                                    latencyMs = effectiveLat,
                                    locationArabic = effectiveLoc,
                                    coloCode = traceCheck.coloCode ?: replacement.coloCode
                                )
                                currentWarpHost = replacement.host
                                currentWarpPort = replacement.port
                                dnsFilterServer?.clearCache()
                                VpnStateManager.setActiveWarpEndpoint("${replacement.host}:${replacement.port}")
                                VpnStateManager.setActiveWarpLocation(effectiveLoc)
                                VpnStateManager.setActiveWarpLatencyMs(effectiveLat)
                                VpnStateManager.setRecoveringWarp(false)
                                pendingNetworkTransition = null
                                sawPhysicalNetworkLoss = false
                                screenWakeRequested = false
                                val recoveredNow = System.currentTimeMillis()
                                lastRxAdvanceMs = recoveredNow
                                txStalledSinceMs = 0L
                                lastSteadyProbeMs = recoveredNow
                                val notifText = if (!effectiveLoc.isNullOrBlank()) {
                                    getString(R.string.status_connected_warp_location, effectiveLoc)
                                } else {
                                    getString(R.string.status_connected_warp)
                                }
                                startForegroundNotification(notifText)
                                DiagnosticLogManager.i(TAG, "WARP tunnel recovered seamlessly on ${replacement.host}:${replacement.port} (round=$round, net=${effectiveNetType.prefSuffix}, ${effectiveLat}ms, loc=$effectiveLoc)")
                                return@withLock true
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    DiagnosticLogManager.e(TAG, "Error during WARP auto-recovery round $round: ${e.message}", e)
                }

                if (round < 3 && !userStopRequested) {
                    DiagnosticLogManager.w(TAG, "WARP recovery round $round did not succeed; waiting before retry round ${round + 1}")
                    delay(2000)
                }
            }

            DiagnosticLogManager.e(TAG, "Mid-session WARP recovery failed on all candidates across 3 rounds; stopping VPN without fallback")
            VpnStateManager.setRecoveringWarp(false)
            stopVpnLocked()
            if (!userStopRequested) {
                val errMsg = getString(R.string.warp_connection_lost)
                VpnStateManager.reportError(errMsg)
                sendWarpDisconnectAlertNotification(errMsg)
            }
            false
        }
    }

    private suspend fun switchToFastestWarpEndpoint(): Boolean {
        if (userStopRequested ||
            VpnStateManager.state.value != VpnState.CONNECTED ||
            VpnStateManager.currentMode.value != AppOperationMode.WARP_AND_ADBLOCK ||
            VpnStateManager.isOptimizingWarp.value ||
            VpnStateManager.isRecoveringWarp.value
        ) {
            return false
        }

        return mutex.withLock {
            if (userStopRequested ||
                VpnStateManager.state.value != VpnState.CONNECTED ||
                VpnStateManager.currentMode.value != AppOperationMode.WARP_AND_ADBLOCK
            ) {
                return@withLock false
            }

            val prevHost = currentWarpHost
            val prevPort = currentWarpPort
            val prevPair = if (!prevHost.isNullOrBlank() && prevPort > 0) (prevHost to prevPort) else null
            val effectiveNetType = detectCurrentPhysicalNetwork()?.type ?: WarpNetworkType.OTHER

            DiagnosticLogManager.i(TAG, "User requested switch to fastest WARP endpoint (current=${prevPair?.first}:${prevPair?.second}, net=${effectiveNetType.prefSuffix})")
            WarpManager.setAutoSelectionMode(applicationContext)
            WarpManager.cancelBackgroundScanForConnect()
            WarpManager.ensureEndpointsLoaded(applicationContext)
            VpnStateManager.setOptimizingWarp(true)
            startForegroundNotification(getString(R.string.status_optimizing_warp))

            try {
                val baseConfig = WarpManager.getOrRegisterConfig(applicationContext)
                val candidates = WarpManager.resolveCandidatesForMode(
                    mode = WarpSelectionMode.AUTO,
                    manualEndpoint = null,
                    lastWorkingEndpoint = prevPair ?: WarpManager.getLastWorkingEndpointForNetwork(applicationContext, effectiveNetType),
                    isRecovery = false
                )

                val chosen = WarpManager.findBestWorkingEndpoint(
                    context = applicationContext,
                    baseConfig = baseConfig,
                    candidates = candidates,
                    preferQuickFirst = false,
                    onProgress = { cur, total ->
                        VpnStateManager.setWarpProbeProgress(cur to total)
                    },
                    shouldCancel = { userStopRequested }
                )

                if (chosen != null && chosen.working && !userStopRequested) {
                    val isSameEndpoint = (prevPair != null && chosen.host == prevPair.first && chosen.port == prevPair.second)
                    val targetConfig = baseConfig.copy(
                        endpointHost = chosen.host,
                        endpointPort = chosen.port
                    )

                    val startedOrAlreadyWarm = if (SingboxManager.startWarp(applicationContext, targetConfig, enableAdBlock = currentWarpAdBlock)) {
                        refreshTProxyForActiveTunnel()
                        delay(150)
                        true
                    } else {
                        false
                    }

                    if (startedOrAlreadyWarm) {
                        var traceCheck = if (SingboxManager.isRunning()) {
                            verifyWarpTunnelConnectivityWithTrace(
                                socksPort = SingboxManager.SOCKS_PORT,
                                timeoutMs = 3500L,
                                attempts = 2
                            )
                        } else {
                            WarpTunnelTraceCheck(working = false)
                        }
                        if (traceCheck.working && !userStopRequested && !verifyWarpExternalIpv4Egress(SingboxManager.SOCKS_PORT)) {
                            DiagnosticLogManager.w(TAG, "Fastest WARP switch trace succeeded on ${chosen.host}:${chosen.port} but external IPv4 egress failed; refreshing WARP registration")
                            val refreshedConfig = try {
                                SingboxManager.stop()
                                WarpManager.reRegisterConfig(applicationContext, chosen.host, chosen.port)
                                    .copy(endpointHost = chosen.host, endpointPort = chosen.port)
                            } catch (e: Exception) {
                                DiagnosticLogManager.w(TAG, "WARP re-registration during fastest switch failed (${e.message}); keeping target config")
                                targetConfig
                            }
                            if (SingboxManager.startWarp(applicationContext, refreshedConfig, enableAdBlock = currentWarpAdBlock)) {
                                refreshTProxyForActiveTunnel()
                                delay(150)
                                val postRefreshTrace = verifyWarpTunnelConnectivityWithTrace(
                                    socksPort = SingboxManager.SOCKS_PORT,
                                    timeoutMs = 3500L,
                                    attempts = 2
                                )
                                if (postRefreshTrace.working) {
                                    traceCheck = postRefreshTrace
                                }
                            }
                        }

                        if (traceCheck.working) {
                            WarpManager.saveLastWorkingEndpointForNetwork(
                                applicationContext,
                                effectiveNetType,
                                chosen.host,
                                chosen.port
                            )
                            val effectiveLoc = traceCheck.locationArabic
                                ?: chosen.locationArabic
                                ?: WarpManager.getEndpointLocationArabic(applicationContext, chosen.host, chosen.port)
                            // Prefer the probe warm latency when lower, since traceCheck includes cold handshake
                            val effectiveLat = when {
                                chosen.latencyMs > 0L && traceCheck.latencyMs > 0L -> minOf(chosen.latencyMs, traceCheck.latencyMs)
                                chosen.latencyMs > 0L -> chosen.latencyMs
                                else -> traceCheck.latencyMs
                            }
                            WarpManager.updateEndpointRuntimeStatus(
                                context = applicationContext,
                                host = chosen.host,
                                port = chosen.port,
                                latencyMs = effectiveLat,
                                locationArabic = effectiveLoc,
                                coloCode = traceCheck.coloCode ?: chosen.coloCode
                            )
                            currentWarpHost = chosen.host
                            currentWarpPort = chosen.port
                            dnsFilterServer?.clearCache()
                            val epKey = "${chosen.host}:${chosen.port}"
                            VpnStateManager.setActiveWarpEndpoint(epKey)
                            VpnStateManager.setActiveWarpLocation(effectiveLoc)
                            VpnStateManager.setActiveWarpLatencyMs(effectiveLat)
                            val notice = if (isSameEndpoint) {
                                getString(R.string.warp_fastest_already_notice, epKey, effectiveLat)
                            } else {
                                getString(R.string.warp_fastest_switched_notice, epKey, effectiveLat)
                            }
                            VpnStateManager.reportStatusNotice(notice)
                            val notifText = if (!effectiveLoc.isNullOrBlank()) {
                                getString(R.string.status_connected_warp_location, effectiveLoc)
                            } else {
                                getString(R.string.status_connected_warp)
                            }
                            startForegroundNotification(notifText)
                            DiagnosticLogManager.i(TAG, "Fastest WARP endpoint applied: $epKey (same=$isSameEndpoint, latency=${effectiveLat}ms, loc=$effectiveLoc)")
                            return@withLock true
                        }
                    }

                    // If switching to a new candidate failed post-start verification, restore previous working endpoint
                    if (prevPair != null && !userStopRequested) {
                        val restoreConfig = baseConfig.copy(
                            endpointHost = prevPair.first,
                            endpointPort = prevPair.second
                        )
                        if (SingboxManager.startWarp(applicationContext, restoreConfig, enableAdBlock = currentWarpAdBlock)) {
                            refreshTProxyForActiveTunnel()
                            delay(150)
                            val restoreTrace = verifyWarpTunnelConnectivityWithTrace(
                                socksPort = SingboxManager.SOCKS_PORT,
                                timeoutMs = 3500L,
                                attempts = 2
                            )
                            if (restoreTrace.working) {
                                currentWarpHost = prevPair.first
                                currentWarpPort = prevPair.second
                                val epKey = "${prevPair.first}:${prevPair.second}"
                                val lat = if (restoreTrace.latencyMs > 0L) restoreTrace.latencyMs else VpnStateManager.activeWarpLatencyMs.value
                                val loc = restoreTrace.locationArabic ?: VpnStateManager.activeWarpLocation.value
                                VpnStateManager.setActiveWarpEndpoint(epKey)
                                VpnStateManager.setActiveWarpLatencyMs(lat)
                                VpnStateManager.reportStatusNotice(
                                    getString(R.string.warp_fastest_already_notice, epKey, lat.coerceAtLeast(1L))
                                )
                                val notifText = if (!loc.isNullOrBlank()) {
                                    getString(R.string.status_connected_warp_location, loc)
                                } else {
                                    getString(R.string.status_connected_warp)
                                }
                                startForegroundNotification(notifText)
                                return@withLock true
                            }
                        }
                    }
                } else if (!userStopRequested && SingboxManager.isRunning()) {
                    val existingTrace = verifyWarpTunnelConnectivityWithTrace(
                        socksPort = SingboxManager.SOCKS_PORT,
                        timeoutMs = 2500L,
                        attempts = 1
                    )
                    if (existingTrace.working) {
                        val loc = existingTrace.locationArabic ?: VpnStateManager.activeWarpLocation.value
                        val notifText = if (!loc.isNullOrBlank()) {
                            getString(R.string.status_connected_warp_location, loc)
                        } else {
                            getString(R.string.status_connected_warp)
                        }
                        startForegroundNotification(notifText)
                        return@withLock true
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DiagnosticLogManager.e(TAG, "Error switching to fastest WARP endpoint: ${e.message}", e)
            } finally {
                VpnStateManager.setWarpProbeProgress(null)
                VpnStateManager.setOptimizingWarp(false)
            }
            false
        }
    }

    private data class WarpTunnelTraceCheck(
        val working: Boolean,
        val latencyMs: Long = -1L,
        val locationArabic: String? = null,
        val coloCode: String? = null
    )

    /**
     * Verifies end-to-end tunnel connectivity through the local Sing-box WARP SOCKS5 proxy
     * without falling back to any other engine.
     */
    private suspend fun verifyWarpExternalIpv4Egress(
        socksPort: Int,
        timeoutMs: Long = 2200L
    ): Boolean = withContext(Dispatchers.IO) {
        val probeClient = warpProbeBaseClient.newBuilder()
            .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", socksPort)))
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    return listOf(InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8)))
                }
            })
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs + 800L, TimeUnit.MILLISECONDS)
            .build()

        val request = Request.Builder()
            .url("https://8.8.8.8/")
            .header("Connection", "close")
            .head()
            .build()

        try {
            probeClient.newCall(request).execute().use { response ->
                val ok = response.code in 200..499
                DiagnosticLogManager.i(TAG, "WARP external IPv4 egress probe (8.8.8.8) code=${response.code} ok=$ok")
                ok
            }
        } catch (e: Exception) {
            DiagnosticLogManager.w(TAG, "WARP external IPv4 egress probe (8.8.8.8) failed: ${e.message}")
            false
        }
    }

    private suspend fun verifyWarpTunnelConnectivity(
        socksPort: Int,
        timeoutMs: Long = 3500L,
        attempts: Int = 2
    ): Boolean {
        return verifyWarpTunnelConnectivityWithTrace(
            socksPort = socksPort,
            timeoutMs = timeoutMs,
            attempts = attempts
        ).working
    }

    private suspend fun verifyWarpTunnelConnectivityWithTrace(
        socksPort: Int,
        timeoutMs: Long = 3500L,
        attempts: Int = 2
    ): WarpTunnelTraceCheck = withContext(Dispatchers.IO) {
        val probeClient = warpProbeBaseClient.newBuilder()
            .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", socksPort)))
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    return listOf(InetAddress.getByAddress(byteArrayOf(1, 1, 1, 1)))
                }
            })
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs + 1000L, TimeUnit.MILLISECONDS)
            .build()

        val request = Request.Builder()
            .url("https://1.1.1.1/cdn-cgi/trace")
            .header("Connection", "close")
            .get()
            .build()

        for (attempt in 1..attempts) {
            if (!isActive || userStopRequested || !SingboxManager.isRunning()) {
                return@withContext WarpTunnelTraceCheck(working = false)
            }
            val startNs = System.nanoTime()
            try {
                probeClient.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    val ok = response.isSuccessful && (body.contains("warp=on") || body.contains("warp=plus"))
                    val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                    DiagnosticLogManager.i(TAG, "WARP connectivity probe attempt=$attempt code=${response.code} ok=$ok latency=${elapsedMs}ms")
                    if (ok) {
                        var locInfo = WarpManager.resolveLocationFromTrace(body)
                        var bestLatencyMs = elapsedMs
                        // Perform a quick warm-tunnel trace to measure steady RTT without initial WireGuard handshake overhead
                        val warmStartNs = System.nanoTime()
                        try {
                            probeClient.newCall(request).execute().use { warmResp ->
                                val warmBody = warmResp.body?.string().orEmpty()
                                val warmOk = warmResp.isSuccessful && (warmBody.contains("warp=on") || warmBody.contains("warp=plus"))
                                if (warmOk) {
                                    val warmMs = ((System.nanoTime() - warmStartNs) / 1_000_000L).coerceAtLeast(1L)
                                    bestLatencyMs = minOf(elapsedMs, warmMs)
                                    if (locInfo == null) {
                                        locInfo = WarpManager.resolveLocationFromTrace(warmBody)
                                    }
                                }
                            }
                        } catch (_: Exception) {
                        }
                        return@withContext WarpTunnelTraceCheck(
                            working = true,
                            latencyMs = bestLatencyMs,
                            locationArabic = locInfo?.formatDisplayArabic(),
                            coloCode = locInfo?.coloCode
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DiagnosticLogManager.w(TAG, "WARP connectivity probe attempt=$attempt failed: ${e.message}")
            }
            if (attempt < attempts) {
                delay(250)
            }
        }
        WarpTunnelTraceCheck(working = false)
    }

    private fun startStatsMonitoring() {
        statsJob?.cancel()
        monitorJob?.cancel()

        val nowInit = System.currentTimeMillis()
        lastObservedRxBytes = 0L
        lastObservedTxBytes = 0L
        lastRxAdvanceMs = nowInit
        txStalledSinceMs = 0L
        lastSteadyProbeMs = nowInit

        // 1. Dedicated lightweight 1-second UI counter ticker (never blocks on network I/O)
        statsJob = serviceScope.launch {
            while (isActive && VpnStateManager.state.value == VpnState.CONNECTED) {
                try {
                    val stats = TProxyService.TProxyGetStats()
                    val rx = if (stats.size >= 4) stats[3] else 0L
                    val tx = if (stats.size >= 4) stats[1] else 0L
                    val nowStats = System.currentTimeMillis()
                    if (rx > lastObservedRxBytes) {
                        lastObservedRxBytes = rx
                        lastObservedTxBytes = tx
                        lastRxAdvanceMs = nowStats
                        txStalledSinceMs = 0L
                    } else if (tx > lastObservedTxBytes) {
                        lastObservedTxBytes = tx
                        if (txStalledSinceMs == 0L) {
                            txStalledSinceMs = nowStats
                        }
                    }
                    val shieldActive = AdBlockEngine.isAdBlockActive
                    VpnStateManager.updateStats(
                        rx = rx,
                        tx = tx,
                        connectedSince = startTime,
                        blockedAds = if (shieldActive) AdBlockEngine.blockedAds else 0L,
                        blockedTrackers = if (shieldActive) AdBlockEngine.blockedTrackers else 0L,
                        totalRules = AdBlockEngine.totalRules
                    )
                } catch (_: Exception) {
                    // Ignore stats error
                }
                delay(1000)
            }
        }

        // 2. Event-driven + steady-state stall & process health monitor for WARP
        monitorJob = serviceScope.launch {
            while (isActive && VpnStateManager.state.value == VpnState.CONNECTED) {
                if (VpnStateManager.currentMode.value == AppOperationMode.WARP_AND_ADBLOCK) {
                    if (VpnStateManager.isOptimizingWarp.value || VpnStateManager.isRecoveringWarp.value) {
                        screenWakeRequested = false
                    } else if (!SingboxManager.isRunning()) {
                        if (!userStopRequested) {
                            DiagnosticLogManager.e(TAG, "Sing-box WARP process terminated unexpectedly")
                            pendingNetworkTransition = null
                            screenWakeRequested = false
                            val recovered = withContext(NonCancellable) {
                                attemptMidSessionWarpRecovery("singbox_terminated")
                            }
                            if (!recovered) break
                        } else {
                            break
                        }
                    } else {
                        val pendingNet = pendingNetworkTransition
                        if (pendingNet != null) {
                            val elapsedSinceChange = System.currentTimeMillis() - lastNetworkEventTimeMs
                            if (elapsedSinceChange >= NETWORK_TRANSITION_DEBOUNCE_MS) {
                                pendingNetworkTransition = null
                                screenWakeRequested = false
                                val transitionOk = withContext(NonCancellable) {
                                    handlePhysicalNetworkTransition(pendingNet)
                                }
                                if (!transitionOk) break
                            } else {
                                delay(250)
                                continue
                            }
                        } else if (sawPhysicalNetworkLoss && !hasActivePhysicalNetwork()) {
                            val elapsedSinceLoss = System.currentTimeMillis() - lastNetworkEventTimeMs
                            if (elapsedSinceLoss >= 1500L) {
                                sawPhysicalNetworkLoss = false
                                screenWakeRequested = false
                                val recovered = withContext(NonCancellable) {
                                    attemptMidSessionWarpRecovery("network_changed_loss")
                                }
                                if (!recovered) break
                            }
                        } else if (screenWakeRequested) {
                            screenWakeRequested = false
                            lastSteadyProbeMs = System.currentTimeMillis()
                            val wakeTrace = verifyWarpTunnelConnectivityWithTrace(
                                socksPort = SingboxManager.SOCKS_PORT,
                                timeoutMs = 2500L,
                                attempts = 2
                            )
                            if (wakeTrace.working) {
                                lastRxAdvanceMs = System.currentTimeMillis()
                                txStalledSinceMs = 0L
                                VpnStateManager.setActiveWarpLatencyMs(wakeTrace.latencyMs)
                                if (!wakeTrace.locationArabic.isNullOrBlank()) {
                                    VpnStateManager.setActiveWarpLocation(wakeTrace.locationArabic)
                                }
                            } else {
                                DiagnosticLogManager.w(TAG, "WARP tunnel unresponsive on screen wake; triggering immediate recovery")
                                val recovered = withContext(NonCancellable) {
                                    attemptMidSessionWarpRecovery("screen_wake_recovery")
                                }
                                if (!recovered) break
                            }
                        } else if (!sawPhysicalNetworkLoss && hasActivePhysicalNetwork()) {
                            val now = System.currentTimeMillis()
                            val stalledSince = txStalledSinceMs
                            val txStalledWithoutRx = (stalledSince > 0L) &&
                                (now - stalledSince >= TX_STALL_PROBE_TRIGGER_MS) &&
                                (now - lastSteadyProbeMs >= STEADY_PROBE_COOLDOWN_MS)
                            val idleThresholdMs = if (isScreenInteractive) {
                                IDLE_SCREEN_ON_PROBE_INTERVAL_SEC * 1000L
                            } else {
                                IDLE_SCREEN_OFF_PROBE_INTERVAL_SEC * 1000L
                            }
                            val periodicIdleCheck = (now - lastRxAdvanceMs >= STEADY_PROBE_COOLDOWN_MS) &&
                                (now - lastSteadyProbeMs >= idleThresholdMs)

                            if (txStalledWithoutRx || periodicIdleCheck) {
                                lastSteadyProbeMs = now
                                val steadyTrace = verifyWarpTunnelConnectivityWithTrace(
                                    socksPort = SingboxManager.SOCKS_PORT,
                                    timeoutMs = 2800L,
                                    attempts = 2
                                )
                                if (steadyTrace.working) {
                                    lastRxAdvanceMs = System.currentTimeMillis()
                                    txStalledSinceMs = 0L
                                    VpnStateManager.setActiveWarpLatencyMs(steadyTrace.latencyMs)
                                    if (!steadyTrace.locationArabic.isNullOrBlank()) {
                                        VpnStateManager.setActiveWarpLocation(steadyTrace.locationArabic)
                                    }
                                } else if (!userStopRequested && !sawPhysicalNetworkLoss && pendingNetworkTransition == null) {
                                    DiagnosticLogManager.w(
                                        TAG,
                                        "WARP tunnel unresponsive in steady state (txStalled=$txStalledWithoutRx); triggering automatic recovery"
                                    )
                                    val recovered = withContext(NonCancellable) {
                                        attemptMidSessionWarpRecovery("steady_state_stall")
                                    }
                                    if (!recovered) break
                                }
                            }
                        }
                    }
                } else if (VpnStateManager.currentMode.value == AppOperationMode.VPN_AND_ADBLOCK ||
                    VpnStateManager.currentMode.value == AppOperationMode.ADBLOCK_ONLY ||
                    VpnStateManager.currentMode.value == AppOperationMode.VPN_ONLY
                ) {
                    val pendingNet = pendingNetworkTransition
                    val needsIpv6Check = (pendingNet != null) || pendingIpv6Refresh
                    if (needsIpv6Check) {
                        val elapsedSinceChange = System.currentTimeMillis() - lastNetworkEventTimeMs
                        if (elapsedSinceChange >= NETWORK_TRANSITION_DEBOUNCE_MS) {
                            pendingNetworkTransition = null
                            pendingIpv6Refresh = false
                            dnsFilterServer?.clearCache()
                            val desiredIpv6 = shouldEnableTunIpv6(
                                VpnStateManager.currentMode.value,
                                hasActivePhysicalIpv6()
                            )
                            if (desiredIpv6 != currentTunIpv6Enabled) {
                                withContext(NonCancellable) {
                                    rebuildDirectTunnelForIpv6(desiredIpv6)
                                }
                            }
                        }
                    }
                }

                delay(500)
            }
        }
    }

    private fun startForegroundNotification(statusText: String) {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, UbourApplication.CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(statusText)
            .setSmallIcon(R.drawable.ic_ubour_logo)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                UbourApplication.NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED
            )
        } else {
            startForeground(UbourApplication.NOTIFICATION_ID, notification)
        }
    }

    private fun sendWarpDisconnectAlertNotification(message: String) {
        try {
            val openAppIntent = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openAppPendingIntent = PendingIntent.getActivity(
                this,
                101,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val reconnectIntent = Intent(this, UbourVpnService::class.java).apply {
                action = ACTION_RECONNECT_WARP
            }
            val reconnectPendingIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                PendingIntent.getForegroundService(
                    this,
                    102,
                    reconnectIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            } else {
                PendingIntent.getService(
                    this,
                    102,
                    reconnectIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            }

            val notification = NotificationCompat.Builder(this, UbourApplication.ALERT_CHANNEL_ID)
                .setContentTitle(getString(R.string.warp_disconnect_notif_title))
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .setSmallIcon(R.drawable.ic_ubour_logo)
                .setContentIntent(openAppPendingIntent)
                .setAutoCancel(true)
                .setOngoing(false)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ERROR)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .addAction(
                    R.drawable.ic_power,
                    getString(R.string.btn_reconnect_warp),
                    reconnectPendingIntent
                )
                .build()

            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            manager?.notify(UbourApplication.ALERT_NOTIFICATION_ID, notification)
            DiagnosticLogManager.i(TAG, "Posted WARP disconnect alert notification")
        } catch (e: Exception) {
            DiagnosticLogManager.w(TAG, "Failed to post WARP disconnect notification: ${e.message}")
        }
    }

    private fun cancelWarpDisconnectAlertNotification() {
        try {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            manager?.cancel(UbourApplication.ALERT_NOTIFICATION_ID)
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        userStopRequested = true
        SingboxManager.stopProbe()
        statsJob?.cancel()
        monitorJob?.cancel()
        val needsCleanup = VpnStateManager.state.value != VpnState.DISCONNECTED ||
            vpnInterface != null ||
            SingboxManager.isRunning() ||
            dnsFilterServer != null
        if (needsCleanup) {
            DiagnosticLogManager.i(TAG, "Service onDestroy executing bounded synchronous cleanup")
            val stoppedCleanly = runBlocking {
                withTimeoutOrNull(2500L) {
                    stopVpn()
                    true
                } ?: false
            }
            if (!stoppedCleanly) {
                DiagnosticLogManager.w(TAG, "onDestroy mutex timeout; forcing direct tunnel cleanup")
                forceCleanupDirect()
            }
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onRevoke() {
        super.onRevoke()
        val wasWarpConnected = (VpnStateManager.state.value == VpnState.CONNECTED ||
            VpnStateManager.state.value == VpnState.CONNECTING) &&
            VpnStateManager.currentMode.value == AppOperationMode.WARP_AND_ADBLOCK
        DiagnosticLogManager.w(TAG, "VPN permission revoked by system/user (wasWarpConnected=$wasWarpConnected)")
        userStopRequested = true
        if (wasWarpConnected) {
            val errMsg = getString(R.string.warp_connection_lost)
            VpnStateManager.reportError(errMsg)
            sendWarpDisconnectAlertNotification(errMsg)
        }
        serviceScope.launch { stopVpn() }
    }

    internal data class CidrNode(val start: Long, val prefix: Int) {
        val len: Long = (1L shl (32 - prefix))

        fun overlaps(exStart: Long, exLen: Long): Boolean {
            return start < (exStart + exLen) && (start + len) > exStart
        }

        fun inside(exStart: Long, exLen: Long): Boolean {
            return start >= exStart && (start + len) <= (exStart + exLen)
        }

        fun containsIp(ipLong: Long): Boolean {
            return ipLong >= start && ipLong < (start + len)
        }

        fun ipString(): String {
            val b1 = (start ushr 24) and 0xFF
            val b2 = (start ushr 16) and 0xFF
            val b3 = (start ushr 8) and 0xFF
            val b4 = start and 0xFF
            return "$b1.$b2.$b3.$b4"
        }
    }

    companion object {
        private const val TAG = "UbourVPN_Service"
        private const val NETWORK_TRANSITION_DEBOUNCE_MS = 500L
        private const val IDLE_SCREEN_ON_PROBE_INTERVAL_SEC = 20
        private const val IDLE_SCREEN_OFF_PROBE_INTERVAL_SEC = 45
        private const val TX_STALL_PROBE_TRIGGER_MS = 8000L
        private const val STEADY_PROBE_COOLDOWN_MS = 10_000L
        private const val OFFLINE_NETWORK_WAIT_TIMEOUT_MS = 45_000L

        internal fun ipToLong(ip: String): Long {
            val parts = ip.split(".")
            return ((parts[0].toLong() and 0xFF) shl 24) or
                   ((parts[1].toLong() and 0xFF) shl 16) or
                   ((parts[2].toLong() and 0xFF) shl 8) or
                   (parts[3].toLong() and 0xFF)
        }

        internal fun excludeCidr(roots: List<CidrNode>, exStart: Long, exLen: Long): List<CidrNode> {
            val result = mutableListOf<CidrNode>()
            for (node in roots) {
                if (node.inside(exStart, exLen)) {
                    continue
                }
                if (node.overlaps(exStart, exLen) && node.prefix < 32) {
                    val halfLen = node.len / 2
                    val left = CidrNode(node.start, node.prefix + 1)
                    val right = CidrNode(node.start + halfLen, node.prefix + 1)
                    result.addAll(excludeCidr(listOf(left, right), exStart, exLen))
                } else {
                    result.add(node)
                }
            }
            return result
        }

        internal fun computeIpv4RoutesExcludingPrivate(): List<CidrNode> {
            // Exclude RFC1918, APIPA link-local, multicast, and broadcast while preserving 10.10.10.10/31 for TUN & DNS
            val privateExclusions = listOf(
                ipToLong("10.0.0.0") to (1L shl 24),
                ipToLong("169.254.0.0") to (1L shl 16),
                ipToLong("172.16.0.0") to (1L shl 20),
                ipToLong("192.168.0.0") to (1L shl 16),
                ipToLong("224.0.0.0") to (1L shl 28),
                ipToLong("255.255.255.255") to 1L
            )
            var tree = listOf(CidrNode(0L, 0))
            for ((exStart, exLen) in privateExclusions) {
                tree = excludeCidr(tree, exStart, exLen)
            }
            // Restore only 10.10.10.10/31 (covers TUN local IP 10.10.10.10 and TUN DNS 10.10.10.11)
            return tree + CidrNode(ipToLong("10.10.10.10"), 31)
        }
        const val ACTION_START = "com.ubour.vpn.START"
        const val ACTION_STOP = "com.ubour.vpn.STOP"
        const val ACTION_SWITCH_FASTEST_WARP = "com.ubour.vpn.SWITCH_FASTEST_WARP"
        const val ACTION_RECONNECT_WARP = "com.ubour.vpn.RECONNECT_WARP"
        const val EXTRA_AUTO_CONNECT_WARP = "extra_auto_connect_warp"
        const val EXTRA_MODE = "extra_mode"
        const val EXTRA_DNS = "extra_dns"
        const val EXTRA_OP_MODE = "extra_op_mode"
        const val EXTRA_ADBLOCK_ENABLED = "extra_adblock_enabled"
        const val DEFAULT_DNS = "8.8.8.8"

        val SECONDARY_DNS_MAP = mapOf(
            "8.8.8.8" to "8.8.4.4",
            "94.140.14.14" to "94.140.15.15",
            "9.9.9.9" to "149.112.112.112",
            "1.1.1.1" to "1.0.0.1"
        )

        internal fun isGlobalUnicastIpv6(address: InetAddress): Boolean {
            if (address !is Inet6Address) return false
            if (address.isLinkLocalAddress ||
                address.isLoopbackAddress ||
                address.isMulticastAddress ||
                address.isAnyLocalAddress ||
                address.isSiteLocalAddress
            ) {
                return false
            }
            val firstByte = address.address.firstOrNull()?.toInt()?.and(0xFF) ?: return false
            return (firstByte and 0xE0) == 0x20
        }

        internal fun hasUsableGlobalIpv6(
            addresses: Collection<InetAddress>,
            hasDefaultIpv6Route: Boolean
        ): Boolean {
            if (!hasDefaultIpv6Route) return false
            return addresses.any { isGlobalUnicastIpv6(it) }
        }

        internal fun shouldEnableTunIpv6(
            opMode: AppOperationMode,
            physicalHasIpv6: Boolean
        ): Boolean {
            return when (opMode) {
                AppOperationMode.WARP_AND_ADBLOCK -> false
                AppOperationMode.CUSTOM_VLESS -> true
                AppOperationMode.VPN_AND_ADBLOCK,
                AppOperationMode.ADBLOCK_ONLY,
                AppOperationMode.VPN_ONLY -> physicalHasIpv6
            }
        }
    }
}
