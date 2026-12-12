package com.cdgapp.plexoh.ui.screens.library

import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.annotation.OptIn
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import com.cdgapp.plexoh.data.local.HeaderJsonCodec
import com.cdgapp.plexoh.data.local.WatchLaterDao
import com.cdgapp.plexoh.data.local.WatchLaterEntity
import com.cdgapp.plexoh.data.playback.MusicPlaybackController
import com.cdgapp.plexoh.data.playback.MusicPlaybackSourceKind
import com.cdgapp.plexoh.data.playback.VideoTrimProcessor
import com.cdgapp.plexoh.data.preferences.PlexohPreferences
import com.cdgapp.plexoh.domain.contracts.LibraryRepository
import com.cdgapp.plexoh.domain.model.BiometricLockMode
import com.cdgapp.plexoh.domain.model.DownloadProgress
import com.cdgapp.plexoh.domain.model.LibraryItem
import com.cdgapp.plexoh.domain.model.LibrarySortOrder
import com.cdgapp.plexoh.domain.model.MediaCategory
import com.cdgapp.plexoh.domain.model.MediaFormatOption
import com.cdgapp.plexoh.domain.model.MediaMetadata
import com.cdgapp.plexoh.domain.model.PlatformFilter
import com.cdgapp.plexoh.domain.model.StorageSyncResult
import com.cdgapp.plexoh.domain.model.ThumbnailRegenerationResult
import com.cdgapp.plexoh.domain.model.WatchLaterItem
import com.cdgapp.plexoh.domain.model.toPlaybackMediaMetadata
import com.cdgapp.plexoh.security.BiometricAuthHelper
import com.cdgapp.plexoh.ui.state.PlexohActivityCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import java.util.UUID
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class LibraryFilterTab(val label: String, val category: MediaCategory?) {
    ALL("Todo", null),
    DOWNLOADING("Descargando", null),
    VIDEO("Video", MediaCategory.VIDEO),
    MUSIC("Música", MediaCategory.AUDIO),
    IMAGES("Imágenes", null),
    BATCHES("Lotes", MediaCategory.BATCH),
    OTHER("Otros", MediaCategory.OTHER),
    WATCH_LATER("Ver Después", null)
}

object LibraryFilterHelpers {
    private val IMAGE_EXTENSIONS = setOf(".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp")
    private val AUDIO_EXTENSIONS = setOf(".mp3", ".m4a", ".aac", ".flac", ".wav", ".ogg", ".opus", ".weba")

    fun isImageItem(item: LibraryItem): Boolean {
        val codec = item.resolutionOrCodec.trim().uppercase()
        val path = item.filePath.trim().lowercase()
        return codec == "IMG" ||
            codec.startsWith("IMG ") ||
            IMAGE_EXTENSIONS.any { path.endsWith(it) }
    }

    fun isAudioItem(item: LibraryItem): Boolean {
        if (item.category == MediaCategory.AUDIO) return true
        if (isImageItem(item)) return false
        val path = item.filePath.trim().lowercase()
        val codec = item.resolutionOrCodec.trim().uppercase()
        return AUDIO_EXTENSIONS.any { path.endsWith(it) } ||
            codec.contains("MP3") ||
            codec.contains("FLAC") ||
            codec.contains("WAV") ||
            codec.contains("AAC") ||
            codec.contains("M4A") ||
            codec.contains("LOSSLESS") ||
            codec.contains("KBPS")
    }

    fun isVideoItem(item: LibraryItem): Boolean =
        !isAudioItem(item) && !isImageItem(item) &&
            (item.category == MediaCategory.VIDEO || item.category == MediaCategory.BATCH)
}

