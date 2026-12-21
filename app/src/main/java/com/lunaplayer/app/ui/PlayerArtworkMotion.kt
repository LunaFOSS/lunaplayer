package com.lunaplayer.app.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.lunaplayer.app.data.Track
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

internal data class AnimatedPlayerTrack(val track: Track, val index: Int, val requestedDirection: Int?)

private fun trackSlideDirection(initial: AnimatedPlayerTrack, target: AnimatedPlayerTrack, queueSize: Int): Int =
    target.requestedDirection ?: when {
        target.index == 0 && initial.index == queueSize - 1 -> 1
        queueSize >= 3 && initial.index == 0 && target.index == queueSize - 1 -> -1
        target.index < initial.index -> -1
        else -> 1
    }

@Composable
internal fun AnimatedArtwork(track: AnimatedPlayerTrack, queueSize: Int,
    artwork: @Composable (Track, Modifier) -> Unit, gesture: ArtworkGesture, modifier: Modifier, motion: String = "expressive") {
    val horizontal = gesture.horizontal
    Box(modifier.clipToBounds().testTag("player-artwork")) {
        val commit = gesture.commit.value
        if (commit != null && motion != "off") {
            SwipeTrackContent(track, gesture, metadata = false, modifier = Modifier.fillMaxSize().testTag("player-artwork-motion")) { displayed, _ ->
                Box(Modifier.fillMaxSize().testTag("player-cover:${displayed.id}")) { artwork(displayed, Modifier.fillMaxSize()) }
            }
        } else AnimatedContent(track, Modifier.fillMaxSize().graphicsLayer {
            translationX = horizontal.value
            val scale = 1f - .045f * (abs(translationX) / size.width.coerceAtLeast(1f)).coerceAtMost(1f)
            scaleX = scale
            scaleY = scale
        }.testTag("player-artwork-motion"), contentKey = { it.track.id },
            transitionSpec = {
                val direction = trackSlideDirection(initialState, targetState, queueSize)
                if (motion == "off") EnterTransition.None togetherWith ExitTransition.None
                else if (motion == "subtle")
                    (slideInHorizontally(tween(420, easing = FastOutSlowInEasing)) { direction * it / 5 } +
                        fadeIn(tween(180))) togetherWith
                        (slideOutHorizontally(tween(420, easing = FastOutSlowInEasing)) { -direction * it / 5 } +
                            fadeOut(tween(180)))
                else (slideInHorizontally(tween(420, easing = FastOutSlowInEasing)) { direction * it } +
                    fadeIn(tween(260)) + scaleIn(tween(420), initialScale = .92f)) togetherWith
                    (slideOutHorizontally(tween(420, easing = FastOutSlowInEasing)) { -direction * it } +
                        fadeOut(tween(320)) + scaleOut(tween(420), targetScale = .92f))
            }, label = "Track artwork") { displayed ->
                Box(Modifier.fillMaxSize().testTag("player-cover:${displayed.track.id}")) {
                    artwork(displayed.track, Modifier.fillMaxSize())
                }
            }
    }
}

@Composable
internal fun AnimatedPlayerMetadata(track: AnimatedPlayerTrack, queueSize: Int, gesture: ArtworkGesture,
    modifier: Modifier = Modifier, motion: String = "expressive", content: @Composable (Track, Boolean) -> Unit) {
    val horizontal = gesture.horizontal
    Box(modifier.clipToBounds()) {
        if (gesture.commit.value != null && motion != "off") {
            SwipeTrackContent(track, gesture, metadata = true, modifier = Modifier.fillMaxWidth(), content = content)
        } else AnimatedContent(track, Modifier.fillMaxWidth().graphicsLayer { translationX = horizontal.value * .16f },
            contentKey = { it.track.id }, transitionSpec = {
                val direction = trackSlideDirection(initialState, targetState, queueSize)
                if (motion == "off") EnterTransition.None togetherWith ExitTransition.None
                else if (motion == "subtle")
                    (slideInHorizontally(tween(420, easing = FastOutSlowInEasing)) { direction * it / 12 } +
                        fadeIn(tween(180))) togetherWith
                        (slideOutHorizontally(tween(420, easing = FastOutSlowInEasing)) { -direction * it / 12 } +
                            fadeOut(tween(180)))
                else (slideInHorizontally(tween(420, easing = FastOutSlowInEasing)) { direction * it / 3 } +
                    fadeIn(tween(280))) togetherWith
                    (slideOutHorizontally(tween(320, easing = FastOutSlowInEasing)) { -direction * it / 3 } +
                        fadeOut(tween(180)))
            }, label = "Track metadata") { displayed ->
            val active = displayed.track.id == track.track.id
            // Outgoing text remains visible during the slide, but its old labels must not
            // expose actions bound to the newly acknowledged playback track.
            Box(Modifier.fillMaxWidth().then(if (active) Modifier else Modifier.clearAndSetSemantics {})) {
                content(displayed.track, active)
            }
        }
    }
}

