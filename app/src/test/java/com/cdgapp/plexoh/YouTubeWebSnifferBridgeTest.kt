package com.cdgapp.plexoh

import com.cdgapp.plexoh.data.cookies.PlexohCookieManager
import com.cdgapp.plexoh.data.preferences.PlexohPreferences
import com.cdgapp.plexoh.data.sniffer.RealStreamSnifferEngine
import com.cdgapp.plexoh.data.sniffer.YouTubeWebSnifferBridge
import com.cdgapp.plexoh.data.stub.StubShieldFilterProvider
import com.cdgapp.plexoh.domain.model.StreamProtocol
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class YouTubeWebSnifferBridgeTest {

    private fun createBridge(): YouTubeWebSnifferBridge {
        val context = RuntimeEnvironment.getApplication()
        val prefs = PlexohPreferences(context)
        val cookieManager = PlexohCookieManager(context, prefs)
        val sniffer = RealStreamSnifferEngine(StubShieldFilterProvider())
        return YouTubeWebSnifferBridge(context, cookieManager, sniffer, OkHttpClient())
    }

    @Test
    fun classifiesHlsAndDashManifestUrlsFromYouTubeTraffic() {
        val bridge = createBridge()

        assertEquals(
            StreamProtocol.HLS,
            bridge.classifyYouTubeManifestUrl("https://manifest.googlevideo.com/api/manifest/hls_variant/source/youtube/file/index.m3u8")
        )
        assertEquals(
            StreamProtocol.DASH,
            bridge.classifyYouTubeManifestUrl("https://manifest.googlevideo.com/api/manifest/dash/source/youtube/playback.mpd")
        )
        assertNull(bridge.classifyYouTubeManifestUrl("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg"))
        assertNull(bridge.classifyYouTubeManifestUrl("javascript:void(0)"))
    }

    @Test
    fun extractsHlsAndDashManifestUrlsFromPlayerResponseJson() {
        val bridge = createBridge()
        val json = """
            {
              "streamingData": {
                "hlsManifestUrl": "https://manifest.googlevideo.com/api/manifest/hls_playlist/foo.m3u8",
                "dashManifestUrl": "https://manifest.googlevideo.com/api/manifest/dash/bar.mpd"
              }
            }
        """.trimIndent()

        val (hls, dash) = bridge.extractManifestUrlsFromPlayerJson(json)
        assertEquals("https://manifest.googlevideo.com/api/manifest/hls_playlist/foo.m3u8", hls)
        assertEquals("https://manifest.googlevideo.com/api/manifest/dash/bar.mpd", dash)
    }
}
