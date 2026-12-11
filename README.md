# Plexoh

Aplicacion Android para navegar, detectar y descargar contenido multimedia, y
administrar una biblioteca local.

## Funcionalidades

- Navegador integrado con filtros Shield y captura de enlaces compartidos.
- Extraccion de metadatos y medios con yt-dlp y NewPipeExtractor.
- Descargas en segundo plano con WorkManager y persistencia local con Room.
- Deteccion de flujos multimedia, incluyendo manifiestos HLS y DASH.
- Reproduccion de audio con Media3 y video con LibVLC.
- Biblioteca, descargas por lotes, copias de seguridad y gestion de cookies.
- Proyeccion a TV mediante Chromecast y dispositivos DLNA/UPnP.
- Actualizacion guiada de APK publicadas en GitHub Releases.

La implementacion de cast puede requerir validacion adicional en dispositivos
fisicos. El proveedor activo es `GoogleDlnaScreencastProvider`; no hay
descubrimiento ni reproduccion simulada en el proveedor Stub.
Los streams HTTP(S) con cabeceras se sirven mediante un proxy temporal con token
en la red local; HLS reescribe sus segmentos y el proxy se cierra al cancelar o
desconectar. El telefono y el receptor deben estar en la misma red. DASH que
requiere cabeceras de sesion aun no se puede adaptar para cast.

## Estructura

```text
app/src/main/java/com/cdgapp/plexoh/
  capture/       Captura de enlaces y servicio de captura
  data/          Room, preferencias, motores, descargas y reproduccion
  di/            Modulos de inyeccion Hilt
  domain/        Modelos y contratos
  security/      Autenticacion biometrica
  ui/            Navegacion, pantallas y componentes Compose
app/src/test/    Pruebas unitarias JVM/Robolectric
```

La app tiene un unico modulo Gradle (`:app`). Los repositorios y motores reales
se conectan en `di/EngineModule.kt`. `GoogleDlnaScreencastProvider` implementa
Chromecast y DLNA; `StubShieldFilterProvider` se usa como dependencia de pruebas.
Los stubs antiguos no conectados se han retirado.
El mapa funcional y el estado reciente de cambios se conservan en
[docs/ARQUITECTURA_Y_ESTADO.md](docs/ARQUITECTURA_Y_ESTADO.md).

## Requisitos

- JDK 21.
- Android SDK con API 35.

Firebase no esta integrado actualmente. No se requiere `google-services.json`
ni un plugin Google Services para compilar el proyecto.

`local.properties` lo genera Android Studio para cada equipo y no debe
versionarse.

## Compilar y probar

```bash
./gradlew testDebugUnitTest
./gradlew assembleDebug
./gradlew lintDebug detekt ktlintCheck
```

La APK Debug se genera en `app/build/outputs/apk/debug/`. El proyecto empaqueta
las variantes `arm64-v8a` y `armeabi-v7a`, sin APK universal. El tamano medido
ronda 108 MB; las principales contribuciones son LibVLC, FFmpeg/Python de yt-dlp
y sus dependencias nativas. Reducirlo de forma sustancial requeriria retirar o
sustituir alguno de esos motores.

`lintDebug` tiene hallazgos pendientes. Detekt y ktlint estan configurados para
no fallar el build cuando detectan problemas; una ejecucion exitosa no implica
que esos analisis esten limpios.

## Actualizaciones y distribucion

Dependabot revisa semanalmente las dependencias Gradle y GitHub Actions y abre
pull requests. El workflow de CI ejecuta pruebas y compila Debug en esos PRs.
Los cambios Gradle de tipo patch/minor se integran automáticamente si CI pasa;
los cambios mayores y de GitHub Actions quedan para revisión. Cada push con
cambios de codigo a `main` ejecuta el workflow de release: compila APK Release
firmadas, incrementa la version y las publica en GitHub Releases. Los cambios
solo de Markdown/documentacion no publican una Release. La compilacion ocurre
en CI; no requiere compilar en el equipo de desarrollo.

El workflow `Android CI` conserva una APK Debug como artefacto de CI para
pruebas; esa APK no se publica como actualizacion de la app. El actualizador de
Plexoh consulta GitHub Releases y ofrece instalar la Release mas reciente; Android
siempre pide confirmacion antes de instalar. `Publish Android release` tambien
se puede ejecutar manualmente.

Para publicar APK firmadas, configura los secretos `KEYSTORE_BASE64`,
`KEYSTORE_PASSWORD`, `KEY_ALIAS` y `KEY_PASSWORD` en GitHub Actions. Deben
corresponder al mismo certificado usado para firmar las instalaciones
existentes; de lo contrario Android rechazara la actualizacion.
Configura tambien `DEPENDABOT_AUTOMERGE_TOKEN` como token de GitHub con permisos
de lectura/escritura para contenidos y pull requests. Se usa solo para integrar
actualizaciones Gradle patch/minor despues de que CI pase y para que el merge
dispare el workflow de publicacion.

Plexoh comprueba releases en segundo plano con la frecuencia configurada y
también desde Ajustes. Si hay una versión más reciente, descarga la APK
correspondiente a la arquitectura del dispositivo y abre el instalador de
Android. La instalación requiere autorización para instalar desde esta fuente
y confirmación del usuario; Android no permite instalaciones silenciosas desde
GitHub en una app normal.

NewPipeExtractor, FFmpeg, LibVLC y Media3 forman parte de la APK y solo se
actualizan publicando otra APK. yt-dlp y las listas Shield se pueden actualizar
en tiempo de ejecución. La firma de cada APK nueva debe coincidir con la de la
instalación actual.

## Versiones principales

Las versiones se centralizan en `gradle/libs.versions.toml`. El proyecto usa
Kotlin, Jetpack Compose, Hilt, Room, DataStore, WorkManager, Media3, LibVLC,
yt-dlp-android/FFmpeg, NewPipeExtractor, OkHttp y Coil.

---

## Analisis tecnico, diagnostico de errores y correcciones aplicadas

### 1. Analisis de arquitectura y fricciones detectadas

- **Arquitectura base Android Studio**: proyecto nativo Kotlin + Jetpack Compose
  (Material 3) con Gradle Kotlin DSL (`AGP 8.7.2`, `Kotlin 2.0.21`, `KSP 2.0.21-1.0.27`,
  `compileSdk = 35`, `targetSdk = 35`, `minSdk = 24`), inyeccion de dependencias con
  Hilt (`2.52`), persistencia en Room (`2.6.1`) y descargas en segundo plano con
  WorkManager (`2.10.0`).
- **Motores de extraccion y descarga**: `CompositeMediaExtractorEngine` enruta
  entre `NewPipeMediaEngine` (YouTube/Shorts) y `YoutubeDLMediaEngine`
  (`youtubedl-android 0.18.1` + `FFmpeg` + binarios nativos `libpython.so`,
  `libffmpeg.so`, `libqjs.so` y `libaria2c.so`).
- **Fricciones detectadas en el codigo original**:
  1. `SmartPlayerStrategy` y la preferencia `preferences.videoPlayerEngine` estaban
     desconectadas de `PlexohVideoPlayerOverlay` (`MediaPlayerDialog.kt`).
  2. `YoutubeDLMediaEngine.executeMetadataRequest` usaba `YoutubeDL.getInstance().execute(...)`
     (bloqueante y no cancelable cuando vencia `withTimeoutOrNull`), a diferencia
     de `executeDownloadRequest` que usa `ProcessBuilder` cancelable.
  3. `ActiveDownloadCard` (`LibraryComponents.kt`) esperaba el prefijo `"AUTH_REQUIRED:"`
     para mostrar el boton **"Iniciar sesion"**, pero `wrapActionableErrorIfNeeded`
     en `YoutubeDLMediaEngine` no emitia ese prefijo.

### 2. Analisis de los errores del log

1. **Instagram restringido o sesion requerida (`DfDUHx4OCHV`, `DfhUYx4vbED`)**
   - *Error*: `ERROR: [Instagram] ...: This content isn't available to everyone: It can't be seen by certain audiences`
     envuelto en `YoutubeDLMediaEngine.wrapActionableErrorIfNeeded`.
   - *Causa raiz*:
     - `PlexohCookieManager.createTemporaryYtDlpCookiesFile` requiere `sessionid` o
       `ds_user_id` en el `CookieManager` del WebView o en `imported_cookies.txt`; si
       no existen, `yt-dlp` consulta sin sesion y Instagram bloquea contenido
       restringido por audiencia/edad/login.
     - `PlexohWebView` no llamaba a `CookieManager.getInstance().flush()` tras
       `onPageFinished` ni al desmontarse (`onDispose`), retrasando la
       persistencia de cookies recien iniciadas.
     - `applyPlatformOptions` descartaba el `User-Agent` del WebView y forzaba
       `DESKTOP_USER_AGENT` incluso cuando habia cookies de sesion movil de Meta.
     - La ausencia del prefijo `"AUTH_REQUIRED:"` impedia que `ActiveDownloadCard`
       mostrara el boton directo **"Iniciar sesion"** y `CaptureQueueScreen` no
       mostraba el detalle de `analysisError`.

