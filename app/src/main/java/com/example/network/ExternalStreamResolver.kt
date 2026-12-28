package com.example.network

import com.example.network.debrid.DebridOrder
import com.example.network.torrent.MagnetParser
import com.example.ui.components.OkHttpMediaDataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import org.jsoup.Jsoup
import java.net.URI
import java.net.URLDecoder
import java.util.Locale

data class ParsedExternalStream(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val suggestedFormat: String = "AUTO",
    val derivedTitle: String = "External Stream",
    val isDynamicResolverCandidate: Boolean = false
)

data class ExternalResolvedStream(
    val url: String,
    val format: String,
    val headers: Map<String, String> = emptyMap(),
    val title: String? = null,
    val subtitles: List<SubtitleTrack> = emptyList(),
    val qualities: List<StreamQuality> = emptyList()
)

object ExternalStreamResolver {
    private const val PROBE_TIMEOUT_MS = 5_500L
    private const val MAX_SNIFF_BYTES = 16 * 1024
    private const val MAX_HTML_BYTES = 768 * 1024

    private val SUPPORTED_SCHEMES = setOf(
        "http", "https", "rtsp", "rtsps", "file", "content", "magnet",
        "rtmp", "rtmps", "udp", "rtp", "mms", "mmsh", "gofile-clip"
    )

    private val EXPLICIT_SCHEME_URL_REGEX = Regex(
        """((?:https?|rtsps?|magnet|file|content|rtmps?|udp|rtp|mmsh?)://\S+|magnet:\?\S+)""",
        RegexOption.IGNORE_CASE
    )
    private val BARE_HEX_HASH_REGEX = Regex("""^[0-9a-fA-F]{40}$""")
    private val BARE_BASE32_HASH_REGEX = Regex("""^[2-7a-zA-Z]{32}$""")
    private val HOST_WITH_PORT_OR_PATH_REGEX = Regex(
        """^(?:localhost|\d{1,3}(?:\.\d{1,3}){3}|[a-zA-Z0-9-]+(?:\.[a-zA-Z0-9-]+)+)(?::\d{1,5})?(?:/.*|\?.*)?$"""
    )

    private val HTML_MEDIA_URL_REGEX = Regex(
        """(?:https?:\\?/\\?/[^"'\s<>\\{}|^\[\]`]+?\.(?:m3u8|mpd|mp4|m4v|mkv|webm|mov|ts|flv)(?:[?#][^"'\s<>\\{}|^\[\]`]*)?|\\?/[^"'\s<>\\{}|^\[\]`]+?\.(?:m3u8|mpd|mp4|m4v|mkv|webm|mov)(?:[?#][^"'\s<>\\{}|^\[\]`]*)?)""",
        RegexOption.IGNORE_CASE
    )

    fun parseExternalInput(rawInput: String): ParsedExternalStream? {
        var cleaned = rawInput.trim()
            .trim('"', '\'', '<', '>', '`')
            .trim()
        if (cleaned.isEmpty()) return null

        // If user pasted multi-line text or label+link, extract the first recognizable URI
        if (cleaned.contains('\n') || (cleaned.contains(' ') && !cleaned.startsWith("file://", ignoreCase = true) && !cleaned.startsWith("content://", ignoreCase = true))) {
            val match = EXPLICIT_SCHEME_URL_REGEX.find(cleaned)
            if (match != null) {
                cleaned = match.value.trimEnd('.', ',', ';', ')', ']', '"', '\'')
            }
        }

        // Handle Kodi/IPTV pipe syntax: https://example.com/live.m3u8|Referer=...&User-Agent=...
        val parsedHeaders = LinkedHashMap<String, String>()
        val isMagnet = cleaned.startsWith("magnet:", ignoreCase = true)
        val urlPart = if (!isMagnet && cleaned.contains('|')) {
            val idx = cleaned.indexOf('|')
            val rawHeaderSpec = cleaned.substring(idx + 1).trim()
            parsePipeHeaders(rawHeaderSpec, parsedHeaders)
            cleaned.substring(0, idx).trim()
        } else {
            cleaned
        }

        if (urlPart.isEmpty()) return null

        // Normalize bare infohashes or local filesystem paths or bare domains/IPs
        val normalizedUrl = normalizeSchemeIfNeeded(urlPart) ?: return null
        val uri = runCatching { URI(normalizedUrl) }.getOrNull()
        val scheme = uri?.scheme?.lowercase(Locale.US).orEmpty()
        if (scheme !in SUPPORTED_SCHEMES) return null

        val isLocalOrMagnet = scheme == "file" || scheme == "content" || scheme == "magnet"
        val host = uri?.host?.trim().orEmpty()
        val authority = uri?.rawAuthority?.trim().orEmpty()
        if (!isLocalOrMagnet && host.isEmpty() && authority.isEmpty()) {
            return null
        }

        val isDynamic = scheme == "magnet" ||
            MagnetParser.parseHash(normalizedUrl) != null ||
            VideoResolvers.isHosterUrl(normalizedUrl) ||
            GofileScraper.isGofileUrl(normalizedUrl) ||
            CyberFileScraper.isCyberfileUrl(normalizedUrl) ||
            VideoResolvers.isPornhubUrl(normalizedUrl) ||
            Scraping.isSupportedUrl(normalizedUrl)

        val suggestedFormat = detectFormatFromUrl(normalizedUrl)
        val derivedTitle = deriveTitleFromUrl(normalizedUrl, uri)

        return ParsedExternalStream(
            url = normalizedUrl,
            headers = parsedHeaders,
            suggestedFormat = suggestedFormat,
            derivedTitle = derivedTitle,
            isDynamicResolverCandidate = isDynamic
        )
    }

