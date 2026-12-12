package com.cdgapp.plexoh.ui.screens.browser

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Message
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebSettings
import android.webkit.URLUtil
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.cdgapp.plexoh.data.diagnostics.DiagnosticLogger
import com.cdgapp.plexoh.data.shield.DomainUtils
import com.cdgapp.plexoh.domain.contracts.ShieldFilterProvider
import com.cdgapp.plexoh.domain.contracts.StreamSnifferEngine
import com.cdgapp.plexoh.domain.model.BlockReason
import com.cdgapp.plexoh.domain.model.ShieldConfig
import com.cdgapp.plexoh.domain.model.UserAgentMode
import java.io.ByteArrayInputStream
import java.net.URISyntaxException

internal class WebPageState {
    @Volatile var currentUrl: String? = null
    @Volatile var currentHost: String? = null
    @Volatile var currentTitle: String? = null
    @Volatile var currentUserAgent: String? = null
    @Volatile var currentThumbnailUrl: String? = null
}

class PlexohJavascriptBridge internal constructor(
    private val shieldFilterProvider: ShieldFilterProvider,
    private val streamSnifferEngine: StreamSnifferEngine,
    private val pageState: WebPageState,
    private val onShieldBlockedNotice: (BlockReason, String) -> Unit,
    private val onUrlChanged: (String) -> Unit
) {
    @JavascriptInterface
    fun onPopupBlocked(attemptedUrl: String?) {
        val target = attemptedUrl?.takeIf { it.isNotBlank() } ?: "window.open()"
        shieldFilterProvider.recordBlockedEvent(BlockReason.POPUP, target)
        onShieldBlockedNotice(BlockReason.POPUP, target)
    }

    @JavascriptInterface
    fun onBackgroundTabBlocked(attemptedUrl: String?) {
        val target = attemptedUrl?.takeIf { it.isNotBlank() } ?: "tab_oculto"
        shieldFilterProvider.recordBlockedEvent(BlockReason.BACKGROUND_TAB, target)
        onShieldBlockedNotice(BlockReason.BACKGROUND_TAB, target)
    }

    @JavascriptInterface
    fun onSpaUrlChanged(newUrl: String?) {
        if (!newUrl.isNullOrBlank() && newUrl != pageState.currentUrl) {
            pageState.currentUrl = newUrl
            pageState.currentHost = DomainUtils.extractHost(newUrl)
            pageState.currentThumbnailUrl = null
            onUrlChanged(newUrl)
            val lower = newUrl.lowercase()
            when {
                lower.contains("youtube.com/shorts/") ->
                    recordSocialPost(newUrl, pageState.currentTitle.orEmpty(), null, "YouTube")
                (lower.contains("instagram.com/") || lower.contains("instagr.am/")) &&
                    SPA_INSTAGRAM_PATH_REGEX.containsMatchIn(lower) ->
                    recordSocialPost(newUrl, pageState.currentTitle.orEmpty(), null, "Instagram")
                (lower.contains("facebook.com/") || lower.contains("fb.watch/")) &&
                    SPA_FACEBOOK_PATH_REGEX.containsMatchIn(lower) ->
                    recordSocialPost(newUrl, pageState.currentTitle.orEmpty(), null, "Facebook")
            }
        }
    }

    @JavascriptInterface
    fun onSocialPostViewed(url: String?, title: String?, author: String?, platform: String?) {
        val postUrl = url?.takeIf { it.isNotBlank() } ?: return
        val site = platform?.takeIf { it.isNotBlank() } ?: return
        title?.takeIf { it.isNotBlank() }?.let { pageState.currentTitle = it }
        recordSocialPost(postUrl, title ?: pageState.currentTitle.orEmpty(), author, site)
    }

    @JavascriptInterface
    fun onPageMetadataDetected(thumbnailUrl: String?) {
        val thumb = thumbnailUrl?.trim()?.takeIf {
            it.startsWith("http://", true) || it.startsWith("https://", true)
        } ?: return
        pageState.currentThumbnailUrl = thumb
        val pageUrl = pageState.currentUrl?.takeIf { it.startsWith("http", true) } ?: return
        streamSnifferEngine.attachPageThumbnail(pageUrl, thumb)
    }

    @JavascriptInterface
    fun onDomMediaDetected(
        url: String?,
        mediaKind: String?,
        title: String?,
        mimeType: String?,
        thumbnailUrl: String?,
        width: Int,
        height: Int,
        durationSeconds: Long
    ) {
        val targetUrl = url?.trim()?.takeIf {
            it.startsWith("http://", true) || it.startsWith("https://", true)
        } ?: return
        val pageUrl = pageState.currentUrl?.takeIf { it.startsWith("http", true) } ?: targetUrl
        val headers = buildHeadersForUrl(targetUrl, pageUrl)
        val resolvedThumb = thumbnailUrl?.trim()?.takeIf {
            it.startsWith("http://", true) || it.startsWith("https://", true)
        } ?: pageState.currentThumbnailUrl

        streamSnifferEngine.recordPassiveMedia(
            url = targetUrl,
            mediaKind = mediaKind.orEmpty().ifBlank { "VIDEO" },
            title = title?.takeIf { it.isNotBlank() } ?: pageState.currentTitle,
            mimeType = mimeType?.takeIf { it.isNotBlank() },
            headers = headers,
            thumbnailUrl = resolvedThumb,
            width = width.takeIf { it > 0 },
            height = height.takeIf { it > 0 },
            durationSeconds = durationSeconds.takeIf { it > 0L }
        )
    }

    private fun buildHeadersForUrl(targetUrl: String, referer: String): Map<String, String> {
        val headers = linkedMapOf<String, String>()
        pageState.currentUserAgent?.takeIf { it.isNotBlank() }?.let { headers["User-Agent"] = it }
        headers["Referer"] = referer
        try {
            CookieManager.getInstance().getCookie(targetUrl)
                ?.takeIf { it.isNotBlank() }
                ?.let { headers["Cookie"] = it }
        } catch (_: SecurityException) {
            // Cookie access can be restricted by the WebView origin.
        }
        return headers
    }

    private fun recordSocialPost(url: String, title: String, author: String?, platform: String) {
        val headers = buildHeadersForUrl(url, url)
        streamSnifferEngine.recordSocialPost(url, title, author, platform, headers)
    }
}

