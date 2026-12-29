package com.nuvio.app.features.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.activity.ActivityLog
import com.nuvio.app.features.p2p.formatP2pMegabytes
import com.nuvio.app.features.p2p.formatP2pSpeed
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.player_network_buffered_ahead
import nuvio.composeapp.generated.resources.player_network_downloaded
import nuvio.composeapp.generated.resources.player_network_parallel_active
import nuvio.composeapp.generated.resources.player_network_parallel_checking
import nuvio.composeapp.generated.resources.player_network_parallel_hls_dash
import nuvio.composeapp.generated.resources.player_network_parallel_off
import nuvio.composeapp.generated.resources.player_network_parallel_server_no_range
import nuvio.composeapp.generated.resources.player_network_parallel_torrent
import nuvio.composeapp.generated.resources.player_network_parallel_unsupported
import org.jetbrains.compose.resources.stringResource

/**
 * What Parallel Connections is actually doing for the stream that is playing
 * right now on desktop. The setting alone does not say this: torrent and
 * HLS/DASH streams can never use it, and some servers refuse range requests,
 * so playback silently falls back to a single connection. Publishing the real
 * state lets the player say so instead of leaving the user guessing.
 */
enum class ParallelPlaybackState {
    /** The stream is being probed; not decided yet. */
    Checking,

    /** The user has Parallel Connections turned off. */
    Off,

    /** Parallel range downloads are running for this stream. */
    Active,

    /** HLS/DASH: segments are already fetched separately, buffer only. */
    HlsOrDash,

    /** Torrent/P2P or a local engine stream, buffer only. */
    TorrentOrLocal,

    /** Separate audio, DRM, or another stream shape the proxy cannot take. */
    Unsupported,

    /** The server does not answer range requests, so one connection it is. */
    ServerNoRange,
}

data class DesktopNetworkStatus(
    val parallelState: ParallelPlaybackState,
    val connectionCount: Int = 0,
    /** Upstream download speed through the parallel proxy; 0 when not active. */
    val downloadBytesPerSec: Long = 0L,
    /** Total bytes fetched through the parallel proxy for this stream. */
    val downloadedBytes: Long = 0L,
    /** Host the stream comes from; used to log the Parallel check once per source. */
    val sourceTag: String? = null,
)

/**
 * Live desktop network status for the player UI. Only the desktop player
 * publishes here; on other platforms it stays null and nothing is shown.
 */
object DesktopNetworkStatusRepository {
    private var stateSinceMs: Long? = null
    private val checkedSourceTags = mutableSetOf<String>()
    private var activeSinceMs: Long? = null
    private var activeStartBytes: Long = 0L
    private val _status = MutableStateFlow<DesktopNetworkStatus?>(null)
    val status: StateFlow<DesktopNetworkStatus?> = _status.asStateFlow()

