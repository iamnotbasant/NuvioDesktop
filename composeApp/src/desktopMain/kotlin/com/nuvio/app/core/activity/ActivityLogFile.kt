package com.nuvio.app.core.activity

import com.nuvio.app.core.build.AppVersionConfig
import com.nuvio.app.features.downloads.DiskDownloadHooks
import com.nuvio.app.features.settings.SettingsBackup
import com.nuvio.app.features.player.NextEpisodePrebuffer
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.desktop.ParallelStreamProxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.swing.JFileChooser
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Desktop file sink for [ActivityLog]: every app session gets its own log
 * file in Documents/Nuvio Enhanced, named with the session start time
 * (activity-log-2026-12-28-1910.txt). Only the newest [MAX_SESSION_FILES]
 * session files are kept; older ones are deleted on startup. One file
 * therefore always holds exactly one session, so a log handed to anyone
 * (or any AI) can never be confused with an older session.
 */
internal object ActivityLogFile {
    private const val MAX_SESSION_FILES = 5
    private val lock = Any()

    private val logDir: File by lazy {
        File(
            File(System.getProperty("user.home").orEmpty(), "Documents"),
            "Nuvio Enhanced",
        )
    }

    private val sessionFile: File by lazy {
        DiskDownloadHooks.defaultFolderHook = {
            File(File(System.getProperty("user.home").orEmpty(), "Downloads"), "Nuvio Enhanced").absolutePath
        }
        DiskDownloadHooks.pickFolderHook = {
            runCatching {
                val chooser = JFileChooser().apply {
                    dialogTitle = "Choose download save folder"
                    fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                    isAcceptAllFileFilterUsed = false
                }
                if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                    chooser.selectedFile?.absolutePath
                } else {
                    null
                }
            }.getOrNull()
        }
        val stamp = LocalDateTime.now()
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm"))
        File(logDir, "activity-log-$stamp.txt")
    }

    fun install() {
        pruneOldSessionFiles()
        ActivityLog.sink = { line -> append(line) }
        ActivityLog.clearSink = {
            synchronized(lock) {
                runCatching { sessionFile.writeText("") }
            }
        }
        ActivityLog.fullTextHook = {
            runCatching {
                sessionFile.takeIf { it.exists() }?.readText()
                    ?.takeIf { it.isNotBlank() }
            }.getOrNull()
        }
        val backupFile = File(logDir, "settings-backup.json")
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
        DiskDownloadHooks.defaultFolderHook = {
            File(File(System.getProperty("user.home").orEmpty(), "Downloads"), "Nuvio Enhanced").absolutePath
        }
        DiskDownloadHooks.pickFolderHook = {
            runCatching {
                val chooser = JFileChooser().apply {
                    dialogTitle = "Choose download save folder"
                    fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                    isAcceptAllFileFilterUsed = false
                }
                if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                    chooser.selectedFile?.absolutePath
                } else {
                    null
                }
            }.getOrNull()
        }
        // Next-episode prebuffer: silently cache the chosen source's first
        // bytes in the Parallel proxy so the transition starts from memory.
        NextEpisodePrebuffer.dataPrebufferHook = { stream ->
            val url = stream.playableDirectUrl
            if (url == null) {
                0L
            } else {
                val settings = PlayerSettingsRepository.uiState.value
                val headers = stream.behaviorHints.proxyHeaders?.request.orEmpty()
                withContext(Dispatchers.IO) {
                    ParallelStreamProxy.prewarmNext(
                        sourceUrl = url,
                        headers = headers,
                        connectionCount = settings.parallelConnectionCount,
                        chunkSizeMb = settings.parallelChunkSizeMb,
                        maxBytes = 32L * 1024 * 1024,
                    )
                }
            }
        }
        val stamp = LocalDateTime.now()
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
        ActivityLog.log(
            "App",
            "App opened ($stamp, Nuvio Enhanced ${AppVersionConfig.DESKTOP_VERSION_NAME})",
        )
    }

    private fun pruneOldSessionFiles() {
        runCatching {
            val files = logDir.listFiles { file ->
                file.isFile && file.name.startsWith("activity-log") &&
                    file.name.endsWith(".txt")
            }?.sortedByDescending { it.lastModified() }.orEmpty()
            // Keep room for the new session file created by this run.
            files.drop(MAX_SESSION_FILES - 1).forEach { it.delete() }
        }
    }

    private fun append(line: String) {
        synchronized(lock) {
            runCatching {
                val file = sessionFile
                file.parentFile?.mkdirs()
                file.appendText(line + "\n")
            }
        }
    }
}