@Stable
class PlexohWebViewController {
    internal var webView: WebView? = null
    internal var pendingUserUrl: String? = null

    var canGoBack by mutableStateOf(false)
        internal set
    var canGoForward by mutableStateOf(false)
        internal set

    fun goBack() {
        webView?.takeIf { it.canGoBack() }?.goBack()
    }

    fun goForward() {
        webView?.takeIf { it.canGoForward() }?.goForward()
    }

    fun reload() {
        webView?.reload()
    }

    fun loadUrl(url: String) {
        pendingUserUrl = url
        webView?.loadUrl(url)
    }

    fun closeCurrentPage() {
        pendingUserUrl = null
        webView?.apply {
            stopLoading()
            loadUrl("about:blank")
            clearHistory()
        }
        canGoBack = false
        canGoForward = false
    }

    internal fun syncNavigationFlags() {
        val wv = webView ?: return
        canGoBack = wv.canGoBack()
        canGoForward = wv.canGoForward()
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PlexohWebView(
    targetUrl: String,
    loadNonce: Int,
    savedStateBundle: Bundle?,
    onSaveState: (Bundle) -> Unit,
    controller: PlexohWebViewController,
    shieldFilterProvider: ShieldFilterProvider,
    streamSnifferEngine: StreamSnifferEngine,
    shieldConfig: ShieldConfig,
    userAgentMode: UserAgentMode,
    blockVideoPreload: Boolean = false,
    isIncognito: Boolean = false,
    onUrlChanged: (String) -> Unit,
    onUserAgentChanged: (String) -> Unit = {},
    onTitleChanged: (String) -> Unit,
    onProgressChanged: (Int) -> Unit,
    onShieldBlockedNotice: (BlockReason, String) -> Unit,
    onHttpErrorReceived: (Int, String) -> Unit = { _, _ -> },
    onBrowserDownloadStarted: (String) -> Unit = {},
    onBrowserDownloadFailed: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val latestConfig = remember { mutableStateOf(shieldConfig) }
    latestConfig.value = shieldConfig
    val latestBlockVideoPreload = remember { mutableStateOf(blockVideoPreload) }
    latestBlockVideoPreload.value = blockVideoPreload

    val pageState = remember { WebPageState() }
    val jsBridge = remember(
        shieldFilterProvider,
        streamSnifferEngine,
        onShieldBlockedNotice,
        onUrlChanged
    ) {
        PlexohJavascriptBridge(
            shieldFilterProvider = shieldFilterProvider,
            streamSnifferEngine = streamSnifferEngine,
            pageState = pageState,
            onShieldBlockedNotice = onShieldBlockedNotice,
            onUrlChanged = onUrlChanged
        )
    }

    LaunchedEffect(shieldConfig) {
        controller.webView?.evaluateJavascript(
            buildFlagSyncScript(shieldConfig),
            null
        )
    }

    LaunchedEffect(userAgentMode) {
        controller.webView?.let { wv ->
            val ua = resolveUserAgent(
                userAgentMode,
                WebSettings.getDefaultUserAgent(wv.context),
                wv.url
            )
            if (wv.settings.userAgentString != ua) {
                wv.settings.userAgentString = ua
                pageState.currentUserAgent = ua
                onUserAgentChanged(ua)
                if (wv.url != null && wv.url != "about:blank") {
                    wv.reload()
                }
            }
        }
    }

    val lastHandledNonce = remember { mutableStateOf(0) }

    LaunchedEffect(loadNonce) {
        if (targetUrl.isNotBlank() && loadNonce > 0 && loadNonce != lastHandledNonce.value) {
            lastHandledNonce.value = loadNonce
            controller.webView?.let { wv ->
                val ua = resolveUserAgent(
                    userAgentMode,
                    WebSettings.getDefaultUserAgent(wv.context),
                    targetUrl
                )
                wv.settings.userAgentString = ua
                pageState.currentUserAgent = ua
                onUserAgentChanged(ua)
            }
            controller.loadUrl(targetUrl)
        }
    }

    val pendingTempCleanups = remember { mutableListOf<() -> Unit>() }

    DisposableEffect(Unit) {
        onDispose {
            pendingTempCleanups.toList().forEach { cleanup -> runCatching { cleanup() } }
            pendingTempCleanups.clear()
            controller.webView?.let { wv ->
                if (!isIncognito) {
                    runCatching { CookieManager.getInstance().flush() }
                    val bundle = Bundle()
                    wv.saveState(bundle)
                    if (!bundle.isEmpty) {
                        onSaveState(bundle)
                    }
                    (wv.parent as? ViewGroup)?.removeView(wv)
                } else {
                    wv.clearHistory()
                    wv.clearFormData()
                    wv.clearCache(false)
                    wv.stopLoading()
                    wv.removeJavascriptInterface("PlexohShieldBridge")
                    (wv.parent as? ViewGroup)?.removeView(wv)
                    wv.destroy()
                    controller.webView = null
                }
            }
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            val existingView = controller.webView
            val webView = existingView ?: WebView(ctx)
            webView.apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )

                val defaultUa = WebSettings.getDefaultUserAgent(ctx)
                val resolvedUa = resolveUserAgent(userAgentMode, defaultUa, targetUrl)
                pageState.currentUserAgent = resolvedUa

                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = !isIncognito
                    databaseEnabled = !isIncognito
                    setSupportMultipleWindows(true)
                    javaScriptCanOpenWindowsAutomatically = false
                    useWideViewPort = true
                    loadWithOverviewMode = true
                    builtInZoomControls = true
                    displayZoomControls = false
                    mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                    cacheMode = if (isIncognito) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
                    userAgentString = resolvedUa
                }

                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

                setDownloadListener { rawUrl, userAgent, contentDisposition, mimeType, _ ->
                    val downloadUrl = rawUrl?.takeIf { it.isNotBlank() }
                    val downloadUri = downloadUrl?.let { runCatching { Uri.parse(it) }.getOrNull() }
                    if (downloadUrl == null || downloadUri == null ||
                        downloadUri.scheme?.lowercase() !in setOf("http", "https")
                    ) {
                        onBrowserDownloadFailed("No se pudo iniciar: enlace de descarga no válido.")
                        return@setDownloadListener
                    }

                    val fileName = URLUtil.guessFileName(downloadUrl, contentDisposition, mimeType)
                        .substringAfterLast('/')
                        .replace(Regex("""[\\/:*?"<>|]"""), "_")
                        .take(180)
                        .let { if (it.isBlank() || it in setOf(".", "..")) "descarga" else it }
                    val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
                    if (manager == null) {
                        onBrowserDownloadFailed("No está disponible el servicio de descargas de Android.")
                        return@setDownloadListener
                    }

                    try {
                        val normalizedMime = mimeType?.lowercase().orEmpty()
                        val lowerName = fileName.lowercase()
                        val downloadCategory = when {
                            normalizedMime.startsWith("image/") ||
                                lowerName.matches(Regex(""".+\.(jpg|jpeg|png|gif|webp|bmp|heic|heif)$""")) -> "Imágenes"
                            normalizedMime.startsWith("audio/") ||
                                lowerName.matches(Regex(""".+\.(mp3|m4a|aac|flac|wav|ogg|opus)$""")) -> "Música"
                            normalizedMime.startsWith("video/") ||
                                lowerName.matches(Regex(""".+\.(mp4|mkv|webm|mov|avi|m4v|3gp)$""")) -> "Plexoh"
                            else -> "Otros"
                        }
                        val request = DownloadManager.Request(downloadUri)
                            .setTitle(fileName)
                            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                            .setDestinationInExternalPublicDir(
                                Environment.DIRECTORY_DOWNLOADS,
                                "Plexoh/$downloadCategory/$fileName"
                            )
                        mimeType?.takeIf { it.isNotBlank() }?.let(request::setMimeType)
                        userAgent?.takeIf { it.isNotBlank() }?.let {
                            request.addRequestHeader("User-Agent", it)
                        }
                        pageState.currentUrl?.takeIf { it.isNotBlank() }?.let {
                            request.addRequestHeader("Referer", it)
                        }
                        try {
                            CookieManager.getInstance().getCookie(downloadUrl)
                                ?.takeIf { it.isNotBlank() }
                                ?.let { request.addRequestHeader("Cookie", it) }
                        } catch (_: SecurityException) {
                            DiagnosticLogger.record("BrowserDownload", "No fue posible leer cookies para la descarga")
                        }
                        manager.enqueue(request)
                        onBrowserDownloadStarted(fileName)
                    } catch (error: SecurityException) {
                        DiagnosticLogger.record("BrowserDownload", "Permiso denegado al iniciar descarga", error)
                        onBrowserDownloadFailed("Android denegó el inicio de la descarga.")
                    } catch (error: IllegalArgumentException) {
                        DiagnosticLogger.record("BrowserDownload", "Solicitud de descarga no válida", error)
                        onBrowserDownloadFailed("La solicitud de descarga no es válida.")
                    } catch (error: IllegalStateException) {
                        DiagnosticLogger.record("BrowserDownload", "No se pudo acceder al servicio de descargas", error)
                        onBrowserDownloadFailed("No se pudo iniciar el servicio de descargas de Android.")
                    }
                }

                addJavascriptInterface(jsBridge, "PlexohShieldBridge")

                webViewClient = object : WebViewClient() {
                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                        super.onPageStarted(view, url, favicon)
                        val safeUrl = url.orEmpty()
                        if (safeUrl != pageState.currentUrl) {
                            pageState.currentThumbnailUrl = null
                        }
                        pageState.currentUrl = safeUrl
                        pageState.currentHost = DomainUtils.extractHost(safeUrl)
                        view?.settings?.userAgentString
                            ?.takeIf(String::isNotBlank)
                            ?.let {
                                pageState.currentUserAgent = it
                                onUserAgentChanged(it)
                            }
                        onUrlChanged(safeUrl)
                        controller.syncNavigationFlags()
                        view?.evaluateJavascript(buildAntiPopupScript(latestConfig.value), null)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        if (!isIncognito) {
                            runCatching { CookieManager.getInstance().flush() }
                        }
                        controller.syncNavigationFlags()
                        view?.evaluateJavascript(buildAntiPopupScript(latestConfig.value), null)
                        if (latestBlockVideoPreload.value) {
                            view?.evaluateJavascript(
                                """
                                (function(){
                                  if(window.__plexohNoVideoPreload)return;
                                  window.__plexohNoVideoPreload=true;
                                  window.__plexohUserGesture=false;
                                  document.addEventListener('pointerdown',function(){
                                    window.__plexohUserGesture=true;
                                  },true);
                                  var block=function(root){
                                    if(root.matches&&root.matches('video')){
                                      root.preload='none';
                                      root.setAttribute('preload','none');
                                      if(!window.__plexohUserGesture)root.pause();
                                    }
                                    if(root.querySelectorAll)root.querySelectorAll('video').forEach(function(v){
                                      v.preload='none';
                                      v.setAttribute('preload','none');
                                      if(!window.__plexohUserGesture)v.pause();
                                    });
                                  };
                                  block(document);
                                  new MutationObserver(function(records){
                                    records.forEach(function(record){
                                      record.addedNodes.forEach(function(node){
                                        if(node.nodeType===1)block(node);
                                      });
                                    });
                                  }).observe(document.documentElement,{childList:true,subtree:true});
                                  var originalPlay=HTMLMediaElement.prototype.play;
                                  HTMLMediaElement.prototype.play=function(){
                                    if(this instanceof HTMLVideoElement&&!window.__plexohUserGesture){
                                      this.preload='none';
                                      this.pause();
                                      return Promise.reject(new DOMException('Playback requires user interaction','NotAllowedError'));
                                    }
                                    return originalPlay.apply(this,arguments);
                                  };
                                })();
                                """.trimIndent(),
                                null
                            )
                        }
                        view?.evaluateJavascript(buildSpaObserverScript(), null)
                        view?.evaluateJavascript(buildSocialPostObserverScript(), null)
                        view?.evaluateJavascript(buildPassiveMediaObserverScript(), null)
                    }

                    override fun onReceivedError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        error: android.webkit.WebResourceError?
                    ) {
                        super.onReceivedError(view, request, error)
                        if (request?.isForMainFrame == true) {
                            val classification = if (error?.errorCode == -6) {
                                "conexión remota rechazada"
                            } else {
                                "error de carga WebView"
                            }
                            DiagnosticLogger.record(
                                "WebView",
                                "$classification (${error?.errorCode ?: -1}) en ${request.url}: ${error?.description ?: "desconocido"}"
                            )
                        }
                    }

                    override fun onReceivedHttpError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        errorResponse: WebResourceResponse?
                    ) {
                        super.onReceivedHttpError(view, request, errorResponse)
                        if (request?.isForMainFrame == true && errorResponse != null) {
                            onHttpErrorReceived(errorResponse.statusCode, request.url.toString())
                        }
                    }

