package com.cdgapp.plexoh.data.engines.ytdlp

import android.content.Context
import com.cdgapp.plexoh.data.diagnostics.DiagnosticLogger
import com.cdgapp.plexoh.data.preferences.PlexohPreferences
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Singleton
class YtDlpEngineInitializer @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferences: PlexohPreferences
) {
    private val initMutex = Mutex()
    private val backgroundUpdateScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val updateCheckScheduled = AtomicBoolean(false)

    @Volatile
    private var initialized = false

    private val _versionName = MutableStateFlow<String?>(null)
    val versionName: StateFlow<String?> = _versionName.asStateFlow()

    suspend fun ensureInitialized(triggerBackgroundUpdate: Boolean = true): String? {
        if (!initialized) {
            initMutex.withLock {
                if (!initialized) {
                    withContext(Dispatchers.IO) {
                        YoutubeDL.getInstance().init(context)
                        FFmpeg.getInstance().init(context)
                        initialized = true
                        _versionName.value = YoutubeDL.getInstance().versionName(context)
                    }
                }
            }
        }
        if (triggerBackgroundUpdate) {
            scheduleBackgroundUpdateCheckIfNeeded()
        }
        return _versionName.value
    }

    fun resolveUpdateChannel(): YoutubeDL.UpdateChannel =
        if (preferences.state.value.ytdlpChannel.equals("NIGHTLY", ignoreCase = true)) {
            YoutubeDL.UpdateChannel.NIGHTLY
        } else {
            YoutubeDL.UpdateChannel.STABLE
        }

    suspend fun updateNow(): Pair<YoutubeDL.UpdateStatus?, String> = withContext(Dispatchers.IO) {
        ensureInitialized(triggerBackgroundUpdate = false)
        val channel = resolveUpdateChannel()
        val status = try {
            YoutubeDL.getInstance().updateYoutubeDL(context, channel)
        } finally {
            preferences.recordUpdateCheckTimestamp(System.currentTimeMillis())
        }
        val newVer = YoutubeDL.getInstance().versionName(context)
            ?: if (channel == YoutubeDL.UpdateChannel.NIGHTLY) "NIGHTLY" else "STABLE"
        _versionName.value = newVer
        status to newVer
    }

    private fun scheduleBackgroundUpdateCheckIfNeeded() {
        val now = System.currentTimeMillis()
        if (now - preferences.state.value.lastUpdateCheckMillis < UPDATE_CHECK_INTERVAL_MILLIS) return
        if (!updateCheckScheduled.compareAndSet(false, true)) return
        backgroundUpdateScope.launch {
            try {
                val status = YoutubeDL.getInstance().updateYoutubeDL(context, resolveUpdateChannel())
                val newVer = YoutubeDL.getInstance().versionName(context)
                if (!newVer.isNullOrBlank()) {
                    _versionName.value = newVer
                }
                if (status == YoutubeDL.UpdateStatus.DONE) {
                    DiagnosticLogger.record("yt-dlp", "Actualizado en segundo plano a ${newVer ?: "última versión"}")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                DiagnosticLogger.record("yt-dlp", "Actualización en segundo plano omitida", err)
            } finally {
                preferences.recordUpdateCheckTimestamp(System.currentTimeMillis())
                updateCheckScheduled.set(false)
            }
        }
    }

    companion object {
        private const val UPDATE_CHECK_INTERVAL_MILLIS = 24 * 60 * 60 * 1000L
    }
}
