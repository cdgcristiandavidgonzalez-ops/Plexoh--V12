package com.cdgapp.plexoh.data.repository

import android.content.Context
import android.app.DownloadManager
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import androidx.room.withTransaction
import androidx.work.*
import coil.annotation.ExperimentalCoilApi
import coil.imageLoader
import coil.memory.MemoryCache
import com.cdgapp.plexoh.data.local.*
import com.cdgapp.plexoh.data.preferences.PlexohPreferences
import com.cdgapp.plexoh.data.url.SocialUrlNormalizer
import com.cdgapp.plexoh.data.worker.MediaDownloadWorker
import com.cdgapp.plexoh.data.worker.VideoThumbnailExtractor
import com.cdgapp.plexoh.domain.contracts.LibraryRepository
import com.cdgapp.plexoh.domain.model.*
import com.yausername.youtubedl_android.YoutubeDL
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.*
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

@Singleton
class RoomLibraryRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: PlexohDatabase,
    private val downloadDao: DownloadDao,
    private val bulkBatchDao: BulkBatchDao,
    private val preferences: PlexohPreferences
) : LibraryRepository {

    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val workManager = WorkManager.getInstance(context)

    private val missingLocalIds = MutableStateFlow<Set<String>>(emptySet())

    override val activeDownloads: StateFlow<List<DownloadProgress>> =
        downloadDao.observeActiveDownloads()
            .distinctUntilChanged()
            .map { entities ->
                entities
                    .map(::entityToProgress)
                    .distinctBy { it.downloadId }
            }
            .stateIn(repoScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    override val completedItems: StateFlow<List<LibraryItem>> =
        combine(
            downloadDao.observeCompletedDownloads().distinctUntilChanged(),
            missingLocalIds
        ) { entities, missingIds ->
            entities
                .map { entity -> entityToLibraryItem(entity, isAvailable = entity.id !in missingIds && !entity.localFilePath.isNullOrBlank()) }
                .distinctBy { it.id }
        }.stateIn(repoScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    override val bulkBatches: StateFlow<List<BulkBatchSummary>> =
        bulkBatchDao.observeAllBatches()
            .map { list -> list.map(::entityToBatchSummary).distinctBy { it.id } }
            .stateIn(repoScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    override fun enqueueDownload(
        sourceUrl: String,
        title: String,
        format: MediaFormatOption,
        isBatch: Boolean,
        headers: Map<String, String>,
        secondarySourceUrl: String?,
        thumbnailUrl: String?
    ) {
        val id = UUID.randomUUID().toString()
        val baseDir = resolvePlexohBaseDir()
        val normalizedUrl = SocialUrlNormalizer.normalize(sourceUrl)
        val entity = DownloadItemEntity(
            id = id,
            sourceUrl = normalizedUrl,
            title = title,
            localFilePath = null,
            format = format.extension,
            resolution = format.resolution ?: format.extension.uppercase(),
            sizeBytes = format.estimatedSizeBytes,
            category = if (format.category == MediaCategory.AUDIO) "MUSIC" else "VIDEO",
            status = MediaDownloadWorker.STATUS_QUEUED,
            progress = 0,
            batchId = if (isBatch) "manual_batch" else null,
            outputDirectory = baseDir.absolutePath,
            headersJson = HeaderJsonCodec.encode(headers),
            secondarySourceUrl = secondarySourceUrl,
            platform = SocialUrlNormalizer.detectPlatform(normalizedUrl),
            thumbnailPath = thumbnailUrl?.takeIf { it.isNotBlank() },
            canonicalMediaKey = SocialUrlNormalizer.extractCanonicalMediaKey(normalizedUrl)
        )
        repoScope.launch {
            downloadDao.upsert(entity)
            enqueueWork(id)
        }
    }

    override suspend fun registerCompletedFile(
        title: String,
        filePath: String,
        sourceUrl: String,
        category: MediaCategory,
        durationSeconds: Long,
        sizeBytes: Long?,
        resolution: String?,
        platform: String,
        downloadManagerId: Long?,
        thumbnailPath: String?
    ) = withContext(Dispatchers.IO) {
        val uri = Uri.parse(filePath)
        val contentUri = uri.scheme.equals("content", ignoreCase = true)
        val contentSizeBytes = if (contentUri) {
            require(downloadManagerId != null || uri.authority == MediaStore.AUTHORITY) {
                "Solo se aceptan URI de contenido de MediaStore o descargas de Android."
            }
            val descriptor = context.contentResolver.openAssetFileDescriptor(uri, "r")
                ?: error("No se pudo abrir el archivo final para añadirlo a la Biblioteca.")
            descriptor.close()
            0L
        } else {
            0L
        }
        val file = if (contentUri) {
            null
        } else {
            val path = if (uri.scheme.equals("file", ignoreCase = true)) uri.path.orEmpty() else filePath
            File(path).canonicalFile.also {
                require(it.isFile) { "El archivo final no existe y no se puede añadir a la Biblioteca." }
            }
        }
        val storedFilePath = if (contentUri) uri.toString() else requireNotNull(file).absolutePath
        val actualSizeBytes = sizeBytes?.takeIf { it > 0L } ?: file?.length() ?: contentSizeBytes
        val fileName = file?.name ?: uri.lastPathSegment.orEmpty().substringAfterLast('/')
        val resolvedTitle = title.ifBlank { fileName.substringBeforeLast('.', fileName) }
        val format = file?.extension?.takeIf { it.isNotBlank() }
            ?: resolvedTitle.substringAfterLast('.', "").ifBlank { "bin" }
        downloadDao.upsert(
            DownloadItemEntity(
                id = downloadManagerId?.let { "$BROWSER_DOWNLOAD_ID_PREFIX$it" }
                    ?: UUID.randomUUID().toString(),
                sourceUrl = SocialUrlNormalizer.normalize(sourceUrl).ifBlank { storedFilePath },
                title = resolvedTitle,
                localFilePath = storedFilePath,
                format = format,
                resolution = resolution ?: if (category == MediaCategory.VIDEO) {
                    "Local"
                } else {
                    format.uppercase(Locale.US)
                },
                sizeBytes = actualSizeBytes,
                category = when (category) {
                    MediaCategory.AUDIO -> "MUSIC"
                    MediaCategory.OTHER -> "OTHER"
                    else -> "VIDEO"
                },
                status = MediaDownloadWorker.STATUS_COMPLETED,
                progress = 100,
                outputDirectory = file?.parent,
                platform = platform,
                durationSeconds = durationSeconds.coerceAtLeast(0L),
                downloadedBytes = actualSizeBytes,
                enginePreference = downloadManagerId?.let { "$BROWSER_DOWNLOAD_ENGINE_PREFIX$it" },
                thumbnailPath = thumbnailPath
            )
        )
    }

    override suspend fun findAlreadyDownloadedUrls(urls: List<String>): Set<String> = withContext(Dispatchers.IO) {
        if (urls.isEmpty()) return@withContext emptySet()
        val normalizedInputs = urls.map { SocialUrlNormalizer.normalize(it) }.filter { it.isNotBlank() }
        if (normalizedInputs.isEmpty()) return@withContext emptySet()

        val matchedUrls = normalizedInputs.chunked(500)
            .flatMap { downloadDao.findExistingOrQueuedUrls(it) }
            .toHashSet()

        val inputKeyPairs = normalizedInputs.mapNotNull { url ->
            SocialUrlNormalizer.extractCanonicalMediaKey(url)?.let { key -> url to key }
        }
        val keys = inputKeyPairs.map { it.second }.distinct()
        val matchedKeys = if (keys.isNotEmpty()) {
            keys.chunked(500)
                .flatMap { downloadDao.findExistingOrQueuedCanonicalKeys(it) }
                .toHashSet()
        } else {
            hashSetOf()
        }

        // Legacy fallback for rows saved prior to canonicalMediaKey column
        if (keys.any { it !in matchedKeys } || normalizedInputs.any { it !in matchedUrls }) {
            val activeOrCompleted = downloadDao.getActiveOrCompletedSnapshot()
            for (entity in activeOrCompleted) {
                val entityNorm = SocialUrlNormalizer.normalize(entity.sourceUrl)
                if (entityNorm in normalizedInputs) {
                    matchedUrls.add(entityNorm)
                }
                val entityKey = entity.canonicalMediaKey
                    ?: SocialUrlNormalizer.extractCanonicalMediaKey(entity.sourceUrl)
                if (entityKey != null && entityKey in keys) {
                    matchedKeys.add(entityKey)
                }
            }
        }

        val result = HashSet<String>(matchedUrls)
        inputKeyPairs.forEach { (url, key) ->
            if (key in matchedKeys) result.add(url)
        }
        result
    }

    override suspend fun findExistingDownloadOrQueueMatch(rawUrl: String): DuplicateMediaMatch? = withContext(Dispatchers.IO) {
        val normalized = SocialUrlNormalizer.normalize(rawUrl)
        if (normalized.isBlank()) return@withContext null
        val canonicalKey = SocialUrlNormalizer.extractCanonicalMediaKey(normalized)
        val directMatch = downloadDao.findActiveOrCompletedMatch(normalized, canonicalKey)
        val matchedEntity = directMatch ?: downloadDao.getActiveOrCompletedSnapshot().firstOrNull { entity ->
            val entityNorm = SocialUrlNormalizer.normalizeForDeduplication(entity.sourceUrl)
            val inputDedup = SocialUrlNormalizer.normalizeForDeduplication(normalized)
            val entityKey = entity.canonicalMediaKey
                ?: SocialUrlNormalizer.extractCanonicalMediaKey(entity.sourceUrl)
            entityNorm == inputDedup || (canonicalKey != null && entityKey == canonicalKey)
        } ?: return@withContext null

        val location = if (matchedEntity.status == MediaDownloadWorker.STATUS_COMPLETED) {
            ExistingMediaLocation.LIBRARY_COMPLETED
        } else {
            ExistingMediaLocation.DOWNLOAD_QUEUE
        }
        DuplicateMediaMatch(
            location = location,
            title = matchedEntity.title,
            normalizedUrl = matchedEntity.sourceUrl
        )
    }

    override suspend fun enqueueBulkBatch(
        folderName: String,
        rawUrls: List<String>,
        quality: BulkQualityOption,
        mediaType: BulkBatchMediaType,
        audioFormat: AudioQualityFormat,
        itemTitles: Map<String, String>,
        itemThumbnails: Map<String, String?>
    ): BulkEnqueueResult = database.withTransaction {
        val normalizedUrls = rawUrls
            .map { SocialUrlNormalizer.normalize(it) }
            .filter { it.isNotBlank() }
            .distinctBy { SocialUrlNormalizer.extractCanonicalMediaKey(it) ?: SocialUrlNormalizer.normalizeForDeduplication(it) }
        val existingCompleted = findAlreadyDownloadedUrls(normalizedUrls)
        val newUrls = normalizedUrls.filterNot { it in existingCompleted }

        val safeFolder = folderName.trim().replace(Regex("""[\\/:*?"<>|]"""), "_").ifBlank { "Lote_${System.currentTimeMillis() / 1000}" }
        val batchDir = File(resolvePlexohBaseDir(), "Bulk/$safeFolder").apply { mkdirs() }
        val batchId = UUID.randomUUID().toString()
        
        val batchEntity = BulkBatchEntity(
            id = batchId,
            folderName = safeFolder,
            quality = if (mediaType == BulkBatchMediaType.AUDIO) audioFormat.label else quality.tag,
            totalLinks = normalizedUrls.size,
            downloadedCount = 0,
            skippedDuplicateCount = existingCompleted.size,
            failedCount = 0
        )
        bulkBatchDao.upsert(batchEntity)

        if (newUrls.isNotEmpty()) {
            val items = newUrls.mapIndexed { index, url ->
                val resolvedTitle = itemTitles[url]?.takeIf { it.isNotBlank() }
                    ?: "$safeFolder #${index + 1}"
                val resolvedThumb = itemThumbnails[url]?.takeIf { it.isNotBlank() }
                DownloadItemEntity(
                    id = UUID.randomUUID().toString(),
                    sourceUrl = url,
                    title = resolvedTitle,
                    localFilePath = null,
                    format = if (mediaType == BulkBatchMediaType.AUDIO) audioFormat.extension else "mp4",
                    resolution = if (mediaType == BulkBatchMediaType.AUDIO) audioFormat.bitrateHint else quality.tag,
                    sizeBytes = 0L,
                    category = if (mediaType == BulkBatchMediaType.AUDIO) "MUSIC" else "VIDEO",
                    status = MediaDownloadWorker.STATUS_QUEUED,
                    progress = 0,
                    batchId = batchId,
                    outputDirectory = batchDir.absolutePath,
                    platform = SocialUrlNormalizer.detectPlatform(url),
                    thumbnailPath = resolvedThumb,
                    canonicalMediaKey = SocialUrlNormalizer.extractCanonicalMediaKey(url)
                )
            }
            downloadDao.upsertAll(items)
            items.forEach { enqueueWork(it.id, isBulk = true) }
        }
        BulkEnqueueResult(batchId, newUrls.size, existingCompleted.size)
    }

    override fun retryBatchFailed(batchId: String) {
        repoScope.launch {
            val failed = downloadDao.getFailedItemsForBatch(batchId)
            failed.forEach { item ->
                downloadDao.updateStatus(item.id, MediaDownloadWorker.STATUS_QUEUED)
                enqueueWork(item.id, isBulk = true)
            }
        }
    }

    override fun pauseDownload(downloadId: String) {
        repoScope.launch {
            downloadDao.updateStatus(downloadId, MediaDownloadWorker.STATUS_PAUSED, "Pausado")
            workManager.cancelAllWorkByTag("plexoh_dl_$downloadId")
            runCatching { YoutubeDL.getInstance().destroyProcessById(downloadId) }
        }
    }

    override fun retryDownload(downloadId: String) {
        repoScope.launch {
            downloadDao.updateStatus(downloadId, MediaDownloadWorker.STATUS_QUEUED, null)
            enqueueWork(downloadId)
        }
    }

    override fun retryDownloadWithAlternateEngine(downloadId: String) {
        repoScope.launch {
            val existing = downloadDao.getById(downloadId) ?: return@launch
            val nextEngine = if (existing.enginePreference == YouTubeEnginePreference.NEWPIPE.name) 
                YouTubeEnginePreference.YTDLP.name else YouTubeEnginePreference.NEWPIPE.name
            downloadDao.updateEnginePreference(downloadId, nextEngine)
            downloadDao.updateStatus(downloadId, MediaDownloadWorker.STATUS_QUEUED)
            enqueueWork(downloadId)
        }
    }

    override fun cancelDownload(downloadId: String) {
        repoScope.launch {
            val item = downloadDao.getById(downloadId)
            workManager.cancelAllWorkByTag("plexoh_dl_$downloadId")
            runCatching { YoutubeDL.getInstance().destroyProcessById(downloadId) }
            cleanupPartialDownloadFiles(item)
            downloadDao.deleteById(downloadId)
        }
    }

    private fun cleanupPartialDownloadFiles(item: DownloadItemEntity?) {
        val downloadId = item?.id?.takeIf { it.isNotBlank() } ?: return
        val shortId = downloadId.take(8)
        val outputRoots = listOfNotNull(
            item.outputDirectory?.takeIf { it.isNotBlank() }?.let(::File),
            context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
            context.filesDir
        ).distinctBy { it.absolutePath }
        outputRoots.forEach { directory ->
            directory.listFiles()
                ?.filter { file ->
                    val name = file.name.lowercase(Locale.US)
                    (file.name.contains("[$shortId]") || file.name.contains(downloadId)) &&
                        (name.endsWith(".part") || name.contains(".part-frag") || name.endsWith(".tmp"))
                }
                ?.forEach { file -> file.delete() }
        }
        context.cacheDir.listFiles()
            ?.filter { it.isDirectory && it.name.startsWith("turbo_temp_${downloadId}_") }
            ?.forEach { it.deleteRecursively() }
    }

    override suspend fun deleteCompletedItems(itemIds: List<String>): Int = withContext(Dispatchers.IO) {
        val ids = itemIds.distinct().filter { it.isNotBlank() }
        if (ids.isEmpty()) return@withContext 0
        val completed = downloadDao.getByIds(ids)
            .filter { it.status == MediaDownloadWorker.STATUS_COMPLETED }
        var deletedCount = 0
        for (entity in completed) {
            val browserDownloadManagerId = entity.enginePreference
                ?.takeIf { it.startsWith(BROWSER_DOWNLOAD_ENGINE_PREFIX) }
                ?.removePrefix(BROWSER_DOWNLOAD_ENGINE_PREFIX)
                ?.toLongOrNull()
            if (browserDownloadManagerId != null) {
                val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
                    ?: error("No está disponible el servicio de descargas de Android.")
                val removed = manager.remove(browserDownloadManagerId) > 0
                check(removed || !checkLocalFileExists(entity.localFilePath)) {
                    "Android no pudo eliminar la descarga seleccionada."
                }
            } else {
                val path = entity.localFilePath?.trim().orEmpty()
                if (path.isNotBlank()) deleteOwnedLibraryFile(path)
            }
            downloadDao.deleteById(entity.id)
            deletedCount++
        }
        deletedCount
    }

    private fun deleteOwnedLibraryFile(path: String) {
        val uri = Uri.parse(path)
        if (uri.scheme.equals("content", ignoreCase = true)) {
            require(uri.authority == MediaStore.AUTHORITY) {
                "No se eliminará una URI externa no administrada por MediaStore"
            }
            val deleted = context.contentResolver.delete(uri, null, null)
            check(deleted > 0) { "MediaStore no pudo eliminar el archivo seleccionado" }
            return
        }

        val rawPath = if (uri.scheme.equals("file", ignoreCase = true)) uri.path.orEmpty() else path
        val file = File(rawPath).canonicalFile
        val ownedRoots = listOfNotNull(
            context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
            context.filesDir
        ).map { it.canonicalFile.path.trimEnd(File.separatorChar) + File.separator }
        require(ownedRoots.any { file.path.startsWith(it) }) {
            "El archivo no está en una carpeta administrada por Plexoh"
        }
        check(!file.exists() || file.delete()) { "No se pudo eliminar ${file.name}" }
    }

    override suspend fun verifyAndSyncLocalStorage(pruneMissing: Boolean): StorageSyncResult = withContext(Dispatchers.IO) {
        val completed = downloadDao.getCompletedDownloadsSnapshot()
        val missingIds = mutableListOf<String>()
        var missingCount = 0
        
        completed.forEach { entity ->
            if (!checkLocalFileExists(entity.localFilePath)) {
                missingCount++
                missingIds.add(entity.id)
            }
        }
        
        if (pruneMissing && missingIds.isNotEmpty()) {
            database.withTransaction {
                missingIds.chunked(100).forEach { chunk ->
                    downloadDao.deleteByIds(chunk)
                }
            }
            missingLocalIds.value = emptySet()
        } else {
            missingLocalIds.value = missingIds.toSet()
        }
        
        val freeSpaceBytes = runCatching {
            val stat = StatFs(Environment.getExternalStorageDirectory().path)
            stat.availableBlocksLong * stat.blockSizeLong
        }.getOrDefault(-1L)
        
        val isLowSpace = freeSpaceBytes in 0..(500 * 1024 * 1024L) // < 500MB
        
        StorageSyncResult(
            verifiedCount = completed.size - missingCount,
            missingItemsCount = missingCount,
            prunedCount = if (pruneMissing) missingCount else 0,
            isLowSpaceWarning = isLowSpace,
            freeSpaceBytes = freeSpaceBytes
        )
    }

    @OptIn(ExperimentalCoilApi::class)
    override suspend fun regenerateThumbnails(onlyMissingOrBlack: Boolean): ThumbnailRegenerationResult =
        withContext(Dispatchers.IO) {
            val completed = downloadDao.getCompletedDownloadsSnapshot()
            val thumbsDir = File(context.filesDir, "thumbnails").apply { mkdirs() }
            val imageLoader = context.imageLoader

            var scannedCount = 0
            var regeneratedCount = 0
            var skippedValidCount = 0
            var failedCount = 0

            val activeOrCompletedThumbs = downloadDao.getActiveOrCompletedSnapshot()
                .mapNotNull { it.thumbnailPath?.removePrefix("file://")?.takeIf { path -> path.isNotBlank() } }
                .toHashSet()

            for (entity in completed) {
                val category = resolveCategory(entity)
                val ext = entity.format.trim().lowercase(Locale.US)
                val isImage = entity.resolution.equals("IMG", ignoreCase = true) ||
                    ext in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")
                if (category == MediaCategory.AUDIO || isImage) continue

                val localPath = entity.localFilePath?.trim().orEmpty()
                if (!checkLocalFileExists(localPath)) continue

                scannedCount++
                val currentThumbClean = entity.thumbnailPath?.trim()?.removePrefix("file://")
                val needsRegen = if (!onlyMissingOrBlack) {
                    true
                } else {
                    currentThumbClean.isNullOrBlank() || VideoThumbnailExtractor.isImageFileMostlyBlack(currentThumbClean)
                }

                if (!needsRegen) {
                    skippedValidCount++
                    continue
                }

                val versionSuffix = "_r${System.currentTimeMillis()}"
                val (_, newThumbPath) = VideoThumbnailExtractor.extractBestThumbnailFromVideo(
                    context = context,
                    videoPathOrUri = localPath,
                    thumbsDir = thumbsDir,
                    outputBaseName = entity.id,
                    versionSuffix = versionSuffix
                )

                if (!newThumbPath.isNullOrBlank()) {
                    if (!currentThumbClean.isNullOrBlank() && currentThumbClean != newThumbPath) {
                        evictThumbnailCache(imageLoader, currentThumbClean)
                        runCatching {
                            val oldFile = File(currentThumbClean)
                            if (oldFile.isFile && oldFile.parentFile == thumbsDir) {
                                oldFile.delete()
                            }
                        }
                        activeOrCompletedThumbs.remove(currentThumbClean)
                    }
                    activeOrCompletedThumbs.add(newThumbPath)
                    downloadDao.updateThumbnailPath(entity.id, newThumbPath)
                    evictThumbnailCache(imageLoader, newThumbPath)
                    regeneratedCount++
                } else {
                    failedCount++
                }
            }

            // Clean orphaned thumbnails left in filesDir/thumbnails
            thumbsDir.listFiles()?.forEach { file ->
                if (file.isFile && file.absolutePath !in activeOrCompletedThumbs) {
                    runCatching { file.delete() }
                }
            }

            ThumbnailRegenerationResult(
                scannedCount = scannedCount,
                regeneratedCount = regeneratedCount,
                skippedValidCount = skippedValidCount,
                failedCount = failedCount
            )
        }

    @OptIn(ExperimentalCoilApi::class)
    private fun evictThumbnailCache(imageLoader: coil.ImageLoader, rawPath: String) {
        val candidates = listOf(rawPath, "file://$rawPath")
        candidates.forEach { key ->
            runCatching { imageLoader.memoryCache?.remove(MemoryCache.Key(key)) }
            runCatching { imageLoader.diskCache?.remove(key) }
        }
    }

    private fun checkLocalFileExists(path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        return if (path.startsWith("content://")) {
            runCatching {
                context.contentResolver.openAssetFileDescriptor(Uri.parse(path), "r")?.use { true } ?: false
            }.getOrDefault(false)
        } else {
            val f = File(path.removePrefix("file://"))
            f.exists() && f.length() > 0L
        }
    }

    private fun enqueueWork(downloadId: String, isBulk: Boolean = false) {
        val networkType = if (preferences.state.value.wifiOnlyDownloads) {
            NetworkType.UNMETERED
        } else {
            NetworkType.CONNECTED
        }
        val request = OneTimeWorkRequestBuilder<MediaDownloadWorker>()
            .setInputData(workDataOf(MediaDownloadWorker.KEY_DOWNLOAD_ID to downloadId))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(networkType).build())
            .addTag("plexoh_dl_$downloadId")
            .addTag(if (isBulk) "plexoh_bulk_lane" else "plexoh_priority_lane")
            .build()

        workManager.enqueueUniqueWork(
            "plexoh_dl_$downloadId",
            ExistingWorkPolicy.REPLACE,
            request
        )
    }

    private fun resolvePlexohBaseDir(): File {
        val appDownloads = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
        return File(appDownloads ?: context.filesDir, preferences.state.value.downloadSubfolder.ifBlank { "Plexoh" }).apply { mkdirs() }
    }

    private fun entityToProgress(entity: DownloadItemEntity): DownloadProgress {
        val status = when (entity.status) {
            MediaDownloadWorker.STATUS_QUEUED -> DownloadStatus.QUEUED
            MediaDownloadWorker.STATUS_DOWNLOADING -> DownloadStatus.DOWNLOADING
            MediaDownloadWorker.STATUS_PROCESSING -> DownloadStatus.PROCESSING
            MediaDownloadWorker.STATUS_PAUSED -> DownloadStatus.PAUSED
            MediaDownloadWorker.STATUS_COMPLETED -> DownloadStatus.COMPLETED
            MediaDownloadWorker.STATUS_FAILED -> DownloadStatus.FAILED
            else -> DownloadStatus.QUEUED
        }
        return DownloadProgress(
            downloadId = entity.id,
            title = entity.title,
            sourceUrl = entity.sourceUrl,
            category = resolveCategory(entity),
            resolutionOrCodec = entity.resolution,
            totalBytes = entity.sizeBytes,
            downloadedBytes = entity.downloadedBytes,
            progress = entity.progress / 100f,
            status = status,
            speedLabel = entity.speedLabel,
            errorMessage = entity.errorMessage,
            outputFilePath = entity.localFilePath,
            platform = entity.platform
        )
    }

    private fun entityToLibraryItem(entity: DownloadItemEntity, isAvailable: Boolean): LibraryItem {
        return LibraryItem(
            id = entity.id,
            title = entity.title,
            category = resolveCategory(entity),
            resolutionOrCodec = entity.resolution,
            sizeLabel = "${String.format(Locale.US, "%.1f", entity.sizeBytes / 1048576.0)} MB",
            sizeBytes = entity.sizeBytes,
            filePath = entity.localFilePath ?: "",
            createdAtMillis = entity.createdAtMillis,
            sourceUrl = entity.sourceUrl,
            isBatchItem = entity.batchId != null,
            platform = entity.platform,
            durationSeconds = entity.durationSeconds,
            subtitlePath = entity.subtitlePath,
            thumbnailPath = entity.thumbnailPath,
            isFileAvailable = isAvailable
        )
    }

    private fun resolveCategory(entity: DownloadItemEntity): MediaCategory {
        val rawCat = entity.category.trim().uppercase(Locale.US)
        val ext = entity.format.trim().lowercase(Locale.US)
        val fileExt = entity.localFilePath
            ?.substringAfterLast('.', "")
            ?.lowercase(Locale.US)
            .orEmpty()
        return when {
            rawCat == "MUSIC" || rawCat == "AUDIO" ||
                ext in AUDIO_EXTENSIONS || fileExt in AUDIO_EXTENSIONS -> MediaCategory.AUDIO
            rawCat == "BATCH" -> MediaCategory.BATCH
            rawCat == "OTHER" || rawCat == "OTHERS" ||
                ext in setOf("zip", "rar", "7z", "apk", "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt") ||
                fileExt in setOf("zip", "rar", "7z", "apk", "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt") -> MediaCategory.OTHER
            else -> MediaCategory.VIDEO
        }
    }

    private companion object {
        const val BROWSER_DOWNLOAD_ENGINE_PREFIX = "BROWSER_DOWNLOAD_MANAGER:"
        const val BROWSER_DOWNLOAD_ID_PREFIX = "browser-download-manager-"
        val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "weba")
    }

    private fun entityToBatchSummary(entity: BulkBatchEntity): BulkBatchSummary {
        val resolvedQuality = BulkQualityOption.entries.firstOrNull {
            it.tag.equals(entity.quality, ignoreCase = true) ||
                it.label.equals(entity.quality, ignoreCase = true)
        } ?: BulkQualityOption.BEST
        return BulkBatchSummary(
            id = entity.id,
            folderName = entity.folderName,
            quality = resolvedQuality,
            totalLinks = entity.totalLinks,
            downloadedCount = entity.downloadedCount,
            skippedDuplicateCount = entity.skippedDuplicateCount,
            failedCount = entity.failedCount,
            createdAtMillis = entity.createdAtMillis
        )
    }
}
