package com.example.network

import java.util.Locale

/**
 * Ultra-lightweight, zero-network container count gate & title matcher for multi-video hoster links
 * (e.g., Pixeldrain lists, Bunkr albums, Gofile folders).
 *
 * Flow:
 * 1. Inspect result count first:
 *    - 1 clip  -> skip matching and resolve directly.
 *    - 0 clips -> handle offline / direct single source.
 *    - >1 clips -> run fast in-memory title matching against scene title / JAV code.
 * 2. On confident unique match -> resolve matched clip automatically.
 * 3. On failure or ambiguity -> trigger fallback Bottom Sheet with 1:1 clip thumbnails & titles.
 */
object SupportedLinkClipMatcher {

    sealed class EvaluationOutcome {
        data class DirectTarget(
            val durableUri: String,
            val singleClip: HosterSourceInspector.InspectedClip? = null
        ) : EvaluationOutcome()

        data class MatchedClip(
            val clip: HosterSourceInspector.InspectedClip,
            val confidence: Float
        ) : EvaluationOutcome()

        data class NeedsManualSelection(
            val clips: List<HosterSourceInspector.InspectedClip>
        ) : EvaluationOutcome()

        data class Unavailable(
            val reason: String
        ) : EvaluationOutcome()
    }

    private val STUDIO_TLD_REGEX = Regex("""\.(?:com|net|org|tv|xxx|io|co|me)$""", RegexOption.IGNORE_CASE)
    private val EXTENSION_REGEX = Regex(
        """\.(?:mp4|m4v|mkv|webm|mov|avi|wmv|flv|ts|m2ts|mts)$""",
        RegexOption.IGNORE_CASE
    )
    private val NOISE_TOKENS = setOf(
        "1080p", "2160p", "1440p", "720p", "540p", "480p", "360p",
        "4k", "uhd", "fhd", "hd", "sd", "vr180", "vr360",
        "x264", "x265", "h264", "h265", "hevc", "avc", "aac", "mp4", "mkv", "webm",
        "60fps", "30fps", "120fps", "webrip", "web", "dl", "hdr", "sbs", "ou"
    )
    private val PROMO_KEYWORDS = setOf("trailer", "sample", "teaser", "preview", "bts")
    private val SEPARATORS_REGEX = Regex("""[._\-/\\|,;:()\[\]{}'"`~!@#$%^&*+=<>?]+""")
    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val JAV_CODE_REGEX = Regex("""\b([a-z]{2,6})[\s_-]?(\d{3,5})\b""", RegexOption.IGNORE_CASE)

    /**
     * Evaluates an already-inspected source:
     * counts clips first, runs fast title + studio + code matching only when >1 clips exist.
     */
    fun evaluate(
        sceneTitle: String?,
        sceneCode: String? = null,
        inspected: HosterSourceInspector.InspectedSource,
        studioName: String? = null,
        parentStudioName: String? = null,
        performerNames: List<String> = emptyList()
    ): EvaluationOutcome {
        val clips = inspected.clips
        if (inspected.inspectionFailed && clips.isEmpty()) {
            return EvaluationOutcome.Unavailable(
                inspected.statusNote?.takeIf { it.isNotBlank() }
                    ?: "Could not inspect ${inspected.hoster.displayName} link. Please check your connection and try again."
            )
        }
        if (!inspected.isOnline && clips.isEmpty()) {
            return EvaluationOutcome.Unavailable(
                inspected.statusNote?.takeIf { it.isNotBlank() } ?: "Link is unavailable or offline."
            )
        }
        if (clips.isEmpty()) {
            return EvaluationOutcome.DirectTarget(
                durableUri = inspected.canonicalDurableUri,
                singleClip = null
            )
        }
        if (clips.size == 1) {
            val onlyClip = clips.first()
            return EvaluationOutcome.DirectTarget(
                durableUri = onlyClip.durableUri,
                singleClip = onlyClip
            )
        }

        val match = findBestMatchingClip(
            sceneTitle = sceneTitle,
            sceneCode = sceneCode,
            clips = clips,
            studioName = studioName,
            parentStudioName = parentStudioName,
            performerNames = performerNames
        )
        return if (match != null) {
            EvaluationOutcome.MatchedClip(clip = match.first, confidence = match.second)
        } else {
            EvaluationOutcome.NeedsManualSelection(clips = clips)
        }
    }

