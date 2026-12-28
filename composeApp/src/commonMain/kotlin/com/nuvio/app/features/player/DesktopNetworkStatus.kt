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
)

/**
 * Live desktop network status for the player UI. Only the desktop player
 * publishes here; on other platforms it stays null and nothing is shown.
 */
object DesktopNetworkStatusRepository {
    private val _status = MutableStateFlow<DesktopNetworkStatus?>(null)
    val status: StateFlow<DesktopNetworkStatus?> = _status.asStateFlow()

    fun publish(status: DesktopNetworkStatus?) {
        val previous = _status.value
        _status.value = status
        if (status != null && status.parallelState != previous?.parallelState) {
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
                    color = Color.Black.copy(alpha = 0.7f),
                    shape = RoundedCornerShape(8.dp),
                )
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Text(
                text = parallelPlaybackStateLabel(current),
                color = if (current.parallelState == ParallelPlaybackState.Active) {
                    Color(0xFF4CAF50)
                } else {
                    Color.White
                },
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
            )
            if (current.parallelState == ParallelPlaybackState.Active) {
                Text(
                    text = " · ↓ ${formatP2pSpeed(current.downloadBytesPerSec)}",
                    color = Color.White,
                    fontSize = 11.sp,
                )
                if (current.downloadedBytes > 0L) {
                    Text(
                        text = " · " + stringResource(
                            Res.string.player_network_downloaded,
                            formatP2pMegabytes(current.downloadedBytes),
                        ),
                        color = Color.White.copy(alpha = 0.78f),
                        fontSize = 11.sp,
                    )
                }
            }
            Text(
                text = " · " + stringResource(Res.string.player_network_buffered_ahead, bufferedAheadSecs),
                color = Color.White.copy(alpha = 0.78f),
                fontSize = 11.sp,
            )
        }
    }
}
