package com.example.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.util.LruCache
import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Precision
import coil.size.Scale
import com.example.ui.theme.VaultPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Harmonized, high-contrast dominant color palette derived from a scene cover image or studio logo.
 * Drives the Scene Details full-screen gradient backdrop, top header bar, and adaptive accents.
 */
@Immutable
data class SceneDominantPalette(
    val headerColor: Color,
    val topBackdropColor: Color,
    val midBackdropColor: Color,
    val bottomBackdropColor: Color,
    val surfacePillColor: Color,
    val onContainerColor: Color,
    val onContainerSecondaryColor: Color,
    val isExtracted: Boolean,
    val cardColor: Color = surfacePillColor,
    val chipColor: Color = surfacePillColor,
    val playButtonColor: Color = Color.Black.copy(alpha = 0.55f),
    val onPlayButtonColor: Color = Color.White,
    val actionAccentColor: Color = onContainerColor,
    val borderColor: Color = onContainerColor.copy(alpha = 0.14f)
)

/**
 * Source image used to extract the dominant color in Scene Details.
 */
enum class DominantColorSource(val id: String, val label: String) {
    POSTER("poster", "Poster"),
    STUDIO_LOGO("studio_logo", "Studio Logo");

    companion object {
        val DEFAULT: DominantColorSource = POSTER

        fun fromId(raw: String?): DominantColorSource {
            val clean = raw?.trim().orEmpty()
            return entries.firstOrNull { it.id.equals(clean, ignoreCase = true) } ?: DEFAULT
        }
    }
}

/**
 * Lightweight, zero-migration preference holder synced with `startup_prefs_v1`
 * for the Scene Details sub-options.
 */
object SceneDetailsCardStylePreferences {
    private const val PREFS_NAME = "startup_prefs_v1"
    private const val KEY_STAGE_CARDS_ENABLED = "scene_details_stage_cards_style"
    private const val KEY_DOMINANT_COLOR_SOURCE = "scene_details_dominant_color_source"
    private const val KEY_DOMINANT_PLAY_BUTTON = "scene_details_dominant_play_button"
    private const val KEY_KEEP_STAGE_CARD_PLAYING = "scene_details_keep_stage_card_playing"
    private const val KEY_HIDE_PLAY_BUTTON = "scene_details_hide_play_button"
    private const val KEY_TRAILER_CAPTURE_ENABLED = "scene_details_trailer_capture_enabled"
    private const val KEY_VIPERGIRLS_ENABLED = "scene_details_vipergirls_enabled"

    private val _stageCardsEnabled = kotlinx.coroutines.flow.MutableStateFlow(false)
    val stageCardsEnabled: kotlinx.coroutines.flow.StateFlow<Boolean> = _stageCardsEnabled

    private val _dominantColorSource = kotlinx.coroutines.flow.MutableStateFlow(DominantColorSource.DEFAULT)
    val dominantColorSource: kotlinx.coroutines.flow.StateFlow<DominantColorSource> = _dominantColorSource

    private val _dominantPlayButtonEnabled = kotlinx.coroutines.flow.MutableStateFlow(true)
    val dominantPlayButtonEnabled: kotlinx.coroutines.flow.StateFlow<Boolean> = _dominantPlayButtonEnabled

    private val _keepStageCardWhilePlaying = kotlinx.coroutines.flow.MutableStateFlow(false)
    val keepStageCardWhilePlaying: kotlinx.coroutines.flow.StateFlow<Boolean> = _keepStageCardWhilePlaying

    private val _hidePlayButton = kotlinx.coroutines.flow.MutableStateFlow(false)
    val hidePlayButton: kotlinx.coroutines.flow.StateFlow<Boolean> = _hidePlayButton

    private val _trailerCaptureEnabled = kotlinx.coroutines.flow.MutableStateFlow(false)
    val trailerCaptureEnabled: kotlinx.coroutines.flow.StateFlow<Boolean> = _trailerCaptureEnabled

    private val _viperGirlsEnabled = kotlinx.coroutines.flow.MutableStateFlow(true)
    val viperGirlsEnabled: kotlinx.coroutines.flow.StateFlow<Boolean> = _viperGirlsEnabled

    @Volatile
    private var hydrated = false

    fun hydrate(context: Context) {
        if (hydrated) return
        synchronized(this) {
            if (hydrated) return
            runCatching {
                val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                _stageCardsEnabled.value = prefs.getBoolean(KEY_STAGE_CARDS_ENABLED, false)
                _dominantColorSource.value = DominantColorSource.fromId(
                    prefs.getString(KEY_DOMINANT_COLOR_SOURCE, null)
                )
                _dominantPlayButtonEnabled.value = prefs.getBoolean(KEY_DOMINANT_PLAY_BUTTON, true)
                _keepStageCardWhilePlaying.value = prefs.getBoolean(KEY_KEEP_STAGE_CARD_PLAYING, false)
                _hidePlayButton.value = prefs.getBoolean(KEY_HIDE_PLAY_BUTTON, false)
                _trailerCaptureEnabled.value = prefs.getBoolean(KEY_TRAILER_CAPTURE_ENABLED, false)
                _viperGirlsEnabled.value = prefs.getBoolean(KEY_VIPERGIRLS_ENABLED, true)
                hydrated = true
            }
        }
    }

