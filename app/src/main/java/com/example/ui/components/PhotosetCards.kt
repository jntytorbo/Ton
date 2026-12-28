package com.example.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.request.ImageRequest
import com.example.ui.theme.LocalAccentColor
import com.example.ui.theme.LocalVaultPalette
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon
import com.example.ui.theme.privacyImageBlur

val PhotosetCardShape: Shape = RoundedCornerShape(16.dp)

/**
 * Reusable Skeleton Loading card surface with sweeping shimmer and faint gallery watermark.
 */
@Composable
fun PhotosetCardSkeletonLayer(
    shimmerBrush: Brush? = null,
    staggerIndex: Int = 0,
    modifier: Modifier = Modifier,
    showWatermark: Boolean = true
) {
    val palette = LocalVaultPalette.current

    Box(
        modifier = modifier
            .fillMaxSize()
            .then(
                if (shimmerBrush != null) {
                    Modifier.background(shimmerBrush)
                } else {
                    Modifier.sharedShimmerBackground(active = true, staggerIndex = staggerIndex)
                }
            )
    ) {
        if (showWatermark) {
            Icon(
                imageVector = appIcon(AppIconRole.CAROUSEL),
                contentDescription = null,
                tint = palette.textMuted.copy(alpha = 0.22f),
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(26.dp)
            )
        }
    }
}

/**
 * Bounded thread-safe LRU cache of decoded photoset thumbnail aspect ratios.
 * Ensures recycled Masonry cards initialize immediately at their exact aspect ratio
 * without layout jumps, shimmer flashes, or cascading staggered-grid column shifts.
 */
object PhotosetAspectRatioCache {
    private const val MAX_ENTRIES = 600
    private val cache = object : LinkedHashMap<String, Float>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Float>?): Boolean {
            return size > MAX_ENTRIES
        }
    }

    fun get(url: String): Float? = synchronized(cache) { cache[url] }

    fun put(url: String, ratio: Float) {
        if (!ratio.isFinite() || ratio <= 0f) return
        synchronized(cache) {
            cache[url] = ratio
        }
    }
}

/**
 * Borderless Gallery Card shared by PhotosetScreen Masonry Grid and
 * StashSceneDetailsScreen Photoset Preview Strip.
 * - Clean borderless rounded surface
 * - Visible diagonal sweeping skeleton shimmer until the thumbnail finishes loading
 * - Smooth fade/scale reveal (skipped cleanly when already memory-cached)
 */
