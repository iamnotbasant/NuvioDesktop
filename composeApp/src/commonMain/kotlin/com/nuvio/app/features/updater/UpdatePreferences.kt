package com.nuvio.app.features.updater

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class UpdatePreferences(versionName: String = AppUpdaterPlatform.currentVersionName) {
    private val storedChannel = UpdateChannel.fromStoredValue(AppUpdaterPlatform.getUpdateChannel())
    private val singleChannel = AppUpdaterPlatform.hasSingleUpdateChannel
    private val defaultChannel = if (singleChannel) {
        UpdateChannel.ALL_RELEASES
    } else {
        storedChannel ?: UpdateChannel.defaultForVersion(versionName)
    }
    private val _channel = MutableStateFlow(defaultChannel)
    val channel = _channel.asStateFlow()

    init {
        if (AppUpdaterPlatform.isSupported && (storedChannel == null || storedChannel != defaultChannel)) {
            AppUpdaterPlatform.setUpdateChannel(_channel.value.storedValue)
        }
    }

    private val _autoUpdate = MutableStateFlow(AppUpdaterPlatform.getAutoUpdateEnabled() ?: true)
    val autoUpdate = _autoUpdate.asStateFlow()

    fun setAutoUpdate(enabled: Boolean) {
        if (_autoUpdate.value == enabled) return
        AppUpdaterPlatform.setAutoUpdateEnabled(enabled)
        _autoUpdate.value = enabled
    }

    fun setChannel(channel: UpdateChannel) {
        val selectedChannel = if (singleChannel) UpdateChannel.ALL_RELEASES else channel
        if (_channel.value == selectedChannel) return
        AppUpdaterPlatform.setUpdateChannel(selectedChannel.storedValue)
        AppUpdaterPlatform.setIgnoredTag(null)
        _channel.value = selectedChannel
    }

    companion object {
        val shared by lazy { UpdatePreferences() }
    }
}
