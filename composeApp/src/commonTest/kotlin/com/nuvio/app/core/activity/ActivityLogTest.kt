package com.nuvio.app.core.activity

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class ActivityLogTest {
    @Test
    fun linksAndTokensNeverReachTheLog() {
        val line = formatActivityLine(
            elapsedMs = 65_000L,
            category = "Stream",
            message = "Picked https://example.com/movie.mkv?token=abc123 for 'Cosmic Samson'",
        )
        assertFalse(line.contains("example.com"))
        assertFalse(line.contains("abc123"))
        assertEquals("[00:01:05] [Stream] Picked [link] for 'Cosmic Samson'", line)
    }

    @Test
    fun durationsReadPlainly() {
        assertEquals("850ms", formatDurationMs(850L))
        assertEquals("3.2s", formatDurationMs(3_240L))
        assertEquals("1m 5s", formatDurationMs(65_000L))
    }
}
