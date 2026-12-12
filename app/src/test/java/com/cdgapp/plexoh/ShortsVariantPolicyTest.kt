package com.cdgapp.plexoh

import com.cdgapp.plexoh.data.engines.newpipe.ShortPlaybackSources
import com.cdgapp.plexoh.data.engines.newpipe.YouTubeVideoVariant
import com.cdgapp.plexoh.data.preferences.YouTubeHubQuality
import com.cdgapp.plexoh.ui.screens.shorts.preferredYouTubeVariant
import com.cdgapp.plexoh.ui.screens.shorts.shouldUseAdaptiveYouTubePlayback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortsVariantPolicyTest {

    private val sampleSources = ShortPlaybackSources(
        videoUrl = "https://cdn.example.com/1080.mp4",
        audioUrl = "https://cdn.example.com/audio.m4a",
        resolutionLabel = "1080p",
        availableVariants = listOf(
            YouTubeVideoVariant(
                videoUrl = "https://cdn.example.com/1080_video.mp4",
                height = 1080,
                videoOnly = true,
                mimeType = "video/mp4",
                isAvc = true,
                videoOnlyUrl = "https://cdn.example.com/1080_video.mp4"
            ),
            YouTubeVideoVariant(
                videoUrl = "https://cdn.example.com/720_muxed.mp4",
                height = 720,
                videoOnly = false,
                mimeType = "video/mp4",
                isAvc = true,
                videoOnlyUrl = "https://cdn.example.com/720_video.mp4"
            ),
            YouTubeVideoVariant(
                videoUrl = "https://cdn.example.com/360_muxed.mp4",
                height = 360,
                videoOnly = false,
                mimeType = "video/mp4",
                isAvc = true
            )
        ),
        videoOnly = true
    )

    @Test
    fun shortsInstantStartPrioritizesHdMuxedStreamOnAutoQuality() {
        val chosen = preferredYouTubeVariant(
            sources = sampleSources,
            quality = YouTubeHubQuality.AUTO,
            preferMuxedForInstantStart = true
        )
        assertEquals(720, chosen?.height)
        assertFalse(chosen?.videoOnly ?: true)
    }

    @Test
    fun explicit1080pAllowsAdaptiveVideoOnlyEvenWithInstantStartEnabled() {
        val chosen = preferredYouTubeVariant(
            sources = sampleSources,
            quality = YouTubeHubQuality.P1080,
            preferMuxedForInstantStart = true
        )
        assertEquals(1080, chosen?.height)
        assertTrue(chosen?.videoOnly ?: false)
    }

    @Test
    fun feedPlaybackWithoutInstantStartOverrideSelectsHighestEligibleResolution() {
        val chosen = preferredYouTubeVariant(
            sources = sampleSources,
            quality = YouTubeHubQuality.AUTO,
            preferMuxedForInstantStart = false
        )
        assertEquals(1080, chosen?.height)
    }

    @Test
    fun prefersMuxedOverVideoOnlyAtEqualResolution() {
        val equalHeightSources = ShortPlaybackSources(
            videoUrl = "https://cdn.example.com/720_vo.mp4",
            audioUrl = "https://cdn.example.com/audio.m4a",
            resolutionLabel = "720p",
            availableVariants = listOf(
                YouTubeVideoVariant(
                    videoUrl = "https://cdn.example.com/720_vo.mp4",
                    height = 720,
                    videoOnly = true,
                    mimeType = "video/mp4",
                    isAvc = true
                ),
                YouTubeVideoVariant(
                    videoUrl = "https://cdn.example.com/720_hls.m3u8",
                    height = 720,
                    videoOnly = false,
                    mimeType = "application/x-mpegURL",
                    isAvc = true
                )
            ),
            videoOnly = true
        )
        val chosen = preferredYouTubeVariant(
            sources = equalHeightSources,
            quality = YouTubeHubQuality.P720,
            preferMuxedForInstantStart = false
        )
        assertFalse(chosen?.videoOnly ?: true)
        assertEquals("https://cdn.example.com/720_hls.m3u8", chosen?.videoUrl)
    }

    @Test
    fun autoQualityUsesAdaptiveManifestUnlessAudioIsDubbed() {
        assertTrue(
            shouldUseAdaptiveYouTubePlayback(
                quality = YouTubeHubQuality.AUTO,
                adaptiveVideoUrl = "https://cdn.example.com/master.m3u8",
                isNonOriginalAudio = false
            )
        )
        assertFalse(
            shouldUseAdaptiveYouTubePlayback(
                quality = YouTubeHubQuality.P720,
                adaptiveVideoUrl = "https://cdn.example.com/master.m3u8",
                isNonOriginalAudio = false
            )
        )
        assertFalse(
            shouldUseAdaptiveYouTubePlayback(
                quality = YouTubeHubQuality.AUTO,
                adaptiveVideoUrl = "https://cdn.example.com/master.m3u8",
                isNonOriginalAudio = true
            )
        )
        assertFalse(
            shouldUseAdaptiveYouTubePlayback(
                quality = YouTubeHubQuality.AUTO,
                adaptiveVideoUrl = null,
                isNonOriginalAudio = false
            )
        )
    }
}
