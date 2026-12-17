package com.ubour.vpn.adblock

import android.content.Context
import android.util.Log
import com.ubour.vpn.core.DiagnosticLogManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.util.Arrays
import java.util.concurrent.atomic.AtomicLong

object AdBlockEngine {
    private const val TAG = "AdBlockEngine"

    // 64-bit FNV-1a Hash Constants
    private const val FNV_OFFSET_BASIS = -3750763034362895579L // 0xcbf29ce484222325L
    private const val FNV_PRIME = 1099511628211L // 0x100000001b3L

    // Flat sorted primitive LongArray storing 64-bit domain hashes (~17MB for 2.2M rules!)
    @Volatile
    private var blockedHashes: LongArray = LongArray(0)

    @Volatile
    private var whiteListHashes: LongArray = LongArray(0)

    @Volatile
    private var dohHashes: LongArray = LongArray(0)

    // Built-in DoH providers to prevent Chrome and browsers from bypassing local DNS
    private val dohEndpoints = listOf(
        "dns.google",
        "dns.google.com",
        "cloudflare-dns.com",
        "mozilla.cloudflare-dns.com",
        "dns.quad9.net",
        "doh.opendns.com",
        "dns.nextdns.io",
        "doh.cleanbrowsing.org",
        "dns.alidns.com",
        "doh.pub",
        "sm2.doh.pub"
    )

    private val _totalQueries = AtomicLong(0)
    private val _blockedAds = AtomicLong(0)
    private val _blockedTrackers = AtomicLong(0)

    val totalQueries: Long get() = _totalQueries.get()
    val blockedAds: Long get() = _blockedAds.get()
    val blockedTrackers: Long get() = _blockedTrackers.get()
    val totalRules: Int get() = blockedHashes.size

    @Volatile
    var isAdBlockActive = false

    @Volatile
    var isInitialized = false
        private set

    @Volatile
    var onRulesReloaded: (() -> Unit)? = null

    private const val PREFS_NAME = "ubour_settings"
    private const val KEY_FILTER_CACHE_SCHEMA = "filter_cache_schema_version"
    const val FILTER_CACHE_SCHEMA_VERSION = 2

    // Exact-match protection for core platforms, social/messaging/calls, and AI/voice APIs.
    // Specific ad/tracker subdomains (e.g. an.facebook.com, ads.youtube.com, adservice.google.com) remain blocked.
    private val protectedCoreDomains = setOf(
        "facebook.com", "www.facebook.com", "m.facebook.com", "web.facebook.com",
        "graph.facebook.com", "b-graph.facebook.com", "z-m-graph.facebook.com",
        "edge-mqtt.facebook.com", "mqtt-mini.facebook.com", "edge-chat.facebook.com",
        "call.facebook.com", "rupload.facebook.com", "gateway.facebook.com",
        "shortwave.facebook.com", "meta-ai-realtime.facebook.com", "genai-kepler-realtime.facebook.com",
        "genai-graph.facebook.com", "hatch-api.facebook.com", "api2.facebook.com",
        "star.c10r.facebook.com", "star-mini.c10r.facebook.com",
        "fb.com", "fbcdn.net", "xy.fbcdn.net", "xz.fbcdn.net", "snr.fbcdn.net",
        "fbsbx.com", "update.fbsbx.com", "meta.com", "meta.ai",
        "graph.meta.ai", "api.meta.ai", "agent.meta.ai", "hatch-api.meta.ai", "rupload.meta.ai",
        "messenger.com", "www.messenger.com", "edge-chat.messenger.com",
        "instagram.com", "www.instagram.com", "i.instagram.com",
        "graph.instagram.com", "graph-fallback.instagram.com", "genai-graph.instagram.com",
        "edge-chat.instagram.com", "cdninstagram.com",
        "whatsapp.com", "www.whatsapp.com", "web.whatsapp.com", "whatsapp.net",
        "g.whatsapp.net", "dit.whatsapp.net", "v.whatsapp.net", "mmg.whatsapp.net", "static.whatsapp.net",
        "telegram.org", "api.telegram.org", "t.me",
        "openai.com", "api.openai.com", "bzr.openai.com", "bzrcdn.openai.com",
        "chatgpt.com", "ws.chatgpt.com", "realtime.chatgpt.com", "ab.chatgpt.com",
        "oaistatic.com", "oaiusercontent.com",
        "anthropic.com", "claude.ai", "api.anthropic.com",
        "google.com", "www.google.com", "play.google.com", "googleapis.com",
        "gstatic.com", "googleusercontent.com", "speech.googleapis.com",
        "storage.googleapis.com", "firebase.googleapis.com", "fcm.googleapis.com",
        "notifications.googleapis.com", "generativelanguage.googleapis.com", "gemini.google.com",
        "youtube.com", "www.youtube.com", "m.youtube.com", "youtu.be", "googlevideo.com",
        "reddit.com", "www.reddit.com", "grok.com", "perplexity.ai", "deepseek.com", "deepseek.app",
        "zoom.us", "amazon.com", "www.amazon.com", "netflix.com", "www.netflix.com",
        "spotify.com", "open.spotify.com", "apple.com", "www.apple.com", "apps.apple.com", "icloud.com",
        "microsoft.com", "www.microsoft.com", "bing.com", "dropbox.com", "paypal.com", "duckduckgo.com",
        "github.com", "github.io", "githubusercontent.com", "cloudflare.com", "www.cloudflare.com",
        "wikipedia.org", "manus.im", "api.manus.im", "minimax.io", "api.minimax.io",
        "livekit.cloud", "livekit.io", "agora.io", "twilio.com"
    )

