package com.cdgapp.plexoh

import com.cdgapp.plexoh.data.engines.newpipe.YouTubeMusicDetector
import com.cdgapp.plexoh.data.preferences.PlexohPreferences
import com.cdgapp.plexoh.domain.model.LibraryItem
import com.cdgapp.plexoh.domain.model.MediaCategory
import com.cdgapp.plexoh.domain.model.toPlaybackMediaMetadata
import com.cdgapp.plexoh.ui.state.ActiveVideoRequest
import com.cdgapp.plexoh.ui.state.PlexohActivityCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class Fase3PlaybackAndMusicDetectorTest {

    @Test
    fun globalPipDefaultsToFalsePersistsAndRoundTripsJson() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = PlexohPreferences(context)
        assertFalse(prefs.state.value.enableGlobalPictureInPicture)

        prefs.setEnableGlobalPictureInPicture(true)
        assertTrue(prefs.state.value.enableGlobalPictureInPicture)

        val exported = prefs.exportSettingsJson()
        prefs.setEnableGlobalPictureInPicture(false)
        assertFalse(prefs.state.value.enableGlobalPictureInPicture)

        prefs.importSettingsJson(exported)
        assertTrue(prefs.state.value.enableGlobalPictureInPicture)
    }

    @Test
    fun activityCoordinatorGatesPipOnGlobalSettingAndMediaCategory() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = PlexohPreferences(context)
        val coordinator = PlexohActivityCoordinator(prefs)

        val videoItem = LibraryItem(
            id = "v1",
            title = "Video Demo",
            category = MediaCategory.VIDEO,
            resolutionOrCodec = "1080p",
            sizeLabel = "10 MB",
            sizeBytes = 10_000_000L,
            filePath = "/storage/emulated/0/Download/video.mp4",
            createdAtMillis = 1L,
            sourceUrl = "https://example.com/video.mp4"
        )
        val audioItem = LibraryItem(
            id = "a1",
            title = "Track FLAC",
            category = MediaCategory.AUDIO,
            resolutionOrCodec = "FLAC",
            sizeLabel = "24 MB",
            sizeBytes = 24_000_000L,
            filePath = "/storage/emulated/0/Music/track.flac",
            createdAtMillis = 2L,
            sourceUrl = "https://example.com/track.flac"
        )

        coordinator.showVideoPlayer(
            ActiveVideoRequest(item = videoItem, onDismiss = {}, onError = {})
        )
        assertFalse(coordinator.canEnterPipOnLeave.value)

        prefs.setEnableGlobalPictureInPicture(true)
        coordinator.showVideoPlayer(
            ActiveVideoRequest(item = videoItem, onDismiss = {}, onError = {})
        )
        assertTrue(coordinator.canEnterPipOnLeave.value)

        coordinator.showVideoPlayer(
            ActiveVideoRequest(item = audioItem, onDismiss = {}, onError = {})
        )
        assertFalse(coordinator.canEnterPipOnLeave.value)
    }

    @Test
    fun musicDetectorIdentifiesMusicAndExcludesNonMusicFormats() {
        assertTrue(
            YouTubeMusicDetector.detect(
                title = "Midnight City",
                author = "M83",
                sourceUrl = "https://www.youtube.com/watch?v=dX3k_QDnzHE",
                durationSeconds = 243L,
                category = "Music"
            )
        )
        assertTrue(
            YouTubeMusicDetector.detect(
                title = "Neon Lights",
                author = "Synth Artist - Topic",
                sourceUrl = "https://www.youtube.com/watch?v=abc12345678",
                durationSeconds = 210L
            )
        )
        assertTrue(
            YouTubeMusicDetector.detect(
                title = "Starboy (Official Video)",
                author = "TheWeekndVEVO",
                sourceUrl = "https://www.youtube.com/watch?v=34Na4j8AVgA",
                durationSeconds = 230L
            )
        )
        assertTrue(
            YouTubeMusicDetector.detect(
                title = "Ambient Track",
                author = "Indie Creator",
                sourceUrl = "https://music.youtube.com/watch?v=xyz98765432",
                durationSeconds = 195L
            )
        )
        assertTrue(
            YouTubeMusicDetector.detect(
                title = "Daft Punk - Instant Crush (Official Audio)",
                author = "Daft Punk",
                sourceUrl = "https://www.youtube.com/watch?v=a5uQMwRMHcs",
                durationSeconds = 337L
            )
        )

        assertFalse(
            YouTubeMusicDetector.detect(
                title = "Daft Punk - Clip (Official Audio)",
                author = "Daft Punk - Topic",
                sourceUrl = "https://www.youtube.com/shorts/short123456",
                durationSeconds = 45L,
                isShort = true,
                category = "Music"
            )
        )
        assertFalse(
            YouTubeMusicDetector.detect(
                title = "Full Album Mix",
                author = "Music Channel",
                sourceUrl = "https://www.youtube.com/watch?v=longmix1234",
                durationSeconds = 1_800L,
                category = "Music"
            )
        )
        assertFalse(
            YouTubeMusicDetector.detect(
                title = "Music Theory Podcast Episodio 12",
                author = "Audio Talk - Topic",
                sourceUrl = "https://www.youtube.com/watch?v=pod12345678",
                durationSeconds = 420L,
                category = "Music"
            )
        )
        assertFalse(
            YouTubeMusicDetector.detect(
                title = "Cómo hacer un beat en FL Studio Tutorial",
                author = "Producer Studio",
                sourceUrl = "https://www.youtube.com/watch?v=tut12345678",
                durationSeconds = 320L,
                tags = listOf("music", "hip hop")
            )
        )
        assertFalse(
            YouTubeMusicDetector.detect(
                title = "Review auriculares Studio Pro",
                author = "Tech Channel",
                sourceUrl = "https://www.youtube.com/watch?v=rev12345678",
                durationSeconds = 300L,
                tags = listOf("audio", "music")
            )
        )
    }

    @Test
    fun libraryItemMapsLocalContentAndRemotePathsToPlaybackMetadata() {
        val localItem = LibraryItem(
            id = "loc1",
            title = "Song Local",
            category = MediaCategory.AUDIO,
            resolutionOrCodec = "FLAC",
            sizeLabel = "30 MB",
            sizeBytes = 30_000_000L,
            filePath = "/storage/emulated/0/Music/song.flac",
            createdAtMillis = 10L,
            sourceUrl = "https://example.com/original",
            platform = "YOUTUBE",
            durationSeconds = 205L,
            thumbnailPath = "/storage/emulated/0/Music/cover.jpg"
        )
        val localMeta = localItem.toPlaybackMediaMetadata()
        assertEquals("file:///storage/emulated/0/Music/song.flac", localMeta.directStreamUrl)
        assertEquals("file:///storage/emulated/0/Music/cover.jpg", localMeta.thumbnailUrl)
        assertTrue(localMeta.isLocalFile)
        assertEquals("FLAC", localMeta.codecOrFormatHint)

        val contentItem = localItem.copy(
            id = "cnt1",
            filePath = "content://media/external/audio/media/42",
            thumbnailPath = null
        )
        val contentMeta = contentItem.toPlaybackMediaMetadata()
        assertEquals("content://media/external/audio/media/42", contentMeta.directStreamUrl)
        assertTrue(contentMeta.isLocalFile)

        val remoteItem = localItem.copy(
            id = "rem1",
            filePath = "https://cdn.example.com/stream.m4a",
            resolutionOrCodec = "256 kbps AAC"
        )
        val remoteMeta = remoteItem.toPlaybackMediaMetadata(mapOf("Referer" to "https://example.com"))
        assertEquals("https://cdn.example.com/stream.m4a", remoteMeta.directStreamUrl)
        assertFalse(remoteMeta.isLocalFile)
        assertEquals("https://example.com", remoteMeta.playbackHeaders["Referer"])
    }
}