                    override fun onRenderProcessGone(
                        view: WebView?,
                        detail: RenderProcessGoneDetail?
                    ): Boolean {
                        val didCrash = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                            detail?.didCrash() == true
                        DiagnosticLogger.record(
                            "WebView",
                            "El proceso de renderizado terminó (crash=$didCrash)"
                        )
                        return true
                    }

                    override fun doUpdateVisitedHistory(
                        view: WebView?,
                        url: String?,
                        isReload: Boolean
                    ) {
                        super.doUpdateVisitedHistory(view, url, isReload)
                        controller.syncNavigationFlags()
                    }

                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): WebResourceResponse? {
                        val reqUrl = request?.url?.toString() ?: return null
                        val scheme = request.url.scheme?.lowercase()
                        if (scheme != "http" && scheme != "https") {
                            return null
                        }

                        val pageHost = pageState.currentHost
                        val reqHost = DomainUtils.extractHost(reqUrl)
                        val isThirdParty = pageHost != null && reqHost != null &&
                            DomainUtils.registrableDomain(pageHost) != DomainUtils.registrableDomain(reqHost)

                        // 1. AD-BLOCK
                        if (latestConfig.value.blockAds) {
                            val evaluation = shieldFilterProvider.evaluateRequest(
                                url = reqUrl,
                                pageHost = pageHost,
                                isThirdParty = isThirdParty
                            )
                            if (evaluation.shouldBlock) {
                                shieldFilterProvider.recordBlockedEvent(evaluation.reason, reqUrl)
                                return WebResourceResponse(
                                    "text/plain",
                                    "utf-8",
                                    ByteArrayInputStream(ByteArray(0))
                                )
                            }
                        }

                        // 2. Pre-filter static assets before CookieManager IPC & Sniffer
                        val reqPath = request.url.encodedPath?.lowercase().orEmpty()
                        if (isStaticAssetPath(reqPath) ||
                            isLikelyUiImageAsset(reqUrl, reqPath) ||
                            isSocialInternalCdn(reqUrl, pageState.currentUrl)
                        ) {
                            return super.shouldInterceptRequest(view, request)
                        }

                        // 3. STREAM SNIFFER (Parallel, enriched with Referer, Origin, User-Agent, and Cookie)
                        val enrichedHeaders = LinkedHashMap<String, String>()
                        request.requestHeaders?.forEach { (k, v) ->
                            val lower = k.lowercase()
                            val isVolatile = lower == "range" || lower == "host" ||
                                lower == "content-length" || lower == "connection" ||
                                lower == "accept-encoding" || lower == "transfer-encoding" ||
                                lower == "upgrade-insecure-requests" || lower == "priority" ||
                                lower.startsWith("if-") || lower.startsWith("sec-")
                            if (!isVolatile && v.isNotBlank()) {
                                enrichedHeaders[k] = v
                            }
                        }
                        pageState.currentUrl?.takeIf { it.isNotBlank() && it != "about:blank" }?.let { ref ->
                            if (enrichedHeaders.keys.none { it.equals("Referer", ignoreCase = true) }) {
                                enrichedHeaders["Referer"] = ref
                            }
                            if (enrichedHeaders.keys.none { it.equals("Origin", ignoreCase = true) }) {
                                runCatching { java.net.URI(ref) }.getOrNull()?.let { uri ->
                                    if (!uri.scheme.isNullOrBlank() && !uri.authority.isNullOrBlank()) {
                                        enrichedHeaders["Origin"] = "${uri.scheme}://${uri.authority}"
                                    }
                                }
                            }
                        }
                        pageState.currentUserAgent?.takeIf { it.isNotBlank() }?.let { ua ->
                            if (enrichedHeaders.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
                                enrichedHeaders["User-Agent"] = ua
                            }
                        }
                        try {
                            CookieManager.getInstance().getCookie(reqUrl)
                                ?.takeIf { it.isNotBlank() }
                                ?.let { cookie ->
                                    if (enrichedHeaders.keys.none { it.equals("Cookie", ignoreCase = true) }) {
                                        enrichedHeaders["Cookie"] = cookie
                                    }
                                }
                        } catch (_: SecurityException) {
                            // Ignore cookie access errors on restricted origins
                        }

                        streamSnifferEngine.inspectNetworkRequest(
                            url = reqUrl,
                            mimeType = enrichedHeaders["Content-Type"]
                                ?: enrichedHeaders["content-type"],
                            headers = enrichedHeaders,
                            sourceTitle = pageState.currentTitle
                        )

                        return super.shouldInterceptRequest(view, request)
                    }

                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
                        val req = request ?: return false
                        if (!req.isForMainFrame) return false

                        val nextUrl = req.url.toString()
                        val scheme = req.url.scheme?.lowercase().orEmpty()
                        val config = latestConfig.value
                        if (scheme == "http" || scheme == "https") {
                            val webContext = view?.context ?: controller.webView?.context ?: return false
                            val desiredUserAgent = resolveUserAgent(
                                userAgentMode,
                                WebSettings.getDefaultUserAgent(webContext),
                                nextUrl
                            )
                            if (view?.settings?.userAgentString != desiredUserAgent) {
                                view?.settings?.userAgentString = desiredUserAgent
                                pageState.currentUserAgent = desiredUserAgent
                            }
                        }

                        if (shieldFilterProvider.consumeTemporaryRedirectIfAllowed(nextUrl)) {
                            return false
                        }

                        val pendingBar = controller.pendingUserUrl
                        if (pendingBar != null &&
                            DomainUtils.extractHost(pendingBar) == DomainUtils.extractHost(nextUrl)
                        ) {
                            return false
                        }

                        if (scheme != "http" && scheme != "https" && scheme != "about") {
                            if (config.blockClickRedirects) {
                                shieldFilterProvider.recordBlockedEvent(BlockReason.CLICK_REDIRECT, nextUrl)
                                onShieldBlockedNotice(BlockReason.CLICK_REDIRECT, nextUrl)
                                return true
                            }
                            try {
                                val intent = if (scheme == "intent") {
                                    Intent.parseUri(nextUrl, Intent.URI_INTENT_SCHEME)
                                } else {
                                    Intent(Intent.ACTION_VIEW, req.url)
                                }
                                view?.context?.startActivity(intent)
                            } catch (_: ActivityNotFoundException) {
                                // Ignore unhandled external schemes
                            } catch (_: URISyntaxException) {
                                // Ignore malformed intent URIs
                            }
                            return true
                        }

                        if (config.blockClickRedirects) {
                            val currentRoot = DomainUtils.registrableDomain(pageState.currentHost)
                            val targetRoot = DomainUtils.registrableDomain(DomainUtils.extractHost(nextUrl))
                            val isCrossDomain = currentRoot != null && targetRoot != null && currentRoot != targetRoot
                            val matchesBlacklist = shieldFilterProvider.evaluateRedirect(
                                sourceUrl = pageState.currentUrl.orEmpty(),
                                targetUrl = nextUrl,
                                hasUserGesture = req.hasGesture()
                            )

                            if (matchesBlacklist || (isCrossDomain && (req.isRedirect || !req.hasGesture()))) {
                                shieldFilterProvider.recordBlockedEvent(BlockReason.CLICK_REDIRECT, nextUrl)
                                onShieldBlockedNotice(BlockReason.CLICK_REDIRECT, nextUrl)
                                return true
                            }
                        }

                        return false
                    }
                }

                webChromeClient = object : WebChromeClient() {
                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                        onProgressChanged(newProgress)
                    }

                    override fun onReceivedTitle(view: WebView?, title: String?) {
                        pageState.currentTitle = title
                        onTitleChanged(title.orEmpty())
                    }

                    override fun onCreateWindow(
                        view: WebView?,
                        isDialog: Boolean,
                        isUserGesture: Boolean,
                        resultMsg: Message?
                    ): Boolean {
                        if (resultMsg == null) return false

                        val config = latestConfig.value
                        if (config.blockPopups || (!isUserGesture && config.blockBackgroundTabs)) {
                            shieldFilterProvider.recordBlockedEvent(
                                if (isUserGesture) BlockReason.POPUP else BlockReason.BACKGROUND_TAB,
                                "window.open()"
                            )
                            onShieldBlockedNotice(
                                if (isUserGesture) BlockReason.POPUP else BlockReason.BACKGROUND_TAB,
                                "Ventana bloqueada"
                            )
                            return false
                        }

                        val ctx = view?.context ?: return false
                        val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
                        var tempDestroyed = false
                        lateinit var tempWebView: WebView
                        lateinit var timeoutRunnable: Runnable
                        lateinit var cleanup: () -> Unit
                        cleanup = {
                            if (!tempDestroyed) {
                                tempDestroyed = true
                                tempWebView.removeCallbacks(timeoutRunnable)
                                pendingTempCleanups.remove(cleanup)
                                runCatching {
                                    tempWebView.stopLoading()
                                    tempWebView.destroy()
                                }
                            }
                        }
                        timeoutRunnable = Runnable { cleanup() }
                        tempWebView = WebView(ctx).apply {
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    wv: WebView?,
                                    request: WebResourceRequest?
                                ): Boolean {
                                    val urlToOpen = request?.url?.toString()
                                    if (!urlToOpen.isNullOrBlank()) {
                                        view?.loadUrl(urlToOpen)
                                    }
                                    cleanup()
                                    return true
                                }
                            }
                        }
                        pendingTempCleanups.add(cleanup)
                        tempWebView.postDelayed(timeoutRunnable, 10_000L)
                        transport.webView = tempWebView
                        resultMsg.sendToTarget()
                        return true
                    }
                }

                controller.webView = this
                if (savedStateBundle != null && !savedStateBundle.isEmpty) {
                    restoreState(savedStateBundle)
                    lastHandledNonce.value = loadNonce
                    controller.syncNavigationFlags()
                } else if (targetUrl.isNotBlank()) {
                    lastHandledNonce.value = loadNonce
                    controller.loadUrl(targetUrl)
                }
            }
        }
    )
}