    fun setStageCardsEnabled(context: Context, enabled: Boolean) {
        _stageCardsEnabled.value = enabled
        hydrated = true
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_STAGE_CARDS_ENABLED, enabled)
                .apply()
        }
    }

    fun setDominantColorSource(context: Context, source: DominantColorSource) {
        _dominantColorSource.value = source
        hydrated = true
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_DOMINANT_COLOR_SOURCE, source.id)
                .apply()
        }
    }

    fun setDominantPlayButtonEnabled(context: Context, enabled: Boolean) {
        _dominantPlayButtonEnabled.value = enabled
        hydrated = true
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_DOMINANT_PLAY_BUTTON, enabled)
                .apply()
        }
    }

    fun setKeepStageCardWhilePlaying(context: Context, enabled: Boolean) {
        _keepStageCardWhilePlaying.value = enabled
        hydrated = true
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_KEEP_STAGE_CARD_PLAYING, enabled)
                .apply()
        }
    }

    fun setHidePlayButton(context: Context, hidden: Boolean) {
        _hidePlayButton.value = hidden
        hydrated = true
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_HIDE_PLAY_BUTTON, hidden)
                .apply()
        }
    }

    fun setTrailerCaptureEnabled(context: Context, enabled: Boolean) {
        _trailerCaptureEnabled.value = enabled
        hydrated = true
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_TRAILER_CAPTURE_ENABLED, enabled)
                .apply()
        }
    }

    fun setViperGirlsEnabled(context: Context, enabled: Boolean) {
        _viperGirlsEnabled.value = enabled
        hydrated = true
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_VIPERGIRLS_ENABLED, enabled)
                .apply()
        }
    }
}

/**
 * Shared visual tokens replicating the Kentai Episode "Tap to play" stage card style:
 * vertical translucent scrim over the dominant backdrop, crisp subtle hairline rim,
 * and dark translucent pill chips.
 */
object SceneStageCardTokens {
    val CornerRadius = androidx.compose.ui.unit.Dp(20f)
    val BorderWidth = androidx.compose.ui.unit.Dp(1f)

    fun cardBrush(isLight: Boolean): androidx.compose.ui.graphics.Brush =
        if (isLight) {
            androidx.compose.ui.graphics.Brush.verticalGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.64f),
                    Color.White.copy(alpha = 0.50f),
                    Color.White.copy(alpha = 0.42f)
                )
            )
        } else {
            androidx.compose.ui.graphics.Brush.verticalGradient(
                colors = listOf(
                    Color.Black.copy(alpha = 0.24f),
                    Color.Black.copy(alpha = 0.38f),
                    Color.Black.copy(alpha = 0.62f)
                )
            )
        }

    fun heroScrimBrush(): androidx.compose.ui.graphics.Brush =
        androidx.compose.ui.graphics.Brush.verticalGradient(
            colors = listOf(
                Color.Black.copy(alpha = 0.18f),
                Color.Black.copy(alpha = 0.36f),
                Color.Black.copy(alpha = 0.72f)
            )
        )

    fun photosetScrimBrush(): androidx.compose.ui.graphics.Brush =
        androidx.compose.ui.graphics.Brush.verticalGradient(
            colors = listOf(
                Color.Black.copy(alpha = 0.10f),
                Color.Black.copy(alpha = 0.22f),
                Color.Black.copy(alpha = 0.56f)
            )
        )

    fun borderColor(isLight: Boolean): Color =
        if (isLight) Color.Black.copy(alpha = 0.09f) else Color.White.copy(alpha = 0.18f)

    fun pillBackgroundColor(isLight: Boolean): Color =
        if (isLight) Color.White.copy(alpha = 0.72f) else Color.Black.copy(alpha = 0.52f)

    fun pillBorderColor(isLight: Boolean): Color =
        if (isLight) Color.Black.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.18f)

    fun bottomFadeColor(isLight: Boolean): Color =
        if (isLight) Color.White.copy(alpha = 0.85f) else Color.Black.copy(alpha = 0.68f)
}

/**
 * Lightweight, dependency-free dominant color extractor inspired by perceptual palette quantization.
 * - Supports both scene cover photos and transparent/SVG/monochrome studio logos.
 * - Normalizes HTTP/HTTPS URLs and preserves aspect ratio during bitmap conversion.
 * - Deduplicates concurrent extractions and caches raw ARGB results in an [LruCache].
 * - Shapes contrast-safe palettes for Dark, true-black AMOLED, and Light themes.
 */
object SceneDominantColorExtractor {

    private const val SAMPLE_SIZE_PX = 48
    private const val LOGO_SAMPLE_SIZE_PX = 96
    private const val HUE_BINS = 24
    private const val SAT_BINS = 3
    private const val VAL_BINS = 3
    private const val BUCKET_COUNT = HUE_BINS * SAT_BINS * VAL_BINS

    private const val FAILED_URL_TTL_MS = 5 * 60 * 1000L
    private const val MAX_FAILED_CACHE_SIZE = 128

    private class InFlightExtraction(
        val deferred: Deferred<Int?>
    ) {
        val refCount = AtomicInteger(0)
    }

    private val rawColorCache = LruCache<String, Int>(192)
    private val failedUrlTimestamps = ConcurrentHashMap<String, Long>()
    private val inFlightTasks = ConcurrentHashMap<String, InFlightExtraction>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    internal fun normalizeImageUrl(url: String?): String {
        val trimmed = url?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        return if (trimmed.startsWith("http://", ignoreCase = true)) {
            "https://" + trimmed.substring(7)
        } else {
            trimmed
        }
    }

