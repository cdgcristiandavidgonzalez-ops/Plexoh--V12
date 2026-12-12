package com.cdgapp.plexoh.data.playback

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object VideoTrimProcessor {
    suspend fun trim(
        context: Context,
        sourceUri: Uri,
        outputFile: File,
        startTimeMs: Long,
        endTimeMs: Long
    ): File = withContext(Dispatchers.IO) {
        require(startTimeMs >= 0L && endTimeMs > startTimeMs) { "El intervalo de recorte no es válido." }
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        try {
            val outputDirectory = outputFile.parentFile
                ?: throw IOException("No se pudo determinar la carpeta de recortes.")
            if (!outputDirectory.isDirectory && !outputDirectory.mkdirs()) {
                throw IOException("No se pudo crear la carpeta de recortes.")
            }
            if (sourceUri.scheme.equals("file", ignoreCase = true)) {
                extractor.setDataSource(sourceUri.path ?: error("No se pudo leer la ruta del video."))
            } else {
                extractor.setDataSource(context, sourceUri, emptyMap())
            }

            val supportedTracks = mutableListOf<Pair<Int, MediaFormat>>()
            var videoTrackFound = false
            for (trackIndex in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(trackIndex)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (!mime.startsWith("video/") && !mime.startsWith("audio/")) continue
                supportedTracks += trackIndex to format
                if (mime.startsWith("video/")) videoTrackFound = true
            }
            if (!videoTrackFound || supportedTracks.isEmpty()) {
                throw IOException("El archivo no contiene pistas de video y audio compatibles para recortar.")
            }

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val muxerTrackByExtractor = mutableMapOf<Int, Int>()
            val videoTrackIndices = supportedTracks
                .filter { (_, format) -> format.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/") }
                .map { (trackIndex, _) -> trackIndex }
            supportedTracks.forEach { (extractorTrack, format) ->
                extractor.selectTrack(extractorTrack)
                muxerTrackByExtractor[extractorTrack] = muxer.addTrack(format)
            }
            muxer.start()
            muxerStarted = true

            val startUs = startTimeMs * 1_000L
            val endUs = endTimeMs * 1_000L
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val initialSampleTime = extractor.sampleTime
            if (initialSampleTime < 0L) throw IOException("No hay fotogramas disponibles en el intervalo seleccionado.")

            val maxInputSize = supportedTracks.maxOfOrNull { (trackIndex, _) ->
                runCatching {
                    extractor.getTrackFormat(trackIndex)
                        .getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
                }.getOrDefault(DEFAULT_BUFFER_SIZE)
            } ?: DEFAULT_BUFFER_SIZE
            val buffer = ByteBuffer.allocateDirect(maxInputSize.coerceIn(DEFAULT_BUFFER_SIZE, MAX_BUFFER_SIZE))
            val bufferInfo = MediaCodec.BufferInfo()
            var wroteSample = false
            var wroteVideoSample = false

            while (extractor.sampleTime >= 0L && extractor.sampleTime < endUs) {
                val sourceTrack = extractor.sampleTrackIndex
                val targetTrack = muxerTrackByExtractor[sourceTrack]
                if (targetTrack != null) {
                    buffer.clear()
                    val sampleSize = extractor.readSampleData(buffer, 0)
                    if (sampleSize > 0) {
                        bufferInfo.set(
                            0,
                            sampleSize,
                            (extractor.sampleTime - initialSampleTime).coerceAtLeast(0L),
                            extractor.sampleFlags
                        )
                        muxer.writeSampleData(targetTrack, buffer, bufferInfo)
                        wroteSample = true
                        if (sourceTrack in videoTrackIndices) wroteVideoSample = true
                    }
                }
                if (!extractor.advance()) break
            }
            if (!wroteSample || !wroteVideoSample) {
                throw IOException("No se encontraron fotogramas de video en ese intervalo.")
            }
            outputFile
        } catch (error: Exception) {
            outputFile.delete()
            throw error
        } finally {
            if (muxerStarted) muxer?.stop()
            muxer?.release()
            extractor.release()
        }
    }

    private const val DEFAULT_BUFFER_SIZE = 1 * 1024 * 1024
    private const val MAX_BUFFER_SIZE = 32 * 1024 * 1024
}
