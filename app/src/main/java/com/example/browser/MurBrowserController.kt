package com.example.browser

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Message
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.coroutines.resume

private const val TAG = "MurBrowserController"

data class SearchSource(
    val title: String,
    val uri: String,
    val domain: String,
)

enum class BrowserDisplayMode {
    MUR_STUDIO,
    USER_SHEET,
}

enum class StudioWorkspaceMode {
    WEB,
    VIDEO,
    EMAIL,
}

data class EmailDraft(
    val id: String = "draft_${System.currentTimeMillis()}",
    val to: String = "",
    val subject: String = "",
    val body: String = "",
    val status: String = "draft", // "draft", "sent"
    val timestampMs: Long = System.currentTimeMillis(),
)

data class BrowserTabSummary(
    val id: String,
    val title: String = "Nueva pestaña",
    val url: String = "https://www.google.com",
    val active: Boolean = false,
)

data class BrowserState(
    val visible: Boolean = false,
    val displayMode: BrowserDisplayMode = BrowserDisplayMode.MUR_STUDIO,
    val studioMode: StudioWorkspaceMode = StudioWorkspaceMode.WEB,
    val openedByMur: Boolean = false,
    val url: String = "https://www.google.com",
    val title: String = "Navegador",
    val isLoading: Boolean = false,
    val progress: Int = 0,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val isVideoActive: Boolean = false,
    val isAdPlaying: Boolean = false,
    val emailDraft: EmailDraft? = null,
    val searchQueries: List<String> = emptyList(),
    val searchEntryPointHtml: String? = null,
    val searchSources: List<SearchSource> = emptyList(),
    val lastDomSummary: String = "",
    /** Motivo por el que la persona tiene el control del navegador (hand_over). */
    val handOverReason: String = "",
    val handOverSinceMs: Long = 0,
    /** Modo escritorio (UA Desktop Linux/Chrome). */
    val desktopMode: Boolean = false,
    /** Pestañas abiertas en el navegador estándar. */
    val tabs: List<BrowserTabSummary> = emptyList(),
    val activeTabId: String = "",
    /** Ventana emergente activa (OAuth Google, LinkedIn, Apple, Microsoft, Meta, etc.). */
    val hasPopupWindow: Boolean = false,
    val popupUrl: String = "",
    val popupTitle: String = "",
    /** Solicitud pendiente de selector de archivos (`input type="file"`). */
    val fileChooserRequestId: Long = 0L,
    /** Búsqueda dentro de la página activa. */
    val findMatchesCurrent: Int = 0,
    val findMatchesTotal: Int = 0,
)

data class VideoPlaybackTelemetry(
    val url: String = "",
    val title: String = "",
    val hasVideo: Boolean = false,
    val paused: Boolean = true,
    val ended: Boolean = false,
    val readyState: Int = 0,
    val currentTime: Double = 0.0,
    val muted: Boolean = false,
    val isWatchPage: Boolean = false,
    val unavailableError: String = "",
) {
    val isUnpausedPlaying: Boolean
        get() = hasVideo && !ended && !paused && unavailableError.isBlank()

    val isActivelyPlaying: Boolean
        get() = hasVideo && !ended && unavailableError.isBlank() &&
            (!paused || (readyState >= 2 && currentTime > 0.05))
}

