# Plexoh — mejoras futuras

Hoja de ruta de trabajo pendiente. Las funciones listadas como integradas ya
están presentes en el código; las tareas de validación siguen abiertas hasta
probarlas en CI o en dispositivos reales. Este plan no presupone que una
integración externa (por ejemplo, una release o un dispositivo Cast) esté
disponible.

## Base ya integrada

Evitar volver a planificar como trabajo nuevo estas funciones:

- Actualización guiada de la APK desde GitHub Releases, selección por ABI,
  verificación de descarga y apertura del instalador Android.
- Workflows de CI y publicación de APK firmada; Dependabot con integración
  automática limitada a cambios Gradle patch/minor que superan CI.
- Actualización en ejecución de yt-dlp y listas Shield.
- Llamadas de Cast trasladadas al hilo principal para corregir el error
  `must be called from the main thread`.
- Resolución MIME compartida, reintentos y renovación de URLs de reproducción,
  estrategia de precarga en YouTube Hub y lectura plana de playlists.
- Reproducción en segundo plano, mini-reproductores, modo Auriculares para
  música, biblioteca musical local y ecualizador.
- Deduplicación canónica, migración de base de datos asociada y regeneración
  de miniaturas faltantes/negras.
- Music Hub, pestañas de Biblioteca, Media Sniffer avanzado y catálogo de
  temas visuales.

## Prioridad 0 — Poner a funcionar y validar la distribución

1. **Configurar la publicación de releases**
   - Configurar en GitHub Actions los secretos `KEYSTORE_BASE64`,
     `KEYSTORE_PASSWORD`, `KEY_ALIAS` y `KEY_PASSWORD`.
   - Confirmar que el certificado configurado es el mismo que firma las
     instalaciones existentes; una firma distinta impide actualizar sobre una
     instalación ya instalada.
   - Ejecutar `Publish Android release` para producir la primera release.
   - Revisar que la publicación incluya los APK esperados por ABI, versión,
     checksum cuando esté disponible y notas de versión.

2. **Probar el ciclo de actualización de extremo a extremo**
   - Instalar una versión anterior firmada y comprobar que la app detecta,
     descarga y valida la release nueva.
   - Verificar ambos casos de arquitectura soportados, espacio insuficiente,
     descarga interrumpida, APK inválida, versión igual/antigua y permiso de
     instalación desactivado.
   - Confirmar que Android abre el instalador y que la actualización conserva
     los datos de usuario.
   - Comprobar el flujo tanto desde Ajustes como desde la comprobación
     periódica; documentar claramente que la instalación siempre requiere
     confirmación del usuario.

3. **Verificar las automatizaciones del repositorio**
   - Confirmar que la CI ejecuta las pruebas y compila Debug en PRs de
     Dependabot.
   - Confirmar el comportamiento de auto-merge patch/minor y que los cambios
     mayores o de GitHub Actions permanezcan sujetos a revisión.
   - Verificar que la integración de cambios de versión activa la publicación
     y que un fallo de firma o de publicación deja un estado visible en Actions.
   - Mantener la primera publicación y la recuperación ante fallos como
     operaciones manuales documentadas.

## Prioridad 0 — Validación real de Chromecast y DLNA

1. Probar Chromecast en dispositivo físico: descubrimiento, conexión,
   reproducción, pausa, seek, cambio de medio, desconexión y cierre de la app.
   Confirmar que no reaparece el error de hilo principal.
2. Probar DLNA/UPnP en al menos un televisor o receptor real, incluidos los
   estados de dispositivo no disponible y pérdida de la red local.
3. Validar el servidor local de medios usado para Cast: URLs servidas, rangos
   HTTP, tipos MIME, streams HLS/DASH y cierre correcto de recursos.
4. Verificar y documentar las limitaciones de streams que necesitan cabeceras,
   cookies o autenticación. No intentar eludir controles del proveedor; mostrar
   un error comprensible y mantener la reproducción local como alternativa.
5. Añadir pruebas automatizadas para el despacho de operaciones al hilo
   principal, selección del proveedor, construcción de URLs y limpieza al
   desconectar. Reservar la compatibilidad real de cada dispositivo para
   pruebas manuales.

## Prioridad 1 — Pruebas y estabilidad de integraciones