    private fun cacheKeyForUrl(normalizedUrl: String, isLogoMode: Boolean): String {
        return if (isLogoMode) "logo:$normalizedUrl" else "cover:$normalizedUrl"
    }

    private fun cacheKeyForDrawable(@DrawableRes drawableRes: Int): String = "res:$drawableRes"

    fun getCachedColor(url: String, isLogoMode: Boolean = false): Color? {
        val clean = normalizeImageUrl(url)
        if (clean.isEmpty()) return null
        return rawColorCache.get(cacheKeyForUrl(clean, isLogoMode))?.let { Color(it) }
    }

    fun getCachedDrawableColor(@DrawableRes drawableRes: Int?): Color? {
        if (drawableRes == null || drawableRes == 0) return null
        return rawColorCache.get(cacheKeyForDrawable(drawableRes))?.let { Color(it) }
    }

    fun clearMemoryCache() {
        rawColorCache.evictAll()
        failedUrlTimestamps.clear()
    }

    private fun isRecentlyFailed(cacheKey: String): Boolean {
        val ts = failedUrlTimestamps[cacheKey] ?: return false
        return if (System.currentTimeMillis() - ts < FAILED_URL_TTL_MS) {
            true
        } else {
            failedUrlTimestamps.remove(cacheKey, ts)
            false
        }
    }

    private fun recordFailedUrl(cacheKey: String) {
        if (failedUrlTimestamps.size >= MAX_FAILED_CACHE_SIZE) {
            val now = System.currentTimeMillis()
            failedUrlTimestamps.entries.removeIf { now - it.value >= FAILED_URL_TTL_MS }
            if (failedUrlTimestamps.size >= MAX_FAILED_CACHE_SIZE) {
                failedUrlTimestamps.clear()
            }
        }
        failedUrlTimestamps[cacheKey] = System.currentTimeMillis()
    }

    suspend fun extractColorFromUrl(
        context: Context,
        primaryUrl: String,
        fallbackUrl: String? = null,
        isPrimaryLogo: Boolean = false,
        @DrawableRes fallbackDrawableRes: Int? = null
    ): Color? {
        val appContext = context.applicationContext
        val cleanPrimary = normalizeImageUrl(primaryUrl)
        val cleanFallback = normalizeImageUrl(fallbackUrl)

        if (cleanPrimary.isNotEmpty()) {
            val primaryKey = cacheKeyForUrl(cleanPrimary, isPrimaryLogo)
            rawColorCache.get(primaryKey)?.let { return Color(it) }
            if (!isRecentlyFailed(primaryKey)) {
                val result = extractSingleUrl(appContext, cleanPrimary, isPrimaryLogo)
                if (result != null) return Color(result)
            }
        }

        if (isPrimaryLogo && fallbackDrawableRes != null && fallbackDrawableRes != 0) {
            val resColor = extractFromDrawableRes(appContext, fallbackDrawableRes)
            if (resColor != null) return Color(resColor)
        }

        if (cleanFallback.isNotEmpty() && cleanFallback != cleanPrimary) {
            val fallbackKey = cacheKeyForUrl(cleanFallback, isLogoMode = false)
            rawColorCache.get(fallbackKey)?.let { return Color(it) }
            if (!isRecentlyFailed(fallbackKey)) {
                val result = extractSingleUrl(appContext, cleanFallback, isLogoMode = false)
                if (result != null) return Color(result)
            }
        }

        if (!isPrimaryLogo && fallbackDrawableRes != null && fallbackDrawableRes != 0) {
            val resColor = extractFromDrawableRes(appContext, fallbackDrawableRes)
            if (resColor != null) return Color(resColor)
        }

        return null
    }

    private suspend fun extractFromDrawableRes(
        appContext: Context,
        @DrawableRes drawableRes: Int
    ): Int? {
        val key = cacheKeyForDrawable(drawableRes)
        rawColorCache.get(key)?.let { return it }
        return withContext(Dispatchers.Default) {
            runCatching {
                val drawable = ContextCompat.getDrawable(appContext, drawableRes) ?: return@runCatching null
                val (targetW, targetH) = computeSampleDimensions(
                    intrinsicWidth = drawable.intrinsicWidth,
                    intrinsicHeight = drawable.intrinsicHeight,
                    maxSizePx = LOGO_SAMPLE_SIZE_PX
                )
                val bitmap = drawable.toBitmap(width = targetW, height = targetH, config = Bitmap.Config.ARGB_8888)
                val extracted = extractDominantColorFromBitmap(bitmap, isLogoMode = true)
                if (extracted != null) {
                    rawColorCache.put(key, extracted)
                }
                extracted
            }.getOrNull()
        }
    }

    private fun computeSampleDimensions(
        intrinsicWidth: Int,
        intrinsicHeight: Int,
        maxSizePx: Int
    ): Pair<Int, Int> {
        if (intrinsicWidth <= 0 || intrinsicHeight <= 0) {
            return maxSizePx to maxSizePx
        }
        val longest = max(intrinsicWidth, intrinsicHeight)
        if (longest <= maxSizePx) {
            return intrinsicWidth.coerceAtLeast(1) to intrinsicHeight.coerceAtLeast(1)
        }
        val scale = maxSizePx.toFloat() / longest.toFloat()
        val w = (intrinsicWidth * scale).roundToInt().coerceIn(1, maxSizePx)
        val h = (intrinsicHeight * scale).roundToInt().coerceIn(1, maxSizePx)
        return w to h
    }