class MurBrowserController(
    private val context: Context,
) {
    private data class BrowserTab(
        val id: String,
        var webView: WebView,
        var url: String = DEFAULT_HOME_URL,
        var title: String = "Navegador",
        var desktopMode: Boolean = false,
    )

    private val _state = MutableStateFlow(BrowserState())
    val state: StateFlow<BrowserState> = _state.asStateFlow()

    var onToastMessage: ((String) -> Unit)? = null

    private val json = Json { ignoreUnknownKeys = true }
    private val webContextWrapper = MutableContextWrapper(context.applicationContext)
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val tabs = mutableListOf<BrowserTab>()
    private var activeTabIndex: Int = -1
    private var tabCounter: Int = 0
    private var webView: WebView? = null
    private var popupWebView: WebView? = null
    private var pendingLoad: CompletableDeferred<Unit>? = null

    private var pendingFileCallback: ValueCallback<Array<Uri>>? = null
    private var pendingFileParams: WebChromeClient.FileChooserParams? = null
    private var fileChooserCounter: Long = 0L

    /** Última URL válida cuando el WebView se libera por ahorro de RAM en 2º plano. */
    private var suspendedUrlToRestore: String? = null

    fun show(
        displayMode: BrowserDisplayMode = BrowserDisplayMode.USER_SHEET,
        openedByMur: Boolean = false,
    ) {
        _state.update {
            it.copy(
                visible = true,
                displayMode = displayMode,
                openedByMur = openedByMur,
            )
        }
    }

    fun setDisplayMode(displayMode: BrowserDisplayMode) {
        _state.update {
            it.copy(
                displayMode = displayMode,
                openedByMur = if (displayMode == BrowserDisplayMode.USER_SHEET) false else it.openedByMur,
            )
        }
    }

    fun hide() {
        closePopupWindow()
        webView?.let { wv ->
            runCatching {
                wv.post {
                    runCatching {
                        wv.evaluateJavascript(
                            "(function(){ document.querySelectorAll('video,audio').forEach(function(m){ try{ m.pause(); }catch(e){} }); })()",
                            null,
                        )
                    }
                    runCatching { wv.onPause() }
                    runCatching { wv.pauseTimers() }
                }
            }
        }
        flushCookiesAsync()
        _state.update {
            it.copy(
                visible = false,
                openedByMur = false,
                isVideoActive = false,
                isAdPlaying = false,
                studioMode = StudioWorkspaceMode.WEB,
            )
        }
    }

    fun onAppBackgrounded() {
        webView?.let { wv ->
            wv.post {
                runCatching { wv.onPause() }
                runCatching { wv.pauseTimers() }
            }
        }
        popupWebView?.let { pwv ->
            pwv.post { runCatching { pwv.onPause() } }
        }
        flushCookiesAsync()
    }

    fun onAppForegrounded() {
        if (_state.value.visible) {
            webView?.let { wv ->
                wv.post {
                    runCatching { wv.onResume() }
                    runCatching { wv.resumeTimers() }
                }
            }
            popupWebView?.let { pwv ->
                pwv.post { runCatching { pwv.onResume() } }
            }
        }
    }

    fun close() {
        hide()
    }

    fun closeIfOpenedByMur() {
        val current = _state.value
        if (current.visible && current.openedByMur && !shouldKeepOpenOnTurnEnd(current)) {
            hide()
        }
    }

    fun recordSearchResult(
        queries: List<String>,
        searchEntryPointHtml: String?,
        sources: List<SearchSource>,
    ) {
        _state.update {
            it.copy(
                searchQueries = queries,
                searchEntryPointHtml = searchEntryPointHtml?.takeIf { html -> html.isNotBlank() },
                searchSources = sources,
            )
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun acquireWebView(hostContext: Context? = null): WebView = withContext(Dispatchers.Main) {
        if (hostContext != null && webContextWrapper.baseContext !== hostContext) {
            webContextWrapper.baseContext = hostContext
        }
        webView?.let { existing ->
            existing.onResume()
            existing.resumeTimers()
            return@withContext existing
        }

        val initialUrl = suspendedUrlToRestore
            ?.takeIf { it.isNotBlank() }
            ?: _state.value.url.takeIf { it.isNotBlank() && it != DEFAULT_HOME_URL }
        suspendedUrlToRestore = null

        val tabId = "tab_${++tabCounter}"
        val wv = createConfiguredWebView(
            tabId = tabId,
            desktopMode = _state.value.desktopMode,
            isPopup = false,
        )
        val tab = BrowserTab(
            id = tabId,
            webView = wv,
            url = initialUrl ?: DEFAULT_HOME_URL,
            title = "Navegador",
            desktopMode = _state.value.desktopMode,
        )
        tabs.clear()
        tabs += tab
        activeTabIndex = 0
        webView = wv
        syncTabSummaries()
        if (!initialUrl.isNullOrBlank()) {
            wv.loadUrl(initialUrl)
        }
        wv
    }

    fun currentPopupWebView(): WebView? = popupWebView

    @SuppressLint("SetJavaScriptEnabled")
    private fun createConfiguredWebView(
        tabId: String,
        desktopMode: Boolean,
        isPopup: Boolean,
    ): WebView {
        runCatching { WebView.enableSlowWholeDocumentDraw() }
        val cm = CookieManager.getInstance()
        runCatching { cm.setAcceptCookie(true) }

        return WebView(webContextWrapper).apply {
            setLayerType(View.LAYER_TYPE_NONE, null)
            setBackgroundColor(android.graphics.Color.WHITE)
            isFocusable = true
            isFocusableInTouchMode = true
            configureStandardWebSettings(this, desktopMode = desktopMode)
            runCatching { cm.setAcceptThirdPartyCookies(this, true) }

            setFindListener { activeMatchOrdinal, numberOfMatches, isDoneCounting ->
                if (!isPopup && isDoneCounting) {
                    _state.update {
                        it.copy(
                            findMatchesCurrent = if (numberOfMatches > 0) activeMatchOrdinal + 1 else 0,
                            findMatchesTotal = numberOfMatches,
                        )
                    }
                }
            }

            setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
                enqueueBrowserDownload(
                    url = url,
                    userAgent = userAgent,
                    contentDisposition = contentDisposition,
                    mimeType = mimeType,
                )
            }

            webChromeClient = object : WebChromeClient() {
                override fun onReceivedTitle(view: WebView?, title: String?) {
                    val clean = title?.trim().orEmpty()
                    if (clean.isEmpty()) return
                    if (isPopup) {
                        _state.update { it.copy(popupTitle = clean) }
                    } else {
                        tabs.firstOrNull { it.id == tabId }?.title = clean
                        if (isCurrentTab(tabId)) {
                            _state.update { it.copy(title = clean) }
                        }
                        syncTabSummaries()
                    }
                }

                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    if (!isPopup && isCurrentTab(tabId)) {
                        _state.update {
                            it.copy(
                                progress = newProgress.coerceIn(0, 100),
                                isLoading = newProgress < 96,
                            )
                        }
                    }
                    if (newProgress >= 95) {
                        view?.invalidate()
                    }
                }

                override fun onCreateWindow(
                    view: WebView?,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: Message?,
                ): Boolean {
                    val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                    closePopupWindowInternal(destroyView = true)
                    val pop = createConfiguredWebView(
                        tabId = "${tabId}_popup",
                        desktopMode = _state.value.desktopMode,
                        isPopup = true,
                    )
                    popupWebView = pop
                    _state.update {
                        it.copy(
                            hasPopupWindow = true,
                            popupUrl = "",
                            popupTitle = "Inicio de sesión",
                        )
                    }
                    transport.webView = pop
                    resultMsg.sendToTarget()
                    return true
                }

                override fun onCloseWindow(window: WebView?) {
                    if (isPopup || window === popupWebView) {
                        closePopupWindow()
                    }
                }

                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?,
                ): Boolean {
                    pendingFileCallback?.onReceiveValue(null)
                    pendingFileCallback = filePathCallback
                    pendingFileParams = fileChooserParams
                    val nextReqId = ++fileChooserCounter
                    _state.update { it.copy(fileChooserRequestId = nextReqId) }
                    return true
                }

                override fun onPermissionRequest(request: PermissionRequest?) {
                    if (request == null) return
                    val granted = mutableListOf<String>()
                    request.resources.orEmpty().forEach { res ->
                        when (res) {
                            PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID -> granted += res
                            PermissionRequest.RESOURCE_AUDIO_CAPTURE -> {
                                if (hasRuntimePermission(Manifest.permission.RECORD_AUDIO)) granted += res
                            }
                            PermissionRequest.RESOURCE_VIDEO_CAPTURE -> {
                                if (hasRuntimePermission(Manifest.permission.CAMERA)) granted += res
                            }
                        }
                    }
                    if (granted.isNotEmpty()) {
                        request.grant(granted.toTypedArray())
                    } else {
                        request.deny()
                    }
                }

                override fun onGeolocationPermissionsShowPrompt(
                    origin: String?,
                    callback: GeolocationPermissions.Callback?,
                ) {
                    val allowed = hasRuntimePermission(Manifest.permission.ACCESS_FINE_LOCATION) ||
                        hasRuntimePermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                    callback?.invoke(origin, allowed, false)
                }

                override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                    callback?.onCustomViewHidden()
                }

                override fun onHideCustomView() {}
            }

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): Boolean {
                    val uri = request?.url ?: return false
                    return handleNavigationUri(view, uri)
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    val cleanUrl = url.orEmpty()
                    if (isPopup) {
                        _state.update { it.copy(popupUrl = cleanUrl) }
                        return
                    }
                    if (cleanUrl.isNotBlank()) {
                        tabs.firstOrNull { it.id == tabId }?.url = cleanUrl
                    }
                    if (isCurrentTab(tabId)) {
                        _state.update {
                            it.copy(
                                url = cleanUrl.ifBlank { it.url },
                                isLoading = true,
                                progress = 10,
                                canGoBack = view?.canGoBack() ?: it.canGoBack,
                                canGoForward = view?.canGoForward() ?: it.canGoForward,
                            )
                        }
                    }
                    syncTabSummaries()
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    val cleanUrl = url.orEmpty()
                    if (isPopup) {
                        _state.update {
                            it.copy(
                                popupUrl = cleanUrl.ifBlank { it.popupUrl },
                                popupTitle = view?.title?.takeIf { t -> t.isNotBlank() } ?: it.popupTitle,
                            )
                        }
                        flushCookiesAsync()
                        return
                    }
                    val tab = tabs.firstOrNull { it.id == tabId }
                    if (tab != null) {
                        if (cleanUrl.isNotBlank()) tab.url = cleanUrl
                        val t = view?.title?.trim().orEmpty()
                        if (t.isNotBlank()) tab.title = t
                    }
                    if (isCurrentTab(tabId)) {
                        _state.update {
                            it.copy(
                                url = cleanUrl.ifBlank { it.url },
                                title = view?.title?.takeIf { t -> t.isNotBlank() } ?: it.title,
                                isLoading = false,
                                progress = 100,
                                canGoBack = view?.canGoBack() ?: false,
                                canGoForward = view?.canGoForward() ?: false,
                            )
                        }
                    }
                    syncTabSummaries()
                    view?.evaluateJavascript(AD_SKIP_JS, null)
                    view?.invalidate()
                    flushCookiesAsync()
                    pendingLoad?.complete(Unit)
                    pendingLoad = null
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: android.webkit.WebResourceError?,
                ) {
                    if (request?.isForMainFrame == true) {
                        Log.w(TAG, "Main frame WebView error: ${error?.description}")
                        if (!isPopup && isCurrentTab(tabId)) {
                            _state.update { it.copy(isLoading = false) }
                        }
                        pendingLoad?.complete(Unit)
                        pendingLoad = null
                    }
                }

                override fun onRenderProcessGone(
                    view: WebView?,
                    detail: android.webkit.RenderProcessGoneDetail?,
                ): Boolean {
                    Log.w(TAG, "WebView render process gone (didCrash=${detail?.didCrash()}); resetting WebView")
                    (view?.parent as? ViewGroup)?.removeView(view)
                    if (isPopup || popupWebView === view) {
                        closePopupWindowInternal(destroyView = false)
                        runCatching { view?.destroy() }
                        return true
                    }
                    val crashedTab = tabs.firstOrNull { it.webView === view }
                    if (crashedTab != null) {
                        suspendedUrlToRestore = crashedTab.url
                        tabs.remove(crashedTab)
                    }
                    if (webView === view) {
                        webView = null
                        activeTabIndex = -1
                    }
                    runCatching { view?.destroy() }
                    _state.update { it.copy(isLoading = false) }
                    syncTabSummaries()
                    pendingLoad?.complete(Unit)
                    pendingLoad = null
                    return true
                }
            }
        }
    }

    private fun handleNavigationUri(view: WebView?, uri: Uri): Boolean {
        val raw = uri.toString()
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme == "http" || scheme == "https" || scheme == "about" || scheme == "blob" || scheme == "data") {
            return false
        }
        // Intent URIs from LinkedIn / X / Google / etc.: keep inside browser via S.browser_fallback_url first!
        if (scheme == "intent") {
            val fallback = extractIntentFallbackUrl(raw)
            if (!fallback.isNullOrBlank()) {
                view?.loadUrl(fallback)
                return true
            }
        }
        // Do not launch external Store apps when an inline OAuth flow tries market:// or Play redirects
        if (scheme == "market") {
            return true
        }
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
        return true
    }

    fun attachToContainer(container: FrameLayout, wv: WebView) {
        if (webContextWrapper.baseContext !== container.context) {
            webContextWrapper.baseContext = container.context
        }
        (wv.parent as? ViewGroup)?.let { oldParent ->
            if (oldParent !== container) {
                oldParent.removeView(wv)
            }
        }
        if (wv.parent !== container) {
            container.removeAllViews()
            container.addView(
                wv,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        }
        wv.visibility = View.VISIBLE
        wv.setLayerType(View.LAYER_TYPE_NONE, null)
        wv.onResume()
        wv.resumeTimers()
        wv.invalidate()
    }

    fun attachPopupToContainer(container: FrameLayout, wv: WebView) {
        attachToContainer(container, wv)
    }

    fun releaseFromContainer(container: FrameLayout) {
        container.removeAllViews()
        if (webView?.parent == null && popupWebView?.parent == null) {
            webContextWrapper.baseContext = context.applicationContext
        }
    }

    fun releaseFromContainer(view: WebView) {
        (view.parent as? ViewGroup)?.removeView(view)
        if (webView?.parent == null && popupWebView?.parent == null) {
            webContextWrapper.baseContext = context.applicationContext
        }
    }

    fun closePopupWindow() {
        closePopupWindowInternal(destroyView = true)
    }

    private fun closePopupWindowInternal(destroyView: Boolean) {
        val pop = popupWebView
        popupWebView = null
        if (pop != null) {
            runCatching { (pop.parent as? ViewGroup)?.removeView(pop) }
            if (destroyView) {
                runCatching {
                    pop.stopLoading()
                    pop.destroy()
                }
            }
        }
        flushCookiesAsync()
        _state.update {
            it.copy(
                hasPopupWindow = false,
                popupUrl = "",
                popupTitle = "",
            )
        }
    }

    fun createFileChooserIntent(): Intent? {
        val params = pendingFileParams
        return runCatching {
            val base = params?.createIntent()
            val multiple = params?.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE
            if (base != null) {
                if (multiple) base.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                base
            } else {
                Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple)
                }
            }
        }.getOrNull()
    }

    fun completeFileChooser(uris: Array<Uri>?) {
        val cb = pendingFileCallback
        pendingFileCallback = null
        pendingFileParams = null
        runCatching { cb?.onReceiveValue(uris) }
    }

    suspend fun newTab(initialUrl: String = DEFAULT_HOME_URL): String {
        val cleanUrl = normalizeTarget(initialUrl)
        withContext(Dispatchers.Main) {
            if (tabs.isEmpty()) {
                acquireWebView()
            }
            if (tabs.size >= MAX_TABS) {
                val dropIdx = if (activeTabIndex == 0) 1 else 0
                val removed = tabs.removeAt(dropIdx)
                runCatching {
                    (removed.webView.parent as? ViewGroup)?.removeView(removed.webView)
                    removed.webView.destroy()
                }
            }
            val newId = "tab_${++tabCounter}"
            val desktop = _state.value.desktopMode
            val newWv = createConfiguredWebView(tabId = newId, desktopMode = desktop, isPopup = false)
            val newTab = BrowserTab(
                id = newId,
                webView = newWv,
                url = cleanUrl,
                title = "Nueva pestaña",
                desktopMode = desktop,
            )
            tabs += newTab
            activateTabAt(tabs.lastIndex)
            newWv.loadUrl(cleanUrl)
        }
        return "Nueva pestaña abierta en $cleanUrl"
    }

    suspend fun selectTab(tabId: String) {
        withContext(Dispatchers.Main) {
            val idx = tabs.indexOfFirst { it.id == tabId }
            if (idx >= 0) {
                closePopupWindowInternal(destroyView = true)
                activateTabAt(idx)
            }
        }
    }

    suspend fun closeTab(tabId: String) {
        withContext(Dispatchers.Main) {
            val idx = tabs.indexOfFirst { it.id == tabId }
            if (idx < 0) return@withContext
            if (tabs.size == 1) {
                val only = tabs.first()
                only.url = DEFAULT_HOME_URL
                only.title = "Navegador"
                only.webView.loadUrl(DEFAULT_HOME_URL)
                syncTabSummaries()
                return@withContext
            }
            val removed = tabs.removeAt(idx)
            runCatching {
                (removed.webView.parent as? ViewGroup)?.removeView(removed.webView)
                removed.webView.stopLoading()
                removed.webView.destroy()
            }
            val nextIdx = (idx.coerceAtMost(tabs.lastIndex)).coerceAtLeast(0)
            activateTabAt(nextIdx)
        }
    }

    private fun activateTabAt(index: Int) {
        if (index !in tabs.indices) return
        tabs.forEachIndexed { i, tab ->
            if (i != index) {
                runCatching { tab.webView.onPause() }
            }
        }
        activeTabIndex = index
        val active = tabs[index]
        webView = active.webView
        active.webView.onResume()
        active.webView.resumeTimers()
        _state.update {
            it.copy(
                url = active.url,
                title = active.title,
                desktopMode = active.desktopMode,
                canGoBack = active.webView.canGoBack(),
                canGoForward = active.webView.canGoForward(),
                activeTabId = active.id,
            )
        }
        syncTabSummaries()
    }

    private fun isCurrentTab(tabId: String): Boolean =
        tabs.getOrNull(activeTabIndex)?.id == tabId || tabs.isEmpty()

    private fun syncTabSummaries() {
        val activeId = tabs.getOrNull(activeTabIndex)?.id.orEmpty()
        val summaries = tabs.map {
            BrowserTabSummary(
                id = it.id,
                title = it.title.ifBlank { "Pestaña" },
                url = it.url,
                active = it.id == activeId,
            )
        }
        _state.update {
            it.copy(
                tabs = summaries,
                activeTabId = activeId,
            )
        }
    }

    suspend fun open(
        urlOrQuery: String,
        showSheet: Boolean = true,
        fromMur: Boolean = true,
    ): String {
        if (fromMur && isYouTubePlaybackTarget(urlOrQuery)) {
            return playVideo(urlOrQuery = urlOrQuery, autoSkipAds = true)
        }
        val targetUrl = normalizeTarget(urlOrQuery)
        if (showSheet) {
            _state.update {
                it.copy(
                    visible = true,
                    displayMode = if (fromMur) BrowserDisplayMode.MUR_STUDIO else BrowserDisplayMode.USER_SHEET,
                    openedByMur = fromMur,
                    url = targetUrl,
                    isLoading = true,
                )
            }
            delay(120L)
        }

        val deferred = CompletableDeferred<Unit>()
        withContext(Dispatchers.Main) {
            pendingLoad?.cancel()
            pendingLoad = deferred
            val wv = acquireWebView()
            tabs.getOrNull(activeTabIndex)?.url = targetUrl
            wv.loadUrl(targetUrl)
        }

        withTimeoutOrNull(12_000L) {
            deferred.await()
        }
        delay(450L)
        return readDomSummary()
    }

    suspend fun goBackUser(): Boolean = withContext(Dispatchers.Main) {
        val pop = popupWebView
        if (pop != null) {
            if (pop.canGoBack()) {
                pop.goBack()
            } else {
                closePopupWindow()
            }
            return@withContext true
        }
        val wv = webView ?: return@withContext false
        if (!wv.canGoBack()) return@withContext false
        wv.goBack()
        _state.update {
            it.copy(
                canGoBack = wv.canGoBack(),
                canGoForward = wv.canGoForward(),
            )
        }
        true
    }

    suspend fun goForwardUser(): Boolean = withContext(Dispatchers.Main) {
        val pop = popupWebView
        if (pop != null && pop.canGoForward()) {
            pop.goForward()
            return@withContext true
        }
        val wv = webView ?: return@withContext false
        if (!wv.canGoForward()) return@withContext false
        wv.goForward()
        _state.update {
            it.copy(
                canGoBack = wv.canGoBack(),
                canGoForward = wv.canGoForward(),
            )
        }
        true
    }

    suspend fun reloadUser() = withContext(Dispatchers.Main) {
        popupWebView?.reload() ?: webView?.reload()
    }

    suspend fun setDesktopMode(enabled: Boolean) = withContext(Dispatchers.Main) {
        _state.update { it.copy(desktopMode = enabled) }
        val wv = webView ?: return@withContext
        tabs.getOrNull(activeTabIndex)?.desktopMode = enabled
        applyUserAgent(wv, enabled)
        wv.settings.useWideViewPort = true
        wv.settings.loadWithOverviewMode = true
        wv.reload()
    }

    suspend fun findInPage(query: String) = withContext(Dispatchers.Main) {
        val wv = webView ?: return@withContext
        val clean = query.trim()
        if (clean.isEmpty()) {
            wv.clearMatches()
            _state.update { it.copy(findMatchesCurrent = 0, findMatchesTotal = 0) }
        } else {
            wv.findAllAsync(clean)
        }
    }

    suspend fun findNext(forward: Boolean = true) = withContext(Dispatchers.Main) {
        webView?.findNext(forward)
    }

    suspend fun clearFindInPage() = withContext(Dispatchers.Main) {
        webView?.clearMatches()
        _state.update { it.copy(findMatchesCurrent = 0, findMatchesTotal = 0) }
    }

    suspend fun clearBrowsingData(clearCookies: Boolean = true) = withContext(Dispatchers.Main) {
        webView?.clearCache(true)
        webView?.clearFormData()
        if (clearCookies) {
            runCatching { CookieManager.getInstance().removeAllCookies(null) }
            runCatching { CookieManager.getInstance().flush() }
            runCatching { WebStorage.getInstance().deleteAllData() }
        }
        webView?.reload()
        onToastMessage?.invoke(
            if (clearCookies) "Sesiones y cookies del navegador limpiadas." else "Caché web limpiada.",
        )
    }

    /**
     * Libera memoria del WebView bajo presión del sistema (`onTrimMemory` / 2º plano).
     * Nunca destruye una sesión visible, en reproducción o en `hand_over`.
     */
    fun trimMemory(level: Int) {
        val current = _state.value
        val critical = level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_COMPLETE ||
            level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN

        // Cerrar pestañas inactivas si hay varias y hay presión de RAM
        if (tabs.size > 1 && level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE) {
            val active = tabs.getOrNull(activeTabIndex)
            val toDrop = tabs.filter { it !== active }
            toDrop.forEach { tab ->
                tabs.remove(tab)
                runCatching {
                    (tab.webView.parent as? ViewGroup)?.removeView(tab.webView)
                    tab.webView.stopLoading()
                    tab.webView.destroy()
                }
            }
            activeTabIndex = if (tabs.isEmpty()) -1 else 0
            syncTabSummaries()
        }

        if (!current.visible &&
            !current.isVideoActive &&
            current.handOverReason.isBlank() &&
            critical
        ) {
            // Guardar URL actual y destruir el WebView inactivo para liberar ~70-140 MB de Chromium RAM
            val urlToKeep = current.url.takeIf { it.isNotBlank() && it != DEFAULT_HOME_URL }
            if (urlToKeep != null) {
                suspendedUrlToRestore = urlToKeep
            }
            flushCookiesAsync()
            destroy()
            return
        }

        webView?.let { wv ->
            wv.post {
                runCatching {
                    if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
                        wv.clearCache(false)
                    }
                    wv.freeMemory()
                }
            }
        }
    }

    /**
     * Entrega el control de la página a la persona (login, CAPTCHA, pago):
     * tarjeta "tu turno" en la UI y MUR espera. Las contraseñas nunca pasan por
     * el modelo. Se libera sola a los [HAND_OVER_TIMEOUT_MS].
     */
    fun handOver(reason: String): String {
        val cleanReason = reason.trim().ifBlank { "necesito que la persona tome el control" }
        _state.update {
            it.copy(
                handOverReason = cleanReason,
                handOverSinceMs = System.currentTimeMillis(),
                visible = true,
                displayMode = BrowserDisplayMode.USER_SHEET,
            )
        }
        return "Entregué el control a la persona ($cleanReason). No interactúes con la página hasta que termine; cuando vuelva, lee de nuevo (read) antes de continuar."
    }

    /** La persona pulsó "Listo": MUR recupera el control. */
    fun finishHandOver() {
        flushCookiesAsync()
        _state.update { it.copy(handOverReason = "", handOverSinceMs = 0) }
    }

    fun isHandedOver(): Boolean = _state.value.handOverReason.isNotBlank()

    private fun expireHandOverIfNeeded(): Boolean {
        val state = _state.value
        if (state.handOverReason.isBlank()) return false
        val elapsed = System.currentTimeMillis() - state.handOverSinceMs
        if (elapsed < HAND_OVER_TIMEOUT_MS) return false
        finishHandOver()
        return true
    }

    suspend fun interact(action: String, target: String = "", value: String = ""): String {
        val act = action.trim().lowercase()
        if (act == "close" || act == "cerrar") {
            hide()
            return "Cerré la vista del navegador en pantalla."
        }
        if (isHandedOver()) {
            if (!expireHandOverIfNeeded()) {
                return "La persona tiene el control del navegador ahora (${_state.value.handOverReason}). Espera su señal y no interactúes con la página."
            }
        }
        if (act == "read" || act == "leer") {
            return readDomSummary()
        }
        if (act == "desktop_mode" || act == "modo_escritorio") {
            val enable = target.lowercase() !in setOf("off", "false", "mobile", "movil")
            setDesktopMode(enable)
            return if (enable) "Activé la vista de escritorio en el navegador." else "Volví a la vista móvil en el navegador."
        }

        val deferred = CompletableDeferred<Unit>()
        val jsFeedback: String = withContext(Dispatchers.Main) {
            val wv = popupWebView ?: acquireWebView()
            when (act) {
                "back", "atras" -> {
                    if (!wv.canGoBack()) {
                        return@withContext "No hay página anterior en el historial."
                    }
                    pendingLoad?.cancel()
                    pendingLoad = deferred
                    wv.goBack()
                    "Navegando atrás."
                }
                "forward", "adelante" -> {
                    if (!wv.canGoForward()) {
                        return@withContext "No hay página siguiente en el historial."
                    }
                    pendingLoad?.cancel()
                    pendingLoad = deferred
                    wv.goForward()
                    "Avanzando en el historial."
                }
                "scroll_down", "bajar" -> {
                    evaluateJsSuspend(
                        wv,
                        "window.scrollBy({top: Math.round(window.innerHeight * 0.78), behavior: 'smooth'}); 'ok';",
                    )
                    "Desplazado hacia abajo."
                }
                "scroll_up", "subir" -> {
                    evaluateJsSuspend(
                        wv,
                        "window.scrollBy({top: -Math.round(window.innerHeight * 0.78), behavior: 'smooth'}); 'ok';",
                    )
                    "Desplazado hacia arriba."
                }
                "click", "tocar" -> {
                    pendingLoad?.cancel()
                    pendingLoad = deferred
                    val escaped = jsonStringLiteral(target)
                    evaluateJsSuspend(wv, buildClickScript(escaped))
                }
                "type", "escribir" -> {
                    val escapedTarget = jsonStringLiteral(target)
                    val escapedVal = jsonStringLiteral(value)
                    evaluateJsSuspend(wv, buildTypeScript(escapedTarget, escapedVal))
                }
                "submit", "enviar" -> {
                    pendingLoad?.cancel()
                    pendingLoad = deferred
                    val escapedTarget = jsonStringLiteral(target)
                    evaluateJsSuspend(wv, buildSubmitScript(escapedTarget))
                }
                "skip_ad", "saltar_publicidad", "saltar" -> {
                    evaluateJsSuspend(wv, AD_SKIP_JS)
                    "Salto de publicidad ejecutado."
                }
                "play", "reproducir" -> {
                    val res = evaluateJsSuspend(
                        wv,
                        "(function(){ var v = document.querySelector('video'); if (!v) return 'none'; try { v.muted = false; v.volume = 1.0; v.play(); } catch(e){} return 'ok'; })()",
                    )
                    if (res == "ok") {
                        _state.update { it.copy(isVideoActive = true, studioMode = StudioWorkspaceMode.VIDEO) }
                        "Video reproduciendo."
                    } else {
                        "[error] No hay ningún elemento <video> activo en la página actual."
                    }
                }
                "pause", "pausar" -> {
                    val res = evaluateJsSuspend(
                        wv,
                        "(function(){ var v = document.querySelector('video'); if (!v) return 'none'; v.pause(); return 'ok'; })()",
                    )
                    if (res == "ok") {
                        _state.update { it.copy(isVideoActive = false) }
                        "Video pausado."
                    } else {
                        "[error] No hay ningún elemento <video> activo en la página actual."
                    }
                }
                "mute", "silenciar" -> {
                    val res = evaluateJsSuspend(
                        wv,
                        "(function(){ var vs = document.querySelectorAll('video'); if (!vs.length) return 'none'; vs.forEach(function(v){ v.muted = true; }); return 'ok'; })()",
                    )
                    if (res == "ok") "Video silenciado." else "[error] No hay ningún elemento <video> para silenciar."
                }
                "unmute", "activar_sonido" -> {
                    val res = evaluateJsSuspend(
                        wv,
                        "(function(){ var vs = document.querySelectorAll('video'); if (!vs.length) return 'none'; vs.forEach(function(v){ v.muted = false; v.volume = 1.0; }); return 'ok'; })()",
                    )
                    if (res == "ok") "Sonido activado." else "[error] No hay ningún elemento <video> para activar sonido."
                }
                "seek", "avanzar" -> {
                    val sec = value.toFloatOrNull() ?: 10f
                    val res = evaluateJsSuspend(
                        wv,
                        "(function(){ var v = document.querySelector('video'); if (!v) return 'none'; v.currentTime += $sec; return 'ok'; })()",
                    )
                    if (res == "ok") "Video desplazado $sec segundos." else "[error] No hay ningún elemento <video> para avanzar."
                }
                else -> "[error] Acción no reconocida ($act). Usa click, type, submit, scroll_down, scroll_up, back, forward, read, desktop_mode, close, play, pause, skip_ad, mute, unmute o seek."
            }
        }

        if (act in setOf("click", "tocar", "submit", "enviar", "back", "atras", "forward", "adelante")) {
            withTimeoutOrNull(4_500L) { deferred.await() }
            delay(450L)
        } else {
            delay(320L)
        }

        val dom = readDomSummary()
        return "$jsFeedback\n\n$dom"
    }

    suspend fun readDomSummary(): String {
        val rawJson = withContext(Dispatchers.Main) {
            val wv = popupWebView ?: acquireWebView()
            evaluateJsSuspend(wv, DOM_READER_JS)
        }
        val formatted = formatDomSummary(rawJson)
        _state.update { it.copy(lastDomSummary = formatted) }
        return formatted
    }

    fun setStudioMode(mode: StudioWorkspaceMode) {
        _state.update { it.copy(studioMode = mode) }
    }

    fun setEmailDraft(draft: EmailDraft?) {
        _state.update {
            it.copy(
                emailDraft = draft,
                studioMode = if (draft != null) StudioWorkspaceMode.EMAIL else it.studioMode,
            )
        }
    }

    suspend fun skipAdsNow(): Boolean = withContext(Dispatchers.Main) {
        val wv = webView ?: return@withContext false
        val res = evaluateJsSuspend(wv, AD_SKIP_JS)
        res.contains("true", ignoreCase = true)
    }

    suspend fun playVideo(urlOrQuery: String, autoSkipAds: Boolean = true): String {
        val clean = urlOrQuery.trim()
        if (clean.isBlank()) {
            return "[error] Falta indicar qué video, canción o URL reproducir en video_play(url_or_query)."
        }

        val directId = extractYouTubeVideoIdFromUrl(clean)
        val isSearchResultsUrl = clean.contains("youtube.com/results", ignoreCase = true)
        val isHttpUrl = clean.startsWith("http://", ignoreCase = true) || clean.startsWith("https://", ignoreCase = true)

        var resolvedTitle = ""
        val targetUrl = when {
            directId != null -> "https://m.youtube.com/watch?v=$directId"
            isHttpUrl && !isSearchResultsUrl -> clean
            else -> {
                val searchQuery = cleanYouTubeSearchQuery(
                    if (isSearchResultsUrl) {
                        runCatching { Uri.parse(clean).getQueryParameter("search_query") }.getOrNull().orEmpty().ifBlank { clean }
                    } else {
                        clean
                    },
                )
                val resolved = fetchFirstYouTubeVideo(searchQuery)
                if (resolved != null) {
                    resolvedTitle = resolved.second
                    "https://m.youtube.com/watch?v=${resolved.first}"
                } else {
                    "https://m.youtube.com/results?search_query=${URLEncoder.encode(searchQuery, "UTF-8")}"
                }
            }
        }

        _state.update {
            it.copy(
                visible = true,
                displayMode = BrowserDisplayMode.MUR_STUDIO,
                studioMode = StudioWorkspaceMode.VIDEO,
                openedByMur = true,
                isVideoActive = false,
                isAdPlaying = false,
                url = targetUrl,
                title = resolvedTitle.ifBlank { it.title },
                isLoading = true,
            )
        }
        delay(180L)

        val deferred = CompletableDeferred<Unit>()
        withContext(Dispatchers.Main) {
            pendingLoad?.cancel()
            pendingLoad = deferred
            val wv = acquireWebView()
            wv.setLayerType(View.LAYER_TYPE_NONE, null)
            wv.onResume()
            wv.resumeTimers()
            wv.loadUrl(targetUrl)
        }

        withTimeoutOrNull(11_000L) { deferred.await() }
        delay(700L)

        if (targetUrl.contains("youtube.com/results", ignoreCase = true)) {
            var clickedWatch = "none"
            val navDeferred = CompletableDeferred<Unit>()
            for (clickAttempt in 0 until 4) {
                clickedWatch = withContext(Dispatchers.Main) {
                    pendingLoad?.cancel()
                    pendingLoad = navDeferred
                    val wv = acquireWebView()
                    evaluateJsSuspend(wv, CLICK_FIRST_YOUTUBE_VIDEO_JS)
                }
                if (clickedWatch.startsWith("clicked")) break
                delay(650L)
            }
            if (clickedWatch.startsWith("clicked")) {
                withTimeoutOrNull(8_000L) { navDeferred.await() }
                delay(850L)
            }
        }

        if (autoSkipAds) {
            skipAdsNow()
        }

        var telemetry = VideoPlaybackTelemetry(url = targetUrl, title = resolvedTitle)
        for (attempt in 0 until 8) {
            val shouldClickOverlay = attempt == 0 || attempt == 2 || attempt == 4
            val rawTelemetry = withContext(Dispatchers.Main) {
                val wv = acquireWebView()
                evaluateJsSuspend(
                    wv,
                    if (shouldClickOverlay) PLAY_AND_PROBE_VIDEO_JS else PROBE_VIDEO_ONLY_JS,
                )
            }
            telemetry = parseVideoPlaybackTelemetry(rawTelemetry)
            if (telemetry.unavailableError.isNotBlank() || telemetry.isUnpausedPlaying) {
                break
            }
            delay(700L)
        }

        val finalUrl = telemetry.url.ifBlank { _state.value.url.ifBlank { targetUrl } }
        val finalTitle = telemetry.title.ifBlank { resolvedTitle.ifBlank { clean } }
        val actuallyPlaying = telemetry.isActivelyPlaying

        _state.update {
            it.copy(
                url = finalUrl,
                title = finalTitle,
                isLoading = false,
                isVideoActive = actuallyPlaying,
                studioMode = if (telemetry.hasVideo || telemetry.isWatchPage) {
                    StudioWorkspaceMode.VIDEO
                } else {
                    StudioWorkspaceMode.WEB
                },
            )
        }

        return when {
            actuallyPlaying -> {
                val audioNote = if (telemetry.muted) " (audio silenciado; usa video_control unmute si hace falta)" else " con audio activo"
                "Reproduciendo ahora en la pantalla de estudio detrás de ti: \"$finalTitle\" ($finalUrl)$audioNote. El reproductor sigue abierto y sonando."
            }
            telemetry.hasVideo && telemetry.paused -> {
                "[error] Abrí \"$finalTitle\" ($finalUrl), pero el reproductor sigue en pausa o bloqueado (${telemetry.unavailableError.ifBlank { "requiere toque o fallo de carga" }}). NO afirmes que ya está sonando."
            }
            else -> {
                "[error] No se pudo iniciar ningún video en reproducción en $finalUrl (${telemetry.unavailableError.ifBlank { "sin reproductor <video> activo" }}). NO digas que quedó sonando."
            }
        }
    }

    private suspend fun fetchFirstYouTubeVideo(query: String): Pair<String, String>? = withContext(Dispatchers.IO) {
        runCatching {
            val searchUrl = "https://www.youtube.com/results?search_query=${URLEncoder.encode(query, "UTF-8")}"
            val conn = (URL(searchUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5_000
                readTimeout = 6_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", DESKTOP_CHROME_UA)
                setRequestProperty("Accept-Language", "es-ES,es;q=0.9,en;q=0.8")
            }
            try {
                if (conn.responseCode !in 200..299) return@runCatching null
                val html = conn.inputStream.bufferedReader().use { it.readText() }
                extractFirstYouTubeVideoFromHtml(html)
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    suspend fun controlVideo(action: String, value: String = ""): String {
        val act = action.trim().lowercase()
        return withContext(Dispatchers.Main) {
            val wv = acquireWebView()
            when (act) {
                "skip_ad", "saltar", "saltar_publicidad" -> {
                    val skipped = evaluateJsSuspend(wv, AD_SKIP_JS)
                    "Salto de publicidad ejecutado en el video (anuncio saltado: $skipped)."
                }
                "play", "reproducir" -> {
                    val res = evaluateJsSuspend(wv, "(function(){ var v = document.querySelector('video'); if (!v) return 'none'; try { v.muted = false; v.volume = 1.0; v.play(); } catch(e){} return 'ok'; })()")
                    if (res == "ok") {
                        _state.update { it.copy(isVideoActive = true, studioMode = StudioWorkspaceMode.VIDEO) }
                        "Reproducción de video reanudada."
                    } else {
                        _state.update { it.copy(isVideoActive = false) }
                        "[error] No hay ningún video activo en el reproductor para reanudar."
                    }
                }
                "pause", "pausar" -> {
                    val res = evaluateJsSuspend(wv, "(function(){ var v = document.querySelector('video'); if (!v) return 'none'; v.pause(); return 'ok'; })()")
                    if (res == "ok") {
                        _state.update { it.copy(isVideoActive = false) }
                        "Video pausado."
                    } else {
                        "[error] No hay ningún video cargado para pausar."
                    }
                }
                "mute", "silenciar" -> {
                    val res = evaluateJsSuspend(wv, "(function(){ var vs = document.querySelectorAll('video'); if (!vs.length) return 'none'; vs.forEach(function(v){ v.muted = true; }); return 'ok'; })()")
                    if (res == "ok") "Video silenciado." else "[error] No hay ningún video cargado para silenciar."
                }
                "unmute", "activar_sonido" -> {
                    val res = evaluateJsSuspend(wv, "(function(){ var vs = document.querySelectorAll('video'); if (!vs.length) return 'none'; vs.forEach(function(v){ v.muted = false; v.volume = 1.0; }); return 'ok'; })()")
                    if (res == "ok") "Sonido del video activado." else "[error] No hay ningún video cargado para activar el sonido."
                }
                "seek", "avanzar" -> {
                    val sec = value.toFloatOrNull() ?: 10f
                    val res = evaluateJsSuspend(wv, "(function(){ var v = document.querySelector('video'); if (!v) return 'none'; v.currentTime += $sec; return 'ok'; })()")
                    if (res == "ok") "Video desplazado $sec segundos." else "[error] No hay ningún video cargado para avanzar."
                }
                else -> "[error] Acción de video no reconocida: $action. Usa play, pause, skip_ad, mute, unmute o seek."
            }
        }
    }

    suspend fun handleEmailAction(
        action: String,
        to: String = "",
        subject: String = "",
        body: String = "",
        emailId: String = "",
    ): String {
        val act = action.trim().lowercase()
        return when (act) {
            "draft", "redactar" -> {
                val cleanTo = to.trim()
                val cleanSubj = subject.trim().ifBlank { "Sin asunto" }
                val cleanBody = body.trim()
                val draft = EmailDraft(
                    to = cleanTo,
                    subject = cleanSubj,
                    body = cleanBody,
                    status = "draft",
                )
                _state.update {
                    it.copy(
                        visible = true,
                        displayMode = BrowserDisplayMode.MUR_STUDIO,
                        studioMode = StudioWorkspaceMode.EMAIL,
                        openedByMur = true,
                        emailDraft = draft,
                    )
                }
                "Borrador preparado en tu pantalla de estudio para $cleanTo con asunto \"$cleanSubj\". Puedes verlo detrás de ti para revisarlo antes de enviar."
            }
            "send", "enviar" -> {
                val curDraft = _state.value.emailDraft
                val targetTo = to.trim().ifBlank { curDraft?.to.orEmpty() }
                val targetSubj = subject.trim().ifBlank { curDraft?.subject.orEmpty() }.ifBlank { "Sin asunto" }
                val targetBody = body.trim().ifBlank { curDraft?.body.orEmpty() }
                if (targetTo.isBlank()) {
                    return "Falta indicar el destinatario del correo (to)."
                }
                val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:${Uri.encode(targetTo)}")).apply {
                    putExtra(Intent.EXTRA_SUBJECT, targetSubj)
                    putExtra(Intent.EXTRA_TEXT, targetBody)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching { context.startActivity(intent) }
                _state.update {
                    it.copy(
                        studioMode = StudioWorkspaceMode.EMAIL,
                        emailDraft = (curDraft ?: EmailDraft()).copy(
                            to = targetTo,
                            subject = targetSubj,
                            body = targetBody,
                            status = "sent",
                        ),
                    )
                }
                "Correo preparado y enviado a $targetTo con asunto \"$targetSubj\"."
            }
            "read", "leer" -> {
                val notifs = com.example.notifications.NotificationBridgeRepository.notifications.value
                val item = if (emailId.isNotBlank()) {
                    notifs.firstOrNull { it.id == emailId }
                } else {
                    notifs.firstOrNull {
                        it.packageName == "com.google.android.gm" ||
                            it.packageName.contains("mail", ignoreCase = true) ||
                            (to.isNotBlank() && it.displayOrigin.contains(to, ignoreCase = true)) ||
                            (subject.isNotBlank() && it.title.contains(subject, ignoreCase = true))
                    }
                }
                if (item != null) {
                    com.example.notifications.NotificationBridgeRepository.markReadByMur(item.id)
                    val draft = EmailDraft(
                        to = item.displayOrigin,
                        subject = item.title,
                        body = item.content,
                        status = "read",
                    )
                    _state.update {
                        it.copy(
                            visible = true,
                            displayMode = BrowserDisplayMode.MUR_STUDIO,
                            studioMode = StudioWorkspaceMode.EMAIL,
                            openedByMur = true,
                            emailDraft = draft,
                        )
                    }
                    "Correo en pantalla de estudio (${item.appName}):\nDe: ${item.displayOrigin}\nAsunto: ${item.title}\nMensaje: ${item.content}"
                } else {
                    val cur = _state.value.emailDraft
                    if (cur != null) {
                        "Borrador actual en pantalla: Para: ${cur.to}, Asunto: ${cur.subject}\nMensaje: ${cur.body}"
                    } else {
                        "No encontré correos nuevos en las notificaciones del teléfono para leer."
                    }
                }
            }
            "reply", "responder" -> {
                val notifs = com.example.notifications.NotificationBridgeRepository.notifications.value
                val original = if (emailId.isNotBlank()) {
                    notifs.firstOrNull { it.id == emailId }
                } else {
                    notifs.firstOrNull {
                        it.packageName == "com.google.android.gm" ||
                            it.packageName.contains("mail", ignoreCase = true)
                    }
                }
                val replyTo = original?.displayOrigin ?: to.trim()
                val replySubj = if (original != null && !original.title.startsWith("Re:", ignoreCase = true)) {
                    "Re: ${original.title}"
                } else original?.title ?: subject.trim().ifBlank { "Re: Correo" }
                val draft = EmailDraft(
                    to = replyTo,
                    subject = replySubj,
                    body = body.trim(),
                    status = "draft",
                )
                _state.update {
                    it.copy(
                        visible = true,
                        displayMode = BrowserDisplayMode.MUR_STUDIO,
                        studioMode = StudioWorkspaceMode.EMAIL,
                        openedByMur = true,
                        emailDraft = draft,
                    )
                }
                "Borrador de respuesta preparado para $replyTo con asunto \"$replySubj\". Visible en tu pantalla de estudio detrás de ti."
            }
            else -> "Acción de correo no reconocida: $action. Usa draft, send, read o reply."
        }
    }

    fun openExternal(url: String? = null): Boolean {
        val target = (url?.takeIf { it.isNotBlank() } ?: _state.value.url)
            .let { normalizeTarget(it) }
        return runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrElse {
            Log.w(TAG, "Could not open external browser for $target", it)
            false
        }
    }

    fun destroy() {
        pendingLoad?.cancel()
        pendingLoad = null
        completeFileChooser(null)
        closePopupWindowInternal(destroyView = true)
        tabs.forEach { tab ->
            runCatching {
                (tab.webView.parent as? ViewGroup)?.removeView(tab.webView)
                tab.webView.stopLoading()
                tab.webView.destroy()
            }
        }
        tabs.clear()
        activeTabIndex = -1
        webView?.let { wv ->
            runCatching {
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.stopLoading()
                wv.destroy()
            }
        }
        webView = null
        syncTabSummaries()
    }

    private fun enqueueBrowserDownload(
        url: String?,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?,
    ) {
        val target = url?.trim().orEmpty()
        if (!target.startsWith("http://", ignoreCase = true) &&
            !target.startsWith("https://", ignoreCase = true)
        ) {
            openExternal(target)
            return
        }
        runCatching {
            val filename = URLUtil.guessFileName(target, contentDisposition, mimeType)
            val request = DownloadManager.Request(Uri.parse(target)).apply {
                setMimeType(mimeType)
                val cookies = runCatching { CookieManager.getInstance().getCookie(target) }.getOrNull()
                if (!cookies.isNullOrBlank()) addRequestHeader("Cookie", cookies)
                if (!userAgent.isNullOrBlank()) addRequestHeader("User-Agent", userAgent)
                setTitle(filename)
                setDescription("Descargando desde el navegador de MUR")
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, filename)
            }
            val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
            dm?.enqueue(request)
            onToastMessage?.invoke("Descargando $filename…")
        }.onFailure { err ->
            Log.w(TAG, "Download enqueue failed for $target", err)
            onToastMessage?.invoke("No se pudo iniciar la descarga en segundo plano.")
        }
    }

    private fun hasRuntimePermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun flushCookiesAsync() {
        ioScope.launch {
            runCatching { CookieManager.getInstance().flush() }
        }
    }

    private fun normalizeTarget(raw: String): String {
        val clean = raw.trim()
        if (clean.isEmpty()) return DEFAULT_HOME_URL
        if (clean.startsWith("http://", ignoreCase = true) || clean.startsWith("https://", ignoreCase = true)) {
            return clean
        }
        if (!clean.contains(' ') && clean.contains('.')) {
            return "https://$clean"
        }
        return "https://www.google.com/search?q=${URLEncoder.encode(clean, "UTF-8")}"
    }

    private suspend fun evaluateJsSuspend(wv: WebView, script: String): String =
        suspendCancellableCoroutine { cont ->
            wv.evaluateJavascript(script) { result ->
                if (cont.isActive) {
                    val decoded = decodeJsStringResult(result)
                    cont.resume(decoded)
                }
            }
        }

    private fun decodeJsStringResult(raw: String?): String {
        if (raw == null || raw == "null") return ""
        return runCatching {
            val parsed = json.parseToJsonElement(raw)
            (parsed as? JsonPrimitive)?.contentOrNull ?: raw
        }.getOrElse { raw }
    }

    private fun formatDomSummary(rawJson: String): String {
        if (rawJson.isBlank()) return "Página aún cargando o sin contenido legible."
        return runCatching {
            val obj = json.parseToJsonElement(rawJson).jsonObject
            val title = obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val url = obj["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val text = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val inputs = (obj["inputs"] as? JsonArray).orEmpty()
            val clickables = (obj["clickables"] as? JsonArray).orEmpty()

            buildString {
                appendLine("Página actual: $title")
                appendLine("URL: $url")
                if (inputs.isNotEmpty()) {
                    appendLine("Campos de texto:")
                    inputs.forEach { el ->
                        val item = el.jsonObject
                        val desc = item["desc"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val sel = item["sel"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        appendLine("- $desc (selector: $sel)")
                    }
                }
                if (clickables.isNotEmpty()) {
                    appendLine("Elementos interactivos:")
                    clickables.forEach { el ->
                        val item = el.jsonObject
                        val label = item["label"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val sel = item["sel"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        appendLine("- \"$label\" (selector: $sel)")
                    }
                }
                if (text.isNotBlank()) {
                    appendLine("Contenido visible:")
                    append(text.take(2000))
                }
            }.trim()
        }.getOrElse {
            rawJson.take(2000)
        }
    }

    private fun jsonStringLiteral(raw: String): String =
        JsonPrimitive(raw).toString()

    private fun buildClickScript(targetLiteral: String): String = """
        (function() {
          var q = $targetLiteral.trim();
          var lower = q.toLowerCase();
          var el = null;
          try { if (q) el = document.querySelector(q); } catch(e) {}
          if (!el && lower) {
            var candidates = Array.prototype.slice.call(
              document.querySelectorAll('a,button,input[type=submit],input[type=button],[role=button],[onclick],ytm-video-with-context-renderer a,ytd-video-renderer a')
            );
            var bestScore = 0;
            var words = lower.split(/\s+/).filter(function(w){ return w.length >= 2; });
            for (var i = 0; i < candidates.length; i++) {
              var c = candidates[i];
              var r = c.getBoundingClientRect();
              if (r.width <= 0 || r.height <= 0) continue;
              var txt = ((c.innerText || c.textContent || c.value || c.getAttribute('aria-label') || c.getAttribute('title') || '') + '').replace(/\s+/g, ' ').trim().toLowerCase();
              if (!txt) continue;
              if (txt === lower || txt.indexOf(lower) !== -1) { el = c; break; }
              if (words.length >= 2) {
                var hits = 0;
                for (var w = 0; w < words.length; w++) {
                  if (txt.indexOf(words[w]) !== -1) hits++;
                }
                if (hits >= Math.ceil(words.length * 0.6) && hits > bestScore) {
                  bestScore = hits;
                  el = c;
                }
              }
            }
          }
          if (!el) return '[error] No encontré un botón o enlace que coincida con: ' + q;
          el.scrollIntoView({behavior: 'smooth', block: 'center'});
          el.focus();
          el.click();
          return 'Hice clic en: ' + ((el.innerText || el.value || el.getAttribute('aria-label') || q) + '').trim().slice(0, 80);
        })();
    """.trimIndent()

    private fun buildTypeScript(targetLiteral: String, valueLiteral: String): String = """
        (function() {
          var q = $targetLiteral.trim();
          var val = $valueLiteral;
          var lower = q.toLowerCase();
          var el = null;
          try { if (q) el = document.querySelector(q); } catch(e) {}
          if (!el) {
            var inputs = Array.prototype.slice.call(
              document.querySelectorAll('input:not([type=hidden]),textarea,[contenteditable=true]')
            );
            for (var i = 0; i < inputs.length; i++) {
              var inp = inputs[i];
              var r = inp.getBoundingClientRect();
              if (r.width <= 0 || r.height <= 0) continue;
              if (!lower) { el = inp; break; }
              var meta = ((inp.placeholder || '') + ' ' + (inp.name || '') + ' ' + (inp.getAttribute('aria-label') || '') + ' ' + (inp.id || '')).toLowerCase();
              if (meta.indexOf(lower) !== -1) { el = inp; break; }
            }
            if (!el && inputs.length > 0) el = inputs[0];
          }
          if (!el) return '[error] No encontré ningún campo de texto visible en la página.';
          el.scrollIntoView({behavior: 'smooth', block: 'center'});
          el.focus();
          if (el.isContentEditable) {
            el.innerText = val;
          } else {
            var proto = el.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
            var setter = Object.getOwnPropertyDescriptor(proto, 'value');
            if (setter && setter.set) {
              setter.set.call(el, val);
            } else {
              el.value = val;
            }
          }
          el.dispatchEvent(new Event('input', {bubbles: true}));
          el.dispatchEvent(new Event('change', {bubbles: true}));
          return 'Escribí "' + val.slice(0, 60) + '" en el campo.';
        })();
    """.trimIndent()

    private fun buildSubmitScript(targetLiteral: String): String = """
        (function() {
          var q = $targetLiteral.trim();
          var el = null;
          try { if (q) el = document.querySelector(q); } catch(e) {}
          if (!el) el = document.activeElement;
          var form = el && el.form ? el.form : (el && el.closest ? el.closest('form') : document.querySelector('form'));
          if (form) {
            var btn = form.querySelector('button[type=submit],input[type=submit]');
            if (btn) { btn.click(); return 'Formulario enviado.'; }
            if (form.requestSubmit) { form.requestSubmit(); return 'Formulario enviado.'; }
            form.submit();
            return 'Formulario enviado.';
          }
          if (el) {
            el.dispatchEvent(new KeyboardEvent('keydown', {key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true}));
            el.dispatchEvent(new KeyboardEvent('keyup', {key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true}));
            return 'Envié Enter en el elemento activo.';
          }
          return '[error] No encontré un formulario activo para enviar.';
        })();
    """.trimIndent()

    companion object {
        const val DEFAULT_HOME_URL = "https://www.google.com"
        const val MAX_TABS = 5

        /** Tiempo máximo que la persona puede retener el control (nanoMuse: 10-15 min). */
        const val HAND_OVER_TIMEOUT_MS = 15 * 60 * 1000L

        const val DESKTOP_CHROME_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        const val MOBILE_CHROME_FALLBACK_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        private val YT_WATCH_URL_REGEX = Regex("(?:youtube\\.com/(?:watch\\?[^#\\s]*v=|embed/|shorts/|live/)|youtu\\.be/)([A-Za-z0-9_-]{11})")
        private val YT_RESULTS_URL_REGEX = Regex("youtube\\.com/results\\?[^#\\s]*search_query=", RegexOption.IGNORE_CASE)
        private val YT_VIDEO_RENDERER_REGEX = Regex("\"videoRenderer\"\\s*:\\s*\\{.{0,1400}?\"videoId\"\\s*:\\s*\"([A-Za-z0-9_-]{11})\"")
        private val YT_ANY_VIDEO_ID_REGEX = Regex("\"videoId\"\\s*:\\s*\"([A-Za-z0-9_-]{11})\"")
        private val YT_HEX_ESCAPED_VIDEO_ID_REGEX = Regex("\\\\x22videoId\\\\x22:\\\\x22([A-Za-z0-9_-]{11})\\\\x22")
        private val YT_TITLE_NEAR_REGEX = Regex("\"title\"\\s*:\\s*\\{\\s*\"runs\"\\s*:\\s*\\[\\s*\\{\\s*\"text\"\\s*:\\s*\"([^\"]{2,120})\"")
        private val YT_HEX_TITLE_NEAR_REGEX = Regex("\\\\x22title\\\\x22:\\\\x7b\\\\x22runs\\\\x22:\\\\x5b\\\\x7b\\\\x22text\\\\x22:\\\\x22([^\\\\]{2,120})")
        private val INTENT_FALLBACK_REGEX = Regex("(?:^|;)S\\.browser_fallback_url=([^;]+)")
        private val TELEMETRY_JSON = Json { ignoreUnknownKeys = true }

        fun resolveUserAgent(baseDefaultUa: String?, desktopMode: Boolean): String {
            if (desktopMode) return DESKTOP_CHROME_UA
            val clean = baseDefaultUa.orEmpty()
                .replace("; wv", "")
                .replace(Regex("\\s{2,}"), " ")
                .trim()
            return clean.ifBlank { MOBILE_CHROME_FALLBACK_UA }
        }

        fun extractIntentFallbackUrl(intentUriString: String): String? {
            if (!intentUriString.startsWith("intent://", ignoreCase = true)) return null
            val encoded = INTENT_FALLBACK_REGEX.find(intentUriString)?.groupValues?.getOrNull(1) ?: return null
            val decoded = runCatching { URLDecoder.decode(encoded, "UTF-8") }.getOrDefault(encoded).trim()
            return decoded.takeIf {
                it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
            }
        }

        @SuppressLint("SetJavaScriptEnabled")
        fun configureStandardWebSettings(webView: WebView, desktopMode: Boolean = false) {
            val s = webView.settings
            s.javaScriptEnabled = true
            s.domStorageEnabled = true
            s.databaseEnabled = true
            s.allowContentAccess = true
            s.allowFileAccess = true
            s.javaScriptCanOpenWindowsAutomatically = true
            s.setSupportMultipleWindows(true)
            s.offscreenPreRaster = true
            s.useWideViewPort = true
            s.loadWithOverviewMode = true
            s.setSupportZoom(true)
            s.builtInZoomControls = true
            s.displayZoomControls = false
            s.mediaPlaybackRequiresUserGesture = false
            s.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                runCatching { s.safeBrowsingEnabled = true }
            }
            applyUserAgent(webView, desktopMode)
            runCatching {
                val cm = CookieManager.getInstance()
                cm.setAcceptCookie(true)
                cm.setAcceptThirdPartyCookies(webView, true)
            }
        }

        fun applyUserAgent(webView: WebView, desktopMode: Boolean) {
            runCatching {
                val current = webView.settings.userAgentString
                webView.settings.userAgentString = resolveUserAgent(current, desktopMode)
            }
        }

        fun isYouTubePlaybackTarget(rawUrlOrQuery: String): Boolean {
            val clean = rawUrlOrQuery.trim()
            if (clean.isBlank()) return false
            if (extractYouTubeVideoIdFromUrl(clean) != null) return true
            if (YT_RESULTS_URL_REGEX.containsMatchIn(clean)) return true
            return false
        }

        fun cleanYouTubeSearchQuery(raw: String): String =
            raw.trim()
                .replace(Regex("\\s+(?:en|in|on)\\s+youtube\\s*$", RegexOption.IGNORE_CASE), "")
                .replace(Regex("\\s+youtube\\s*$", RegexOption.IGNORE_CASE), "")
                .trim()
                .ifBlank { raw.trim() }

        fun shouldKeepOpenOnTurnEnd(state: BrowserState): Boolean =
            state.isVideoActive ||
                state.studioMode == StudioWorkspaceMode.VIDEO ||
                state.studioMode == StudioWorkspaceMode.EMAIL ||
                state.handOverReason.isNotBlank() ||
                state.hasPopupWindow

        fun extractYouTubeVideoIdFromUrl(rawUrl: String): String? =
            YT_WATCH_URL_REGEX.find(rawUrl.trim())?.groupValues?.getOrNull(1)?.takeIf { it.length == 11 }

        fun extractFirstYouTubeVideoFromHtml(html: String): Pair<String, String>? {
            if (html.isBlank()) return null
            val match = YT_VIDEO_RENDERER_REGEX.find(html)
                ?: YT_ANY_VIDEO_ID_REGEX.find(html)
                ?: YT_HEX_ESCAPED_VIDEO_ID_REGEX.find(html)
                ?: return null
            val videoId = match.groupValues.getOrNull(1)?.takeIf { it.length == 11 } ?: return null
            val windowEnd = (match.range.last + 1800).coerceAtMost(html.length)
            val nearby = html.substring(match.range.first, windowEnd)
            val rawTitle = YT_TITLE_NEAR_REGEX.find(nearby)?.groupValues?.getOrNull(1)
                ?: YT_HEX_TITLE_NEAR_REGEX.find(nearby)?.groupValues?.getOrNull(1)
                ?: ""
            val title = rawTitle
                .replace("\\\"", "\"")
                .replace("\\u0026", "&")
                .replace("\\x26", "&")
                .replace("\\x27", "'")
                .trim()
            return videoId to title
        }

        fun parseVideoPlaybackTelemetry(rawJson: String): VideoPlaybackTelemetry {
            if (rawJson.isBlank()) return VideoPlaybackTelemetry()
            return runCatching {
                val obj = TELEMETRY_JSON.parseToJsonElement(rawJson).jsonObject
                VideoPlaybackTelemetry(
                    url = obj["url"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    title = obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    hasVideo = obj["hasVideo"]?.jsonPrimitive?.booleanOrNull ?: false,
                    paused = obj["paused"]?.jsonPrimitive?.booleanOrNull ?: true,
                    ended = obj["ended"]?.jsonPrimitive?.booleanOrNull ?: false,
                    readyState = obj["readyState"]?.jsonPrimitive?.intOrNull ?: 0,
                    currentTime = obj["currentTime"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
                    muted = obj["muted"]?.jsonPrimitive?.booleanOrNull ?: false,
                    isWatchPage = obj["isWatchPage"]?.jsonPrimitive?.booleanOrNull ?: false,
                    unavailableError = obj["unavailableError"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                )
            }.getOrDefault(VideoPlaybackTelemetry())
        }

        private val CLICK_FIRST_YOUTUBE_VIDEO_JS = """
            (function() {
              var links = document.querySelectorAll('ytm-video-with-context-renderer a[href*="/watch?v="], ytm-compact-video-renderer a[href*="/watch?v="], ytd-video-renderer a#video-title, a[href*="/watch?v="]');
              for (var i = 0; i < links.length; i++) {
                var a = links[i];
                var r = a.getBoundingClientRect();
                var href = a.getAttribute('href') || '';
                if (href.indexOf('/watch?v=') !== -1 && (r.width > 0 || r.height > 0)) {
                  a.scrollIntoView({block: 'center'});
                  a.click();
                  return 'clicked:' + href;
                }
              }
              return 'none';
            })();
        """.trimIndent()

        private val PLAY_AND_PROBE_VIDEO_JS = """
            (function() {
              var consentBtns = document.querySelectorAll('button[aria-label*="Accept"], button[aria-label*="Aceptar"], form[action*="consent"] button[type=submit]');
              for (var c = 0; c < consentBtns.length; c++) {
                try { consentBtns[c].click(); } catch(e){}
              }
              var v = document.querySelector('video');
              if (v && v.paused) {
                try {
                  var playBtn = document.querySelector('.ytp-large-play-button, button[aria-label="Play"], button[aria-label="Reproducir"], button[aria-label*="Play video"], button[aria-label*="Reproducir video"], .ytm-play-button, ytm-player-overlay-play-button, .player-control-play-pause-icon');
                  if (playBtn) playBtn.click();
                } catch(e){}
                try {
                  v.muted = false;
                  v.volume = 1.0;
                  var p = v.play();
                  if (p && p.catch) { p.catch(function(){}); }
                } catch(e){}
              }
              var errEl = document.querySelector('.ytp-error-content-wrap-reason, ytm-player-error-message-renderer');
              var errTxt = errEl ? ((errEl.innerText || '') + '').trim() : '';
              var href = location.href || '';
              return JSON.stringify({
                url: href,
                title: (document.title || '').replace(/\s*-\s*YouTube$/i, '').trim(),
                hasVideo: !!v,
                paused: v ? !!v.paused : true,
                ended: v ? !!v.ended : false,
                readyState: v ? (v.readyState || 0) : 0,
                currentTime: v ? (v.currentTime || 0) : 0,
                muted: v ? !!v.muted : false,
                isWatchPage: href.indexOf('/watch') !== -1 || href.indexOf('youtu') === -1,
                unavailableError: errTxt
              });
            })();
        """.trimIndent()

        private val PROBE_VIDEO_ONLY_JS = """
            (function() {
              var v = document.querySelector('video');
              var errEl = document.querySelector('.ytp-error-content-wrap-reason, ytm-player-error-message-renderer');
              var errTxt = errEl ? ((errEl.innerText || '') + '').trim() : '';
              var href = location.href || '';
              return JSON.stringify({
                url: href,
                title: (document.title || '').replace(/\s*-\s*YouTube$/i, '').trim(),
                hasVideo: !!v,
                paused: v ? !!v.paused : true,
                ended: v ? !!v.ended : false,
                readyState: v ? (v.readyState || 0) : 0,
                currentTime: v ? (v.currentTime || 0) : 0,
                muted: v ? !!v.muted : false,
                isWatchPage: href.indexOf('/watch') !== -1 || href.indexOf('youtu') === -1,
                unavailableError: errTxt
              });
            })();
        """.trimIndent()

        val AD_SKIP_JS = """
            (function() {
              var clicked = false;
              function tryClickSkip() {
                var sel = [
                  '.ytp-ad-skip-button',
                  '.ytp-ad-skip-button-modern',
                  '.videoAdUiSkipButton',
                  '.ytp-skip-ad-button',
                  '[class*="skip-button"]',
                  'button[class*="ad-skip"]',
                  '.ytp-ad-overlay-close-button'
                ];
                for (var i = 0; i < sel.length; i++) {
                  var btns = document.querySelectorAll(sel[i]);
                  for (var j = 0; j < btns.length; j++) {
                    var b = btns[j];
                    if (b && (b.offsetWidth > 0 || b.offsetHeight > 0)) {
                      try { b.click(); clicked = true; } catch(e){}
                    }
                  }
                }
                var player = document.querySelector('.html5-video-player, #movie_player');
                var adActive = (player && (player.classList.contains('ad-showing') || player.classList.contains('ad-interrupting'))) ||
                               !!document.querySelector('.ad-showing, .ad-interrupting');
                if (adActive) {
                  window.__murWasAdPlaying = true;
                  document.querySelectorAll('video').forEach(function(v) {
                    try {
                      v.muted = true;
                      v.playbackRate = 16.0;
                      if (v.duration && isFinite(v.duration) && v.duration > 0) {
                        v.currentTime = v.duration - 0.1;
                      }
                      clicked = true;
                    } catch(e){}
                  });
                } else if (window.__murWasAdPlaying) {
                  window.__murWasAdPlaying = false;
                  document.querySelectorAll('video').forEach(function(v) {
                    try {
                      v.playbackRate = 1.0;
                      v.muted = false;
                      v.volume = 1.0;
                    } catch(e){}
                  });
                }
                return clicked;
              }

              if (!window.__murAdObserverInstalled) {
                window.__murAdObserverInstalled = true;
                try {
                  var obs = new MutationObserver(function() { tryClickSkip(); });
                  obs.observe(document.body || document.documentElement, { childList: true, subtree: true });
                  setInterval(tryClickSkip, 1500);
                } catch(e){}
              }

              var result = tryClickSkip();
              return result ? 'true' : 'false';
            })();
        """.trimIndent()

        val DOM_READER_JS = """
            (function() {
              function safeSel(el, idx) {
                if (el.id && /^[A-Za-z_][A-Za-z0-9_-]*$/.test(el.id)) return '#' + el.id;
                if (el.name) return el.tagName.toLowerCase() + '[name="' + el.name.replace(/"/g, '') + '"]';
                return el.tagName.toLowerCase() + ':nth-of-type(' + (idx + 1) + ')';
              }
              var inputs = [];
              var rawInputs = document.querySelectorAll('input:not([type=hidden]),textarea');
              for (var i = 0; i < rawInputs.length && inputs.length < 10; i++) {
                var inp = rawInputs[i];
                var r = inp.getBoundingClientRect();
                if (r.width <= 0 || r.height <= 0) continue;
                var label = inp.placeholder || inp.getAttribute('aria-label') || inp.name || inp.type || 'campo';
                inputs.push({ desc: label.slice(0, 60), sel: safeSel(inp, i) });
              }
              var clickables = [];
              var rawBtns = document.querySelectorAll('a,button,input[type=submit],[role=button]');
              for (var j = 0; j < rawBtns.length && clickables.length < 16; j++) {
                var b = rawBtns[j];
                var br = b.getBoundingClientRect();
                if (br.width <= 0 || br.height <= 0) continue;
                var txt = ((b.innerText || b.value || b.getAttribute('aria-label') || '') + '').replace(/\s+/g, ' ').trim();
                if (!txt) continue;
                clickables.push({ label: txt.slice(0, 55), sel: safeSel(b, j) });
              }
              var bodyText = ((document.body && document.body.innerText) || '').replace(/\s+/g, ' ').trim().slice(0, 2400);
              return JSON.stringify({
                title: document.title || '',
                url: location.href || '',
                inputs: inputs,
                clickables: clickables,
                text: bodyText
              });
            })();
        """.trimIndent()
    }
}
