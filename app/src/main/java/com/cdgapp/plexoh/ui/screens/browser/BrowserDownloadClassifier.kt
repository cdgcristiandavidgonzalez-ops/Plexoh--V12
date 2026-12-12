package com.cdgapp.plexoh.ui.screens.browser

import com.cdgapp.plexoh.domain.model.MediaCategory
import java.util.Locale

internal data class BrowserDownloadClassification(
    val folderName: String,
    val category: MediaCategory,
    val resolution: String
)

internal object BrowserDownloadClassifier {
    private val imageExtensions = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif")
    private val audioExtensions = setOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "weba")
    private val videoExtensions = setOf("mp4", "mkv", "webm", "mov", "avi", "m4v", "3gp")

    fun classify(mimeType: String?, fileName: String): BrowserDownloadClassification {
        val mime = mimeType.orEmpty().lowercase(Locale.US)
        val extension = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        return when {
            mime.startsWith("image/") || extension in imageExtensions ->
                BrowserDownloadClassification("Imágenes", MediaCategory.OTHER, "IMG")
            mime.startsWith("audio/") || extension in audioExtensions ->
                BrowserDownloadClassification("Música", MediaCategory.AUDIO, "Local")
            mime.startsWith("video/") || extension in videoExtensions ->
                BrowserDownloadClassification("Plexoh", MediaCategory.VIDEO, "Local")
            else -> BrowserDownloadClassification("Otros", MediaCategory.OTHER, "Archivo")
        }
    }
}
