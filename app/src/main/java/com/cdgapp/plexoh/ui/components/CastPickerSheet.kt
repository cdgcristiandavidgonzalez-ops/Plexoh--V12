package com.cdgapp.plexoh.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.content.Context
import android.os.Bundle
import android.view.ContextThemeWrapper
import androidx.mediarouter.app.MediaRouteButton
import androidx.mediarouter.app.MediaRouteChooserDialog
import androidx.mediarouter.app.MediaRouteChooserDialogFragment
import androidx.mediarouter.app.MediaRouteControllerDialog
import androidx.mediarouter.app.MediaRouteControllerDialogFragment
import androidx.mediarouter.app.MediaRouteDialogFactory
import com.cdgapp.plexoh.R
import com.cdgapp.plexoh.domain.contracts.ScreencastProvider
import com.cdgapp.plexoh.domain.model.ScreencastDevice
import com.cdgapp.plexoh.domain.model.ScreencastState
import com.cdgapp.plexoh.domain.model.CastProtocolPreference
import com.google.android.gms.cast.framework.CastButtonFactory
import kotlinx.coroutines.launch

@Composable
fun CastPickerSheet(
    streamUrl: String,
    title: String,
    mimeType: String,
    headers: Map<String, String>,
    protocolPreference: CastProtocolPreference = CastProtocolPreference.ASK_ALWAYS,
    provider: ScreencastProvider,
    onError: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var requestError by remember(streamUrl) { mutableStateOf<String?>(null) }
    val devices by provider.discoveredDlnaDevices.collectAsStateWithLifecycle()
    val castState by provider.castState.collectAsStateWithLifecycle()
    val reportError: (String) -> Unit = { message ->
        requestError = message
        onError(message)
    }

    LaunchedEffect(streamUrl, title, headers) {
        requestError = null
        if (headers.isNotEmpty()) {
            reportError("Este stream requiere cabeceras privadas y no se puede enviar a una TV de forma segura.")
            return@LaunchedEffect
        }
        provider.startDiscovery().onFailure { error ->
            reportError(error.message ?: "No se pudieron buscar dispositivos de transmisión")
        }
        if (streamUrl.isNotBlank()) {
            provider.castMedia(streamUrl, title).onFailure { error ->
                reportError(error.message ?: "No se pudo preparar el stream para Chromecast")
            }
        }
    }

    fun closePicker() {
        scope.launch {
            provider.cancelPendingCast()
            provider.stopDiscovery()
            onDismiss()
        }
    }

    AlertDialog(
        onDismissRequest = ::closePicker,
        title = { Text("Transmitir a TV") },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Elige un Chromecast o una Smart TV DLNA conectada a la misma red.",
                    style = MaterialTheme.typography.bodyMedium
                )
                if (protocolPreference == CastProtocolPreference.DLNA) {
                    DlnaDeviceList(
                        devices = devices,
                        castState = castState,
                        streamUrl = streamUrl,
                        title = title,
                        mimeType = mimeType,
                        headers = headers,
                        provider = provider,
                        onError = reportError,
                        onDismiss = onDismiss
                    )
                }
                AndroidView(
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    factory = { viewContext ->
                        val themedContext = ContextThemeWrapper(
                            viewContext,
                            R.style.Theme_Plexoh_MediaRouteOpaque
                        )
                        MediaRouteButton(themedContext).apply {
                            contentDescription = "Buscar Chromecast"
                            CastButtonFactory.setUpMediaRouteButton(themedContext, this)
                            setDialogFactory(PlexohMediaRouteDialogFactory())
                            isEnabled = headers.isEmpty()
                        }
                    }
                )
                if (streamUrl.isBlank()) {
                    Text(
                        text = "Selecciona un video en la Biblioteca, el Sniffer o YouTube Hub para iniciar la reproducción en una TV.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                if (protocolPreference != CastProtocolPreference.DLNA) {
                    DlnaDeviceList(
                        devices = devices,
                        castState = castState,
                        streamUrl = streamUrl,
                        title = title,
                        mimeType = mimeType,
                        headers = headers,
                        provider = provider,
                        onError = reportError,
                        onDismiss = onDismiss
                    )
                }
                (castState as? ScreencastState.Error)?.let { error ->
                    Text(error.message, color = MaterialTheme.colorScheme.error)
                }
                requestError?.let { error ->
                    Text(error, color = MaterialTheme.colorScheme.error)
                }
                (castState as? ScreencastState.Connected)?.let { connected ->
                    Text(
                        text = "Transmitiendo a ${connected.deviceName}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                try {
                                    provider.disconnect()
                                } catch (error: Exception) {
                                    reportError(error.message ?: "No se pudo detener la transmisión")
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Desconectar")
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
            }
        },
        confirmButton = {
            TextButton(onClick = ::closePicker) {
                Text("Cerrar")
            }
        }
    )
}

@Composable
private fun DlnaDeviceList(
    devices: List<ScreencastDevice>,
    castState: ScreencastState,
    streamUrl: String,
    title: String,
    mimeType: String,
    headers: Map<String, String>,
    provider: ScreencastProvider,
    onError: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Smart TVs (DLNA)", style = MaterialTheme.typography.titleSmall)
        if (castState is ScreencastState.Discovering && devices.isEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                Spacer(modifier = Modifier.size(8.dp))
                Text("Buscando dispositivos…")
            }
        } else if (devices.isEmpty()) {
            Text(
                text = "No se encontraron televisores DLNA.",
                style = MaterialTheme.typography.bodySmall
            )
        } else {
            devices.forEach { device ->
                DlnaDeviceButton(
                    device = device,
                    enabled = headers.isEmpty() && streamUrl.isNotBlank(),
                    onClick = {
                        scope.launch {
                            provider.castToDlnaDevice(
                                deviceId = device.id,
                                streamUrl = streamUrl,
                                title = title,
                                mimeType = mimeType
                            ).fold(
                                onSuccess = { onDismiss() },
                                onFailure = { error ->
                                    onError(error.message ?: "No se pudo transmitir a ${device.name}")
                                }
                            )
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun DlnaDeviceButton(
    device: ScreencastDevice,
    enabled: Boolean,
    onClick: () -> Unit
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth()
    ) {
        Icon(Icons.Rounded.Cast, contentDescription = null)
        Spacer(modifier = Modifier.size(8.dp))
        Text(device.name, modifier = Modifier.weight(1f))
    }
}

class PlexohMediaRouteDialogFactory : MediaRouteDialogFactory() {
    override fun onCreateChooserDialogFragment(): MediaRouteChooserDialogFragment =
        PlexohMediaRouteChooserDialogFragment()

    override fun onCreateControllerDialogFragment(): MediaRouteControllerDialogFragment =
        PlexohMediaRouteControllerDialogFragment()
}

class PlexohMediaRouteChooserDialogFragment : MediaRouteChooserDialogFragment() {
    override fun onCreateChooserDialog(
        context: Context,
        savedInstanceState: Bundle?
    ): MediaRouteChooserDialog {
        val opaqueContext = ContextThemeWrapper(context, R.style.Theme_Plexoh_MediaRouteOpaque)
        return MediaRouteChooserDialog(opaqueContext)
    }
}

class PlexohMediaRouteControllerDialogFragment : MediaRouteControllerDialogFragment() {
    override fun onCreateControllerDialog(
        context: Context,
        savedInstanceState: Bundle?
    ): MediaRouteControllerDialog {
        val opaqueContext = ContextThemeWrapper(context, R.style.Theme_Plexoh_MediaRouteOpaque)
        return MediaRouteControllerDialog(opaqueContext)
    }
}