private fun resolveUserAgent(
    mode: UserAgentMode,
    defaultMobileUa: String,
    targetUrl: String? = null
): String = when (mode) {
    UserAgentMode.MOBILE -> if (isYouTubeShortUrl(targetUrl)) {
        defaultMobileUa.replace("; wv", "").replace(" Version/4.0", "")
    } else {
        defaultMobileUa
    }
    UserAgentMode.DESKTOP ->
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
}

private fun isYouTubeShortUrl(url: String?): Boolean =
    url?.contains("youtube.com/shorts/", ignoreCase = true) == true

private fun isStaticAssetPath(path: String): Boolean =
    STATIC_ASSET_EXTENSIONS.any { ext -> path.endsWith(ext) }

private fun isLikelyUiImageAsset(url: String, path: String): Boolean {
    val isImg = path.endsWith(".jpg") || path.endsWith(".jpeg") ||
        path.endsWith(".png") || path.endsWith(".webp") || path.endsWith(".avif")
    if (!isImg) return false
    val lower = url.lowercase()
    return UI_IMAGE_NOISE_TOKENS.any { lower.contains(it) }
}

private val STATIC_ASSET_EXTENSIONS = listOf(
    ".css", ".js", ".mjs", ".map",
    ".gif", ".svg", ".ico",
    ".woff", ".woff2", ".ttf", ".otf", ".eot"
)

