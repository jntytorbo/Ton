package com.example.ui.screens

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Tactile spring press scale applied cleanly in GPU [graphicsLayer] with 0 recompositions
 * on child trees.
 */
@Composable
internal fun Modifier.pressSpring(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = 0.965f,
    restingScale: Float = 1f
): Modifier {
    val isPressed by interactionSource.collectIsPressedAsState()
    val scaleState = animateFloatAsState(
        targetValue = if (isPressed) pressedScale else restingScale,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "press_spring"
    )
    return this.graphicsLayer {
        val s = scaleState.value
        scaleX = s
        scaleY = s
    }
}

/**
 * Smooth GPU-only elastic boundary overscroll stretch for scrollable containers.
 *
 * - Reads stretch state exclusively inside [graphicsLayer] (0 recompositions during scroll/drag).
 * - Leaves [allowStartStretch] disabled inside PullToRefreshBox so pull-to-refresh gestures
 *   receive unconsumed top overscroll deltas cleanly.
 * - Springs back smoothly when the user releases or the fling finishes.
 */
internal fun Modifier.elasticOverscroll(
    scrollableState: ScrollableState,
    isHorizontal: Boolean = false,
    allowStartStretch: Boolean = true,
    allowEndStretch: Boolean = true,
    maxStretchScaleDelta: Float = if (isHorizontal) 0.042f else 0.032f
): Modifier = composed {
    val coroutineScope = rememberCoroutineScope()
    val density = LocalDensity.current
    val maxDragPx = remember(density) { with(density) { 140.dp.toPx() } }
    val stretchPxState = remember { mutableFloatStateOf(0f) }
    var releaseJob by remember { mutableStateOf<Job?>(null) }

    fun launchSpringBack() {
        val start = stretchPxState.floatValue
        if (abs(start) <= 0.4f) {
            stretchPxState.floatValue = 0f
            return
        }
        releaseJob?.cancel()
        releaseJob = coroutineScope.launch {
            animate(
                initialValue = start,
                targetValue = 0f,
                animationSpec = spring(
                    dampingRatio = 0.72f,
                    stiffness = Spring.StiffnessMediumLow
                )
            ) { value, _ ->
                stretchPxState.floatValue = value
            }
            stretchPxState.floatValue = 0f
        }
    }

    LaunchedEffect(scrollableState.isScrollInProgress) {
        if (!scrollableState.isScrollInProgress && abs(stretchPxState.floatValue) > 0.4f) {
            launchSpringBack()
        }
    }

    val nestedScrollConnection = remember(allowStartStretch, allowEndStretch, isHorizontal, maxDragPx) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                val current = stretchPxState.floatValue
                if (abs(current) <= 0.4f) return Offset.Zero
                val delta = if (isHorizontal) available.x else available.y
                if (delta == 0f) return Offset.Zero

                if ((current > 0f && delta < 0f) || (current < 0f && delta > 0f)) {
                    releaseJob?.cancel()
                    val next = if (current > 0f) {
                        (current + delta * 0.7f).coerceAtLeast(0f)
                    } else {
                        (current + delta * 0.7f).coerceAtMost(0f)
                    }
                    val consumedDelta = (next - current) / 0.7f
                    stretchPxState.floatValue = next
                    return if (isHorizontal) Offset(consumedDelta, 0f) else Offset(0f, consumedDelta)
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                val delta = if (isHorizontal) available.x else available.y
                if (abs(delta) <= 0.1f) return Offset.Zero

                val canAccept = (delta > 0f && allowStartStretch) || (delta < 0f && allowEndStretch)
                if (!canAccept) return Offset.Zero

                releaseJob?.cancel()
                val current = stretchPxState.floatValue
                val currentRatio = (abs(current) / maxDragPx).coerceIn(0f, 1f)
                val resistance = 0.36f * (1f - currentRatio * 0.72f).coerceAtLeast(0.08f)
                val next = (current + delta * resistance).coerceIn(-maxDragPx, maxDragPx)
                stretchPxState.floatValue = next
                return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                launchSpringBack()
                return Velocity.Zero
            }
        }
    }

    this
        .nestedScroll(nestedScrollConnection)
        .graphicsLayer {
            val raw = stretchPxState.floatValue
            if (abs(raw) <= 0.4f) {
                scaleX = 1f
                scaleY = 1f
                return@graphicsLayer
            }
            val normalized = (abs(raw) / maxDragPx).coerceIn(0f, 1f)
            val eased = 1f - (1f - normalized) * (1f - normalized)
            val deltaScale = eased * maxStretchScaleDelta
            if (isHorizontal) {
                scaleX = 1f + deltaScale
                scaleY = 1f - (deltaScale * 0.14f)
                transformOrigin = TransformOrigin(if (raw > 0f) 0f else 1f, 0.5f)
            } else {
                scaleY = 1f + deltaScale
                scaleX = 1f - (deltaScale * 0.10f)
                transformOrigin = TransformOrigin(0.5f, if (raw > 0f) 0f else 1f)
            }
        }
}
