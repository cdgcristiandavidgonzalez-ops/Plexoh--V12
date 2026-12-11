# Plexoh: arquitectura y estado de trabajo

Ultima actualizacion: 2026-12-11

Este documento conserva el mapa funcional de la aplicacion y el contexto de los
cambios trabajados. Para el historial tecnico mas antiguo, consultar
[README.md](../README.md).

## Modelo mental

```text
Compose UI -> ViewModels -> contratos de domain -> implementaciones data
                                    |
                                    +-> Room / DataStore / WorkManager
                                    +-> WebView / NewPipe / yt-dlp / Media3
                                    +-> Chromecast / DLNA
```

La app tiene un solo modulo Gradle (`:app`). Hilt conecta las implementaciones
reales a los contratos en `di/EngineModule.kt` y `di/DatabaseModule.kt`.

## Estructura de codigo

- `capture/`: recepcion de enlaces compartidos, portapapeles y cola de capturas.
- `data/`: implementaciones concretas: motores, Room, preferencias, descargas,
  Shield, Sniffer, cookies, reproduccion, cast y actualizaciones.
- `di/`: enlaces Hilt y proveedores.
- `domain/contracts/`: interfaces para extractor, biblioteca, procesamiento,
  captura de streams, Shield y cast.
- `domain/model/`: modelos de medios, descargas, preferencias y streams.
- `security/`: autenticacion biometrica.
- `ui/navigation/`: rutas y coordinacion global de pantallas y reproductores.
- `ui/screens/`: pantallas y ViewModels por funcion.
- `ui/components/`: reproductores, selectores de calidad, filtros y hojas.

## Funciones y conexiones

### Inicio y navegacion

`PlexohApplication` inicializa Hilt; `MainActivity` aloja Compose; `PlexohNavigation`
conecta Inicio, Navegador, Biblioteca, Sniffer, Shorts/YouTube Hub, Capturas,
Descargas masivas, Shield y Ajustes. `PlexohActivityCoordinator` comunica eventos
globales como abrir un reproductor, entrar en PiP o solicitar cast.

### Navegador, extraccion y descarga

```text
BrowserScreen / PlexohWebView
  -> BrowserViewModel
     -> StreamSnifferEngine: detecta streams de red
     -> MediaExtractorEngine: analiza URL y calidades
        -> CompositeMediaExtractorEngine
           -> NewPipeMediaEngine para YouTube
           -> YoutubeDLMediaEngine para redes y otras plataformas
     -> LibraryRepository: encola la opcion elegida
```

Las cookies de WebView se exportan mediante `PlexohCookieManager`; la extraccion
social tambien recibe el User-Agent de WebView. El listener de descargas nativo
de WebView envia enlaces de archivo a Android `DownloadManager`, separado de la
cola de yt-dlp.

### Cola y Biblioteca

`RoomLibraryRepository` guarda las descargas en Room y programa
`MediaDownloadWorker` con WorkManager. El worker llama al motor, actualiza el
estado y la Biblioteca observa esos cambios mediante flows de los DAO. Las
descargas por lotes reutilizan el repositorio y el worker.

### Sniffer y Shield

`RealStreamSnifferEngine` agrupa solicitudes de medios y manifiestos y produce
opciones de descarga. Browser y Sniffer comparten preferencias de filtros;
actualmente se contemplan formatos de audio MP3, FLAC y WAV. `RealShieldFilterProvider`
y `RuleMatcher` aplican reglas y bloqueos al navegador WebView.

### Capturas

Los enlaces compartidos o capturados por servicio/portapapeles llegan a
`CaptureQueueRepository`. La cola analiza enlaces, presenta errores y permite
programar descargas a traves de la misma biblioteca y worker.

### YouTube Hub y reproduccion

NewPipe resuelve fuentes, variantes y pistas. Shorts/YouTube Hub gestiona
seleccion, reproduccion, audio, subtitulos y guardados. Media3 reproduce audio;
LibVLC cubre video y algunos fallbacks. `PlexohActivityCoordinator` coordina
reproductor global, PiP y estado de reproduccion.

### Cast

`ScreencastProvider` se enlaza a `GoogleDlnaScreencastProvider`. Las fuentes se
pueden iniciar desde la vista previa del Navegador, Sniffer, Shorts/YouTube Hub o
Biblioteca; el boton general de Inicio solo abre el selector de dispositivos si
no hay un medio seleccionado.

- URLs publicas HTTP(S) se envian directamente al receptor.
- Archivos locales se exponen temporalmente con `LanMediaServer`.
- Streams HTTP(S) con cabeceras usan `LocalStreamHeaderProxy`, accesible en la
  red local mediante una ruta aleatoria con token. Las credenciales se envian al
  origen, no como cabeceras del receptor; las cookies/autorizacion se restringen
  al origen principal. Las referencias de playlists HLS se reescriben para que
  la TV solicite tambien los segmentos al proxy.
- DASH que requiere cabeceras de sesion aun no se puede adaptar. DRM y paginas
  web sin una URL de media directa no se pueden transmitir como un stream comun.
