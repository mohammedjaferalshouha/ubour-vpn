package com.ubour.vpn.core

import android.content.Context
import android.os.Build
import android.util.Log
import com.ubour.vpn.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object DiagnosticLogManager {
    private const val TAG = "DiagnosticLog"
    private const val MAX_MEMORY_LINES = 1500
    private const val MAX_MEMORY_CHARS = 256 * 1024
    private const val MAX_FILE_BYTES = 256 * 1024L
    private const val MAX_CORE_TAIL_LINES = 40

    private val lock = Any()
    private val lineBuffer = ArrayDeque<String>(MAX_MEMORY_LINES)
    private var totalChars = 0
    private val recentCoreTail = ArrayDeque<String>(MAX_CORE_TAIL_LINES)

    private var logDir: File? = null
    private var currentLogFile: File? = null
    private var previousLogFile: File? = null
    private var initialized = false
    private var crashHandlerInstalled = false
    private var lastRepeatedCoreKey: String? = null
    private var lastRepeatedCoreMs: Long = 0L
    private var suppressedCoreDuplicates: Int = 0

    private val ansiEscapeRegex = Regex("\u001B\\[[;\\d]*[A-Za-z]")
    private val singboxPrefixRegex = Regex("""^(ERROR|WARN|INFO|DEBUG)\[\d+\]\s*""")

    private val timeFormat = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    }

    private val fileNameFormat = ThreadLocal.withInitial {
        SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
    }

    fun init(context: Context) {
        val appContext = context.applicationContext ?: context
        synchronized(lock) {
            if (!initialized) {
                val dir = File(appContext.filesDir, "logs")
                if (!dir.exists()) {
                    dir.mkdirs()
                }
                logDir = dir
                currentLogFile = File(dir, "ubour_diagnostics.log")
                previousLogFile = File(dir, "ubour_diagnostics.prev.log")
                loadExistingFileTailLocked()
                initialized = true
                appendLocked(
                    "I",
                    TAG,
                    "Session started: Ubour Android v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), SDK=${Build.VERSION.SDK_INT}, Model=${Build.MANUFACTURER} ${Build.MODEL}"
                )
            }
        }
        installCrashHandler()
    }

    private fun installCrashHandler() {
        synchronized(lock) {
            if (crashHandlerInstalled) return
            val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                try {
                    e(
                        "UncaughtException",
                        "Fatal crash on thread '${thread.name}'",
                        throwable
                    )
                } catch (_: Exception) {
                } finally {
                    defaultHandler?.uncaughtException(thread, throwable)
                }
            }
            crashHandlerInstalled = true
        }
    }

    fun i(tag: String, message: String) {
        safeLog(Log.INFO, tag, message, null)
        synchronized(lock) {
            appendLocked("I", tag, message)
        }
    }

    fun w(tag: String, message: String, throwable: Throwable? = null) {
        safeLog(Log.WARN, tag, message, throwable)
        val fullMessage = if (throwable != null) {
            "$message\n${Log.getStackTraceString(throwable).trimEnd()}"
        } else {
            message
        }
        synchronized(lock) {
            appendLocked("W", tag, fullMessage)
        }
    }

    fun e(tag: String, message: String, throwable: Throwable? = null) {
        safeLog(Log.ERROR, tag, message, throwable)
        val fullMessage = if (throwable != null) {
            "$message\n${Log.getStackTraceString(throwable).trimEnd()}"
        } else {
            message
        }
        synchronized(lock) {
            appendLocked("E", tag, fullMessage)
        }
    }

    fun appendCoreLine(rawLine: String) {
        val cleaned = stripAnsiCodes(rawLine).trim()
        if (cleaned.isEmpty()) return
        safeLog(Log.WARN, "SingboxCore", cleaned, null)
        val normalizedKey = cleaned.replace(singboxPrefixRegex, "")
        val now = System.currentTimeMillis()
        synchronized(lock) {
            if (normalizedKey == lastRepeatedCoreKey && (now - lastRepeatedCoreMs) < 3000L) {
                suppressedCoreDuplicates++
                return
            }
            if (suppressedCoreDuplicates > 0) {
                val summary = "(suppressed $suppressedCoreDuplicates duplicate core error lines)"
                appendLocked("C", "SingboxCore", summary)
                suppressedCoreDuplicates = 0
            }
            lastRepeatedCoreKey = normalizedKey
            lastRepeatedCoreMs = now
            while (recentCoreTail.size >= MAX_CORE_TAIL_LINES) {
                recentCoreTail.removeFirst()
            }
            recentCoreTail.addLast(cleaned)
            appendLocked("C", "SingboxCore", cleaned)
        }
    }

    internal fun stripAnsiCodes(text: String): String {
        return ansiEscapeRegex.replace(text, "")
    }

    fun getRecentCoreTail(): List<String> {
        synchronized(lock) {
            return recentCoreTail.toList()
        }
    }

    fun clearRecentCoreTail() {
        synchronized(lock) {
            recentCoreTail.clear()
        }
    }

    fun getFormattedLogs(): String {
        synchronized(lock) {
            if (lineBuffer.isEmpty()) return ""
            return lineBuffer.joinToString("\n")
        }
    }

    fun getLineCount(): Int {
        synchronized(lock) {
            return lineBuffer.size
        }
    }

    fun buildExportText(context: Context? = null): String {
        val header = buildString {
            appendLine("=== Ubour VPN Android Diagnostic Log ===")
            appendLine("Generated: ${timeFormat.get()?.format(Date())}")
            appendLine("Version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, SDK ${Build.VERSION.SDK_INT})")
            appendLine("Mode: ${VpnStateManager.currentMode.value.name}")
            appendLine("State: ${VpnStateManager.state.value.name}")
            val warpEp = VpnStateManager.activeWarpEndpoint.value
            if (!warpEp.isNullOrBlank()) {
                appendLine("WARP Endpoint: $warpEp (${VpnStateManager.activeWarpLatencyMs.value}ms, ${VpnStateManager.activeWarpLocation.value.orEmpty()})")
            }
            if (context != null) {
                val prefs = context.getSharedPreferences("ubour_settings", Context.MODE_PRIVATE)
                val dns = prefs.getString("selected_dns", "8.8.8.8")
                val adBlock = prefs.getBoolean("adblock_enabled", true)
                appendLine("Selected DNS: $dns | AdBlock: $adBlock")
            }
            appendLine("========================================")
        }
        val body = getFormattedLogs()
        return if (body.isBlank()) "$header\n(No log entries recorded yet)" else "$header\n$body\n"
    }

    fun suggestedExportFileName(): String {
        val stamp = fileNameFormat.get()?.format(Date()) ?: System.currentTimeMillis().toString()
        return "Ubour_Android_Debug_$stamp.txt"
    }

    fun prepareShareFile(context: Context): File? {
        return try {
            val dir = synchronized(lock) {
                logDir ?: File(context.applicationContext.filesDir, "logs").also {
                    if (!it.exists()) it.mkdirs()
                    logDir = it
                }
            }
            dir.listFiles { f -> f.name.startsWith("Ubour_Android_Debug_") && f.name.endsWith(".txt") }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(2)
                ?.forEach { it.delete() }
            val outFile = File(dir, suggestedExportFileName())
            outFile.writeText(buildExportText(context))
            outFile
        } catch (ex: Exception) {
            e(TAG, "Failed to prepare share log file: ${ex.message}", ex)
            null
        }
    }

    fun clearLogs() {
        synchronized(lock) {
            lineBuffer.clear()
            totalChars = 0
            recentCoreTail.clear()
            lastRepeatedCoreKey = null
            lastRepeatedCoreMs = 0L
            suppressedCoreDuplicates = 0
            try {
                currentLogFile?.writeText("")
                previousLogFile?.delete()
            } catch (_: Exception) {
            }
            appendLocked("I", TAG, "Diagnostic log cleared")
        }
    }

    internal fun sanitizeSensitiveText(text: String): String {
        return text
            .replace(Regex("""("private_key"\s*:\s*")[^"]*(")"""), "$1[REDACTED]$2")
            .replace(Regex("""(token|access_token|secret)=([^\s&]+)""", RegexOption.IGNORE_CASE), "$1=[REDACTED]")
    }

    private fun appendLocked(level: String, tag: String, message: String) {
        val stamp = timeFormat.get()?.format(Date()) ?: ""
        val sanitized = sanitizeSensitiveText(message)
        val entry = "[$stamp] [$level/$tag] $sanitized"
        addToBufferLocked(entry)
        try {
            val curFile = currentLogFile ?: return
            if (curFile.exists() && curFile.length() > MAX_FILE_BYTES) {
                val prev = previousLogFile
                if (prev != null) {
                    if (prev.exists()) prev.delete()
                    curFile.renameTo(prev)
                } else {
                    curFile.writeText("")
                }
            }
            curFile.appendText(entry + "\n")
        } catch (_: Exception) {
        }
    }

    private fun addToBufferLocked(entry: String) {
        lineBuffer.addLast(entry)
        totalChars += entry.length + 1
        while (lineBuffer.size > MAX_MEMORY_LINES || totalChars > MAX_MEMORY_CHARS) {
            if (lineBuffer.isEmpty()) break
            val removed = lineBuffer.removeFirst()
            totalChars -= (removed.length + 1)
        }
        if (totalChars < 0) totalChars = 0
    }

    private fun loadExistingFileTailLocked() {
        try {
            val files = listOfNotNull(previousLogFile, currentLogFile).filter { it.exists() && it.isFile }
            for (file in files) {
                file.bufferedReader().useLines { seq ->
                    seq.forEach { line ->
                        if (line.isNotBlank()) {
                            addToBufferLocked(line)
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun safeLog(priority: Int, tag: String, message: String, throwable: Throwable?) {
        try {
            when (priority) {
                Log.ERROR -> if (throwable != null) Log.e(tag, message, throwable) else Log.e(tag, message)
                Log.WARN -> if (throwable != null) Log.w(tag, message, throwable) else Log.w(tag, message)
                else -> Log.i(tag, message)
            }
        } catch (_: Throwable) {
        }
    }
}