private val UI_IMAGE_NOISE_TOKENS = listOf(
    "favicon", "apple-touch-icon", "sprite", "emoji", "twemoji",
    "16x16", "24x24", "32x32", "48x48", "64x64", "96x96",
    "s150x150", "p50x50", "p40x40", "profile_pic", "/avatar",
    "tracking", "analytics", "pixel"
)

private val SPA_INSTAGRAM_PATH_REGEX = Regex("""/(reel|reels|p|tv)/""")
private val SPA_FACEBOOK_PATH_REGEX = Regex("""/(reel|reels|watch|videos|share)/|fb\.watch/""")

private fun isSocialInternalCdn(resourceUrl: String, pageUrl: String?): Boolean {
    val pageHost = runCatching { java.net.URI(pageUrl).host?.lowercase() }.getOrNull().orEmpty()
    val resourceHost = runCatching { java.net.URI(resourceUrl).host?.lowercase() }.getOrNull().orEmpty()
    val isSocialPage = listOf("youtube.com", "youtu.be", "instagram.com", "facebook.com", "fb.watch")
        .any { pageHost == it || pageHost.endsWith(".$it") }
    if (!isSocialPage) return false
    return listOf("googlevideo.com", "fbcdn.net", "cdninstagram.com").any {
        resourceHost == it || resourceHost.endsWith(".$it")
    }
}

