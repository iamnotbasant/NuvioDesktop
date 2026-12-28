package com.nuvio.app.features.player.desktop

import com.nuvio.app.features.player.ParallelPlaybackState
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

    @Test
    fun ineligibilityReasonNamesTorrentAndHls() {
        // Progressive file: parallel can run.
        assertNull(
            ParallelStreamProxy.ineligibilityReason("https://cdn.example.com/movie.mkv", false, ""),
        )
        // HLS/DASH by extension and by declared stream type.
        assertEquals(
            ParallelPlaybackState.HlsOrDash,
            ParallelStreamProxy.ineligibilityReason("https://cdn.example.com/live.m3u8", false, ""),
        )
        assertEquals(
            ParallelPlaybackState.HlsOrDash,
            ParallelStreamProxy.ineligibilityReason("https://cdn.example.com/manifest.mpd", false, ""),
        )
        assertEquals(
            ParallelPlaybackState.HlsOrDash,
            ParallelStreamProxy.ineligibilityReason(
                "https://cdn.example.com/stream",
                false,
                "",
                streamType = "hls",
            ),
        )
        // Torrent: magnet link and the loopback P2P engine stream.
        assertEquals(
            ParallelPlaybackState.TorrentOrLocal,
            ParallelStreamProxy.ineligibilityReason("magnet:?xt=urn:btih:abc", false, ""),
        )
        assertEquals(
            ParallelPlaybackState.TorrentOrLocal,
            ParallelStreamProxy.ineligibilityReason("http://127.0.0.1:8080/stream", false, ""),
        )
        // Separate audio / DRM and local files are plain unsupported.
        assertEquals(
            ParallelPlaybackState.Unsupported,
            ParallelStreamProxy.ineligibilityReason("https://cdn.example.com/movie.mkv", true, ""),
        )
        assertEquals(
            ParallelPlaybackState.Unsupported,
            ParallelStreamProxy.ineligibilityReason("file:///home/user/movie.mkv", false, ""),
        )
    }
}
