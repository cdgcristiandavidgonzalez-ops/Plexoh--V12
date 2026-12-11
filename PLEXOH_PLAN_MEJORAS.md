# Plan Maestro de Auditoría, Correcciones y Mejoras — Plexoh

> **Estado:** Documento técnico y plan de implementación aprobado como guía paso a paso (previo a modificaciones de código).  
> **Alcance:** Auditoría de `com.cdgapp.plexoh` + análisis de `plexoh_diagnostico_d06128a5.txt` (excluyendo errores `AUTH_REQUIRED` / `LOGIN_REQUIRED` gestionados por cookies).

---

## Parte I — Diagnóstico Técnico de Errores del Log

### 1. `YoutubeDLException: failed to update youtube-dl` (`FileNotFoundException` a GitHub API)
* **Archivos afectados:**
  * `app/src/main/java/com/cdgapp/plexoh/data/engines/ytdlp/YoutubeDLMediaEngine.kt` (`ensureInitialized`, líneas `72–90`)
  * `app/src/main/java/com/cdgapp/plexoh/data/engines/newpipe/NewPipeMediaEngine.kt` (`ensureYtDlpInitialized`, líneas `203–211`)
* **Causa raíz:**
  1. `YoutubeDLMediaEngine.ensureInitialized()` mantiene el lock `initMutex.withLock` y ejecuta de forma **síncrona** `YoutubeDL.getInstance().updateYoutubeDL(context, resolveUpdateChannel())` (línea `82`) antes de liberar la inicialización para `extractMetadata()` o `downloadMedia()`.
  2. El actualizador interno consulta `https://api.github.com/repos/yt-dlp/yt-dlp/releases/latest`; ante rate-limit, timeout, redirección o corte de red lanza `FileNotFoundException`, bloqueando el arranque del motor.
  3. `preferences.recordUpdateCheckTimestamp(now)` (línea `83`) solo se invoca dentro de `.onSuccess`, por lo que un fallo de GitHub hace que la app vuelva a bloquear la inicialización en la sesión siguiente (a diferencia de `updateEngine()` en líneas `104–108`, que sí usa `finally`).
  4. `NewPipeMediaEngine` inicializa `YoutubeDL` de manera independiente sin compartir estado con `YoutubeDLMediaEngine`.

### 2. `VideoPlayer/Media3: ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED` (`UnrecognizedInputFormatException`)
* **Archivos afectados:**
  * `app/src/main/java/com/cdgapp/plexoh/ui/components/PlexohVideoPlayerPanel.kt` (líneas `132–154`, `258`)
  * `app/src/main/java/com/cdgapp/plexoh/ui/components/MediaPlayerDialog.kt` (`AudioOnlyMedia3Panel` líneas `703–708`, `resolvePlayableUri` líneas `1114–1128`)
* **Causa raíz:**
  1. `ExoPlayer` usa `DefaultMediaSourceFactory(dataSourceFactory)` construyendo cada `MediaItem` únicamente con `.setUri(resolveUri(it)).setMediaId(it.id)`, **sin especificar `.setMimeType(...)`** (a diferencia de `YouTubeHubPlaybackManager.kt:440–449`).
  2. Cuando se reproducen streams remotos (desde Sniffer, Ver Después o cuando `resolvePlayableUri` cae en `item.sourceUrl`), las URLs sin extensión `.m3u8` / `.mpd` (p. ej. HLS/DASH dinámicos con tokens o URLs expiradas que devuelven HTML `200 OK`) hacen que `DefaultMediaSourceFactory` seleccione `ProgressiveMediaPeriod` (`BundledExtractorsAdapter`).
  3. El extractor progresivo solo reconoce cabeceras binarias (MP4/MKV/WEBM/TS) y falla con `UnrecognizedInputFormatException` (`dataType=1`) al recibir texto (`#EXTM3U`, `<MPD>` o HTML), forzando un fallback tardío a LibVLC.