    private fun parsePipeHeaders(rawSpec: String, outHeaders: MutableMap<String, String>) {
        if (rawSpec.isBlank()) return
        rawSpec.split('&', '|').forEach { pair ->
            val eqIdx = pair.indexOf('=')
            if (eqIdx > 0) {
                val rawKey = pair.substring(0, eqIdx).trim()
                val rawVal = pair.substring(eqIdx + 1).trim()
                val decodedVal = runCatching { URLDecoder.decode(rawVal, "UTF-8") }.getOrDefault(rawVal)
                if (rawKey.isNotEmpty() && decodedVal.isNotEmpty()) {
                    val canonicalKey = when (rawKey.lowercase(Locale.US)) {
                        "user-agent", "ua" -> "User-Agent"
                        "referer", "referrer" -> "Referer"
                        "origin" -> "Origin"
                        "cookie" -> "Cookie"
                        "authorization", "auth" -> "Authorization"
                        else -> rawKey
                    }
                    outHeaders[canonicalKey] = decodedVal
                }
            }
        }
    }

    private fun normalizeSchemeIfNeeded(urlPart: String): String? {
        if (BARE_HEX_HASH_REGEX.matches(urlPart) || BARE_BASE32_HASH_REGEX.matches(urlPart)) {
            return "magnet:?xt=urn:btih:${urlPart.lowercase(Locale.US)}"
        }
        if (urlPart.startsWith("/storage/", ignoreCase = true) ||
            urlPart.startsWith("/sdcard/", ignoreCase = true) ||
            urlPart.startsWith("/mnt/", ignoreCase = true)
        ) {
            return "file://$urlPart"
        }
        if (urlPart.startsWith("magnet:", ignoreCase = true) ||
            urlPart.contains("://")
        ) {
            return urlPart
        }
        if (HOST_WITH_PORT_OR_PATH_REGEX.matches(urlPart)) {
            val lower = urlPart.lowercase(Locale.US)
            val useHttp = lower.startsWith("localhost") ||
                Regex("""^\d{1,3}(?:\.\d{1,3}){3}(?:[:/?]|$)""").containsMatchIn(lower) ||
                Regex("""^[^/]+:\d{1,5}(?:[/?]|$)""").containsMatchIn(lower)
            return if (useHttp) "http://$urlPart" else "https://$urlPart"
        }
        return null
    }

    fun detectFormatFromUrl(rawUrl: String): String {
        val clean = rawUrl.trim()
        val lower = clean.lowercase(Locale.US)
        if (lower.startsWith("rtsp://") || lower.startsWith("rtsps://")) return "RTSP"
        if (lower.startsWith("magnet:")) return "AUTO"

        val basePath = lower.substringBefore('?').substringBefore('#')
        val ext = basePath.substringAfterLast('/', "").substringAfterLast('.', "")
        return when {
            ext == "m3u8" || ext == "m3u" || lower.contains(".m3u8") ||
                lower.contains("format=m3u8") || lower.contains("/hls/") -> "HLS"
            ext == "mpd" || lower.contains(".mpd") || lower.contains("format=mpd") -> "DASH"
            basePath.contains(".ism/manifest") || basePath.contains(".isml/manifest") -> "SS"
            ext == "mkv" -> "MKV"
            ext == "webm" -> "WEBM"
            ext == "mov" -> "MOV"
            ext == "ts" || ext == "m2ts" || ext == "mts" -> "TS"
            ext == "flv" -> "FLV"
            ext == "avi" -> "AVI"
            ext == "ogg" || ext == "ogv" -> "OGG"
            ext == "mp4" || ext == "m4v" || ext == "3gp" -> "MP4"
            else -> "AUTO"
        }
    }

