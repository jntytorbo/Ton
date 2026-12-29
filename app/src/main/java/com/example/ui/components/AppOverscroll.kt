package com.example.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.ScrollableState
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
 * Unified GPU-only elastic boundary overscroll stretch for scrollable containers across the app.
 *
 * - Reads stretch state exclusively inside [graphicsLayer] (0 recompositions during scroll/drag).
 * - Uses quadratic easing and damped drag resistance so pulling at edges feels plush & controlled.
 * - Absorbs residual fling velocity in [NestedScrollConnection.onPostFling] for a soft cushioned bounce
 *   when scrolling quickly into list boundaries, then springs smoothly back to rest.
 * - Pass `allowStartStretch = false` inside `PullToRefreshBox` so top pull-to-refresh gestures remain
 *   100% immediate and conflict-free.
 */
fun Modifier.appElasticOverscroll(
    scrollableState: ScrollableState,
    isHorizontal: Boolean = false,
    allowStartStretch: Boolean = true,
    allowEndStretch: Boolean = true,
    maxStretchScaleDelta: Float = if (isHorizontal) 0.042f else 0.032f,
    clipToBounds: Boolean = false
): Modifier = composed {
    if (!allowStartStretch && !allowEndStretch) return@composed this

    val coroutineScope = rememberCoroutineScope()
    val density = LocalDensity.current
    val maxDragPx = remember(density) { with(density) { 140.dp.toPx() } }
    val stretchPxState = remember { mutableFloatStateOf(0f) }
    var releaseJob by remember { mutableStateOf<Job?>(null) }

    fun launchSpringBack(initialVelocityPx: Float = 0f) {
        val start = stretchPxState.floatValue
        if (abs(start) <= 0.4f && abs(initialVelocityPx) <= 10f) {
            stretchPxState.floatValue = 0f
            return
        }
        releaseJob?.cancel()
        releaseJob = coroutineScope.launch {
            animate(
                initialValue = start,
                targetValue = 0f,
                initialVelocity = initialVelocityPx,
                animationSpec = spring(
                    dampingRatio = 0.72f,
                    stiffness = Spring.StiffnessMediumLow
                )
            ) { value, _ ->
                stretchPxState.floatValue = value.coerceIn(-maxDragPx, maxDragPx)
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
                val residualVel = if (isHorizontal) available.x else available.y
                val canBounce = (residualVel > 280f && allowStartStretch) || (residualVel < -280f && allowEndStretch)
                val current = stretchPxState.floatValue
                val bounceVel = if (canBounce && abs(current) < maxDragPx * 0.55f) {
                    (residualVel * 0.085f).coerceIn(-maxDragPx * 5.2f, maxDragPx * 5.2f)
                } else {
                    0f
                }
                launchSpringBack(initialVelocityPx = bounceVel)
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
                clip = clipToBounds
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
            clip = clipToBounds
        }
}
