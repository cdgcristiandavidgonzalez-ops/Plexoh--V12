package com.cdgapp.plexoh.data.cast

import android.content.Context
import androidx.annotation.MainThread
import com.cdgapp.plexoh.data.playback.LocalStreamHeaderProxy
import com.cdgapp.plexoh.domain.contracts.ScreencastProvider
import com.cdgapp.plexoh.domain.model.ScreencastDevice
import com.cdgapp.plexoh.domain.model.ScreencastState
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadOptions
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

@Singleton
class GoogleDlnaScreencastProvider @Inject constructor(
    @ApplicationContext private val context: Context
) : ScreencastProvider {

    override val isScreencastEnabled: Boolean = true

    private val _castState = MutableStateFlow<ScreencastState>(ScreencastState.Idle)
    override val castState: StateFlow<ScreencastState> = _castState.asStateFlow()

    private val _discoveredDlnaDevices = MutableStateFlow<List<ScreencastDevice>>(emptyList())
    override val discoveredDlnaDevices: StateFlow<List<ScreencastDevice>> =
        _discoveredDlnaDevices.asStateFlow()
    private val dlnaDevices = MutableStateFlow<List<DlnaDevice>>(emptyList())

    private val dlnaTransport = DlnaTransportController(context)
    @Volatile private var castContext: CastContext? = null
    @Volatile private var castListenerRegistered = false
    @Volatile private var pendingCast: PendingCast? = null
    @Volatile private var castLocalServer: LanMediaServer? = null
    @Volatile private var dlnaLocalServer: LanMediaServer? = null
    @Volatile private var castHeaderProxy: LocalStreamHeaderProxy? = null
    @Volatile private var dlnaHeaderProxy: LocalStreamHeaderProxy? = null
    @Volatile private var activeDlnaDevice: DlnaDevice? = null
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val sessionListener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarting(session: CastSession) = Unit

        override fun onSessionStarted(session: CastSession, sessionId: String) {
            val name = session.castDevice?.friendlyName ?: "Chromecast"
            _castState.value = ScreencastState.Connected(name)
            mainScope.launch { loadPendingCast(session) }
        }

        override fun onSessionStartFailed(session: CastSession, error: Int) {
            _castState.value = ScreencastState.Error("No se pudo iniciar la sesión Chromecast (código $error)")
        }

        override fun onSessionEnding(session: CastSession) = Unit

        override fun onSessionEnded(session: CastSession, error: Int) {
            pendingCast = null
            castLocalServer?.close()
            castLocalServer = null
            castHeaderProxy?.close()
            castHeaderProxy = null
            _castState.value = activeDlnaDevice?.let {
                ScreencastState.Connected(it.device.name)
            } ?: ScreencastState.Idle
        }

        override fun onSessionResuming(session: CastSession, sessionId: String) = Unit

        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) {
            val name = session.castDevice?.friendlyName ?: "Chromecast"
            _castState.value = ScreencastState.Connected(name)
            mainScope.launch { loadPendingCast(session) }
        }

        override fun onSessionResumeFailed(session: CastSession, error: Int) {
            _castState.value = ScreencastState.Error("No se pudo reanudar Chromecast (código $error)")
        }

        override fun onSessionSuspended(session: CastSession, reason: Int) = Unit
    }

    override suspend fun startDiscovery(): Result<Unit> = withContext(Dispatchers.IO) {
        _castState.value = ScreencastState.Discovering
        var castError: Exception? = null
        val cast = try {
            withContext(Dispatchers.Main) {
                (castContext ?: CastContext.getSharedInstance(context)).also {
                    castContext = it
                    registerCastListener(it)
                }
            }
        } catch (error: Exception) {
            castError = error
            null
        }
        try {
            val devices = DlnaDeviceDiscovery.discover(context)
            dlnaDevices.value = devices
            _discoveredDlnaDevices.value = devices.map { it.device }
            val castSession = if (cast != null) {
                withContext(Dispatchers.Main) { cast.sessionManager.currentCastSession }
            } else {
                null
            }
            if (castSession?.isConnected == true) {
                _castState.value = ScreencastState.Connected(
                    castSession.castDevice?.friendlyName ?: "Chromecast"
                )
            } else if (activeDlnaDevice != null) {
                _castState.value = ScreencastState.Connected(
                    activeDlnaDevice?.device?.name ?: "Smart TV"
                )
            } else if (castError != null && devices.isEmpty()) {
                _castState.value = ScreencastState.Error(
                    castError?.message ?: "No fue posible buscar dispositivos de transmisión"
                )
                return@withContext Result.failure(
                    castError ?: IllegalStateException("Cast framework no disponible")
                )
            } else {
                _castState.value = ScreencastState.Idle
            }
            Result.success(Unit)
        } catch (error: Exception) {
            val message = error.message ?: "No fue posible buscar dispositivos de transmisión"
            _castState.value = ScreencastState.Error(message)
            Result.failure(error)
        }
    }

    override suspend fun stopDiscovery() {
        dlnaDevices.value = emptyList()
        _discoveredDlnaDevices.value = emptyList()
        if (_castState.value !is ScreencastState.Connected) {
            _castState.value = ScreencastState.Idle
        }
    }

    override suspend fun castMedia(
        streamUrl: String,
        title: String,
        mimeType: String,
        headers: Map<String, String>
    ): Result<Unit> =
        withContext(Dispatchers.IO) {
            try {
                val cast = withContext(Dispatchers.Main) {
                    (castContext ?: CastContext.getSharedInstance(context)).also {
                        castContext = it
                        registerCastListener(it)
                    }
                }
                castLocalServer?.close()
                castLocalServer = null
                castHeaderProxy?.close()
                castHeaderProxy = null
                val url = when {
                    streamUrl.startsWith("http://", true) || streamUrl.startsWith("https://", true) -> {
                        require(!(headers.isNotEmpty() && isDashStream(streamUrl, mimeType))) {
                            "Los streams DASH con cabeceras de sesión no se pueden adaptar para transmitir."
                        }
                        if (headers.isEmpty()) {
                            streamUrl
                        } else {
                            LocalStreamHeaderProxy.forLanCast(headers)
                                .also { castHeaderProxy = it }
                                .registerUrl(streamUrl, headers)
                        }
                    }
                    streamUrl.startsWith("file://", true) ||
                        streamUrl.startsWith("content://", true) ||
                        streamUrl.startsWith("/") -> {
                            LanMediaServer.start(context, streamUrl, mimeType)
                                .also { castLocalServer = it }
                                .url
                    }
                    else -> error("Chromecast requiere una URL HTTP(S) o un archivo local accesible")
                }
                pendingCast = PendingCast(url, title, mimeType)
                val session = withContext(Dispatchers.Main) {
                    cast.sessionManager.currentCastSession
                }
                if (session?.isConnected == true) {
                    withContext(Dispatchers.Main) { loadPendingCast(session) }
                } else {
                    _castState.value = activeDlnaDevice?.let {
                        ScreencastState.Connected(it.device.name)
                    } ?: ScreencastState.Discovering
                    Result.success(Unit)
                }
            } catch (error: Exception) {
                castLocalServer?.close()
                castLocalServer = null
                castHeaderProxy?.close()
                castHeaderProxy = null
                _castState.value = ScreencastState.Error(error.message ?: "No se pudo preparar el stream para Chromecast")
                Result.failure(error)
            }
        }

    override suspend fun castToDlnaDevice(
        deviceId: String,
        streamUrl: String,
        title: String,
        mimeType: String,
        headers: Map<String, String>
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val device = dlnaDevices.value.firstOrNull { it.device.id == deviceId }
                ?: DlnaDeviceDiscovery.discover(context).firstOrNull { it.device.id == deviceId }
                ?: error("El dispositivo DLNA ya no está disponible; vuelve a buscar")
            pendingCast = null
            castLocalServer?.close()
            castLocalServer = null
            castHeaderProxy?.close()
            castHeaderProxy = null
            withContext(Dispatchers.Main) {
                castContext?.sessionManager?.endCurrentSession(true)
            }
            dlnaLocalServer?.close()
            dlnaLocalServer = null
            dlnaHeaderProxy?.close()
            dlnaHeaderProxy = null
            val url = when {
                streamUrl.startsWith("http://", true) || streamUrl.startsWith("https://", true) -> {
                    require(!(headers.isNotEmpty() && isDashStream(streamUrl, mimeType))) {
                        "Los streams DASH con cabeceras de sesión no se pueden adaptar para transmitir."
                    }
                    if (headers.isEmpty()) {
                        streamUrl
                    } else {
                        LocalStreamHeaderProxy.forLanCast(headers)
                            .also { dlnaHeaderProxy = it }
                            .registerUrl(streamUrl, headers)
                    }
                }
                streamUrl.startsWith("file://", true) ||
                    streamUrl.startsWith("content://", true) ||
                    streamUrl.startsWith("/") -> {
                    LanMediaServer.start(context, streamUrl, mimeType)
                            .also { dlnaLocalServer = it }
                            .url
                }
                else -> error("DLNA requiere una URL HTTP(S) o un archivo local accesible")
            }
            dlnaTransport.play(device, url, title, mimeType)
            activeDlnaDevice = device
            _castState.value = ScreencastState.Connected(device.device.name)
            Result.success(Unit)
        } catch (error: Exception) {
            dlnaLocalServer?.close()
            dlnaLocalServer = null
            dlnaHeaderProxy?.close()
            dlnaHeaderProxy = null
            activeDlnaDevice = null
            _castState.value = ScreencastState.Error(error.message ?: "No se pudo transmitir por DLNA")
            Result.failure(error)
        }
    }

    override suspend fun disconnect() = withContext(Dispatchers.IO) {
        try {
            dlnaTransport.stop()
        } finally {
            activeDlnaDevice = null
            pendingCast = null
            castLocalServer?.close()
            castLocalServer = null
            dlnaLocalServer?.close()
            dlnaLocalServer = null
            castHeaderProxy?.close()
            castHeaderProxy = null
            dlnaHeaderProxy?.close()
            dlnaHeaderProxy = null
            withContext(Dispatchers.Main) {
                castContext?.sessionManager?.endCurrentSession(true)
            }
            _castState.value = ScreencastState.Idle
        }
    }

    override suspend fun cancelPendingCast() {
        if (pendingCast != null) {
            pendingCast = null
            castLocalServer?.close()
            castLocalServer = null
            castHeaderProxy?.close()
            castHeaderProxy = null
        }
    }

    @MainThread
    private fun registerCastListener(context: CastContext) {
        if (castListenerRegistered) return
        context.sessionManager.addSessionManagerListener(sessionListener, CastSession::class.java)
        castListenerRegistered = true
    }

    @MainThread
    private fun loadPendingCast(session: CastSession): Result<Unit> {
        val request = pendingCast ?: return Result.success(Unit)
        return try {
            val metadata = MediaMetadata(MediaMetadata.MEDIA_TYPE_MOVIE).apply {
                putString(MediaMetadata.KEY_TITLE, request.title)
            }
            val mediaInfo = MediaInfo.Builder(request.url)
                .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
                .setContentType(request.mimeType)
                .setMetadata(metadata)
                .build()
            val remoteClient = session.remoteMediaClient
                ?: error("Chromecast no tiene un canal de reproducción disponible")
            remoteClient.load(
                mediaInfo,
                MediaLoadOptions.Builder().setAutoplay(true).build()
            )
            pendingCast = null
            Result.success(Unit)
        } catch (error: Exception) {
            _castState.value = ScreencastState.Error(error.message ?: "Chromecast rechazó el stream")
            Result.failure(error)
        }
    }

    private data class PendingCast(
        val url: String,
        val title: String,
        val mimeType: String
    )

    private fun isDashStream(rawUrl: String, mimeType: String): Boolean =
        mimeType.contains("dash+xml", ignoreCase = true) ||
            rawUrl.substringBefore('?').substringBefore('#')
                .endsWith(".mpd", ignoreCase = true)
}