    /**
     * Returns the matched clip + confidence score in [0f..1f] ONLY when there is a confident,
     * unambiguous winner; returns null otherwise so the caller shows the fallback picker sheet.
     */
    fun findBestMatchingClip(
        sceneTitle: String?,
        sceneCode: String? = null,
        clips: List<HosterSourceInspector.InspectedClip>,
        studioName: String? = null,
        parentStudioName: String? = null,
        performerNames: List<String> = emptyList()
    ): Pair<HosterSourceInspector.InspectedClip, Float>? {
        if (clips.size <= 1) {
            return clips.firstOrNull()?.let { it to 1.0f }
        }

        val cleanSceneTitle = sceneTitle?.trim().orEmpty()
        val cleanSceneCode = sceneCode?.trim().orEmpty()
        if (cleanSceneTitle.isEmpty() && cleanSceneCode.isEmpty()) {
            return null
        }

        val sceneNormalized = normalizeForMatch(cleanSceneTitle)
        val sceneTokens = tokenizeSignificant(sceneNormalized)
        val sceneAllTokens = tokenizeAll(sceneNormalized)
        val sceneCompactJav = extractCompactJavCode(cleanSceneCode.ifBlank { cleanSceneTitle })
        val sceneMentionsPromo = sceneAllTokens.any { it in PROMO_KEYWORDS }

        val normalizedStudio = normalizeStudioName(studioName)
        val normalizedParentStudio = normalizeStudioName(parentStudioName)
            .takeIf { it.isNotEmpty() && it != normalizedStudio }
            .orEmpty()
        val normalizedPerformers = performerNames
            .map { normalizeForMatch(it) }
            .filter { it.length >= 4 }
            .distinct()

        if (sceneNormalized.isEmpty() && sceneCompactJav == null) {
            return null
        }

        var bestClip: HosterSourceInspector.InspectedClip? = null
        var bestTitleScore = 0f
        var bestTotalScore = 0f
        var secondTotalScore = 0f

        for (clip in clips) {
            val baseScore = scoreClipCandidate(
                clipTitle = clip.title,
                sceneNormalized = sceneNormalized,
                sceneAllTokens = sceneAllTokens,
                sceneSignificantTokens = sceneTokens,
                sceneCompactJav = sceneCompactJav,
                sceneMentionsPromo = sceneMentionsPromo
            )
            // Apply studio / parent-studio / performer bonuses only on meaningful title/code matches
            // so an unrelated clip from the same studio never beats a real title match.
            val totalScore = if (baseScore >= 0.45f) {
                val clipNorm = normalizeForMatch(clip.title)
                val clipTokens = tokenizeAll(clipNorm)
                var bonus = 0f
                if (normalizedStudio.isNotEmpty() && matchesStudio(clipNorm, clipTokens, normalizedStudio)) {
                    bonus += 0.18f
                } else if (normalizedParentStudio.isNotEmpty() && matchesStudio(clipNorm, clipTokens, normalizedParentStudio)) {
                    bonus += 0.08f
                }
                if (baseScore >= 0.70f && normalizedPerformers.isNotEmpty()) {
                    val hasPerformerMatch = normalizedPerformers.any { containsWholePhrase(clipNorm, it) }
                    if (hasPerformerMatch) {
                        bonus += 0.06f
                    }
                }
                baseScore + bonus
            } else {
                baseScore
            }

            if (totalScore > bestTotalScore) {
                secondTotalScore = bestTotalScore
                bestTotalScore = totalScore
                bestTitleScore = baseScore
                bestClip = clip
            } else if (totalScore > secondTotalScore) {
                secondTotalScore = totalScore
            }
        }

        if (bestClip == null) return null

        val minConfidence = when {
            sceneTokens.size <= 1 && sceneCompactJav == null -> 0.90f
            sceneTokens.size == 2 && sceneCompactJav == null -> 0.80f
            else -> 0.72f
        }
        if (bestTitleScore < minConfidence) return null

        val margin = bestTotalScore - secondTotalScore
        val isAmbiguous = if (bestTitleScore >= 0.96f) {
            margin < 0.05f
        } else {
            margin < 0.12f
        }
        if (isAmbiguous) return null

        return bestClip to bestTotalScore.coerceIn(0f, 1.0f)
    }