1. **Actualizador y workers**
   - Cubrir con pruebas el parseo/comparación de versiones, selección de assets
     por ABI, respuestas sin release, metadatos incompletos y errores HTTP.
   - Probar checksum, validación del APK descargado, cancelación, reintentos y
     errores de permisos del instalador mediante dependencias sustituibles.
   - Probar el scheduling de WorkManager: intervalo configurado, restricciones
     de red, actualización correcta, fallo recuperable y notificación.
2. **Room y persistencia**
   - Añadir prueba de migración real de Room 7 a 8 con datos preexistentes.
   - Verificar índices y búsquedas canónicas tras migrar, crear respaldos,
     restaurarlos y manejar enlaces duplicados o malformados.
3. **Build de publicación**
   - Ejecutar en CI las pruebas unitarias, compilación Release con R8/minify y
     comprobación de firma de los artefactos.
   - Mantener pruebas unitarias separadas de pruebas instrumentadas que exigen
     dispositivo/emulador; registrar qué nivel valida cada workflow.
4. **Descarga y reproducción**
   - Añadir cobertura determinista para respuestas vacías, 403, URL expirada,
     ausencia de formatos, MIME desconocido y cambios entre Media3/LibVLC.
   - Probar HLS/DASH y reproducción con cabeceras permitidas sin depender de
     servicios públicos inestables en las pruebas unitarias.
   - Verificar que errores de extracción, descarga o reproducción se muestren
     al usuario y no se conviertan en estados de éxito vacíos.

## Prioridad 1 — Fiabilidad de YouTube Hub y Shorts

1. Probar la rotación de clientes de extracción, fallback entre NewPipe y
   yt-dlp, selección de idioma de audio y renovación de streams caducados.
2. Verificar el puente de detección web de YouTube en los casos donde los
   extractores no resuelven el stream; completar la conexión o retirar rutas
   que no se utilicen.
3. Medir inicio, buffering y transición de Shorts en red lenta y con memoria
   limitada. Ajustar buffers/precarga solo con mediciones y sin degradar el
   consumo de datos o batería.
4. Validar playlists grandes, resultados sin formatos descargables, videos
   privados/no disponibles y cambios de sesión; conservar mensajes concretos
   para cada caso.

## Prioridad 1 — Consistencia de configuración y datos

1. Revisar las preferencias de YouTube Hub, Sniffer y descargas para detectar
   opciones duplicadas o valores con significado distinto. Unificar solo las
   que realmente representen la misma preferencia y preservar respaldos.
2. Auditar claves canónicas de YouTube, Instagram, TikTok y Facebook con casos
   de enlaces cortos, parámetros de seguimiento, variantes móviles y URLs
   incompletas. No hacer resolución de red en rutas que deben responder
   inmediatamente.
3. Confirmar cancelación y recuperación de trabajos pendientes de descarga,
   actualización de librerías y regeneración de miniaturas después de cerrar
   o reiniciar la app.

## Prioridad 2 — Experiencia, rendimiento y mantenimiento

1. Validar accesibilidad de controles, etiquetas para lectores de pantalla,
   contraste de los temas y traducciones de mensajes nuevos.
2. Medir uso de almacenamiento, caché y batería durante reproducción,
   precarga, descargas masivas y actualización periódica; añadir límites o
   limpieza solo donde las mediciones lo justifiquen.
3. Probar cola, temporizador, ecualizador, reproducción local en segundo plano
   y persistencia de estado con interrupciones de audio, auriculares y
   Bluetooth.
4. Mejorar las notas de versión dentro de Ajustes para indicar qué cambia y
   guiar al usuario cuando una actualización no se puede instalar.
5. Revisar periódicamente las dependencias mayores de Android y GitHub Actions
   de forma manual, con pruebas específicas antes de habilitar su integración.

## Orden recomendado

1. Configurar secretos y publicar la primera release firmada.
2. Probar actualización y firma en dispositivos Android.
3. Validar Cast/DLNA en hardware real y añadir pruebas automatizadas del flujo.
4. Añadir cobertura de Room, WorkManager, extracción y build Release/R8.
5. Medir estabilidad/rendimiento de YouTube Hub y atender hallazgos observados.
6. Completar auditoría de preferencias, accesibilidad y mantenimiento.
