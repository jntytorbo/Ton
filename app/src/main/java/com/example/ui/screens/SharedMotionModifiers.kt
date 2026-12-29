package com.example.ui.screens

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import com.example.ui.components.appElasticOverscroll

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
): Modifier = this.appElasticOverscroll(
    scrollableState = scrollableState,
    isHorizontal = isHorizontal,
    allowStartStretch = allowStartStretch,
    allowEndStretch = allowEndStretch,
    maxStretchScaleDelta = maxStretchScaleDelta
)
