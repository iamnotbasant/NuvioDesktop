package com.nuvio.app.features.streams

import com.nuvio.app.core.activity.ActivityLog
import com.nuvio.app.core.network.createApiHttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeSource

/**
 * Measures the real download speed of the top 1080p direct sources by
 * fetching the first 1 MB of each, so a slow server is known before it
 * stalls playback. Results go to the activity log and are used to order
 * auto-switch candidates fastest-first.
 */
object SourceSpeedTest {
    private const val PROBE_BYTES = 1024 * 1024
    private const val MAX_SOURCES = 5

    @Volatile
    var speedBySourceKey: Map<String, Long> = emptyMap()
        private set

    /** Sources that did not answer the probe at all. */
    @Volatile
    var deadSourceKeys: Set<String> = emptySet()
        private set

    suspend fun probeTop1080Sources(streams: List<StreamItem>) {
        val candidates = streams
            .filter { stream ->
                val text = (stream.streamLabel + " " + (stream.streamSubtitle ?: "")).lowercase()
                "1080" in text && stream.playableDirectUrl != null &&
                    stream.streamType?.lowercase() !in setOf("hls", "dash")
            }
            .take(MAX_SOURCES)
        if (candidates.isEmpty()) return
        ActivityLog.log("SpeedTest", "Testing speed of ${candidates.size} 1080p sources (1 MB each)...")
        val client = createApiHttpClient()
        try {
            val results = coroutineScope {
                candidates.map { stream ->
                    async { stream to probeOne(client, stream) }
                }.awaitAll()
            }
            deadSourceKeys = results
                .filter { it.second == null }
                .map { it.first.sourceKey }
                .toSet()
            speedBySourceKey = results
                .mapNotNull { (stream, speed) -> speed?.let { stream.sourceKey to it } }
                .toMap()
            results.sortedByDescending { it.second ?: -1L }.forEachIndexed { index, (stream, speed) ->
                ActivityLog.log(
                    "SpeedTest",
                    "#${index + 1} '${stream.streamLabel}'" +
                        (stream.streamSubtitle?.takeIf { it.isNotBlank() }?.let { " | $it" } ?: "") +
                        " from ${stream.addonName}: " +
                        (speed?.let { formatSpeed(it) } ?: "no response / too slow"),
                )
            }
            val fastest = results.maxByOrNull { it.second ?: -1L }
            if (fastest?.second != null) {
                ActivityLog.log(
                    "SpeedTest",
                    "Fastest 1080p source: '${fastest.first.streamLabel}' at ${formatSpeed(fastest.second!!)}",
                )
            }
        } finally {
            client.close()
        }
    }

    private suspend fun probeOne(
        client: io.ktor.client.HttpClient,
        stream: StreamItem,
    ): Long? {
        val url = stream.playableDirectUrl ?: return null
        return withTimeoutOrNull(8_000L) {
            runCatching {
                val started = TimeSource.Monotonic.markNow()
                var total = 0L
                client.prepareGet(url) {
                    header("Range", "bytes=0-${PROBE_BYTES - 1}")
                    stream.behaviorHints.proxyHeaders?.request?.forEach { (name, value) ->
                        if (!name.equals("range", ignoreCase = true)) header(name, value)
                    }
                }.execute { response ->
                    if (response.status.value !in 200..299) return@execute
                    val channel = response.bodyAsChannel()
                    val buffer = ByteArray(64 * 1024)
                    while (total < PROBE_BYTES) {
                        val count = channel.readAvailable(buffer, 0, buffer.size)
                        if (count == -1) break
                        if (count == 0) continue
                        total += count
                    }
                }
                val elapsedMs = started.elapsedNow().inWholeMilliseconds.coerceAtLeast(1L)
                if (total <= 0L) null else total * 1000L / elapsedMs
            }.getOrNull()
        }
    }

    private fun formatSpeed(bytesPerSec: Long): String =
        if (bytesPerSec >= 1024 * 1024) {
            val tenths = bytesPerSec * 10 / (1024 * 1024)
            "${tenths / 10}.${tenths % 10} MB/s"
        } else {
            "${bytesPerSec / 1024} KB/s"
        }
}
