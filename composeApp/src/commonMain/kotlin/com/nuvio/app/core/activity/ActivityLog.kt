package com.nuvio.app.core.activity

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.time.TimeSource

/**
 * A plain-language diary of what the user did in the app and how long each
 * step took: app opened, screen/tab opened, title page loaded, streams
 * loaded, stream picked, playback started, buffering stalls.
 *
 * It exists so "yeh slow kyun hai" can be answered from evidence instead of
 * guessing. Entries stay on this device: an in-memory list for the settings
 * viewer, plus an optional file sink the desktop app installs (Documents).
 * Links are stripped before anything is recorded, so stream URLs and tokens
 * never land in the log.
 */
object ActivityLog {
    private const val MAX_ENTRIES = 5000
    private const val MAX_MESSAGE_CHARS = 400

    private val origin = TimeSource.Monotonic.markNow()
    private val lock = Any()
    private val _entries = MutableStateFlow<List<String>>(emptyList())
    val entries: StateFlow<List<String>> = _entries.asStateFlow()

    /** Optional durable sink (desktop file). Receives each formatted line. */
    @Volatile
    var sink: ((String) -> Unit)? = null

    /** Optional hook run when the user clears the log (desktop file). */
    @Volatile
    var clearSink: (() -> Unit)? = null

    /** When the current stream was picked, for "play hone me kitna time laga". */
    @Volatile
    private var streamSelectedAtMs: Long? = null

    fun nowMs(): Long = origin.elapsedNow().inWholeMilliseconds

    private val lastThrottledAtMs = mutableMapOf<String, Long>()

    /** For things that fire many times a second (sliders, scrolling). */
    fun logThrottled(key: String, category: String, message: String, minIntervalMs: Long = 1_500L) {
        val now = nowMs()
        synchronized(lock) {
            val last = lastThrottledAtMs[key]
            if (last != null && now - last < minIntervalMs) return
            lastThrottledAtMs[key] = now
        }
        log(category, message)
    }

    fun log(category: String, message: String) {
        val line = formatActivityLine(nowMs(), category, message)
        synchronized(lock) {
            _entries.value = (_entries.value + line).takeLast(MAX_ENTRIES)
        }
        runCatching { sink?.invoke(line) }
    }

    /** Records a finished step with how long it took, e.g. a page or stream load. */
    fun logTimed(category: String, message: String, startedAtMs: Long) {
        val tookMs = (nowMs() - startedAtMs).coerceAtLeast(0L)
        log(category, "$message (${formatDurationMs(tookMs)})")
    }

    /** Label of the source that is actually playing now, for log lines. */
    @Volatile
    var currentSourceLabel: String? = null

    @Volatile
    private var currentSourceSinceMs: Long? = null

    /**
     * Records every source change with who did it (user click, auto-switch,
     * fallback) and how long the previous source actually played, so the
     * log always answers "kon sa stream chala, kitni der, fir kisne badla".
     */
    fun sourceChanged(newLabel: String, how: String) {
        val previous = currentSourceLabel
        val since = currentSourceSinceMs
        if (previous != null && since != null && previous != newLabel) {
            log(
                "Stream",
                "Previous source played ${formatDurationMs((nowMs() - since).coerceAtLeast(0L))}: $previous",
            )
        }
        currentSourceLabel = newLabel
        currentSourceSinceMs = nowMs()
        markStreamSelected()
        log("Stream", "Now playing source ($how): $newLabel")
    }

    fun markStreamSelected() {
        streamSelectedAtMs = nowMs()
    }

    /** Milliseconds since the stream was picked, once; null after that. */
    fun consumeStreamStartMs(): Long? {
        val selectedAt = streamSelectedAtMs ?: return null
        streamSelectedAtMs = null
        return (nowMs() - selectedAt).coerceAtLeast(0L)
    }

    fun clear() {
        synchronized(lock) { _entries.value = emptyList() }
        runCatching { clearSink?.invoke() }
        log("Log", "Activity log cleared")
    }

    /** Desktop installs this to return the whole log file, not just memory. */
    @Volatile
    var fullTextHook: (() -> String?)? = null

    fun asText(): String =
        fullTextHook?.invoke()?.takeIf { it.isNotBlank() }
            ?: _entries.value.joinToString("\n")
}

private val ACTIVITY_URL_REGEX = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
private val ACTIVITY_TOKEN_REGEX = Regex("""(?i)(token|api[_-]?key|password|secret)=\S+""")

internal fun sanitizeActivityMessage(message: String): String =
    message
        .replace(ACTIVITY_URL_REGEX, "[link]")
        .replace(ACTIVITY_TOKEN_REGEX, "$1=[hidden]")
        .replace(Regex("""\s+"""), " ")
        .trim()
        .take(400)

internal fun formatDurationMs(durationMs: Long): String = when {
    durationMs < 1_000L -> "${durationMs}ms"
    durationMs < 60_000L -> {
        val tenths = durationMs / 100L
        "${tenths / 10}.${tenths % 10}s"
    }
    else -> "${durationMs / 60_000L}m ${(durationMs % 60_000L) / 1_000L}s"
}

internal fun formatActivityLine(elapsedMs: Long, category: String, message: String): String {
    val totalSeconds = elapsedMs / 1_000L
    fun two(value: Long): String = value.toString().padStart(2, '0')
    val clock = "${two(totalSeconds / 3_600L)}:${two((totalSeconds % 3_600L) / 60L)}:${two(totalSeconds % 60L)}"
    return "[$clock] [$category] ${sanitizeActivityMessage(message)}"
}
