package com.nuvio.app.features.player

import com.nuvio.app.features.home.isWithinHeroContinueWatchingAge
import com.nuvio.app.features.streams.StreamItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NextEpisodePrebufferTest {
    @Test
    fun startsSixMinutesBeforeEnd() {
        val duration = 25 * 60_000L
        assertFalse(NextEpisodePrebuffer.shouldStart(duration - 7 * 60_000L, duration, 6))
        assertTrue(NextEpisodePrebuffer.shouldStart(duration - 6 * 60_000L, duration, 6))
        assertTrue(NextEpisodePrebuffer.shouldStart(duration - 60_000L, duration, 6))
    }

    @Test
    fun leadTimeIsEditable() {
        val duration = 60 * 60_000L
        assertTrue(NextEpisodePrebuffer.shouldStart(duration - 10 * 60_000L, duration, 10))
        assertFalse(NextEpisodePrebuffer.shouldStart(duration - 10 * 60_000L, duration, 5))
        assertFalse(NextEpisodePrebuffer.shouldStart(duration - 60_000L, duration, 0))
    }

    @Test
    fun shortEpisodeDoesNotStartAtSecondOne() {
        val duration = 8 * 60_000L
        // Lead capped at 3/4 of runtime: starts at 2 min in, not at 0.
        assertFalse(NextEpisodePrebuffer.shouldStart(0L, duration, 6))
        assertTrue(NextEpisodePrebuffer.shouldStart(2 * 60_000L, duration, 6))
    }

    @Test
    fun candidatesPreferDirect1080InListOrder() {
        fun stream(name: String, url: String?, subtitle: String) = StreamItem(
            name = name,
            description = subtitle,
            url = url,
            addonName = "Binge Addon",
            addonId = "binge",
        )
        val streams = listOf(
            stream("Stream 1", "magnet:?xt=urn:btih:abc", "1080p Hindi"),
            stream("Stream 2", "https://example.com/a.mkv", "720p Hindi"),
            stream("Stream 3", "https://example.com/b.mkv", "1080p Multi"),
            stream("Stream 4", "https://example.com/c.mkv", "1080p Hindi"),
        )
        val candidates = NextEpisodePrebuffer.candidates(streams)
        assertEquals(listOf("Stream 3", "Stream 4"), candidates.map { it.name })
    }

    @Test
    fun heroContinueWatchingAgeGate() {
        val now = 1_000_000_000_000L
        val hour = 3_600_000L
        assertTrue(isWithinHeroContinueWatchingAge(now - 2 * hour, now, 24))
        assertTrue(isWithinHeroContinueWatchingAge(now - 24 * hour, now, 24))
        assertFalse(isWithinHeroContinueWatchingAge(now - 25 * hour, now, 24))
        assertFalse(isWithinHeroContinueWatchingAge(now - 48 * hour, now, 24))
        // Editable limit and no-limit / unknown timestamp cases.
        assertTrue(isWithinHeroContinueWatchingAge(now - 48 * hour, now, 72))
        assertTrue(isWithinHeroContinueWatchingAge(now - 48 * hour, now, 0))
        assertTrue(isWithinHeroContinueWatchingAge(0L, now, 24))
        // Continue Watching row: 15-day display expiry.
        assertTrue(isWithinHeroContinueWatchingAge(now - 14 * 24 * hour, now, 15 * 24))
        assertFalse(isWithinHeroContinueWatchingAge(now - 16 * 24 * hour, now, 15 * 24))
    }
}
