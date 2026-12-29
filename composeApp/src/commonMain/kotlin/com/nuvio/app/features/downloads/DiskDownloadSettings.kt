package com.nuvio.app.features.downloads

import kotlinx.serialization.Serializable

/** How playback buffering/download behaves (basant's choice, 29 Dec 2026). */
@Serializable
enum class DiskDownloadMode {
    /** Direct file streams save to disk; torrent/HLS/DASH stay RAM-only. */
    Auto,

    /** Never save to disk; buffer in RAM only (old behaviour). */
    Ram,

    /** Save to disk whenever the stream is a downloadable direct file. */
    Disk,
}

@Serializable
data class DiskDownloadSettings(
    val mode: DiskDownloadMode = DiskDownloadMode.Auto,
    /** Null = platform default (~/Downloads/Nuvio Enhanced on desktop). */
    val folderPath: String? = null,
    val autoDeleteHours: Int = DEFAULT_AUTO_DELETE_HOURS,
) {
    val autoDeleteMs: Long get() = autoDeleteHours.coerceIn(1, MAX_AUTO_DELETE_HOURS) * 3_600_000L
}

const val DEFAULT_AUTO_DELETE_HOURS = 24
const val MAX_AUTO_DELETE_HOURS = 168

/** Desktop installs folder hooks here (same pattern as SettingsBackup). */
object DiskDownloadHooks {
    @Volatile
    var pickFolderHook: (() -> String?)? = null

    @Volatile
    var defaultFolderHook: (() -> String?)? = null
}

enum class DiskDownloadDecision {
    SaveToDisk,
    RamOnlyTorrent,
    RamOnlyNotDownloadable,
    RamOnlyBySetting,
}

/**
 * Pure mode decision so it is unit-testable: torrent and non-file streams
 * (HLS/DASH/magnet) can never become a saved file, so they stay RAM-only
 * in every mode; Auto and Disk save direct files; Ram never saves.
 */
fun decideDiskDownload(
    mode: DiskDownloadMode,
    isTorrent: Boolean,
    isDownloadableDirectFile: Boolean,
): DiskDownloadDecision = when {
    mode == DiskDownloadMode.Ram -> DiskDownloadDecision.RamOnlyBySetting
    isTorrent -> DiskDownloadDecision.RamOnlyTorrent
    !isDownloadableDirectFile -> DiskDownloadDecision.RamOnlyNotDownloadable
    else -> DiskDownloadDecision.SaveToDisk
}

fun downloadExpiryEpochMs(createdAtEpochMs: Long, settings: DiskDownloadSettings): Long =
    createdAtEpochMs + settings.autoDeleteMs

fun isDownloadExpired(item: DownloadItem, nowEpochMs: Long): Boolean =
    item.autoDownload && item.expiresAtEpochMs != null && nowEpochMs >= item.expiresAtEpochMs

/** "23h left" / "45m left" for the Downloads list; null when no expiry. */
fun autoDeleteRemainingLabel(item: DownloadItem, nowEpochMs: Long): String? {
    val expiry = item.expiresAtEpochMs ?: return null
    if (!item.autoDownload) return null
    val remainingMs = expiry - nowEpochMs
    if (remainingMs <= 0L) return "deleting soon"
    val hours = remainingMs / 3_600_000L
    return if (hours >= 1L) "auto-delete in ${hours}h" else "auto-delete in ${(remainingMs / 60_000L).coerceAtLeast(1L)}m"
}
