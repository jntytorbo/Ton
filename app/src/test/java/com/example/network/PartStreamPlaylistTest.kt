package com.example.network

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.entity.LinkEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PartStreamPlaylistTest {

    @Test
    fun encodeAndDecodeToken_roundTripsTrimmedNonBlankPartUrls() {
        val rawParts = listOf(
            "  https://cdn.example.com/part1.mp4  ",
            "",
            "https://www.pornhub.com/view_video.php?viewkey=ph123456",
            "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567",
            "https://gofile.io/d/AbCdEf"
        )

        val token = PartStreamPlaylist.encodeToken(rawParts)
        assertTrue(PartStreamPlaylist.isMultiPartToken(token))
        assertFalse(PartStreamPlaylist.isMultiPartToken("https://cdn.example.com/video.mp4"))

        val decoded = PartStreamPlaylist.decodeToken(token)
        assertEquals(
            listOf(
                "https://cdn.example.com/part1.mp4",
                "https://www.pornhub.com/view_video.php?viewkey=ph123456",
                "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567",
                "https://gofile.io/d/AbCdEf"
            ),
            decoded
        )
    }

    @Test
    fun parseHlsDurationMs_sumsExtInfDurationsAccurately() {
        val part1Playlist = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:1200
            #EXTINF:1200.0,
            seg1.ts
            #EXTINF:1200.0,
            seg2.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val part2Playlist = """
            #EXTM3U
            #EXTINF:600.5,
            segA.ts
            #EXTINF:599.5,
            segB.ts
            #EXT-X-ENDLIST
        """.trimIndent()

        val part1Ms = PartStreamPlaylist.parseHlsDurationMs(part1Playlist)
        val part2Ms = PartStreamPlaylist.parseHlsDurationMs(part2Playlist)
        assertEquals(2_400_000L, part1Ms) // 40 minutes
        assertEquals(1_200_000L, part2Ms) // 20 minutes
        assertEquals(3_600_000L, part1Ms + part2Ms) // 1 hour combined
    }

    @Test
    fun extractBestHlsVariantUrl_picksHighestBandwidthAndResolvesRelativePath() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360
            360p/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=4500000,RESOLUTION=1920x1080
            1080p/index.m3u8
        """.trimIndent()

        val best = PartStreamPlaylist.extractBestHlsVariantUrl(
            master,
            "https://cdn.example.com/videos/scene1/master.m3u8"
        )
        assertEquals("https://cdn.example.com/videos/scene1/1080p/index.m3u8", best)
    }

    @Test
    fun pickBestPartQuality_prefersDefaultThenHighestQuality() {
        val resolved = ResolvedVideo(
            title = "Scene",
            qualities = listOf(
                StreamQuality("720p", "https://cdn.example.com/720.mp4", "MP4", isDefault = false),
                StreamQuality("1080p", "https://cdn.example.com/1080.mp4", "MP4", isDefault = true),
                StreamQuality("480p", "https://cdn.example.com/480.mp4", "MP4", isDefault = false)
            )
        )
        val (best, alts) = PartStreamPlaylist.pickBestPartQuality(resolved)
        assertNotNull(best)
        assertEquals("1080p", best?.quality)
        assertEquals(2, alts.size)
    }

    @Test
    fun linkEntity_persistsPartModeAndPartUrlsInRoomDatabase() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val link = LinkEntity(
                id = "part-scene-1",
                title = "Multi-Part Scene",
                streamMode = "PART",
                partUrls = listOf(
                    "https://cdn.example.com/part1.mp4",
                    "https://cdn.example.com/part2.mp4"
                )
            )
            db.linkDao().insertLink(link)
            val loaded = db.linkDao().getLinkById("part-scene-1")
            assertNotNull(loaded)
            assertEquals("PART", loaded?.streamMode)
            assertEquals(
                listOf(
                    "https://cdn.example.com/part1.mp4",
                    "https://cdn.example.com/part2.mp4"
                ),
                loaded?.partUrls
            )
        } finally {
            db.close()
        }
    }
}