    init {
        val dohList = dohEndpoints.map { hashDomain(it) }.sorted().toLongArray()
        dohHashes = dohList
    }

    private fun isLocalOrInvalidDomain(domain: String): Boolean {
        if (domain.length < 3 || !domain.contains('.')) return true
        if (domain.endsWith(".local") ||
            domain.endsWith(".lan") ||
            domain.endsWith(".arpa") ||
            domain.endsWith(".internal") ||
            domain.endsWith(".localhost") ||
            domain == "localhost" ||
            domain == "broadcasthost"
        ) {
            return true
        }
        if (domain.startsWith('.') || domain.endsWith('.') || domain.startsWith('-') || domain.endsWith('-')) {
            return true
        }
        for (i in 0 until domain.length) {
            val c = domain[i]
            val ok = (c in 'a'..'z') || (c in '0'..'9') || c == '.' || c == '-'
            if (!ok) return true
        }
        return false
    }

    /**
     * Computes 64-bit FNV-1a hash of a lowercase domain string with zero allocations.
     */
    fun hashDomain(domain: String): Long {
        var hash = FNV_OFFSET_BASIS
        for (i in 0 until domain.length) {
            val c = domain[i].code.toLong()
            hash = hash xor c
            hash = hash * FNV_PRIME
        }
        return hash
    }

    fun loadRulesForTesting(rules: List<String> = emptyList()) {
        val blockedList = ArrayList<Long>(rules.size + dohEndpoints.size)
        val whiteList = ArrayList<Long>()

        for (d in dohEndpoints) {
            blockedList.add(hashDomain(d))
        }

        for (r in rules) {
            parseRule(r, blockedList, whiteList)
        }

        blockedHashes = prepareSortedArray(blockedList)
        whiteListHashes = prepareSortedArray(whiteList)
        isInitialized = true
        isAdBlockActive = true
    }

    suspend fun initialize(context: Context) = withContext(Dispatchers.IO) {
        if (isInitialized && blockedHashes.isNotEmpty()) return@withContext
        reloadFromStorage(context)
    }