2. **Timeouts en cadena al analizar metadatos de Instagram (`De-rCaaxgTE`, `DgOUcdJPxN0`, `DgsukcquZF2`, `DfQuPLVhbDL`, `DgtKkFsgo8W`, `DdRoyx9tufE`, `DgB4S2sBoNr`, `DgnwwzSuGvW`, `Dgq_55TC3-I`)**
   - *Error*: `Unable to download webpage: timed out (caused by TransportError('timed out'))`
     en `YoutubeDLMediaEngine.executeMetadataRequest` dentro de `CaptureQueueRepository.launchLinkAnalysis`.
   - *Causa raiz*:
     - Rafagas de enlaces sociales con `META_EXTRACTION_COOLDOWN_MS = 1_200L`
       disparaban *rate-limiting* / *tarpitting* de Instagram.
     - `--force-ipv4` y `--socket-timeout 15` con multiples reintentos superaban
       el `withTimeoutOrNull(25_000L)` de `CaptureQueueRepository` (y `12_000L` en
       `MediaDownloadWorker`).
     - Al expirar `withTimeoutOrNull`, `YoutubeDL.getInstance().execute(req)` no
       mataba el subproceso Python/yt-dlp subyacente, dejando procesos huerfanos
       compitiendo por red y memoria.

3. **Crash del decodificador hardware Exynos VP9 en Media3 (`OMX.Exynos.vp9.dec`)**
   - *Error*: `ERROR_CODE_DECODING_FAILED` -> `MediaCodecVideoDecoderException: Decoder failed: OMX.Exynos.vp9.dec`
     -> `IllegalStateException` en `MediaCodec.native_dequeueOutputBuffer` para
     videos `1080x1920` en `video/x-vnd.on2.vp9` (`PlexohVideoPlayerPanel.kt`).
   - *Causa raiz*:
     - `DefaultTrackSelector.setPreferredVideoMimeType("video/avc")` no sirve si
       el archivo descargado solo tiene una pista VP9; `setEnableDecoderFallback(true)`
       tampoco actua porque `OMX.Exynos.vp9.dec` inicializa correctamente y falla
       despues al decodificar frames; tampoco existe dependencia `media3-decoder-vp9`.
     - `PlexohVideoPlayerOverlay` ignoraba `SmartPlayerStrategy` y
       `preferences.videoPlayerEngine`, arrancando siempre Media3 primero y
       perdiendo el estado de fallback al cerrar el reproductor o cambiar de video,
       ademas de reiniciar en `00:00` al pasar a LibVLC.
     - `YtDlpDownloadPolicy.videoFormatSelector` no filtraba por `[vcodec^=avc1]`
       cuando `preferAvcCompatibility = true`, permitiendo descargar Shorts 1080x1920
       en VP9.

### 3. Correcciones aplicadas

- **`app/src/main/java/com/cdgapp/plexoh/ui/screens/browser/PlexohWebView.kt`**
  - Se anadio `CookieManager.getInstance().flush()` en `onPageFinished` y en
    `DisposableEffect.onDispose` (cuando `!isIncognito`) para persistir al instante
    las cookies de inicio de sesion.
- **`app/src/main/java/com/cdgapp/plexoh/data/engines/ytdlp/YoutubeDLMediaEngine.kt`, `YtDlpEngineInitializer.kt` y `SettingsScreen.kt`**
  - Se anadio el prefijo `"AUTH_REQUIRED: "` en `wrapActionableErrorIfNeeded` para
    habilitar el boton **"Iniciar sesion"** en Biblioteca y limpiar reintentos
    inutiles sin cookies ante errores explicitos de autenticacion en Instagram.
  - Se reemplazo `YoutubeDL.getInstance().execute(req)` en `executeMetadataRequest`
    por ejecucion cancelable mediante `ProcessBuilder` + `suspendCancellableCoroutine`
    (`executeCancellableMetadataCommand`) con `destroyProcess(process)` en
    cancelacion/timeout para evitar procesos Python huerfanos.
  - En `applyPlatformOptions`: se conserva el `User-Agent` capturado del WebView
    en redes Meta cuando existen cookies autenticadas; se retiro `--force-ipv4`
    forzado; y se ajustaron `--socket-timeout 10`, `--extractor-retries 1` y
    `--retries 2`.
  - En `YtDlpDownloadPolicy.videoFormatSelector(resolution, preferAvc)`: cuando
    `preferAvcCompatibility` esta activo, se prioriza estrictamente `[vcodec^=avc1]`
    (H.264 + `m4a`) antes de caer en VP9/AV1.
- **`app/src/main/java/com/cdgapp/plexoh/capture/CaptureQueueRepository.kt` y `MediaDownloadWorker.kt`**
  - En `CaptureQueueRepository`: se incremento `META_EXTRACTION_COOLDOWN_MS` a
    `3_800L` ms con jitter aleatorio (`0..700` ms) y se amplio el timeout de
    extraccion a `35_000L` ms.
  - En `MediaDownloadWorker`: se amplio el timeout de pre-extraccion de metadatos
    de `12_000L` ms a `25_000L` ms.
- **`app/src/main/java/com/cdgapp/plexoh/ui/screens/capture/CaptureQueueScreen.kt`**
  - Se muestra el motivo de error (`analysisError`, sin el prefijo tecnico
    `AUTH_REQUIRED:`) en las tarjetas con estado `FAILED`.
- **`app/src/main/java/com/cdgapp/plexoh/data/playback/SmartPlayerStrategy.kt`**
  - Se anadio deteccion de decodificador/SoC Exynos VP9 (`MediaCodecList` +
    `Build.HARDWARE`/`BOARD`/`SOC_MODEL`), soporte de memoria por sesion de items
    que fallaron en Media3 (`media3FallbackItemIds`), enrutado de `.webm` y
    pistas `vp9`/`av1` en Exynos hacia LibVLC, y correccion para no enviar
    archivos locales ya descargados a la regla de streams remotos HTTP.
- **`app/src/main/java/com/cdgapp/plexoh/ui/state/PlexohActivityCoordinator.kt`, `PlexohVideoPlayerPanel.kt`, `LibVlcVideoPlayerPanel.kt`, `MediaPlayerDialog.kt` y `PlexohNavigation.kt`**
  - Se agrego `libVlcFallbackItemIds` + `markMedia3CodecFallback(itemId)` en
    `PlexohActivityCoordinator` para recordar fallos de codec durante la sesion.
  - `PlexohVideoPlayerPanel` ahora pasa `currentPosition` en
    `onCodecFallbackToLibVlc(Long)` y `LibVlcVideoPlayerPanel` recibe
    `initialPositionMs` para reanudar exactamente en el segundo en que ocurrio el
    fallback.
  - `PlexohVideoPlayerOverlay` queda conectado a `SmartPlayerStrategy.decideEngine(...)`
    y a la preferencia `settings.videoPlayerEngine` pasada desde `PlexohNavigation.kt`.
- **`app/src/test/java/com/cdgapp/plexoh/YtDlpDownloadPolicyTest.kt`**
  - Se anadieron aserciones para cubrir `videoFormatSelector(..., preferAvc = true)`.

### 4. Mejoras y correcciones en YouTube Hub y Shorts

#### Problemas analizados y causas raiz

1. **Shorts reproducidos mayormente en 360p (baja calidad)**
   - En `NewPipeMediaEngine.extractNewPipePlaybackSources`, cuando `preferAvcCompatibility = true`, el comparador `preferredStream` priorizaba `isH264Codec` **por encima** de la resolucion. Como YouTube entrega muchas veces solo `360p` progresivo en H.264/AVC y reserva `720p`/`1080p` para VP9/AV1, todos los Shorts caian a 360p.
   - `YouTubeHubPlaybackManager` tambien fijaba `.setPreferredVideoMimeType("video/avc")` en `DefaultTrackSelector` sin fallback por resolucion.
   - Ademas, cuando NewPipe no devolvia variantes superiores a 360p para ciertos Shorts o videos, no existia respaldo automatico con `yt-dlp` para recuperar streams HD/FHD ni pistas dobladas.