private fun buildFlagSyncScript(config: ShieldConfig): String = """
    (function() {
        window.__plexohBlockPopups = ${config.blockPopups};
        window.__plexohBlockBgTabs = ${config.blockBackgroundTabs};
    })();
""".trimIndent()

private fun buildSpaObserverScript(): String = """
    (function() {
        if (window.__plexohSpaObserverActive) return;
        window.__plexohSpaObserverActive = true;
        var lastHref = window.location.href;
        function notifyUrlChanged() {
            if (lastHref === window.location.href) return;
            lastHref = window.location.href;
            if (window.PlexohShieldBridge) {
                window.PlexohShieldBridge.onSpaUrlChanged(lastHref);
            }
        }
        ['pushState', 'replaceState'].forEach(function(method) {
            var original = window.history[method];
            window.history[method] = function() {
                var result = original.apply(this, arguments);
                notifyUrlChanged();
                return result;
            };
        });
        window.addEventListener('popstate', notifyUrlChanged);
        window.addEventListener('hashchange', notifyUrlChanged);
        window.addEventListener('yt-navigate-finish', notifyUrlChanged);
    })();
""".trimIndent()

private fun buildSocialPostObserverScript(): String = """
    (function() {
        if (window.__plexohSocialCollectorActive) return;
        window.__plexohSocialCollectorActive = true;

        function platformForHost(host) {
            host = (host || '').toLowerCase();
            if (host === 'youtube.com' || host.endsWith('.youtube.com') || host === 'youtu.be') return 'YouTube';
            if (host === 'instagram.com' || host.endsWith('.instagram.com')) return 'Instagram';
            if (host === 'facebook.com' || host.endsWith('.facebook.com') || host === 'fb.watch') return 'Facebook';
            if (host === 'tiktok.com' || host.endsWith('.tiktok.com')) return 'TikTok';
            return '';
        }

        function cleanPostUrl(raw, platform) {
            try {
                var url = new URL(raw, window.location.href);
                var path = url.pathname;
                var valid = false;
                if (platform === 'YouTube') {
                    if (url.hostname === 'youtu.be') valid = path.length > 1;
                    else if (/\/shorts\/[^/]+/i.test(path)) valid = true;
                    else if (/\/watch$/i.test(path) && url.searchParams.has('v')) valid = true;
                    if (valid && /\/watch$/i.test(path)) {
                        return 'https://www.youtube.com/watch?v=' + encodeURIComponent(url.searchParams.get('v'));
                    }
                } else if (platform === 'Instagram') {
                    valid = /\/(reel|reels|p|tv)\/[^/]+/i.test(path);
                } else if (platform === 'Facebook') {
                    valid = (url.hostname === 'fb.watch' && path.length > 1) ||
                        /\/(reel|reels|videos|posts|watch|share\/[rv]|share)\/[^/]+/i.test(path) ||
                        (/\/watch$/i.test(path) && url.searchParams.has('v')) ||
                        (/\/story\.php$/i.test(path) && url.searchParams.has('story_fbid'));
                } else if (platform === 'TikTok') {
                    valid = /\/video\/\d+/i.test(path) || /^\/t\/[^/]+/i.test(path);
                }
                if (!valid) return '';
                url.hash = '';
                ['fqnt', 'mibextid', 'rdid', 'share_url', 'ref', 'ref_src', 's', 'app', '__tn__', 'fbclid', 'igsh', 'igshid', 'feature', 'si', 'range', 'bytestart', 'byteend', '__cft__'].forEach(function(key) {
                    url.searchParams.delete(key);
                });
                Array.from(url.searchParams.keys()).forEach(function(key) {
                    if (key.toLowerCase().startsWith('utm_') || key.toLowerCase().startsWith('__cft__')) {
                        url.searchParams.delete(key);
                    }
                });
                return url.origin + url.pathname + (url.searchParams.toString() ? '?' + url.searchParams.toString() : '');
            } catch (e) {
                return '';
            }
        }

        function usefulText(value, maxLength) {
            value = (value || '').replace(/\s+/g, ' ').trim();
            if (!value || value.length > maxLength) return '';
            if (/^(facebook|instagram|youtube|tiktok)(\s+\d+)?$/i.test(value)) return '';
            if (/^video by /i.test(value)) return '';
            return value;
        }

        function titleFor(article, platform) {
            var meta = document.querySelector('meta[property="og:title"]');
            var candidates = [
                article && article.querySelector('h1,h2,[data-ad-preview="message"]') &&
                    article.querySelector('h1,h2,[data-ad-preview="message"]').innerText,
                document.querySelector('h1') && document.querySelector('h1').innerText,
                meta && meta.content,
                document.title
            ];
            for (var i = 0; i < candidates.length; i++) {
                var candidate = usefulText(candidates[i], 240);
                if (candidate) return candidate;
            }
            return platform;
        }

        function authorFor(article) {
            if (!article) return '';
            var anchors = Array.from(article.querySelectorAll('a[href]'));
            for (var i = 0; i < anchors.length; i++) {
                var text = usefulText(anchors[i].innerText || anchors[i].getAttribute('aria-label'), 80);
                if (text && !/^(like|comment|share|follow|more)$/i.test(text)) return text;
            }
            return '';
        }

        function send(rawUrl, article) {
            var platform = platformForHost(window.location.hostname);
            if (!platform || !window.PlexohShieldBridge) return;
            var canonical = cleanPostUrl(rawUrl, platform);
            if (!canonical) return;
            window.PlexohShieldBridge.onSocialPostViewed(
                canonical,
                titleFor(article, platform),
                authorFor(article),
                platform
            );
        }

        function collectVisiblePosts() {
            var platform = platformForHost(window.location.hostname);
            if (!platform) return;
            send(
                window.location.href,
                document.querySelector('article,[role="article"],ytd-watch-metadata,#shorts-container')
            );
            var selector = platform === 'Instagram'
                ? 'a[href*="/reel/"],a[href*="/reels/"],a[href*="/p/"],a[href*="/tv/"]'
                : platform === 'Facebook'
                    ? 'a[href*="/reel/"],a[href*="/reels/"],a[href*="/videos/"],a[href*="/posts/"],a[href*="/watch/"],a[href*="/share/"]'
                    : platform === 'YouTube'
                        ? 'a#video-title[href],a[href*="/shorts/"]'
                        : 'a[href*="/video/"],a[href^="/t/"]';
            var links = document.querySelectorAll(selector);
            var count = 0;
            for (var i = 0; i < links.length && count < 30; i++) {
                var link = links[i];
                var rect = link.getBoundingClientRect();
                if (rect.bottom < 0 || rect.top > window.innerHeight) continue;
                var article = link.closest('article,[role="article"],ytd-rich-item-renderer,ytd-reel-item-renderer') || link;
                send(link.href, article);
                count++;
            }
        }

        var timer = null;
        function scheduleCollection() {
            if (timer !== null) return;
            timer = window.setTimeout(function() {
                timer = null;
                collectVisiblePosts();
            }, 500);
        }
        window.addEventListener('scroll', scheduleCollection, { passive: true, capture: true });
        document.addEventListener('scroll', scheduleCollection, { passive: true, capture: true });
        window.addEventListener('yt-navigate-finish', scheduleCollection);
        new MutationObserver(scheduleCollection).observe(document.documentElement, { subtree: true, childList: true });
        scheduleCollection();
    })();
""".trimIndent()