/** A committed swipe has one clock. Track acknowledgement supplies the incoming cover
 * without replacing or restarting the finger's departure animation. */
@Composable
private fun SwipeTrackContent(track: AnimatedPlayerTrack, gesture: ArtworkGesture, metadata: Boolean,
    modifier: Modifier, content: @Composable (Track, Boolean) -> Unit) {
    val commit = gesture.commit.value ?: return
    val acknowledged = track.track.id != commit.source.track.id
    val incomingAlpha by animateFloatAsState(if (acknowledged) 1f else 0f,
        tween(90), label = "Swipe acknowledgement")
    Box(modifier) {
        if (commit.outgoingVisible) Box(Modifier.matchParentSize().graphicsLayer {
            val progress = ((abs(gesture.horizontal.value) - abs(commit.startOffset)) /
                (commit.width - abs(commit.startOffset)).coerceAtLeast(1f)).coerceIn(0f, 1f)
            translationX = gesture.horizontal.value * if (metadata) .16f else 1f
            if (metadata || commit.subtle) alpha = 1f - progress
            if (!metadata) {
                scaleX = 1f - .045f * (abs(gesture.horizontal.value) / commit.artworkWidth).coerceIn(0f, 1f)
                scaleY = scaleX
            }
        }.then(if (acknowledged) Modifier.clearAndSetSemantics {} else Modifier)) {
            content(commit.source.track, !acknowledged)
        }
        // This sizing layer keeps metadata height stable even before the native response.
        Box(Modifier.fillMaxWidth().graphicsLayer {
            translationX = (gesture.horizontal.value + commit.direction * commit.width) * if (metadata) .16f else 1f
            alpha = incomingAlpha
        }.then(if (acknowledged) Modifier else Modifier.clearAndSetSemantics {})) {
            if (acknowledged) content(track.track, true)
            else if (metadata) content(commit.source.track, false)
            else Spacer(Modifier.fillMaxSize())
        }
    }
}

internal data class ArtworkCommit(val source: AnimatedPlayerTrack, val direction: Int, val width: Float,
    val artworkWidth: Float, val startOffset: Float, val subtle: Boolean,
    val outgoingVisible: Boolean = true)