### 3. `NewPipe/yt-dlp: No video stream found` en Shorts y `Requested format is not available` / `HTTP Error 403`
* **Archivos afectados:**
  * `app/src/main/java/com/cdgapp/plexoh/data/engines/newpipe/NewPipeMediaEngine.kt` (líneas `822–834`, `962–980`, `1182`, `1207–1224`)
  * `app/src/main/java/com/cdgapp/plexoh/data/engines/ytdlp/YoutubeDLMediaEngine.kt` (líneas `531–536`, `586–705`, `1442–1507`, `1566–1595`)
* **Causa raíz en Shorts (`No video stream found`):**
  1. Cuando NewPipe falla o solo devuelve `<= 360p`, `resolveShortPlaybackViaYtDlp` ejecuta `executeYtDlpJsonRequest` con `--ignore-no-formats-error` (`1214`) y sin rotación de `player_client`.
  2. Si `yt-dlp` termina con código `0` pero sin formatos útiles (bloqueo del cliente web/cookies o exigencia de PO Token/SABR), el bloque `try/catch` (`973–979`) **no reintenta sin cookies** ni prueba otro cliente porque no hubo excepción; `mergedVariants` queda vacío y la línea `1182` lanza `IllegalStateException("No video stream found")`.
* **Causa raíz en descargas (`Requested format is not available` / `HTTP Error 403`):**
  1. `YtDlpDownloadPolicy.videoFormatSelector()` (`1566–1585`) y `videoFormatSort()` (`1587–1595`) exigen `vcodec^=avc1` + `ba[ext=m4a]` cuando `preferAvc = true`, tanto en descarga combinada (`pairedMergedFile` en `586–626`) como en descarga estándar (`630`). En Shorts/videos recientes, YouTube restringe H.264 o exige clientes específicos (`android_vr`, `tv`, `ios`, `web_safari`), disparando `Requested format is not available`.
  2. El bloque de reintentos (`682–705`) únicamente repite `runDownload(useCookies = false)` con **el mismo `-f` / `-S` y sin cambiar `player_client`**, y `applyPlatformOptions` (`1447, 1495`) omite cabeceras y clientes alternativos para YouTube, derivando en `HTTP Error 403: Forbidden` cuando caducan firmas o hay desajuste cliente/cookies.

---

## Parte II — Mejoras Incluidas en el Diseño Objetivo

1. **Estabilidad total de arranque, reproducción y descargas:**
   * Inicialización instantánea de `yt-dlp` / `FFmpeg` sin bloqueo de red; auto-actualización asíncrona con backoff.
   * Detección proactiva de MIME (`HLS` / `DASH` / `MP4` / rechazo de HTML expirado) antes de inicializar Media3.
   * Estrategia multi-cliente y relajación inteligente de códecs (`avc1` → `vp9/av1` → `best`) en YouTube Shorts y descargas dobladas.
2. **Fluidez estilo QuickTube + Cascada + Ajustes unificados:**
   * `DefaultLoadControl` afinado para inicio en milisegundos y `backBuffer` para retrocesos instantáneos.
   * Pre-carga anticipada con `DefaultPreloadManager` de Media3 para `N+1` / `N+2` en Shorts y primeros ítems del feed.
   * Extracción en cascada: **NewPipe nativo → WebView Sniffer JS puente con cookies activas (`.m3u8` / `.mpd`) → `yt-dlp` último recurso**.
   * Carga masiva ultrarrápida de playlists/canales usando `--flat-playlist --dump-json`.
   * Unificación de los ajustes duplicados de YouTube Hub y Shorts en un único panel coherente y un único Store de verdad.
3. **Segundo plano continuo, Mini-reproductor persistente y Modo Audio Inteligente:**
   * Navegar atrás desde YouTube Hub transiciona sin cortes al mini-reproductor persistente visible en toda la app mientras `backgroundPlayback` esté activo (y respeta la pausa real solo cuando corresponde).
   * Reproductor interno de audio de Biblioteca conectado al servicio persistente `PlexohPlaybackService` / `MusicPlaybackController`, manteniendo reproducción continua, notificación multimedia y `MusicMiniPlayerBar` al salir o navegar.
   * Botón **"Auriculares" (Modo Audio)** en YouTube Hub que aparece **exclusivamente cuando el video es música** (clasificación por categoría, tags, canal oficial `- Topic` / `VEVO` y heurísticas de título), transfiriendo la pista al reproductor de audio de fondo en el segundo exacto.