@Composable
fun PhotosetEditorialCard(
    imageUrl: String,
    index: Int,
    contentDescription: String,
    isBetaTest: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    imageModifier: Modifier = Modifier.fillMaxSize(),
    isLoaded: Boolean,
    onImageSuccess: (AsyncImagePainter.State.Success) -> Unit,
    onImageError: () -> Unit,
    shimmerBrush: Brush? = null,
    instantReveal: Boolean = false,
    highQuality: Boolean = false,
    fallbackImageUrl: String? = null,
    useStageStyle: Boolean = false,
    stageIsLight: Boolean = false,
    onResolvedImageSuccess: ((AsyncImagePainter.State.Success, String) -> Unit)? = null
) {
    val context = LocalContext.current
    val palette = LocalVaultPalette.current
    var useFallback by androidx.compose.runtime.remember(imageUrl, fallbackImageUrl) {
        androidx.compose.runtime.mutableStateOf(false)
    }
    val effectiveUrl = if (useFallback && !fallbackImageUrl.isNullOrBlank()) {
        fallbackImageUrl
    } else {
        imageUrl
    }
    val canTryFallback = !useFallback &&
        !fallbackImageUrl.isNullOrBlank() &&
        !fallbackImageUrl.equals(imageUrl, ignoreCase = true) &&
        !com.example.network.PhotosetErrorImageDetector.isKnownErrorUrl(fallbackImageUrl) &&
        com.example.network.PhotosetErrorImageDetector.getCachedVerdict(fallbackImageUrl) !=
        com.example.network.PhotosetErrorImageDetector.Verdict.ERROR

    var isImageError by androidx.compose.runtime.remember(imageUrl, fallbackImageUrl) {
        androidx.compose.runtime.mutableStateOf(false)
    }
    var isVerifiedValid by androidx.compose.runtime.remember(effectiveUrl) {
        androidx.compose.runtime.mutableStateOf(
            com.example.network.PhotosetErrorImageDetector.getCachedVerdict(effectiveUrl) ==
                com.example.network.PhotosetErrorImageDetector.Verdict.VALID
        )
    }
    var pendingSuccessState by androidx.compose.runtime.remember(effectiveUrl) {
        androidx.compose.runtime.mutableStateOf<AsyncImagePainter.State.Success?>(null)
    }

    val knownError = remember(effectiveUrl) {
        com.example.network.PhotosetErrorImageDetector.isKnownErrorUrl(effectiveUrl) ||
            com.example.network.PhotosetErrorImageDetector.getCachedVerdict(effectiveUrl) ==
            com.example.network.PhotosetErrorImageDetector.Verdict.ERROR
    }

    androidx.compose.runtime.LaunchedEffect(knownError, effectiveUrl, canTryFallback) {
        if (knownError) {
            if (canTryFallback) {
                useFallback = true
            } else if (!isImageError) {
                isImageError = true
                isVerifiedValid = false
                onImageError()
            }
        }
    }

    androidx.compose.runtime.LaunchedEffect(pendingSuccessState, effectiveUrl) {
        val state = pendingSuccessState ?: return@LaunchedEffect
        val verdict = com.example.network.PhotosetErrorImageDetector.inspectDrawable(
            url = effectiveUrl,
            drawable = state.result.drawable
        )
        if (verdict == com.example.network.PhotosetErrorImageDetector.Verdict.ERROR) {
            if (canTryFallback) {
                useFallback = true
            } else {
                isImageError = true
                isVerifiedValid = false
                onImageError()
            }
        } else {
            isImageError = false
            isVerifiedValid = true
            onImageSuccess(state)
            onResolvedImageSuccess?.invoke(state, effectiveUrl)
        }
    }

    var wasMemoryCacheHit by androidx.compose.runtime.remember(effectiveUrl, instantReveal) {
        androidx.compose.runtime.mutableStateOf(instantReveal)
    }

    val imageAlpha = rememberSceneCoverRevealAlpha(
        isImageLoaded = isLoaded && isVerifiedValid && !isImageError,
        isImageError = isImageError,
        wasMemoryCacheHit = instantReveal || wasMemoryCacheHit,
        label = "photoset_editorial_alpha"
    )

    val imageRequest = remember(effectiveUrl, highQuality, context) {
        val builder = ImageRequest.Builder(context)
            .data(effectiveUrl)
            .precision(coil.size.Precision.INEXACT)
            .allowHardware(true)
            .memoryCacheKey(if (highQuality && !useFallback) "photoset_hq_$effectiveUrl" else "photoset_thumb_$effectiveUrl")
            .diskCacheKey(effectiveUrl)
            .crossfade(false)
        if (highQuality && !useFallback) {
            builder.size(1080, 1440)
        } else {
            builder.size(360, 480)
        }
        builder.build()
    }

    val cardShape = if (useStageStyle) {
        androidx.compose.foundation.shape.RoundedCornerShape(SceneStageCardTokens.CornerRadius)
    } else {
        PhotosetCardShape
    }

    Box(
        modifier = modifier
            .clip(cardShape)
            .background(if (useStageStyle) Color.Black.copy(alpha = 0.28f) else palette.cardBg)
            .then(
                if (useStageStyle) {
                    Modifier.border(
                        width = SceneStageCardTokens.BorderWidth,
                        color = SceneStageCardTokens.borderColor(stageIsLight),
                        shape = cardShape
                    )
                } else {
                    Modifier
                }
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        val showErrorCard = isImageError || (knownError && !canTryFallback)
        if (!showErrorCard && imageAlpha < 0.99f) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer { alpha = 1f - imageAlpha }
            ) {
                PhotosetCardSkeletonLayer(
                    shimmerBrush = shimmerBrush,
                    staggerIndex = index
                )
            }
        }

        if (!showErrorCard && !knownError) {
            AsyncImage(
                model = imageRequest,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                onSuccess = { state ->
                    if (state.result.dataSource == coil.decode.DataSource.MEMORY_CACHE) {
                        wasMemoryCacheHit = true
                    }
                    val cached = com.example.network.PhotosetErrorImageDetector.getCachedVerdict(effectiveUrl)
                    when (cached) {
                        com.example.network.PhotosetErrorImageDetector.Verdict.VALID -> {
                            isImageError = false
                            isVerifiedValid = true
                            onImageSuccess(state)
                            onResolvedImageSuccess?.invoke(state, effectiveUrl)
                        }
                        com.example.network.PhotosetErrorImageDetector.Verdict.ERROR -> {
                            if (canTryFallback) {
                                useFallback = true
                            } else {
                                isImageError = true
                                isVerifiedValid = false
                                onImageError()
                            }
                        }
                        null -> {
                            pendingSuccessState = state
                        }
                    }
                },
                onError = {
                    com.example.network.PhotosetErrorImageDetector.markVerdict(
                        effectiveUrl,
                        com.example.network.PhotosetErrorImageDetector.Verdict.ERROR
                    )
                    if (canTryFallback) {
                        useFallback = true
                    } else {
                        isImageError = true
                        isVerifiedValid = false
                        onImageError()
                    }
                },
                modifier = imageModifier
                    .graphicsLayer {
                        alpha = imageAlpha
                    }
                    .privacyImageBlur(isBetaTest)
            )
        }

        if (showErrorCard) {
            PhotosetErrorCardContent(
                useStageStyle = useStageStyle,
                stageIsLight = stageIsLight,
                modifier = Modifier.matchParentSize()
            )
        }
    }
}

