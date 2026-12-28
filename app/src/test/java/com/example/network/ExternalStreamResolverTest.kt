package com.example.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalStreamResolverTest {

    @Test
    fun parseExternalInput_handlesProtocolsBareHostsPipesAndMagnets() {
        val rtsp = ExternalStreamResolver.parseExternalInput("rtsp://192.168.1.50:554/stream1")
        assertNotNull(rtsp)
        assertEquals("RTSP", rtsp?.suggestedFormat)

        val bareIp = ExternalStreamResolver.parseExternalInput("192.168.1.10:8080/live/channel.ts")
        assertEquals("http://192.168.1.10:8080/live/channel.ts", bareIp?.url)
        assertEquals("TS", bareIp?.suggestedFormat)

        val piped = ExternalStreamResolver.parseExternalInput(
            "https://edge.example.com/live/playlist?token=123|Referer=https%3A%2F%2Fplayer.example.com%2F&User-Agent=MyPlayer"
        )
        assertEquals("https://edge.example.com/live/playlist?token=123", piped?.url)
        assertEquals("https://player.example.com/", piped?.headers?.get("Referer"))
        assertEquals("MyPlayer", piped?.headers?.get("User-Agent"))
        assertEquals("AUTO", piped?.suggestedFormat)

        val magnet = ExternalStreamResolver.parseExternalInput(
            "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=Sample+Movie"
        )
        assertTrue(magnet?.isDynamicResolverCandidate == true)
        assertEquals("Sample Movie", magnet?.derivedTitle)

        val invalid = ExternalStreamResolver.parseExternalInput("not a valid link")
        assertNull(invalid)
    }

    @Test
    fun detectFormatFromContentTypeAndBytes_identifiesStreamingAndContainerFormats() {
        assertEquals("HLS", ExternalStreamResolver.detectFormatFromContentType("application/vnd.apple.mpegurl; charset=utf-8"))
        assertEquals("DASH", ExternalStreamResolver.detectFormatFromContentType("application/dash+xml"))
        assertEquals("SS", ExternalStreamResolver.detectFormatFromContentType("application/vnd.ms-sstr+xml"))
        assertEquals("HTML", ExternalStreamResolver.detectFormatFromContentType("text/html; charset=UTF-8"))

        val hlsManifest = "#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXTINF:10,\nseg0.ts\n".toByteArray()
        assertEquals("HLS", ExternalStreamResolver.detectFormatFromBytes(hlsManifest))

        val m3uPlaylist = "#EXTM3U\n#EXTINF:-1,Channel One\nhttps://tv.example.com/ch1/stream\n".toByteArray()
        assertEquals("M3U_PLAYLIST", ExternalStreamResolver.detectFormatFromBytes(m3uPlaylist))

        val mp4Header = byteArrayOf(0x00, 0x00, 0x00, 0x20, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())
        assertEquals("MP4", ExternalStreamResolver.detectFormatFromBytes(mp4Header))
    }

    @Test
    fun extractM3uPlaylistAndHtmlStreams_extractsPlayableCandidates() {
        val m3u = """
            #EXTM3U
            #EXTINF:-1,Channel Alpha
            https://stream.example.com/alpha/live
            #EXTINF:-1,Channel Beta
            /beta/index.m3u8
        """.trimIndent()
        val m3uEntries = ExternalStreamResolver.extractM3uPlaylistEntries(m3u, "https://iptv.example.com/list.m3u")
        assertEquals(2, m3uEntries.size)
        assertEquals("Channel Alpha", m3uEntries[0].quality)
        assertEquals("https://stream.example.com/alpha/live", m3uEntries[0].url)
        assertEquals("https://iptv.example.com/beta/index.m3u8", m3uEntries[1].url)

        val html = """
            <html>
              <head><meta property="og:video" content="https://cdn.example.com/embed.mp4" /></head>
              <body>
                <video controls><source src="/media/main.m3u8" type="application/vnd.apple.mpegurl" /></video>
                <script>var cfg = { "hls": "https:\/\/cdn.example.com\/hls\/master.m3u8?t=1" };</script>
              </body>
            </html>
        """.trimIndent()
        val streams = ExternalStreamResolver.extractStreamsFromHtml(html, "https://watch.example.com/v/1")
        assertTrue(streams.any { it.url == "https://watch.example.com/media/main.m3u8" && it.format == "HLS" })
        assertTrue(streams.any { it.url == "https://cdn.example.com/hls/master.m3u8?t=1" && it.format == "HLS" })
        assertTrue(streams.any { it.url == "https://cdn.example.com/embed.mp4" && it.format == "MP4" })
        assertEquals("https://watch.example.com/v/1", streams.first().headers["Referer"])
    }
}
