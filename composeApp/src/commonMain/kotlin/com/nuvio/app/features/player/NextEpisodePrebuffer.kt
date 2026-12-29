package com.nuvio.app.features.player

import com.nuvio.app.core.activity.ActivityLog
import com.nuvio.app.core.network.createApiHttpClient
import com.nuvio.app.features.streams.StreamItem
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeSource

/**
 * Silent next-episode prebuffer (Nuvio Enhanced).
 *
 * The existing "Preload Next Episode Sources" only fetches the source list
 * shortly before the next-episode card. When the top sources turn out dead
 * (Fool Night E06), that is discovered at the transition and every switch
 * costs about a minute of buffering.
 *
 * This runs minutes before the episode ends, with nothing on screen: it
 * fetches the next episode's sources, walks them in list order (the addon
 * already ranked them: direct before torrent, Hindi first), probes each
 * direct candidate until one actually answers with data, and asks the
 * desktop hook to pre-download its first bytes into the Parallel proxy
 * chunk cache. At the transition the auto-play picks this verified source
 * and MPV opens the already-warm proxy, so playback starts from cached
 * bytes instead of a cold connection.
 */
object NextEpisodePrebuffer {
    /** Minutes before the end to start; 0 disables. Default 6. */
    const val DEFAULT_MINUTES = 6
    const val MAX_MINUTES = 15

    private const val MAX_CANDIDATES = 6
    private const val PROBE_BYTES = 512 * 1024
    private const val PROBE_TIMEOUT_MS = 10_000L
    private const val STREAMS_WAIT_MS = 90_000L

    /**
     * Desktop hook: pre-download the first bytes of [stream] into the
     * Parallel proxy cache and keep that proxy warm for the transition.
     * Returns bytes cached, or 0 when it could not. Null on platforms
     * without the hook; the verified-source choice still applies there.
     */
    var dataPrebufferHook: (suspend (StreamItem) -> Long)? = null

    data class Prepared(
        val videoId: String,
        val stream: StreamItem,
        val deadSourceKeys: Set<String>,
        val cachedBytes: Long,
        val preparedAtMs: Long,
    )

    @Volatile
    var prepared: Prepared? = null
        private set

    fun preparedFor(videoId: String): Prepared? =
        prepared?.takeIf { it.videoId == videoId }

    fun clear() {
        prepared = null
    }

    /**
     * When to start: [minutes] before the end, but never before the
     * episode is a quarter watched (short episodes still get most of
     * their runtime as lead time without prebuffering from second one).
     */
    fun shouldStart(
        positionMs: Long,
        durationMs: Long,
        minutes: Int,
    ): Boolean {
        if (minutes <= 0 || durationMs <= 0L || positionMs < 0L) return false
        val remainingMs = durationMs - positionMs
        if (remainingMs <= 0L) return false
        val leadMs = minOf(minutes * 60_000L, durationMs * 3 / 4)
        return remainingMs <= leadMs
    }

    /** Direct, playable candidates in list order; 1080p first when present. */
    fun candidates(streams: List<StreamItem>): List<StreamItem> {
        val direct = streams.filter { stream ->
            stream.playableDirectUrl != null &&
                stream.streamType?.lowercase() !in setOf("hls", "dash")
        }
        val hd = direct.filter { stream ->
            "1080" in (stream.streamLabel + " " + (stream.streamSubtitle ?: "")).lowercase()
        }
        return (hd.ifEmpty { direct }).take(MAX_CANDIDATES)
    }

    /**
     * Runs the silent preparation for [videoId]. Caller owns cancellation:
     * cancelling the job (seek back, exit, manual switch) abandons it.
     */
    suspend fun prepare(
        type: String,
        parentMetaId: String,
        videoId: String,
        season: Int?,
        episode: Int?,
        minutes: Int,
    ) {
        if (preparedFor(videoId) != null) return
        ActivityLog.log(
            "Prebuffer",
            "Next episode prebuffer started silently ($minutes min before end)",
        )
        PlayerStreamsRepository.loadEpisodeStreams(
            type = type,
            parentMetaId = parentMetaId,
            videoId = videoId,
            season = season,
            episode = episode,
        )
        val streams = awaitStreams()
        val candidates = candidates(streams)
        if (candidates.isEmpty()) {
            ActivityLog.log("Prebuffer", "Next episode: no direct source to prebuffer")
            return
        }
        val dead = mutableSetOf<String>()
        var chosen: StreamItem? = null
        for (candidate in candidates) {
            if (probe(candidate)) {
                chosen = candidate
                break
            }
            dead += candidate.sourceKey
            ActivityLog.log(
                "Prebuffer",
                "Next episode source dead, skipped in background: " +
                    "'${candidate.streamLabel}'" +
                    (candidate.streamSubtitle?.takeIf { it.isNotBlank() }?.let { " | $it" } ?: "") +
                    " from ${candidate.addonName}",
            )
        }
        if (chosen == null) {
            ActivityLog.log(
                "Prebuffer",
                "Next episode: all ${candidates.size} direct sources dead in background check",
            )
            return
        }
        ActivityLog.log(
            "Prebuffer",
            "Next episode source chosen and verified alive: '${chosen.streamLabel}'" +
                (chosen.streamSubtitle?.takeIf { it.isNotBlank() }?.let { " | $it" } ?: "") +
                " from ${chosen.addonName}",
        )
        val cachedBytes = runCatching { dataPrebufferHook?.invoke(chosen) ?: 0L }
            .getOrDefault(0L)
        if (cachedBytes > 0L) {
            ActivityLog.log(
                "Prebuffer",
                "Next episode data taiyaar: ${cachedBytes / (1024 * 1024)} MB cached, " +
                    "transition par turant chalega",
            )
        }
        prepared = Prepared(
            videoId = videoId,
            stream = chosen,
            deadSourceKeys = dead,
            cachedBytes = cachedBytes,
            preparedAtMs = TimeSource.Monotonic.markNow().elapsedNow().inWholeMilliseconds,
        )
    }

    private suspend fun awaitStreams(): List<StreamItem> {
        val deadline = TimeSource.Monotonic.markNow()
        while (true) {
            val state = PlayerStreamsRepository.episodeStreamsState.value
            val streams = state.groups.flatMap { it.streams }
            val loading = state.isAnyLoading || state.groups.any { it.isLoading }
            if (!loading && streams.isNotEmpty()) return streams
            if (deadline.elapsedNow().inWholeMilliseconds > STREAMS_WAIT_MS) return streams
            delay(500L)
        }
    }

    /** True when the source answers a range request with real bytes. */
    private suspend fun probe(stream: StreamItem): Boolean {
        val url = stream.playableDirectUrl ?: return false
        val client = createApiHttpClient()
        try {
            return withTimeoutOrNull(PROBE_TIMEOUT_MS) {
                runCatching {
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
                    total > 0L
                }.getOrDefault(false)
            } ?: false
        } finally {
            client.close()
        }
    }
}