private fun buildAntiPopupScript(config: ShieldConfig): String = """
    (function() {
        window.__plexohBlockPopups = ${config.blockPopups};
        window.__plexohBlockBgTabs = ${config.blockBackgroundTabs};
        if (window.__plexohShieldInstalled) return;
        window.__plexohShieldInstalled = true;

        var originalOpen = window.open;
        window.open = function(url, target, features) {
            var hasActivation = navigator.userActivation ? navigator.userActivation.isActive : false;
            if (window.__plexohBlockPopups || (!hasActivation && window.__plexohBlockBgTabs)) {
                try {
                    if (window.PlexohShieldBridge) {
                        if (!hasActivation && window.__plexohBlockBgTabs) {
                            window.PlexohShieldBridge.onBackgroundTabBlocked(url ? String(url) : '');
                        } else {
                            window.PlexohShieldBridge.onPopupBlocked(url ? String(url) : '');
                        }
                    }
                } catch (e) {}
                return null;
            }
            return originalOpen ? originalOpen.apply(window, arguments) : null;
        };

        document.addEventListener('click', function(ev) {
            if (!window.__plexohBlockBgTabs) return;
            var anchor = ev.target && ev.target.closest ? ev.target.closest('a[target="_blank"]') : null;
            if (anchor && !ev.isTrusted) {
                ev.preventDefault();
                ev.stopPropagation();
                try {
                    if (window.PlexohShieldBridge) {
                        window.PlexohShieldBridge.onBackgroundTabBlocked(anchor.href || '');
                    }
                } catch (e) {}
            }
        }, true);
    })();
""".trimIndent()