    fun publish(status: DesktopNetworkStatus?) {
        val previous = _status.value
        _status.value = status
        if (status != null && status.parallelState == ParallelPlaybackState.Active) {
            ActivityLog.logThrottled(
                "download-speed",
                "Player",
                "Download speed ${formatP2pSpeed(status.downloadBytesPerSec)}, " +
                    "loaded ${formatP2pMegabytes(status.downloadedBytes)} so far",
                5_000L,
            )
        }
        val repeatCheck = status != null &&
            status.parallelState == ParallelPlaybackState.Checking &&
            status.sourceTag != null && status.sourceTag in checkedSourceTags
        if (status != null && status.parallelState == ParallelPlaybackState.Checking &&
            status.sourceTag != null
        ) {
            checkedSourceTags += status.sourceTag
        }
        if (status != null && status.parallelState != previous?.parallelState && !repeatCheck) {
            val nowMs = ActivityLog.nowMs()
            val previousSince = stateSinceMs
            if (previous != null && previousSince != null) {
                val seconds = (nowMs - previousSince) / 1000L
                ActivityLog.log(
                    "Player",
                    "Parallel state '${previous.parallelState}' lasted ${seconds}s" +
                        if (previous.parallelState == ParallelPlaybackState.Active) {
                            ", downloaded " +
                                formatP2pMegabytes(
                                    (status.downloadedBytes - activeStartBytes).coerceAtLeast(0L),
                                ) + " in that time"
                        } else {
                            ""
                        },
                )
            }
            stateSinceMs = nowMs
            if (status.parallelState == ParallelPlaybackState.Active) {
                activeSinceMs = nowMs
                activeStartBytes = status.downloadedBytes
            }
            ActivityLog.log(
                "Player",
                when (status.parallelState) {
                    ParallelPlaybackState.Active ->
                        "Parallel ON (${status.connectionCount} connections) for this stream"
                    ParallelPlaybackState.Checking -> "Checking whether Parallel can run for this stream"
                    ParallelPlaybackState.Off -> "Parallel is OFF in settings"
                    ParallelPlaybackState.HlsOrDash -> "HLS/DASH stream: Parallel not used, buffer only"
                    ParallelPlaybackState.TorrentOrLocal -> "Torrent/local stream: Parallel not used, buffer only"
                    ParallelPlaybackState.Unsupported -> "Stream shape unsupported for Parallel, buffer only"
                    ParallelPlaybackState.ServerNoRange -> "Server refused Parallel, buffer only"
                },
            )
        }
    }

    fun clear() {
        _status.value = null
    }
}

@Composable
internal fun parallelPlaybackStateLabel(status: DesktopNetworkStatus): String = when (status.parallelState) {
    ParallelPlaybackState.Checking -> stringResource(Res.string.player_network_parallel_checking)
    ParallelPlaybackState.Off -> stringResource(Res.string.player_network_parallel_off)
    ParallelPlaybackState.Active -> stringResource(
        Res.string.player_network_parallel_active,
        status.connectionCount,
    )
    ParallelPlaybackState.HlsOrDash -> stringResource(Res.string.player_network_parallel_hls_dash)
    ParallelPlaybackState.TorrentOrLocal -> stringResource(Res.string.player_network_parallel_torrent)
    ParallelPlaybackState.Unsupported -> stringResource(Res.string.player_network_parallel_unsupported)
    ParallelPlaybackState.ServerNoRange -> stringResource(Res.string.player_network_parallel_server_no_range)
}

/**
 * Small live pill over the video: whether Parallel is really on for this
 * stream (or why not), the download speed through it, and how many seconds
 * are buffered ahead. Shown while loading/buffering or paused, when the
 * user is actually wondering why the video is waiting.
 */
@Composable
internal fun DesktopNetworkStatusPill(
    playbackSnapshot: PlayerPlaybackSnapshot,
    controlsVisible: Boolean,
    modifier: Modifier = Modifier,
) {
    val status by DesktopNetworkStatusRepository.status.collectAsStateWithLifecycle()
    val current = status
    val visible = current != null &&
        (playbackSnapshot.isLoading || !playbackSnapshot.isPlaying || controlsVisible)
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier,
    ) {
        if (current == null) return@AnimatedVisibility
        val bufferedAheadSecs = ((playbackSnapshot.bufferedPositionMs - playbackSnapshot.positionMs) / 1000L)
            .coerceAtLeast(0L)
        Row(
            modifier = Modifier
                .background(
                    color = Color.Black.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(999.dp),
                )
                .padding(horizontal = 10.dp, vertical = 5.dp),
        ) {
            // Kept tiny on purpose: just speed + buffered seconds. The full
            // detail (Parallel state, MB loaded) lives in stream info + log.
            val label = when (current.parallelState) {
                ParallelPlaybackState.Active -> "↓ ${formatP2pSpeed(current.downloadBytesPerSec)}"
                ParallelPlaybackState.Checking -> "…"
                ParallelPlaybackState.Off -> "Parallel OFF"
                else -> "Buffer only"
            }
            Text(
                text = label,
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = " · ${bufferedAheadSecs}s",
                color = Color.White.copy(alpha = 0.78f),
                fontSize = 11.sp,
            )
        }
    }
}