4. **PiP global desactivado por defecto:**
   * `pictureInPicture` (YouTube Hub) y una nueva preferencia global `enableGlobalPictureInPicture` (Ajustes generales) iniciarán en `false`, controlando `MainActivity.onUserLeaveHint()` y `PlexohActivityCoordinator.showVideoPlayer()`.
5. **Deduplicación inteligente de enlaces:**
   * Limpieza profunda de parámetros de tracking (`cnvx`, `pp`, `ab_channel`, `si`, `utm_*`, etc.), resolución de enlaces compartidos cortos (`/share/r/`, `/share/v/`) y generación de `canonicalMediaKey` (`yt:<id>`, `ig:<shortcode>`, `tt:<id>`, `fb:<id>`) para bloquear análisis y encolados duplicados contra Cola y Biblioteca.
6. **Detección de fotogramas negros y regeneración de miniaturas:**
   * Muestreo multi-punto en `MediaDownloadWorker` (15% / 25% / fallback) con validación de luminancia para nunca guardar cuadros negros.
   * Botón **"Regenerar miniaturas"** junto a **"Verificar disco"** en `LibraryScreen` para limpiar caché de miniaturas negras/huérfanas y reconstruirlas en segundo plano desde los archivos locales.
7. **Rediseño integral de "Plexoh Music Hub":**
   * Hub unificado de alta calidad visual (Descubrir/Buscar + Biblioteca de Audio Local + Cola y Playlists), portada prominente, badge dinámico **Lossless / Hi-Res / Codec**, controles completos (`Aleatorio`, `-10s`, `Anterior`, `Play/Pausa`, `Siguiente`, `+10s`, `Repetir`, `Velocidad`, `Temporizador`), Ecualizador multibanda + BassBoost (`PlexohAudioEffectsManager`) integrado directamente, y descarga directa en **FLAC / WAV / MP3** con carátula y metadatos embebidos.

---

## Parte III — Plan Detallado de Implementación por Fases

### Fase 1: Estabilidad de Motores y Corrección de Errores del Log

* **Paso 1.1 — Inicialización no bloqueante de `yt-dlp`**
  * *Archivos:* `YoutubeDLMediaEngine.kt`, `NewPipeMediaEngine.kt`, `PlexohPreferences.kt`
  * *Cambios:*
    1. En `YoutubeDLMediaEngine.ensureInitialized()`, ejecutar solo `YoutubeDL.getInstance().init(context)` y `FFmpeg.getInstance().init(context)` dentro del `initMutex`.
    2. Mover la comprobación de actualización (`updateYoutubeDL`) a una corrutina asíncrona en `CoroutineScope(SupervisorJob() + Dispatchers.IO)` fuera de `initMutex`, garantizando `preferences.recordUpdateCheckTimestamp(now)` dentro de `finally` para evitar reintentos repetidos ante fallos de red/GitHub.
    3. Unificar/coordinar el estado de inicialización de `YoutubeDL` entre `NewPipeMediaEngine` y `YoutubeDLMediaEngine`.
* **Paso 1.2 — Resolución de MIME y prevención de `ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED`**
  * *Archivos:* `PlexohVideoPlayerPanel.kt`, `MediaPlayerDialog.kt`, `SmartPlayerStrategy.kt`, nuevo helper `MediaMimeResolver.kt` en `data/playback/`
  * *Cambios:*
    1. Implementar `MediaMimeResolver` para inferir el MIME correcto (`APPLICATION_M3U8`, `APPLICATION_MPD`, `VIDEO_MP4`, `AUDIO_MP4`, etc.) a partir de extensión, metadatos guardados o consulta ligera `HEAD` (`Content-Type`) en URLs remotas sin extensión.
    2. Detectar respuestas `text/html` o HTTP 4xx/403 antes de entregar el `MediaItem` a `ExoPlayer`, mostrando error accionable o re-extrayendo URL en lugar de lanzar `UnrecognizedInputFormatException`.
    3. Aplicar `.setMimeType(...)` en los `MediaItem.Builder` de `PlexohVideoPlayerPanel.kt` y `AudioOnlyMedia3Panel`.
    4. En `resolvePlayableUri` (`MediaPlayerDialog.kt`), evitar caer silenciosamente a `sourceUrl` expirado si el ítem corresponde a un archivo local eliminado sin marcarlo.
