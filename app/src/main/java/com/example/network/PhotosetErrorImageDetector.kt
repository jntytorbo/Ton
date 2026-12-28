package com.example.network

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.abs

/**
 * Multi-layer detector for deleted, expired, moved, or placeholder error images returned
 * by external image hosts (e.g. ImageTwist's HTTP-200 banner:
 * "Imagetwist.com Error: This image is deleted or moved from our servers.").
 *
 * Designed for zero latency impact on normal photos:
 * - Layer 1: Instant URL / redirect path check (0ms).
 * - Layer 2: Instant thread-safe LRU verdict cache (0ms).
 * - Layer 3: Fast bitmap geometry & solid-background uniformity pre-filter (<1ms).
 * - Layer 4: On-device ML Kit Latin OCR invoked strictly for suspicious candidates
 *   (wide banners, tiny placeholders, or flat solid-background text graphics).
 */
object PhotosetErrorImageDetector {

    enum class Verdict {
        VALID,
        ERROR
    }

    private const val MAX_CACHE_ENTRIES = 800
    private val verdictCache = object : LinkedHashMap<String, Verdict>(MAX_CACHE_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Verdict>?): Boolean {
            return size > MAX_CACHE_ENTRIES
        }
    }

    private val latinRecognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    private val KNOWN_ERROR_URL_SUBSTRINGS = listOf(
        "now_printing",
        "no_image",
        "no-image",
        "noimage",
        "image_removed",
        "image-removed",
        "img_removed",
        "image_deleted",
        "image-deleted",
        "img_deleted",
        "file_deleted",
        "file_removed",
        "pic_removed",
        "pic_deleted",
        "image_not_found",
        "image-not-found",
        "img_not_found",
        "file_not_found",
        "not_found.",
        "not-found.",
        "notfound.",
        "/notfound/",
        "/not_found/",
        "/deleted.",
        "/removed.",
        "/expired.",
        "/missing.",
        "/error.png",
        "/error.jpg",
        "/error.jpeg",
        "/error.gif",
        "/error.webp",
        "/404.png",
        "/404.jpg",
        "/404.jpeg",
        "/404.gif",
        "/404.webp",
        "/removed_",
        "/deleted_",
        "/nohotlink",
        "/no_hotlink",
        "/hotlink",
        "placeholder.jpg",
        "placeholder.png",
        "placeholder.gif",
        "imagetwist.com/images/",
        "imagetwist.com/static/",
        "imagetwist.com/error",
        "imgtwist.com/images/",
        "imgtwist.com/error",
        "imagebam.com/images/no",
        "imagevenue.com/images/no",
        "postimg.cc/error"
    )

    private val ERROR_PHRASE_PATTERNS = listOf(
        "this image is deleted",
        "this image has been deleted",
        "image is deleted",
        "deleted or moved from our servers",
        "moved from our servers",
        "image has been removed",
        "image was removed",
        "this image has been removed",
        "photo has been removed",
        "picture has been removed",
        "file has been removed",
        "file was deleted",
        "file has been deleted",
        "image not found",
        "file not found",
        "photo not found",
        "404 not found",
        "error 404",
        "no longer available",
        "image unavailable",
        "temporarily unavailable",
        "image expired",
        "has expired",
        "image is missing",
        "image missing",
        "does not exist",
        "could not be found",
        "couldn't be found",
        "bandwidth exceeded",
        "hotlinking",
        "hotlink",
        "no hotlink",
        "violated our terms",
        "terms of service",
        "now printing",
        "image deleted",
        "image removed",
        "sorry, this image",
        "removed by the user",
        "removed due to",
        "not available in your"
    )

    private val KNOWN_ERROR_PRONE_HOSTS = listOf(
        "imagetwist.com",
        "imgtwist.com",
        "imagebam.com",
        "imagevenue.com",
        "fastpic.org",
        "fastpic.ru",
        "postimg.cc",
        "pixxxels.cc",
        "pimpandhost.com",
        "depic.me",
        "imgclick.net",
        "picstate.com"
    )

    fun getCachedVerdict(url: String): Verdict? {
        if (url.isBlank()) return null
        val key = normalizeCacheKey(url)
        return synchronized(verdictCache) { verdictCache[key] }
    }

    fun markVerdict(url: String, verdict: Verdict) {
        if (url.isBlank()) return
        val key = normalizeCacheKey(url)
        synchronized(verdictCache) {
            verdictCache[key] = verdict
        }
    }

    fun clearCache() {
        synchronized(verdictCache) {
            verdictCache.clear()
        }
    }

    private fun normalizeCacheKey(url: String): String = url.trim().lowercase(Locale.US)

    /**
     * Checks whether a URL (original or final redirected URL) points to a known hoster
     * deleted/removed/placeholder error image.
     */
    fun isKnownErrorUrl(rawUrl: String): Boolean {
        val url = rawUrl.trim().lowercase(Locale.US)
        if (url.isEmpty()) return false
        return KNOWN_ERROR_URL_SUBSTRINGS.any { token -> url.contains(token) }
    }

    /**
     * Returns true for image hosts that commonly serve HTTP-200 error banners instead of 404s.
     */
    fun isErrorProneHost(rawUrl: String): Boolean {
        val url = rawUrl.trim().lowercase(Locale.US)
        if (url.isEmpty()) return false
        return KNOWN_ERROR_PRONE_HOSTS.any { host -> url.contains(host) }
    }

    /**
     * Pure Kotlin matcher for OCR text extracted from suspicious image banners.
     */
    fun containsHostErrorText(rawText: String): Boolean {
        if (rawText.isBlank()) return false
        val normalized = rawText
            .lowercase(Locale.US)
            .replace(Regex("[\\r\\n\\t]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (normalized.length < 4) return false

        // Specific ImageTwist signature (tolerates minor OCR typos like "imagetwist com")
        val mentionsImageTwist = normalized.contains("imagetwist") || normalized.contains("imgtwist")
        if (mentionsImageTwist && (
                normalized.contains("error") ||
                    normalized.contains("delet") ||
                    normalized.contains("moved") ||
                    normalized.contains("remov") ||
                    normalized.contains("server") ||
                    normalized.contains("not found") ||
                    normalized.contains("expir")
                )
        ) {
            return true
        }

        if (ERROR_PHRASE_PATTERNS.any { normalized.contains(it) }) {
            return true
        }

        // Generic "error: ... image / deleted / moved / server" pattern
        if (normalized.contains("error") && (
                normalized.contains("deleted") ||
                    normalized.contains("moved") ||
                    normalized.contains("removed") ||
                    normalized.contains("server") ||
                    normalized.contains("not found") ||
                    normalized.contains("unavailable") ||
                    normalized.contains("expired")
                )
        ) {
            return true
        }

        return false
    }

    /**
     * Pure geometry check for fast synchronous pre-screening before inspecting pixels.
     */
    fun isObviouslyInvalidDimensions(width: Int, height: Int): Boolean {
        if (width <= 0 || height <= 0) return false
        return width <= 24 || height <= 24
    }

    /**
     * Returns true when dimensions match typical error-banner proportions (tiny or very wide strip).
     */
    fun isSuspiciousGeometry(width: Int, height: Int): Boolean {
        if (width <= 0 || height <= 0) return false
        if (width < 110 || height < 60) return true
        val ratio = width.toFloat() / height.toFloat()
        return ratio >= 2.65f || ratio <= 0.30f
    }

    /**
     * Lightweight visual statistics sampled on a small grid of pixels.
     */
    internal data class PixelStats(
        val edgeUniformity: Float,
        val dominantBackgroundRatio: Float,
        val isLikelySolidTextCard: Boolean
    )

    internal fun analyzePixelGrid(pixels: IntArray, width: Int, height: Int): PixelStats {
        if (width <= 0 || height <= 0 || pixels.size < width * height) {
            return PixelStats(0f, 0f, false)
        }

        fun colorDistance(c1: Int, c2: Int): Int {
            val dr = abs(((c1 ushr 16) and 0xFF) - ((c2 ushr 16) and 0xFF))
            val dg = abs(((c1 ushr 8) and 0xFF) - ((c2 ushr 8) and 0xFF))
            val db = abs((c1 and 0xFF) - (c2 and 0xFF))
            return maxOf(dr, maxOf(dg, db))
        }

        val edgeSamples = ArrayList<Int>(48)
        val xStep = (width / 10).coerceAtLeast(1)
        val yStep = (height / 10).coerceAtLeast(1)
        for (x in 0 until width step xStep) {
            edgeSamples.add(pixels[x])
            edgeSamples.add(pixels[(height - 1) * width + x])
        }
        for (y in 0 until height step yStep) {
            edgeSamples.add(pixels[y * width])
            edgeSamples.add(pixels[y * width + (width - 1)])
        }

        val cornerColor = pixels[0]
        val matchingEdgeCount = edgeSamples.count { colorDistance(it, cornerColor) <= 22 }
        val edgeUniformity = if (edgeSamples.isNotEmpty()) {
            matchingEdgeCount.toFloat() / edgeSamples.size.toFloat()
        } else {
            0f
        }

        var matchingBgCount = 0
        var totalSamples = 0
        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in 0 until width) {
                totalSamples++
                if (colorDistance(pixels[rowOffset + x], cornerColor) <= 24) {
                    matchingBgCount++
                }
            }
        }
        val bgRatio = if (totalSamples > 0) matchingBgCount.toFloat() / totalSamples.toFloat() else 0f

        // Error banners (ImageTwist, ImageBam, Imgbox, etc.) have a flat solid background
        // (typically 60%-98% matching the corner color) and very uniform outer edges.
        val isLikelySolidTextCard = (edgeUniformity >= 0.72f && bgRatio >= 0.58f) || bgRatio >= 0.72f

        return PixelStats(
            edgeUniformity = edgeUniformity,
            dominantBackgroundRatio = bgRatio,
            isLikelySolidTextCard = isLikelySolidTextCard
        )
    }

    /**
     * Full multi-layer inspection for a successfully decoded Photoset drawable.
     * Returns [Verdict.ERROR] if the image is a deleted/expired/hoster-error graphic,
     * otherwise [Verdict.VALID]. Results are cached by [url].
     */
    suspend fun inspectDrawable(url: String, drawable: Drawable): Verdict {
        if (isKnownErrorUrl(url)) {
            markVerdict(url, Verdict.ERROR)
            return Verdict.ERROR
        }

        getCachedVerdict(url)?.let { return it }

        val intrinsicW = drawable.intrinsicWidth
        val intrinsicH = drawable.intrinsicHeight
        if (isObviouslyInvalidDimensions(intrinsicW, intrinsicH)) {
            markVerdict(url, Verdict.ERROR)
            return Verdict.ERROR
        }

        val bitmap = (drawable as? BitmapDrawable)?.bitmap ?: return Verdict.VALID

        val verdict = withContext(Dispatchers.Default) {
            val suspiciousGeom = isSuspiciousGeometry(bitmap.width, bitmap.height)
            val errorProneHost = isErrorProneHost(url)

            var tempSoftwareCopy: Bitmap? = null
            var scaledForStats: Bitmap? = null
            var ocrBitmap: Bitmap? = null
            try {
                val readableBitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                    bitmap.config == Bitmap.Config.HARDWARE
                ) {
                    val copied = runCatching { bitmap.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
                    if (copied == null) {
                        // Unable to inspect hardware bitmap directly; rely on geometry check only
                        return@withContext if (suspiciousGeom && bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1) >= 3.2f) {
                            Verdict.ERROR
                        } else {
                            Verdict.VALID
                        }
                    }
                    tempSoftwareCopy = copied
                    copied
                } else {
                    bitmap
                }

                // Downsample to a tiny 32x32 grid for ultra-fast uniformity statistics
                val sampleW = readableBitmap.width.coerceAtMost(32).coerceAtLeast(1)
                val sampleH = readableBitmap.height.coerceAtMost(32).coerceAtLeast(1)
                scaledForStats = Bitmap.createScaledBitmap(readableBitmap, sampleW, sampleH, false)
                val pixels = IntArray(sampleW * sampleH)
                scaledForStats.getPixels(pixels, 0, sampleW, 0, 0, sampleW, sampleH)
                val stats = analyzePixelGrid(pixels, sampleW, sampleH)

                val shouldRunOcr = suspiciousGeom ||
                    stats.isLikelySolidTextCard ||
                    (errorProneHost && (stats.edgeUniformity >= 0.55f || stats.dominantBackgroundRatio >= 0.48f))

                if (!shouldRunOcr) {
                    return@withContext Verdict.VALID
                }

                // Ensure OCR bitmap is large enough for accurate small-font text recognition
                // (especially for ImageTwist banners resized by Coil thumbnails).
                ocrBitmap = if (readableBitmap.width in 1..420 || readableBitmap.height in 1..120) {
                    val scale = 2.0f
                    val upW = (readableBitmap.width * scale).toInt().coerceAtMost(1024).coerceAtLeast(1)
                    val upH = (readableBitmap.height * scale).toInt().coerceAtMost(1024).coerceAtLeast(1)
                    Bitmap.createScaledBitmap(readableBitmap, upW, upH, true)
                } else {
                    readableBitmap
                }

                val recognizedText = recognizeTextSafely(ocrBitmap)
                if (!recognizedText.isNullOrBlank() && containsHostErrorText(recognizedText)) {
                    return@withContext Verdict.ERROR
                }

                // Extreme banner strips with flat solid backgrounds are almost certainly error placeholders
                // even if OCR could not read tiny/blurry text.
                val ratio = readableBitmap.width.toFloat() / readableBitmap.height.coerceAtLeast(1).toFloat()
                if (ratio >= 3.2f && stats.dominantBackgroundRatio >= 0.65f) {
                    return@withContext Verdict.ERROR
                }

                Verdict.VALID
            } catch (_: Exception) {
                Verdict.VALID
            } finally {
                if (ocrBitmap != null && ocrBitmap !== bitmap && ocrBitmap !== tempSoftwareCopy) {
                    ocrBitmap.recycle()
                }
                if (scaledForStats != null && scaledForStats !== bitmap && scaledForStats !== tempSoftwareCopy) {
                    scaledForStats.recycle()
                }
                tempSoftwareCopy?.recycle()
            }
        }

        markVerdict(url, verdict)
        return verdict
    }

    private suspend fun recognizeTextSafely(bitmap: Bitmap): String? {
        return withTimeoutOrNull(1800L) {
            suspendCancellableCoroutine { cont ->
                try {
                    val image = InputImage.fromBitmap(bitmap, 0)
                    latinRecognizer.process(image)
                        .addOnSuccessListener { result ->
                            if (cont.isActive) cont.resume(result.text)
                        }
                        .addOnFailureListener {
                            if (cont.isActive) cont.resume(null)
                        }
                } catch (_: Exception) {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }
}
