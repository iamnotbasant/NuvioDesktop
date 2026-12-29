package com.nuvio.app.features.updater

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import com.nuvio.app.core.activity.ActivityLog
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.core.i18n.localizedByteUnit
import com.nuvio.app.core.ui.NuvioToastController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

data class AppUpdate(
    val tag: String,
    val title: String,
    val notes: String,
    val releaseUrl: String?,
    val assetName: String,
    val assetUrl: String,
    val assetSizeBytes: Long?,
    val assetSha256: String? = null,
)

data class AppUpdaterUiState(
    val updateChannel: UpdateChannel = UpdateChannel.STABLE,
    val isChecking: Boolean = false,
    val update: AppUpdate? = null,
    val isUpdateAvailable: Boolean = false,
    val isDownloading: Boolean = false,
    val downloadProgress: Float? = null,
    val downloadedUpdatePath: String? = null,
    val showDialog: Boolean = false,
    val showInstallPermissionDialog: Boolean = false,
    val errorMessage: String? = null,
    val isDebugTest: Boolean = false,
    /** One-time "naya version lag gaya" note after a silent install. */
    val whatsNew: AppUpdate? = null,
    /** Verified update downloaded; installs silently when the app closes. */
    val silentUpdateStagedTag: String? = null,
)

class AppUpdaterController internal constructor(
    private val scope: CoroutineScope,
    private val preferences: UpdatePreferences = UpdatePreferences.shared,
    private val fetchUpdate: suspend (UpdateChannel) -> Result<AppUpdate> = AppUpdaterRepository::getLatestChannelUpdate,
) {
    private val _uiState = MutableStateFlow(AppUpdaterUiState(updateChannel = preferences.channel.value))
    val uiState: StateFlow<AppUpdaterUiState> = _uiState.asStateFlow()

    private var autoCheckStarted = false
    private var updateCheckJob: Job? = null
    private var downloadJob: Job? = null

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            preferences.channel.collect { channel ->
                if (channel != _uiState.value.updateChannel) {
                    updateCheckJob?.cancel()
                    downloadJob?.cancel()
                    _uiState.value.downloadedUpdatePath?.let(AppUpdaterPlatform::deleteDownloadedUpdate)
                    _uiState.value = AppUpdaterUiState(updateChannel = channel)
                    if (!AppUpdaterPlatform.isDebugBuild) {
                        checkForUpdates(force = true, showNoUpdateFeedback = false)
                    }
                }
            }
        }
    }

    fun ensureAutoCheckStarted() {
        if (autoCheckStarted || !AppFeaturePolicy.inAppUpdaterEnabled ||
            !AppUpdaterPlatform.isSupported || AppUpdaterPlatform.isDebugBuild
        ) {
            return
        }
        autoCheckStarted = true
        handlePendingSilentUpdate()
        checkForUpdates(force = false, showNoUpdateFeedback = false)
    }

    /**
     * A staged silent update from a previous session: if its version is now
     * installed, show the one-time what's-new note; if it is still newer
     * (app was killed, install failed), re-arm install-on-close quietly.
     */
    private fun handlePendingSilentUpdate() {
        if (!AppUpdaterPlatform.supportsSilentAutoUpdate) return
        val pending = AppUpdaterPlatform.pendingSilentUpdate() ?: return
        val stillNewer = VersionUtils.isRemoteNewer(pending.tag, AppUpdaterPlatform.currentVersionName)
        if (!stillNewer) {
            ActivityLog.log("Update", "Silent update ${pending.tag} lag gaya, what's-new note dikhaya")
            AppUpdaterPlatform.clearPendingSilentUpdate(deleteFile = true)
            _uiState.update { state ->
                state.copy(
                    whatsNew = AppUpdate(
                        tag = pending.tag,
                        title = "Nuvio Enhanced ${pending.tag.removePrefix("v")}",
                        notes = pending.notes,
                        releaseUrl = null,
                        assetName = "",
                        assetUrl = "",
                        assetSizeBytes = null,
                    ),
                )
            }
            return
        }
        if (!preferences.autoUpdate.value) {
            ActivityLog.log("Update", "Pending silent update ${pending.tag} hai par Auto update OFF hai, install nahi hoga")
            return
        }
        AppUpdaterPlatform.stageSilentUpdate(pending.path, pending.tag, pending.notes)
            .onSuccess {
                ActivityLog.log("Update", "Pending silent update ${pending.tag} phir se taiyaar, app band hone par lagega")
                _uiState.update { it.copy(silentUpdateStagedTag = pending.tag) }
            }
            .onFailure { error ->
                ActivityLog.log("Update", "Pending silent update ${pending.tag} taiyaar nahi hua: ${error.message}; purani app chalti rahegi, agli baar phir try")
            }
    }

    fun dismissWhatsNew() {
        _uiState.update { it.copy(whatsNew = null) }
    }

    fun checkForUpdates(force: Boolean, showNoUpdateFeedback: Boolean) {
        if (!AppFeaturePolicy.inAppUpdaterEnabled || !AppUpdaterPlatform.isSupported) {
            if (showNoUpdateFeedback) {
                scope.launch {
                    NuvioToastController.show(getString(Res.string.updates_not_available))
                }
            }
            return
        }

        if (_uiState.value.isDownloading) return
        updateCheckJob?.cancel()
        val channel = preferences.channel.value
        updateCheckJob = scope.launch {
            _uiState.update { state ->
                state.copy(
                    isChecking = true,
                    errorMessage = null,
                    showInstallPermissionDialog = false,
                    isDebugTest = false,
                )
            }

            val ignoredTag = AppUpdaterPlatform.getIgnoredTag()
            val result = fetchUpdate(channel)
            currentCoroutineContext().ensureActive()
            if (channel != preferences.channel.value) return@launch

            result.onSuccess { update ->
                val remoteNewer = if (channel == UpdateChannel.ALL_RELEASES) {
                    VersionUtils.isRemoteNewerLegacy(update.tag, AppUpdaterPlatform.currentVersionName)
                } else {
                    VersionUtils.isRemoteNewer(update.tag, AppUpdaterPlatform.currentVersionName)
                }
                val ignored = ignoredTag != null && ignoredTag == update.tag
                val silent = remoteNewer && !ignored &&
                    AppUpdaterPlatform.supportsSilentAutoUpdate && preferences.autoUpdate.value
                ActivityLog.log(
                    "Update",
                    "Update check: current ${AppUpdaterPlatform.currentVersionName}, latest ${update.tag}, " +
                        when {
                            !remoteNewer -> "naya version nahi hai"
                            silent -> "background me download hoga, app band hone par lagega"
                            else -> "user ko bataya jayega (Auto update OFF ya silent supported nahi)"
                        },
                )
                val shouldShowDialog = remoteNewer && (force || (!ignored && !silent))

                _uiState.update { state ->
                    state.copy(
                        isChecking = false,
                        update = update.takeIf { remoteNewer },
                        isUpdateAvailable = remoteNewer,
                        isDownloading = false,
                        downloadProgress = null,
                        downloadedUpdatePath = state.downloadedUpdatePath.takeIf {
                            remoteNewer && state.update?.tag == update.tag
                        },
                        showDialog = shouldShowDialog,
                        showInstallPermissionDialog = false,
                        errorMessage = null,
                    )
                }

                if (showNoUpdateFeedback && !remoteNewer) {
                    NuvioToastController.show(noUpdateMessage(channel))
                }
                if (silent && _uiState.value.silentUpdateStagedTag != update.tag) {
                    downloadSilently(update)
                }
            }.onFailure { error ->
                if (!force) {
                    ActivityLog.log("Update", "Update check fail (${error.message}); chup-chaap agli baar phir try hoga")
                }
                _uiState.update { state ->
                    state.copy(
                        isChecking = false,
                        isDownloading = false,
                        downloadProgress = null,
                        downloadedUpdatePath = null,
                        update = null,
                        isUpdateAvailable = false,
                        showDialog = force && error !is NoChannelReleaseException,
                        showInstallPermissionDialog = false,
                        errorMessage = if (force && error !is NoChannelReleaseException) {
                            error.message ?: getString(Res.string.updates_check_failed)
                        } else {
                            null
                        },
                    )
                }

                if (showNoUpdateFeedback) {
                    NuvioToastController.show(
                        if (error is NoChannelReleaseException) noUpdateMessage(channel)
                        else error.message ?: getString(Res.string.updates_check_failed),
                    )
                }
            }
        }
    }

    private suspend fun noUpdateMessage(channel: UpdateChannel): String = getString(
        if (channel == UpdateChannel.STABLE && VersionUtils.isPrerelease(AppUpdaterPlatform.currentVersionName)) {
            Res.string.updates_waiting_for_stable
        } else {
            Res.string.updates_latest_version
        },
    )

    fun dismissDialog() {
        _uiState.update { state ->
            state.copy(
                showDialog = false,
                showInstallPermissionDialog = false,
                errorMessage = null,
            )
        }
    }

    fun ignoreThisVersion() {
        val tag = _uiState.value.update?.tag ?: return
        AppUpdaterPlatform.setIgnoredTag(tag)
        dismissDialog()
    }

    /** Background download: no banner, no dialog, playback untouched. */
    private fun downloadSilently(update: AppUpdate) {
        if (_uiState.value.isDownloading) return
        downloadJob?.cancel()
        _uiState.update { it.copy(isDownloading = true, showDialog = false) }
        downloadJob = scope.launch {
            ActivityLog.log("Update", "Silent download shuru: ${update.assetName} (${update.tag})")
            var lastLoggedPercent = -1
            val result = AppUpdaterPlatform.downloadUpdateAsset(
                assetUrl = update.assetUrl,
                assetName = update.assetName,
                expectedSizeBytes = update.assetSizeBytes,
                expectedSha256 = update.assetSha256,
            ) { downloadedBytes, totalBytes ->
                val percent = if (totalBytes != null && totalBytes > 0L) {
                    (downloadedBytes * 100 / totalBytes).toInt()
                } else {
                    -1
                }
                if (percent >= 0 && percent / 25 != lastLoggedPercent / 25) {
                    lastLoggedPercent = percent
                    ActivityLog.log("Update", "Silent download $percent% (${update.tag})")
                }
            }
            result.onSuccess { path ->
                ActivityLog.log("Update", "Silent download poora aur verify ho gaya: ${update.assetName}")
                AppUpdaterPlatform.stageSilentUpdate(path, update.tag, update.notes)
                    .onSuccess {
                        ActivityLog.log("Update", "Update ${update.tag} taiyaar hai, app band hote hi chup-chaap lag jayega")
                        _uiState.update {
                            it.copy(
                                isDownloading = false,
                                downloadedUpdatePath = path,
                                silentUpdateStagedTag = update.tag,
                                showDialog = false,
                            )
                        }
                    }
                    .onFailure { error ->
                        ActivityLog.log("Update", "Silent update stage fail: ${error.message}; purani app chalti rahegi, agli baar phir try")
                    }
            }.onFailure { error ->
                // Slow/no net or bad file: stay quiet, retry next launch.
                ActivityLog.log("Update", "Silent download ruk gaya (${error.message}); aadha file install nahi hoga, agli baar phir try")
                _uiState.update { it.copy(isDownloading = false, downloadProgress = null) }
            }
        }
    }

    fun downloadUpdate() {
        if (_uiState.value.isDownloading) return
        val update = _uiState.value.update ?: return
        if (_uiState.value.isDebugTest) {
            runDebugDownloadTest()
            return
        }

        val previousDownload = downloadJob
        previousDownload?.cancel()
        val channel = preferences.channel.value
        downloadJob = scope.launch {
            previousDownload?.join()
            val downloadContext = currentCoroutineContext()
            _uiState.update { state ->
                state.copy(
                    isDownloading = true,
                    downloadProgress = 0f,
                    errorMessage = null,
                )
            }

            val result = AppUpdaterPlatform.downloadUpdateAsset(
                assetUrl = update.assetUrl,
                assetName = update.assetName,
                expectedSizeBytes = update.assetSizeBytes,
                expectedSha256 = update.assetSha256,
            ) { downloadedBytes, totalBytes ->
                downloadContext.ensureActive()
                val progress = if (totalBytes != null && totalBytes > 0L) {
                    (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                } else {
                    null
                }
                _uiState.update { state ->
                    if (state.updateChannel == channel) state.copy(downloadProgress = progress) else state
                }
            }
            currentCoroutineContext().ensureActive()
            if (channel != preferences.channel.value) return@launch
            result.onSuccess { path ->
                _uiState.update { state ->
                    state.copy(
                        isDownloading = false,
                        downloadProgress = 1f,
                        downloadedUpdatePath = path,
                        errorMessage = null,
                    )
                }
                installDownloadedUpdate()
            }.onFailure { error ->
                _uiState.update { state ->
                    state.copy(
                        isDownloading = false,
                        downloadProgress = null,
                        downloadedUpdatePath = null,
                        errorMessage = error.message ?: getString(Res.string.updates_download_failed),
                        showDialog = true,
                    )
                }
            }
        }
    }

    fun installDownloadedUpdate() {
        val updatePath = _uiState.value.downloadedUpdatePath ?: return
        if (!AppUpdaterPlatform.canInstallDownloadedUpdate()) {
            _uiState.update { state -> state.copy(showInstallPermissionDialog = true, showDialog = true) }
            return
        }

        AppUpdaterPlatform.installDownloadedUpdate(updatePath).onSuccess {
            _uiState.update { state -> state.copy(showInstallPermissionDialog = false) }
        }.onFailure { error ->
            scope.launch {
                val fallbackMessage = error.message ?: getString(Res.string.updates_install_failed)
                _uiState.update { state ->
                    state.copy(
                        errorMessage = fallbackMessage,
                        showDialog = true,
                    )
                }
            }
        }
    }

    fun resumeInstallation() {
        if (AppUpdaterPlatform.canInstallDownloadedUpdate()) {
            installDownloadedUpdate()
        } else {
            AppUpdaterPlatform.openInstallPermissionSettings()
        }
    }

    fun showDebugTestUpdate() {
        if (!AppUpdaterPlatform.isDebugBuild || !AppUpdaterPlatform.isSupported) return

        updateCheckJob?.cancel()
        downloadJob?.cancel()
        _uiState.value = AppUpdaterUiState(
            updateChannel = preferences.channel.value,
            update = AppUpdate(
                tag = "9.9.9",
                title = "Nuvio 9.9.9",
                notes = """
                    A local preview of the new update experience.

                    - The banner pushes the app content down.
                    - Download progress fills the banner with the primary accent.
                    - Release notes live behind the info button.
                """.trimIndent(),
                releaseUrl = null,
        assetName = "Nuvio-debug-preview.apk",
                assetUrl = "debug://update-preview",
                assetSizeBytes = 185L * 1024L * 1024L,
            ),
            isUpdateAvailable = true,
            showDialog = true,
            isDebugTest = true,
        )
    }

    private fun runDebugDownloadTest() {
        downloadJob = scope.launch {
            _uiState.update { state ->
                state.copy(
                    isDownloading = true,
                    downloadProgress = 0f,
                    errorMessage = null,
                )
            }

            for (step in 1..100) {
                delay(35)
                _uiState.update { state -> state.copy(downloadProgress = step / 100f) }
            }

            _uiState.update { state ->
                state.copy(
                    isDownloading = false,
                    isUpdateAvailable = false,
                    downloadProgress = 1f,
                )
            }
        }
    }
}

@Composable
fun rememberAppUpdaterController(): AppUpdaterController {
    val scope = rememberCoroutineScope()
    return remember(scope) { AppUpdaterController(scope) }
}

internal fun formatFileSize(sizeBytes: Long): String {
    if (sizeBytes <= 0L) return "0 ${localizedByteUnit("B")}"
    val units = listOf("B", "KB", "MB", "GB")
    var value = sizeBytes.toDouble()
    var unitIndex = 0
    while (value >= 1024.0 && unitIndex < units.lastIndex) {
        value /= 1024.0
        unitIndex += 1
    }
    val roundedValue = if (value >= 10 || unitIndex == 0) {
        value.toInt().toString()
    } else {
        ((value * 10).toInt() / 10.0).toString()
    }
    return "$roundedValue ${localizedByteUnit(units[unitIndex])}"
}
