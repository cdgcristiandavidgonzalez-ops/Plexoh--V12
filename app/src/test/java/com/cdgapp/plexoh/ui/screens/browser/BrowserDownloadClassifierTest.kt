package com.cdgapp.plexoh.ui.screens.browser

import com.cdgapp.plexoh.domain.model.MediaCategory
import org.junit.Assert.assertEquals
import org.junit.Test

class BrowserDownloadClassifierTest {
    @Test
    fun classifiesImagesOutsideTheOtherFilesFilter() {
        val result = BrowserDownloadClassifier.classify("image/jpeg", "photo.jpg")

        assertEquals("Imágenes", result.folderName)
        assertEquals(MediaCategory.OTHER, result.category)
        assertEquals("IMG", result.resolution)
    }

    @Test
    fun classifiesAudioAndVideoByMimeTypeOrExtension() {
        val audio = BrowserDownloadClassifier.classify(null, "track.flac")
        val video = BrowserDownloadClassifier.classify("video/mp4", "clip.bin")

        assertEquals("Música", audio.folderName)
        assertEquals(MediaCategory.AUDIO, audio.category)
        assertEquals("Plexoh", video.folderName)
        assertEquals(MediaCategory.VIDEO, video.category)
    }

    @Test
    fun keepsDocumentsAndArchivesInOthers() {
        val result = BrowserDownloadClassifier.classify(
            "application/pdf",
            "manual.pdf"
        )

        assertEquals("Otros", result.folderName)
        assertEquals(MediaCategory.OTHER, result.category)
    }
}