    suspend fun reloadFromStorage(context: Context) = withContext(Dispatchers.IO) {
        try {
            val blockedList = ArrayList<Long>(500_000)
            val whiteList = ArrayList<Long>(10_000)

            // 1. Add DoH endpoints
            for (d in dohEndpoints) {
                blockedList.add(hashDomain(d))
            }

            // 2. Discard stale legacy cache generated by older filter schemas
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val cachedFile = File(context.filesDir, "filters_cached.txt")
            val savedSchema = prefs.getInt(KEY_FILTER_CACHE_SCHEMA, 0)
            if (cachedFile.exists() && savedSchema < FILTER_CACHE_SCHEMA_VERSION) {
                DiagnosticLogManager.i(TAG, "Discarding stale filters_cached.txt (schema=$savedSchema < $FILTER_CACHE_SCHEMA_VERSION)")
                cachedFile.delete()
                prefs.edit().remove("last_rules_update").apply()
            }

            // 3. Check if valid cached update exists in internal storage
            val inputStream: InputStream = if (cachedFile.exists() && cachedFile.length() > 0) {
                DiagnosticLogManager.i(TAG, "Loading rules from cached storage (${cachedFile.length()} bytes)...")
                cachedFile.inputStream()
            } else {
                DiagnosticLogManager.i(TAG, "Loading baseline rules from assets...")
                context.assets.open("filters/adblock_rules.txt")
            }

            val reader = BufferedReader(InputStreamReader(inputStream), 65536)
            var line: String?
            var count = 0
            while (reader.readLine().also { line = it } != null) {
                val trimmed = line?.trim() ?: continue
                if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!") || trimmed.startsWith("[")) {
                    continue
                }
                parseRule(trimmed, blockedList, whiteList)
                count++
            }
            reader.close()

            blockedHashes = prepareSortedArray(blockedList)
            whiteListHashes = prepareSortedArray(whiteList)
            isInitialized = true
            onRulesReloaded?.invoke()
            DiagnosticLogManager.i(TAG, "Successfully loaded $count rules into AdBlock Engine (Total unique domains: ${blockedHashes.size})")
        } catch (e: Exception) {
            DiagnosticLogManager.e(TAG, "Error initializing AdBlock Engine", e)
        }
    }

    private fun parseRule(rule: String, blockedList: ArrayList<Long>, whiteList: ArrayList<Long>) {
        var cleanRule = rule.trim()
        if (cleanRule.isEmpty() || cleanRule.startsWith("#") || cleanRule.startsWith("!") || cleanRule.startsWith("[")) {
            return
        }

        // Ignore cosmetic / element-hiding rules
        if (cleanRule.contains("##") || cleanRule.contains("#@#") || cleanRule.contains("#?#") ||
            cleanRule.contains("#$#") || cleanRule.contains("$$")
        ) {
            return
        }

        // Skip HTTP/browser-specific rules with $ options (e.g. $third-party, $removeparam, $csp, $badfilter)
        // because stripping them turns URL/content rules into full DNS domain blocks.
        val dollarIdx = cleanRule.indexOf('$')
        if (dollarIdx != -1) {
            val options = cleanRule.substring(dollarIdx + 1).trim()
            if (!options.equals("important", ignoreCase = true)) {
                return
            }
            cleanRule = cleanRule.substring(0, dollarIdx).trim()
            if (cleanRule.isEmpty()) return
        }

        // 1. Whitelist rule: @@||domain^
        if (cleanRule.startsWith("@@")) {
            val rawDomain = cleanRule.removePrefix("@@||").removePrefix("@@").removeSuffix("^").trim().trim('.').lowercase()
            if (!isLocalOrInvalidDomain(rawDomain)) {
                whiteList.add(hashDomain(rawDomain))
            }
            return
        }

        // 2. uBlock / AdGuard domain syntax: ||domain.com^
        if (cleanRule.startsWith("||")) {
            val rawDomain = cleanRule.removePrefix("||").removeSuffix("^").trim().trim('.').lowercase()
            if (!isLocalOrInvalidDomain(rawDomain) && !protectedCoreDomains.contains(rawDomain)) {
                blockedList.add(hashDomain(rawDomain))
            }
            return
        }

        // 3. Hosts format: 0.0.0.0 domain.com or 127.0.0.1 domain.com
        if (cleanRule.startsWith("0.0.0.0 ") || cleanRule.startsWith("127.0.0.1 ")) {
            val parts = cleanRule.split(Regex("\\s+"))
            if (parts.size >= 2) {
                val rawDomain = parts[1].substringBefore('#').trim().trim('.').lowercase()
                if (!isLocalOrInvalidDomain(rawDomain) && !protectedCoreDomains.contains(rawDomain)) {
                    blockedList.add(hashDomain(rawDomain))
                }
            }
            return
        }

        // 4. Plain domain
        val rawDomain = cleanRule.removeSuffix("^").trim().trim('.').lowercase()
        if (!isLocalOrInvalidDomain(rawDomain) && !protectedCoreDomains.contains(rawDomain)) {
            blockedList.add(hashDomain(rawDomain))
        }
    }

