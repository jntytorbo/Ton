package com.example.network

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotosetErrorImageDetectorTest {

    @After
    fun tearDown() {
        PhotosetErrorImageDetector.clearCache()
    }

    @Test
    fun detectsKnownErrorUrlsAndIgnoresNormalPhotos() {
        assertTrue(PhotosetErrorImageDetector.isKnownErrorUrl("https://imagetwist.com/images/notfound.jpg"))
        assertTrue(PhotosetErrorImageDetector.isKnownErrorUrl("https://i.imagetwist.com/error.png"))
        assertTrue(PhotosetErrorImageDetector.isKnownErrorUrl("https://pics.dmm.co.jp/digital/video/now_printing.jpg"))
        assertTrue(PhotosetErrorImageDetector.isKnownErrorUrl("https://imx.to/i/image_removed.jpg"))
        assertTrue(PhotosetErrorImageDetector.isKnownErrorUrl("https://cdn.example.com/static/no_image.png"))

        assertFalse(PhotosetErrorImageDetector.isKnownErrorUrl("https://vipr.im/th/2026/01/abc123.jpg"))
        assertFalse(PhotosetErrorImageDetector.isKnownErrorUrl("https://i2.imx.to/t/2026/12/26/sample.jpg"))
        assertFalse(PhotosetErrorImageDetector.isKnownErrorUrl("https://pics.dmm.co.jp/digital/video/sone00248/sone00248jp-1.jpg"))
        assertFalse(PhotosetErrorImageDetector.isKnownErrorUrl("https://t1.pixhost.to/thumbs/123/456_photo.jpg"))
    }

    @Test
    fun detectsImageTwistAndOtherHosterErrorTexts() {
        assertTrue(
            PhotosetErrorImageDetector.containsHostErrorText(
                "Imagetwist.com Error:This image is deleted or moved from our servers."
            )
        )
        assertTrue(
            PhotosetErrorImageDetector.containsHostErrorText(
                "Imagetwist.com\nError: This image is deleted\nor moved from our servers."
            )
        )
        assertTrue(PhotosetErrorImageDetector.containsHostErrorText("This image has been removed"))
        assertTrue(PhotosetErrorImageDetector.containsHostErrorText("404 Not Found"))
        assertTrue(PhotosetErrorImageDetector.containsHostErrorText("File no longer available"))
        assertTrue(PhotosetErrorImageDetector.containsHostErrorText("Image expired"))
        assertTrue(PhotosetErrorImageDetector.containsHostErrorText("NOW PRINTING"))

        assertFalse(PhotosetErrorImageDetector.containsHostErrorText("Summer Beach Photoshoot 2026"))
        assertFalse(PhotosetErrorImageDetector.containsHostErrorText("Studio Watermark"))
        assertFalse(PhotosetErrorImageDetector.containsHostErrorText(""))
    }

    @Test
    fun detectsSuspiciousGeometryAndTinyDimensions() {
        assertTrue(PhotosetErrorImageDetector.isObviouslyInvalidDimensions(1, 1))
        assertTrue(PhotosetErrorImageDetector.isObviouslyInvalidDimensions(50, 16))
        assertFalse(PhotosetErrorImageDetector.isObviouslyInvalidDimensions(360, 480))

        // Typical wide error banner (e.g. ImageTwist 500x60)
        assertTrue(PhotosetErrorImageDetector.isSuspiciousGeometry(500, 60))
        assertTrue(PhotosetErrorImageDetector.isSuspiciousGeometry(90, 90))
        // Normal portrait and landscape photos
        assertFalse(PhotosetErrorImageDetector.isSuspiciousGeometry(360, 480))
        assertFalse(PhotosetErrorImageDetector.isSuspiciousGeometry(640, 360))
    }

    @Test
    fun analyzePixelGridFlagsSolidBackgroundTextCardAndSkipsRichPhoto() {
        val w = 16
        val h = 16
        val white = 0xFFFFFFFF.toInt()
        val red = 0xFFCC0000.toInt()

        // Solid white card with a small strip of red text in the middle
        val bannerPixels = IntArray(w * h) { white }
        for (x in 3..12) {
            bannerPixels[7 * w + x] = red
            bannerPixels[8 * w + x] = red
        }
        val bannerStats = PhotosetErrorImageDetector.analyzePixelGrid(bannerPixels, w, h)
        assertTrue(bannerStats.isLikelySolidTextCard)
        assertTrue(bannerStats.dominantBackgroundRatio > 0.8f)

        // Richly varied photograph pixels
        val photoPixels = IntArray(w * h) { idx ->
            val r = (idx * 37) and 0xFF
            val g = (idx * 73) and 0xFF
            val b = (idx * 113) and 0xFF
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        val photoStats = PhotosetErrorImageDetector.analyzePixelGrid(photoPixels, w, h)
        assertFalse(photoStats.isLikelySolidTextCard)
    }

    @Test
    fun cachesVerdictsCaseInsensitively() {
        val url = "https://img1.imagetwist.com/th/12345/deleted.jpg"
        assertNull(PhotosetErrorImageDetector.getCachedVerdict(url))
        PhotosetErrorImageDetector.markVerdict(url, PhotosetErrorImageDetector.Verdict.ERROR)
        assertEquals(
            PhotosetErrorImageDetector.Verdict.ERROR,
            PhotosetErrorImageDetector.getCachedVerdict(url.uppercase())
        )
    }
}