    fun clipMatchesStudio(clipTitle: String, studioName: String?): Boolean {
        val normalizedStudio = normalizeStudioName(studioName)
        if (normalizedStudio.isEmpty()) return false
        val clipNorm = normalizeForMatch(clipTitle)
        if (clipNorm.isEmpty()) return false
        return matchesStudio(clipNorm, tokenizeAll(clipNorm), normalizedStudio)
    }

    fun formatClipDisplayTitle(rawTitle: String, fallbackIndex: Int = 1): String {
        val withoutExt = EXTENSION_REGEX.replace(rawTitle.trim(), "").trim()
        val spaced = if (!withoutExt.contains(' ') && withoutExt.contains('_')) {
            withoutExt.replace('_', ' ')
        } else {
            withoutExt
        }
        return spaced.replace(WHITESPACE_REGEX, " ").trim().ifBlank { "Clip $fallbackIndex" }
    }

    private fun scoreClipCandidate(
        clipTitle: String,
        sceneNormalized: String,
        sceneAllTokens: List<String>,
        sceneSignificantTokens: List<String>,
        sceneCompactJav: String?,
        sceneMentionsPromo: Boolean
    ): Float {
        val clipNorm = normalizeForMatch(clipTitle)
        if (clipNorm.isEmpty()) return 0f

        val clipAllTokens = tokenizeAll(clipNorm)
        val clipSignificantTokens = tokenizeSignificant(clipNorm)

        // 1. Exact or whole-phrase containment (fastest path)
        var score = 0f
        if (sceneNormalized.isNotEmpty()) {
            when {
                clipNorm == sceneNormalized -> score = 1.0f
                containsWholePhrase(clipNorm, sceneNormalized) -> score = 0.97f
                clipNorm.length >= 10 && clipSignificantTokens.size >= 2 &&
                    containsWholePhrase(sceneNormalized, clipNorm) -> score = 0.91f
            }
        }

        // 2. JAV code exact match
        if (score < 0.95f && sceneCompactJav != null) {
            val clipJav = extractCompactJavCode(clipTitle)
            if (clipJav != null && clipJav == sceneCompactJav) {
                score = maxOf(score, 0.95f)
            }
        }

        // 3. Token & word-order overlap scoring
        if (score < 0.95f && sceneSignificantTokens.isNotEmpty() && clipSignificantTokens.isNotEmpty()) {
            val clipTokenSet = clipSignificantTokens.toHashSet()
            var matchedCount = 0
            for (token in sceneSignificantTokens) {
                if (token in clipTokenSet) {
                    matchedCount++
                }
            }

            if (matchedCount > 0) {
                val coverage = matchedCount.toFloat() / sceneSignificantTokens.size.toFloat()
                // Also verify sequential word order via matching bigrams
                val orderScore = computeOrderScore(sceneAllTokens, clipAllTokens)
                // Lightly penalize extra unrelated noise only if coverage isn't complete
                val precision = matchedCount.toFloat() / clipSignificantTokens.size.toFloat().coerceAtLeast(1f)
                val tokenBasedScore = (coverage * 0.72f) + (orderScore * 0.18f) + (precision * 0.10f)
                score = maxOf(score, tokenBasedScore.coerceIn(0f, 0.94f))
            }
        }

        // 4. Guard against matching a trailer/sample clip when the scene is the full release
        if (!sceneMentionsPromo && score > 0f && clipAllTokens.any { it in PROMO_KEYWORDS }) {
            score = (score - 0.25f).coerceAtLeast(0f)
        }

        return score
    }