* **Paso 1.3 — Resiliencia de extracción en Shorts y descargas YouTube**
  * *Archivos:* `NewPipeMediaEngine.kt`, `YoutubeDLMediaEngine.kt`
  * *Cambios:*
    1. En `NewPipeMediaEngine.resolveShortPlaybackViaYtDlp`: detectar cuando el JSON devuelto viene sin `formats` válidos (aunque exitCode == 0) y ejecutar una cascada de intentos: con cookies -> sin cookies -> rotando `--extractor-args "youtube:player_client=android_vr,tv,web_safari,ios"`.
    2. En `YoutubeDLMediaEngine`:
       * En `YtDlpDownloadPolicy`, separar selector estricto (`preferAvc = true`) de selector fallback flexible (`bv*[height<=?X]+ba/bv*+ba/b`).
       * Ante `Requested format is not available` o `HTTP Error 403` en YouTube, reintentar rotando `player_client` y relajando restricción `vcodec^=avc1` (tanto en `pairedMergedFile` como en `finalFile`) antes de fallar.
       * Verificar que `--js-runtimes quickjs:...` esté presente de manera consistente en metadatos y descargas.

---

### Fase 2: Fluidez Estilo QuickTube, Extracción en Cascada y Ajustes Unificados

* **Paso 2.1 — Tuning de `LoadControl` y flujo optimizado en `YouTubeHubPlaybackManager`**
  * *Archivos:* `YouTubeHubPlaybackManager.kt`
  * *Cambios:*
    1. Ajustar `DefaultLoadControl` para arranque rápido (`bufferForPlaybackMs = 350..450`, `bufferForPlaybackAfterRebufferMs = 1000`, `minBufferMs = 8000`, `maxBufferMs = 25000`, `backBufferDurationMs = 15000`, `retainBackBufferFromKeyframe = true`).
    2. Priorizar streams muxed/HLS listos para reproducción instantánea en Shorts cuando estén disponibles en calidad HD, reservando `MergingMediaSource` para resoluciones superiores o cambio de pista doblada, evitando latencia doble de apertura.
* **Paso 2.2 — Pre-carga inteligente con `DefaultPreloadManager`**
  * *Archivos:* `YouTubeHubPlaybackManager.kt`, `ShortsViewModel.kt`, `ShortsScreen.kt`
  * *Cambios:*
    1. Integrar `DefaultPreloadManager` (Media3) respaldado por `PlexohMediaCache` en `YouTubeHubPlaybackManager` para preparar fuentes de `currentPage + 1` y `currentPage + 2` en Shorts y los 2 primeros videos visibles del feed de Videos.
    2. Cancelar/liberar prioridades fuera de ventana al hacer scroll rápido para no saturar red ni RAM.
* **Paso 2.3 — Arquitectura de Extracción en Cascada + Playlists rápidas**
  * *Archivos:* `NewPipeMediaEngine.kt`, `RealStreamSnifferEngine.kt` (o nuevo puente `YouTubeWebSnifferBridge.kt`), `YoutubeDLMediaEngine.kt`, `BulkDownloadViewModel.kt`
  * *Cambios:*
    1. Estructurar la resolución de streams en cascada ordenada:
       * **Nivel 1:** `NewPipe` nativo (máxima velocidad).
       * **Nivel 2:** Puente WebView/JS Sniffer silencioso aprovechando cookies activas para capturar `.m3u8` / `.mpd` cuando NewPipe falle o quede limitado a `360p`.
       * **Nivel 3:** `yt-dlp` como último respaldo de extracción y enriquecimiento multi-audio.
    2. Añadir soporte de listado rápido `--flat-playlist --dump-json` para importar playlists y canales completos sin bloquear por extracción individual previa.