@HiltViewModel
class LibraryViewModel @OptIn(UnstableApi::class) @Inject constructor(
    private val libraryRepository: LibraryRepository,
    private val watchLaterDao: WatchLaterDao,
    private val preferences: PlexohPreferences,
    private val activityCoordinator: PlexohActivityCoordinator,
    private val biometricAuthHelper: BiometricAuthHelper,
    private val musicPlaybackController: MusicPlaybackController
) : ViewModel() {

    private val _selectedDownloadIds = MutableStateFlow<Set<String>>(emptySet())
    val selectedDownloadIds: StateFlow<Set<String>> = _selectedDownloadIds.asStateFlow()

    val activeDownloads: StateFlow<List<DownloadProgress>> = libraryRepository.activeDownloads
    val completedItems: StateFlow<List<LibraryItem>> = libraryRepository.completedItems

    val watchLaterItems: StateFlow<List<WatchLaterItem>> = watchLaterDao.observeAll()
        .map { entities ->
            entities.map { entity ->
                WatchLaterItem(
                    id = entity.id,
                    title = entity.title,
                    streamUrl = entity.streamUrl,
                    pageUrl = entity.pageUrl,
                    headers = HeaderJsonCodec.decode(entity.headersJson),
                    protocol = entity.protocol,
                    resolution = entity.resolution,
                    playlistName = entity.playlistName,
                    addedAtMillis = entity.addedAtMillis,
                    platform = entity.platform,
                    durationSeconds = entity.durationSeconds
                )
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val sortOrder: StateFlow<LibrarySortOrder> = preferences.state
        .map { it.librarySortOrder }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibrarySortOrder.RECENT)

    val biometricLockMode: StateFlow<BiometricLockMode> = preferences.state
        .map { it.biometricLockMode }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BiometricLockMode.OFF)

    val biometricUnlocked: StateFlow<Boolean> = activityCoordinator.biometricUnlocked

    private val _selectedTab = MutableStateFlow(LibraryFilterTab.ALL)
    val selectedTab: StateFlow<LibraryFilterTab> = _selectedTab.asStateFlow()

    private val _selectedPlatform = MutableStateFlow(PlatformFilter.ALL)
    val selectedPlatform: StateFlow<PlatformFilter> = _selectedPlatform.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _selectedItemIds = MutableStateFlow<Set<String>>(emptySet())
    val selectedItemIds: StateFlow<Set<String>> = _selectedItemIds.asStateFlow()

    private val _isSelectionMode = MutableStateFlow(false)
    val isSelectionMode: StateFlow<Boolean> = _isSelectionMode.asStateFlow()

    private val _libraryFeedback = MutableStateFlow<String?>(null)
    val libraryFeedback: StateFlow<String?> = _libraryFeedback.asStateFlow()

    private val _storageSyncResult = MutableStateFlow<StorageSyncResult?>(null)
    val storageSyncResult: StateFlow<StorageSyncResult?> = _storageSyncResult.asStateFlow()

    private val _isVerifyingStorage = MutableStateFlow(false)
    val isVerifyingStorage: StateFlow<Boolean> = _isVerifyingStorage.asStateFlow()

    private val _thumbnailRegenResult = MutableStateFlow<ThumbnailRegenerationResult?>(null)
    val thumbnailRegenResult: StateFlow<ThumbnailRegenerationResult?> = _thumbnailRegenResult.asStateFlow()

    private val _isRegeneratingThumbnails = MutableStateFlow(false)
    val isRegeneratingThumbnails: StateFlow<Boolean> = _isRegeneratingThumbnails.asStateFlow()

    fun selectTab(tab: LibraryFilterTab) {
        _selectedTab.value = tab
    }

    fun selectPlatform(platform: PlatformFilter) {
        _selectedPlatform.value = platform
    }

    fun setSortOrder(order: LibrarySortOrder) {
        preferences.setLibrarySortOrder(order)
    }

    fun onSearchQueryChange(query: String) {
        _searchQuery.value = query
    }

    fun setSelectionMode(enabled: Boolean) {
        _isSelectionMode.value = enabled
        if (!enabled) _selectedItemIds.value = emptySet()
    }

    fun toggleItemSelection(itemId: String) {
        _isSelectionMode.value = true
        _selectedItemIds.value = _selectedItemIds.value.toMutableSet().apply {
            if (!add(itemId)) remove(itemId)
        }
    }

    fun toggleSelectAll(itemIds: List<String>) {
        val visibleIds = itemIds.toSet()
        val selected = _selectedItemIds.value
        _selectedItemIds.value = if (visibleIds.isNotEmpty() && selected.containsAll(visibleIds)) {
            selected - visibleIds
        } else {
            selected + visibleIds
        }
        _isSelectionMode.value = _selectedItemIds.value.isNotEmpty()
    }

    fun clearLibraryFeedback() {
        _libraryFeedback.value = null
    }

    fun deleteSelectedItems() {
        val ids = _selectedItemIds.value.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            try {
                val count = libraryRepository.deleteCompletedItems(ids)
                _selectedItemIds.value = emptySet()
                _isSelectionMode.value = false
                _libraryFeedback.value = "Se eliminaron $count archivo(s) de la biblioteca."
            } catch (error: Exception) {
                _libraryFeedback.value = error.message ?: "No se pudieron eliminar los archivos seleccionados."
            }
        }
    }

    fun saveSelectedToPlaylist(playlistName: String) {
        val cleanName = playlistName.trim()
        val selected = completedItems.value.filter {
            it.id in _selectedItemIds.value && LibraryFilterHelpers.isVideoItem(it)
        }
        if (cleanName.isBlank() || selected.isEmpty()) return
        viewModelScope.launch {
            try {
                watchLaterDao.upsertAll(
                    selected.map { item ->
                        WatchLaterEntity(
                            id = UUID.randomUUID().toString(),
                            title = item.title,
                            streamUrl = item.filePath.ifBlank { item.sourceUrl },
                            pageUrl = "",
                            protocol = item.resolutionOrCodec,
                            resolution = item.resolutionOrCodec,
                            playlistName = cleanName,
                            platform = "LOCAL_LIBRARY",
                            durationSeconds = item.durationSeconds
                        )
                    }
                )
                _selectedItemIds.value = emptySet()
                _isSelectionMode.value = false
                _libraryFeedback.value = "${selected.size} video(s) agregados a «$cleanName»."
            } catch (error: Exception) {
                _libraryFeedback.value = error.message ?: "No se pudieron agregar los videos a la lista."
            }
        }
    }

    fun exportSelectedToUri(context: Context, uri: Uri, playlistName: String, asM3u8: Boolean) {
        val selected = completedItems.value.filter {
            it.id in _selectedItemIds.value && LibraryFilterHelpers.isVideoItem(it)
        }
        if (selected.isEmpty()) {
            _libraryFeedback.value = "Selecciona al menos un video para exportar."
            return
        }
        viewModelScope.launch {
            try {
                val safeName = playlistName
                    .replace("\r", " ")
                    .replace("\n", " ")
                    .trim()
                val content = buildString {
                    if (asM3u8) appendLine("#EXTM3U")
                    selected.forEach { item ->
                        val cleanTitle = item.title.replace("\r", " ").replace("\n", " ").trim()
                        val cleanPath = item.filePath.ifBlank { item.sourceUrl }
                            .replace("\r", "")
                            .replace("\n", "")
                            .trim()
                        if (asM3u8) {
                            appendLine("#EXTINF:${item.durationSeconds.takeIf { it > 0L } ?: -1},$cleanTitle")
                        }
                        appendLine(cleanPath)
                    }
                }
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val output = context.contentResolver.openOutputStream(uri)
                        ?: error("No se pudo abrir el destino de exportación")
                    output.bufferedWriter(Charsets.UTF_8).use { it.write(content) }
                }
                _selectedItemIds.value = emptySet()
                _isSelectionMode.value = false
                _libraryFeedback.value = "Lista «$safeName» exportada correctamente."
            } catch (error: Exception) {
                _libraryFeedback.value = error.message ?: "No se pudo exportar la lista."
            }
        }
    }

    fun pauseDownload(downloadId: String) {
        libraryRepository.pauseDownload(downloadId)
    }

    fun retryDownload(downloadId: String) {
        libraryRepository.retryDownload(downloadId)
    }

    fun retryWithAlternateEngine(downloadId: String) {
        libraryRepository.retryDownloadWithAlternateEngine(downloadId)
    }

    fun cancelDownload(downloadId: String) {
        libraryRepository.cancelDownload(downloadId)
    }

    fun toggleDownloadSelection(downloadId: String) {
        _selectedDownloadIds.update { current ->
            if (downloadId in current) current - downloadId else current + downloadId
        }
    }

    fun selectAllDownloads(downloadIds: Collection<String>) {
        _selectedDownloadIds.update { current ->
            if (downloadIds.isEmpty()) emptySet()
            else if (current.containsAll(downloadIds)) emptySet()
            else downloadIds.toSet()
        }
    }

    fun clearDownloadSelection() {
        _selectedDownloadIds.value = emptySet()
    }

    fun pauseSelectedDownloads(downloadIds: Collection<String>) {
        downloadIds.forEach(::pauseDownload)
    }

    fun resumeSelectedDownloads(downloadIds: Collection<String>) {
        downloadIds.forEach(::retryDownload)
    }

    fun cancelSelectedDownloads(downloadIds: Collection<String>) {
        downloadIds.forEach(::cancelDownload)
        clearDownloadSelection()
    }

    fun trimVideo(context: Context, item: LibraryItem, startTimeMs: Long, endTimeMs: Long) {
        viewModelScope.launch {
            try {
                val sourcePath = item.filePath.trim()
                require(sourcePath.isNotBlank()) { "No se encontró la ruta del video." }
                val sourceUri = Uri.parse(sourcePath).let { uri ->
                    if (uri.scheme.isNullOrBlank()) Uri.fromFile(File(sourcePath)) else uri
                }
                val outputRoot = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                    ?: context.filesDir
                val outputDirectory = File(outputRoot, "Plexoh/Recortes")
                val safeTitle = item.title.replace(Regex("""[\\/:*?"<>|]"""), "_").take(100)
                val output = File(outputDirectory, "${safeTitle}_${System.currentTimeMillis()}.mp4")
                val trimmed = VideoTrimProcessor.trim(
                    context = context.applicationContext,
                    sourceUri = sourceUri,
                    outputFile = output,
                    startTimeMs = startTimeMs,
                    endTimeMs = endTimeMs
                )
                libraryRepository.registerCompletedFile(
                    title = "${item.title} (recortado)",
                    filePath = trimmed.absolutePath,
                    sourceUrl = item.sourceUrl,
                    category = MediaCategory.VIDEO,
                    durationSeconds = ((endTimeMs - startTimeMs) / 1_000L).coerceAtLeast(1L)
                )
                _libraryFeedback.value = "Recorte guardado en la Biblioteca."
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _libraryFeedback.value = error.message ?: "No se pudo recortar el video."
            }
        }
    }

    fun verifyStorage(pruneMissing: Boolean = false) {
        if (_isVerifyingStorage.value) return
        viewModelScope.launch {
            _isVerifyingStorage.value = true
            try {
                _storageSyncResult.value = libraryRepository.verifyAndSyncLocalStorage(pruneMissing)
            } finally {
                _isVerifyingStorage.value = false
            }
        }
    }

    fun dismissStorageSyncResult() {
        _storageSyncResult.value = null
    }

    fun regenerateThumbnails(onlyMissingOrBlack: Boolean = true) {
        if (_isRegeneratingThumbnails.value) return
        viewModelScope.launch {
            _isRegeneratingThumbnails.value = true
            try {
                _thumbnailRegenResult.value = libraryRepository.regenerateThumbnails(onlyMissingOrBlack)
            } finally {
                _isRegeneratingThumbnails.value = false
            }
        }
    }

    fun dismissThumbnailRegenResult() {
        _thumbnailRegenResult.value = null
    }

    fun unlockWithBiometric(activity: FragmentActivity, onError: (String) -> Unit) {
        if (!biometricAuthHelper.isAuthenticationAvailable()) {
            activityCoordinator.setBiometricUnlocked(true)
            onError("Sin PIN/biometría configurada: acceso concedido")
            return
        }
        biometricAuthHelper.authenticate(
            activity = activity,
            title = "Biblioteca Plexoh",
            subtitle = "Confirma tu identidad para ver tus descargas",
            onSuccess = { activityCoordinator.setBiometricUnlocked(true) },
            onError = onError
        )
    }

    fun downloadWatchLaterItem(item: WatchLaterItem) {
        val isAudio = item.protocol.contains("MP3", true) ||
            item.protocol.contains("M4A", true) ||
            item.protocol.contains("AAC", true)
        val format = MediaFormatOption(
            id = "wl_${item.id}",
            label = item.resolution ?: item.protocol,
            extension = if (isAudio) "mp3" else "mp4",
            category = if (isAudio) MediaCategory.AUDIO else MediaCategory.VIDEO,
            resolution = item.resolution ?: item.protocol,
            estimatedSizeBytes = 0L,
            estimatedSizeLabel = "",
            requiresMuxing = true
        )
        libraryRepository.enqueueDownload(
            sourceUrl = item.streamUrl,
            title = item.title,
            format = format,
            isBatch = false,
            headers = item.headers
        )
    }

    fun deleteWatchLaterItem(id: String) {
        viewModelScope.launch {
            watchLaterDao.deleteById(id)
        }
    }

    @OptIn(UnstableApi::class)
    fun playWatchLaterMusicQueue(items: List<WatchLaterItem>, startIndex: Int = 0) {
        if (items.isEmpty()) return
        val tracks = items.map { item ->
            MediaMetadata(
                sourceUrl = item.pageUrl?.takeIf { it.isNotBlank() } ?: item.streamUrl,
                title = item.title,
                authorOrSite = item.playlistName.ifBlank { item.platform },
                durationSeconds = item.durationSeconds
            )
        }
        val safeIndex = startIndex.coerceIn(0, tracks.lastIndex)
        musicPlaybackController.playQueue(tracks, safeIndex)
        activityCoordinator.requestOpenFullMusicPlayer()
    }

    @OptIn(UnstableApi::class)
    fun playLocalAudioItems(
        items: List<LibraryItem>,
        startIndex: Int = 0,
        headers: Map<String, String> = emptyMap()
    ) {
        if (items.isEmpty()) return
        val tracks = items.map { it.toPlaybackMediaMetadata(headers) }
        val safeIndex = startIndex.coerceIn(0, tracks.lastIndex)
        val sourceKind = if (tracks[safeIndex].isLocalFile) {
            MusicPlaybackSourceKind.LOCAL_LIBRARY
        } else {
            MusicPlaybackSourceKind.ONLINE_STREAM
        }
        musicPlaybackController.playDirectQueue(
            tracks = tracks,
            index = safeIndex,
            startPositionMillis = 0L,
            sourceKind = sourceKind
        )
        activityCoordinator.requestOpenFullMusicPlayer()
    }

    fun openWatchLaterInYouTubeHub(items: List<WatchLaterItem>, startIndex: Int = 0) {
        if (items.isEmpty()) return
        activityCoordinator.requestOpenYouTubeHub(items, startIndex)
        activityCoordinator.requestNavigateToRoute("shorts")
    }
}
