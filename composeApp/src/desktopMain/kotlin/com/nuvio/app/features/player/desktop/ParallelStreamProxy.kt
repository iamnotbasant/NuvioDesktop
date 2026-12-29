package com.nuvio.app.features.player.desktop

import co.touchlab.kermit.Logger
import com.nuvio.app.features.player.ParallelPlaybackState
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit as JavaTimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Parallel-connections playback for progressive streams, the desktop counterpart of
 * the Android TV "Custom Network / Parallel Connections" option.
 *
 * MPV only ever opens one connection to a stream, so a CDN that throttles a single
 * connection caps playback speed even on a fast line. This proxy sits on loopback
 * between MPV and the real stream: MPV talks to it like a normal seekable HTTP file,
 * and it fetches the requested byte range from upstream in fixed-size chunks over
 * several connections at once, handing the chunks to MPV in order.
 *
 * Only streams whose server answers HTTP range requests can be proxied; [start]
 * probes for that and returns null otherwise, so the caller falls back to playing
 * the original URL directly.
 */
internal class ParallelStreamProxy private constructor(
    private val upstreamUrl: String,
    private val upstreamHeaders: Map<String, String>,
    private val totalBytes: Long,
    private val contentType: String?,
    private val connectionCount: Int,
    private val chunkBytes: Long,
) {
    private val log = Logger.withTag("ParallelStreamProxy")
    private val token = UUID.randomUUID().toString().replace("-", "")
    private val closed = AtomicBoolean(false)

    /** Total upstream bytes fetched so far; the player turns this into a speed. */
    private val fetchedBytesTotal = AtomicLong(0L)

    fun fetchedBytes(): Long = fetchedBytesTotal.get()

    /**
     * Bounded chunk cache. Normal playback only ever reads forward, so this
     * mainly serves the next-episode prebuffer: bytes fetched silently
     * minutes before the transition are handed to MPV from memory.
     */
    private val chunkCache = ConcurrentHashMap<Long, ByteArray>()
    private val chunkCacheBytes = AtomicLong(0L)

    fun cachedBytes(): Long = chunkCacheBytes.get()

    /** Fetches the first [maxBytes] into the chunk cache, gently. Blocking. */
    fun prewarm(maxBytes: Long): Long {
        var chunkIndex = 0L
        while (!closed.get() && chunkCacheBytes.get() < maxBytes) {
            val start = chunkIndex * chunkBytes
            if (start >= totalBytes) break
            runCatching { fetchChunk(chunkIndex) }.getOrElse { break }
            chunkIndex++
            // Current episode has priority: pace the background fetch.
            runCatching { Thread.sleep(150L) }
        }
        return chunkCacheBytes.get()
    }
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .dispatcher(Dispatcher().apply {
            maxRequests = connectionCount
            maxRequestsPerHost = connectionCount
        })
        .connectionPool(ConnectionPool(connectionCount, 1, TimeUnit.MINUTES))
        .build()
    private val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))

    /** Chunks fetched ahead of the reader; bounded so chunk size cannot blow up memory. */
    private val windowChunks: Int =
        minOf(connectionCount, maxOf(1, (MAX_WINDOW_BYTES / chunkBytes).toInt()))

    val localUrl: String
        get() = "http://127.0.0.1:${serverSocket.localPort}/$token/stream${extensionHint()}"

    init {
        Thread({ acceptLoop() }, "nuvio-parallel-proxy-accept").apply {
            isDaemon = true
            start()
        }
        log.d {
            "parallel proxy started connections=$connectionCount chunkBytes=$chunkBytes " +
                "window=$windowChunks totalBytes=$totalBytes"
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { serverSocket.close() }
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
        chunkCache.clear()
        chunkCacheBytes.set(0L)
    }

    private fun extensionHint(): String {
        val path = runCatching { URI(upstreamUrl).path.orEmpty() }.getOrDefault("")
        val extension = path.substringAfterLast('.', "").lowercase()
        return if (extension in KNOWN_EXTENSIONS) ".$extension" else ""
    }

    private fun acceptLoop() {
        while (!closed.get()) {
            val socket = try {
                serverSocket.accept()
            } catch (_: IOException) {
                return
            }
            Thread({ handleClient(socket) }, "nuvio-parallel-proxy-client").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { clientSocket ->
            runCatching {
                clientSocket.tcpNoDelay = true
                val reader = BufferedReader(InputStreamReader(clientSocket.getInputStream(), Charsets.US_ASCII))
                val requestLine = reader.readLine() ?: return
                val parts = requestLine.split(' ')
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val path = parts[1].substringBefore('?')
                var rangeHeader: String? = null
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    val separator = line.indexOf(':')
                    if (separator > 0 && line.substring(0, separator).trim().equals("Range", ignoreCase = true)) {
                        rangeHeader = line.substring(separator + 1).trim()
                    }
                }
                val output = clientSocket.getOutputStream()
                if (!path.startsWith("/$token/")) {
                    writeStatus(output, 404, "Not Found")
                    return
                }
                val range = parseRange(rangeHeader, totalBytes)
                if (range == null) {
                    output.write(
                        (
                            "HTTP/1.1 416 Range Not Satisfiable\r\n" +
                                "Content-Range: bytes */$totalBytes\r\n" +
                                "Content-Length: 0\r\nConnection: close\r\n\r\n"
                            ).toByteArray(Charsets.US_ASCII),
                    )
                    output.flush()
                    return
                }
                val (start, endInclusive) = range
                val length = endInclusive - start + 1
                val headers = buildString {
                    if (rangeHeader == null) {
                        append("HTTP/1.1 200 OK\r\n")
                    } else {
                        append("HTTP/1.1 206 Partial Content\r\n")
                        append("Content-Range: bytes $start-$endInclusive/$totalBytes\r\n")
                    }
                    append("Content-Length: $length\r\n")
                    append("Accept-Ranges: bytes\r\n")
                    if (!contentType.isNullOrBlank()) append("Content-Type: $contentType\r\n")
                    append("Connection: close\r\n\r\n")
                }
                output.write(headers.toByteArray(Charsets.US_ASCII))
                output.flush()
                if (method != "HEAD") {
                    serveRange(output, start, endInclusive)
                }
            }.onFailure { error ->
                if (!closed.get()) log.d { "parallel proxy client ended: ${error.message}" }
            }
        }
    }

    private fun writeStatus(output: OutputStream, code: Int, text: String) {
        output.write(
            "HTTP/1.1 $code $text\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                .toByteArray(Charsets.US_ASCII),
        )
        output.flush()
    }

    /**
     * Writes [start]..[endInclusive] to [output], keeping [windowChunks] chunk
     * downloads in flight ahead of the write position so the aggregate upstream
     * speed, not a single connection, decides how fast the buffer fills.
     */
    private fun serveRange(output: OutputStream, start: Long, endInclusive: Long) {
        val executor = Executors.newFixedThreadPool(windowChunks) { runnable ->
            Thread(runnable, "nuvio-parallel-proxy-fetch").apply { isDaemon = true }
        }
        val pending = HashMap<Long, Future<ByteArray>>()
        try {
            var position = start
            var nextChunkToFetch = start / chunkBytes
            val lastChunk = endInclusive / chunkBytes
            while (position <= endInclusive && !closed.get()) {
                val currentChunk = position / chunkBytes
                while (nextChunkToFetch <= lastChunk && nextChunkToFetch < currentChunk + windowChunks) {
                    val chunkIndex = nextChunkToFetch
                    pending[chunkIndex] = executor.submit(Callable { fetchChunk(chunkIndex) })
                    nextChunkToFetch++
                }
                val pendingChunk = pending.remove(currentChunk)
                val bytes = if (pendingChunk != null) {
                    try {
                        pendingChunk.get(SLOW_CHUNK_TIMEOUT_MS, JavaTimeUnit.MILLISECONDS)
                    } catch (timeout: TimeoutException) {
                        // One slow connection must not stall playback: cancel it
                        // and fetch this chunk as two halves in parallel.
                        pendingChunk.cancel(true)
                        log.i { "chunk $currentChunk slow, splitting into halves" }
                        fetchChunkSplit(currentChunk, executor)
                    }
                } else {
                    fetchChunk(currentChunk)
                }
                val chunkStart = currentChunk * chunkBytes
                val from = (position - chunkStart).toInt()
                val to = minOf(bytes.size.toLong(), endInclusive - chunkStart + 1).toInt()
                if (to <= from) throw IOException("Upstream chunk $currentChunk ended early")
                output.write(bytes, from, to - from)
                output.flush()
                position = chunkStart + to
            }
        } finally {
            pending.values.forEach { it.cancel(true) }
            executor.shutdownNow()
        }
    }

    private fun fetchChunkSplit(
        chunkIndex: Long,
        executor: java.util.concurrent.ExecutorService,
    ): ByteArray {
        val start = chunkIndex * chunkBytes
        val endInclusive = minOf(start + chunkBytes - 1, totalBytes - 1)
        val mid = start + (endInclusive - start) / 2
        val first = executor.submit(Callable { fetchRange(start, mid) })
        val second = executor.submit(Callable { fetchRange(mid + 1, endInclusive) })
        return first.get() + second.get()
    }

    private fun fetchChunk(chunkIndex: Long): ByteArray {
        chunkCache[chunkIndex]?.let { return it }
        val start = chunkIndex * chunkBytes
        val endInclusive = minOf(start + chunkBytes - 1, totalBytes - 1)
        val bytes = fetchRange(start, endInclusive)
        if (chunkCacheBytes.get() + bytes.size <= MAX_CACHE_BYTES) {
            if (chunkCache.putIfAbsent(chunkIndex, bytes) == null) {
                chunkCacheBytes.addAndGet(bytes.size.toLong())
            }
        }
        return bytes
    }

    private fun fetchRange(start: Long, endInclusive: Long): ByteArray {
        var lastError: IOException? = null
        repeat(2) { attempt ->
            try {
                val request = upstreamRequest()
                    .header("Range", "bytes=$start-$endInclusive")
                    .build()
                client.newCall(request).execute().use { response ->
                    if (response.code == 429 || response.code >= 500) {
                        throw IOException("Upstream HTTP ${response.code}")
                    }
                    if (response.code != 206) {
                        throw IOException("Upstream stopped honouring ranges (HTTP ${response.code})")
                    }
                    val body = response.body ?: throw IOException("Upstream sent no body")
                    val bytes = body.bytes()
                    val expected = (endInclusive - start + 1).toInt()
                    if (bytes.size < expected && endInclusive < totalBytes - 1) {
                        throw IOException("Upstream chunk truncated: ${bytes.size}/$expected bytes")
                    }
                    fetchedBytesTotal.addAndGet(bytes.size.toLong())
                    return bytes
                }
            } catch (error: IOException) {
                lastError = error
                if (attempt == 0 && !closed.get()) Thread.sleep(400)
            }
        }
        throw lastError ?: IOException("Upstream chunk fetch failed")
    }

    private fun upstreamRequest(): Request.Builder {
        val builder = Request.Builder().url(upstreamUrl)
        upstreamHeaders.forEach { (name, value) ->
            if (name.lowercase() !in SKIPPED_HEADERS) builder.header(name, value)
        }
        builder.header("Accept-Encoding", "identity")
        return builder
    }

    companion object {
        /**
         * Session cache of the range probe, keyed by a hash of the source
         * URL and headers (the URL itself is never stored or logged). The
         * player reopens the same stream several times before playback
         * settles; without this each reopen re-probed the server and
         * re-logged the Parallel check. A good probe is reused for
         * 30 minutes (signed URLs expire), a refused one for 10.
         */
        private data class ProbeCacheEntry(
            val probe: Triple<String, Long, String?>?,
            val expiresAtMs: Long,
        )

        private val probeCache = ConcurrentHashMap<String, ProbeCacheEntry>()
        private const val PROBE_CACHE_MAX_ENTRIES = 32
        private const val PROBE_OK_TTL_MS = 30L * 60L * 1000L
        private const val PROBE_REFUSED_TTL_MS = 10L * 60L * 1000L

        private fun probeCacheKey(sourceUrl: String, headers: Map<String, String>): String {
            val material = sourceUrl + "\n" + headers.entries
                .sortedBy { it.key.lowercase() }
                .joinToString("\n") { "${it.key.lowercase()}:${it.value}" }
            return MessageDigest.getInstance("SHA-256")
                .digest(material.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }

        private const val MAX_WINDOW_BYTES = 64L * 1024 * 1024
        private const val MAX_CACHE_BYTES = 48L * 1024 * 1024

        /**
         * Proxy pre-warmed for the next episode, keyed by the same hash as
         * the probe cache. The player adopts it at the transition instead
         * of opening a cold one, so MPV reads the prebuffered bytes.
         */
        @Volatile
        private var prewarmed: Pair<String, ParallelStreamProxy>? = null

        /**
         * Starts a proxy for [sourceUrl] and silently caches its first
         * [maxBytes]. Returns bytes cached (0 when range unsupported).
         * Blocking; call off the UI thread. Any previous prewarmed proxy
         * is closed.
         */
        fun prewarmNext(
            sourceUrl: String,
            headers: Map<String, String>,
            connectionCount: Int,
            chunkSizeMb: Int,
            maxBytes: Long,
        ): Long {
            prewarmed?.second?.close()
            prewarmed = null
            val proxy = start(sourceUrl, headers, connectionCount, chunkSizeMb) ?: return 0L
            val cached = proxy.prewarm(maxBytes)
            if (cached <= 0L) {
                proxy.close()
                return 0L
            }
            prewarmed = probeCacheKey(sourceUrl, headers) to proxy
            return cached
        }

        /** Hands the prewarmed proxy to the player if it matches this source. */
        fun adoptPrewarmed(sourceUrl: String, headers: Map<String, String>): ParallelStreamProxy? {
            val current = prewarmed ?: return null
            if (current.first != probeCacheKey(sourceUrl, headers)) return null
            prewarmed = null
            return current.second
        }

        fun discardPrewarmed() {
            prewarmed?.second?.close()
            prewarmed = null
        }
        private const val SLOW_CHUNK_TIMEOUT_MS = 6_000L
        private val SKIPPED_HEADERS = setOf("host", "range", "connection", "accept-encoding", "content-length")
        private val KNOWN_EXTENSIONS = setOf("mkv", "mp4", "m4v", "avi", "mov", "webm", "ts", "m2ts", "wmv", "flv")

        /**
         * Why parallel fetching cannot apply to this source, or null when it can.
         * HLS/DASH already segment their downloads, torrent/P2P and Usenet
         * engines serve from loopback and are already local, DRM streams must
         * go through the demuxer untouched, and separate-audio sources are
         * handed to MPV as a composite. The player shows this reason so the
         * user can tell "Parallel is on" apart from "buffer only".
         */
        fun ineligibilityReason(
            sourceUrl: String,
            hasSeparateAudio: Boolean,
            lavfOptions: String,
            streamType: String? = null,
        ): ParallelPlaybackState? {
            val type = streamType?.trim()?.lowercase()
            if (type == "hls" || type == "dash") return ParallelPlaybackState.HlsOrDash
            val lowerUrl = sourceUrl.trim().lowercase()
            if (lowerUrl.startsWith("magnet:") || lowerUrl.startsWith("torrent://")) {
                return ParallelPlaybackState.TorrentOrLocal
            }
            val uri = runCatching { URI(sourceUrl) }.getOrNull()
                ?: return ParallelPlaybackState.Unsupported
            val path = uri.path.orEmpty().lowercase()
            if (path.endsWith(".m3u8") || path.endsWith(".mpd")) {
                return ParallelPlaybackState.HlsOrDash
            }
            val host = uri.host?.lowercase()
            if (host == "localhost" || host == "127.0.0.1" || host == "::1") {
                return ParallelPlaybackState.TorrentOrLocal
            }
            if (hasSeparateAudio || lavfOptions.isNotEmpty()) {
                return ParallelPlaybackState.Unsupported
            }
            if (uri.scheme?.lowercase() !in setOf("http", "https") || host == null) {
                return ParallelPlaybackState.Unsupported
            }
            return null
        }

        /** Whether parallel fetching can apply to this source at all. */
        fun isEligible(
            sourceUrl: String,
            hasSeparateAudio: Boolean,
            lavfOptions: String,
            streamType: String? = null,
        ): Boolean = ineligibilityReason(sourceUrl, hasSeparateAudio, lavfOptions, streamType) == null

        /**
         * Probes the stream for range support and total size, then starts serving.
         * Returns null when the server cannot do parallel range downloads, in which
         * case the caller plays the original URL as before. Blocking; call off the
         * UI thread.
         */
        fun start(
            sourceUrl: String,
            headers: Map<String, String>,
            connectionCount: Int,
            chunkSizeMb: Int,
        ): ParallelStreamProxy? {
            val log = Logger.withTag("ParallelStreamProxy")
            val cacheKey = probeCacheKey(sourceUrl, headers)
            val cached = probeCache[cacheKey]
                ?.takeIf { it.expiresAtMs > System.currentTimeMillis() }
            if (cached != null) {
                val probe = cached.probe ?: return null
                val (resolvedUrl, totalBytes, contentType) = probe
                return ParallelStreamProxy(
                    upstreamUrl = resolvedUrl,
                    upstreamHeaders = headers,
                    totalBytes = totalBytes,
                    contentType = contentType,
                    connectionCount = connectionCount.coerceIn(1, 16),
                    chunkBytes = chunkSizeMb.coerceIn(1, 64) * 1024L * 1024L,
                )
            }
            val probeClient = OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .build()
            val probe = runCatching {
                val builder = Request.Builder().url(sourceUrl).header("Range", "bytes=0-0")
                headers.forEach { (name, value) ->
                    if (name.lowercase() !in SKIPPED_HEADERS) builder.header(name, value)
                }
                builder.header("Accept-Encoding", "identity")
                probeClient.newCall(builder.build()).execute().use { response ->
                    if (response.code != 206) return@use null
                    val total = response.header("Content-Range")
                        ?.substringAfterLast('/', "")
                        ?.toLongOrNull()
                        ?.takeIf { it > 0 }
                        ?: return@use null
                    Triple(response.request.url.toString(), total, response.header("Content-Type"))
                }
            }.getOrNull()
            if (probeCache.size >= PROBE_CACHE_MAX_ENTRIES) probeCache.clear()
            probeCache[cacheKey] = ProbeCacheEntry(
                probe = probe,
                expiresAtMs = System.currentTimeMillis() +
                    if (probe == null) PROBE_REFUSED_TTL_MS else PROBE_OK_TTL_MS,
            )
            if (probe == null) {
                log.d { "parallel proxy not used: stream does not support range requests" }
                return null
            }
            val (resolvedUrl, totalBytes, contentType) = probe
            return ParallelStreamProxy(
                upstreamUrl = resolvedUrl,
                upstreamHeaders = headers,
                totalBytes = totalBytes,
                contentType = contentType,
                connectionCount = connectionCount.coerceIn(1, 16),
                chunkBytes = chunkSizeMb.coerceIn(1, 64) * 1024L * 1024L,
            )
        }

        /** Parses an HTTP Range header against [totalBytes]; null means unsatisfiable. */
        internal fun parseRange(header: String?, totalBytes: Long): Pair<Long, Long>? {
            if (totalBytes <= 0) return null
            if (header.isNullOrBlank()) return 0L to (totalBytes - 1)
            val spec = header.trim().removePrefix("bytes=").substringBefore(',').trim()
            val dash = spec.indexOf('-')
            if (dash < 0) return 0L to (totalBytes - 1)
            val startText = spec.substring(0, dash).trim()
            val endText = spec.substring(dash + 1).trim()
            return if (startText.isEmpty()) {
                val suffix = endText.toLongOrNull()?.takeIf { it > 0 } ?: return null
                maxOf(0L, totalBytes - suffix) to (totalBytes - 1)
            } else {
                val start = startText.toLongOrNull() ?: return null
                if (start >= totalBytes) return null
                val end = endText.toLongOrNull()?.coerceAtMost(totalBytes - 1) ?: (totalBytes - 1)
                if (end < start) null else start to end
            }
        }
    }
}