    private suspend fun extractSingleUrl(
        appContext: Context,
        normalizedUrl: String,
        isLogoMode: Boolean
    ): Int? {
        val cacheKey = cacheKeyForUrl(normalizedUrl, isLogoMode)
        rawColorCache.get(cacheKey)?.let { return it }
        if (isRecentlyFailed(cacheKey)) return null

        val maxSamplePx = if (isLogoMode) LOGO_SAMPLE_SIZE_PX else SAMPLE_SIZE_PX

        val task = inFlightTasks.compute(cacheKey) { _, existing ->
            if (existing != null && existing.deferred.isActive) {
                existing.refCount.incrementAndGet()
                existing
            } else {
                val created = InFlightExtraction(
                    scope.async(start = CoroutineStart.LAZY) {
                        try {
                            val request = ImageRequest.Builder(appContext)
                                .data(normalizedUrl)
                                .size(maxSamplePx, maxSamplePx)
                                .scale(Scale.FIT)
                                .precision(Precision.INEXACT)
                                .allowHardware(false)
                                .allowRgb565(false)
                                .memoryCachePolicy(CachePolicy.ENABLED)
                                .diskCachePolicy(CachePolicy.ENABLED)
                                .build()

                            val result = appContext.imageLoader.execute(request)
                            if (result is SuccessResult) {
                                val drawable = result.drawable
                                val bitmap = runCatching {
                                    val existingBmp = (drawable as? BitmapDrawable)?.bitmap
                                    if (
                                        existingBmp != null &&
                                        !existingBmp.isRecycled &&
                                        existingBmp.config != Bitmap.Config.HARDWARE &&
                                        max(existingBmp.width, existingBmp.height) <= maxSamplePx
                                    ) {
                                        existingBmp
                                    } else {
                                        val (w, h) = computeSampleDimensions(
                                            intrinsicWidth = drawable.intrinsicWidth,
                                            intrinsicHeight = drawable.intrinsicHeight,
                                            maxSizePx = maxSamplePx
                                        )
                                        drawable.toBitmap(
                                            width = w,
                                            height = h,
                                            config = Bitmap.Config.ARGB_8888
                                        )
                                    }
                                }.getOrNull()
                                val extracted = bitmap?.let {
                                    extractDominantColorFromBitmap(it, isLogoMode = isLogoMode)
                                }
                                if (extracted != null) {
                                    rawColorCache.put(cacheKey, extracted)
                                    failedUrlTimestamps.remove(cacheKey)
                                    extracted
                                } else {
                                    recordFailedUrl(cacheKey)
                                    null
                                }
                            } else {
                                recordFailedUrl(cacheKey)
                                null
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            recordFailedUrl(cacheKey)
                            null
                        } finally {
                            inFlightTasks.remove(cacheKey)
                        }
                    }
                )
                created.refCount.incrementAndGet()
                created
            }
        } ?: return null

        task.deferred.start()
        var released = false
        return try {
            withContext(Dispatchers.IO) { task.deferred.await() }
        } catch (ce: CancellationException) {
            if (!released) {
                released = true
                if (task.refCount.decrementAndGet() <= 0) {
                    task.deferred.cancel()
                    inFlightTasks.remove(cacheKey, task)
                }
            }
            throw ce
        } finally {
            if (!released) {
                released = true
                task.refCount.decrementAndGet()
            }
        }
    }

    private fun detectLogoBakedBackgroundBox(
        pixels: IntArray,
        width: Int,
        height: Int
    ): Int? {
        if (width < 4 || height < 4) return null
        val borderColors = ArrayList<Int>(width * 2 + height * 2)
        for (x in 0 until width) {
            borderColors.add(pixels[x])
            borderColors.add(pixels[(height - 1) * width + x])
        }
        for (y in 1 until height - 1) {
            borderColors.add(pixels[y * width])
            borderColors.add(pixels[y * width + (width - 1)])
        }
        val opaqueBorders = borderColors.filter { ((it ushr 24) and 0xFF) >= 200 }
        // Only treat as a baked-in box when most of the frame border itself is opaque
        if (opaqueBorders.size < borderColors.size * 0.70f) return null

        val seed = opaqueBorders.firstOrNull() ?: return null
        val sr = (seed ushr 16) and 0xFF
        val sg = (seed ushr 8) and 0xFF
        val sb = seed and 0xFF
        val hsv = FloatArray(3)
        android.graphics.Color.RGBToHSV(sr, sg, sb, hsv)
        // Only suppress neutral/dark/white baked-in boxes (avoid suppressing a brand-colored full icon)
        if (hsv[1] >= 0.18f && hsv[2] in 0.18f..0.88f) return null

        var matchCount = 0
        for (px in opaqueBorders) {
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            if (abs(r - sr) <= 22 && abs(g - sg) <= 22 && abs(b - sb) <= 22) {
                matchCount++
            }
        }
        return if (matchCount >= opaqueBorders.size * 0.75f) seed else null
    }

    /**
     * Quantizes visible pixels into HSV buckets.
     * - For scene covers (`isLogoMode = false`): favors chromatic, well-exposed colors near
     *   the interior of the frame over black letterboxing, blown highlights, or grays.
     * - For studio logos (`isLogoMode = true`): keeps thin anti-aliased strokes (`alpha >= 64`),
     *   removes center-crop bias, suppresses baked-in black/white bounding boxes when colorful
     *   logo ink exists, and cleanly supports monochrome white/black/gray logos.
     */
    internal fun extractDominantColorFromBitmap(
        bitmap: Bitmap,
        isLogoMode: Boolean = false
    ): Int? {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return null

        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        val bucketWeight = FloatArray(BUCKET_COUNT)
        val bucketRed = DoubleArray(BUCKET_COUNT)
        val bucketGreen = DoubleArray(BUCKET_COUNT)
        val bucketBlue = DoubleArray(BUCKET_COUNT)

        val hsv = FloatArray(3)
        var fallbackRed = 0.0
        var fallbackGreen = 0.0
        var fallbackBlue = 0.0
        var fallbackWeight = 0.0

        val minAlpha = if (isLogoMode) 64 else 180
        val bakedBoxColor = if (isLogoMode) detectLogoBakedBackgroundBox(pixels, width, height) else null
        val boxR = bakedBoxColor?.let { (it ushr 16) and 0xFF } ?: -1
        val boxG = bakedBoxColor?.let { (it ushr 8) and 0xFF } ?: -1
        val boxB = bakedBoxColor?.let { it and 0xFF } ?: -1

        val centerX = (width - 1) * 0.5f
        val centerY = (height - 1) * 0.45f
        val maxDistX = centerX.coerceAtLeast(1f)
        val maxDistY = ((height - 1) * 0.55f).coerceAtLeast(1f)

        for (y in 0 until height) {
            val dy = abs(y - centerY) / maxDistY
            for (x in 0 until width) {
                val pixel = pixels[y * width + x]
                val alpha = (pixel ushr 24) and 0xFF
                if (alpha < minAlpha) continue

                val alphaWeight = alpha / 255f
                val r = (pixel ushr 16) and 0xFF
                val g = (pixel ushr 8) and 0xFF
                val b = pixel and 0xFF

                val isBakedBoxPixel = bakedBoxColor != null &&
                    abs(r - boxR) <= 22 &&
                    abs(g - boxG) <= 22 &&
                    abs(b - boxB) <= 22

                android.graphics.Color.RGBToHSV(r, g, b, hsv)
                val hue = hsv[0]
                val sat = hsv[1]
                val value = hsv[2]

                // Track fallback average across all visible pixels (including pure white/black logos).
                val fbMultiplier = when {
                    isBakedBoxPixel -> 0.05
                    isLogoMode -> alphaWeight.toDouble()
                    value in 0.08f..0.94f -> (0.5 + value * 0.5) * alphaWeight
                    else -> 0.25 * alphaWeight
                }
                fallbackRed += r * fbMultiplier
                fallbackGreen += g * fbMultiplier
                fallbackBlue += b * fbMultiplier
                fallbackWeight += fbMultiplier

                if (isBakedBoxPixel) continue

                // Skip extreme blacks, pure whites, and colorless grays when scoring chromatic hue.
                val minChromaticSat = if (isLogoMode) 0.12f else 0.10f
                if (value < 0.09f || (value > 0.96f && sat < 0.14f) || sat < minChromaticSat) continue

                val centerBias = if (isLogoMode) {
                    1.0f
                } else {
                    val dx = abs(x - centerX) / maxDistX
                    (1.18f - 0.35f * (dx * dx + dy * dy).coerceIn(0f, 1.5f)).coerceAtLeast(0.65f)
                }

                val satBoost = when {
                    sat < 0.22f -> 0.45f
                    sat < 0.78f -> 0.95f + (sat - 0.22f) * 0.95f
                    else -> 1.45f
                }
                val valBoost = if (isLogoMode) {
                    when {
                        value < 0.18f -> 0.65f
                        value <= 0.92f -> 1.15f
                        else -> 0.95f
                    }
                } else {
                    when {
                        value < 0.22f -> 0.55f
                        value <= 0.85f -> 1.0f + (1f - abs(value - 0.52f) / 0.34f).coerceIn(0f, 1f) * 0.4f
                        else -> 0.72f
                    }
                }
                val weight = alphaWeight * centerBias * satBoost * valBoost

                val hBin = ((hue / 360f) * HUE_BINS).toInt().coerceIn(0, HUE_BINS - 1)
                val sBin = (sat * SAT_BINS).toInt().coerceIn(0, SAT_BINS - 1)
                val vBin = (value * VAL_BINS).toInt().coerceIn(0, VAL_BINS - 1)
                val bucket = (hBin * SAT_BINS + sBin) * VAL_BINS + vBin

                bucketWeight[bucket] += weight
                bucketRed[bucket] += r * weight
                bucketGreen[bucket] += g * weight
                bucketBlue[bucket] += b * weight
            }
        }

        var bestBucket = -1
        var bestScore = 0f
        for (i in 0 until BUCKET_COUNT) {
            if (bucketWeight[i] > bestScore) {
                bestScore = bucketWeight[i]
                bestBucket = i
            }
        }

        return if (bestBucket >= 0 && bestScore > 0f) {
            val w = bucketWeight[bestBucket].toDouble()
            val r = (bucketRed[bestBucket] / w).toInt().coerceIn(0, 255)
            val g = (bucketGreen[bestBucket] / w).toInt().coerceIn(0, 255)
            val b = (bucketBlue[bestBucket] / w).toInt().coerceIn(0, 255)
            android.graphics.Color.rgb(r, g, b)
        } else if (fallbackWeight > 0.0) {
            val r = (fallbackRed / fallbackWeight).toInt().coerceIn(0, 255)
            val g = (fallbackGreen / fallbackWeight).toInt().coerceIn(0, 255)
            val b = (fallbackBlue / fallbackWeight).toInt().coerceIn(0, 255)
            android.graphics.Color.rgb(r, g, b)
        } else {
            null
        }
    }

    private fun hsvWithMaxLuminance(
        hue: Float,
        sat: Float,
        targetVal: Float,
        maxRelativeLuminance: Float
    ): Color {
        var v = targetVal.coerceIn(0.04f, 1f)
        var candidate = Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, sat, v)))
        // Iteratively cap HSV value if perceptual hue brightness (e.g. Yellow/Cyan/Green) exceeds max luminance.
        repeat(5) {
            val lum = candidate.luminance()
            if (lum <= maxRelativeLuminance || v <= 0.05f) return candidate
            val ratio = (maxRelativeLuminance / lum.coerceAtLeast(0.001f)).coerceIn(0.55f, 0.94f)
            v = (v * kotlin.math.sqrt(ratio)).coerceAtLeast(0.05f)
            candidate = Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, sat, v)))
        }
        return candidate
    }

    private fun wcagContrastRatio(a: Color, b: Color): Float {
        val la = a.luminance()
        val lb = b.luminance()
        val lighter = max(la, lb)
        val darker = min(la, lb)
        return (lighter + 0.05f) / (darker + 0.05f)
    }

    /**
     * Shapes a raw dominant color into a balanced, contrast-safe atmospheric backdrop
     * + top header palette matching Dark, true-black AMOLED, or Light themes.
     * Monochrome/achromatic inputs stay crisp neutral graphite/pearl instead of turning fake red.
     */
    fun buildPalette(
        rawColor: Color,
        themePalette: VaultPalette
    ): SceneDominantPalette {
        val isLight = themePalette.bg.luminance() > 0.5f
        val isAmoled = !isLight && themePalette.bg.luminance() < 0.002f
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(rawColor.toArgb(), hsv)
        val hue = hsv[0]
        val rawSat = hsv[1]
        val isMonochrome = rawSat < 0.08f

        if (isMonochrome) {
            val rawLum = rawColor.luminance().coerceIn(0f, 1f)
            return if (isLight) {
                val tintStrength = if (rawLum > 0.7f) 0.35f else 0.65f
                val topTone = lerp(themePalette.bg, Color(0xFFE6E9EF), tintStrength)
                val midTone = lerp(themePalette.bg, Color(0xFFF0F2F6), 0.45f)
                val headerTone = lerp(themePalette.surface, Color(0xFFE9ECF2), tintStrength)
                val cardTone = lerp(Color.White, Color(0xFFF3F5F8), 0.65f)
                val chipTone = lerp(themePalette.surface, Color(0xFFE5E8EE), 0.72f)
                val playBtn = Color(0xFF2B2E36)
                SceneDominantPalette(
                    headerColor = headerTone,
                    topBackdropColor = topTone,
                    midBackdropColor = midTone,
                    bottomBackdropColor = themePalette.bg,
                    surfacePillColor = Color.Black.copy(alpha = 0.055f),
                    onContainerColor = themePalette.textPrimary,
                    onContainerSecondaryColor = themePalette.textSecondary,
                    isExtracted = true,
                    cardColor = cardTone,
                    chipColor = chipTone,
                    playButtonColor = playBtn,
                    onPlayButtonColor = Color.White,
                    actionAccentColor = Color(0xFF1F232B),
                    borderColor = Color.Black.copy(alpha = 0.10f)
                )
            } else {
                val headerTone = if (isAmoled) Color(0xFF141519) else Color(0xFF1E2026)
                val topTone = if (isAmoled) Color(0xFF181A1F) else Color(0xFF252830)
                val midTone = if (isAmoled) Color(0xFF0B0C0F) else Color(0xFF16181D)
                val bottomTone = if (isAmoled) themePalette.bg else lerp(Color(0xFF101216), themePalette.bg, 0.45f)
                val cardTone = if (isAmoled) Color(0xFF131418) else Color(0xFF1C1E24)
                val chipTone = if (isAmoled) Color(0xFF22242B) else Color(0xFF2B2E37)
                val playBtn = if (rawLum > 0.65f) Color(0xFFE6E8EE) else Color(0xFF3A3E4A)
                val onPlayBtn = if (playBtn.luminance() > 0.42f) Color(0xFF141418) else Color.White
                SceneDominantPalette(
                    headerColor = headerTone,
                    topBackdropColor = topTone,
                    midBackdropColor = midTone,
                    bottomBackdropColor = bottomTone,
                    surfacePillColor = Color.White.copy(alpha = 0.09f),
                    onContainerColor = Color(0xFFF6F7FA),
                    onContainerSecondaryColor = Color.White.copy(alpha = 0.78f),
                    isExtracted = true,
                    cardColor = cardTone,
                    chipColor = chipTone,
                    playButtonColor = playBtn,
                    onPlayButtonColor = onPlayBtn,
                    actionAccentColor = Color(0xFFF6F7FA),
                    borderColor = Color.White.copy(alpha = 0.16f)
                )
            }
        }

        val playSat = rawSat.coerceIn(0.32f, 0.85f)
        val playVal = if (isLight) 0.56f else 0.62f
        val playBtn = Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, playSat, playVal)))
        val onPlayBtn = if (playBtn.luminance() > 0.42f) Color(0xFF141418) else Color.White

        return if (isLight) {
            val softSat = rawSat.coerceIn(0.12f, 0.38f)
            val headerTint = Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, softSat * 0.92f, 0.90f)))
            val topTint = Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, softSat, 0.87f)))
            val midTint = Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, softSat * 0.65f, 0.94f)))
            val cardTint = Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, softSat * 0.45f, 0.99f)))
            val chipTint = Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, softSat * 0.72f, 0.93f)))
            val topBackdrop = lerp(themePalette.bg, topTint, 0.78f)
            val primaryText = themePalette.textPrimary
            val secondaryText = if (wcagContrastRatio(themePalette.textSecondary, topBackdrop) >= 4.5f) {
                themePalette.textSecondary
            } else {
                themePalette.textPrimary.copy(alpha = 0.78f)
            }
            val lightActionCandidate = hsvWithMaxLuminance(
                hue = hue,
                sat = rawSat.coerceIn(0.50f, 0.88f),
                targetVal = 0.48f,
                maxRelativeLuminance = 0.14f
            )
            val actionAccent = if (wcagContrastRatio(lightActionCandidate, topBackdrop) >= 4.5f) {
                lightActionCandidate
            } else {
                primaryText
            }
            SceneDominantPalette(
                headerColor = lerp(themePalette.surface, headerTint, 0.72f),
                topBackdropColor = topBackdrop,
                midBackdropColor = lerp(themePalette.bg, midTint, 0.48f),
                bottomBackdropColor = themePalette.bg,
                surfacePillColor = Color.Black.copy(alpha = 0.055f),
                onContainerColor = primaryText,
                onContainerSecondaryColor = secondaryText,
                isExtracted = true,
                cardColor = lerp(Color.White, cardTint, 0.62f),
                chipColor = lerp(themePalette.surface, chipTint, 0.72f),
                playButtonColor = playBtn,
                onPlayButtonColor = onPlayBtn,
                actionAccentColor = actionAccent,
                borderColor = primaryText.copy(alpha = 0.12f)
            )
        } else {
            // Preserve the cover's mood while bounding luminance so white text stays crisp even on yellow/cyan hues.
            val richSat = rawSat.coerceIn(0.24f, 0.68f)
            val headerTone = hsvWithMaxLuminance(
                hue = hue,
                sat = richSat * 0.92f,
                targetVal = if (isAmoled) 0.24f else 0.30f,
                maxRelativeLuminance = 0.055f
            )
            val topTone = hsvWithMaxLuminance(
                hue = hue,
                sat = richSat,
                targetVal = if (isAmoled) 0.29f else 0.35f,
                maxRelativeLuminance = 0.072f
            )
            val midTone = hsvWithMaxLuminance(
                hue = hue,
                sat = richSat * 0.85f,
                targetVal = if (isAmoled) 0.15f else 0.20f,
                maxRelativeLuminance = 0.032f
            )
            val bottomTone = if (isAmoled) {
                themePalette.bg
            } else {
                val rawBottom = hsvWithMaxLuminance(
                    hue = hue,
                    sat = richSat * 0.65f,
                    targetVal = 0.11f,
                    maxRelativeLuminance = 0.015f
                )
                lerp(rawBottom, themePalette.bg, 0.35f)
            }
            val cardTone = hsvWithMaxLuminance(
                hue = hue,
                sat = richSat * 0.62f,
                targetVal = if (isAmoled) 0.15f else 0.19f,
                maxRelativeLuminance = 0.036f
            )
            val chipTone = hsvWithMaxLuminance(
                hue = hue,
                sat = richSat * 0.56f,
                targetVal = if (isAmoled) 0.22f else 0.27f,
                maxRelativeLuminance = 0.055f
            )
            val darkActionAccent = Color(
                android.graphics.Color.HSVToColor(
                    floatArrayOf(hue, rawSat.coerceIn(0.30f, 0.62f), 0.96f)
                )
            )
            val primaryOnContainer = Color(0xFFF6F7FA)
            val secondaryOnContainer = if (wcagContrastRatio(Color.White.copy(alpha = 0.78f), topTone) >= 4.5f) {
                Color.White.copy(alpha = 0.78f)
            } else {
                Color.White.copy(alpha = 0.86f)
            }
            SceneDominantPalette(
                headerColor = headerTone,
                topBackdropColor = topTone,
                midBackdropColor = midTone,
                bottomBackdropColor = bottomTone,
                surfacePillColor = Color.White.copy(alpha = 0.085f),
                onContainerColor = primaryOnContainer,
                onContainerSecondaryColor = secondaryOnContainer,
                isExtracted = true,
                cardColor = cardTone,
                chipColor = chipTone,
                playButtonColor = playBtn,
                onPlayButtonColor = onPlayBtn,
                actionAccentColor = if (wcagContrastRatio(darkActionAccent, midTone) >= 4.5f) darkActionAccent else primaryOnContainer,
                borderColor = Color.White.copy(alpha = 0.14f)
            )
        }
    }
}