    private fun prepareSortedArray(list: ArrayList<Long>): LongArray {
        if (list.isEmpty()) return LongArray(0)
        val arr = list.toLongArray()
        Arrays.sort(arr)
        
        // Deduplicate in-place
        var uniqueCount = 1
        for (i in 1 until arr.size) {
            if (arr[i] != arr[i - 1]) {
                arr[uniqueCount++] = arr[i]
            }
        }
        return arr.copyOf(uniqueCount)
    }

    private fun isDomainInSortedHashes(domain: String, sortedHashes: LongArray): Boolean {
        if (sortedHashes.isEmpty()) return false
        if (Arrays.binarySearch(sortedHashes, hashDomain(domain)) >= 0) {
            return true
        }
        var current = domain
        while (current.contains(".")) {
            val dotIndex = current.indexOf('.')
            if (dotIndex == -1 || dotIndex == current.length - 1) break
            current = current.substring(dotIndex + 1)
            if (Arrays.binarySearch(sortedHashes, hashDomain(current)) >= 0) {
                return true
            }
        }
        return false
    }

    /**
     * Checks if a domain is blocked by uBlock/AdGuard filter rules.
     * Supports exact match and subdomain hierarchical matching in O(log N) nanosecond time.
     */
    fun isDomainBlocked(rawDomain: String): Boolean {
        if (!isAdBlockActive) return false
        _totalQueries.incrementAndGet()
        val domain = rawDomain.trim().lowercase().removeSuffix(".")
        if (domain.isEmpty() || isLocalOrInvalidDomain(domain)) return false

        // Exact-match protection for core platforms, messaging/calls, and AI/voice APIs
        if (protectedCoreDomains.contains(domain)) {
            return false
        }

        val localBlocked = blockedHashes
        val localWhiteList = whiteListHashes

        // Check Whitelist hierarchically (exact domain + parent domains)
        if (isDomainInSortedHashes(domain, localWhiteList)) {
            return false
        }

        // Essential service domains and user content (Avatars, Profile images, CDN streams)
        if (domain.contains("googleusercontent.com") || 
            domain.contains("gstatic.com") || 
            domain.contains("ggpht.com") || 
            domain.contains("ytimg.com") ||
            domain.contains("tiktokcdn.com") ||
            domain.contains("byteoversea.com") ||
            domain.contains("ibytedtos.com")) {
            return false
        }

        if (localBlocked.isEmpty()) return false

        if (isDomainInSortedHashes(domain, localBlocked)) {
            recordBlock(domain)
            return true
        }

        return false
    }

    private fun recordBlock(domain: String) {
        if (domain.contains("track") || domain.contains("analytics") || domain.contains("metric") || domain.contains("telemetry") || domain.contains("adjust") || domain.contains("appsflyer")) {
            _blockedTrackers.incrementAndGet()
        } else {
            _blockedAds.incrementAndGet()
        }
    }

    @JvmStatic
    fun checkDomainFromNative(rawDomain: String): Int {
        if (!isAdBlockActive) return 0
        val domain = rawDomain.trim().lowercase().removeSuffix(".")
        if (domain.isEmpty()) return 0
        val isBlocked = isDomainBlocked(domain)
        if (isBlocked) {
            val isTracker = domain.contains("track") || domain.contains("analytics") || domain.contains("metric") || domain.contains("telemetry") || domain.contains("adjust") || domain.contains("appsflyer")
            val res = if (isTracker) 2 else 1
            Log.i(TAG, "🚫 Blocked from native: $domain (type=$res, blockedAds=$_blockedAds, blockedTrackers=$_blockedTrackers)")
            return res
        }
        return 0
    }

    fun resetStats() {
        _totalQueries.set(0)
        _blockedAds.set(0)
        _blockedTrackers.set(0)
    }
}