2. **Auto-avance de Shorts (`Auto-avanzar Shorts al terminar` / `Reproducir automaticamente`) no funcionaba**
   - `ShortsViewModel` no sincronizaba `youtubeHubPlaybackManager.setRepeatOne(...)` al iniciar ni al cambiar de pestana, ni de forma optimista al cambiar el ajuste; `ExoPlayer` permanecia en `REPEAT_MODE_ONE` (bucle infinito) y nunca disparaba `Player.STATE_ENDED`.
   - En `ShortsScreen`, `DisposableEffect(pagerState, uiState.items.size)` destruia temporalmente `onShortEndedAction = null` cada vez que el paginador cargaba mas Shorts (`items.size` cambiaba).
   - Con reproduccion en segundo plano activa, `pagerState.animateScrollToPage` no avanzaba cuando la app estaba en background.
   - En `YouTubeHubPlaybackService.onDestroy`, apagar la reproduccion en segundo plano llamaba a `playbackManager.release()`, destruyendo el `ExoPlayer` singleton mientras el usuario seguia viendo Shorts/Videos.

3. **Selector de idioma de audio (estilo YouTube) y deteccion de pistas dobladas**
   - El selector rapido en Videos y Shorts solo aparecia cuando NewPipe ya traia `> 1` pista de audio; ademas en `ShortsViewModel.playHubVideo`, si el video actual era progresivo (`360p`), buscar `videoOnlyUrl` con `.firstOrNull { it.videoOnlyUrl != null }` podia saltar a la resolucion mas alta arbitraria en lugar de mantener la resolucion mas cercana.
   - Faltaba opcion en la hoja de opciones para recordar el idioma seleccionado para los siguientes videos, re-enriquecer pistas de audio/HD bajo demanda con `yt-dlp` y distinguir en la UI lateral el boton de silencio (`"Sonido"` / `"Mudo"`) respecto al selector de idioma (`"Audio: ..."`).

4. **Fluidez, flash negro entre Shorts, transiciones y paginacion**
   - En `ShortsScreen`, al deslizar a un Short nuevo se llamaba a `exoPlayer.stop()` y se ocultaba la miniatura antes de que el primer frame estuviera decodificado, causando parpadeo negro; tampoco se usaba `beyondViewportPageCount = 1` en `VerticalPager` ni `movableContentOf` al pasar a pantalla completa en Videos.
   - Existia doble sondeo (`400ms` en `ShortsScreen` + `400ms` en `YouTubeHubPlaybackManager`), prefetches paralelos excesivos en `ensureResolvedForPage`, cabeceras faltantes en `PlexohMediaCache.prefetchUrl` vs `YouTubeHubPlaybackManager`, y bloqueo de codecs/resolucion por `DefaultLoadControl` con buffers altos de arranque y `RESIZE_MODE_ZOOM` fijo incluso para videos horizontales dentro de Shorts.
   - El fallback hibrido de Shorts (`fetchShortsHybridFallback`) dejaba `continuation = null`, impidiendo cargar mas paginas al llegar al final, y `ON_RESUME` en `ShortsScreen` reanudaba `exoPlayer.play()` incluso estando en la lista de Videos sin reproductor abierto.
   - `fallbackAvcUrl` en `YouTubeHubPlaybackManager` podia emparejar un stream progresivo H.264 con un stream de audio separado al fallar un decodificador VP9/AV1.

#### Cambios implementados

- **`app/src/main/java/com/cdgapp/plexoh/data/playback/PlexohMediaCache.kt`**
  - Se anadio `PlexohMediaCache.YOUTUBE_PLAYBACK_HEADERS` (`Referer` y `Origin` de YouTube) para compartir exactamente la misma clave/cabeceras entre prefetch y reproduccion.
- **`app/src/main/java/com/cdgapp/plexoh/data/engines/newpipe/NewPipeMediaEngine.kt`**
  - En `extractNewPipePlaybackSources`: ahora la resolucion (`effectiveVideoHeight`) es el criterio primario de seleccion; `isH264Codec` actua solo como desempate a igual altura cuando `preferAvc = true`.
  - Se anadio `ensureYtDlpInitialized()` con `ytDlpInitMutex` (corrigiendo tambien `fetchShortsViaYtDlp`).
  - Se implemento respaldo automatico `resolveShortPlaybackViaYtDlp` + `executeYtDlpJsonRequest` cuando NewPipe falla o devuelve `<= 360p`, ademas de `enrichPlaybackSourcesWithYtDlp` (`mergeVariants` / `mergeAudioTracks`) para descubrir pistas multi-audio y calidades HD bajo demanda.
  - En `HubContinuation`, `page` paso a `Page?` (asegurando `requireNotNull` en `searchPage`, `fetchYouTubeHubCategory` y `fetchChannelFeed`) y se agregaron `ytDlpSearchQuery` + `ytDlpOffset` para soportar paginacion continua en el feed hibrido de Shorts.
- **`app/src/main/java/com/cdgapp/plexoh/data/playback/YouTubeHubPlaybackManager.kt`**
  - Se configuro `DefaultLoadControl` optimizado para arranque rapido de Shorts (`minBufferMs = 10_000`, `maxBufferMs = 30_000`, `bufferForPlaybackMs = 600`, `bufferForPlaybackAfterRebufferMs = 1_500`, `setPrioritizeTimeOverSizeThresholds(true)`).
  - Se retiro `.setPreferredVideoMimeType("video/avc")` de `DefaultTrackSelector`.
  - Se anadieron `firstFrameRenderedForUrl` y `videoAspectRatio` a `YouTubeHubPlaybackState` (`onRenderedFirstFrame`, `onVideoSizeChanged`), manteniendo el estado al cambiar calidad o audio sobre el mismo `sourceUrl`.
  - Se corrigio el emparejamiento del fallback AVC mediante `fallbackAvcIsVideoOnly` y se redujo el intervalo de polling unificado a `150ms`.
- **`app/src/main/java/com/cdgapp/plexoh/data/playback/YouTubeHubPlaybackService.kt`**
  - Se retiro `playbackManager.release()` de `onDestroy()` para evitar destruir el reproductor activo al desactivar la reproduccion en segundo plano.
- **`app/src/main/java/com/cdgapp/plexoh/ui/screens/shorts/ShortsViewModel.kt`**
  - Se sincronizo `setRepeatOne` en `init`, `setSelectedTab` y de forma inmediata en `setAutoAdvanceShorts`.
  - Se agrego `enrichAudioTracksAndVariants`, `sessionPreferredAudioLanguage`, `advanceShortInBackground()` y `consumePendingShortPage()` con sincronizacion de pagina al volver a primer plano.
  - Se optimizo `ensureResolvedForPage` + `prefetchResolvedShort` usando `preferredYouTubeVariant` y `YOUTUBE_PLAYBACK_HEADERS`, encadenando el prefetch al siguiente Short para evitar congestion.
  - En `playHubVideo`, al cambiar de pista de audio desde un stream progresivo se selecciona el `videoOnlyUrl` mas cercano a la resolucion actual, y los Shorts inician en `0L` al cambiar de elemento.
- **`app/src/main/java/com/cdgapp/plexoh/ui/screens/shorts/YouTubeHubOptionsSheet.kt`**
  - Se anadio el interruptor `"Recordar idioma para siguientes videos"` en la seleccion de audio y el boton `"Buscar mas pistas de audio / HD"` con indicador de progreso.
- **`app/src/main/java/com/cdgapp/plexoh/ui/screens/shorts/ShortsScreen.kt`**
  - Se elimino el polling duplicado usando directamente `hubPlaybackState.positionMillis` / `durationMillis` y se restringio `ON_RESUME` para no reanudar audio en la lista de Videos.
  - Se estabilizo el callback de auto-avance (`SideEffect` + `rememberUpdatedState`) con soporte para avance en segundo plano (`advanceShortInBackground`) y sincronizacion con `VerticalPager(beyondViewportPageCount = 1)`.
  - Se anadieron `setKeepContentOnPlayerReset(true)`, `movableContentOf` para compartir el `PlayerView` entre modo normal y pantalla completa en Videos, `resizeMode` dinamico segun relacion de aspecto y desvanecimiento de miniatura solo cuando `firstFrameRenderedForUrl` coincide con el Short actual.
  - Se incorporaron accesos rapidos en Shorts para **Calidad**, **Audio** (con busqueda `yt-dlp` cuando hay `<= 1` pista) y **Auto-sig. / Bucle**, renombrando el boton lateral de silencio a `"Sonido"` / `"Mudo"` y aclarando las etiquetas de ajustes (`"Auto-reproducir siguiente Video"` y `"Auto-avanzar Shorts al terminar"`).

### 5. Auditoria de rendimiento, fugas de memoria y ajustes conectados (Fases 1–3)

#### Correccion previa de compilacion (Media3 `PlayerView`)

- **`app/src/main/java/com/cdgapp/plexoh/ui/screens/shorts/ShortsScreen.kt`**
  - Se corrigieron las llamadas en `VideoPlaybackContent` y `ShortPageContent` de `setKeepContentOnReset(true)` al metodo real de Media3 `setKeepContentOnPlayerReset(true)`.