* **Paso 2.4 — Unificación de Ajustes Duplicados en YouTube Hub y Shorts**
  * *Archivos:* `ShortsScreen.kt`, `ShortsViewModel.kt`, `YouTubeHubSettingsStore.kt`, `PlexohPreferences.kt`, `SettingsScreen.kt`
  * *Cambios:*
    1. Eliminar la duplicidad de flags (`useSponsorBlock`, `showHubCategoryChips`, `directDownload1080p`) entre `PlexohPreferences` y `YouTubeHubSettingsStore`, manteniendo `YouTubeHubSettingsStore` como única fuente de verdad del Hub.
    2. Reemplazar el overlay flotante estrecho de `320.dp` por un `ModalBottomSheet` / diálogo estructurado por secciones (**Reproducción**, **Controles visibles**, **Idioma y Calidad**, **Interfaz y Sugerencias**), manteniendo un único flujo de apertura sincronizado desde el menú superior y el Drawer (sin controles redundantes encimados).

---

### Fase 3: Segundo Plano Continuo, PiP Off por Defecto y Botón "Auriculares" (Solo Música)

* **Paso 3.1 — Desactivar Picture-in-Picture (PiP) Global por Defecto**
  * *Archivos:* `YouTubeHubSettingsStore.kt`, `PlexohPreferences.kt`, `SettingsScreen.kt`, `SettingsViewModel.kt`, `PlexohActivityCoordinator.kt`, `MainActivity.kt`, `ShortsScreen.kt`
  * *Cambios:*
    1. Cambiar `YouTubeHubSettings.pictureInPicture` a `false` por defecto.
    2. Agregar `enableGlobalPictureInPicture: Boolean = false` en `PlexohPreferences` y un `Switch` dedicado en `SettingsScreen.kt` ("Ventana flotante automática (PiP)").
    3. Actualizar `PlexohActivityCoordinator.showVideoPlayer()` y `MainActivity.onUserLeaveHint()` para activar `canEnterPipOnLeave` únicamente cuando el usuario haya habilitado el ajuste global (o el del Hub en contexto Hub).
* **Paso 3.2 — Continuidad de Reproducción y Mini-Reproductor Persistente Global**
  * *Archivos:* `ShortsScreen.kt`, `ShortsViewModel.kt`, `YouTubeHubPlaybackManager.kt`, `PlexohNavigation.kt`, `MediaPlayerDialog.kt`, `MusicPlaybackController.kt`, `PlexohPlaybackService.kt`
  * *Cambios:*
    1. **YouTube Hub al volver atrás y cambiar de pestaña:**
       * Garantizar que al cerrar la vista expandida (`selectedVideo = null`) o navegar fuera de YouTube Hub con `backgroundPlayback` activo (y al minimizar al mini-reproductor), el reproductor continúe sin cortes.
       * Exponer un `YouTubeHubMiniBar` global (en `PlexohNavigation.kt` junto a la barra de navegación, coordinado con `MusicMiniPlayerBar` vía `PlaybackCoordinationBus`) para controlar, expandir o cerrar el video desde cualquier pantalla de la app.
    2. **Reproductor interno de Audio de Biblioteca en segundo plano:**
       * Extender `MusicPlaybackController` + `PlexohPlaybackService` para aceptar `LibraryItem` de audio local (`file://` / `content://` + cabeceras opcionales cuando sea stream) además de pistas de búsqueda online, reportando métricas reales (`audioCodec`, `sampleRateHz`, `bitrate`, `Lossless`).
       * Hacer que abrir un audio desde Biblioteca inicie reproducción en `MusicPlaybackController`, permitiendo pulsar Atrás o cambiar de pantalla mientras sigue sonando en el mini-reproductor persistente y en la notificación del sistema.
