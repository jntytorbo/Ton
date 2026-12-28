package com.example.network

import android.media.MediaMetadataRetriever
import android.util.Base64
import com.example.network.debrid.DebridOrder
import com.example.ui.components.OkHttpMediaDataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import org.json.JSONArray
import java.net.URI
import kotlin.math.roundToLong

data class MultiPartResolutionResult(
    val title: String,
    val primaryQuality: StreamQuality,
    val headers: Map<String, String>,
    val subtitles: List<SubtitleTrack>,
    val totalDurationMs: Long
)

object PartStreamPlaylist {
    const val MULTI_PART_PREFIX = "app-multipart://"
    private const val PROBE_TIMEOUT_MS = 4_500L
    private const val MAX_PLAYLIST_PROBE_BYTES = 512 * 1024L
    private val EXTINF_REGEX = Regex("""^#EXTINF:\s*([0-9]+(?:\.[0-9]+)?)""", RegexOption.IGNORE_CASE)
    private val BANDWIDTH_REGEX = Regex("""BANDWIDTH=(\d+)""", RegexOption.IGNORE_CASE)

    fun isMultiPartToken(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        return raw.trim().startsWith(MULTI_PART_PREFIX, ignoreCase = true)
    }

    fun encodeToken(partUrls: List<String>): String {
        val clean = partUrls.map { it.trim() }.filter { it.isNotEmpty() }
        if (clean.isEmpty()) return ""
        val json = JSONArray(clean).toString().toByteArray(Charsets.UTF_8)
        val encoded = Base64.encodeToString(
            json,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
        return "$MULTI_PART_PREFIX$encoded"
    }

    fun decodeToken(raw: String?): List<String> {
        if (!isMultiPartToken(raw)) return emptyList()
        val payload = raw!!.trim().substring(MULTI_PART_PREFIX.length).trim()
        if (payload.isEmpty()) return emptyList()
        return try {
            val decodedBytes = runCatching {
                Base64.decode(payload, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            }.getOrElse {
                Base64.decode(payload, Base64.DEFAULT)
            }
            val arr = JSONArray(String(decodedBytes, Charsets.UTF_8))
            buildList {
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i).trim()
                    if (item.isNotEmpty()) add(item)
                }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun pickBestPartQuality(resolved: ResolvedVideo): Pair<StreamQuality?, List<StreamQuality>> {
        val valid = resolved.qualities.filter { it.url.isNotBlank() }
        if (valid.isEmpty()) return null to emptyList()

        val sorted = valid.sortedByDescending { qualityScore(it) }
        val chosen = valid.firstOrNull { it.isDefault } ?: sorted.first()
        val alternatives = sorted.filter { it.url != chosen.url }
        return chosen to alternatives
    }

    private fun qualityScore(q: StreamQuality): Int {
        val label = q.quality.lowercase()
        val tierScore = when {
            label.contains("2160") || label.contains("4k") || label.contains("uhd") -> 2160
            label.contains("1440") || label.contains("2k") || label.contains("qhd") -> 1440
            label.contains("1080") || label.contains("fhd") || label == "hd" -> 1080
            label.contains("720") -> 720
            label.contains("480") -> 480
            label.contains("360") -> 360
            label.contains("source") || label.contains("direct") -> 1200
            else -> 600
        }
        val formatBoost = when (q.format.uppercase()) {
            "MP4" -> 40
            "HLS" -> 30
            "MKV", "WEBM" -> 20
            else -> 0
        }
        val defaultBoost = if (q.isDefault) 100 else 0
        return tierScore + formatBoost + defaultBoost
    }

    fun parseHlsDurationMs(playlistText: String): Long {
        if (playlistText.isBlank()) return 0L
        var totalSeconds = 0.0
        playlistText.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("#EXTINF", ignoreCase = true)) {
                val sec = EXTINF_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                if (sec != null && sec > 0.0) {
                    totalSeconds += sec
                }
            }
        }
        return if (totalSeconds > 0.0) (totalSeconds * 1000.0).roundToLong() else 0L
    }

    fun extractBestHlsVariantUrl(masterText: String, baseUrl: String): String? {
        if (!masterText.contains("#EXT-X-STREAM-INF", ignoreCase = true)) return null
        val lines = masterText.lines()
        var pendingBandwidth = -1L
        val variants = mutableListOf<Pair<Long, String>>()
        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXT-X-STREAM-INF", ignoreCase = true)) {
                pendingBandwidth = BANDWIDTH_REGEX.find(line)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
            } else if (!line.startsWith("#")) {
                if (pendingBandwidth >= 0L) {
                    variants.add(pendingBandwidth to line)
                    pendingBandwidth = -1L
                }
            }
        }
        val bestRelative = (variants.maxByOrNull { it.first } ?: variants.firstOrNull())?.second ?: return null
        return runCatching {
            URI(baseUrl.trim()).resolve(bestRelative).toString()
        }.getOrNull()
    }

    suspend fun probeDurationMs(
        url: String,
        headers: Map<String, String> = emptyMap(),
        formatHint: String? = null,
        knownDurationSeconds: Int? = null
    ): Long {
        if (knownDurationSeconds != null && knownDurationSeconds > 0) {
            return knownDurationSeconds * 1000L
        }
        val cleanUrl = url.trim().substringBefore("#res=")
        if (cleanUrl.isEmpty()) return 0L

        return withTimeoutOrNull(PROBE_TIMEOUT_MS) {
            withContext(Dispatchers.IO) {
                val safeHeaders = buildSafeProbeHeaders(cleanUrl, headers)
                val isHls = formatHint.equals("HLS", ignoreCase = true) ||
                    cleanUrl.contains(".m3u8", ignoreCase = true) ||
                    cleanUrl.contains("format=m3u8", ignoreCase = true)

                if (isHls) {
                    val hlsDuration = runCatching { probeHlsPlaylistDuration(cleanUrl, safeHeaders) }.getOrDefault(0L)
                    if (hlsDuration > 0L) return@withContext hlsDuration
                }

                probeWithMediaMetadataRetriever(cleanUrl, safeHeaders)
            }
        } ?: 0L
    }

    private fun buildSafeProbeHeaders(url: String, rawHeaders: Map<String, String>): Map<String, String> {
        val isLocal = url.startsWith("content://", ignoreCase = true) ||
            url.startsWith("file://", ignoreCase = true) ||
            url.startsWith("android.resource://", ignoreCase = true)
        val isPornhubCdn = OkHttpMediaDataSource.isPornhubCdnHost(url)

        val merged = LinkedHashMap<String, String>()
        var hasUa = false
        var hasCookie = false
        rawHeaders.forEach { (k, v) ->
            if (isPornhubCdn && k.equals("Cookie", ignoreCase = true)) return@forEach
            if (k.equals("User-Agent", ignoreCase = true)) hasUa = true
            if (k.equals("Cookie", ignoreCase = true)) hasCookie = true
            merged[k] = v
        }
        if (!hasUa) {
            merged["User-Agent"] = NetworkClient.DEFAULT_BROWSER_UA
        }
        if (!isLocal && !isPornhubCdn && !hasCookie) {
            val jarCookie = NetworkClient.getCookieHeader(url)
            if (!jarCookie.isNullOrBlank()) {
                merged["Cookie"] = jarCookie
            }
        }
        return merged
    }

    private fun probeHlsPlaylistDuration(playlistUrl: String, headers: Map<String, String>): Long {
        val firstText = fetchBoundedText(playlistUrl, headers) ?: return 0L
        val direct = parseHlsDurationMs(firstText)
        if (direct > 0L) return direct

        val variantUrl = extractBestHlsVariantUrl(firstText, playlistUrl) ?: return 0L
        val variantHeaders = buildSafeProbeHeaders(variantUrl, headers)
        val variantText = fetchBoundedText(variantUrl, variantHeaders) ?: return 0L
        return parseHlsDurationMs(variantText)
    }

    private fun fetchBoundedText(url: String, headers: Map<String, String>): String? {
        val reqBuilder = Request.Builder().url(url)
        headers.forEach { (k, v) -> reqBuilder.header(k, v) }
        return NetworkClient.mediaHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val source = resp.body?.source() ?: return null
            source.request(MAX_PLAYLIST_PROBE_BYTES)
            source.buffer.clone().readUtf8()
        }
    }

    private fun probeWithMediaMetadataRetriever(url: String, headers: Map<String, String>): Long {
        val mmr = MediaMetadataRetriever()
        return try {
            val isLocal = url.startsWith("content://", ignoreCase = true) ||
                url.startsWith("file://", ignoreCase = true) ||
                url.startsWith("android.resource://", ignoreCase = true)
            if (isLocal) {
                mmr.setDataSource(url)
            } else {
                mmr.setDataSource(url, headers)
            }
            val durStr = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            durStr?.toLongOrNull()?.takeIf { it > 0L } ?: 0L
        } catch (_: Throwable) {
            0L
        } finally {
            runCatching { mmr.release() }
        }
    }

    suspend fun resolveMultiPartQualities(
        partUrls: List<String>,
        torboxApiKey: String = "",
        realDebridApiKey: String = "",
        debridOrder: DebridOrder = DebridOrder.AUTO,
        episodeHint: String? = null,
        forceRefresh: Boolean = false,
        onProgressUpdate: ((String) -> Unit)? = null
    ): MultiPartResolutionResult = coroutineScope {
        val cleanInputs = partUrls.map { it.trim() }.filter { it.isNotEmpty() }
        require(cleanInputs.isNotEmpty()) { "No playable part URLs provided." }

        val sessionToken = encodeToken(cleanInputs)
        onProgressUpdate?.invoke("Resolving ${cleanInputs.size} parts...")

        val resolvedPerPart = cleanInputs.mapIndexed { index, rawPartUrl ->
            async(Dispatchers.IO) {
                val partLabel = "Part ${index + 1}"
                val hint = episodeHint?.let { "$it ($partLabel)" } ?: partLabel
                val resolved = runCatching {
                    if (forceRefresh && VideoResolvers.isPornhubUrl(rawPartUrl)) {
                        VideoResolvers.invalidatePornhubCache(rawPartUrl)
                    }
                    VideoResolvers.resolve(
                        rawUrl = rawPartUrl,
                        torboxApiKey = torboxApiKey,
                        realDebridApiKey = realDebridApiKey,
                        debridOrder = debridOrder,
                        episodeHint = hint,
                        forceRefresh = forceRefresh
                    )
                }.getOrElse { err ->
                    throw IllegalStateException("Failed to resolve $partLabel: ${err.message ?: "Unknown error"}", err)
                }
                val (primary, alts) = pickBestPartQuality(resolved)
                if (primary == null) {
                    throw IllegalStateException("No playable stream found for $partLabel.")
                }
                Triple(rawPartUrl, resolved, primary to alts)
            }
        }.awaitAll()

        onProgressUpdate?.invoke("Probing part durations...")

        val streamParts = resolvedPerPart.map { (rawPartUrl, resolved, pair) ->
            async(Dispatchers.IO) {
                val chosen = pair.first
                val mergedHeaders = resolved.headers + chosen.headers
                val probedDurationMs = probeDurationMs(
                    url = chosen.url,
                    headers = mergedHeaders,
                    formatHint = chosen.format,
                    knownDurationSeconds = resolved.durationSeconds
                )
                StreamPart(
                    url = chosen.url,
                    format = chosen.format,
                    headers = mergedHeaders,
                    sourcePageUrl = rawPartUrl,
                    durationMs = probedDurationMs
                )
            }
        }.awaitAll()

        val hasFallbackVariant = resolvedPerPart.any { (_, _, pair) -> pair.second.isNotEmpty() }
        val fallbackQuality = if (hasFallbackVariant) {
            val backupParts = resolvedPerPart.mapIndexed { index, (rawPartUrl, resolved, pair) ->
                val backup = pair.second.firstOrNull() ?: pair.first
                val baseDuration = streamParts[index].durationMs
                StreamPart(
                    url = backup.url,
                    format = backup.format,
                    headers = resolved.headers + backup.headers,
                    sourcePageUrl = rawPartUrl,
                    durationMs = baseDuration
                )
            }
            StreamQuality(
                quality = "${cleanInputs.size} Parts (Backup)",
                url = sessionToken,
                format = "MULTIPART",
                isDefault = false,
                headers = backupParts.first().headers,
                sourcePageUrl = cleanInputs.first(),
                parts = backupParts
            )
        } else {
            null
        }

        val primaryQuality = StreamQuality(
            quality = "${cleanInputs.size} Parts",
            url = sessionToken,
            format = "MULTIPART",
            isDefault = true,
            headers = streamParts.first().headers,
            sourcePageUrl = cleanInputs.first(),
            fallbackCandidates = listOfNotNull(fallbackQuality),
            parts = streamParts
        )

        val firstTitle = resolvedPerPart.first().second.title
            .takeIf { it.isNotBlank() && it != "Media Stream" }
            ?: "Multi-Part Scene"

        val totalDurationMs = streamParts.sumOf { it.durationMs.coerceAtLeast(0L) }
        val firstSubtitles = resolvedPerPart.first().second.subtitles

        MultiPartResolutionResult(
            title = firstTitle,
            primaryQuality = primaryQuality,
            headers = streamParts.first().headers,
            subtitles = firstSubtitles,
            totalDurationMs = totalDurationMs
        )
    }
}