#### Fase 1: Fugas de memoria y estructuras acotadas

- **`app/src/main/java/com/cdgapp/plexoh/ui/screens/browser/PlexohWebView.kt`**
  - Se registran los `Runnable` pendientes de limpieza de `WebView` temporales de redireccion en `pendingTempCleanups`, cancelandolos al resolver la redireccion o al desmontar (`DisposableEffect.onDispose`).
- **`app/src/main/java/com/cdgapp/plexoh/ui/screens/settings/SettingsViewModel.kt`**
  - En `clearBrowserCache` y `clearSessions`, se usa `context.applicationContext` dentro de `viewModelScope` (`Dispatchers.Main`) y se garantiza `tempWebView?.destroy()` en bloque `try/finally`.
- **`app/src/main/java/com/cdgapp/plexoh/ui/components/LibVlcVideoPlayerPanel.kt`**
  - Se guarda y restaura `activity.window.attributes.screenBrightness` en `onDispose` si se ajusto el brillo, y se limpia `mainHandler.removeCallbacksAndMessages(null)`.
- **`app/src/main/java/com/cdgapp/plexoh/data/worker/MediaDownloadWorker.kt`**
  - Se recicla el `Bitmap` extraido para miniaturas en `try/finally` tras comprimirlo a JPEG y se precompilo `INVALID_FOLDER_CHARS_REGEX`.
- **`app/src/main/java/com/cdgapp/plexoh/data/playback/MusicPlaybackController.kt`**
  - Se movieron las llamadas a `mediaController` y `scope.launch` fuera del bloque `_state.update { ... }` en `removeFromQueue`, y se cancela `preloadJob` dentro de `release()`.
- **Acotado de colecciones y estados en memoria**:
  - `PlexohActivityCoordinator`: limite de `100` entradas para `_libVlcFallbackItemIds`.
  - `LocalStreamHeaderProxy`: cache `perUrlHeaders` con politica LRU acotada a `256` entradas y `ExecutorService` fijo de `6` hilos (`Executors.newFixedThreadPool(6)`).
  - `YouTubeHubPlaybackManager`: `sponsorSegments` limitado a un maximo de `40` videos en memoria.
  - `BrowserViewModel`: retencion del `Bundle` de `savedState` acotada a las `5` pestanas en segundo plano mas recientes.
  - `ShortsViewModel`: limpieza de `sponsorSegments` al recargar feed y mapas acotados a `30` entradas (`MAX_CACHED_SHORT_MAPS`) preservando el item activo/seleccionado.
  - `RealStreamSnifferEngine`: listas/conjuntos acotados (`MAX_DETECTED_STREAMS = 200`, `MAX_KNOWN_HLS_VARIANTS = 1000`).

#### Fase 2: Fluidez de UI, E/S y cuello de botella de red

- **Pool HTTP compartido (`OkHttpClient`)**:
  - Se agrego `provideSharedOkHttpClient()` en `EngineModule.kt` (`ConnectionPool(12, 5 min)`, `Dispatcher` `64` / `12` por host), reutilizado via `.newBuilder()` en `PlexohApplication` (Coil), `LocalStreamHeaderProxy`, `RealStreamSnifferEngine`, `TurboHttpDownloader`, `SponsorBlockRepository`, `LibraryUpdateManager` y `NewPipeMediaEngine` (conservando constructores secundarios para compatibilidad con tests).
- **Reduccion de escrituras en disco y consultas reactivas**:
  - `DiagnosticLogger`: buffer acotado en memoria con volcado asincrono serializado por `Mutex` en hilo IO (y escritura sincrona solo para crashes no capturados).
  - `TurboHttpDownloader`: guardado de progreso de ventanas (`saveWindowsMeta`) espaciado a intervalos minimos de `2_500 ms`.
  - `WatchLaterDao` + `ShortsViewModel`, `CaptureQueueViewModel`, `SnifferViewModel`, `HomeViewModel`: nueva consulta SQL directa `observePlaylistNames()` (`SELECT DISTINCT playlistName ...`) evitando remapear toda la tabla en cada cambio.
  - `CaptureQueueRepository`: pre-mapeo de URLs completadas con `.distinctUntilChanged()` antes del `combine(...)`.
  - `HomeViewModel`: cacheo/throttling de `StatFs` cada `30 s` o al cambiar el numero de descargas completadas.
  - `BrowserViewModel`: notificacion de progreso de `WebView` suavizada en incrementos de `5%` (`0` y `100` siempre emitidos).
  - `RealStreamSnifferEngine`: deduplicacion de URLs en vuelo (`inFlightManifestUrls`) y limite de `3` inspecciones simultaneas de manifiestos (`Semaphore(3)`).
- **Precompilacion de `Regex` y UI fluida**:
  - Precompilacion de expresiones regulares en rutas calientes de `PlexohWebView`, `MediaDownloadWorker`, `LocalStreamHeaderProxy`, `RealStreamSnifferEngine`, `SponsorBlockRepository`, `CaptureQueueRepository`, `HomeViewModel`, `YoutubeDLMediaEngine` y `NewPipeMediaEngine`.
  - `SettingsScreen`: visor de logs de diagnostico migrado a `LazyColumn` por lineas en lugar de un `Text` monolitico.
  - `PlexohVideoPlayerPanel`: sondeo de posicion solo cuando el reproductor esta activo, fuera de PiP y con controles/seek visibles.
  - **Aislamiento de recomposiciones por progreso (`positionMillis` / `durationMillis`)**: `PlexohNavigation`, `HomeScreen` y `ShortsScreen` filtran los ticks de posicion en el colector raiz y los delegan a sub-composables hoja dedicados (`MusicMiniSeekBar`, `FullMusicSeekBar`, `HomeYouTubeProgressBar`, `FullscreenVideoSeekSection`, `PortraitVideoSeekSection`, `ShortPageProgressRow`).

#### Fase 3: Ajustes conectados, sincronizacion y limpieza

- **`app/src/main/java/com/cdgapp/plexoh/ui/screens/home/HomeScreen.kt` y `HomeViewModel.kt`**
  - Conectado `showShortcuts` (`settings.showShortcutsOnHome`) para ocultar o mostrar `FavoriteSitesSection` en Inicio.
  - Anadido el acceso directo a **Media Sniffer** dentro de `ToolsAccordion` (`onOpenMediaSniffer`).
  - Reemplazada la etiqueta fija `"Listo (v0.27.0)"` de NewPipe por `NewPipeMediaEngine.VERSION` desde `SystemStatusInfo.newPipeStatus`.
  - Eliminado el metodo y parametro sin uso `toggleAdBlock` / `onToggleAdBlock` de `HomeViewModel` y `HomeHeader`.
- **`app/src/main/java/com/cdgapp/plexoh/data/engines/ytdlp/YoutubeDLMediaEngine.kt`**
  - Fijado el actualizador a `UpdateChannel.NIGHTLY` para actualizaciones manuales y en segundo plano; se registran en diagnósticos las versiones anterior/nueva y los errores de red o escritura.
- **`app/src/main/java/com/cdgapp/plexoh/data/engines/LibraryUpdateManager.kt`**
  - Corregido `markUpdating(..., succeeded)` para no marcar como actualizado un componente si la actualizacion fallo (`hasUpdateAvailable` solo se limpia cuando `succeeded == true`).
- **`app/src/main/java/com/cdgapp/plexoh/ui/screens/settings/SecurityBackupSettingsSection.kt` y `PlexohPreferences.kt`**
  - Aclarado en la etiqueta de cache de audio Media3 (`simpleCacheMaxMb`) que el cambio requiere reinicio de la app, y eliminada la propiedad sin uso `highContrastCyanAccent` de `PlexohSettingsState`.

### 6. Plan de desarrollo — Fase 1: Correcciones críticas y crashes del log

- **Estabilidad de `AndroidViewHolder` al cambiar a pantalla completa o paginar (`ShortsScreen.kt`, `HomeScreen.kt`, `PlexohVideoPlayerPanel.kt`, `MediaPlayerDialog.kt`)**
  - Se eliminó `movableContentOf` (`sharedPlayerSurface`) alrededor de `AndroidView` en `VideoPlaybackContent` (`ShortsScreen.kt`), sustituyéndolo por `AndroidView` con `key(...)` por rama y `onRelease = { view -> view.player = null }` para evitar `IllegalStateException` (`AndroidViewHolder$layoutNode already has a parent`).
  - Se añadió `key(...)` y `onRelease` en `ShortPageContent`, `PlayerPage` (`HomeScreen.kt`), `PlexohVideoPlayerPanel.kt` y `AudioOnlyMedia3Panel` (`MediaPlayerDialog.kt`).