private fun buildPassiveMediaObserverScript(): String = """
    (function() {
        if (window.__plexohPassiveScannerActive) return;
        window.__plexohPassiveScannerActive = true;
        var reported = new Set();

        function toAbsUrl(raw) {
            if (!raw || typeof raw !== 'string') return '';
            var trimmed = raw.trim();
            if (!trimmed || trimmed.startsWith('data:') || trimmed.startsWith('blob:') || trimmed.startsWith('javascript:')) return '';
            try {
                var u = new URL(trimmed, window.location.href);
                if (u.protocol !== 'http:' && u.protocol !== 'https:') return '';
                return u.href;
            } catch (e) {
                return '';
            }
        }

        function resolveBestFromSrcset(srcset) {
            if (!srcset) return '';
            var parts = srcset.split(',');
            var bestUrl = '';
            var bestScore = 0;
            for (var i = 0; i < parts.length; i++) {
                var tokens = parts[i].trim().split(/\s+/);
                if (!tokens[0]) continue;
                var candidate = toAbsUrl(tokens[0]);
                if (!candidate) continue;
                var descriptor = tokens[1] || '';
                var score = 1;
                if (/(\d+)w$/i.test(descriptor)) {
                    score = parseInt(descriptor, 10) || 1;
                } else if (/([\d.]+)x$/i.test(descriptor)) {
                    score = Math.round((parseFloat(descriptor) || 1) * 1000);
                }
                if (score >= bestScore) {
                    bestScore = score;
                    bestUrl = candidate;
                }
            }
            return bestUrl;
        }

        function emit(url, kind, title, mime, thumb, w, h, durationSec) {
            var abs = toAbsUrl(url);
            if (!abs || !window.PlexohShieldBridge) return;
            var key = kind + '|' + abs + '|' + (w || 0) + 'x' + (h || 0) + '|' + (durationSec || 0);
            if (reported.has(key)) return;
            reported.add(key);
            if (reported.size > 400) {
                reported.clear();
            }
            window.PlexohShieldBridge.onDomMediaDetected(
                abs,
                kind,
                title || document.title || '',
                mime || '',
                toAbsUrl(thumb) || '',
                w || 0,
                h || 0,
                durationSec || 0
            );
        }

        function getPagePoster() {
            var ogImg = document.querySelector('meta[property="og:image"],meta[name="twitter:image"],link[rel="image_src"]');
            var ogUrl = ogImg ? (ogImg.content || ogImg.href || '') : '';
            var firstVideo = document.querySelector('video[poster]');
            var vPoster = firstVideo ? (firstVideo.getAttribute('poster') || '') : '';
            var resolved = toAbsUrl(vPoster) || toAbsUrl(ogUrl);
            if (resolved && window.PlexohShieldBridge) {
                window.PlexohShieldBridge.onPageMetadataDetected(resolved);
            }
            return resolved;
        }

        function scanDomMedia() {
            var pagePoster = getPagePoster();

            // 1. OpenGraph & Twitter video meta tags
            var videoMetas = document.querySelectorAll('meta[property="og:video"],meta[property="og:video:url"],meta[property="og:video:secure_url"],meta[name="twitter:player:stream"]');
            for (var i = 0; i < videoMetas.length; i++) {
                var content = videoMetas[i].content;
                if (content) emit(content, 'VIDEO', document.title, '', pagePoster, 0, 0, 0);
            }

            // 2. HTML5 <video> elements & nested <source> tags (even before clicking Play!)
            var videos = document.querySelectorAll('video');
            for (var vIdx = 0; vIdx < videos.length; vIdx++) {
                var v = videos[vIdx];
                if (!v.__plexohBound) {
                    v.__plexohBound = true;
                    v.addEventListener('loadedmetadata', scanDomMedia);
                }
                var vTitle = v.getAttribute('title') || v.getAttribute('aria-label') || document.title;
                var vPoster = v.getAttribute('poster') || pagePoster;
                var vW = v.videoWidth || parseInt(v.getAttribute('width') || '0', 10) || 0;
                var vH = v.videoHeight || parseInt(v.getAttribute('height') || '0', 10) || 0;
                var vDur = (isFinite(v.duration) && v.duration > 0) ? Math.round(v.duration) : 0;

                var directSources = [v.currentSrc, v.getAttribute('src'), v.getAttribute('data-src')];
                for (var sIdx = 0; sIdx < directSources.length; sIdx++) {
                    if (directSources[sIdx]) {
                        emit(directSources[sIdx], 'VIDEO', vTitle, '', vPoster, vW, vH, vDur);
                    }
                }
                var childSources = v.querySelectorAll('source');
                for (var cIdx = 0; cIdx < childSources.length; cIdx++) {
                    var cs = childSources[cIdx];
                    var cSrc = cs.getAttribute('src') || cs.getAttribute('data-src');
                    if (cSrc) {
                        emit(cSrc, 'VIDEO', vTitle, cs.getAttribute('type') || '', vPoster, vW, vH, vDur);
                    }
                }
            }

            // 3. HTML5 <audio> elements
            var audios = document.querySelectorAll('audio');
            for (var aIdx = 0; aIdx < audios.length; aIdx++) {
                var a = audios[aIdx];
                var aDur = (isFinite(a.duration) && a.duration > 0) ? Math.round(a.duration) : 0;
                var aSrc = a.currentSrc || a.getAttribute('src') || a.getAttribute('data-src');
                if (aSrc) emit(aSrc, 'AUDIO', a.getAttribute('title') || document.title, '', pagePoster, 0, 0, aDur);
                var aChildren = a.querySelectorAll('source');
                for (var ac = 0; ac < aChildren.length; ac++) {
                    var acSrc = aChildren[ac].getAttribute('src');
                    if (acSrc) emit(acSrc, 'AUDIO', document.title, aChildren[ac].getAttribute('type') || '', pagePoster, 0, 0, aDur);
                }
            }

            // 4. JSON-LD & inline player manifests (.m3u8, .mpd, .mp4)
            var jsonLds = document.querySelectorAll('script[type="application/ld+json"]');
            for (var j = 0; j < jsonLds.length; j++) {
                try {
                    var rawJson = jsonLds[j].textContent || '';
                    var urlMatches = rawJson.match(/https?:\/\/[^"'\s<>\\]+\.(?:m3u8|mpd|mp4|webm|m4a|mp3)(?:\?[^"'\s<>\\]*)?/gi);
                    if (urlMatches) {
                        for (var m = 0; m < Math.min(urlMatches.length, 10); m++) {
                            emit(urlMatches[m], 'VIDEO', document.title, '', pagePoster, 0, 0, 0);
                        }
                    }
                } catch (e) {}
            }

            // 5. High-resolution <img>, srcset & <picture> images
            var imgs = document.querySelectorAll('img');
            var imgCount = 0;
            for (var imIdx = 0; imIdx < imgs.length && imgCount < 60; imIdx++) {
                var img = imgs[imIdx];
                if (!img.__plexohImgBound) {
                    img.__plexohImgBound = true;
                    img.addEventListener('load', scanDomMedia);
                }
                var nw = img.naturalWidth || parseInt(img.getAttribute('width') || '0', 10) || 0;
                var nh = img.naturalHeight || parseInt(img.getAttribute('height') || '0', 10) || 0;
                var bestSrc = resolveBestFromSrcset(img.getAttribute('srcset') || img.getAttribute('data-srcset')) ||
                    img.getAttribute('data-original') ||
                    img.getAttribute('data-full-url') ||
                    img.getAttribute('data-src') ||
                    img.currentSrc ||
                    img.getAttribute('src') || '';
                if (!bestSrc) continue;
                var maxSide = Math.max(nw, nh);
                var minSide = Math.min(nw, nh);
                if (nw > 0 && nh > 0 && (maxSide < 320 || minSide < 220)) continue;
                var imgTitle = (img.getAttribute('alt') || img.getAttribute('title') || document.title || '').trim();
                emit(bestSrc, 'IMAGE', imgTitle, '', bestSrc, nw, nh, 0);
                imgCount++;
            }
        }

        var passiveTimer = null;
        function scheduleScan() {
            if (passiveTimer !== null) return;
            passiveTimer = window.setTimeout(function() {
                passiveTimer = null;
                scanDomMedia();
            }, 650);
        }

        window.addEventListener('scroll', scheduleScan, { passive: true, capture: true });
        window.addEventListener('yt-navigate-finish', scheduleScan);
        new MutationObserver(scheduleScan).observe(document.documentElement, { subtree: true, childList: true });
        scanDomMedia();
    })();
""".trimIndent()
