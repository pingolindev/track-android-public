/*
 * Copyright (c) 2026 Pingolin LLC
 * This file is part of Pingolin Track.
 *
 * Pingolin Track is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Pingolin Track is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with Pingolin Track. If not, see <https://www.gnu.org/licenses/>.
 */

package com.pingolin.track.util

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import androidx.core.content.pm.PackageInfoCompat

/**
 * Keeps a log of crashes on the phone, for the person using it.
 *
 * - Off until it is turned on in Settings.
 * - Nothing here sends a log anywhere: the Privacy Policy says it "is never sent to us". Someone who wants help
 *   shares one from Settings.
 * - A log holds the error with its stack trace, the phone's model, the Android version and the app's version.
 * - Logs go after 7 days, and at every sign-out.
 */
@Singleton
class CrashReporter @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val prefs: SharedPreferences,
) {
    companion object {
        private const val TAG = "CrashReporter"
        private const val PREF_CRASH_REPORTING_ENABLED = "crash_reporting_enabled"
        private const val CRASH_LOG_DIR = "crash_logs"
        private const val MAX_CRASH_LOGS = 10
        private const val CRASH_LOG_EXPIRY_DAYS = 7L

        // Singleton reference for the exception handler
        @Volatile
        private var instance: CrashReporter? = null
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val crashLogDir: File by lazy {
        File(context.filesDir, CRASH_LOG_DIR).apply {
            if (!exists()) mkdirs()
        }
    }

    private var originalHandler: Thread.UncaughtExceptionHandler? = null
    private var isInstalled = false

    /**
     * Defaults to false: crash reporting is strictly opt-in. A store that can't be opened now (the
     * Keystore down) reads as not opted in, never a crash: this runs at every start.
     */
    fun isEnabled(): Boolean {
        return runCatching { prefs.getBoolean(PREF_CRASH_REPORTING_ENABLED, false) }.getOrDefault(false)
    }

    /** Installs the crash handler on enable, restores the original on disable. */
    fun setEnabled(enabled: Boolean) {
        val wasEnabled = isEnabled()
        prefs.edit().putBoolean(PREF_CRASH_REPORTING_ENABLED, enabled).apply()

        if (enabled && !wasEnabled) {
            install()
            Log.i(TAG, "Local crash reporting enabled by user")
        } else if (!enabled && wasEnabled) {
            uninstall()
            Log.i(TAG, "Crash reporting disabled by user")
        }
    }

    /**
     * Initialize crash reporting based on user preference.
     * Call this from Application.onCreate().
     */
    fun initialize() {
        instance = this
        // `prefs` is the encrypted store (AppModule binds the only
        // SharedPreferences to SecurePrefs.open("tracks_secure_prefs")), and it
        // holds one value here that is no secret, the crash-reporting opt-in.
        // Re-pointing it at a plain file looks obvious and is not worth it:
        // measured, this read costs 0.3ms, and a new file reads as absent, which
        // would silently reset every existing user's opt-in.
        if (isEnabled()) {
            install()
            Log.i(TAG, "Crash reporting initialized (enabled)")
        } else {
            Log.i(TAG, "Crash reporting initialized (disabled - opt-in required)")
        }
        // Off the main thread: this walks the crash-log directory
        // twice and stats every file, and `crashLogDir` does a
        // mkdirs on first touch. Nothing is urgent (the logs expire
        // on age, not on promptness), and this class already owns
        // an IO scope.
        scope.launch { cleanupOldLogs() }
    }

    private fun install() {
        if (isInstalled) return

        originalHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(CrashHandler())
        isInstalled = true
    }

    /** Restores whatever handler was in place before [install]. */
    private fun uninstall() {
        if (!isInstalled) return

        originalHandler?.let {
            Thread.setDefaultUncaughtExceptionHandler(it)
        }
        originalHandler = null
        isInstalled = false
    }

    /** Newest first. */
    fun getCrashLogs(): List<CrashLogInfo> {
        return crashLogDir.listFiles()
            ?.filter { it.extension == "log" }
            ?.sortedByDescending { it.lastModified() }
            ?.map { file ->
                CrashLogInfo(
                    fileName = file.name,
                    timestamp = Date(file.lastModified()),
                    sizeBytes = file.length()
                )
            }
            ?: emptyList()
    }

    /** Null when the name escapes the crash-log directory, not only when it is missing. */
    fun readCrashLog(fileName: String): String? {
        val file = File(crashLogDir, fileName)
        return if (file.exists() && file.parentFile == crashLogDir) {
            file.readText()
        } else {
            null
        }
    }

    fun deleteCrashLog(fileName: String): Boolean {
        val file = File(crashLogDir, fileName)
        return if (file.exists() && file.parentFile == crashLogDir) {
            file.delete()
        } else {
            false
        }
    }

    fun deleteAllCrashLogs() {
        crashLogDir.listFiles()?.forEach { it.delete() }
        Log.i(TAG, "All crash logs deleted")
    }

    /** Enforces both caps: age (CRASH_LOG_EXPIRY_DAYS) and count (MAX_CRASH_LOGS). */
    private fun cleanupOldLogs() {
        val expiryTime = System.currentTimeMillis() - (CRASH_LOG_EXPIRY_DAYS * 24 * 60 * 60 * 1000)
        val files = crashLogDir.listFiles() ?: return

        var deletedCount = 0
        files.filter { it.lastModified() < expiryTime }
            .forEach {
                if (it.delete()) deletedCount++
            }

        val remainingFiles = crashLogDir.listFiles()
            ?.sortedByDescending { it.lastModified() }
            ?: return

        if (remainingFiles.size > MAX_CRASH_LOGS) {
            remainingFiles.drop(MAX_CRASH_LOGS).forEach {
                if (it.delete()) deletedCount++
            }
        }

        if (deletedCount > 0) {
            Log.i(TAG, "Cleaned up $deletedCount old crash logs")
        }
    }

    /**
     * Log an exception without crashing.
     * Useful for non-fatal errors that should be tracked.
     */
    fun logException(throwable: Throwable, context: String? = null) {
        if (!isEnabled()) return

        try {
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val fileName = "exception_${timestamp}.log"
            val file = File(crashLogDir, fileName)

            val logContent = buildLogContent(throwable, context, isCrash = false)
            file.writeText(logContent)
            Log.i(TAG, "Exception logged to $fileName")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to log exception", e)
        }
    }

    /**
     * The on-device log body: stack trace plus device/app info. Never add user
     * identifiers, account data or location here: this file is user-shareable.
     */
    private fun buildLogContent(throwable: Throwable, context: String?, isCrash: Boolean): String {
        val sw = StringWriter()
        val pw = PrintWriter(sw)
        throwable.printStackTrace(pw)
        val stackTrace = sw.toString()

        return buildString {
            appendLine("=".repeat(60))
            appendLine(if (isCrash) "CRASH REPORT" else "EXCEPTION REPORT")
            appendLine("=".repeat(60))
            appendLine()
            appendLine("Timestamp: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())}")
            appendLine()
            appendLine("--- Device Info ---")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("App Version: ${getAppVersion()}")
            appendLine()
            if (context != null) {
                appendLine("--- Context ---")
                appendLine(context)
                appendLine()
            }
            appendLine("--- Exception ---")
            appendLine("Type: ${throwable.javaClass.name}")
            appendLine("Message: ${throwable.message ?: "(no message)"}")
            appendLine()
            appendLine("--- Stack Trace ---")
            appendLine(stackTrace)
            appendLine()
            appendLine("=".repeat(60))
            appendLine("This log was generated locally and NOT sent to any server.")
            appendLine("You can share it manually for support if needed.")
            appendLine("=".repeat(60))
        }
    }

    private fun getAppVersion(): String {
        return try {
            val pInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            // PackageInfoCompat, not `pInfo.longVersionCode`: that
            // getter is API 28 against minSdk 26, so on Android
            // 8.0-8.1 it throws NoSuchMethodError, which the
            // `catch (e: Exception)` below can NOT catch, because
            // NoSuchMethodError is an Error, not an Exception. The
            // crash reporter would itself crash, on exactly the
            // devices whose crashes we most want reported.
            "${pInfo.versionName} (${PackageInfoCompat.getLongVersionCode(pInfo)})"
        } catch (e: Exception) {
            "unknown"
        }
    }

    /** Writes the crash to the phone's own log, then lets the app crash as it would have. */
    private inner class CrashHandler : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(thread: Thread, throwable: Throwable) {
            try {
                val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val fileName = "crash_${timestamp}.log"
                val file = File(crashLogDir, fileName)

                @Suppress("DEPRECATION") // threadId() requires API 34, we support API 26+
                val threadContext = "Thread: ${thread.name} (id=${thread.id})"
                val logContent = buildLogContent(throwable, threadContext, isCrash = true)
                file.writeText(logContent)
                Log.e(TAG, "Crash logged to $fileName")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to log crash", e)
            }

            // Always call the original handler to allow normal crash behavior
            originalHandler?.uncaughtException(thread, throwable)
        }
    }

    data class CrashLogInfo(
        val fileName: String,
        val timestamp: Date,
        val sizeBytes: Long
    ) {
        val isCrash: Boolean get() = fileName.startsWith("crash_")
        val isException: Boolean get() = fileName.startsWith("exception_")

        fun getFormattedTimestamp(): String {
            return SimpleDateFormat("MMM dd, yyyy HH:mm", Locale.getDefault()).format(timestamp)
        }

        fun getFormattedSize(): String {
            return when {
                sizeBytes < 1024 -> "$sizeBytes B"
                sizeBytes < 1024 * 1024 -> "${sizeBytes / 1024} KB"
                else -> "${sizeBytes / (1024 * 1024)} MB"
            }
        }
    }
}