- **Respuesta vacía de Instagram y soporte de imágenes / carruseles en Instagram y Facebook (`YoutubeDLMediaEngine.kt`, `SocialImageExtractor.kt`, `PlexohCookieManager.kt`, `SocialUrlNormalizer.kt`, `MediaDownloadWorker.kt`, `MediaPlayerDialog.kt`)**
  - Ampliado `YtDlpDownloadPolicy.isInstagramRestrictedOrAuthError` para detectar `"empty media response"`, `"without being logged-in"` y `"use --cookies"`, habilitando el flujo `AUTH_REQUIRED:` y el botón **"Iniciar sesión"**.
  - Creado `SocialImageExtractor` (inyectado en `YoutubeDLMediaEngine`) y `PlexohCookieManager.getCombinedCookieHeader` para extraer y descargar publicaciones de fotos y carruseles de Instagram (`/p/`, `/reel/`, `/tv/`) y Facebook (`/photo`, `/photo.php`, `/photos/`, `/media/set`), con soporte en `SocialUrlNormalizer`.
  - Actualizado `MediaDownloadWorker` para omitir `MediaMetadataRetriever` en archivos de imagen, copiar miniaturas seguras, resolver MIME `image/*` y exportar todas las fotos de un carrusel (`.carousel_<id>`) hacia `MediaStore`.
  - Actualizado `MediaPlayerDialog` para previsualizar imágenes locales con `AsyncImage` y compartir/abrir con MIME `image/*`.
- **Errores HTTP 403 Forbidden en enlaces genéricos (`YoutubeDLMediaEngine.kt`)**
  - Añadidas cabeceras por defecto de navegador (`Referer`, `Origin`, `Accept`, `Accept-Language`) y reintento automático con `reinforcedHeaders` (`Sec-Fetch-*` y `User-Agent` alternativo) tanto en extracción como en descarga para URLs que devuelven HTTP 403.
- **Timeouts Media3 y respaldo de streams NewPipe (`PlexohMediaCache.kt`, `YouTubeHubPlaybackManager.kt`, `NewPipeMediaEngine.kt`)**
  - Ampliados los timeouts de `DefaultHttpDataSource.Factory` en `PlexohMediaCache` a `20_000 ms` de conexión y `25_000 ms` de lectura.
  - Implementados reintentos automáticos con backoff en `YouTubeHubPlaybackManager` (hasta 2 intentos reanudando desde `currentPosition`) ante `ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT` y fallos de red transitorios.
  - Ampliado `NewPipeMediaEngine` (`extractNewPipePlaybackSources` y `resolveShortPlaybackViaYtDlp`) para aprovechar `hlsUrl`, variantes `m3u8`, formatos fuera de rango y `url` superior antes de lanzar `"No video stream found"`.

### 7. Plan de desarrollo — Fase 2: Mejoras en YouTube Hub y Shorts

- **Barra de búsqueda sin recorte de texto (`ShortsScreen.kt`)**
  - Reemplazado `OutlinedTextField` de altura restringida (`52.dp`) por `BasicTextField` centrado verticalmente dentro de un `Surface` redondeado (`heightIn(min = 44.dp)`) con botón de limpieza para evitar recorte vertical del texto al escribir.
- **Descarga directa con calidad predeterminada (`ShortsViewModel.kt`, `ShortsScreen.kt`)**
  - Si en ajustes está configurada una calidad predeterminada (`1080p`, `720p` o `480p`), al pulsar descargar en **Videos** o **Shorts** se inicia la descarga directa en esa resolución sin abrir el diálogo emergente (manteniendo pulsación larga para elegir formato de audio u otra calidad). En modo `Auto`, se respeta el interruptor de descarga directa (`1080p`).
- **Idioma automático y doblaje al español en Shorts (`ShortsViewModel.kt`, `YoutubeDLMediaEngine.kt`)**
  - Reproducción: en Shorts, si la pista original no está en español (`es`) y existe pista de doblaje al español, se selecciona automáticamente (`resolveActiveAudioTrack`) con enriquecimiento silencioso por `yt-dlp` cuando la carga inicial trae solo una pista.
  - Descarga: si el Short ya está en español nativo se descarga en original; si está en otro idioma y existe pista doblada al español, se envía su URL en `secondarySourceUrl` y `YoutubeDLMediaEngine.mergeReplacingAudio` sustituye la pista de audio en el MP4 final (`-map 0:v:0 -map 1:a:0 -shortest`) con respaldo seguro.
- **Sincronización del buscador entre Videos y Shorts (`ShortsViewModel.kt`)**
  - Al cambiar entre las pestañas `Videos` y `Shorts` con un término escrito en el buscador, se conserva la consulta y se re-ejecuta automáticamente la búsqueda en la pestaña seleccionada.
- **Personalización de sugerencias y arreglo visual de Categorías (`YouTubeHubSettingsStore.kt`, `NewPipeMediaEngine.kt`, `ShortsViewModel.kt`, `ShortsScreen.kt`)**
  - Añadidas preferencias `startupCategory` y `customSuggestions` en `YouTubeHubSettingsStore` y controles en Ajustes de Hub para fijar la categoría o tema personalizado de inicio.
  - Rediseñada la barra de **Categorías** (y **Canales**) en modo Shorts como menú desplegable compacto desde la fila de pestañas con auto-ocultamiento (al elegir o tras 6s) para no tapar el video.
  - Ampliado `NewPipeMediaEngine.fetchYouTubeHubCategory` y `fetchShortsHybridFallback` para obtener lotes más profundos y relevantes de Shorts según la categoría o tema seleccionado.

### 8. Plan de desarrollo — Fase 3: Reproductor en segundo plano (Inicio y conmutación exclusiva)

- **Continuidad real del reproductor al volver atrás (`ShortsScreen.kt`, `ShortsViewModel.kt`, `YouTubeHubPlaybackManager.kt`, `HomeScreen.kt`)**
  - Eliminada la pausa forzada al cerrar la vista de detalle de video (`selectedVideo == null`) en `ShortsScreen` y añadida una ruta rápida sin corte ni re-buffering en `YouTubeHubPlaybackManager.playInternal` cuando el mismo stream ya está preparado.
  - Añadido `YouTubeHubMiniBar` flotante dentro de YouTube Hub al minimizar un video, manteniendo reproducción continua hasta volver a la pantalla **Inicio**.
  - Mejorado el mini-visor de **Inicio** (`HomeScreen.kt` — `PlayerPage`) al estilo NewPipe / Float Tube: altura animada, etiqueta de origen, barra superior con acceso directo a **ventana flotante PiP**, expandir al reproductor y cerrar/detener (`clearNowPlaying`), además de controles de transporte (`-10s`, `Play/Pause`, `+10s`, silenciar).
  - Ajustada la restauración única en `ShortsViewModel.restoreActivePlayback()` para retomar Shorts o Videos activos al volver desde Inicio sin cortar la reproducción.
- **Conmutación exclusiva centralizada entre YouTube Hub y Music Hub (`YouTubeHubPlaybackManager.kt`, `MusicPlaybackController.kt`, `MusicMiniPlayerBar.kt`, `HomeScreen.kt`)**
  - Al iniciar o reanudar **Music Hub** (`playAt` / `togglePlayback`), `PlaybackCoordinationBus` invoca `YouTubeHubPlaybackManager.clearNowPlaying()` (deteniendo el video y su servicio en primer plano), reemplazando automáticamente el mini-visor de YouTube Hub en Inicio por `MusicMiniPlayerBar`.
  - Al iniciar o reanudar **YouTube Hub**, `PlaybackCoordinationBus` invoca `MusicPlaybackController.stopAndClear()`, deteniendo la pista y limpiando el mini-reproductor de música en toda la aplicación para evitar interferencias o solapamientos.
  - Añadido botón de cierre (`X`) en `MusicMiniPlayerBar` para detener y limpiar la sesión de audio manualmente.

### 9. Plan de desarrollo — Fase 4: Descarga Masiva (Bulk Download)

- **Autocompletado del nombre de carpeta desde archivos `.txt` (`BulkDownloadViewModel.kt`)**
  - Al importar enlaces mediante **"Abrir .txt"**, se resuelve el nombre visible del archivo (`OpenableColumns.DISPLAY_NAME`), se elimina la extensión `.txt` y los caracteres no válidos, y se asigna automáticamente al campo **"Nombre de la carpeta"** sustituyendo el valor por defecto `"MiLote"` (o una autocompletación previa).