    fun detectFormatFromContentType(contentType: String?): String? {
        val ct = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        if (ct.isEmpty()) return null
        return when {
            ct == "application/vnd.apple.mpegurl" || ct == "application/x-mpegurl" ||
                ct == "audio/mpegurl" || ct == "audio/x-mpegurl" -> "HLS"
            ct == "application/dash+xml" -> "DASH"
            ct == "application/vnd.ms-sstr+xml" -> "SS"
            ct == "video/mp4" || ct == "video/m4v" || ct == "video/quicktime" || ct == "video/3gpp" -> "MP4"
            ct == "video/x-matroska" || ct == "application/x-matroska" || ct == "audio/x-matroska" -> "MKV"
            ct == "video/webm" || ct == "audio/webm" -> "WEBM"
            ct == "video/mp2t" -> "TS"
            ct == "video/x-flv" -> "FLV"
            ct == "video/x-msvideo" || ct == "video/avi" -> "AVI"
            ct == "video/ogg" || ct == "application/ogg" || ct == "audio/ogg" -> "OGG"
            ct == "text/html" || ct == "application/xhtml+xml" -> "HTML"
            else -> null
        }
    }

    fun detectFormatFromBytes(bytes: ByteArray): String? {
        if (bytes.isEmpty()) return null
        val textPrefix = String(bytes, 0, minOf(bytes.size, 2048), Charsets.UTF_8).trimStart()
        val lowerText = textPrefix.lowercase(Locale.US)
        when {
            textPrefix.startsWith("#EXTM3U", ignoreCase = true) -> {
                return if (lowerText.contains("#ext-x-") || !lowerText.contains("#extinf")) {
                    "HLS"
                } else {
                    // Check if M3U references media segments or standalone channel streams
                    val nonCommentLines = textPrefix.lineSequence()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() && !it.startsWith("#") }
                        .toList()
                    val looksLikeHlsSegments = nonCommentLines.any { line ->
                        val l = line.lowercase(Locale.US)
                        l.contains(".ts") || l.contains(".m4s") || l.contains(".aac") || l.contains(".m3u8")
                    }
                    if (looksLikeHlsSegments || nonCommentLines.isEmpty()) "HLS" else "M3U_PLAYLIST"
                }
            }
            lowerText.contains("<mpd") -> return "DASH"
            lowerText.contains("<smoothstreamingmedia") -> return "SS"
            lowerText.startsWith("<!doctype html") || lowerText.startsWith("<html") ||
                lowerText.contains("<video") && lowerText.contains("</") -> return "HTML"
        }

