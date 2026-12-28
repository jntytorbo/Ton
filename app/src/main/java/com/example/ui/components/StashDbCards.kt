package com.example.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import com.example.ui.theme.LocalVaultPalette
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

data class SceneCoverRevealState(
    val alpha: Float,
    val scale: Float
)

/**
 * Unified GPU-friendly cover reveal state providing smooth fade + subtle zoom-in settle
 * from the shimmer placeholder on network/disk decode, while snapping immediately at alpha=1f
 * when already cached in memory so Back/scroll transitions never flash skeletons.
 */
@Composable
fun rememberSceneCoverRevealState(
    isImageLoaded: Boolean,
    isImageError: Boolean = false,
    wasMemoryCacheHit: Boolean = false,
    @Suppress("UNUSED_PARAMETER") label: String = "scene_cover_reveal"
): SceneCoverRevealState {
    val isVisible = isImageLoaded && !isImageError
    val startScale = if (wasMemoryCacheHit) 1f else 0.962f
    val initialVisible = isVisible && wasMemoryCacheHit
    val alphaAnim = remember { Animatable(if (initialVisible) 1f else 0f) }
    val scaleAnim = remember { Animatable(if (initialVisible) 1f else startScale) }

    LaunchedEffect(isVisible, wasMemoryCacheHit) {
        if (isVisible) {
            if (wasMemoryCacheHit) {
                alphaAnim.snapTo(1f)
                scaleAnim.snapTo(1f)
            } else {
                val spec = AppMotion.DefaultFloatSpec
                coroutineScope {
                    launch { alphaAnim.animateTo(1f, animationSpec = spec) }
                    launch { scaleAnim.animateTo(1f, animationSpec = spec) }
                }
            }
        } else {
            alphaAnim.snapTo(0f)
            scaleAnim.snapTo(startScale)
        }
    }
    return SceneCoverRevealState(alpha = alphaAnim.value, scale = scaleAnim.value)
}

/**
 * State-backed reveal alpha so callers can read [State.value] strictly inside `Modifier.graphicsLayer`
 * without recomposing surrounding card/row trees on animation frames. Shows immediately on
 * memory-cache hits and animates cleanly for freshly decoded images.
 */
@Composable
fun rememberSceneCoverRevealAlphaState(
    isImageLoaded: Boolean,
    isImageError: Boolean = false,
    wasMemoryCacheHit: Boolean = false,
    @Suppress("UNUSED_PARAMETER") label: String = "scene_cover_reveal_alpha"
): State<Float> {
    val isVisible = isImageLoaded && !isImageError
    val initialVisible = isVisible && wasMemoryCacheHit
    val alphaAnim = remember { Animatable(if (initialVisible) 1f else 0f) }

    LaunchedEffect(isVisible, wasMemoryCacheHit) {
        if (isVisible) {
            if (wasMemoryCacheHit) {
                alphaAnim.snapTo(1f)
            } else {
                alphaAnim.animateTo(1f, animationSpec = AppMotion.DefaultFloatSpec)
            }
        } else {
            alphaAnim.snapTo(0f)
        }
    }
    return alphaAnim.asState()
}

/**
 * Unified cover reveal alpha that dissolves smoothly over its skeleton shimmer layer,
 * showing immediately on memory-cache hits to avoid skeleton flashes.
 */
@Composable
fun rememberSceneCoverRevealAlpha(
    isImageLoaded: Boolean,
    isImageError: Boolean = false,
    wasMemoryCacheHit: Boolean = false,
    label: String = "scene_cover_reveal_alpha"
): Float {
    return rememberSceneCoverRevealAlphaState(
        isImageLoaded = isImageLoaded,
        isImageError = isImageError,
        wasMemoryCacheHit = wasMemoryCacheHit,
        label = label
    ).value
}

/**
 * Adaptive Skeleton Modifier synchronized onto the global [SharedShimmerController].
 */
@Composable
fun Modifier.adaptiveSkeleton(
    shape: Shape = RoundedCornerShape(8.dp),
    enabled: Boolean = true
): Modifier {
    val palette = LocalVaultPalette.current
    if (!enabled) {
        return this
            .clip(shape)
            .background(palette.cardBg)
    }
    return this
        .clip(shape)
        .background(palette.cardBg)
        .sharedShimmerBackground(active = true)
}
