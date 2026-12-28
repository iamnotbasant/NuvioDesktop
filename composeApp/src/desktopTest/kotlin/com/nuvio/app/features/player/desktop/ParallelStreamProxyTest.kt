package com.nuvio.app.features.player.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ParallelStreamProxyTest {
    @Test
    fun parsesRanges() {
        assertEquals(0L to 999L, ParallelStreamProxy.parseRange(null, 1000))
        assertEquals(100L to 199L, ParallelStreamProxy.parseRange("bytes=100-199", 1000))
        assertEquals(100L to 999L, ParallelStreamProxy.parseRange("bytes=100-", 1000))
        assertEquals(900L to 999L, ParallelStreamProxy.parseRange("bytes=-100", 1000))
        assertEquals(0L to 999L, ParallelStreamProxy.parseRange("bytes=-5000", 1000))
        assertEquals(100L to 999L, ParallelStreamProxy.parseRange("bytes=100-5000", 1000))
        assertNull(ParallelStreamProxy.parseRange("bytes=1000-", 1000))
        assertNull(ParallelStreamProxy.parseRange("bytes=500-400", 1000))
    }

    @Test
    fun eligibilitySkipsStreamsParallelCannotHelp() {
        assertTrue(
            ParallelStreamProxy.isEligible("https://cdn.example.com/movie.mkv", false, ""),
        )
        assertFalse(
            ParallelStreamProxy.isEligible("https://cdn.example.com/live.m3u8", false, ""),
        )
        assertFalse(
            ParallelStreamProxy.isEligible("https://cdn.example.com/manifest.mpd", false, ""),
        )
        assertFalse(
            ParallelStreamProxy.isEligible("http://127.0.0.1:8080/stream", false, ""),
        )
        assertFalse(
            ParallelStreamProxy.isEligible("file:///home/user/movie.mkv", false, ""),
        )
        assertFalse(
            ParallelStreamProxy.isEligible("https://cdn.example.com/movie.mkv", true, ""),
        )
        assertFalse(
            ParallelStreamProxy.isEligible("https://cdn.example.com/movie.mkv", false, "kid:key"),
        )
    }
}
