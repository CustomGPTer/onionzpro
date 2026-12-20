// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Keeps the last crash of Onionz Pro on the phone so it can be copied by the user.
 * Nothing is sent anywhere. The record is deleted once it has been shown and dismissed.
 */
internal object CrashLog {
    private const val FILE = "last-crash.txt"
    private const val SEEN = "crashSeenAt"
    private const val MAX = 48_000

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val text = buildString {
                    appendLine(header(app))
                    appendLine("Thread: ${thread.name}")
                    append(android.util.Log.getStackTraceString(error))
                }
                write(app, text.take(MAX))
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** The saved Java crash, or Android's own record of a native crash or kill since the last one shown. */
    fun pending(context: Context): String? {
        val saved = runCatching {
            val file = AtomicFile(File(context.noBackupFilesDir, FILE))
            if (file.baseFile.exists()) file.readFully().toString(Charsets.UTF_8) else null
        }.getOrNull()
        if (!saved.isNullOrBlank()) return saved
        return runCatching { systemRecord(context) }.getOrNull()
    }

    fun clear(context: Context) {
        runCatching { AtomicFile(File(context.noBackupFilesDir, FILE)).delete() }
        val prefs = context.getSharedPreferences("interface", Context.MODE_PRIVATE)
        prefs.edit().putLong(SEEN, System.currentTimeMillis()).apply()
    }

    private fun systemRecord(context: Context): String? {
        val prefs = context.getSharedPreferences("interface", Context.MODE_PRIVATE)
        val seen = prefs.getLong(SEEN, 0L)
        val manager = context.getSystemService(ActivityManager::class.java)
        val exits = manager.getHistoricalProcessExitReasons(context.packageName, 0, 10)
        val crash = exits.firstOrNull {
            it.timestamp > seen && it.reason in setOf(ApplicationExitInfo.REASON_CRASH,
                ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR)
        } ?: return null
        val kind = when (crash.reason) {
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "Native crash"
            ApplicationExitInfo.REASON_ANR -> "Not responding"
            else -> "Crash"
        }
        return buildString {
            appendLine(header(context))
            appendLine("$kind at ${stamp(crash.timestamp)}")
            appendLine("Process: ${crash.processName}")
            appendLine("Status: ${crash.status}")
            crash.description?.let { appendLine("Detail: $it") }
            if (crash.reason == ApplicationExitInfo.REASON_ANR) {
                crash.traceInputStream?.use { appendLine(it.readBytes().toString(Charsets.UTF_8).take(MAX)) }
            }
        }.take(MAX)
    }

    private fun header(context: Context): String {
        val version = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).let { "${it.versionName} (${it.longVersionCode})" }
        }.getOrDefault("?")
        return "Onionz Pro $version · Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}) · " +
            "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · ${stamp(System.currentTimeMillis())}"
    }

    private fun stamp(time: Long) = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.UK).format(Date(time))

    private fun write(context: Context, text: String) {
        val file = AtomicFile(File(context.noBackupFilesDir, FILE))
        val out = file.startWrite()
        try {
            out.write(text.toByteArray(Charsets.UTF_8))
            out.fd.sync()
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
        }
    }
}
