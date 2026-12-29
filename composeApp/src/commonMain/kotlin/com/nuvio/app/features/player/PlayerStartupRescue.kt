package com.nuvio.app.features.player

import com.nuvio.app.features.streams.StreamItem

/** A measured source at or above this speed is trusted for a startup rescue switch. */
internal const val STARTUP_RESCUE_FAST_BYTES_PER_SEC = 200_000L

/** Files up to this size are preferred on a slow connection when speed is unknown. */
internal const val STARTUP_RESCUE_SMALL_FILE_BYTES = 4_500_000_000L

/**
 * Picks the direct 1080p source to rescue a playback that never started
 * (for example a torrent with no peers). A source the speed test measured
 * as fast wins first, fastest first; otherwise the smallest file up to
 * 4.5 GB wins, and only then a bigger file. Sources the speed test found
 * dead, torrent sources, and anything below 1080p are never picked, so
 * quality never drops.
 */
internal fun startupRescueCandidate(
    streams: List<StreamItem>,
    currentSourceKey: String?,
    triedSourceKeys: Set<String>,
    speedBySourceKey: Map<String, Long>,
    deadSourceKeys: Set<String>,
): StreamItem? {
    val candidates = streams.filter { stream ->
        val text = (stream.streamLabel + " " + (stream.streamSubtitle ?: "")).lowercase()
        "1080" in text &&
            stream.sourceKey != currentSourceKey &&
            stream.sourceKey !in triedSourceKeys &&
            stream.sourceKey !in deadSourceKeys &&
            !stream.isTorrentStream &&
            stream.playableDirectUrl != null
    }
    fun tier(stream: StreamItem): Int {
        val speed = speedBySourceKey[stream.sourceKey] ?: 0L
        val small = (stream.sizeBytes ?: Long.MAX_VALUE) <= STARTUP_RESCUE_SMALL_FILE_BYTES
        return when {
            speed >= STARTUP_RESCUE_FAST_BYTES_PER_SEC -> 0
            speed == 0L && small -> 1
            small -> 2
            speed == 0L -> 3
            else -> 4
        }
    }
    return candidates.sortedWith(
        compareBy<StreamItem> { tier(it) }
            .thenByDescending { speedBySourceKey[it.sourceKey] ?: 0L }
            .thenBy { it.sizeBytes ?: Long.MAX_VALUE },
    ).firstOrNull()
}

/** Plain label for the real video size the player reports, e.g. "1920x1080 (1080p)". */
internal fun actualVideoLabel(width: Int, height: Int): String? {
    if (width <= 0 || height <= 0) return null
    // Cropped movies are shorter than their class (1920x800 is still 1080p),
    // so the width decides alongside the height.
    val quality = when {
        width >= 3800 || height >= 2100 -> "4K"
        width >= 2500 || height >= 1400 -> "1440p"
        width >= 1900 || height >= 1000 -> "1080p"
        width >= 1200 || height >= 700 -> "720p"
        width >= 800 || height >= 460 -> "480p"
        else -> "SD"
    }
    return "${width}x$height ($quality)"
}
