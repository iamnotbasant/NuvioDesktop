package com.nuvio.app.features.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.activity.ActivityLog
import com.nuvio.app.core.activity.formatDurationMs
import com.nuvio.app.features.p2p.P2pLoadingStatus
import com.nuvio.app.features.player.skip.NextEpisodeCard
import com.nuvio.app.features.player.skip.NextEpisodeInfo
import com.nuvio.app.features.player.skip.SkipIntroButton
import com.nuvio.app.features.player.skip.SkipInterval

@Composable
internal fun BoxScope.PlayerPlaybackOverlays(
    playerControlsLocked: Boolean,
    useLegacyLayout: Boolean,
    lockedOverlayVisible: Boolean,
    showRemainingTime: Boolean = false,
    playbackSnapshot: PlayerPlaybackSnapshot,
    displayedPositionMs: Long,
    metrics: PlayerLayoutMetrics,
    horizontalSafePadding: Dp,
    onUnlock: () -> Unit,
    showOpeningOverlay: Boolean,
    backdropArtwork: String?,
    logo: String?,
    title: String,
    onBackWithProgress: () -> Unit,
    openingLoadingMessage: String?,
    p2pInitialLoadingProgress: Float?,
    showP2pRebufferStats: Boolean,
    p2pRebufferMessage: String?,
    p2pRebufferProgress: Float?,
    currentGestureFeedback: GestureFeedbackState?,
    renderedGestureFeedback: GestureFeedbackState?,
    initialLoadCompleted: Boolean,
    pausedOverlayVisible: Boolean,
    activeSkipInterval: SkipInterval?,
    skipsToPostCredits: Boolean,
    skipIntervalDismissed: Boolean,
    controlsVisible: Boolean,
    onSkipInterval: (SkipInterval) -> Unit,
    onDismissSkipInterval: () -> Unit,
    sliderEdgePadding: Dp,
    overlayBottomPadding: Dp,
    isSeries: Boolean,
    nextEpisodeInfo: NextEpisodeInfo?,
    showNextEpisodeCard: Boolean,
    nextEpisodeAutoPlaySearching: Boolean,
    nextEpisodeAutoPlaySourceName: String?,
    nextEpisodeAutoPlayCountdown: Int?,
    blurUnwatchedEpisodes: Boolean,
    onPlayNextEpisode: () -> Unit,
    onDismissNextEpisode: () -> Unit,
    stillWatchingCountdown: Int?,
    onContinueStillWatching: () -> Unit,
    onExitStillWatching: () -> Unit,
    errorMessage: String?,
    onPlayWithoutAudio: (() -> Unit)? = null,
    onDismissError: () -> Unit,
) {

    // Activity log: playback start time and buffering stalls, so a slow
    // "Starting stream..." shows up as a number instead of a feeling.
    var activityWasLoading by remember(title) { mutableStateOf(false) }
    var activityWasPlaying by remember(title) { mutableStateOf(false) }
    var activityStallStartedAtMs by remember(title) { mutableStateOf<Long?>(null) }
    var activityFirstPlayLogged by remember(title) { mutableStateOf(false) }
    LaunchedEffect(
        playbackSnapshot.isLoading,
        playbackSnapshot.isPlaying,
        playbackSnapshot.isEnded,
        errorMessage,
        title,
    ) {
        val loading = playbackSnapshot.isLoading
        val playing = playbackSnapshot.isPlaying
        if (loading && !activityWasLoading) {
            if (activityFirstPlayLogged) {
                activityStallStartedAtMs = ActivityLog.nowMs()
                ActivityLog.log("Player", "Buffering started for '$title'")
            } else {
                ActivityLog.log("Player", "Loading stream for '$title' (Starting stream...)")
            }
        }
        if (playing && !activityWasPlaying) {
            if (!activityFirstPlayLogged) {
                activityFirstPlayLogged = true
                val startMs = ActivityLog.consumeStreamStartMs()
                ActivityLog.log(
                    "Player",
                    "Playback started for '$title' on source: ${ActivityLog.currentSourceLabel ?: "unknown"}" +
                        (startMs?.let { " (${formatDurationMs(it)} after picking the stream)" } ?: ""),
                )
            } else {
                val stallStart = activityStallStartedAtMs
                if (stallStart != null) {
                    activityStallStartedAtMs = null
                    ActivityLog.logTimed("Player", "Buffering ended, playing again", stallStart)
                } else {
                    ActivityLog.log("Player", "Resumed '$title'")
                }
            }
        }
        if (!playing && activityWasPlaying && !loading && !playbackSnapshot.isEnded) {
            ActivityLog.log("Player", "Paused '$title'")
        }
        if (playbackSnapshot.isEnded) {
            ActivityLog.log("Player", "Finished '$title'")
        }
        if (!errorMessage.isNullOrBlank()) {
            ActivityLog.log("Player", "Playback error for '$title': $errorMessage")
        }
        activityWasLoading = loading
        activityWasPlaying = playing
    }

    var activityLastPositionMs by remember(title) { mutableStateOf<Long?>(null) }
    var activityLastPositionAtMs by remember(title) { mutableStateOf(0L) }
    var activityLastPlaybackSpeed by remember(title) { mutableStateOf<Float?>(null) }
    LaunchedEffect(playbackSnapshot.positionMs, playbackSnapshot.playbackSpeed, title) {
        val positionMs = playbackSnapshot.positionMs
        val nowMs = ActivityLog.nowMs()
        val lastPosition = activityLastPositionMs
        if (lastPosition != null && playbackSnapshot.isPlaying && !activityWasLoading) {
            val expectedMs = lastPosition + (nowMs - activityLastPositionAtMs)
            val jumpMs = positionMs - expectedMs
            if (kotlin.math.abs(jumpMs) > 4_000L) {
                ActivityLog.log(
                    "Player",
                    "Seeked ${if (jumpMs > 0) "forward" else "back"} " +
                        "${formatDurationMs(kotlin.math.abs(jumpMs))} " +
                        "(now at ${formatDurationMs(positionMs)} of ${formatDurationMs(playbackSnapshot.durationMs)})",
                )
            }
        }
        activityLastPositionMs = positionMs
        activityLastPositionAtMs = nowMs
        val speed = playbackSnapshot.playbackSpeed
        val lastSpeed = activityLastPlaybackSpeed
        if (lastSpeed != null && speed != lastSpeed && speed > 0f) {
            ActivityLog.log("Player", "Playback speed changed to ${speed}x")
        }
        if (speed > 0f) activityLastPlaybackSpeed = speed
    }
    LaunchedEffect(controlsVisible, title) {
        if (controlsVisible) {
            ActivityLog.logThrottled("controls-hover", "Player", "Player controls shown (hover)", 5_000L)
        }
    }

    AnimatedVisibility(
        visible = playerControlsLocked && lockedOverlayVisible,
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        LockedPlayerOverlay(
            playbackSnapshot = playbackSnapshot,
            displayedPositionMs = displayedPositionMs,
            metrics = metrics,
            horizontalSafePadding = horizontalSafePadding,
            onUnlock = onUnlock,
            useLegacyLayout = useLegacyLayout,
            showRemainingTime = showRemainingTime,
            modifier = Modifier.fillMaxSize(),
        )
    }

    AnimatedVisibility(
        visible = showOpeningOverlay,
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        OpeningOverlay(
            artwork = backdropArtwork,
            logo = logo,
            title = title,
            onBack = onBackWithProgress,
            horizontalSafePadding = horizontalSafePadding,
            modifier = Modifier.fillMaxSize(),
            message = openingLoadingMessage,
            progress = p2pInitialLoadingProgress,
        )
    }

    DesktopNetworkStatusPill(
        playbackSnapshot = playbackSnapshot,
        controlsVisible = controlsVisible,
        modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(top = 72.dp, end = 16.dp),
    )

    P2pLoadingStatus(
        visible = showP2pRebufferStats && errorMessage == null,
        message = p2pRebufferMessage,
        progress = p2pRebufferProgress,
        modifier = Modifier
            .align(Alignment.Center)
            .padding(top = 58.dp),
    )

    PlayerGestureOverlay(
        currentFeedback = currentGestureFeedback,
        renderedFeedback = renderedGestureFeedback,
        useLegacyLayout = useLegacyLayout,
        horizontalSafePadding = horizontalSafePadding,
        horizontalPadding = metrics.horizontalPadding,
    )

    if (!playerControlsLocked) {
        val skipButtonBottomPadding by animateDpAsState(
            targetValue = if (controlsVisible) {
                overlayBottomPadding + 16.dp
            } else {
                playerTimelineBottomInsets(metrics).asPaddingValues().calculateBottomPadding() + 16.dp
            },
            animationSpec = tween(durationMillis = 200),
            label = "skipButtonBottomPadding",
        )
        SkipIntroButton(
            interval = if (!initialLoadCompleted || (pausedOverlayVisible && !controlsVisible)) null else activeSkipInterval,
            skipsToPostCredits = skipsToPostCredits,
            dismissed = skipIntervalDismissed,
            controlsVisible = controlsVisible,
            onSkip = {
                activeSkipInterval?.let(onSkipInterval)
            },
            onDismiss = onDismissSkipInterval,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = sliderEdgePadding, bottom = skipButtonBottomPadding),
        )
    }

    if (isSeries && (!playerControlsLocked || stillWatchingCountdown != null)) {
        NextEpisodeCard(
            nextEpisode = nextEpisodeInfo,
            visible = showNextEpisodeCard || nextEpisodeAutoPlaySearching || nextEpisodeAutoPlayCountdown != null ||
                stillWatchingCountdown != null,
            isAutoPlaySearching = nextEpisodeAutoPlaySearching,
            autoPlaySourceName = nextEpisodeAutoPlaySourceName,
            autoPlayCountdownSec = nextEpisodeAutoPlayCountdown,
            stillWatchingCountdownSec = stillWatchingCountdown,
            blurred = blurUnwatchedEpisodes && nextEpisodeInfo?.isWatched == false,
            onPlayNext = if (stillWatchingCountdown != null) onContinueStillWatching else onPlayNextEpisode,
            onDismiss = if (stillWatchingCountdown != null) onExitStillWatching else onDismissNextEpisode,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = sliderEdgePadding, bottom = overlayBottomPadding),
        )
    }

    if (errorMessage != null) {
        ErrorModal(
            message = errorMessage,
            onPlayWithoutAudio = onPlayWithoutAudio,
            onDismiss = onDismissError,
        )
    }
}