- **Pre-análisis y clasificación visual de enlaces (`BulkDownloadViewModel.kt`, `BulkDownloadScreen.kt`, `PlexohNavigation.kt`)**
  - Añadido pre-análisis HTTP concurrente (acotado con `Semaphore(4)` y cabeceras/cookies de sesión activas de `PlexohCookieManager`) sobre enlaces de Instagram, Facebook y otras plataformas para separarlos en dos secciones visuales:
    - **Enlaces Públicos (listos para descargar)** (`BulkLinkAccessStatus.PUBLIC_READY`).
    - **Enlaces Privados / Requieren inicio de sesión** (`BulkLinkAccessStatus.PRIVATE_AUTH_REQUIRED`), mostrando motivo específico, botón directo para abrir el navegador e iniciar sesión, opción **"Re-analizar"** e interruptor para omitir enlaces privados al iniciar la descarga masiva.
- **Extracción y descarga de imágenes / fotos de Facebook e Instagram (`SocialImageExtractor.kt`, `YoutubeDLMediaEngine.kt`, `MediaDownloadWorker.kt`)**
  - Ampliado `SocialImageExtractor` para URLs directas `fbcdn.net`/`scontent` y páginas de fotos de Facebook (`m.facebook.com`, `mbasic.facebook.com`, metadatos `data-ploi` y patrones de imagen de alta resolución).
  - Ampliado `YoutubeDLMediaEngine` (`extractMetadata` y `downloadMedia`) para activar el extractor alternativo de fotos cuando Facebook/Instagram reportan `"no video formats"`, `"unable to extract"` o `"unsupported url"` en publicaciones de solo imagen (`/posts/`, `/share/p/`).
  - Actualizado `MediaDownloadWorker` para limpiar títulos genéricos de lote (`<carpeta> #N`) con el título real extraído y propagar correctamente formatos `image_best`/`IMG`/`jpg` hacia descarga directa y exportación a `MediaStore`.

### 10. Plan de desarrollo — Fase 5: Biblioteca y Reproductores Internos

- **Nueva pestaña `"Descargando"` y filtros de categoría reparados (`LibraryViewModel.kt`, `LibraryScreen.kt`, `LibraryComponents.kt`, `RoomLibraryRepository.kt`)**
  - Añadida la pestaña dedicada **`Descargando`** (`LibraryFilterTab.DOWNLOADING`) con contador dinámico para visualizar exclusivamente los elementos en cola, descargándose, pausados o fallidos.
  - Añadida también la pestaña **`Imágenes`** (`LibraryFilterTab.IMAGES`) con icono dedicado para distinguir fotos descargadas de videos.
  - Reparado el filtrado de **`Video`**, **`Música`**, **`Imágenes`** y **`Lotes`**: se aisló la cola de descargas activas respecto a las vistas por categoría, se añadió `resolveCategory` en `RoomLibraryRepository` y `LibraryFilterHelpers` en `LibraryViewModel` (evaluando extensión de archivo, códec/resolución y categoría almacenada).
- **Mejoras en el Reproductor de Video (`MediaPlayerDialog.kt`, `PlexohVideoPlayerPanel.kt`, `LibVlcVideoPlayerPanel.kt`, `MediaTechnicalInfoExtractor.kt`)**
  - **Pantalla Completa adaptable**: soporte para videos verticales (`9:16`) y horizontales (`16:9`) con ajuste automático de relación de aspecto, gestión inmersiva de barras del sistema (`WindowCompat`), control de orientación y conmutación entre modo **Ajustar** y **Rellenar** (`RESIZE_MODE_FIT` / `RESIZE_MODE_ZOOM` en Media3; `SURFACE_BEST_FIT` / `SURFACE_FILL` en LibVLC).
  - **Información técnica del archivo**: creado `MediaTechnicalInfoExtractor` (`MediaExtractor` + `MediaMetadataRetriever` + `ContentResolver`) junto con `MediaTechnicalInfoDialog` para mostrar contenedor, resolución y orientación, FPS, códec y bitrate de video, códec/muestreo/canales/bitrate de audio, tamaño exacto, motor activo y ruta/URI.
- **Rediseño del Reproductor de Audio + Ecualizador integrado (`PlexohAudioEffectsManager.kt`, `PlexohEqualizerPanel.kt`, `MediaPlayerDialog.kt`, `FullMusicPlayerSheet.kt`, `PlexohPlaybackService.kt`, `MusicPlaybackController.kt`, `MusicPlaybackState.kt`, `PlexohNavigation.kt`)**
  - Sustituido el antiguo panel básico `PlayerView` de `AudioOnlyMedia3Panel` por un reproductor Compose completo con carátula/badge de formato, barra de progreso interactiva, controles de transporte (`Aleatorio`, `-10s`, `Anterior`, `Play/Pausa`, `Siguiente`, `+10s`, `Repetir`) y acceso directo al ecualizador.
  - Creado `PlexohAudioEffectsManager` (`android.media.audiofx.Equalizer` + `BassBoost`) conectado por `audioSessionId` tanto al servicio de fondo `PlexohPlaybackService` (**Music Hub** — `FullMusicPlayerSheet`) como al reproductor local de **Biblioteca**, con selector de presets, bandas de frecuencia ajustables, refuerzo de graves y botón de reinicio plano (`PlexohEqualizerPanel`).

### 11. Plan de desarrollo — Fase 6: Media Sniffer Avanzado

- **Detector y filtro de imágenes en alta resolución (`ShieldAndStreamModels.kt`, `SettingsAndLibraryModels.kt`, `RealStreamSnifferEngine.kt`, `MediaOptionFactory.kt`, `SocialImageExtractor.kt`, `PlexohWebView.kt`, `SnifferScreen.kt`, `MediaPlayerDialog.kt`)**
  - Añadido `StreamProtocol.IMAGE` y filtro `SnifferMediaTypeFilter.IMAGES_ONLY` (`Imágenes HD`) junto con opciones de calidad `P1440` (2K) y `P2160` (4K).
  - Detecta imágenes de red y del DOM (`<img>`, `srcset`, `og:image`, `twitter:image`) con resolución real (`naturalWidth` / `naturalHeight`), filtrando iconos/logos pequeños (`isLikelyUiImageAsset`) y descargando imágenes directas de cualquier web vía `SocialImageExtractor.downloadBinaryImage` con cabeceras de sesión.
  - Previsualización integrada en `SnifferScreen` (miniaturas con `AsyncImage`) y visor de imagen en `MediaPlayerDialog`.
- **Detección pasiva de videos sin pulsar Play (`PlexohWebView.kt`, `StreamSnifferEngine.kt`, `RealStreamSnifferEngine.kt`, `BrowserViewModel.kt`, `BrowserScreen.kt`)**
  - Inyectado `buildPassiveMediaObserverScript()` mediante `@JavascriptInterface` (`onDomMediaDetected` y `onPageMetadataDetected`) para analizar automáticamente `<video>`, `<source>`, `<audio>`, `og:video`, JSON-LD y etiquetas de imagen al cargar la página o recibir eventos `loadedmetadata`/`load` sin necesidad de iniciar reproducción.
  - Sincronización sin duplicados (`recordPassiveMedia` y `attachPageThumbnail`) combinando duración, dimensiones y miniatura sobre streams detectados tanto en red como en DOM.
- **Filtro por duración mínima (`SettingsAndLibraryModels.kt`, `PlexohPreferences.kt`, `RealStreamSnifferEngine.kt`, `SnifferFilterSheet.kt`, `SnifferViewModel.kt`, `SettingsScreen.kt`)**
  - Incorporado `SnifferDurationFilter` (`Cualquiera`, `15+ seg`, `1+ min`, `5+ min`, `15+ min`) persistido en preferencias y aplicado tanto en la hoja rápida del Sniffer como en la pantalla de Ajustes para descartar clips cortos o anuncios.
- **Optimización del detector HLS / `.m3u8` (`RealStreamSnifferEngine.kt`, `SnifferScreen.kt`, `SnifferFilterSheet.kt`, `RealStreamSnifferEngineTest.kt`)**
  - Análisis mejorado de manifiestos HLS (`parseHlsManifest` y `analyzeHlsAudioOnlyAndThumbnail`) para detectar flujos `.m3u8` de solo audio (`#EXT-X-MEDIA:TYPE=AUDIO`, códecs sin video, rutas de audio sin `RESOLUTION`) y ocultarlos automáticamente cuando `hideAudioOnlyHls` está activo o al buscar video.
  - Extracción de miniaturas HLS (`#EXT-X-IMAGE-STREAM-INF` / `og:image` de página) utilizadas tanto en tarjetas visuales como como señal adicional para diferenciar streams de video frente a pistas de solo audio, respaldado por nuevos tests unitarios en `RealStreamSnifferEngineTest`.

### 12. Plan de desarrollo — Fase 7: Ajustes y Personalización Visual (Temas)