/**
 * Clean centered error placeholder shown inside Photoset cards when an image is deleted,
 * expired, fails to load, or resolves to a hoster error banner.
 */
@Composable
fun PhotosetErrorCardContent(
    modifier: Modifier = Modifier,
    useStageStyle: Boolean = false,
    stageIsLight: Boolean = false
) {
    val palette = LocalVaultPalette.current
    val isLight = isAppLightTheme()

    val iconTint = when {
        useStageStyle && !stageIsLight -> Color.White.copy(alpha = 0.68f)
        useStageStyle && stageIsLight -> palette.textSecondary.copy(alpha = 0.78f)
        else -> palette.textSecondary.copy(alpha = 0.72f)
    }
    val badgeBg = when {
        useStageStyle -> SceneStageCardTokens.pillBackgroundColor(stageIsLight)
        isLight -> palette.surface.copy(alpha = 0.85f)
        else -> palette.textPrimary.copy(alpha = 0.08f)
    }
    val badgeBorder = when {
        useStageStyle -> SceneStageCardTokens.pillBorderColor(stageIsLight)
        else -> palette.border.copy(alpha = 0.45f)
    }

    Box(
        modifier = modifier
            .then(
                if (useStageStyle) {
                    Modifier.background(brush = SceneStageCardTokens.cardBrush(stageIsLight))
                } else {
                    Modifier.background(palette.cardBg)
                }
            )
            .testTag("photoset_card_error_indicator"),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(badgeBg)
                .border(1.dp, badgeBorder, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = appIcon(AppIconRole.GALLERY_SLASH),
                contentDescription = androidx.compose.ui.res.stringResource(com.example.R.string.photoset_image_unavailable_cd),
                tint = iconTint,
                modifier = Modifier.size(21.dp)
            )
        }
    }
}

/**
 * Borderless "View More Photos" trailing card for Scene Details Photoset strip.
 */
@Composable
fun PhotosetMoreGalleryCard(
    remainingCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    useStageStyle: Boolean = false,
    stageIsLight: Boolean = false
) {
    val palette = LocalVaultPalette.current
    val accent = LocalAccentColor.current
    val isLight = isAppLightTheme()

    val cardBrush = remember(palette.cardBg, palette.surface, accent, isLight, useStageStyle, stageIsLight) {
        if (useStageStyle) {
            SceneStageCardTokens.cardBrush(stageIsLight)
        } else {
            Brush.verticalGradient(
                colors = listOf(
                    lerp(palette.cardBg, accent, if (isLight) 0.08f else 0.12f),
                    lerp(palette.surface, Color.Black, if (isLight) 0.03f else 0.35f)
                )
            )
        }
    }
    val cardShape = if (useStageStyle) {
        androidx.compose.foundation.shape.RoundedCornerShape(SceneStageCardTokens.CornerRadius)
    } else {
        PhotosetCardShape
    }

    Box(
        modifier = modifier
            .clip(cardShape)
            .background(brush = cardBrush)
            .then(
                if (useStageStyle) {
                    Modifier.border(
                        width = SceneStageCardTokens.BorderWidth,
                        color = SceneStageCardTokens.borderColor(stageIsLight),
                        shape = cardShape
                    )
                } else {
                    Modifier
                }
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = 10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(
                        if (useStageStyle) {
                            SceneStageCardTokens.pillBackgroundColor(stageIsLight)
                        } else {
                            accent.copy(alpha = 0.15f)
                        }
                    )
                    .then(
                        if (useStageStyle) {
                            Modifier.border(
                                width = 1.dp,
                                color = SceneStageCardTokens.pillBorderColor(stageIsLight),
                                shape = CircleShape
                            )
                        } else {
                            Modifier
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = appIcon(AppIconRole.CAROUSEL),
                    contentDescription = null,
                    tint = if (useStageStyle && !stageIsLight) Color.White else accent,
                    modifier = Modifier.size(18.dp)
                )
            }
            Text(
                text = "+$remainingCount",
                color = if (useStageStyle && !stageIsLight) Color.White else palette.textPrimary,
                fontSize = 19.sp,
                fontWeight = FontWeight.ExtraBold
            )
            Text(
                text = "Full Gallery",
                color = palette.textSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}
