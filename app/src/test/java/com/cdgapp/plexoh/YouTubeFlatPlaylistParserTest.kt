package com.cdgapp.plexoh

import com.cdgapp.plexoh.data.engines.ytdlp.YoutubeDLPlaylistParser
import com.cdgapp.plexoh.data.url.SocialUrlNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class YouTubeFlatPlaylistParserTest {

    @Test
    fun detectsExpandableYouTubePlaylistsAndChannels() {
        assertTrue(SocialUrlNormalizer.isExpandableYouTubeCollectionUrl("https://www.youtube.com/playlist?list=PL123456"))
        assertTrue(SocialUrlNormalizer.isExpandableYouTubeCollectionUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=PL123456"))
        assertTrue(SocialUrlNormalizer.isExpandableYouTubeCollectionUrl("https://www.youtube.com/@MKBHD"))
        assertTrue(SocialUrlNormalizer.isExpandableYouTubeCollectionUrl("https://www.youtube.com/@MKBHD/videos"))
        assertTrue(SocialUrlNormalizer.isExpandableYouTubeCollectionUrl("https://www.youtube.com/channel/UCBJycsmduvYEL83R_U4JriQ"))

        assertFalse(SocialUrlNormalizer.isExpandableYouTubeCollectionUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertFalse(SocialUrlNormalizer.isExpandableYouTubeCollectionUrl("https://www.youtube.com/shorts/dQw4w9WgXcQ"))
        assertFalse(SocialUrlNormalizer.isExpandableYouTubeCollectionUrl("https://www.instagram.com/reel/ABC123/"))
    }

    @Test
    fun parsesNdjsonFlatPlaylistDeduplicatesAndSkipsChannelTabs() {
        val ndjson = """
            WARNING: ignored diagnostic line
            {"_type":"playlist","ie_key":"YoutubeTab","url":"https://www.youtube.com/@PlexohDev/videos","title":"PlexohDev - Videos"}
            {"id":"dQw4w9WgXcQ","url":"dQw4w9WgXcQ","title":"Video Uno","duration":212,"playlist_title":"Favoritos Tech","thumbnails":[{"url":"https://i.ytimg.com/vi/dQw4w9WgXcQ/default.jpg"},{"url":"https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg"}]}
            {"id":"9bZkp7q19f0","webpage_url":"https://www.youtube.com/watch?v=9bZkp7q19f0&si=share123","title":"Video Dos","duration":185.0,"thumbnail":"https://i.ytimg.com/vi/9bZkp7q19f0/maxres.jpg"}
            {"id":"dQw4w9WgXcQ","webpage_url":"https://www.youtube.com/watch?v=dQw4w9WgXcQ","title":"Duplicado","duration":212}
        """.trimIndent()

        val result = YoutubeDLPlaylistParser.parse("https://www.youtube.com/playlist?list=PLTEST", ndjson)
        assertEquals("Favoritos Tech", result.title)
        assertEquals(2, result.entries.size)
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", result.entries[0].url)
        assertEquals("Video Uno", result.entries[0].title)
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", result.entries[0].thumbnailUrl)
        assertEquals(212L, result.entries[0].durationSeconds)
        assertEquals("https://www.youtube.com/watch?v=9bZkp7q19f0", result.entries[1].url)
        assertEquals("https://i.ytimg.com/vi/9bZkp7q19f0/maxres.jpg", result.entries[1].thumbnailUrl)
    }

    @Test
    fun unwrapsNestedEntriesContainerJsonForChannels() {
        val wrapperJson = """
            {
              "_type": "playlist",
              "title": "Canal Ejemplo",
              "entries": [
                {
                  "_type": "playlist",
                  "entries": [
                    {"id": "abc123XYZ01", "url": "https://www.youtube.com/watch?v=abc123XYZ01", "title": "Short Clip", "duration": 45}
                  ]
                },
                {
                  "id": "def456UVW02",
                  "url": "https://www.youtube.com/shorts/def456UVW02",
                  "title": "Vertical Short"
                }
              ]
            }
        """.trimIndent().replace("\n", " ")

        val result = YoutubeDLPlaylistParser.parse("https://www.youtube.com/@Ejemplo", wrapperJson)
        assertEquals("Canal Ejemplo", result.title)
        assertEquals(2, result.entries.size)
        assertEquals("https://www.youtube.com/watch?v=abc123XYZ01", result.entries[0].url)
        assertEquals("https://www.youtube.com/shorts/def456UVW02", result.entries[1].url)
    }
}