* **Paso 3.3 — Botón Inteligente "Auriculares" (Modo Audio en Segundo Plano) Solo para Música**
  * *Archivos:* `NewPipeMediaEngine.kt`, `ShortsViewModel.kt`, `ShortsScreen.kt`, `MusicPlaybackController.kt`
  * *Cambios:*
    1. Añadir `isMusicContent: Boolean` y señales musicales en `ShortPlaybackSources` / `ShortVideoItem`, calculado combinando:
       * Metadatos de NewPipe (`StreamInfo.category == "Music"`, `tags` musicales, canales `- Topic`, `VEVO`, `Official Artist`).
       * Heurísticas de respaldo (patrón `Artista - Título`, palabras clave oficiales/audio/lyric, duración estándar musical y exclusión de Shorts/podcasts largos/tutoriales).
    2. Renderizar el botón **"Auriculares" (`Icons.Rounded.Headphones`)** en los controles de `VideoPlaybackContent` (`ShortsScreen.kt`) **solo cuando `isMusicContent == true`**.
    3. Al pulsarlo: pausar/limpiar el reproductor de video, construir la pista para `MusicPlaybackController` usando directamente el stream de audio de mayor calidad ya resuelto (`audioUrl` + `positionMillis`), iniciar reproducción continua en segundo plano con `PlexohPlaybackService` y mostrar el mini-reproductor de audio sin cortes.

---

### Fase 4: Deduplicación Inteligente y Regeneración de Miniaturas Negras

* **Paso 4.1 — Normalización Canónica y Deduplicación Pre-análisis**
  * *Archivos:* `SocialUrlNormalizer.kt`, `Daos.kt`, `CaptureQueueRepository.kt`, `RoomLibraryRepository.kt`, `HomeViewModel.kt`, `ShareCaptureActivity.kt`, `BulkDownloadViewModel.kt`
  * *Cambios:*
    1. Ampliar `SocialUrlNormalizer`:
       * Añadir a `TRACKING_QUERY_PARAMS` parámetros faltantes (`cnvx`, `pp`, `ab_channel`, `t`, `feature`, etc.).
       * Implementar `extractCanonicalMediaKey(url): String?` unificando variantes (`youtu.be/ID`, `youtube.com/watch?v=ID`, `youtube.com/shorts/ID`, `music.youtube.com/watch?v=ID`, `m.youtube.com` → `yt:ID`; Instagram `/reel/`, `/p/`, `/tv/` → `ig:SHORTCODE`; TikTok → `tt:ID`; Facebook `/reel/`, `/videos/`, `/watch?v=` → `fb:ID`) y resolución rápida de redirecciones en enlaces cortos `/share/r/`, `/share/v/` cuando aplique.
    2. Añadir columna o índice auxiliar / consulta canónica en Room (`DownloadDao` y `CapturedLinkDao`) o verificación combinada por URL normalizada + `canonicalMediaKey`.
    3. En `HomeViewModel.analyzeUrl`, `CaptureQueueRepository.enqueue` y `BulkDownloadViewModel`: consultar Cola activa y Biblioteca antes de ejecutar `extractMetadata()`, avisando al usuario si el contenido ya está descargado o en cola y evitando trabajo de red duplicado.
* **Paso 4.2 — Detección de Fotogramas Negros y Regeneración en Biblioteca**
  * *Archivos:* `MediaDownloadWorker.kt`, `Daos.kt`, `RoomLibraryRepository.kt`, `LibraryViewModel.kt`, `LibraryScreen.kt`
  * *Cambios:*
    1. En `MediaDownloadWorker.extractMediaMetadata()`:
       * Evaluar múltiples timestamps candidatos en orden: `15%`, `25%`, `40%` de la duración (cuando `durationMs > 3000`), y fallback `1s` / `3s`.
       * Implementar `isFrameMostlyBlack(bitmap)` muestreando una cuadrícula ligera de píxeles para calcular luminancia media (p. ej. luma promedio `< 18` y varianza baja → fotograma negro); elegir el primer cuadro válido no negro.
    2. Crear método `regenerateThumbnails(onlyMissingOrBlack: Boolean)` en `RoomLibraryRepository` + `LibraryViewModel` que recorra elementos locales de video en Room, detecte miniaturas faltantes o visualmente negras (leyendo el JPEG en disco o regenerando todo bajo demanda), limpie los archivos obsoletos en `filesDir/thumbnails`, regenere las miniaturas válidas y actualice `thumbnailPath` en Room (invocando `imageLoader.diskCache`/`memoryCache` para refrescar Coil en UI).
    3. Añadir en `LibraryScreen.kt` (junto al botón `"Verificar disco"`) el botón **"Regenerar miniaturas"** con indicador de progreso y resumen en banner/snackbar.

