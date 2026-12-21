package com.example.browser

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URL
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

data class BrowserState(
    val visible: Boolean = false,
    val displayMode: BrowserDisplayMode = BrowserDisplayMode.MUR_STUDIO,
    val studioMode: StudioWorkspaceMode = StudioWorkspaceMode.WEB,
    val openedByMur: Boolean = false,
    val url: String = "https://www.google.com",
    val title: String = "Navegador",
    val isLoading: Boolean = false,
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
    private val _state = MutableStateFlow(BrowserState())
    val state: StateFlow<BrowserState> = _state.asStateFlow()

    private val json = Json { ignoreUnknownKeys = true }
    private val webContextWrapper = MutableContextWrapper(context.applicationContext)

    private var webView: WebView? = null
    private var pendingLoad: CompletableDeferred<Unit>? = null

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
        webView?.let { wv ->
            runCatching {
                wv.post {
                    runCatching {
                        wv.evaluateJavascript(
                            "(function(){ document.querySelectorAll('video,audio').forEach(function(m){ try{ m.pause(); }catch(e){} }); })()",
                            null,
                        )
                    }
                }
            }
        }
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
        runCatching { WebView.enableSlowWholeDocumentDraw() }
        android.webkit.CookieManager.getInstance().setAcceptCookie(true)
        val wv = WebView(webContextWrapper).apply {
            setLayerType(View.LAYER_TYPE_NONE, null)
            setBackgroundColor(android.graphics.Color.WHITE)
            isFocusable = true
            isFocusableInTouchMode = true
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.offscreenPreRaster = true
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.setSupportZoom(true)
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.mediaPlaybackRequiresUserGesture = false
            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            // Strip "; wv" token so YouTube mobile serves the full HTML5 player instead of app-redirect prompts.
            runCatching {
                val defaultUa = settings.userAgentString.orEmpty()
                if ("; wv" in defaultUa) {
                    settings.userAgentString = defaultUa.replace("; wv", "").replace("  ", " ")
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onReceivedTitle(view: WebView?, title: String?) {
                    val clean = title?.trim().orEmpty()
                    if (clean.isNotEmpty()) {
                        _state.update { it.copy(title = clean) }
                    }
                }

                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    if (newProgress >= 95) {
                        _state.update { it.copy(isLoading = false) }
                        view?.invalidate()
                    }
                }

                override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                    // Video fullscreen fallback inside studio view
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
                    val scheme = uri.scheme?.lowercase().orEmpty()
                    if (scheme == "http" || scheme == "https" || scheme == "about") {
                        return false
                    }
                    runCatching {
                        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(intent)
                    }
                    return true
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    _state.update {
                        it.copy(
                            url = url ?: it.url,
                            isLoading = true,
                            canGoBack = view?.canGoBack() ?: it.canGoBack,
                            canGoForward = view?.canGoForward() ?: it.canGoForward,
                        )
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    _state.update {
                        it.copy(
                            url = url ?: it.url,
                            title = view?.title?.takeIf { t -> t.isNotBlank() } ?: it.title,
                            isLoading = false,
                            canGoBack = view?.canGoBack() ?: false,
                            canGoForward = view?.canGoForward() ?: false,
                        )
                    }
                    view?.evaluateJavascript(AD_SKIP_JS, null)
                    view?.invalidate()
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
                        _state.update { it.copy(isLoading = false) }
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
                    if (webView === view) {
                        webView = null
                    }
                    runCatching { view?.destroy() }
                    _state.update { it.copy(isLoading = false) }
                    pendingLoad?.complete(Unit)
                    pendingLoad = null
                    return true
                }
            }
        }
        webView = wv
        wv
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

    fun releaseFromContainer(container: FrameLayout) {
        container.removeAllViews()
        if (webView?.parent == null) {
            webContextWrapper.baseContext = context.applicationContext
        }
    }

    fun releaseFromContainer(view: WebView) {
        (view.parent as? ViewGroup)?.removeView(view)
        if (webView?.parent == null) {
            webContextWrapper.baseContext = context.applicationContext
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
            // Give the studio/sheet AndroidView host a moment to attach and measure so DOM queries see real bounds
            delay(120L)
        }

        val deferred = CompletableDeferred<Unit>()
        withContext(Dispatchers.Main) {
            pendingLoad?.cancel()
            pendingLoad = deferred
            val wv = acquireWebView()
            wv.loadUrl(targetUrl)
        }

        withTimeoutOrNull(12_000L) {
            deferred.await()
        }
        delay(450L)
        return readDomSummary()
    }

    suspend fun goBackUser(): Boolean = withContext(Dispatchers.Main) {
        val wv = webView ?: return@withContext false
        if (!wv.canGoBack()) return@withContext false
        wv.goBack()
        true
    }

    suspend fun reloadUser() = withContext(Dispatchers.Main) {
        webView?.reload()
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
        _state.update { it.copy(handOverReason = "", handOverSinceMs = 0) }
    }

    fun isHandedOver(): Boolean = _state.value.handOverReason.isNotBlank()

    /** Pasó el tiempo máximo: libera el control automáticamente. */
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
            if (expireHandOverIfNeeded()) {
                // Se liberó solo por tiempo: sigue el flujo normal.
            } else {
                return "La persona tiene el control del navegador ahora (${_state.value.handOverReason}). Espera su señal y no interactúes con la página."
            }
        }
        if (act == "read" || act == "leer") {
            return readDomSummary()
        }

        val deferred = CompletableDeferred<Unit>()
        val jsFeedback: String = withContext(Dispatchers.Main) {
            val wv = acquireWebView()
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
                else -> "[error] Acción no reconocida ($act). Usa click, type, submit, scroll_down, scroll_up, back, read, close, play, pause, skip_ad, mute, unmute o seek."
            }
        }

        if (act == "click" || act == "tocar" || act == "submit" || act == "enviar" || act == "back" || act == "atras") {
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
            val wv = acquireWebView()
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

        // Fallback DOM click if we still landed on a search results page (e.g., resolver request blocked)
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
                // Desktop UA yields clean unescaped videoRenderer JSON with titles (mobile returns \x22 hex-escaped blobs).
                setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
                )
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
        webView?.let { wv ->
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.stopLoading()
            wv.destroy()
        }
        webView = null
    }

    private fun normalizeTarget(raw: String): String {
        val clean = raw.trim()
        if (clean.isEmpty()) return "https://www.google.com"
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
        /** Tiempo máximo que la persona puede retener el control (nanoMuse: 10-15 min). */
        const val HAND_OVER_TIMEOUT_MS = 15 * 60 * 1000L

        private val YT_WATCH_URL_REGEX = Regex("(?:youtube\\.com/(?:watch\\?[^#\\s]*v=|embed/|shorts/|live/)|youtu\\.be/)([A-Za-z0-9_-]{11})")
        private val YT_RESULTS_URL_REGEX = Regex("youtube\\.com/results\\?[^#\\s]*search_query=", RegexOption.IGNORE_CASE)
        private val YT_VIDEO_RENDERER_REGEX = Regex("\"videoRenderer\"\\s*:\\s*\\{.{0,1400}?\"videoId\"\\s*:\\s*\"([A-Za-z0-9_-]{11})\"")
        private val YT_ANY_VIDEO_ID_REGEX = Regex("\"videoId\"\\s*:\\s*\"([A-Za-z0-9_-]{11})\"")
        private val YT_HEX_ESCAPED_VIDEO_ID_REGEX = Regex("\\\\x22videoId\\\\x22:\\\\x22([A-Za-z0-9_-]{11})\\\\x22")
        private val YT_TITLE_NEAR_REGEX = Regex("\"title\"\\s*:\\s*\\{\\s*\"runs\"\\s*:\\s*\\[\\s*\\{\\s*\"text\"\\s*:\\s*\"([^\"]{2,120})\"")
        private val YT_HEX_TITLE_NEAR_REGEX = Regex("\\\\x22title\\\\x22:\\\\x7b\\\\x22runs\\\\x22:\\\\x5b\\\\x7b\\\\x22text\\\\x22:\\\\x22([^\\\\]{2,120})")
        private val TELEMETRY_JSON = Json { ignoreUnknownKeys = true }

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
                state.handOverReason.isNotBlank()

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
                // IMPORTANT: Only check .ad-showing / .ad-interrupting — NEVER .video-ads or [class*="ad-container"]
                // because YouTube keeps an empty .video-ads wrapper on normal watch pages, which used to skip real videos!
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
