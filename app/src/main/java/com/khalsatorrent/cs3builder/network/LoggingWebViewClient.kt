package com.khalsatorrent.cs3builder.network

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.webkit.CookieManager
import android.webkit.HttpAuthHandler
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.khalsatorrent.cs3builder.model.LogKind
import com.khalsatorrent.cs3builder.model.NetworkLog
import com.khalsatorrent.cs3builder.utils.Urls
import java.io.ByteArrayInputStream
import java.util.UUID

/**
 * Captures everything the WebView loads:
 *  - shouldInterceptRequest sees every request (and optionally runs it through [DeepCapture])
 *  - the injected JS hook ([CaptureScripts.HOOK]) reports fetch/XHR bodies via [JSBridge]
 *  - after each page load a rendered-DOM snapshot can be stored for selector work
 */
class LoggingWebViewClient(
    packageName: String,
    private val settings: Settings,
    private val callbacks: Callbacks
) : WebViewClient() {

    interface Settings {
        val deepCapture: Boolean
        val adBlock: Boolean
        val domSnapshots: Boolean
        val userAgent: String
        /** True when the hook is already injected at document start for every frame. */
        val documentStartHook: Boolean
    }

    interface Callbacks {
        fun onPageStarted(url: String)
        fun onPageFinished(url: String)
        /** The page changed its own address without loading (single-page sites). */
        fun onUrlChanged(url: String) {}
        /** The page's process died. The view is unusable and has to be replaced. */
        fun onRendererGone(view: WebView, url: String?) {}
        /** The page did not load at all; what is on screen is the browser's own error page. */
        fun onPageFailed(url: String) {}
        /** The site's certificate is wrong. Call [answer] with true to open the page anyway. */
        fun onBadCertificate(host: String, reason: String, answer: (Boolean) -> Unit) = answer(false)
        /** The server wants a name and password; null = cancelled. */
        fun onLogin(host: String, realm: String?, answer: (Pair<String, String>?) -> Unit) = answer(null)
    }

    private val gson = Gson()
    private val deep = DeepCapture(packageName)
    @Volatile private var currentPage: String? = null
    /** When the current page load began; 0 once it finished. */
    @Volatile private var loadingSince = 0L
    /** Address of the open page when it is the answer to a posted form (a search, usually). */
    @Volatile private var postedPage: String? = null
    /** Address whose load failed: its "Webpage not available" screen is not the site. */
    @Volatile private var failedPage: String? = null
    /** Host of the page being opened (known before the page starts). */
    @Volatile private var openingHost: String? = null
    private var shownIn: java.lang.ref.WeakReference<WebView>? = null
    /** Extra snapshots taken of the open page because its requests brought something new. */
    private val extraSnapshots = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var extraScheduled = false

    override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
        request ?: return null
        val url = request.url.toString()

        if (settings.adBlock && AdBlocker.isAd(url)) {
            return WebResourceResponse("text/plain", "utf-8", 204, "No Content", emptyMap(), ByteArrayInputStream(ByteArray(0)))
        }
        if (request.isForMainFrame) {
            postedPage = if (request.method.equals("POST", true)) url else null
            openingHost = Urls.host(url)
        }
        if (LogRepository.isPaused) return null
        val scheme = request.url.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null

        if (settings.deepCapture && deep.canHandle(request)) {
            val result = try { deep.fetch(request, settings.userAgent, currentPage) } catch (_: Throwable) { null }
            if (result != null) {
                LogRepository.addLog(result.log)
                if (result.response != null) return result.response
                return null
            }
        }

        val headers = (request.requestHeaders ?: emptyMap()).toMutableMap()
        CookieManager.getInstance().getCookie(url)?.takeIf { it.isNotBlank() }?.let { headers["Cookie"] = it }
        val accept = headers.entries.firstOrNull { it.key.equals("Accept", true) }?.value
        val isXhr = headers.entries.any { it.key.equals("X-Requested-With", true) && it.value.equals("XMLHttpRequest", true) }
        var kind = LogKind.classify(url, null, accept, isXhr)
        if (kind == LogKind.OTHER && request.isForMainFrame) kind = LogKind.DOC

        LogRepository.addLog(
            NetworkLog(
                id = UUID.randomUUID().toString(),
                timestamp = System.currentTimeMillis(),
                method = request.method ?: "GET",
                url = url,
                requestHeaders = headers,
                requestBody = null,
                responseCode = 0,
                responseHeaders = emptyMap(),
                responseBody = null,
                cookies = emptyList(),
                mimeType = null,
                isXHR = isXhr,
                duration = 0L,
                source = "webview",
                kind = kind,
                isMainFrame = request.isForMainFrame,
                pageUrl = currentPage
            )
        )
        return null
    }

    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
        val uri = request?.url ?: return false
        val scheme = uri.scheme?.lowercase()
        // Pages build players inside about:blank / blob: / data: frames; those must load
        if (scheme == "about" || scheme == "blob" || scheme == "data" || scheme == "javascript") return false
        // intent://, market://, tg:// etc. would only show an error page — swallow them, but an
        // intent link usually says which page to open when the app is missing
        if (scheme != "http" && scheme != "https") {
            if (scheme == "intent" && request.isForMainFrame && request.hasGesture()) webFallback(uri.toString())?.let { view?.loadUrl(it) }
            return true
        }
        if (settings.adBlock && AdBlocker.isAd(uri.toString())) return true
        // Ad networks love redirecting the main frame on the first tap
        if (settings.adBlock && request.isForMainFrame && !request.hasGesture() && isCrossSiteRedirect(view, uri)) return true
        if (request.isForMainFrame) openingHost = Urls.host(uri.toString())
        return false
    }

    private fun webFallback(link: String): String? = try {
        android.content.Intent.parseUri(link, android.content.Intent.URI_INTENT_SCHEME).getStringExtra("browser_fallback_url")
            ?.takeIf { (it.startsWith("http://") || it.startsWith("https://")) && !(settings.adBlock && AdBlocker.isAd(it)) }
    } catch (_: Exception) { null }

    private fun isCrossSiteRedirect(view: WebView?, target: Uri): Boolean {
        val current = view?.url?.let { Uri.parse(it).host } ?: return false
        val host = target.host ?: return false
        return Urls.registrable(current) != Urls.registrable(host) && AdBlocker.looksLikeAdRedirect(target.toString())
    }

    /** Single-page sites (React, Vue, Next…) change the address without loading a page. */
    override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
        super.doUpdateVisitedHistory(view, url, isReload)
        if (url == null || isReload || url == currentPage || !url.startsWith("http")) return
        // A real page load reports here as well. Some pages never "finish", so that is only believed for a while.
        if (System.currentTimeMillis() - loadingSince < 10_000) return
        val before = currentPage
        currentPage = url
        extraSnapshots.set(0)
        callbacks.onUrlChanged(url)
        // A "#section" jump shows the same page
        if (view != null && before?.substringBefore('#') != url.substringBefore('#') || url.contains("#/")) {
            view?.let { snapshotLater(it, url, 1500); snapshotLater(it, url, 5000) }
        }
    }

    /** Without this Android kills the whole app when one heavy page crashes or runs out of memory. */
    override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
        view ?: return false
        callbacks.onRendererGone(view, currentPage)
        return true
    }

    /**
     * Results are often drawn a moment after a request is answered, and people move on quickly:
     * without this the page of a search was stored empty. A few times per page, not on every request.
     */
    private fun snapshotAfterAnswer() {
        val url = currentPage ?: return
        val view = shownIn?.get() ?: return
        if (extraScheduled || extraSnapshots.get() >= 4 || !settings.domSnapshots) return
        extraScheduled = true
        view.postDelayed({
            extraScheduled = false
            if (currentPage == url && loadingSince == 0L && view.isAttachedToWindow && !LogRepository.isPaused && url.startsWith("http")) {
                extraSnapshots.incrementAndGet()
                try { snapshotDom(view, url) } catch (_: Exception) { }
            }
        }, 700)
    }

    private fun snapshotLater(view: WebView, url: String, delayMs: Long) {
        view.postDelayed({
            // Only when the same page is still open and the view has not been closed meanwhile
            if (currentPage == url && view.isAttachedToWindow && settings.domSnapshots && !LogRepository.isPaused) {
                try { snapshotDom(view, url) } catch (_: Exception) { }
            }
        }, delayMs)
    }

    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
        super.onPageStarted(view, url, favicon)
        url ?: return
        currentPage = url
        if (failedPage != url) failedPage = null
        shownIn = view?.let { java.lang.ref.WeakReference(it) }
        extraSnapshots.set(0)
        loadingSince = System.currentTimeMillis()
        callbacks.onPageStarted(url)
        if (!settings.documentStartHook) view?.evaluateJavascript(CaptureScripts.HOOK, null)
    }

    override fun onPageFinished(view: WebView?, url: String?) {
        super.onPageFinished(view, url)
        url ?: return
        loadingSince = 0L
        if (failedPage == url) {
            failedPage = null
            callbacks.onPageFailed(url)
            return
        }
        callbacks.onPageFinished(url)
        view ?: return
        // Harmless when already injected (the script guards itself)
        view.evaluateJavascript(CaptureScripts.HOOK, null)
        if (settings.adBlock) view.evaluateJavascript(CaptureScripts.AD_BLOCK, null)
        if (settings.domSnapshots && !LogRepository.isPaused && url.startsWith("http")) {
            snapshotDom(view, url)
            // Cards, episode lists and players are often filled in after the page "finished"
            if (currentPage == url) snapshotLater(view, url, 3500)
        }
    }

    override fun onReceivedHttpError(view: WebView?, request: WebResourceRequest?, errorResponse: WebResourceResponse?) {
        super.onReceivedHttpError(view, request, errorResponse)
        val url = request?.url?.toString() ?: return
        val code = errorResponse?.statusCode ?: return
        LogRepository.updateStatus(url, code, errorResponse.responseHeaders ?: emptyMap())
    }

    override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
        super.onReceivedError(view, request, error)
        if (request?.isForMainFrame == true) failedPage = request.url.toString()
    }

    /** Many streaming sites have an expired or mismatched certificate; without this they stay blank. */
    @SuppressLint("WebViewClientOnReceivedSslError") // never accepted silently: the user is asked for every site
    override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
        handler ?: return
        val url = error?.url.orEmpty()
        val host = Urls.host(url)
        if (host.isEmpty()) { handler.cancel(); return }
        if (host in acceptedCertificates) { handler.proceed(); return }
        // Only the page itself asks. A picture or ad with a bad certificate just does not load.
        if (host != openingHost) { handler.cancel(); return }
        val reason = when (error?.primaryError) {
            SslError.SSL_EXPIRED -> "it has expired"
            SslError.SSL_IDMISMATCH -> "it belongs to another site"
            SslError.SSL_NOTYETVALID -> "it is not valid yet (check the date on this phone)"
            SslError.SSL_UNTRUSTED -> "nobody trustworthy signed it"
            else -> "it is not valid"
        }
        callbacks.onBadCertificate(host, reason) { yes ->
            if (yes) { acceptedCertificates += host; handler.proceed() } else handler.cancel()
        }
    }

    override fun onReceivedHttpAuthRequest(view: WebView?, handler: HttpAuthHandler?, host: String?, realm: String?) {
        handler ?: return
        callbacks.onLogin(host.orEmpty(), realm) { login ->
            if (login == null) handler.cancel() else handler.proceed(login.first, login.second)
        }
    }

    fun snapshotDom(view: WebView, url: String = view.url ?: "", force: Boolean = false, onDone: (() -> Unit)? = null) {
        view.evaluateJavascript(CaptureScripts.DOM_SNAPSHOT) { raw ->
            if (raw.length > 12_000_000) return@evaluateJavascript
            val html = try { gson.fromJson(raw, String::class.java) } catch (_: Exception) { null }
            if (html.isNullOrBlank()) return@evaluateJavascript
            // Asked for by the user (menu) or taken by the app: stored either way
            LogRepository.upsertDom(domLog(url, html, mainFrame = true, page = url), force = force)
            onDone?.invoke()
        }
    }

    private fun domLog(url: String, html: String, mainFrame: Boolean, page: String?) = NetworkLog(
        id = UUID.randomUUID().toString(),
        timestamp = System.currentTimeMillis(),
        method = "DOM",
        url = url,
        requestHeaders = emptyMap(),
        requestBody = null,
        responseCode = 0,
        // Results of a posted search often have the address of the home page; they are kept apart
        responseHeaders = if (mainFrame && postedPage != null && postedPage == url) mapOf(POST_RESULT to "1") else emptyMap(),
        responseBody = html,
        cookies = CookieManager.getInstance().getCookie(url)?.split(";")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList(),
        mimeType = "text/html",
        isXHR = false,
        duration = 0L,
        source = "dom",
        kind = LogKind.DOM,
        isMainFrame = mainFrame,
        pageUrl = page,
        responseSize = html.length.toLong()
    )

    companion object {
        /** Pseudo response header: where a request that was redirected really ended up. */
        const val REDIRECTED_TO = "X-CS3-Redirected-To"
        /** Marks a page snapshot that is the answer to a POST. */
        const val POST_RESULT = "X-CS3-Post-Result"
        /** Hosts whose wrong certificate the user accepted, until the app is closed. */
        private val acceptedCertificates = java.util.Collections.synchronizedSet(HashSet<String>())
    }

    /** Receives reports from [CaptureScripts.HOOK]. Exposed to every frame as `CS3Bridge`. */
    inner class JSBridge {
        @JavascriptInterface
        fun onRequestComplete(json: String) {
            if (json.length > 24_000_000) return
            try {
                val data: Map<String, Any?> = gson.fromJson(json, object : TypeToken<Map<String, Any?>>() {}.type) ?: return
                val url = data["url"] as? String ?: return
                if (!url.startsWith("http") && !url.startsWith("ws")) return
                val type = data["type"] as? String ?: "xhr"
                val method = ((data["method"] as? String) ?: "GET").uppercase()
                val reqHeaders = (data["headers"] as? Map<*, *>)?.entries
                    ?.associate { (k, v) -> k.toString() to v.toString() } ?: emptyMap()
                val respHeaders = (data["responseHeaders"] as? Map<*, *>)?.entries
                    ?.associate { (k, v) -> k.toString() to v.toString() } ?: emptyMap()
                val contentType = (data["contentType"] as? String)?.takeIf { it.isNotBlank() }
                val mime = contentType?.substringBefore(";")?.trim()
                val body = data["responseBody"] as? String
                if (type == "framedom") {
                    if (!settings.domSnapshots || body.isNullOrBlank()) return
                    LogRepository.upsertDom(domLog(url, body, mainFrame = false, page = currentPage))
                    return
                }
                val kind = LogKind.sniff(body) ?: when (type) {
                    "websocket" -> LogKind.SOCKET
                    "form" -> LogKind.DOC
                    "media" -> LogKind.classify(url).let { if (it == LogKind.OTHER) LogKind.MEDIA else it }
                    else -> LogKind.classify(url, mime, null, true).let {
                        if (it == LogKind.OTHER || it == LogKind.DOC) LogKind.XHR else it
                    }
                }
                val finalUrl = (data["finalUrl"] as? String)?.takeIf { it.startsWith("http") && it != url }
                LogRepository.addLog(
                    NetworkLog(
                        id = UUID.randomUUID().toString(),
                        timestamp = System.currentTimeMillis(),
                        method = method,
                        url = url,
                        requestHeaders = reqHeaders,
                        requestBody = data["body"] as? String,
                        responseCode = (data["responseCode"] as? Number)?.toInt() ?: 0,
                        responseHeaders = if (finalUrl != null) respHeaders + (REDIRECTED_TO to finalUrl) else respHeaders,
                        responseBody = body,
                        cookies = emptyList(),
                        mimeType = mime,
                        isXHR = type == "fetch" || type == "xhr",
                        duration = (data["duration"] as? Number)?.toLong() ?: 0L,
                        source = "js",
                        kind = kind,
                        isMainFrame = type == "form" && data["top"] == true,
                        pageUrl = data["page"] as? String,
                        responseSize = (data["size"] as? Number)?.toLong() ?: (body?.length?.toLong() ?: -1L)
                    )
                )
                if ((type == "xhr" || type == "fetch") && !body.isNullOrEmpty()) snapshotAfterAnswer()
            } catch (_: Throwable) { }
        }
    }
}