/** Only artwork owns navigation gestures, so scrubbing and transport buttons remain independent. */
@Composable
internal fun artworkGestures(track: AnimatedPlayerTrack, enabled: Boolean, previous: (Boolean) -> Unit, next: () -> Unit,
    onSwipeUp: () -> Unit, onSwipeDown: () -> Unit, downDismisses: Boolean = true, motion: String = "expressive",
    upEnabled: Boolean = true, downEnabled: Boolean = true,
    skipChangesTrack: (Int) -> Boolean = { true }, restartPrevious: () -> Boolean = { false }): ArtworkGesture {
    val onPrevious by rememberUpdatedState(previous)
    val onNext by rememberUpdatedState(next)
    val swipeUp by rememberUpdatedState(onSwipeUp)
    val swipeDown by rememberUpdatedState(onSwipeDown)
    val currentTrack by rememberUpdatedState(track)
    val changesTrack by rememberUpdatedState(skipChangesTrack)
    val shouldRestartPrevious by rememberUpdatedState(restartPrevious)
    val threshold = with(LocalDensity.current) { 48.dp.toPx() }
    val limit = with(LocalDensity.current) { 72.dp.toPx() }
    val translation = remember { mutableFloatStateOf(0f) }
    val horizontal = remember { mutableFloatStateOf(0f) }
    val restartProgress = remember { mutableFloatStateOf(0f) }
    val departing = remember { mutableStateOf(false) }
    val commit = remember { mutableStateOf<ArtworkCommit?>(null) }
    var departureFinished by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var settling by remember { mutableStateOf<Job?>(null) }
    suspend fun returnToRest() = coroutineScope {
        launch {
            Animatable(translation.floatValue).animateTo(0f,
                spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium)) {
                translation.floatValue = value
            }
        }
        launch {
            Animatable(restartProgress.floatValue).animateTo(0f, tween(160)) { restartProgress.floatValue = value }
        }
        launch {
            Animatable(horizontal.floatValue).animateTo(0f,
                spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium)) {
                horizontal.floatValue = value
            }
        }
    }
    fun settle() {
        settling?.cancel()
        settling = scope.launch { returnToRest() }
    }
    fun confirmRestart() {
        settling?.cancel()
        horizontal.floatValue = 0f
        settling = scope.launch {
            if (motion != "off") {
                Animatable(restartProgress.floatValue).animateTo(1f, tween(90)) { restartProgress.floatValue = value }
                delay(60)
                Animatable(1f).animateTo(0f, tween(180)) { restartProgress.floatValue = value }
            } else restartProgress.floatValue = 0f
        }
    }
    fun depart(swipe: ArtworkCommit, velocity: Float) {
        settling?.cancel()
        departureFinished = false
        settling = scope.launch {
            val target = -swipe.direction * swipe.width
            Animatable(horizontal.floatValue).animateTo(target,
                spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 260f, visibilityThreshold = .5f),
                initialVelocity = velocity) {
                // Extreme release velocities may overshoot the physical spring; a cover
                // that has left the viewport stays outside it instead of bouncing back.
                horizontal.floatValue = value.coerceIn(-swipe.width, swipe.width)
            }
            departureFinished = true
            if (currentTrack.track.id != swipe.source.track.id) {
                delay(90) // Let an acknowledgement fade finish before retiring its layers.
                commit.value = null
                horizontal.floatValue = 0f
            } else {
                // Queue boundaries and a rejected command eventually restore the source.
                delay(1_100)
                commit.value = null
                returnToRest()
            }
        }
    }
    LaunchedEffect(track.track.id) {
        val swipe = commit.value
        if (swipe != null && swipe.source.track.id != track.track.id && departureFinished) {
            // A genuinely late native response enters on its own, after the old cover
            // has fully departed. Never pull the outgoing cover back into view.
            val late = swipe.copy(outgoingVisible = false)
            commit.value = late
            horizontal.floatValue = -swipe.direction * swipe.width * .76f
            depart(late, -swipe.direction * swipe.width * 1.5f)
        }
    }
    LaunchedEffect(enabled) {
        if (!enabled && !departing.value) {
            commit.value = null
            settle()
        }
    }
    DisposableEffect(Unit) { onDispose { settling?.cancel() } }
    // Drag detection remains installed when disabled, so a swipe cannot become a tap.
    val modifier = Modifier.pointerInput(enabled, threshold, limit, downDismisses, motion, upEnabled, downEnabled) {
        var distance = Offset.Zero
        var horizontalDrag: Boolean? = null
        var horizontalStart = 0f
        var verticalStart = 0f
        var interruptedCommit: ArtworkCommit? = null
        var previousIntentTrack: String? = null
        var previousIntentRestarts = false
        var previousIntentChangesArtwork = true
        fun previousRestarts(): Boolean {
            // Freeze the decision once a backward drag is visible. An explicit native
            // command honors it even if playback crosses the configured threshold later.
            if (previousIntentTrack != currentTrack.track.id) {
                previousIntentTrack = currentTrack.track.id
                previousIntentRestarts = shouldRestartPrevious()
                previousIntentChangesArtwork = changesTrack(-1)
            }
            return previousIntentRestarts
        }
        fun cancelTentativeDrag() {
            val interrupted = interruptedCommit
            interruptedCommit = null
            if (interrupted != null && currentTrack.track.id == interrupted.source.track.id) {
                restartProgress.floatValue = 0f
                val resumed = interrupted.copy(startOffset = horizontal.floatValue)
                commit.value = resumed
                depart(resumed, -resumed.direction * resumed.width)
            } else settle()
        }
        val velocity = VelocityTracker()
        detectDragGestures(
            onDragStart = {
                settling?.cancel()
                interruptedCommit = commit.value?.takeIf { currentTrack.track.id == it.source.track.id }
                commit.value?.let { swipe ->
                    if (currentTrack.track.id != swipe.source.track.id)
                        horizontal.floatValue += swipe.direction * swipe.width
                }
                commit.value = null
                departing.value = false
                distance = Offset.Zero
                horizontalDrag = null
                horizontalStart = horizontal.floatValue
                previousIntentTrack = null
                restartProgress.floatValue = 0f
                verticalStart = translation.floatValue
                velocity.resetTracking()
            },
            onDragCancel = { distance = Offset.Zero; cancelTentativeDrag() },
            onDragEnd = {
                val dismiss = enabled && horizontalDrag == false && distance.y >= threshold && downEnabled
                val skip = enabled && horizontalDrag == true && abs(distance.x) >= threshold
                when {
                    dismiss && downDismisses -> {
                        departing.value = true
                        val releaseSpeed = velocity.calculateVelocity().y.coerceIn(0f, limit * 6f) * .35f
                        settling = scope.launch {
                            if (motion != "off") Animatable(translation.floatValue).animateTo(limit,
                                spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 240f),
                                initialVelocity = releaseSpeed) { translation.floatValue = value.coerceIn(0f, limit) }
                            delay(1_100)
                            departing.value = false
                            returnToRest()
                        }
                        swipeDown()
                    }
                    skip -> {
                        val direction = if (distance.x < 0) 1 else -1
                        interruptedCommit = null
                        val restart = direction < 0 && previousRestarts()
                        if (direction < 0 && (restart || !previousIntentChangesArtwork)) confirmRestart()
                        else if (motion != "off" && changesTrack(direction)) {
                            val artworkWidth = size.width.toFloat().coerceAtLeast(1f)
                            val width = artworkWidth * if (motion == "subtle") .2f else 1f
                            val swipe = ArtworkCommit(currentTrack, direction, width, artworkWidth,
                                horizontal.floatValue, motion == "subtle")
                            commit.value = swipe
                            val measured = abs(velocity.calculateVelocity().x) * if (motion == "subtle") .2f else .8f
                            val speed = measured.coerceIn(width * .6f, width * 6f)
                            depart(swipe, -direction * speed)
                        } else settle()
                        if (direction > 0) onNext() else onPrevious(restart)
                    }
                    else -> {
                        if (dismiss) swipeDown()
                        else if (enabled && horizontalDrag == false && distance.y <= -threshold && upEnabled) swipeUp()
                        cancelTentativeDrag()
                    }
                }
            },
            onDrag = { change, amount ->
                change.consume()
                change.historical.forEach { velocity.addPosition(it.uptimeMillis, it.position) }
                velocity.addPosition(change.uptimeMillis, change.position)
                distance += amount
                if (horizontalDrag == null) horizontalDrag = abs(distance.x) > abs(distance.y)
                val stationaryPrevious = enabled && horizontalDrag == true && distance.x > 0f &&
                    (previousRestarts() || !previousIntentChangesArtwork)
                if (stationaryPrevious) horizontalStart = 0f
                restartProgress.floatValue = if (stationaryPrevious && motion != "off") (distance.x / threshold).coerceIn(0f, 1f) else 0f
                val horizontalLimit = size.width * if (motion == "subtle") .17f else .85f
                horizontal.floatValue = if (enabled && horizontalDrag == true && motion != "off" && !stationaryPrevious)
                    (horizontalStart + distance.x * (if (motion == "subtle") .2f else .8f))
                        .coerceIn(-horizontalLimit, horizontalLimit) else 0f
                translation.floatValue = if (enabled && horizontalDrag == false && downEnabled && motion != "off")
                    (verticalStart + distance.y * .35f).coerceIn(0f, limit) else 0f
            },
        )
    }
    return ArtworkGesture(modifier, translation, horizontal, limit, departing, commit, restartProgress)
}

internal data class ArtworkGesture(val modifier: Modifier, val translation: State<Float>,
    val horizontal: State<Float>, val limit: Float, val departing: State<Boolean>, val commit: State<ArtworkCommit?>,
    val restartProgress: State<Float>)
