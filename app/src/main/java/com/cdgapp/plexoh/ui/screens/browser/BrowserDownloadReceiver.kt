package com.cdgapp.plexoh.ui.screens.browser

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.cdgapp.plexoh.data.diagnostics.DiagnosticLogger
import com.cdgapp.plexoh.domain.contracts.LibraryRepository
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@AndroidEntryPoint
class BrowserDownloadReceiver : BroadcastReceiver() {
    @Inject lateinit var libraryRepository: LibraryRepository
    @Inject lateinit var diagnosticLogger: DiagnosticLogger

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
        val downloadId = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
        if (downloadId < 0L) return

        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
                    ?: error("No está disponible el servicio de descargas de Android.")
                val downloadedFile = manager.query(DownloadManager.Query().setFilterById(downloadId))
                    ?.use { cursor ->
                        if (!cursor.moveToFirst()) return@use null
                        if (cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) !=
                            DownloadManager.STATUS_SUCCESSFUL
                        ) return@use null
                        val localUri = manager.getUriForDownloadedFile(downloadId)
                            ?: cursor.getString(
                                cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI)
                            )?.let(Uri::parse)
                            ?: error("Android completó la descarga, pero no informó su ubicación.")
                        CompletedDownload(
                            title = cursor.getString(
                                cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE)
                            ).orEmpty(),
                            sourceUrl = cursor.getString(
                                cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_URI)
                            ).orEmpty(),
                            localUri = localUri,
                            sizeBytes = cursor.getLong(
                                cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                            ).coerceAtLeast(0L),
                            mimeType = manager.getMimeTypeForDownloadedFile(downloadId)
                        )
                    } ?: return@launch

                val classification = BrowserDownloadClassifier.classify(
                    downloadedFile.mimeType,
                    downloadedFile.title
                )
                libraryRepository.registerCompletedFile(
                    title = downloadedFile.title,
                    filePath = downloadedFile.localUri.toString(),
                    sourceUrl = downloadedFile.sourceUrl,
                    category = classification.category,
                    sizeBytes = downloadedFile.sizeBytes,
                    resolution = classification.resolution,
                    platform = "WEB",
                    downloadManagerId = downloadId,
                    thumbnailPath = downloadedFile.localUri.toString()
                        .takeIf { classification.resolution == "IMG" }
                )
            } catch (error: Exception) {
                diagnosticLogger.log(
                    "BrowserDownload",
                    "No se pudo registrar la descarga $downloadId en la Biblioteca",
                    error
                )
            } finally {
                pendingResult.finish()
            }
        }
    }

    private data class CompletedDownload(
        val title: String,
        val sourceUrl: String,
        val localUri: Uri,
        val sizeBytes: Long,
        val mimeType: String?
    )
}
