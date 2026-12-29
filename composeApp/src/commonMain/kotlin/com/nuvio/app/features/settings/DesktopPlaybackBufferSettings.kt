package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import com.nuvio.app.core.activity.ActivityLog
import com.nuvio.app.features.downloads.DiskDownloadHooks
import com.nuvio.app.features.downloads.DiskDownloadMode
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.downloads.MAX_AUTO_DELETE_HOURS
import com.nuvio.app.features.player.MAX_DESKTOP_BACK_BUFFER_MB
import com.nuvio.app.features.player.MAX_DESKTOP_FORWARD_BUFFER_MB
import com.nuvio.app.features.player.MAX_DESKTOP_READAHEAD_SECS
import com.nuvio.app.features.player.MAX_PARALLEL_CHUNK_SIZE_MB
import com.nuvio.app.features.player.MAX_PARALLEL_CONNECTION_COUNT
import com.nuvio.app.features.player.MIN_DESKTOP_FORWARD_BUFFER_MB
import com.nuvio.app.features.player.MIN_PARALLEL_CHUNK_SIZE_MB
import com.nuvio.app.features.player.MIN_PARALLEL_CONNECTION_COUNT
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.SLOW_NET_BACK_BUFFER_MB
import com.nuvio.app.features.player.SLOW_NET_FORWARD_BUFFER_MB
import com.nuvio.app.features.player.SLOW_NET_PARALLEL_CHUNK_SIZE_MB
import com.nuvio.app.features.player.SLOW_NET_PARALLEL_CONNECTION_COUNT
import com.nuvio.app.features.player.SLOW_NET_READAHEAD_SECS
import com.nuvio.app.features.player.PlayerSettingsUiState
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

/**
 * Buffer & Network settings for the desktop (MPV) player: how much of the stream is
 * kept in memory, and whether progressive streams are fetched over several parallel
 * range connections. Mirrors the Android TV options of the same name.
 */