- **Selector compacto tipo Dropdown en Ajustes (`SettingsScreen.kt`, `SettingsViewModel.kt`)**
  - Sustituida la cuadrícula extensa de chips en **"Personalización de Inicio → Tema y acento visual"** por un menú desplegable compacto (`ThemeSelectorDropdownRow`) con vista previa de paleta dual (fondo + acento), etiqueta de categoría activa y lista desplazable agrupada por categorías.
  - Expuestos además en la sección **"Media Sniffer y Descargas"** de `SettingsScreen` los controles de duración mínima (`SnifferDurationFilter`) y el interruptor para ocultar `.m3u8` de solo audio.
- **Catálogo ampliado de 26 temas visuales (`SettingsAndLibraryModels.kt`, `Theme.kt`, `RobolectricCoreTest.kt`)**
  - Añadida clasificación `ThemeCategory` (`Oscuro Clásico`, `Oscuro Vibrante`, `Futurista & Cyberpunk`, `Alto Contraste`) preservando todos los nombres de temas originales para compatibilidad total con preferencias y respaldos JSON.
  - Incorporados **Oscuro Vibrante** (`Obsidiana Cian`, `Verde Tóxico`, `Brasa Naranja`, `Oro Solar`, `Rubí Carmesí`, `Cobalto Eléctrico`, `Índigo Real`), **Futurista / Cyberpunk / Neón** (`Cyberpunk Neón 2077`, `Tron Láser Cian`, `Matrix Terminal Verde`, `Synthwave Retro`, `Plasma Ácido Neón`, `Neón Infrarrojo`) y **Alto Contraste** (`Alto Contraste OLED Cian`, `Alto Contraste OLED Verde`, `Alto Contraste OLED Ámbar`, `Alto Contraste Claro (Día)`).
  - Adaptado `PlexohTheme` con esquemas `darkColorScheme` / `lightColorScheme` según luminancia de fondo, tipografía dinámica (`plexohTypography(palette)`) y sincronización automática de contraste para barras del sistema (`WindowCompat.getInsetsController`), además de pruebas de persistencia en `RobolectricCoreTest`.

### 13. Resumen final consolidado (Fases 1 a 7)

| Fase | Área | Logros principales | Archivos clave |
| --- | --- | --- | --- |
| **Fase 1** | Estabilidad y errores críticos | Eliminado crash `AndroidViewHolder` (`movableContentOf` → `key` + `onRelease`); extractor de fotos/carruseles Instagram; detección de `empty media response` / sesiones; refuerzo `403` con cabeceras navegador; timeouts Media3 y reintentos/fallback NewPipe | `ShortsScreen.kt`, `HomeScreen.kt`, `PlexohVideoPlayerPanel.kt`, `MediaPlayerDialog.kt`, `SocialImageExtractor.kt`, `YoutubeDLMediaEngine.kt`, `PlexohMediaCache.kt`, `YouTubeHubPlaybackManager.kt`, `NewPipeMediaEngine.kt` |
| **Fase 2** | YouTube Hub y Shorts | Buscador sin recorte (`BasicTextField`); descarga directa según calidad predeterminada; doblaje/idioma español automático en Shorts; búsqueda sincronizada Videos ↔ Shorts; personalización de categoría/sugerencias iniciales; menú colapsable de categorías | `ShortsScreen.kt`, `ShortsViewModel.kt`, `YouTubeHubSettingsStore.kt`, `YouTubeHubOptionsSheet.kt`, `NewPipeMediaEngine.kt`, `YoutubeDLMediaEngine.kt` |
| **Fase 3** | Segundo plano e Inicio | Continuidad real del video al volver a Inicio; mini-visor renovado estilo Float Tube (PiP, expandir, cerrar, seek); conmutación exclusiva centralizada YouTube Hub ↔ Music Hub | `PlaybackCoordinationBus.kt`, `YouTubeHubPlaybackManager.kt`, `MusicPlaybackController.kt`, `MusicMiniPlayerBar.kt`, `HomeScreen.kt`, `ShortsViewModel.kt` |
| **Fase 4** | Descarga Masiva (Bulk) | Autocompletado de carpeta desde archivo `.txt`; pre-análisis HTTP concurrente separando enlaces Públicos vs Privados/Login; descarga individual y masiva de fotos de Facebook e Instagram | `BulkDownloadViewModel.kt`, `BulkDownloadScreen.kt`, `SocialImageExtractor.kt`, `YoutubeDLMediaEngine.kt`, `MediaDownloadWorker.kt`, `PlexohNavigation.kt` |
| **Fase 5** | Biblioteca y Reproductores | Pestañas `Descargando` e `Imágenes`; reparación total de filtros `Video`/`Música`/`Lotes`; fullscreen adaptable vertical/horizontal + info técnica; reproductor de audio Compose + Ecualizador `Equalizer`/`BassBoost` | `LibraryViewModel.kt`, `LibraryScreen.kt`, `LibraryComponents.kt`, `RoomLibraryRepository.kt`, `MediaTechnicalInfoExtractor.kt`, `PlexohAudioEffectsManager.kt`, `PlexohEqualizerPanel.kt`, `MediaPlayerDialog.kt`, `FullMusicPlayerSheet.kt`, `PlexohPlaybackService.kt` |
| **Fase 6** | Media Sniffer Avanzado | Detector de imágenes HD (`IMAGE`) + visor; detección pasiva DOM sin pulsar Play; filtro por duración mínima; filtrado de `.m3u8` solo audio y extracción de miniaturas HLS | `RealStreamSnifferEngine.kt`, `PlexohWebView.kt`, `StreamSnifferEngine.kt`, `MediaOptionFactory.kt`, `SocialImageExtractor.kt`, `SnifferFilterSheet.kt`, `SnifferScreen.kt`, `SnifferViewModel.kt`, `RealStreamSnifferEngineTest.kt` |
| **Fase 7** | Ajustes y Temas Visuales | Selector Dropdown compacto agrupado por categorías; catálogo ampliado de 26 temas (Oscuro Vibrante, Cyberpunk/Neón, OLED Alto Contraste y Claro Día); tipografía y barras adaptativas | `SettingsAndLibraryModels.kt`, `Theme.kt`, `SettingsScreen.kt`, `SettingsViewModel.kt`, `RobolectricCoreTest.kt`, `README.md` |

### 14. Actualización YouTube Hub, Shorts, Audio y Enrutamiento de Reproductores (Fases 1–5)

- **Corrección de crashes de claves, codecs Exynos y estados de carga (`YouTubeHubOptionsSheet.kt`, `NewPipeMediaEngine.kt`, `YouTubeHubPlaybackManager.kt`, `LibVlcVideoPlayerPanel.kt`, `ShortsScreen.kt`)**
  - Reemplazadas las claves propensas a duplicados en las listas `variants`, `subtitles`, `customSuggestions` y `uniqueItems` por claves compuestas únicas basadas en `itemsIndexed`, eliminando el crash `IllegalArgumentException: Key "en_false" was already used`.
  - Configurado `NewPipeMediaEngine` en español (`Localization("es", "ES")` y cabecera `Accept-Language: es-ES,es;q=0.9,en;q=0.8`).
  - Añadida prioridad de reproducción `H.264/AVC MP4` (`isVp9OrAv1Codec`, `playbackCodecPriority`, `preferredYouTubeVariant`) para prevenir fallos del decodificador hardware Exynos VP9/AV1 en Media3 sin alterar la lógica existente de descargas 1080p en `yt-dlp`.
  - Incorporado `--ignore-no-formats-error` en `executeYtDlpJsonRequest` y respaldo hacia `existing` en `resolveShortPlaybackViaYtDlp`.
  - Añadido `playbackState` a `YouTubeHubPlaybackState` y restringidos los indicadores de carga al estado real `Player.STATE_BUFFERING` (y `isBuffering = false` en `MediaPlayer.Event.Paused` de LibVLC) para evitar spinners congelados al pausar.
- **Menú hamburguesa y rediseño visual de YouTube Hub y Shorts (`ShortsScreen.kt`, `ShortsViewModel.kt`)**
  - Sustituidas las pestañas superiores duplicadas por una barra superior con botón hamburguesa (`ModalNavigationDrawer` + `YouTubeHubNavigationDrawerSheet` en `#121212` con indicador `#1A73E8`) para navegar entre `Videos`, `Shorts`, `Canales`, `Guardados`, `Historial` y `Configuración` (con `BackHandler` adaptado y secciones dedicadas `YouTubeHubChannelsSectionView`, `YouTubeHubSavedSectionView` y `YouTubeHubHistorySectionView`).
  - Fijada una barra superior sólida (`#0F0F0F`) para los feeds de Videos, Canales, Guardados e Historial, y corregido el contraste oscuro en tarjetas (`#181818`), menús `DropdownMenu` (`#212121`), chips y botón `Seguir`.
  - Rediseñada la superposición inferior de `ShortPageContent`: avatar + `@autor` + píldora `Seguir`, hashtags resaltados en `ElectricCyan`, píldoras translúcidas oscuras, botones laterales circulares uniformes, botón **Turbo** con círculo translúcido + icono azul eléctrico (`#3EA6FF`) + etiquetas blancas legibles, y contador de tiempo alineado sobre el `Slider` (`ShortPageProgressRow`).
