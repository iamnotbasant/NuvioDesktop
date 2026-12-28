package com.nuvio.app.core.activity

import com.nuvio.app.core.build.AppVersionConfig
import com.nuvio.app.features.settings.SettingsBackup
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Desktop file sink for [ActivityLog]: appends every entry to
 * Documents/Nuvio Enhanced/activity-log.txt so the user can open, copy, or
 * send the log without digging through app data. Rotates at ~2 MB.
 */
internal object ActivityLogFile {
    private const val MAX_LOG_BYTES = 2L * 1024L * 1024L
    private const val SESSION_BANNER_PREFIX = "=== NEW SESSION:"
    private val lock = Any()

    val logFile: File by lazy {
        val documents = File(System.getProperty("user.home").orEmpty(), "Documents")
        File(documents, "Nuvio Enhanced/activity-log.txt")
    }

    fun install() {
        ActivityLog.sink = { line -> append(line) }
        ActivityLog.clearSink = {
            synchronized(lock) {
                runCatching { logFile.writeText("") }
            }
        }
        ActivityLog.fullTextHook = {
            // Copy only the latest session, so whoever reads the log (the
            // user or another AI) never acts on an old session's entries.
            runCatching {
                val text = logFile.takeIf { it.exists() }?.readText().orEmpty()
                val sessionStart = text.lastIndexOf(SESSION_BANNER_PREFIX)
                (if (sessionStart >= 0) text.substring(sessionStart) else text)
                    .takeIf { it.isNotBlank() }
            }.getOrNull()
        }
        val backupFile = File(logFile.parentFile, "settings-backup.json")
        SettingsBackup.writeHook = { content ->
            runCatching {
                backupFile.parentFile?.mkdirs()
                backupFile.writeText(content)
                true
            }.getOrDefault(false)
        }
        SettingsBackup.readHook = {
            runCatching { backupFile.takeIf { it.exists() }?.readText() }.getOrNull()
        }
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
        append("")
        append("=".repeat(72))
        append(
            "$SESSION_BANNER_PREFIX $stamp | Nuvio Enhanced " +
                "${AppVersionConfig.DESKTOP_VERSION_NAME} | " +
                "Everything ABOVE this line is an OLD session - ignore it. " +
                "Only entries BELOW are the latest session.",
        )
        append("=".repeat(72))
        ActivityLog.log("App", "App opened ($stamp)")
    }

    private fun append(line: String) {
        synchronized(lock) {
            runCatching {
                val file = logFile
                file.parentFile?.mkdirs()
                if (file.exists() && file.length() > MAX_LOG_BYTES) {
                    val old = File(file.parentFile, "activity-log-old.txt")
                    old.delete()
                    file.renameTo(old)
                }
                file.appendText(line + "\n")
            }
        }
    }
}
