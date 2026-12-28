package com.nuvio.app.features.settings

import com.nuvio.app.core.activity.ActivityLog
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.player.PlayerSettingsRepository

/**
 * One-file backup of the settings that matter on a reinstall: buffer and
 * parallel values plus the installed addon list. The desktop app installs
 * the actual file read/write hooks (Documents/Nuvio Enhanced/
 * settings-backup.json); this object builds and applies the content.
 */
object SettingsBackup {
    @Volatile
    var writeHook: ((String) -> Boolean)? = null

    @Volatile
    var readHook: (() -> String?)? = null

    fun exportToFile(): Boolean {
        val settings = PlayerSettingsRepository.uiState.value
        val addonUrls = AddonRepository.uiState.value.addons.map { it.manifestUrl }
        val json = buildString {
            appendLine("{")
            appendLine("  \"desktopCustomBufferEnabled\": ${settings.desktopCustomBufferEnabled},")
            appendLine("  \"desktopForwardBufferMb\": ${settings.desktopForwardBufferMb},")
            appendLine("  \"desktopBackBufferMb\": ${settings.desktopBackBufferMb},")
            appendLine("  \"desktopReadaheadSecs\": ${settings.desktopReadaheadSecs},")
            appendLine("  \"parallelConnectionsEnabled\": ${settings.parallelConnectionsEnabled},")
            appendLine("  \"parallelConnectionCount\": ${settings.parallelConnectionCount},")
            appendLine("  \"parallelChunkSizeMb\": ${settings.parallelChunkSizeMb},")
            appendLine("  \"addonManifestUrls\": [")
            addonUrls.forEachIndexed { index, url ->
                appendLine("    \"${url.replace("\\", "\\\\").replace("\"", "\\\"")}\"${if (index < addonUrls.lastIndex) "," else ""}")
            }
            appendLine("  ]")
            appendLine("}")
        }
        val ok = writeHook?.invoke(json) == true
        ActivityLog.log(
            "Backup",
            if (ok) "Settings backup saved (${addonUrls.size} addons)" else "Settings backup failed",
        )
        return ok
    }

    suspend fun importFromFile(): Boolean {
        val json = readHook?.invoke() ?: run {
            ActivityLog.log("Backup", "Settings backup file not found")
            return false
        }
        fun boolValue(name: String): Boolean? =
            Regex(""""$name"\s*:\s*(true|false)""").find(json)?.groupValues?.get(1)?.toBooleanStrictOrNull()
        fun intValue(name: String): Int? =
            Regex(""""$name"\s*:\s*(\d+)""").find(json)?.groupValues?.get(1)?.toIntOrNull()

        boolValue("desktopCustomBufferEnabled")?.let(PlayerSettingsRepository::setDesktopCustomBufferEnabled)
        intValue("desktopForwardBufferMb")?.let(PlayerSettingsRepository::setDesktopForwardBufferMb)
        intValue("desktopBackBufferMb")?.let(PlayerSettingsRepository::setDesktopBackBufferMb)
        intValue("desktopReadaheadSecs")?.let(PlayerSettingsRepository::setDesktopReadaheadSecs)
        boolValue("parallelConnectionsEnabled")?.let(PlayerSettingsRepository::setParallelConnectionsEnabled)
        intValue("parallelConnectionCount")?.let(PlayerSettingsRepository::setParallelConnectionCount)
        intValue("parallelChunkSizeMb")?.let(PlayerSettingsRepository::setParallelChunkSizeMb)

        val addonUrls = Regex(""""addonManifestUrls"\s*:\s*\[(.*?)]""", RegexOption.DOT_MATCHES_ALL)
            .find(json)?.groupValues?.get(1)
            ?.let { block -> Regex(""""((?:[^"\\]|\\.)*)"""").findAll(block).map { it.groupValues[1] }.toList() }
            .orEmpty()
        var added = 0
        addonUrls.forEach { url ->
            val clean = url.replace("\\\"", "\"").replace("\\\\", "\\")
            if (AddonRepository.uiState.value.addons.none { it.manifestUrl == clean }) {
                runCatching { AddonRepository.addAddon(clean) }
                added++
            }
        }
        ActivityLog.log("Backup", "Settings backup restored ($added addons added)")
        return true
    }
}