- **Prioridad de idioma de audio en reproducción y descargas (`ShortsViewModel.kt`, `NewPipeMediaEngine.kt`)**
  - Unificada la prioridad de idioma (`Original en Español → Doblaje al Español → Original como respaldo`) en `resolveActiveAudioTrack`, `NewPipeDownloadPolicy.selectAudioStream` y `selectPreferredDefaultAudioUrl`.
  - Encolado de descargas de Videos y Shorts (`enqueueHubDownload`) con soporte de `secondarySourceUrl` para conservar la pista en español o seleccionada manualmente tanto en NewPipe como en `YoutubeDLMediaEngine`.
- **Estrategia de reproductores y enrutamiento en Biblioteca (`SmartPlayerStrategy.kt`, `PlexohActivityCoordinator.kt`, `PlexohNavigation.kt`, `LibraryViewModel.kt`, `LibraryScreen.kt`, `LibraryComponents.kt`, `FullMusicPlayerSheet.kt`, `MusicMiniPlayerBar.kt`)**
  - Actualizado `SmartPlayerStrategy.decideEngine` para enrutar archivos locales descargados exclusivamente a **LibVLC** y flujos remotos en red (`http/https/rtmp/rtsp/.m3u8/.mpd`) a **Media3** (manteniendo fallbacks y preferencia manual).
  - Conectado `LibraryScreen` (`Ver Después` y botón `Reproducir lista`): las playlists de YouTube Music / Music Hub reproducen mediante `MusicPlaybackController` abriendo `FullMusicPlayerSheet` (con `"Temporizador"` traducido y `MusicMiniPlayerBar` refinado), los enlaces de YouTube se abren directamente en YouTube Hub (`openWatchLaterInYouTubeHub` + `activePlaylistQueue`), y los flujos web del Sniffer usan `MediaPlayerDialog` con Media3.
  - Añadida etiqueta contextual `"Escuchar"` en `WatchLaterCard` para elementos musicales.

### 15. Deduplicación inteligente y regeneración de miniaturas negras (Plan de mejoras — Fase 4)

- **Normalización canónica y deduplicación pre-análisis (`SocialUrlNormalizer.kt`, `Entities.kt`, `Daos.kt`, `PlexohDatabase.kt`, `DatabaseModule.kt`, `PlexohBackupManager.kt`, `RoomLibraryRepository.kt`, `LibraryRepository.kt`, `MediaModels.kt`, `SocialUrlNormalizerTest.kt`)**
  - Ampliado `TRACKING_QUERY_PARAMS` en `SocialUrlNormalizer` (`cnvx`, `pp`, `ab_channel`, `is_from_webapp`, `sender_device`), añadido `normalizeForDeduplication` (eliminando también `t`, `time_continue` y `start`), implementado `extractCanonicalMediaKey` para unificar variantes de YouTube (`yt:ID`), Instagram (`ig:SHORTCODE` / `ig:story:ID`), TikTok (`tt:ID` / `tt:short:CODE`) y Facebook (`fb:ID` / `fb:watch:CODE` / `fb:share:...`), y añadida resolución rápida de redirecciones con `OkHttpClient` (`resolveShortShareUrl`) para enlaces cortos de Facebook, TikTok e Instagram (`/share/`).
  - Actualizada `PlexohDatabase` a la **versión 8** con `MIGRATION_7_8` agregando la columna e índice `canonicalMediaKey` en `download_items` y `captured_links`, nuevas consultas canónicas en `DownloadDao` y `CapturedLinkDao`, y respaldo JSON compatible en `PlexohBackupManager`.
- **Verificación previa en Inicio, Portapapeles, Cola de Captura, Compartir y Descarga Masiva (`CaptureQueueRepository.kt`, `ShareCaptureActivity.kt`, `ClipboardCaptureTrampolineActivity.kt`, `HomeViewModel.kt`, `HomeScreen.kt`, `BulkDownloadViewModel.kt`, `BulkDownloadScreen.kt`)**
  - `HomeViewModel` (`analyzeUrl`, `updateClipboardCandidate`, `downloadClipboardBestNow`) y `CaptureQueueRepository` resuelven enlaces cortos y verifican Biblioteca, cola de descargas y cola de captura antes de invocar `extractMetadata()`, mostrando aviso claro al usuario (`ClipboardSmartCard`, Snackbar y Toasts en `ShareCaptureActivity` / `ClipboardCaptureTrampolineActivity`) sin trabajo de red duplicado.
  - `BulkDownloadViewModel` y `BulkDownloadScreen` resuelven enlaces cortos en lote, clasifican enlaces ya presentes bajo `BulkLinkAccessStatus.ALREADY_IN_LIBRARY` sin ejecutar sondeos HTTP innecesarios y los omiten automáticamente al encolar el lote.
- **Detección de fotogramas negros y regeneración en Biblioteca (`VideoThumbnailExtractor.kt`, `MediaDownloadWorker.kt`, `RoomLibraryRepository.kt`, `LibraryViewModel.kt`, `LibraryComponents.kt`, `LibraryScreen.kt`)**
  - Creado `VideoThumbnailExtractor` con `isFrameMostlyBlack` / `isImageFileMostlyBlack` (muestreo en cuadrícula de luminancia media y varianza) y extracción multipunto (`15%`, `25%`, `40%` en videos `> 3s` más respaldos `1s` / `3s`, compatible con rutas locales y URIs `content://` de `MediaStore`), conectado en `MediaDownloadWorker.extractMediaMetadata()`.
  - Implementado `regenerateThumbnails(onlyMissingOrBlack)` en `RoomLibraryRepository` y `LibraryViewModel`, limpiando archivos obsoletos/huérfanos en `filesDir/thumbnails`, actualizando `thumbnailPath` en Room y purgando `memoryCache` / `diskCache` de Coil.
  - Añadido en `LibraryScreen` el botón **"Regenerar miniaturas"** junto a **"Verificar disco"** con indicador de carga, `ThumbnailRegenBanner` (con opción para forzar regeneración de todas) y resumen en Snackbar.

### 16. Rediseño integral de Plexoh Music Hub (Plan de mejoras — Fase 5)

- **Hub musical unificado con navegación por pestañas (`MusicHubSheet.kt`, `HomeViewModel.kt`, `HomeScreen.kt`, `LibraryViewModel.kt`)**
  - Rediseñado `MusicHubSheet` con barra de pestañas interna para navegar entre:
    - **Explorar:** Buscador ágil, chips de géneros, historial reciente, selección múltiple para playlists o lotes, reproducción inmediata y descarga rápida en un toque (**FLAC / WAV / MP3**) además del selector completo.
    - **Tu Música (Local):** Acceso directo dentro del Hub a los audios descargados en Room (`HomeViewModel.localMusicItems` reutilizando `LibraryFilterHelpers.isAudioItem`), filtro local instantáneo, botón **"Reproducir todo"**, badges visuales por formato (`FLAC`, `WAV`, `ALAC`, `MP3`, `M4A`, `OPUS`, etc.) y reproducción continua sobre `MusicPlaybackController`.
    - **Cola / En Reproducción:** Tarjeta destacada de la pista activa con badges **`HI-RES` / `LOSSLESS`** y métricas técnicas en vivo, controles de transporte, guardado rápido para pistas online, gestor visual de cola (subir, bajar, quitar o saltar) y acceso directo al reproductor completo + ecualizador.
- **Reproductor principal elevado, badges Hi-Res/Lossless y descarga con carátula (`FullMusicPlayerSheet.kt`, `PlexohNavigation.kt`, `LibraryRepository.kt`, `RoomLibraryRepository.kt`)**
  - Renovado `FullMusicPlayerSheet` con fondo degradado sutil cyan/oscuro, carátula ampliada de alta resolución y badges destacados **`HI-RES`**, **`LOSSLESS`** y resumen técnico (`códec · kHz · kbps`).
  - Añadida tarjeta directa de **descarga en FLAC / WAV / MP3** para la pista online en reproducción (`AppShellViewModel.enqueueMusicDownload` + aviso visual instantáneo y Snackbar en `PlexohNavigation`), propagando `thumbnailUrl` hasta `DownloadItemEntity` (`LibraryRepository` / `RoomLibraryRepository`) para asegurar la incrustación de metadatos y carátula (`--embed-metadata` y `--embed-thumbnail`).