/**
 * Remembers and smoothly animates the dominant color backdrop palette for a scene cover or studio logo.
 * When [enabled] is false or before extraction completes, seamlessly uses [themePalette] defaults.
 */
@Composable
fun rememberSceneDominantPalette(
    coverUrl: String?,
    fallbackCoverUrl: String? = null,
    enabled: Boolean,
    themePalette: VaultPalette,
    fallbackPalette: SceneDominantPalette? = null,
    isPrimaryLogo: Boolean = false,
    @DrawableRes fallbackDrawableRes: Int? = null
): SceneDominantPalette {
    val context = LocalContext.current
    val cleanPrimary = SceneDominantColorExtractor.normalizeImageUrl(coverUrl)
    val cleanFallback = SceneDominantColorExtractor.normalizeImageUrl(fallbackCoverUrl)
    val cleanRes = fallbackDrawableRes?.takeIf { it != 0 }

    fun peekCached(): Color? {
        if (!enabled) return null
        return SceneDominantColorExtractor.getCachedColor(cleanPrimary, isLogoMode = isPrimaryLogo)
            ?: (if (isPrimaryLogo) SceneDominantColorExtractor.getCachedDrawableColor(cleanRes) else null)
            ?: SceneDominantColorExtractor.getCachedColor(cleanFallback, isLogoMode = false)
            ?: SceneDominantColorExtractor.getCachedDrawableColor(cleanRes)
    }

    var rawColor by remember(cleanPrimary, cleanFallback, enabled, isPrimaryLogo, cleanRes) {
        mutableStateOf(peekCached())
    }

    LaunchedEffect(cleanPrimary, cleanFallback, enabled, isPrimaryLogo, cleanRes) {
        if (!enabled) {
            rawColor = null
            return@LaunchedEffect
        }
        val cached = peekCached()
        if (cached != null) {
            rawColor = cached
            return@LaunchedEffect
        }
        val extracted = SceneDominantColorExtractor.extractColorFromUrl(
            context = context,
            primaryUrl = cleanPrimary,
            fallbackUrl = cleanFallback,
            isPrimaryLogo = isPrimaryLogo,
            fallbackDrawableRes = cleanRes
        )
        rawColor = extracted
    }

    val target = remember(enabled, rawColor, themePalette, fallbackPalette) {
        val extracted = if (enabled) rawColor else null
        when {
            extracted != null -> SceneDominantColorExtractor.buildPalette(extracted, themePalette)
            fallbackPalette != null -> fallbackPalette
            else -> SceneDominantPalette(
                headerColor = themePalette.surface,
                topBackdropColor = themePalette.bg,
                midBackdropColor = themePalette.bg,
                bottomBackdropColor = themePalette.bg,
                surfacePillColor = themePalette.surface.copy(alpha = 0.4f),
                onContainerColor = themePalette.textPrimary,
                onContainerSecondaryColor = themePalette.textSecondary,
                isExtracted = false,
                cardColor = themePalette.cardBg,
                chipColor = themePalette.surface,
                playButtonColor = Color.Black.copy(alpha = 0.55f),
                onPlayButtonColor = Color.White,
                actionAccentColor = themePalette.textPrimary,
                borderColor = themePalette.border
            )
        }
    }

    if (!enabled) {
        return target
    }

    val colorSpec = remember {
        tween<Color>(durationMillis = 520, easing = AppMotion.SmoothEaseOut)
    }
    val headerColor by animateColorAsState(target.headerColor, colorSpec, label = "dominant_header_color")
    val topColor by animateColorAsState(target.topBackdropColor, colorSpec, label = "dominant_top_color")
    val midColor by animateColorAsState(target.midBackdropColor, colorSpec, label = "dominant_mid_color")
    val bottomColor by animateColorAsState(target.bottomBackdropColor, colorSpec, label = "dominant_bottom_color")
    val surfacePillColor by animateColorAsState(target.surfacePillColor, colorSpec, label = "dominant_pill_color")
    val onContainerColor by animateColorAsState(target.onContainerColor, colorSpec, label = "dominant_on_container")
    val onSecondaryColor by animateColorAsState(target.onContainerSecondaryColor, colorSpec, label = "dominant_on_secondary")
    val cardColor by animateColorAsState(target.cardColor, colorSpec, label = "dominant_card_color")
    val chipColor by animateColorAsState(target.chipColor, colorSpec, label = "dominant_chip_color")
    val playButtonColor by animateColorAsState(target.playButtonColor, colorSpec, label = "dominant_play_button_color")
    val onPlayButtonColor by animateColorAsState(target.onPlayButtonColor, colorSpec, label = "dominant_on_play_button_color")
    val actionAccentColor by animateColorAsState(target.actionAccentColor, colorSpec, label = "dominant_action_accent_color")
    val borderColor by animateColorAsState(target.borderColor, colorSpec, label = "dominant_border_color")

    return SceneDominantPalette(
        headerColor = headerColor,
        topBackdropColor = topColor,
        midBackdropColor = midColor,
        bottomBackdropColor = bottomColor,
        surfacePillColor = surfacePillColor,
        onContainerColor = onContainerColor,
        onContainerSecondaryColor = onSecondaryColor,
        isExtracted = target.isExtracted,
        cardColor = cardColor,
        chipColor = chipColor,
        playButtonColor = playButtonColor,
        onPlayButtonColor = onPlayButtonColor,
        actionAccentColor = actionAccentColor,
        borderColor = borderColor
    )
}
