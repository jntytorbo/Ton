package com.example.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.request.ImageRequest
import coil.size.Precision
import com.example.R
import com.example.network.PhotosetErrorImageDetector
import com.example.ui.theme.LocalAccentColor
import com.example.ui.theme.LocalBetaTestPrivacy
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon
import com.example.ui.theme.privacyImageBlur
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Gallery-grade ZoomableImage:
 * - Zero per-frame coroutine allocation during interactive pinch/pan gestures (synchronous mutableFloatStateOf + graphicsLayer).
 * - Smooth spring settlement only on gesture release, double-tap, or resetKey changes.
 * - Seamless transition from 1280px base image to 2048px hi-res using placeholderMemoryCacheKey without flicker.
 * - Optional thumbnail Referer & cache key prefix for reuse across E-Kentai Reader and PhotoSets.
 */
@Composable
fun ZoomableImage(
    model: Any?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    thumbnailModel: Any? = null,
    thumbnailReferer: String? = null,
    thumbnailCacheKeyPrefix: String = "photoset_thumb_",
    useSimpleWhiteSpinner: Boolean = false,
    resetKey: Any? = null,
    onZoomChanged: ((Boolean) -> Unit)? = null,
    onTap: (() -> Unit)? = null,
    onNavigateNext: (() -> Unit)? = null,
    onNavigatePrevious: (() -> Unit)? = null,
    onImageError: (() -> Unit)? = null,
    onImageLoadedDimensions: ((Int, Int) -> Unit)? = null,
    detectHostErrorImages: Boolean = false,
    showErrorPlaceholder: Boolean = false,
    onEffectiveErrorChanged: ((Boolean) -> Unit)? = null
) {
    val coroutineScope = rememberCoroutineScope()

    var displayScale by remember { mutableFloatStateOf(1f) }
    var displayOffsetX by remember { mutableFloatStateOf(0f) }
    var displayOffsetY by remember { mutableFloatStateOf(0f) }
    var settleJob by remember { mutableStateOf<Job?>(null) }

    var containerSize by remember { mutableStateOf(IntSize.Zero) }

    fun animateSettleTo(
        targetScale: Float,
        targetOffsetX: Float,
        targetOffsetY: Float,
        onFinished: (() -> Unit)? = null
    ) {
        settleJob?.cancel()
        settleJob = coroutineScope.launch {
            val sAnim = Animatable(displayScale)
            val xAnim = Animatable(displayOffsetX)
            val yAnim = Animatable(displayOffsetY)
            coroutineScope {
                launch {
                    sAnim.animateTo(targetScale, AppMotion.DefaultFloatSpec) {
                        displayScale = value
                    }
                }
                launch {
                    xAnim.animateTo(targetOffsetX, AppMotion.DefaultFloatSpec) {
                        displayOffsetX = value
                    }
                }
                launch {
                    yAnim.animateTo(targetOffsetY, AppMotion.DefaultFloatSpec) {
                        displayOffsetY = value
                    }
                }
            }
            onFinished?.invoke()
        }
    }

    // Reset zoom and offsets automatically when resetKey changes (e.g. pager page changed or BackHandler reset)
    LaunchedEffect(resetKey) {
        settleJob?.cancel()
        if (displayScale > 1.05f) {
            animateSettleTo(1f, 0f, 0f)
        } else {
            displayScale = 1f
            displayOffsetX = 0f
            displayOffsetY = 0f
        }
    }

    val isBetaTest = LocalBetaTestPrivacy.current
    val isZoomed by remember { derivedStateOf { displayScale > 1.05f } }
    LaunchedEffect(isZoomed) {
        onZoomChanged?.invoke(isZoomed)
    }

    val context = LocalContext.current
    val actualModel = remember(model) {
        if (model is String && model.contains("e1.cum.st")) {
            model.replace("e1.cum.st", "cdn.cum.st")
        } else {
            model
        }
    }

    val actualModelUrl = actualModel as? String
    val thumbModelUrl = (thumbnailModel as? String)?.takeUnless {
        actualModelUrl != null && it.equals(actualModelUrl, ignoreCase = true)
    }
    val hasDistinctThumb = thumbnailModel != null && !(
        actualModelUrl != null && thumbnailModel is String &&
            thumbnailModel.equals(actualModelUrl, ignoreCase = true)
        )

    val mainKnownError = remember(actualModelUrl, detectHostErrorImages) {
        detectHostErrorImages && actualModelUrl != null && (
            PhotosetErrorImageDetector.isKnownErrorUrl(actualModelUrl) ||
                PhotosetErrorImageDetector.getCachedVerdict(actualModelUrl) == PhotosetErrorImageDetector.Verdict.ERROR
            )
    }
    val thumbKnownError = remember(thumbModelUrl, detectHostErrorImages) {
        detectHostErrorImages && thumbModelUrl != null && (
            PhotosetErrorImageDetector.isKnownErrorUrl(thumbModelUrl) ||
                PhotosetErrorImageDetector.getCachedVerdict(thumbModelUrl) == PhotosetErrorImageDetector.Verdict.ERROR
            )
    }

    var isImageLoaded by remember(actualModel) { mutableStateOf(mainKnownError) }
    var isImageError by remember(actualModel) { mutableStateOf(mainKnownError) }
    var isMainVerified by remember(actualModel, detectHostErrorImages) {
        mutableStateOf(
            !detectHostErrorImages || (
                actualModelUrl != null &&
                    PhotosetErrorImageDetector.getCachedVerdict(actualModelUrl) == PhotosetErrorImageDetector.Verdict.VALID
                )
        )
    }
    var pendingMainSuccess by remember(actualModel) { mutableStateOf<AsyncImagePainter.State.Success?>(null) }

    var isThumbLoaded by remember(thumbnailModel, hasDistinctThumb) { mutableStateOf(!hasDistinctThumb || thumbKnownError) }
    var isThumbError by remember(thumbnailModel, hasDistinctThumb) { mutableStateOf(!hasDistinctThumb || thumbKnownError) }
    var isThumbVerified by remember(thumbnailModel, hasDistinctThumb, detectHostErrorImages) {
        mutableStateOf(
            !hasDistinctThumb || !detectHostErrorImages || (
                thumbModelUrl != null &&
                    PhotosetErrorImageDetector.getCachedVerdict(thumbModelUrl) == PhotosetErrorImageDetector.Verdict.VALID
                )
        )
    }
    var pendingThumbSuccess by remember(thumbnailModel) { mutableStateOf<AsyncImagePainter.State.Success?>(null) }
    var hasRequestedHiRes by remember(actualModel) { mutableStateOf(false) }

    val wantsHiRes by remember { derivedStateOf { displayScale > 1.35f } }
    LaunchedEffect(wantsHiRes) {
        if (wantsHiRes && !hasRequestedHiRes) {
            hasRequestedHiRes = true
        }
    }

    val decodeDim = if (hasRequestedHiRes) 2048 else 1280
    val baseMemKey = remember(actualModel) {
        when (actualModel) {
            is String -> "zoom_base_$actualModel"
            is ImageRequest -> actualModel.memoryCacheKey?.toString()
            else -> null
        }
    }
    val imageRequest = remember(actualModel, decodeDim, baseMemKey, context) {
        if (actualModel is ImageRequest) {
            actualModel
        } else {
            ImageRequest.Builder(context)
                .data(actualModel)
                .size(decodeDim, decodeDim)
                .precision(Precision.INEXACT)
                .apply {
                    if (baseMemKey != null) {
                        val key = if (decodeDim > 1280) "zoom_hires_$actualModel" else baseMemKey
                        memoryCacheKey(key)
                        if (decodeDim > 1280) {
                            placeholderMemoryCacheKey(baseMemKey)
                        }
                    }
                }
                .crossfade(if (hasRequestedHiRes) 0 else 180)
                .allowHardware(true)
                .build()
        }
    }

    val thumbRequest = remember(thumbnailModel, thumbnailReferer, thumbnailCacheKeyPrefix, useSimpleWhiteSpinner, context) {
        when (thumbnailModel) {
            null -> null
            is ImageRequest -> thumbnailModel
            is String -> ImageRequest.Builder(context)
                .data(thumbnailModel)
                .size(if (useSimpleWhiteSpinner) 512 else 360, if (useSimpleWhiteSpinner) 512 else 480)
                .precision(Precision.INEXACT)
                .apply {
                    if (!thumbnailReferer.isNullOrBlank()) {
                        addHeader("Referer", thumbnailReferer)
                    }
                    if (thumbnailCacheKeyPrefix.isNotBlank()) {
                        memoryCacheKey("${thumbnailCacheKeyPrefix}$thumbnailModel")
                    }
                }
                .diskCacheKey(thumbnailModel)
                .allowHardware(true)
                .crossfade(false)
                .build()
            else -> thumbnailModel
        }
    }

    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnNavNext by rememberUpdatedState(onNavigateNext)
    val currentOnNavPrev by rememberUpdatedState(onNavigatePrevious)
    val currentOnImageError by rememberUpdatedState(onImageError)
    val currentOnDimensions by rememberUpdatedState(onImageLoadedDimensions)
    val currentOnEffectiveErrorChanged by rememberUpdatedState(onEffectiveErrorChanged)

    LaunchedEffect(pendingMainSuccess, actualModelUrl, detectHostErrorImages) {
        val state = pendingMainSuccess ?: return@LaunchedEffect
        if (!detectHostErrorImages || actualModelUrl == null) {
            isMainVerified = true
            isImageLoaded = true
            isImageError = false
            val w = state.result.drawable.intrinsicWidth
            val h = state.result.drawable.intrinsicHeight
            if (w > 0 && h > 0) currentOnDimensions?.invoke(w, h)
            return@LaunchedEffect
        }
        val verdict = PhotosetErrorImageDetector.inspectDrawable(actualModelUrl, state.result.drawable)
        if (verdict == PhotosetErrorImageDetector.Verdict.ERROR) {
            isImageLoaded = true
            isImageError = true
            isMainVerified = false
            currentOnImageError?.invoke()
        } else {
            isImageLoaded = true
            isImageError = false
            isMainVerified = true
            val w = state.result.drawable.intrinsicWidth
            val h = state.result.drawable.intrinsicHeight
            if (w > 0 && h > 0) currentOnDimensions?.invoke(w, h)
        }
    }

    LaunchedEffect(pendingThumbSuccess, thumbModelUrl, detectHostErrorImages) {
        val state = pendingThumbSuccess ?: return@LaunchedEffect
        if (!detectHostErrorImages || thumbModelUrl == null) {
            isThumbVerified = true
            isThumbLoaded = true
            isThumbError = false
            return@LaunchedEffect
        }
        val verdict = PhotosetErrorImageDetector.inspectDrawable(thumbModelUrl, state.result.drawable)
        if (verdict == PhotosetErrorImageDetector.Verdict.ERROR) {
            isThumbLoaded = true
            isThumbError = true
            isThumbVerified = false
        } else {
            isThumbLoaded = true
            isThumbError = false
            isThumbVerified = true
        }
    }

    val effectiveIsError = isImageError && (!hasDistinctThumb || isThumbError)
    LaunchedEffect(effectiveIsError) {
        currentOnEffectiveErrorChanged?.invoke(effectiveIsError)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { containerSize = it }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { currentOnTap?.invoke() },
                    onDoubleTap = { tapOffset ->
                        if (displayScale > 1.05f) {
                            animateSettleTo(1f, 0f, 0f)
                        } else {
                            val targetScale = 2.75f
                            if (containerSize.width > 0 && containerSize.height > 0) {
                                val center = Offset(containerSize.width / 2f, containerSize.height / 2f)
                                val focus = tapOffset - center
                                val maxOffsetX = (containerSize.width * (targetScale - 1f) / 2f).coerceAtLeast(0f)
                                val maxOffsetY = (containerSize.height * (targetScale - 1f) / 2f).coerceAtLeast(0f)
                                val targetOffsetX = (-focus.x * (targetScale - 1f)).coerceIn(-maxOffsetX, maxOffsetX)
                                val targetOffsetY = (-focus.y * (targetScale - 1f)).coerceIn(-maxOffsetY, maxOffsetY)
                                animateSettleTo(targetScale, targetOffsetX, targetOffsetY)
                            } else {
                                animateSettleTo(targetScale, 0f, 0f)
                            }
                        }
                    }
                )
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    settleJob?.cancel()

                    var overscrollX = 0f

                    do {
                        val event = awaitPointerEvent()
                        val pressedPointers = event.changes.filter { it.pressed }
                        val pressedCount = pressedPointers.size

                        if (pressedCount >= 2) {
                            val zoom = event.calculateZoom()
                            val pan = event.calculatePan()
                            val centroid = event.calculateCentroid(useCurrent = true)

                            if (containerSize.width > 0 && containerSize.height > 0) {
                                val center = Offset(containerSize.width / 2f, containerSize.height / 2f)
                                val focus = centroid - center
                                val currentScale = displayScale
                                val newScale = (currentScale * zoom).coerceIn(0.75f, 6.0f)
                                val effectiveZoom = if (currentScale > 0f) newScale / currentScale else zoom

                                val currentOffsetX = displayOffsetX
                                val currentOffsetY = displayOffsetY

                                displayScale = newScale
                                displayOffsetX = currentOffsetX + (focus.x - currentOffsetX) * (1f - effectiveZoom) + pan.x
                                displayOffsetY = currentOffsetY + (focus.y - currentOffsetY) * (1f - effectiveZoom) + pan.y
                            }

                            event.changes.forEach {
                                if (it.positionChanged()) it.consume()
                            }
                        } else if (pressedCount == 1 && displayScale > 1.05f) {
                            val pan = event.calculatePan()
                            val currentScale = displayScale
                            val maxOffsetX = (containerSize.width * (currentScale - 1f) / 2f).coerceAtLeast(0f)
                            val maxOffsetY = (containerSize.height * (currentScale - 1f) / 2f).coerceAtLeast(0f)

                            val unclampedBaseX = if (overscrollX != 0f) {
                                (if (overscrollX > 0f) maxOffsetX else -maxOffsetX) + overscrollX
                            } else {
                                displayOffsetX
                            }
                            val targetX = unclampedBaseX + pan.x
                            val targetY = (displayOffsetY + pan.y).coerceIn(-maxOffsetY, maxOffsetY)

                            val finalX = when {
                                targetX > maxOffsetX && currentOnNavPrev != null -> {
                                    val over = targetX - maxOffsetX
                                    overscrollX = over
                                    maxOffsetX + over * 0.35f
                                }
                                targetX < -maxOffsetX && currentOnNavNext != null -> {
                                    val over = targetX - (-maxOffsetX)
                                    overscrollX = over
                                    -maxOffsetX + over * 0.35f
                                }
                                else -> {
                                    overscrollX = 0f
                                    targetX.coerceIn(-maxOffsetX, maxOffsetX)
                                }
                            }

                            displayOffsetX = finalX
                            displayOffsetY = targetY

                            event.changes.forEach {
                                if (it.positionChanged()) it.consume()
                            }
                        }
                    } while (event.changes.any { it.pressed })

                    // Gesture released (fingers lifted)
                    val currentScale = displayScale
                    if (currentScale < 1.05f) {
                        animateSettleTo(1f, 0f, 0f)
                    } else {
                        val finalScale = currentScale.coerceIn(1f, 5f)
                        val maxOffsetX = (containerSize.width * (finalScale - 1f) / 2f).coerceAtLeast(0f)
                        val maxOffsetY = (containerSize.height * (finalScale - 1f) / 2f).coerceAtLeast(0f)
                        val overscrollThreshold = (containerSize.width * 0.16f).coerceAtLeast(70f)
                        if (overscrollX > overscrollThreshold && currentOnNavPrev != null) {
                            currentOnNavPrev?.invoke()
                            animateSettleTo(1f, 0f, 0f)
                        } else if (overscrollX < -overscrollThreshold && currentOnNavNext != null) {
                            currentOnNavNext?.invoke()
                            animateSettleTo(1f, 0f, 0f)
                        } else {
                            val clampedX = displayOffsetX.coerceIn(-maxOffsetX, maxOffsetX)
                            val clampedY = displayOffsetY.coerceIn(-maxOffsetY, maxOffsetY)
                            animateSettleTo(finalScale, clampedX, clampedY)
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        // Instant progressive thumbnail underlay or resilient fallback when temporary signed URL expires
        val shouldShowThumb = thumbRequest != null && !isThumbError && (
            (!useSimpleWhiteSpinner && (!isImageLoaded || !isMainVerified)) || isImageError
            )
        if (shouldShowThumb) {
            AsyncImage(
                model = thumbRequest,
                contentDescription = contentDescription,
                contentScale = ContentScale.Fit,
                onSuccess = { state ->
                    if (!detectHostErrorImages || thumbModelUrl == null) {
                        isThumbLoaded = true
                        isThumbError = false
                        isThumbVerified = true
                    } else {
                        when (PhotosetErrorImageDetector.getCachedVerdict(thumbModelUrl)) {
                            PhotosetErrorImageDetector.Verdict.VALID -> {
                                isThumbLoaded = true
                                isThumbError = false
                                isThumbVerified = true
                            }
                            PhotosetErrorImageDetector.Verdict.ERROR -> {
                                isThumbLoaded = true
                                isThumbError = true
                                isThumbVerified = false
                            }
                            null -> pendingThumbSuccess = state
                        }
                    }
                },
                onError = {
                    if (detectHostErrorImages && thumbModelUrl != null) {
                        PhotosetErrorImageDetector.markVerdict(
                            thumbModelUrl,
                            PhotosetErrorImageDetector.Verdict.ERROR
                        )
                    }
                    isThumbLoaded = true
                    isThumbError = true
                    isThumbVerified = false
                },
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = if (detectHostErrorImages && !isThumbVerified) 0f else 1f
                        scaleX = displayScale
                        scaleY = displayScale
                        translationX = displayOffsetX
                        translationY = displayOffsetY
                    }
                    .privacyImageBlur(isBetaTest)
            )
        }

        if (!isImageError) {
            AsyncImage(
                model = imageRequest,
                contentDescription = contentDescription,
                contentScale = ContentScale.Fit,
                onSuccess = { state ->
                    if (!detectHostErrorImages || actualModelUrl == null) {
                        isImageLoaded = true
                        isImageError = false
                        isMainVerified = true
                        val w = state.result.drawable.intrinsicWidth
                        val h = state.result.drawable.intrinsicHeight
                        if (w > 0 && h > 0) {
                            currentOnDimensions?.invoke(w, h)
                        }
                    } else {
                        when (PhotosetErrorImageDetector.getCachedVerdict(actualModelUrl)) {
                            PhotosetErrorImageDetector.Verdict.VALID -> {
                                isImageLoaded = true
                                isImageError = false
                                isMainVerified = true
                                val w = state.result.drawable.intrinsicWidth
                                val h = state.result.drawable.intrinsicHeight
                                if (w > 0 && h > 0) {
                                    currentOnDimensions?.invoke(w, h)
                                }
                            }
                            PhotosetErrorImageDetector.Verdict.ERROR -> {
                                isImageLoaded = true
                                isImageError = true
                                isMainVerified = false
                                currentOnImageError?.invoke()
                            }
                            null -> pendingMainSuccess = state
                        }
                    }
                },
                onError = {
                    if (detectHostErrorImages && actualModelUrl != null) {
                        PhotosetErrorImageDetector.markVerdict(
                            actualModelUrl,
                            PhotosetErrorImageDetector.Verdict.ERROR
                        )
                    }
                    isImageLoaded = true
                    isImageError = true
                    isMainVerified = false
                    currentOnImageError?.invoke()
                },
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = if (detectHostErrorImages && !isMainVerified) 0f else 1f
                        scaleX = displayScale
                        scaleY = displayScale
                        translationX = displayOffsetX
                        translationY = displayOffsetY
                    }
                    .privacyImageBlur(isBetaTest)
            )
        }

        val waitingForMain = (!isImageLoaded || (detectHostErrorImages && !isMainVerified)) && !isImageError
        val waitingForThumbFallback = isImageError && hasDistinctThumb && thumbRequest != null &&
            (!isThumbLoaded || (detectHostErrorImages && !isThumbVerified)) && !isThumbError
        val showLoadingSpinner = waitingForMain || waitingForThumbFallback
        if (showLoadingSpinner) {
            CircularProgressIndicator(
                color = if (useSimpleWhiteSpinner) Color.White else LocalAccentColor.current,
                trackColor = if (useSimpleWhiteSpinner) Color.White.copy(alpha = 0.16f) else LocalAccentColor.current.copy(alpha = 0.16f),
                strokeWidth = 2.5.dp,
                strokeCap = StrokeCap.Round,
                modifier = Modifier
                    .size(34.dp)
                    .align(Alignment.Center)
            )
        }

        if (showErrorPlaceholder && effectiveIsError) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color.White.copy(alpha = 0.08f))
                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(20.dp))
                    .padding(horizontal = 24.dp, vertical = 20.dp)
                    .testTag("zoomable_image_error_card"),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.10f))
                            .border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = appIcon(AppIconRole.GALLERY_SLASH),
                            contentDescription = stringResource(R.string.photoset_image_unavailable_cd),
                            tint = Color.White.copy(alpha = 0.78f),
                            modifier = Modifier.size(24.dp)
                        )
                    }
                    Text(
                        text = stringResource(R.string.photoset_image_unavailable_label),
                        color = Color.White.copy(alpha = 0.78f),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}
