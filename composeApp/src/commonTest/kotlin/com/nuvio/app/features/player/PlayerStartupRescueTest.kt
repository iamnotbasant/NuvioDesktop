package com.nuvio.app.features.player

import com.nuvio.app.features.streams.StreamItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlayerStartupRescueTest {
    private fun stream(
        label: String,
        sizeGb: Double,
        url: String? = "https://cdn.example.com/movie.mkv",
        infoHash: String? = null,
        quality: String = "1080p",
    ) = StreamItem(
        name = label,
        description = "Quality: $quality Size: $sizeGb GB Stream 1 · HdHub",
        url = url,
        infoHash = infoHash,
        addonName = "Binge Addon",
        addonId = "addon:binge",
    )

    @Test
    fun measuredFastestDirect1080Wins() {
        val bigFast = stream("Big", 12.0)
        val smallSlow = stream("Small", 2.0)
        val picked = startupRescueCandidate(
            streams = listOf(smallSlow, bigFast),
            currentSourceKey = "current",
            triedSourceKeys = emptySet(),
            speedBySourceKey = mapOf(bigFast.sourceKey to 502_000L, smallSlow.sourceKey to 100_000L),
            deadSourceKeys = emptySet(),
        )
        assertEquals(bigFast, picked)
    }

    @Test
    fun smallestSmallFileWinsWhenSpeedUnknown() {
        val picked = startupRescueCandidate(
            streams = listOf(stream("Huge", 12.0), stream("Small", 2.7), stream("Smaller", 1.9)),
            currentSourceKey = "current",
            triedSourceKeys = emptySet(),
            speedBySourceKey = emptyMap(),
            deadSourceKeys = emptySet(),
        )
        assertEquals("Smaller", picked?.streamLabel)
    }

    @Test
    fun neverPicksTorrentDeadTriedOrBelow1080() {
        val torrent = stream("Torrent", 2.0, url = null, infoHash = "abc123")
        val dead = stream("Dead", 2.0)
        val tried = stream("Tried", 2.0)
        val low = stream("Low", 1.0, quality = "720p")
        val picked = startupRescueCandidate(
            streams = listOf(torrent, dead, tried, low),
            currentSourceKey = "current",
            triedSourceKeys = setOf(tried.sourceKey),
            speedBySourceKey = emptyMap(),
            deadSourceKeys = setOf(dead.sourceKey),
        )
        assertNull(picked)
    }

    @Test
    fun actualVideoLabelNamesRealSize() {
        assertEquals("1920x1080 (1080p)", actualVideoLabel(1920, 1080))
        assertEquals("1920x800 (1080p)", actualVideoLabel(1920, 800))
        assertEquals("1280x720 (720p)", actualVideoLabel(1280, 720))
        assertNull(actualVideoLabel(0, 0))
    }
}
