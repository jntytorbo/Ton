package com.example.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SupportedLinkClipMatcherTest {

    private fun clip(
        index: Int,
        title: String,
        id: String = "id$index",
        thumb: String? = "https://pixeldrain.com/api/file/$id/thumbnail?width=128&height=128"
    ) = HosterSourceInspector.InspectedClip(
        index = index,
        title = title,
        durableUri = "https://pixeldrain.com/u/$id",
        sizeBytes = 500_000_000L,
        hosterName = "Pixeldrain",
        thumbnailUrl = thumb
    )

    @Test
    fun singleResult_bypassesMatchingCompletely() {
        val inspected = HosterSourceInspector.InspectedSource(
            hoster = HosterSourceInspector.SupportedHoster.PIXELDRAIN,
            canonicalDurableUri = "https://pixeldrain.com/u/only1",
            isOnline = true,
            clips = listOf(clip(1, "completely_unrelated_random_name.mp4", "only1"))
        )

        val outcome = SupportedLinkClipMatcher.evaluate(
            sceneTitle = "Young Teen Loves BBC a Little Too Much",
            inspected = inspected
        )

        assertTrue(outcome is SupportedLinkClipMatcher.EvaluationOutcome.DirectTarget)
        assertEquals(
            "https://pixeldrain.com/u/only1",
            (outcome as SupportedLinkClipMatcher.EvaluationOutcome.DirectTarget).durableUri
        )
    }

    @Test
    fun twoResults_matchesExactNormalizedTitleInPixeldrainList() {
        val inspected = HosterSourceInspector.InspectedSource(
            hoster = HosterSourceInspector.SupportedHoster.PIXELDRAIN,
            canonicalDurableUri = "https://pixeldrain.com/l/8LV8EUUo",
            isOnline = true,
            clips = listOf(
                clip(1, "Teen-Talk.House.-.Sweet.Payback.1080p.mp4", "fileA"),
                clip(2, "Young.Teen.Loves.BBC.a.Little.Too.Much.2160p.mp4", "fileB")
            )
        )

        val outcome = SupportedLinkClipMatcher.evaluate(
            sceneTitle = "Young Teen Loves BBC a Little Too Much",
            inspected = inspected
        )

        assertTrue(outcome is SupportedLinkClipMatcher.EvaluationOutcome.MatchedClip)
        assertEquals(
            "https://pixeldrain.com/u/fileB",
            (outcome as SupportedLinkClipMatcher.EvaluationOutcome.MatchedClip).clip.durableUri
        )
    }

    @Test
    fun twoResults_whenNamesDoNotMatch_requiresManualSelectionWithThumbnails() {
        val inspected = HosterSourceInspector.InspectedSource(
            hoster = HosterSourceInspector.SupportedHoster.PIXELDRAIN,
            canonicalDurableUri = "https://pixeldrain.com/l/8LV8EUUo",
            isOnline = true,
            clips = listOf(
                clip(1, "clip_upload_001.mp4", "fileA"),
                clip(2, "clip_upload_002.mp4", "fileB")
            )
        )

        val outcome = SupportedLinkClipMatcher.evaluate(
            sceneTitle = "Young Teen Loves BBC a Little Too Much",
            inspected = inspected
        )

        assertTrue(outcome is SupportedLinkClipMatcher.EvaluationOutcome.NeedsManualSelection)
        val clips = (outcome as SupportedLinkClipMatcher.EvaluationOutcome.NeedsManualSelection).clips
        assertEquals(2, clips.size)
        assertTrue(clips.all { !it.thumbnailUrl.isNullOrBlank() })
    }

    @Test
    fun ambiguousPartMatches_requireManualSelectionInsteadOfGuessing() {
        val inspected = HosterSourceInspector.InspectedSource(
            hoster = HosterSourceInspector.SupportedHoster.PIXELDRAIN,
            canonicalDurableUri = "https://pixeldrain.com/l/multi",
            isOnline = true,
            clips = listOf(
                clip(1, "Young Teen Loves BBC a Little Too Much Part 1.mp4", "p1"),
                clip(2, "Young Teen Loves BBC a Little Too Much Part 2.mp4", "p2")
            )
        )

        val outcome = SupportedLinkClipMatcher.evaluate(
            sceneTitle = "Young Teen Loves BBC a Little Too Much",
            inspected = inspected
        )

        assertTrue(outcome is SupportedLinkClipMatcher.EvaluationOutcome.NeedsManualSelection)
    }

    @Test
    fun trailerIsPenalizedInFavorOfFullScene() {
        val inspected = HosterSourceInspector.InspectedSource(
            hoster = HosterSourceInspector.SupportedHoster.BUNKR,
            canonicalDurableUri = "https://bunkr.cr/a/abc",
            isOnline = true,
            clips = listOf(
                clip(1, "Young Teen Loves BBC a Little Too Much Trailer.mp4", "tr"),
                clip(2, "Young Teen Loves BBC a Little Too Much.mp4", "full")
            )
        )

        val outcome = SupportedLinkClipMatcher.evaluate(
            sceneTitle = "Young Teen Loves BBC a Little Too Much",
            inspected = inspected
        )

        assertTrue(outcome is SupportedLinkClipMatcher.EvaluationOutcome.MatchedClip)
        assertEquals(
            "https://pixeldrain.com/u/full",
            (outcome as SupportedLinkClipMatcher.EvaluationOutcome.MatchedClip).clip.durableUri
        )
    }

    @Test
    fun javCodeUniquelyIdentifiesCorrectClip() {
        val inspected = HosterSourceInspector.InspectedSource(
            hoster = HosterSourceInspector.SupportedHoster.GOFILE,
            canonicalDurableUri = "https://gofile.io/d/xyz",
            isOnline = true,
            clips = listOf(
                clip(1, "SONE-101.mp4", "a"),
                clip(2, "IPZZ123_1080p.mp4", "b")
            )
        )

        val outcome = SupportedLinkClipMatcher.evaluate(
            sceneTitle = "Momo Sakura Exclusive",
            sceneCode = "IPZZ-123",
            inspected = inspected
        )

        assertTrue(outcome is SupportedLinkClipMatcher.EvaluationOutcome.MatchedClip)
        assertEquals(
            "https://pixeldrain.com/u/b",
            (outcome as SupportedLinkClipMatcher.EvaluationOutcome.MatchedClip).clip.durableUri
        )
    }
}
