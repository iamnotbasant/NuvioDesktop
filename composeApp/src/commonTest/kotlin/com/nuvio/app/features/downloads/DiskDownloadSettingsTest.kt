package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DiskDownloadSettingsTest {
    @Test
    fun `auto saves direct file but torrent and hls stay ram`() {
        assertEquals(
            DiskDownloadDecision.SaveToDisk,
            decideDiskDownload(DiskDownloadMode.Auto, isTorrent = false, isDownloadableDirectFile = true),
        )
        assertEquals(
            DiskDownloadDecision.RamOnlyTorrent,
            decideDiskDownload(DiskDownloadMode.Auto, isTorrent = true, isDownloadableDirectFile = false),
        )
        assertEquals(
            DiskDownloadDecision.RamOnlyNotDownloadable,
            decideDiskDownload(DiskDownloadMode.Auto, isTorrent = false, isDownloadableDirectFile = false),
        )
    }

    @Test
    fun `ram mode never saves and disk mode still cannot save torrent`() {
        assertEquals(
            DiskDownloadDecision.RamOnlyBySetting,
            decideDiskDownload(DiskDownloadMode.Ram, isTorrent = false, isDownloadableDirectFile = true),
        )
        assertEquals(
            DiskDownloadDecision.RamOnlyTorrent,
            decideDiskDownload(DiskDownloadMode.Disk, isTorrent = true, isDownloadableDirectFile = false),
        )
        assertEquals(
            DiskDownloadDecision.SaveToDisk,
            decideDiskDownload(DiskDownloadMode.Disk, isTorrent = false, isDownloadableDirectFile = true),
        )
    }

    @Test
    fun `expiry is 24 hours by default and only auto downloads expire`() {
        val created = 1_000_000L
        val expiry = downloadExpiryEpochMs(created, DiskDownloadSettings())
        assertEquals(created + 24L * 3_600_000L, expiry)
        val auto = item(autoDownload = true, expiresAtEpochMs = expiry)
        assertFalse(isDownloadExpired(auto, expiry - 1L))
        assertTrue(isDownloadExpired(auto, expiry))
        assertFalse(isDownloadExpired(item(autoDownload = false, expiresAtEpochMs = expiry), expiry + 1L))
        assertEquals("auto-delete in 23h", autoDeleteRemainingLabel(auto, created + 3_600_000L))
        assertNull(autoDeleteRemainingLabel(item(autoDownload = false, expiresAtEpochMs = expiry), created))
    }

    private fun item(autoDownload: Boolean, expiresAtEpochMs: Long?) = DownloadItem(
        id = "1",
        contentType = "movie",
        parentMetaId = "tt1",
        parentMetaType = "movie",
        videoId = "tt1",
        title = "Test",
        streamTitle = "Test",
        providerName = "Binge",
        sourceUrl = "https://example.invalid/movie.mkv",
        fileName = "Test_1.mkv",
        status = DownloadStatus.Completed,
        createdAtEpochMs = 0L,
        updatedAtEpochMs = 0L,
        autoDownload = autoDownload,
        expiresAtEpochMs = expiresAtEpochMs,
    )
}