- El telefono y el Chromecast/TV deben tener conectividad en la misma red local.

## Cambios trabajados en este checkout

Los cambios funcionales descritos abajo estan en `HEAD` y en la rama remota
`fix/sniffer-range-normalizer-callsite`, commit `191870c` (`correcciones recientes`).
Los cambios para publicar una Release en cada push de codigo a `main`, junto con
esta guia y su actualizacion en `README.md`, estan pendientes en el worktree.

### Navegador y descargas sociales

- Iniciar la extraccion social al navegar y evitar perderla cuando WebView
  notifica la misma URL.
- Mostrar calidades detectadas y encolar la opcion social seleccionada.
- Conectar User-Agent/Referer de WebView a la extraccion y conservarlos para la
  descarga; las cookies siguen usando el archivo temporal de yt-dlp.
- Incorporar el `DownloadListener` de WebView para descargas de archivos.
- Reconocer Stories de Instagram en la normalizacion de URLs.

Archivos clave: `ui/screens/browser/BrowserViewModel.kt`,
`ui/screens/browser/BrowserScreen.kt`, `ui/screens/browser/PlexohWebView.kt`,
`data/engines/CompositeMediaExtractorEngine.kt`,
`data/engines/ytdlp/YoutubeDLMediaEngine.kt`,
`data/url/SocialUrlNormalizer.kt`.

### Filtros de audio

- Anadir deteccion de FLAC/WAV y filtro de formatos de audio configurable.
- Persistir la preferencia y exponer el filtro en Navegador, Sniffer y Ajustes.
- Anadir pruebas de normalizacion social y deteccion de streams de audio.

Archivos clave: `data/sniffer/RealStreamSnifferEngine.kt`,
`data/preferences/PlexohPreferences.kt`,
`ui/screens/sniffer/SnifferViewModel.kt`,
`ui/screens/settings/SettingsViewModel.kt`.

### Cast

- Pasar MIME type y cabeceras desde el origen al proveedor para Chromecast/DLNA.
- Aceptar streams con cabeceras y servirlos mediante proxy LAN temporal con
  token; reescribir playlists HLS y cerrar los proxies al cancelar/desconectar.
- En Shorts, preferir una variante con audio integrado si la variante activa es
  solo video; propagar las cabeceras de esa fuente.
- Aclarar en el selector que el cast se inicia desde el reproductor del contenido.
- Documentar el limite actual de DASH con cabeceras.
- Anadir una prueba de loopback para forwarding de cabeceras y reescritura HLS.

Archivos clave: `domain/contracts/ScreencastProvider.kt`,
`ui/components/CastPickerSheet.kt`,
`data/cast/GoogleDlnaScreencastProvider.kt`,
`data/playback/LocalStreamHeaderProxy.kt`,
`ui/screens/shorts/ShortsScreen.kt`,
`app/src/test/java/com/cdgapp/plexoh/data/playback/LocalStreamHeaderProxyTest.kt`.

### Publicacion y actualizacion de la app

- `Android CI` compila Debug y deja APK como artefacto para pruebas, pero esa APK
  no es una actualizacion detectable por la app.
- `Publish Android release` ahora esta configurado para ejecutarse en cada push
  de codigo a `main` (ignora cambios solo de Markdown/docs), generar una version
  creciente, firmar APK por ABI y publicarlas en GitHub Releases.
- `GitHubAppUpdateManager` consulta la Release mas reciente y abre el instalador
  Android; no instala APK silenciosamente. La firma de Release debe coincidir
  con la instalada.

## Validacion y trabajo pendiente

- `git diff --check` paso despues de los cambios.
- No se compilo localmente ni se ejecutaron pruebas, de acuerdo con la
  instruccion de no compilar en el equipo. La prueba nueva del proxy esta escrita,
  pero aun no ejecutada.
- El run `48851529354` de `Android CI` se lanzo manualmente sobre `main` en
  `2c53a0c` y fallo porque `RealStreamSnifferEngine` llamaba a
  `stripTransientRangeParams`, que no existe. La rama de trabajo ya reemplaza esa
  llamada por `stripTrackingAndRangeParams`, definido en la misma clase
  (`191870c`); el PR #4 sigue abierto y su ejecucion de CI fue cancelada, asi que
  hace falta una nueva validacion despues de actualizar/integrar el PR.
- La automatizacion de nuevas Releases solo comenzara cuando estos cambios de
  workflow se integren en `main`; necesita los cuatro secretos de firma
  `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` y `KEY_PASSWORD`.
- La funcionalidad requiere validacion real en Chromecast y DLNA: archivo local,
  MP4 publico, HLS publico y stream con cabeceras; probar tambien una fuente
  YouTube con variante muxed y una sin variante muxed.
- Probar en dispositivo las descargas WebView, extraccion Facebook/Instagram
  con y sin sesion, selector de calidades y filtros MP3/FLAC/WAV.
- Un fallo de autenticacion, restriccion de audiencia, DRM o rate limit de la
  plataforma no se puede resolver solo con cambios de UI.
