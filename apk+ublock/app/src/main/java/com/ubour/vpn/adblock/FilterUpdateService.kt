package com.ubour.vpn.adblock

import android.content.Context
import com.ubour.vpn.core.DiagnosticLogManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

object FilterUpdateService {
    private const val TAG = "FilterUpdateService"
    private const val PREFS_NAME = "ubour_settings"
    private const val KEY_FILTER_CACHE_SCHEMA = "filter_cache_schema_version"

    private val backgroundScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val updateMutex = Mutex()

    // Official DNS-only blocklists (no browser HTTP/cosmetic filters or overly aggressive PRO++ lists)
    private val FILTER_URLS = listOf(
        "https://adguardteam.github.io/HostlistsRegistry/assets/filter_1.txt", // 1. AdGuard DNS Filter
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/multi.txt", // 2. HaGeZi Multi Normal DNS Blocklist
        "https://big.oisd.nl", // 3. OISD Big DNS Blocklist
        "https://adguardteam.github.io/HostlistsRegistry/assets/filter_3.txt", // 4. Peter Lowe's Ad & Tracking Server List
        "https://adguardteam.github.io/HostlistsRegistry/assets/filter_4.txt", // 5. Dan Pollock's Hosts List
        "https://adguardteam.github.io/HostlistsRegistry/assets/filter_8.txt", // 6. NoCoin Filter List
        "https://o0.pages.dev/Lite/adblock.txt", // 7. 1Hosts Lite Blocklist
        "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts", // 8. Steven Black Unified Hosts
        "https://raw.githubusercontent.com/DandelionSprout/adfilt/master/GameConsoleAdblockList.txt", // 9. Game Console & Smart TV Ads
        "https://adguardteam.github.io/HostlistsRegistry/assets/filter_11.txt" // 10. URLHaus Malicious Domains Filter
    )

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    data class UpdateResult(
        val success: Boolean,
        val rulesCount: Int = 0,
        val message: String = ""
    )

    fun triggerBackgroundUpdateIfNeeded(context: Context) {
        val appContext = context.applicationContext
        backgroundScope.launch {
            AdBlockEngine.initialize(appContext)
            if (isUpdateNeeded(appContext)) {
                updateFiltersOnline(appContext)
            }
        }
    }

    suspend fun updateFiltersOnline(context: Context): UpdateResult = withContext(Dispatchers.IO) {
        updateMutex.withLock {
            val appContext = context.applicationContext
            val targetFile = File(appContext.filesDir, "filters_cached.txt")
            val tempFile = File(appContext.filesDir, "filters_cached.tmp")
            var totalLoaded = 0

            try {
                tempFile.bufferedWriter().use { writer ->
                    for (url in FILTER_URLS) {
                        try {
                            DiagnosticLogManager.i(TAG, "Fetching rules from: $url")
                            val request = Request.Builder()
                                .url(url)
                                .header("User-Agent", "Ubour-AdBlock/2.0")
                                .build()

                            httpClient.newCall(request).execute().use { response ->
                                if (response.isSuccessful) {
                                    response.body?.byteStream()?.bufferedReader()?.use { reader ->
                                        var line: String?
                                        var count = 0
                                        while (reader.readLine().also { line = it } != null) {
                                            val trimmed = line?.trim() ?: continue
                                            if (trimmed.isNotBlank() && !trimmed.startsWith("!") && !trimmed.startsWith("#")) {
                                                writer.write(trimmed)
                                                writer.newLine()
                                                count++
                                            }
                                        }
                                        totalLoaded += count
                                        DiagnosticLogManager.i(TAG, "Fetched $count rules from $url")
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            DiagnosticLogManager.w(TAG, "Failed to download from $url: ${e.message}")
                        }
                    }
                }

                if (totalLoaded > 0) {
                    if (targetFile.exists()) targetFile.delete()
                    tempFile.renameTo(targetFile)
                    DiagnosticLogManager.i(TAG, "Total combined rules written to cache: $totalLoaded")

                    val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    prefs.edit()
                        .putLong("last_rules_update", System.currentTimeMillis())
                        .putInt(KEY_FILTER_CACHE_SCHEMA, AdBlockEngine.FILTER_CACHE_SCHEMA_VERSION)
                        .apply()

                    // Reload rules into memory
                    AdBlockEngine.reloadFromStorage(appContext)

                    return@withLock UpdateResult(
                        success = true,
                        rulesCount = AdBlockEngine.totalRules,
                        message = "تم تحديث وتفعيل الحماية القصوى بنجاح (${AdBlockEngine.totalRules} نطاق وقاعدة)"
                    )
                } else {
                    tempFile.delete()
                }
            } catch (e: Exception) {
                DiagnosticLogManager.e(TAG, "Error updating filters online", e)
                tempFile.delete()
            }

            UpdateResult(
                success = false,
                rulesCount = AdBlockEngine.totalRules,
                message = "تعذر الاتصال، تم استخدام القواعد المخزنة مسبقاً"
            )
        }
    }

    fun isUpdateNeeded(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedSchema = prefs.getInt(KEY_FILTER_CACHE_SCHEMA, 0)
        if (savedSchema < AdBlockEngine.FILTER_CACHE_SCHEMA_VERSION) {
            return true
        }
        val lastUpdate = prefs.getLong("last_rules_update", 0L)
        val twentyFourHours = 24 * 60 * 60 * 1000L
        return (System.currentTimeMillis() - lastUpdate) > twentyFourHours
    }
}