        // Binary container signatures
        if (bytes.size >= 8 && bytes[4] == 'f'.code.toByte() && bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() && bytes[7] == 'p'.code.toByte()
        ) {
            return "MP4"
        }
        if (bytes.size >= 4 && bytes[0] == 0x1A.toByte() && bytes[1] == 0x45.toByte() &&
            bytes[2] == 0xDF.toByte() && bytes[3] == 0xA3.toByte()
        ) {
            return if (lowerText.contains("webm")) "WEBM" else "MKV"
        }
        if (bytes.size >= 3 && bytes[0] == 'F'.code.toByte() && bytes[1] == 'L'.code.toByte() &&
            bytes[2] == 'V'.code.toByte()
        ) {
            return "FLV"
        }
        if (bytes.size >= 4 && bytes[0] == 'O'.code.toByte() && bytes[1] == 'g'.code.toByte() &&
            bytes[2] == 'g'.code.toByte() && bytes[3] == 'S'.code.toByte()
        ) {
            return "OGG"
        }
        if (bytes.size >= 12 && bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'A'.code.toByte() && bytes[9] == 'V'.code.toByte() &&
            bytes[10] == 'I'.code.toByte()
        ) {
            return "AVI"
        }
        if (bytes.size >= 189 && bytes[0] == 0x47.toByte() && bytes[188] == 0x47.toByte()) {
            return "TS"
        }
        return null
    }

    fun extractM3uPlaylistEntries(m3uText: String, baseUrl: String): List<StreamQuality> {
        val result = mutableListOf<StreamQuality>()
        var pendingTitle: String? = null
        m3uText.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty()) return@forEach
            if (line.startsWith("#EXTINF", ignoreCase = true)) {
                pendingTitle = line.substringAfter(',', "").trim().takeIf { it.isNotEmpty() }
            } else if (!line.startsWith("#")) {
                val resolvedUrl = resolveRelativeUrl(baseUrl, line) ?: return@forEach
                val fmt = detectFormatFromUrl(resolvedUrl)
                val label = pendingTitle ?: "Stream ${result.size + 1}"
                result.add(
                    StreamQuality(
                        quality = label,
                        url = resolvedUrl,
                        format = if (fmt == "AUTO") "HLS" else fmt,
                        isDefault = result.isEmpty()
                    )
                )
                pendingTitle = null
            }
        }
        return result
    }

    fun extractStreamsFromHtml(html: String, pageUrl: String): List<StreamQuality> {
        if (html.isBlank()) return emptyList()
        val found = LinkedHashMap<String, StreamQuality>()
        val pageRefererHeaders = buildMap {
            put("Referer", pageUrl)
            originOf(pageUrl)?.let { put("Origin", it) }
        }

        fun addCandidate(rawCandidate: String?, labelHint: String = "Stream", formatHint: String? = null) {
            val cleaned = cleanCandidateUrl(rawCandidate) ?: return
            val abs = resolveRelativeUrl(pageUrl, cleaned) ?: return
            val lowerAbs = abs.lowercase(Locale.US)
            if (lowerAbs.endsWith(".jpg") || lowerAbs.endsWith(".jpeg") ||
                lowerAbs.endsWith(".png") || lowerAbs.endsWith(".webp") ||
                lowerAbs.endsWith(".gif") || lowerAbs.endsWith(".svg") ||
                lowerAbs.endsWith(".css") || lowerAbs.endsWith(".js") ||
                lowerAbs.endsWith(".vtt") || lowerAbs.endsWith(".srt")
            ) {
                return
            }
            if (found.containsKey(abs)) return
            val fmt = formatHint ?: detectFormatFromUrl(abs)
            found[abs] = StreamQuality(
                quality = labelHint,
                url = abs,
                format = fmt,
                isDefault = found.isEmpty(),
                headers = pageRefererHeaders,
                sourcePageUrl = pageUrl
            )
        }

        runCatching {
            val doc = Jsoup.parse(html, pageUrl)
            doc.select("video source[src], video source[data-src], video[src], video[data-src], source[src]")
                .forEach { el ->
                    val src = el.attr("src").ifBlank { el.attr("data-src") }
                    val mime = el.attr("type").lowercase(Locale.US)
                    val label = el.attr("label").ifBlank { el.attr("data-res").ifBlank { "Video" } }
                    val fmt = detectFormatFromContentType(mime)
                    addCandidate(src, labelHint = label, formatHint = fmt)
                }

            doc.select("meta[property^=og:video], meta[name=twitter:player:stream]").forEach { meta ->
                val content = meta.attr("content")
                if (content.isNotBlank() && !content.contains(".swf", ignoreCase = true)) {
                    addCandidate(content, labelHint = "Stream")
                }
            }

            doc.select("script[type=application/ld+json]").forEach { script ->
                val raw = script.data()
                Regex(""""(?:contentUrl|embedUrl)"\s*:\s*"([^"]+)"""").findAll(raw).forEach { m ->
                    val urlVal = m.groupValues[1]
                    val lower = urlVal.lowercase(Locale.US)
                    if (lower.contains(".m3u8") || lower.contains(".mpd") || lower.contains(".mp4") ||
                        lower.contains(".mkv") || lower.contains(".webm")
                    ) {
                        addCandidate(urlVal, labelHint = "Source")
                    }
                }
            }
        }

        HTML_MEDIA_URL_REGEX.findAll(html).forEach { match ->
            addCandidate(match.value, labelHint = "Source")
        }

        return found.values
            .sortedByDescending { candidate ->
                when (candidate.format) {
                    "HLS" -> 500
                    "DASH" -> 450
                    "MP4" -> 400
                    "MKV", "WEBM" -> 350
                    else -> 100
                }
            }
            .mapIndexed { idx, q -> q.copy(isDefault = idx == 0) }
    }

    private fun extractIframeUrls(html: String, pageUrl: String): List<String> {
        return runCatching {
            val doc = Jsoup.parse(html, pageUrl)
            doc.select("iframe[src]")
                .mapNotNull { resolveRelativeUrl(pageUrl, it.attr("src")) }
                .filter { url ->
                    val l = url.lowercase(Locale.US)
                    !l.contains("googleads") && !l.contains("doubleclick") &&
                        !l.contains("recaptcha") && !l.contains("facebook.com/plugins")
                }
                .distinct()
                .take(2)
        }.getOrDefault(emptyList())
    }

    private fun cleanCandidateUrl(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        var s = raw.trim()
            .replace("\\/", "/")
            .replace("\\u002F", "/", ignoreCase = true)
            .replace("\\u0026", "&", ignoreCase = true)
            .replace("&amp;", "&")
            .trim('"', '\'', ' ')
        if (s.startsWith("//")) {
            s = "https:$s"
        }
        return s.takeIf { it.isNotEmpty() }
    }

    private fun resolveRelativeUrl(baseUrl: String, candidate: String): String? {
        val clean = cleanCandidateUrl(candidate) ?: return null
        return runCatching { URI(baseUrl).resolve(clean).toString() }.getOrNull()
    }

    private fun originOf(url: String): String? {
        return runCatching {
            val u = URI(url)
            val scheme = u.scheme ?: return null
            val host = u.host ?: return null
            val portPart = if (u.port > 0) ":${u.port}" else ""
            "$scheme://$host$portPart"
        }.getOrNull()
    }

    private fun deriveTitleFromUrl(url: String, uri: URI?): String {
        if (url.startsWith("magnet:", ignoreCase = true)) {
            val dn = Regex("""[?&]dn=([^&]+)""").find(url)?.groupValues?.getOrNull(1)
            if (!dn.isNullOrBlank()) {
                val decoded = runCatching { URLDecoder.decode(dn, "UTF-8") }.getOrDefault(dn)
                    .replace('+', ' ')
                    .trim()
                if (decoded.length >= 2) return decoded
            }
            return "Torrent Magnet Stream"
        }
        val segment = uri?.path
            ?.substringAfterLast('/')
            ?.substringBeforeLast('.')
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
            ?.replace('_', ' ')
            ?.replace('-', ' ')
            ?.trim()
            ?.takeIf { it.length >= 2 }
        return segment ?: uri?.host?.removePrefix("www.") ?: "External Stream"
    }

    suspend fun resolveForPlayback(
        rawUrl: String,
        headers: Map<String, String> = emptyMap(),
        preferredQualityLabel: String? = null,
        torboxApiKey: String = "",
        realDebridApiKey: String = "",
        debridOrder: DebridOrder = DebridOrder.AUTO,
        episodeHint: String? = null,
        forceRefresh: Boolean = false
    ): ExternalResolvedStream = withContext(Dispatchers.IO) {
        val trimmed = rawUrl.trim()
        val initialFormat = detectFormatFromUrl(trimmed)

        if (initialFormat == "RTSP" ||
            trimmed.startsWith("content://", ignoreCase = true) ||
            trimmed.startsWith("file://", ignoreCase = true)
        ) {
            return@withContext ExternalResolvedStream(
                url = trimmed,
                format = if (initialFormat == "AUTO") "MP4" else initialFormat,
                headers = headers
            )
        }

        // Delegate magnets & supported scrapers/hosters through VideoResolvers
        val isSupportedDynamic = MagnetParser.parseHash(trimmed) != null ||
            VideoResolvers.isHosterUrl(trimmed) ||
            GofileScraper.isGofileUrl(trimmed) ||
            CyberFileScraper.isCyberfileUrl(trimmed) ||
            VideoResolvers.isPornhubUrl(trimmed) ||
            Scraping.isSupportedUrl(trimmed)

        if (isSupportedDynamic) {
            val resolved = VideoResolvers.resolve(
                rawUrl = trimmed,
                torboxApiKey = torboxApiKey,
                realDebridApiKey = realDebridApiKey,
                debridOrder = debridOrder,
                episodeHint = episodeHint,
                forceRefresh = forceRefresh
            )
            val chosen = if (!preferredQualityLabel.isNullOrBlank()) {
                resolved.qualities.firstOrNull { it.quality.equals(preferredQualityLabel, ignoreCase = true) }
            } else {
                null
            } ?: resolved.qualities.firstOrNull { it.isDefault }
                ?: resolved.qualities.firstOrNull()
            return@withContext ExternalResolvedStream(
                url = chosen?.url ?: trimmed,
                format = chosen?.format?.takeIf { it.isNotBlank() } ?: initialFormat,
                headers = headers + resolved.headers + (chosen?.headers ?: emptyMap()),
                title = resolved.title.takeIf { it.isNotBlank() && it != "Media Stream" },
                subtitles = resolved.subtitles,
                qualities = resolved.qualities
            )
        }

        // Generic HTTP/HTTPS external URL sniffing + HTML video extraction
        sniffAndExtract(
            url = trimmed,
            headers = headers,
            preferredQualityLabel = preferredQualityLabel,
            torboxApiKey = torboxApiKey,
            realDebridApiKey = realDebridApiKey,
            debridOrder = debridOrder,
            episodeHint = episodeHint,
            forceRefresh = forceRefresh,
            depth = 0
        )
    }

    private suspend fun sniffAndExtract(
        url: String,
        headers: Map<String, String>,
        preferredQualityLabel: String?,
        torboxApiKey: String,
        realDebridApiKey: String,
        debridOrder: DebridOrder,
        episodeHint: String?,
        forceRefresh: Boolean,
        depth: Int
    ): ExternalResolvedStream {
        val fallbackFormat = detectFormatFromUrl(url)
        val resolvedPair: Pair<ExternalResolvedStream?, String?>? = withTimeoutOrNull(PROBE_TIMEOUT_MS) {
            runCatching<Pair<ExternalResolvedStream?, String?>> {
                val reqBuilder = Request.Builder().url(url)
                val probeHeaders = LinkedHashMap<String, String>()
                val isPornhubCdn = OkHttpMediaDataSource.isPornhubCdnHost(url)
                headers.forEach { (k, v) ->
                    if (isPornhubCdn && k.equals("Cookie", ignoreCase = true)) return@forEach
                    probeHeaders[k] = v
                }
                if (probeHeaders.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
                    probeHeaders["User-Agent"] = NetworkClient.DEFAULT_BROWSER_UA
                }
                if (!isPornhubCdn && probeHeaders.keys.none { it.equals("Cookie", ignoreCase = true) }) {
                    NetworkClient.getCookieHeader(url)?.takeIf { it.isNotBlank() }?.let {
                        probeHeaders["Cookie"] = it
                    }
                }
                probeHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }

                NetworkClient.mediaHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    val finalUrl = resp.request.url.toString()
                    if (!resp.isSuccessful) {
                        return@runCatching ExternalResolvedStream(
                            url = finalUrl,
                            format = fallbackFormat,
                            headers = headers
                        ) to null
                    }

                    // If redirect landed on a supported scraper/hoster, delegate
                    val redirectedToSupported = finalUrl != url && (
                        VideoResolvers.isHosterUrl(finalUrl) ||
                            GofileScraper.isGofileUrl(finalUrl) ||
                            CyberFileScraper.isCyberfileUrl(finalUrl) ||
                            VideoResolvers.isPornhubUrl(finalUrl) ||
                            Scraping.isSupportedUrl(finalUrl)
                        )
                    if (redirectedToSupported) {
                        return@runCatching null to finalUrl
                    }

                    val contentType = resp.header("Content-Type")
                    val ctFormat = detectFormatFromContentType(contentType)
                    if (ctFormat != null && ctFormat != "HTML") {
                        return@runCatching ExternalResolvedStream(
                            url = finalUrl,
                            format = ctFormat,
                            headers = headers
                        ) to null
                    }

                    val body = resp.body
                    val source = body?.source()
                    if (source == null) {
                        return@runCatching ExternalResolvedStream(
                            url = finalUrl,
                            format = fallbackFormat,
                            headers = headers
                        ) to null
                    }

                    if (ctFormat == "HTML") {
                        source.request(MAX_HTML_BYTES.toLong())
                        val html = source.buffer.clone().readUtf8()
                        return@runCatching extractFromHtmlOrIframes(html, finalUrl, headers, depth) to null
                    }

                    source.request(MAX_SNIFF_BYTES.toLong())
                    val peekSize = minOf(source.buffer.size, MAX_SNIFF_BYTES.toLong()).toInt()
                    val headBytes = source.buffer.clone().readByteArray(peekSize.toLong())
                    when (val sniffed = detectFormatFromBytes(headBytes)) {
                        "HTML" -> {
                            source.request(MAX_HTML_BYTES.toLong())
                            val html = source.buffer.clone().readUtf8()
                            extractFromHtmlOrIframes(html, finalUrl, headers, depth) to null
                        }
                        "M3U_PLAYLIST" -> {
                            source.request(MAX_HTML_BYTES.toLong())
                            val m3u = source.buffer.clone().readUtf8()
                            val entries = extractM3uPlaylistEntries(m3u, finalUrl)
                            val first = entries.firstOrNull()
                            ExternalResolvedStream(
                                url = first?.url ?: finalUrl,
                                format = first?.format ?: "HLS",
                                headers = headers,
                                qualities = entries
                            ) to null
                        }
                        null -> {
                            ExternalResolvedStream(
                                url = finalUrl,
                                format = fallbackFormat,
                                headers = headers
                            ) to null
                        }
                        else -> {
                            ExternalResolvedStream(
                                url = finalUrl,
                                format = sniffed,
                                headers = headers
                            ) to null
                        }
                    }
                }
            }.getOrNull()
        }

        val redirectTarget = resolvedPair?.second
        if (!redirectTarget.isNullOrBlank()) {
            return resolveForPlayback(
                rawUrl = redirectTarget,
                headers = headers,
                preferredQualityLabel = preferredQualityLabel,
                torboxApiKey = torboxApiKey,
                realDebridApiKey = realDebridApiKey,
                debridOrder = debridOrder,
                episodeHint = episodeHint,
                forceRefresh = forceRefresh
            )
        }

        val resolved = resolvedPair?.first ?: ExternalResolvedStream(
            url = url,
            format = fallbackFormat,
            headers = headers
        )
        if (forceRefresh && resolved.headers.keys.none { it.equals("Referer", ignoreCase = true) }) {
            val origin = originOf(resolved.url)
            if (!origin.isNullOrBlank()) {
                return resolved.copy(
                    headers = resolved.headers + mapOf(
                        "Referer" to "$origin/",
                        "Origin" to origin
                    )
                )
            }
        }
        return resolved
    }

    private fun extractFromHtmlOrIframes(
        html: String,
        pageUrl: String,
        baseHeaders: Map<String, String>,
        depth: Int
    ): ExternalResolvedStream {
        val pageStreams = extractStreamsFromHtml(html, pageUrl)
        if (pageStreams.isNotEmpty()) {
            val first = pageStreams.first()
            return ExternalResolvedStream(
                url = first.url,
                format = first.format,
                headers = baseHeaders + first.headers,
                qualities = pageStreams
            )
        }
        if (depth == 0) {
            val iframes = extractIframeUrls(html, pageUrl)
            for (iframeUrl in iframes) {
                val iframeMatch = runCatching {
                    val req = Request.Builder()
                        .url(iframeUrl)
                        .header("User-Agent", baseHeaders["User-Agent"] ?: NetworkClient.DEFAULT_BROWSER_UA)
                        .header("Referer", pageUrl)
                        .build()
                    NetworkClient.mediaHttpClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@use null
                        val finalIframe = resp.request.url.toString()
                        val ct = detectFormatFromContentType(resp.header("Content-Type"))
                        if (ct != null && ct != "HTML") {
                            return@use ExternalResolvedStream(
                                url = finalIframe,
                                format = ct,
                                headers = baseHeaders + mapOf("Referer" to pageUrl)
                            )
                        }
                        val src = resp.body?.source() ?: return@use null
                        src.request(MAX_HTML_BYTES.toLong())
                        val iframeHtml = src.buffer.clone().readUtf8()
                        val innerStreams = extractStreamsFromHtml(iframeHtml, finalIframe)
                        innerStreams.firstOrNull()?.let { best ->
                            ExternalResolvedStream(
                                url = best.url,
                                format = best.format,
                                headers = baseHeaders + best.headers,
                                qualities = innerStreams
                            )
                        }
                    }
                }.getOrNull()
                if (iframeMatch != null) return iframeMatch
            }
        }
        return ExternalResolvedStream(
            url = pageUrl,
            format = "AUTO",
            headers = baseHeaders
        )
    }
}