    private fun normalizeStudioName(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        val withoutTld = STUDIO_TLD_REGEX.replace(trimmed, "")
        val replaced = SEPARATORS_REGEX.replace(withoutTld.lowercase(Locale.US), " ")
        return replaced.replace(WHITESPACE_REGEX, " ").trim()
    }

    private fun matchesStudio(
        clipNorm: String,
        clipTokens: List<String>,
        normalizedStudio: String
    ): Boolean {
        if (normalizedStudio.isEmpty() || clipNorm.isEmpty()) return false
        if (containsWholePhrase(clipNorm, normalizedStudio)) return true
        // Match compact alphanumeric form as a whole token only (e.g. "Blacked Raw" == "blackedraw",
        // while keeping "blacked" distinct from "blackedraw").
        val compactStudio = normalizedStudio.replace(" ", "")
        return compactStudio.length >= 3 && compactStudio in clipTokens
    }

    private fun computeOrderScore(sceneTokens: List<String>, clipTokens: List<String>): Float {
        if (sceneTokens.size < 2 || clipTokens.size < 2) {
            return if (sceneTokens.isNotEmpty() && sceneTokens.first() in clipTokens) 1f else 0f
        }
        val clipBigrams = HashSet<String>(clipTokens.size)
        for (i in 0 until clipTokens.size - 1) {
            clipBigrams.add("${clipTokens[i]} ${clipTokens[i + 1]}")
        }
        var totalBigrams = 0
        var matchedBigrams = 0
        for (i in 0 until sceneTokens.size - 1) {
            totalBigrams++
            if ("${sceneTokens[i]} ${sceneTokens[i + 1]}" in clipBigrams) {
                matchedBigrams++
            }
        }
        return if (totalBigrams == 0) 0f else matchedBigrams.toFloat() / totalBigrams.toFloat()
    }

    private fun containsWholePhrase(haystack: String, needle: String): Boolean {
        if (needle.isBlank()) return false
        val paddedHaystack = " $haystack "
        val paddedNeedle = " $needle "
        return paddedHaystack.contains(paddedNeedle)
    }

    private fun normalizeForMatch(raw: String): String {
        val withoutExt = EXTENSION_REGEX.replace(raw.trim(), "")
        val replaced = SEPARATORS_REGEX.replace(withoutExt.lowercase(Locale.US), " ")
        val rawTokens = replaced.trim().split(WHITESPACE_REGEX)
        if (rawTokens.isEmpty()) return ""
        val filtered = rawTokens.filter { token ->
            token.isNotEmpty() && token !in NOISE_TOKENS
        }
        return filtered.joinToString(" ")
    }

    private fun tokenizeAll(normalized: String): List<String> {
        if (normalized.isBlank()) return emptyList()
        return normalized.split(' ').filter { it.isNotBlank() }
    }

    private fun tokenizeSignificant(normalized: String): List<String> {
        if (normalized.isBlank()) return emptyList()
        val all = normalized.split(' ').filter { it.isNotBlank() }
        val significant = all.filter { it.length >= 2 }
        return significant.ifEmpty { all }
    }

    private fun extractCompactJavCode(text: String): String? {
        val match = JAV_CODE_REGEX.find(text.lowercase(Locale.US)) ?: return null
        val prefix = match.groupValues[1]
        val digits = match.groupValues[2]
        return "$prefix$digits"
    }
}