@Composable
internal fun DesktopPlaybackBufferSettings(
    isTablet: Boolean,
    settings: PlayerSettingsUiState,
) {
    val optionsEnabled = !settings.externalPlayerEnabled
    Column(verticalArrangement = Arrangement.spacedBy(if (isTablet) 18.dp else 12.dp)) {
        SettingsSection(
            title = stringResource(Res.string.settings_playback_page_buffer),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                val slowNetApplied = settings.desktopCustomBufferEnabled &&
                    settings.desktopForwardBufferMb == SLOW_NET_FORWARD_BUFFER_MB &&
                    settings.desktopBackBufferMb == SLOW_NET_BACK_BUFFER_MB &&
                    settings.desktopReadaheadSecs == SLOW_NET_READAHEAD_SECS &&
                    settings.parallelConnectionsEnabled &&
                    settings.parallelConnectionCount == SLOW_NET_PARALLEL_CONNECTION_COUNT &&
                    settings.parallelChunkSizeMb == SLOW_NET_PARALLEL_CHUNK_SIZE_MB
                SettingsNavigationRow(
                    title = stringResource(Res.string.settings_playback_slow_net_preset),
                    description = stringResource(Res.string.settings_playback_slow_net_preset_description),
                    enabled = optionsEnabled,
                    isTablet = isTablet,
                    trailingContent = {
                        Text(
                            text = stringResource(
                                if (slowNetApplied) {
                                    Res.string.settings_playback_slow_net_preset_applied
                                } else {
                                    Res.string.settings_playback_slow_net_preset_apply
                                },
                            ),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    },
                    onClick = PlayerSettingsRepository::applySlowNetPreset,
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsSwitchRow(
                    title = stringResource(Res.string.settings_playback_desktop_buffer_custom),
                    description = stringResource(Res.string.settings_playback_desktop_buffer_custom_description),
                    checked = settings.desktopCustomBufferEnabled,
                    enabled = optionsEnabled,
                    isTablet = isTablet,
                    onCheckedChange = PlayerSettingsRepository::setDesktopCustomBufferEnabled,
                )
                if (settings.desktopCustomBufferEnabled) {
                    SettingsSliderRow(
                        title = stringResource(Res.string.settings_playback_desktop_buffer_forward),
                        value = settings.desktopForwardBufferMb
                            .coerceIn(MIN_DESKTOP_FORWARD_BUFFER_MB, MAX_DESKTOP_FORWARD_BUFFER_MB),
                        valueText = { megabytes ->
                            stringResource(Res.string.settings_playback_vod_cache_size_value, megabytes)
                        },
                        valueRange = MIN_DESKTOP_FORWARD_BUFFER_MB..MAX_DESKTOP_FORWARD_BUFFER_MB,
                        step = 50,
                        isTablet = isTablet,
                        enabled = optionsEnabled,
                        onValueChange = PlayerSettingsRepository::setDesktopForwardBufferMb,
                    )
                    SettingsSliderRow(
                        title = stringResource(Res.string.settings_playback_desktop_buffer_back),
                        value = settings.desktopBackBufferMb.coerceIn(0, MAX_DESKTOP_BACK_BUFFER_MB),
                        valueText = { megabytes ->
                            stringResource(Res.string.settings_playback_vod_cache_size_value, megabytes)
                        },
                        valueRange = 0..MAX_DESKTOP_BACK_BUFFER_MB,
                        step = 25,
                        isTablet = isTablet,
                        enabled = optionsEnabled,
                        onValueChange = PlayerSettingsRepository::setDesktopBackBufferMb,
                    )
                    SettingsSliderRow(
                        title = stringResource(Res.string.settings_playback_desktop_buffer_readahead),
                        value = settings.desktopReadaheadSecs.coerceIn(1, MAX_DESKTOP_READAHEAD_SECS),
                        valueText = { seconds ->
                            stringResource(Res.string.settings_playback_buffer_seconds, seconds)
                        },
                        valueRange = 1..MAX_DESKTOP_READAHEAD_SECS,
                        step = 1,
                        isTablet = isTablet,
                        enabled = optionsEnabled,
                        onValueChange = PlayerSettingsRepository::setDesktopReadaheadSecs,
                    )
                }
                SettingsGroupDivider(isTablet = isTablet)
                SettingsSwitchRow(
                    title = stringResource(Res.string.settings_playback_parallel_connections),
                    description = stringResource(Res.string.settings_playback_parallel_connections_description),
                    checked = settings.parallelConnectionsEnabled,
                    enabled = optionsEnabled,
                    isTablet = isTablet,
                    onCheckedChange = PlayerSettingsRepository::setParallelConnectionsEnabled,
                )
                if (settings.parallelConnectionsEnabled) {
                    SettingsSliderRow(
                        title = stringResource(Res.string.settings_playback_parallel_connection_count),
                        value = settings.parallelConnectionCount
                            .coerceIn(MIN_PARALLEL_CONNECTION_COUNT, MAX_PARALLEL_CONNECTION_COUNT),
                        valueText = { count -> count.toString() },
                        valueRange = MIN_PARALLEL_CONNECTION_COUNT..MAX_PARALLEL_CONNECTION_COUNT,
                        step = 1,
                        isTablet = isTablet,
                        enabled = optionsEnabled,
                        onValueChange = PlayerSettingsRepository::setParallelConnectionCount,
                    )
                    SettingsSliderRow(
                        title = stringResource(Res.string.settings_playback_parallel_chunk_size),
                        value = settings.parallelChunkSizeMb
                            .coerceIn(MIN_PARALLEL_CHUNK_SIZE_MB, MAX_PARALLEL_CHUNK_SIZE_MB),
                        valueText = { megabytes ->
                            stringResource(Res.string.settings_playback_vod_cache_size_value, megabytes)
                        },
                        valueRange = MIN_PARALLEL_CHUNK_SIZE_MB..MAX_PARALLEL_CHUNK_SIZE_MB,
                        step = 1,
                        isTablet = isTablet,
                        enabled = optionsEnabled,
                        onValueChange = PlayerSettingsRepository::setParallelChunkSizeMb,
                    )
                }
            }
        }

        SettingsSection(
            title = stringResource(Res.string.settings_disk_download),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                val diskSettings by remember {
                    DownloadsRepository.ensureLoaded()
                    DownloadsRepository.diskSettings
                }.collectAsStateWithLifecycle()
                SettingsNavigationRow(
                    title = stringResource(Res.string.settings_disk_download_mode),
                    description = stringResource(Res.string.settings_disk_download_mode_description),
                    isTablet = isTablet,
                    trailingContent = {
                        Text(
                            text = diskSettings.mode.name,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    },
                    onClick = {
                        val next = when (diskSettings.mode) {
                            DiskDownloadMode.Auto -> DiskDownloadMode.Ram
                            DiskDownloadMode.Ram -> DiskDownloadMode.Disk
                            DiskDownloadMode.Disk -> DiskDownloadMode.Auto
                        }
                        DownloadsRepository.setDiskDownloadMode(next)
                    },
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsNavigationRow(
                    title = stringResource(Res.string.settings_disk_download_folder),
                    description = diskSettings.folderPath
                        ?: DiskDownloadHooks.defaultFolderHook?.invoke()
                        ?: stringResource(Res.string.settings_disk_download_folder_description),
                    isTablet = isTablet,
                    onClick = {
                        DiskDownloadHooks.pickFolderHook?.invoke()?.let { folder ->
                            DownloadsRepository.setDiskDownloadFolder(folder)
                        }
                    },
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsSliderRow(
                    title = stringResource(Res.string.settings_disk_download_auto_delete),
                    value = diskSettings.autoDeleteHours.coerceIn(1, MAX_AUTO_DELETE_HOURS),
                    valueText = { hours ->
                        stringResource(Res.string.settings_disk_download_hours, hours)
                    },
                    valueRange = 1..MAX_AUTO_DELETE_HOURS,
                    step = 1,
                    isTablet = isTablet,
                    onValueChange = DownloadsRepository::setAutoDeleteHours,
                )
            }
        }

        SettingsSection(
            title = stringResource(Res.string.settings_backup),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                var backupStatus by remember { mutableStateOf<String?>(null) }
                val backupScope = rememberCoroutineScope()
                val savedLabel = stringResource(Res.string.settings_backup_saved)
                val restoredLabel = stringResource(Res.string.settings_backup_restored)
                val failedLabel = stringResource(Res.string.settings_backup_failed)
                SettingsNavigationRow(
                    title = stringResource(Res.string.settings_backup_save),
                    description = stringResource(Res.string.settings_backup_description),
                    isTablet = isTablet,
                    trailingContent = {
                        backupStatus?.let { status ->
                            Text(
                                text = status,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    },
                    onClick = {
                        backupStatus = if (SettingsBackup.exportToFile()) savedLabel else failedLabel
                    },
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsNavigationRow(
                    title = stringResource(Res.string.settings_backup_restore),
                    description = null,
                    isTablet = isTablet,
                    onClick = {
                        backupScope.launch {
                            backupStatus = if (SettingsBackup.importFromFile()) restoredLabel else failedLabel
                        }
                    },
                )
            }
        }

        SettingsSection(
            title = stringResource(Res.string.settings_activity_log),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                val activityEntries by ActivityLog.entries.collectAsStateWithLifecycle()
                val clipboardManager = LocalClipboardManager.current
                SettingsNavigationRow(
                    title = stringResource(Res.string.settings_activity_log),
                    description = stringResource(Res.string.settings_activity_log_description),
                    isTablet = isTablet,
                    trailingContent = {
                        Text(
                            text = stringResource(Res.string.settings_activity_log_copy),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    },
                    onClick = {
                        clipboardManager.setText(AnnotatedString(ActivityLog.asText()))
                    },
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsNavigationRow(
                    title = stringResource(Res.string.settings_activity_log_clear),
                    description = null,
                    isTablet = isTablet,
                    onClick = { ActivityLog.clear() },
                )
                SettingsGroupDivider(isTablet = isTablet)
                SelectionContainer {
                    Text(
                        text = if (activityEntries.isEmpty()) {
                            stringResource(Res.string.settings_activity_log_empty)
                        } else {
                            activityEntries.takeLast(300).joinToString("\n")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }
        }
    }
}