---

### Fase 5: Rediseño Integral de "Plexoh Music Hub"

* **Paso 5.1 — Arquitectura Unificada del Reproductor Musical**
  * *Archivos:* `MusicPlaybackState.kt`, `MusicPlaybackController.kt`, `PlexohPlaybackService.kt`, `PlexohAudioEffectsManager.kt`
  * *Cambios:*
    1. Extender `MusicPlaybackState` para incluir fuente (`LOCAL_LIBRARY` vs `ONLINE_STREAM`), metadatos técnicos en vivo (`audioCodec`, `sampleRateHz`, `channels`, `bitrateBps`, bandera `isLossless`), y soportar descarga directa desde la pista en reproducción.
    2. Conectar las métricas de `Player.Listener` en `PlexohPlaybackService` / `MusicPlaybackController` hacia el estado observable.
* **Paso 5.2 — Nueva Interfaz de "Plexoh Music Hub" (Descubrir + Local + Reproductor Full + EQ)**
  * *Archivos:* `MusicHubSheet.kt`, `FullMusicPlayerSheet.kt`, `MediaPlayerDialog.kt`, `MusicMiniPlayerBar.kt`, `HomeScreen.kt`, `HomeViewModel.kt`, `LibraryScreen.kt`
  * *Cambios:*
    1. Rediseñar `MusicHubSheet` como un Hub musical moderno con navegación interna clara por pestañas:
       * **Explorar / Buscar:** Buscador ágil, géneros rápidos, historial, selección múltiple, botón de reproducción inmediata y descarga rápida (**FLAC / WAV / MP3**).
       * **Tu Música (Local):** Acceso directo a los audios ya descargados en Biblioteca Room con badge de formato (`FLAC`, `WAV`, `MP3`, `M4A`), reproducibles con un toque en el mismo motor persistente.
       * **En Reproducción / Cola:** Vista integrada o expansión fluida hacia el reproductor principal.
    2. Unificar el diseño de `FullMusicPlayerSheet` adoptando y elevando la estética premium de `AudioOnlyMedia3Panel`:
       * Fondo dinámico sutil basado en paleta cyan/oscura de Plexoh, carátula amplia de alta resolución, badge destacado **`LOSSLESS` / `HI-RES` / códec + kHz + kbps**.
       * Controles completos (`Aleatorio`, `-10s`, `Anterior`, botón central `Play/Pausa`, `Siguiente`, `+10s`, `Repetir`), barra de progreso interactiva fluida sin recomposiciones en el árbol padre, selector de velocidad, **Temporizador de sueño**, gestor visual de cola (subir, bajar, eliminar) y **Ecualizador multibanda + BassBoost** (`PlexohEqualizerPanel`) integrado con presets (`Normal`, `Rock`, `Pop`, `Jazz`, `Graves +`, etc.).
       * Botón directo de **Descarga en FLAC / WAV / MP3** desde la pista online activa con `--embed-metadata` y `--embed-thumbnail`.

---

## Parte IV — Orden de Ejecución Sugerido

1. **Fase 1** → Garantiza cero bloqueos de arranque, cero fallos de contenedor/formato en Media3 y extracción estable en Shorts/descargas.
2. **Fase 2** → Aporta velocidad estilo QuickTube, pre-carga y limpieza de ajustes duplicados.
3. **Fase 3** → Consolida la experiencia en segundo plano, apaga PiP por defecto y habilita el modo Auriculares para música.
4. **Fase 4** → Elimina duplicados reales y corrige las miniaturas negras en Biblioteca.
5. **Fase 5** → Entrega la experiencia final unificada de **Plexoh Music Hub**.
