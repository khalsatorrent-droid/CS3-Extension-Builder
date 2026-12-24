package com.khalsatorrent.cs3builder.ui

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.Fragment
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.android.material.chip.Chip
import com.khalsatorrent.cs3builder.MainActivity
import com.khalsatorrent.cs3builder.R
import com.khalsatorrent.cs3builder.databinding.FragmentBrowserBinding
import com.khalsatorrent.cs3builder.model.LogKind
import com.khalsatorrent.cs3builder.export.LogExporter
import com.khalsatorrent.cs3builder.model.NetworkLog
import com.khalsatorrent.cs3builder.network.DeepCapture
import com.khalsatorrent.cs3builder.network.CaptureScripts
import com.khalsatorrent.cs3builder.network.InspectorScripts
import com.khalsatorrent.cs3builder.codegen.CaptureProgress
import com.khalsatorrent.cs3builder.codegen.SelectorHints
import android.webkit.JavascriptInterface
import com.google.gson.Gson
import com.khalsatorrent.cs3builder.network.LogRepository
import com.khalsatorrent.cs3builder.network.LoggingWebViewClient
import com.khalsatorrent.cs3builder.utils.Prefs
import com.khalsatorrent.cs3builder.utils.ShareUtils
import com.khalsatorrent.cs3builder.utils.Urls
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

class BrowserFragment : Fragment() {

    private var _binding: FragmentBrowserBinding? = null
    private val binding get() = _binding!!

    private lateinit var prefs: Prefs
    /** Browser tabs; tab 0 is the WebView from the layout. Popups (window.open) open as new tabs. */
    private val tabs = mutableListOf<WebView>()
    private val tabClients = HashMap<WebView, LoggingWebViewClient>()
    private val tabOpener = HashMap<WebView, WebView>()
    private var currentTab = 0
    /** The tab that was last on screen; [currentTab] is briefly invalid while a tab is closed. */
    private var shown: WebView? = null
    private val web: WebView get() = tabs.getOrNull(currentTab) ?: tabs.firstOrNull() ?: binding.webView
    /** Service workers call in from their own thread, where the tab map must not be touched. */
    @Volatile private var workerClient: LoggingWebViewClient? = null
    private val loggingClient: LoggingWebViewClient get() = tabClients[web] ?: tabClients.values.first()
    private var documentStartHook = false
    private var mobileUserAgent = ""

    private var picking = false
    private var pickSheet: PickSheet? = null
    private val gson = Gson()

    /** True while the active tab is loading (progress 1..99). */
    private var loadingPage = false
    /** Original cache mode while a "reload without cache" is in flight, restored when it finishes. */
    private var restoreCacheMode: Int? = null

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var originalOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

    /** The page waiting for a file the user picks. It must always get an answer, or the button stays dead. */
    private var pendingUpload: ValueCallback<Array<Uri>>? = null
    private val uploadLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        pendingUpload?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data))
        pendingUpload = null
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentBrowserBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        prefs = Prefs(requireContext())
        prefs.loadSelectorHints()
        applyBodyLimits()
        setupWebView()
        setupControls()
        observeLogs()
        renderRecents()
        updateModes()
        if (savedInstanceState != null) restoreTabs(savedInstanceState)
    }

    /** Dark mode, a new font size or a killed app rebuild this screen: open the same tabs again. */
    private fun restoreTabs(saved: Bundle) {
        val state = saved.getBundle(STATE_WEB)
        val url = saved.getString(STATE_URL)
        val restored = state != null && try { binding.webView.restoreState(state) != null } catch (_: Throwable) { false }
        if (!restored && url != null) binding.webView.loadUrl(url)
        if (url != null) { binding.startPanel.visibility = View.GONE; binding.etUrl.setText(url) }
        saved.getStringArrayList(STATE_TABS)?.forEach { addTab(it) }
        val current = saved.getInt(STATE_CURRENT, 0)
        if (current in 1 until tabs.size) switchTo(current)
        updateTabButton()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (_binding == null) return
        val main = tabs.firstOrNull() ?: return
        val url = main.url?.takeIf { it.startsWith("http") }
        outState.putString(STATE_URL, url)
        val others = tabs.drop(1).filter { it.url?.startsWith("http") == true }
        outState.putStringArrayList(STATE_TABS, ArrayList(others.map { it.url!!.take(8000) }))
        outState.putInt(STATE_CURRENT, others.indexOf(web) + 1)
        // A long history makes this bundle bigger than Android can hand over (about 1 MB for the
        // whole app), and the app is then killed when it goes to the background.
        try {
            val state = Bundle()
            main.saveState(state)
            val parcel = android.os.Parcel.obtain()
            try {
                state.writeToParcel(parcel, 0)
                if (parcel.dataSize() < MAX_STATE_BYTES) outState.putBundle(STATE_WEB, state)
            } finally { parcel.recycle() }
        } catch (_: Throwable) { }
    }

    /** Pages kept playing sound while another tab of the app, or another app, was open. */
    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (_binding == null) return
        tabs.forEach { if (hidden) it.onPause() else it.onResume() }
        if (!hidden) statusOf?.let { renderStatus(it) }
    }

    override fun onResume() {
        super.onResume()
        if (!isHidden) tabs.forEach { it.onResume() }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        WebView.setWebContentsDebuggingEnabled(true) // inspect via chrome://inspect when on USB
        mobileUserAgent = WebSettings.getDefaultUserAgent(requireContext())
            .replace("; wv)", ")").replace(Regex("Version/\\d+\\.\\d+ "), "")
        CookieManager.getInstance().setAcceptCookie(true)
        tabs.clear()
        tabs += binding.webView
        currentTab = 0
        shown = binding.webView
        configureTab(binding.webView)
        workerClient = tabClients[binding.webView]
        // Requests made by service workers bypass WebViewClient — log them too
        try {
            android.webkit.ServiceWorkerController.getInstance().setServiceWorkerClient(object : android.webkit.ServiceWorkerClient() {
                override fun shouldInterceptRequest(request: android.webkit.WebResourceRequest): android.webkit.WebResourceResponse? =
                    workerClient?.shouldInterceptRequest(null, request)
            })
        } catch (_: Throwable) { }
        binding.btnBack.isEnabled = false
        updateTabButton()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureTab(webView: WebView) {
        attachLinkMenu(webView)
        val client = LoggingWebViewClient(
            packageName = requireContext().packageName,
            settings = object : LoggingWebViewClient.Settings {
                override val deepCapture get() = prefs.deepCapture
                override val adBlock get() = prefs.adBlock
                override val domSnapshots get() = prefs.domSnapshots
                override val userAgent get() = currentUserAgent()
                override val documentStartHook get() = this@BrowserFragment.documentStartHook
            },
            callbacks = object : LoggingWebViewClient.Callbacks {
                override fun onPageStarted(url: String) {
                    activity?.runOnUiThread {
                        val b = _binding ?: return@runOnUiThread
                        if (webView !== web) return@runOnUiThread
                        if (picking) setPicking(false, runJs = false)
                        val home = url == "about:blank" && !isPopup(webView)
                        if (!b.etUrl.hasFocus()) b.etUrl.setText(if (home) "" else url)
                        b.startPanel.visibility = if (home) View.VISIBLE else View.GONE
                        b.btnBack.isEnabled = canGoBackAnywhere()
                    }
                }
                override fun onUrlChanged(url: String) {
                    activity?.runOnUiThread {
                        val b = _binding ?: return@runOnUiThread
                        if (webView !== web) return@runOnUiThread
                        if (!b.etUrl.hasFocus()) b.etUrl.setText(url)
                        b.btnBack.isEnabled = canGoBackAnywhere()
                        prefs.lastUrl = url
                    }
                }
                override fun onPageFailed(url: String) {
                    activity?.runOnUiThread {
                        if (_binding == null || webView !== web) return@runOnUiThread
                        loadingPage = false
                        restoreCacheMode?.let { mode -> restoreCacheMode = null; webView.settings.cacheMode = mode }
                    }
                }
                override fun onBadCertificate(host: String, reason: String, answer: (Boolean) -> Unit) {
                    val act = activity
                    if (act == null || act.isFinishing || _binding == null) { answer(false); return }
                    var done = false
                    fun reply(yes: Boolean) { if (!done) { done = true; answer(yes) } }
                    AlertDialog.Builder(act)
                        .setTitle("Certificate problem")
                        .setMessage("The security certificate of $host can't be trusted: $reason.\n\nSomeone could be reading what you send. Open it only if you know the site, and don't type passwords there.")
                        .setPositiveButton("Open anyway") { _, _ -> reply(true) }
                        .setNegativeButton("Go back") { _, _ -> reply(false) }
                        .setOnDismissListener { reply(false) }
                        .show()
                }
                override fun onLogin(host: String, realm: String?, answer: (Pair<String, String>?) -> Unit) = askLogin(host, realm, answer)
                override fun onRendererGone(view: WebView, url: String?) {
                    activity?.runOnUiThread { replaceCrashedTab(view, url) }
                }
                override fun onPageFinished(url: String) {
                    activity?.runOnUiThread {
                        val b = _binding ?: return@runOnUiThread
                        updateTabButton()
                        if (webView !== web) return@runOnUiThread
                        loadingPage = false
                        val home = url == "about:blank" && !isPopup(webView)
                        if (!b.etUrl.hasFocus()) b.etUrl.setText(if (home) "" else url)
                        b.startPanel.visibility = if (home) View.VISIBLE else View.GONE
                        if (home) renderRecents()
                        b.btnBack.isEnabled = canGoBackAnywhere()
                        restoreCacheMode?.let { mode ->
                            restoreCacheMode = null
                            webView.settings.cacheMode = mode
                        }
                        if (prefs.scrollFix && !home) webView.evaluateJavascript(CaptureScripts.SCROLL_FIX, null)
                        if (url.startsWith("http")) {
                            prefs.lastUrl = url
                            prefs.addRecentSite(url)
                        }
                    }
                }
            }
        )

        tabClients[webView] = client
        if (webView === tabs.firstOrNull()) workerClient = client
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true) // embedded players need these

        webView.webViewClient = client
        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                val b = _binding ?: return
                if (view !== web) return
                loadingPage = newProgress in 1..99
                b.progressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.INVISIBLE
                b.progressBar.setProgressCompat(newProgress, true)
            }
            // DRM (Widevine / EME): the page asks for the protected-media identifier before it can
            // open a key session. Without this grant requestMediaKeySystemAccess is refused and
            // every encrypted stream fails. Only this one resource is granted; camera, microphone
            // and the rest are still denied.
            override fun onPermissionRequest(request: PermissionRequest?) {
                request ?: return
                val drm = request.resources.filter { it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID }
                if (drm.isNotEmpty()) request.grant(drm.toTypedArray()) else request.deny()
            }
            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) = enterFullscreen(view, callback)
            override fun onHideCustomView() = exitFullscreen()
            // window.open / target=_blank: open a real new tab and keep the opener alive, so ad-gated
            // players ("watch 5 ads to unlock") see the ad open and keep their progress.
            override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message?): Boolean {
                if (resultMsg == null) return false
                if (prefs.adBlock && !isUserGesture) return false
                return openInNewTab(webView, resultMsg)
            }
            // Without this an upload button on a page does nothing at all
            override fun onShowFileChooser(view: WebView?, callback: ValueCallback<Array<Uri>>?, params: FileChooserParams?): Boolean {
                pendingUpload?.onReceiveValue(null)
                pendingUpload = callback
                return try { uploadLauncher.launch(params?.createIntent() ?: return false); true } catch (_: Throwable) {
                    pendingUpload = null
                    callback?.onReceiveValue(null)
                    toast("This device has no file picker")
                    true
                }
            }
            override fun onCloseWindow(window: WebView?) {
                window?.let { closeTab(it) }
            }
        }

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            userAgentString = currentUserAgent()
        }
        // The WebView must own vertical drags. The AppBar/Coordinator parents get a say in nested
        // scrolling otherwise, and a page taller than the pane can feel stuck.
        webView.isNestedScrollingEnabled = false
        webView.isVerticalScrollBarEnabled = true
        webView.overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        @SuppressLint("ClickableViewAccessibility")
        val keepDrag = View.OnTouchListener { v, e ->
            if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) v.parent?.requestDisallowInterceptTouchEvent(true)
            false
        }
        webView.setOnTouchListener(keepDrag)
        webView.addJavascriptInterface(client.JSBridge(), "CS3Bridge")
        webView.addJavascriptInterface(InspectorBridge(), "CS3Inspector")

        // Inject the capture hook before any page script runs, in every frame (iframes too)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            try {
                WebViewCompat.addDocumentStartJavaScript(webView, CaptureScripts.HOOK, setOf("*"))
                documentStartHook = true
            } catch (_: Exception) { documentStartHook = false }
        }

        // Direct download links are often the real media URL — log them, and offer to download
        webView.setDownloadListener { url, userAgent, contentDisposition, mimetype, contentLength ->
            if (!url.startsWith("http", true)) {
                // blob:/data: files exist only inside the page; Android's downloader cannot fetch them
                toast("This file is created inside the page and has no link to download")
                return@setDownloadListener
            }
            LogRepository.addLog(
                NetworkLog(
                    id = UUID.randomUUID().toString(), timestamp = System.currentTimeMillis(), method = "GET",
                    url = url, requestHeaders = mapOf("User-Agent" to userAgent), requestBody = null,
                    responseCode = 0, responseHeaders = emptyMap(), responseBody = "[download — ${mimetype ?: "unknown"}, $contentLength bytes]",
                    cookies = emptyList(), mimeType = mimetype, isXHR = false, duration = 0,
                    source = "webview", kind = LogKind.classify(url, mimetype).let { if (it == LogKind.OTHER) LogKind.MEDIA else it },
                    pageUrl = webView.url
                )
            )
            val act = activity ?: return@setDownloadListener
            val name = URLUtil.guessFileName(url, contentDisposition, mimetype)
            AlertDialog.Builder(act)
                .setTitle("Download file?")
                .setMessage("$name\n\nThe link was also saved to Logs.")
                .setPositiveButton("Download") { _, _ -> downloadLink(url, mimetype, contentDisposition, userAgent) }
                .setNegativeButton("Close", null)
                .show()
        }
    }

    /** Pages behind a browser password prompt (401) used to show only the server's "denied" text. */
    private fun askLogin(host: String, realm: String?, answer: (Pair<String, String>?) -> Unit) {
        val act = activity
        if (act == null || act.isFinishing || _binding == null) { answer(null); return }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val user = EditText(act).apply { hint = "User name"; setSingleLine() }
        val pass = EditText(act).apply {
            hint = "Password"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        var done = false
        fun reply(login: Pair<String, String>?) { if (!done) { done = true; answer(login) } }
        AlertDialog.Builder(act)
            .setTitle("Sign in to $host")
            .setMessage(realm?.takeIf { it.isNotBlank() }?.let { "The site says: $it" })
            .setView(LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, 0, pad, 0); addView(user); addView(pass) })
            .setPositiveButton("Sign in") { _, _ -> reply(user.text.toString() to pass.text.toString()) }
            .setNegativeButton("Cancel", null)
            .setOnDismissListener { reply(null) }
            .show()
    }

    private fun currentUserAgent(): String = when (prefs.uaPreset) {
        "desktop" -> DESKTOP_UA
        "iphone" -> IPHONE_UA
        "tv" -> TV_UA
        "custom" -> prefs.customUa.ifBlank { mobileUserAgent.ifBlank { MOBILE_UA } }
        else -> mobileUserAgent.ifBlank { MOBILE_UA }
    }

    private fun setupControls() {
        binding.btnBack.setOnClickListener { handleBack() }
        binding.btnBack.setOnLongClickListener { showHistory(); true }
        binding.btnReload.setOnClickListener {
            val url = web.url
            if (url == null || url == "about:blank") loadUrl() else web.reload()
        }
        binding.btnReload.setOnLongClickListener { showReloadMenu(); true }
        binding.btnTabs.setOnClickListener { showTabs() }
        binding.btnTabs.setOnLongClickListener { openNewTab(); true }
        binding.etUrl.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE || isEnter(actionId, event)) { loadUrl(); true } else false
        }
        binding.btnViewLogs.setOnClickListener { (activity as? MainActivity)?.navigateToLogs() }
        binding.btnMenu.setOnClickListener { showMenu(it) }
        binding.btnPickDone.setOnClickListener { setPicking(false) }
        binding.btnStreams.setOnClickListener { playCapturedMedia() }
        binding.captureBar.setOnClickListener { showChecklist() }
    }

    private fun showMenu(anchor: View) {
        val popup = PopupMenu(requireContext(), anchor)
        val m = popup.menu
        val isHome = web.url == null || web.url == "about:blank"
        m.add(0, M_HOME, 0, "🏠 Home / start page")
        m.add(0, M_NEW_TAB, 0, "＋ New tab")
        m.add(0, M_DESKTOP, 0, "🖥 Desktop site").setCheckable(true).isChecked = prefs.uaPreset == "desktop"
        m.add(0, M_FIND, 0, "🔍 Find in page")
        if (!isHome) {
            m.add(0, M_SHARE, 0, "📤 Share page")
            m.add(0, M_EXTERNAL, 0, "🌐 Open in external browser")
        }
        if (currentTab > 0) {
            m.add(0, M_CLOSE_TAB, 0, "✕ Close this tab")
        }
        m.add(0, M_DEEP, 1, "Deep capture").setCheckable(true).isChecked = prefs.deepCapture
        m.add(0, M_DOM, 2, "Save rendered page HTML").setCheckable(true).isChecked = prefs.domSnapshots
        m.add(0, M_ADS, 3, "Block ads & popups").setCheckable(true).isChecked = prefs.adBlock
        m.add(0, M_SCROLLFIX, 4, "Make clipped pages scrollable").setCheckable(true).isChecked = prefs.scrollFix
        m.add(1, M_FORCE_SCROLL, 5, "⇵ Force scroll (page stuck / cut off)")
        m.add(0, M_PAUSE, 6, "Pause capture").setCheckable(true).isChecked = LogRepository.isPaused
        m.add(0, M_FULL_BODIES, 7, "Full response bodies").setCheckable(true).isChecked = prefs.fullBodies
        m.add(0, M_SCRIPTS, 8, "Capture JavaScript files").setCheckable(true).isChecked = prefs.captureScripts
        m.add(1, M_GRAB_SCRIPTS, 9, "Grab this page's scripts now")
        m.add(1, M_PICK, 10, "🎯 Pick element → CSS selector")
        m.add(1, M_CONSOLE, 11, "⌨ JS console")
        m.add(1, M_CHECKLIST, 12, "✓ Capture checklist")
        m.add(0, M_UA, 13, "User agent: ${uaLabel()}…")
        m.add(1, M_PLAY_MEDIA, 14, "▶ Play captured media")
        m.add(1, M_SNAPSHOT, 15, "Snapshot this page now")
        m.add(1, M_COPY_URL, 16, "Copy page URL")
        m.add(1, M_COOKIES, 17, "Show cookies for this site")
        val recents = prefs.recentSites
        if (recents.isNotEmpty()) {
            val sub = m.addSubMenu(2, M_RECENT, 18, "Recent sites")
            recents.forEachIndexed { i, site -> sub.add(2, M_RECENT_BASE + i, i, site) }
            sub.add(2, M_CLEAR_RECENTS, recents.size, "Clear recent sites")
        }
        m.add(1, M_FORWARD, 19, "Forward")
        m.add(1, M_PICKS, 20, "Saved selector picks")
        m.add(1, M_CLEAR_LOGS, 21, "Clear captured logs")
        m.add(1, M_CLEAR_DATA, 22, "Clear cookies & site data")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                M_HOME -> goHome()
                M_NEW_TAB -> openNewTab()
                M_DESKTOP -> toggleDesktop()
                M_FIND -> showFindBar()
                M_SHARE -> sharePage()
                M_EXTERNAL -> openExternal()
                M_CLOSE_TAB -> { if (currentTab > 0) closeTab(web) }
                M_DEEP -> { prefs.deepCapture = !prefs.deepCapture; updateModes()
                    toast(if (prefs.deepCapture) "Deep capture on — reload the page" else "Deep capture off (use if a site breaks)") }
                M_DOM -> { prefs.domSnapshots = !prefs.domSnapshots; updateModes() }
                M_ADS -> { prefs.adBlock = !prefs.adBlock; updateModes()
                    if (prefs.adBlock) web.evaluateJavascript(CaptureScripts.AD_BLOCK, null)
                    toast(if (prefs.adBlock) "Ad & popup blocking on" else "Ad blocking off") }
                M_SCROLLFIX -> { prefs.scrollFix = !prefs.scrollFix
                    web.evaluateJavascript(if (prefs.scrollFix) CaptureScripts.SCROLL_FIX else CaptureScripts.SCROLL_FIX_STOP, null)
                    toast(if (prefs.scrollFix) "Clipped pages will be made scrollable" else "Page scroll fix off") }
                M_FORCE_SCROLL -> { web.evaluateJavascript(CaptureScripts.SCROLL_FORCE, null)
                    toast("Forced scrolling on for this page — try dragging now") }
                M_UA -> chooseUserAgent()
                M_PICK -> setPicking(!picking)
                M_CONSOLE -> showConsole()
                M_CHECKLIST -> showChecklist()
                M_PICKS -> showSavedPicks()
                M_PAUSE -> LogRepository.setPaused(!LogRepository.isPaused)
                M_FULL_BODIES -> {
                    prefs.fullBodies = !prefs.fullBodies
                    applyBodyLimits()
                    toast(
                        if (prefs.fullBodies) "Full bodies on - reload the page to capture whole responses"
                        else "Full bodies off - responses are capped again"
                    )
                }
                M_PLAY_MEDIA -> playCapturedMedia()
                M_SCRIPTS -> {
                    prefs.captureScripts = !prefs.captureScripts
                    applyBodyLimits()
                    toast(
                        if (prefs.captureScripts) "Capturing JS bodies - reload the page, then export"
                        else "JS bodies off"
                    )
                }
                M_GRAB_SCRIPTS -> capturePageScripts()
                M_FORWARD -> if (web.canGoForward()) web.goForward() else toast("Nothing to go forward to")
                M_SNAPSHOT -> { val url = web.url
                    if (url != null && url != "about:blank") loggingClient.snapshotDom(web, url, force = true) { toast("Page HTML saved to Logs") }
                    else toast("Open a page first") }
                M_COPY_URL -> web.url?.takeIf { it.startsWith("http") }?.let { ShareUtils.copyToClipboard(requireContext(), it, "URL") } ?: toast("Open a page first")
                M_COOKIES -> showCookies()
                M_CLEAR_LOGS -> LogRepository.clearLogs()
                M_CLEAR_DATA -> confirmClearData()
                M_CLEAR_RECENTS -> { prefs.clearRecentSites(); renderRecents(); toast("Recent sites cleared") }
                else -> if (item.itemId >= M_RECENT_BASE) {
                    prefs.recentSites.getOrNull(item.itemId - M_RECENT_BASE)?.let { open(it) }
                } else return@setOnMenuItemClickListener false
            }
            true
        }
        popup.show()
    }

    // ---- browser conveniences ----

    private fun goHome() {
        val b = _binding ?: return
        b.etUrl.setText("")
        b.etUrl.clearFocus()
        (requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(b.etUrl.windowToken, 0)
        b.startPanel.visibility = View.VISIBLE
        renderRecents()
        // about:blank keeps history usable: Back returns to the page you were on.
        popups -= web
        web.loadUrl("about:blank")
    }

    private fun toggleDesktop() {
        val next = if (prefs.uaPreset == "desktop") "mobile" else "desktop"
        applyUserAgent(next)
    }

    private fun sharePage() {
        val url = web.url?.takeIf { it.startsWith("http") } ?: run { toast("Open a page first"); return }
        val title = web.title?.takeIf { it.isNotBlank() } ?: url
        try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, title)
                putExtra(Intent.EXTRA_TEXT, "$title\n$url")
            }
            startActivity(Intent.createChooser(intent, "Share page"))
        } catch (t: Throwable) {
            toast("Could not share: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    private fun openExternal() {
        val url = web.url?.takeIf { it.startsWith("http") } ?: run { toast("Open a page first"); return }
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (t: Throwable) {
            toast("No app can open this link")
        }
    }

    /** Long-press Back: jump straight to any entry in this tab's history. */
    private fun showHistory() {
        val list = try { web.copyBackForwardList() } catch (_: Throwable) { null } ?: return
        val size = list.size
        if (size <= 1) { toast("No history in this tab yet"); return }
        val entries = (0 until size).map { list.getItemAtIndex(it) }
        val labels = entries.mapIndexed { i, e ->
            val title = e.title?.takeIf { it.isNotBlank() } ?: e.url
            (if (i == list.currentIndex) "● " else "   ") + title.take(80)
        }.toTypedArray()
        AlertDialog.Builder(requireContext())
            .setTitle("History")
            .setItems(labels) { _, i ->
                val delta = i - list.currentIndex
                if (delta != 0) {
                    try { web.goBackOrForward(delta) } catch (_: Throwable) { }
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    /** Long-press Reload: refresh options including a cache-bypassing reload for fresh captures. */
    private fun showReloadMenu() {
        val options = mutableListOf("Reload", "Reload without cache (fresh capture)")
        if (loadingPage) options += "Stop loading"
        val hasPage = web.url?.startsWith("http") == true
        if (hasPage) { options += "Open in external browser"; options += "Share page" }
        AlertDialog.Builder(requireContext())
            .setTitle("Page")
            .setItems(options.toTypedArray()) { _, i ->
                when (options[i]) {
                    "Reload" -> { if (web.url == null || web.url == "about:blank") loadUrl() else web.reload() }
                    "Reload without cache (fresh capture)" -> reloadNoCache()
                    "Stop loading" -> { try { web.stopLoading() } catch (_: Throwable) { }; loadingPage = false }
                    "Open in external browser" -> openExternal()
                    "Share page" -> sharePage()
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun reloadNoCache() {
        val url = web.url
        if (url.isNullOrBlank() || url == "about:blank") { loadUrl(); return }
        try {
            // A second tap while the first reload still runs must not store "no cache" as the normal mode
            restoreCacheMode = restoreCacheMode ?: web.settings.cacheMode
            web.settings.cacheMode = WebSettings.LOAD_NO_CACHE
            web.reload()
            // Safety net: if the load never finishes, still restore the user's cache mode.
            binding.root.postDelayed({
                val mode = restoreCacheMode ?: return@postDelayed
                restoreCacheMode = null
                _binding?.let { tabs.forEach { it.settings.cacheMode = mode } }
            }, 8000)
            toast("Reloading without cache…")
        } catch (t: Throwable) {
            restoreCacheMode = null
            toast("Reload failed: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    /** Hands a link to Android's DownloadManager with the browser's cookies and referer. */
    private fun downloadLink(url: String, mime: String? = null, disposition: String? = null, userAgent: String? = null) {
        val ctx = requireContext().applicationContext
        if (!url.startsWith("http", true)) { toast("Only web links can be downloaded"); return }
        try {
            val name = URLUtil.guessFileName(url, disposition, mime).ifBlank { "download.bin" }
            val req = DownloadManager.Request(Uri.parse(url))
                .setTitle(name)
                .setDescription("Downloaded with CS3 Extension Builder")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            // The normal Downloads folder, where people look for it. Below Android 10 that needs a
            // storage permission, so there it goes to the app's own folder.
            if (android.os.Build.VERSION.SDK_INT >= 29) req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
            else req.setDestinationInExternalFilesDir(ctx, Environment.DIRECTORY_DOWNLOADS, name)
            // Links are often tied to the browser that asked for them
            req.addRequestHeader("User-Agent", userAgent?.takeIf { it.isNotBlank() } ?: currentUserAgent())
            if (!mime.isNullOrBlank()) req.setMimeType(mime)
            CookieManager.getInstance().getCookie(url)?.takeIf { it.isNotBlank() }?.let { req.addRequestHeader("Cookie", it) }
            web.url?.takeIf { it.startsWith("http") }?.let { req.addRequestHeader("Referer", it) }
            val dm = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.enqueue(req)
            toast("Download started: $name")
        } catch (t: Throwable) {
            toast("Download failed: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    /** Keeps DeepCapture and the exporter in step with the setting. */
    private fun applyBodyLimits() {
        DeepCapture.storeFullBodies = prefs.fullBodies
        DeepCapture.captureScripts = prefs.captureScripts
        LogExporter.fullBodies = prefs.fullBodies
    }

    /**
     * Long-pressing a link offers what a normal browser does. The WebView's own long-press only
     * selects text, so without this the link url is never reachable.
     */
    private fun attachLinkMenu(webView: WebView) {
        webView.setOnLongClickListener {
            // The hit-test result is read from the WebView itself: a long-click listener gets the
            // View, not the Message that WebView's internal handler uses.
            val result = webView.hitTestResult ?: return@setOnLongClickListener false
            val href = result.extra ?: return@setOnLongClickListener false
            if (!href.startsWith("http")) return@setOnLongClickListener false
            if (result.type == WebView.HitTestResult.SRC_ANCHOR_TYPE ||
                result.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
            ) {
                showLinkMenu(href)
                true
            } else {
                false
            }
        }
    }

    private fun showLinkMenu(url: String) {
        val items = mutableListOf<String>()
        if (MediaTypes.looksPlayable(url)) items += "▶ Play in player"
        items += "Open in a new tab"
        items += "Open in a background tab"
        items += "Copy link"
        items += "Share link"
        items += "⬇ Download link"
        items += "Open in another browser"

        AlertDialog.Builder(requireContext())
            .setTitle(url.take(90))
            .setItems(items.toTypedArray()) { _, index ->
                when (items[index]) {
                    "▶ Play in player" -> PlayerActivity.start(
                        requireContext(), url, web.url,
                        mapOf("Referer" to (web.url ?: ""))
                    )
                    "Open in a new tab" -> openNewTab(url)
                    "Open in a background tab" -> openInBackground(url)
                    "Copy link" -> ShareUtils.copyToClipboard(requireContext(), url, "Link")
                    "Share link" -> try {
                        val send = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, url) }
                        startActivity(Intent.createChooser(send, "Share link"))
                    } catch (t: Throwable) { toast("Could not share link") }
                    "⬇ Download link" -> downloadLink(url)
                    "Open in another browser" -> runCatching {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    }.onFailure { toast("No app can open this link") }
                }
            }
            .show()
    }

    /** Find on page with Find / Prev / Next and a live match counter. */
    private fun showFindBar() {
        val ctx = requireContext()
        val dp = resources.displayMetrics.density
        val input = EditText(ctx).apply {
            hint = "Text to find"
            setSingleLine()
            setSelectAllOnFocus(true)
        }
        val status = TextView(ctx).apply {
            textSize = 12f
            setPadding(0, (6 * dp).toInt(), 0, 0)
        }
        fun button(label: String, onClick: () -> Unit) = android.widget.Button(ctx).apply {
            text = label
            isAllCaps = false
            textSize = 12f
            minWidth = 0
            minimumWidth = 0
            setPadding((8 * dp).toInt(), 0, (8 * dp).toInt(), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { onClick() }
        }
        // FindListener params: (activeMatchOrdinal, numberOfMatches, isDoneCounting)
        val listener = WebView.FindListener { active, total, _ ->
            activity?.runOnUiThread {
                if (_binding == null) return@runOnUiThread
                status.text = if (total > 0) "${active + 1} of $total matches" else "No matches"
            }
        }
        var lastQuery = ""
        fun search(q: String) {
            if (q.isBlank()) return
            lastQuery = q
            status.text = "Searching…"
            // The listener must be installed before findAllAsync or the first result can be missed.
            web.setFindListener(listener)
            web.findAllAsync(q)
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(button("Find") { search(input.text.toString().trim()) })
            addView(button("‹ Prev") {
                val q = input.text.toString().trim()
                if (q != lastQuery) search(q) else if (q.isNotBlank()) web.findNext(false)
            })
            addView(button("Next ›") {
                val q = input.text.toString().trim()
                if (q != lastQuery) search(q) else if (q.isNotBlank()) web.findNext(true)
            })
        }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * dp).toInt()
            setPadding(pad, (8 * dp).toInt(), pad, 0)
            addView(input)
            addView(row)
            addView(status)
        }
        val dialog = AlertDialog.Builder(ctx)
            .setTitle("Find in page")
            .setView(box)
            .setNegativeButton("Close", null)
            .setOnDismissListener {
                try {
                    web.clearMatches()
                    web.setFindListener(null)
                } catch (_: Throwable) { }
            }
            .create()
        input.setOnEditorActionListener { _, actionId, event ->
            if (isEnter(actionId, event) || actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                search(input.text.toString().trim()); true
            } else false
        }
        dialog.show()
        input.requestFocus()
    }

    private val scriptClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(40, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Fetches the current page's own scripts through OkHttp and stores them as logs.
     *
     * The scripts toggle only records a bundle the WebView actually downloads, and a SPA that has
     * already been visited serves its bundle from cache, so the file that matters never crosses
     * the network again. This asks the page which scripts it uses and fetches each one directly,
     * which is what you want on a site that encrypts its api: the key is in there.
     */
    private fun capturePageScripts() {
        val pageUrl = web.url
        if (pageUrl == null || !pageUrl.startsWith("http")) { toast("Open a page first"); return }
        toast("Fetching this page's scripts…")
        val ua = currentUserAgent()
        // Each script gets the cookies of its own host. Sending the page's cookies everywhere would
        // hand the site's login to every CDN and ad server it loads a script from.
        fun cookiesFor(src: String) = try { CookieManager.getInstance().getCookie(src) } catch (_: Throwable) { null }
        // Read the scripts from the live page (not a fresh fetch of the HTML): SPA bundles, the
        // Cloudflare-cleared document and inline config objects are all included this way.
        web.evaluateJavascript(InspectorScripts.PAGE_SCRIPTS) { raw ->
            if (!isAdded || _binding == null) return@evaluateJavascript
            val data = try {
                val inner = gson.fromJson(raw, String::class.java) ?: "{}"
                com.google.gson.JsonParser.parseString(inner).asJsonObject
            } catch (_: Throwable) { null }
            val srcs = data?.getAsJsonArray("srcs")
                ?.mapNotNull { el -> runCatching { el.asString }.getOrNull() }
                ?.filter { it.startsWith("http") }?.distinct()?.take(MAX_SCRIPT_FETCH).orEmpty()
            val inline = data?.getAsJsonArray("inline")
                ?.mapNotNull { el -> runCatching { el.asString }.getOrNull() }.orEmpty()

            viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                val captured = ArrayList<NetworkLog>()
                var inlineChars = 0
                var inlineCount = 0
                for (text in inline) {
                    if (text.length < 40 || inlineCount >= MAX_INLINE_SCRIPTS) continue
                    if (inlineChars >= MAX_INLINE_TOTAL_CHARS) break
                    val body = text.take(minOf(MAX_INLINE_CHARS, MAX_INLINE_TOTAL_CHARS - inlineChars))
                    if (body.isBlank()) continue
                    inlineChars += body.length
                    inlineCount++
                    captured += NetworkLog(
                        id = UUID.randomUUID().toString(),
                        timestamp = System.currentTimeMillis(),
                        method = "GET",
                        url = "${pageUrl.substringBefore('#')}#inline-script-$inlineCount",
                        requestHeaders = mapOf("User-Agent" to ua),
                        requestBody = null,
                        responseCode = 200,
                        responseHeaders = emptyMap(),
                        responseBody = body,
                        cookies = emptyList(),
                        mimeType = "application/javascript",
                        isXHR = false,
                        duration = 0L,
                        source = "scripts",
                        kind = LogKind.SCRIPT,
                        isMainFrame = false,
                        pageUrl = pageUrl,
                        responseSize = text.length.toLong()
                    )
                }

                for (src in srcs) {
                    val fetched = try {
                        scriptClient.newCall(
                            Request.Builder().url(src)
                                .header("User-Agent", ua)
                                .header("Referer", pageUrl)
                                .apply { cookiesFor(src)?.takeIf { it.isNotBlank() }?.let { header("Cookie", it) } }
                                .build()
                        ).execute().use { r ->
                            val respHeaders = LinkedHashMap<String, String>()
                            r.headers.names().forEach { n -> respHeaders[n] = r.headers(n).joinToString(", ") }
                            if (r.isSuccessful) {
                                val text = r.body?.byteStream()?.use { readLimited(it, MAX_SCRIPT_BYTES) } ?: ""
                                Triple(r.code, respHeaders, text)
                            } else Triple(r.code, respHeaders, null)
                        }
                    } catch (_: Throwable) { continue }
                    val status = fetched.first
                    val headers = fetched.second
                    val body = fetched.third
                    if (status !in 200..299 || body == null || body.isEmpty()) continue
                    captured += NetworkLog(
                        id = UUID.randomUUID().toString(),
                        timestamp = System.currentTimeMillis(),
                        method = "GET",
                        url = src,
                        requestHeaders = mapOf("User-Agent" to ua, "Referer" to pageUrl),
                        requestBody = null,
                        responseCode = status,
                        responseHeaders = headers,
                        responseBody = body,
                        cookies = emptyList(),
                        mimeType = "application/javascript",
                        isXHR = false,
                        duration = 0L,
                        source = "scripts",
                        kind = LogKind.SCRIPT,
                        isMainFrame = false,
                        pageUrl = pageUrl,
                        responseSize = body.length.toLong()
                    )
                }

                if (captured.isNotEmpty()) LogRepository.addLogs(captured)
                withContext(Dispatchers.Main) {
                    if (!isAdded) return@withContext
                    val external = captured.size - inlineCount
                    toast(
                        if (captured.isEmpty()) "No scripts found on this page"
                        else "Captured $external script(s)" + (if (inlineCount > 0) " + $inlineCount inline" else "") + " — export the log now"
                    )
                }
            }
        }
    }

    /** Reads at most [maxBytes] from a stream so a multi-megabyte bundle cannot exhaust memory. */
    private fun readLimited(input: java.io.InputStream, maxBytes: Int): String {
        val out = java.io.ByteArrayOutputStream(minOf(maxBytes, 64 * 1024))
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (total < maxBytes) {
            val n = try { input.read(buf, 0, minOf(buf.size, maxBytes - total)) } catch (_: Throwable) { -1 }
            if (n <= 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toString(Charsets.UTF_8.name())
    }

    /** At the limit the oldest tab goes, but never the one in use or the one opening the new tab. */
    private fun makeRoomForTab(opener: WebView) {
        while (tabs.size >= MAX_TABS) {
            val victim = tabs.drop(1).firstOrNull { it !== web && it !== opener } ?: return
            closeTab(victim)
        }
    }

    /**
     * The page's process crashed (usually out of memory). Its WebView is dead: put a fresh one in
     * its place, so only that page is lost instead of the whole app with everything captured.
     */
    private fun replaceCrashedTab(dead: WebView, url: String?) {
        val b = _binding ?: return
        val index = tabs.indexOf(dead)
        if (index < 0) return
        val onScreen = index == currentTab
        if (onScreen && picking) setPicking(false, runJs = false)
        exitFullscreen()
        val fresh = WebView(requireContext())
        tabs[index] = fresh
        tabClients.remove(dead)
        tabOpener.remove(dead)?.let { tabOpener[fresh] = it }
        tabOpener.entries.forEach { e -> if (e.value === dead) e.setValue(fresh) }
        configureTab(fresh)
        val at = b.webContainer.indexOfChild(dead).coerceAtLeast(0)
        b.webContainer.removeView(dead)
        b.webContainer.addView(fresh, at, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        fresh.visibility = if (onScreen) View.VISIBLE else View.INVISIBLE
        if (shown === dead) shown = fresh
        try { dead.destroy() } catch (_: Throwable) { }
        if (onScreen) {
            loadingPage = false
            b.progressBar.visibility = View.INVISIBLE
            b.startPanel.visibility = View.GONE
            // Not reloaded by itself: a page that crashes every time would loop
            if (url != null) b.etUrl.setText(url)
            toast("This page crashed. Tap reload to try again; your captures are safe.")
        }
    }

    /** Adds a tab behind the current one, without showing it. */
    private fun addTab(url: String?, opener: WebView? = null): WebView {
        val tab = WebView(requireContext())
        configureTab(tab)
        binding.webContainer.addView(
            tab,
            binding.webContainer.indexOfChild(binding.startPanel),
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        tabs += tab
        if (opener != null) tabOpener[tab] = opener
        tab.visibility = View.INVISIBLE
        if (url != null) tab.loadUrl(url)
        return tab
    }

    private fun openNewTab(url: String? = null) {
        if (_binding == null) return
        makeRoomForTab(web)
        addTab(url, opener = web)
        switchTo(tabs.lastIndex)
        toast(if (url != null) "Opened in a new tab" else "New tab")
        updateTabButton()
    }

    private fun openInBackground(url: String) {
        if (_binding == null) return
        makeRoomForTab(web)
        addTab(url, opener = web)
        updateTabButton()
        toast("Opened in a background tab")
    }

    /** Everything playable captured so far, newest first - this is how a stream gets watched. */
    private fun playCapturedMedia() {
        val page = web.url
        val media = LogRepository.getSnapshot()
            .filter { LogDetailSheet.isPlayable(it) && it.responseCode != 403 }
            .sortedByDescending { it.timestamp }
            .distinctBy { it.url }
            .let { all ->
                val here = all.filter { page != null && it.pageUrl == page }
                (here + all.filterNot { l -> here.any { it.url == l.url } }).take(20)
            }

        if (media.isEmpty()) {
            toast("No media captured yet - press play on the page first, then try again")
            return
        }

        val labels = media.map { l ->
            val mark = if (page != null && l.pageUrl == page) "• " else "  "
            mark + "${LogKind.label(l.kind)} · " + l.url.take(70)
        }.toTypedArray()

        AlertDialog.Builder(requireContext())
            .setTitle("Play captured media")
            .setItems(labels) { _, i ->
                val log = media[i]
                PlayerActivity.start(requireContext(), log.url, log.pageUrl, LogDetailSheet.playerHeaders(log), log.kind)
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showCookies() {
        val url = web.url ?: return
        val cookies = CookieManager.getInstance().getCookie(url)
        val text = cookies?.split(";")?.joinToString("\n") { it.trim() }?.ifBlank { null } ?: "(no cookies)"
        AlertDialog.Builder(requireContext())
            .setTitle("Cookies — ${android.net.Uri.parse(url).host}")
            .setMessage(text)
            .setPositiveButton("Close", null)
            .setNeutralButton("Copy") { _, _ -> ShareUtils.copyToClipboard(requireContext(), cookies ?: "", "Cookies") }
            .show()
    }

    private fun confirmClearData() {
        AlertDialog.Builder(requireContext())
            .setTitle("Clear cookies & site data?")
            .setMessage("Signs you out of every site in this browser and clears its cache. Useful to capture a site's first-visit flow (tokens, Cloudflare, etc.).")
            .setPositiveButton("Clear") { _, _ ->
                CookieManager.getInstance().removeAllCookies(null)
                CookieManager.getInstance().flush()
                WebStorage.getInstance().deleteAllData()
                web.clearCache(true)
                web.clearHistory()
                toast("Cleared")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun updateModes() {
        val b = _binding ?: return
        val parts = mutableListOf<String>()
        if (prefs.deepCapture) parts += "DEEP"
        if (prefs.adBlock) parts += "ADBLOCK"
        if (prefs.uaPreset != "mobile") parts += uaLabel().uppercase()
        b.tvModes.text = parts.joinToString(" · ")
    }

    private fun observeLogs() {
        LogRepository.logs.observe(viewLifecycleOwner) { renderStatus(it) }
        LogRepository.paused.observe(viewLifecycleOwner) { renderStatus(LogRepository.logs.value ?: emptyList()) }
    }

    /** The newest list that still has to be counted; null when the bar is up to date. */
    private var statusOf: List<NetworkLog>? = null
    private var statusJob: kotlinx.coroutines.Job? = null

    /**
     * Counts what was captured, away from the screen's own thread: with thousands of requests this
     * takes long enough to make scrolling and typing stutter, and it is asked for several times a second.
     */
    private fun renderStatus(logs: List<NetworkLog>) {
        statusOf = logs
        if (isHidden || statusJob?.isActive == true) return
        statusJob = viewLifecycleOwner.lifecycleScope.launch {
            while (true) {
                val current = statusOf ?: break
                statusOf = null
                val paused = LogRepository.isPaused
                val (text, streams) = withContext(Dispatchers.Default) {
                    val apis = current.count { it.kind == LogKind.XHR }
                    val progress = CaptureProgress.compute(current)
                    // Stream badge: playable media found so far
                    val streams = current.filter { l -> LogDetailSheet.isPlayable(l) && l.responseCode != 403 }.distinctBy { it.url.substringBefore('?') }.size
                    when {
                        paused -> "Paused — ${current.size} logged"
                        current.isEmpty() -> "Ready — browse to start capturing"
                        progress.complete -> "✓ Ready to generate · ${current.size} req · $apis API"
                        else -> "${progress.compact()} · ${current.size}"
                    } to streams
                }
                val b = _binding ?: break
                b.captureIndicator.setBackgroundResource(if (paused) R.drawable.bg_indicator_dot_paused else R.drawable.bg_indicator_dot)
                b.tvCaptureStatus.text = text
                b.btnStreams.visibility = if (streams > 0) View.VISIBLE else View.GONE
                b.btnStreams.text = "▶ $streams"
                kotlinx.coroutines.delay(300)
            }
        }
    }

    /** What a good capture still needs, tappable from the capture bar. */
    private fun showChecklist() {
        val state = CaptureProgress.compute(LogRepository.getSnapshot())
        val msg = buildString {
            appendLine(state.host?.let { "Site: $it" } ?: "No site captured yet.")
            appendLine()
            state.steps.forEach { st ->
                appendLine((if (st.done) "✓ " else "○ ") + st.name)
                if (st.done) st.evidence?.let { appendLine("   ${it.take(90)}") } else appendLine("   → ${st.hint}")
            }
            appendLine()
            append(if (state.complete) "Everything is captured — go to Logs and tap Generate." else "Do the ○ steps, then Generate. The generator only knows what you showed it.")
        }
        AlertDialog.Builder(requireContext())
            .setTitle("Capture checklist  ${state.doneCount}/4")
            .setMessage(msg)
            .setPositiveButton(if (state.complete) "Generate" else "OK") { _, _ ->
                if (state.complete) (activity as? MainActivity)?.generateAndShowCode()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    // ---- element picker ----

    inner class InspectorBridge {
        @JavascriptInterface
        fun onPick(json: String) {
            // Any page could call this; only listen while the user is picking
            activity?.runOnUiThread { if (_binding != null && picking) showPick(json) }
        }
    }

    private fun setPicking(on: Boolean, runJs: Boolean = true) {
        val b = _binding ?: return
        if (on == picking) return
        picking = on
        b.pickBar.visibility = if (on) View.VISIBLE else View.GONE
        if (runJs) web.evaluateJavascript(if (on) InspectorScripts.PICKER else InspectorScripts.PICK_STOP, null)
        if (!on) { pickSheet?.dismiss(); pickSheet = null }
        else toast("Tap a movie card, title, poster or episode link")
    }

    private fun showPick(json: String) {
        val host = web.url?.let { Uri.parse(it).host } ?: return
        val sheet = pickSheet ?: PickSheet(
            requireContext(), host,
            test = { sel, done ->
                web.evaluateJavascript(InspectorScripts.testSelector(gson.toJson(sel))) { raw ->
                    try {
                        val str = gson.fromJson(raw, String::class.java)
                        val o = com.google.gson.JsonParser.parseString(str).asJsonObject
                        if (o.has("error")) done(0, emptyList(), o.get("error").asString)
                        else done(o.get("count").asInt, o.getAsJsonArray("samples").map { it.asString }, null)
                    } catch (e: Exception) { done(0, emptyList(), e.message) }
                }
            },
            parent = { web.evaluateJavascript(InspectorScripts.PICK_PARENT, null) },
            child = { web.evaluateJavascript(InspectorScripts.PICK_CHILD, null) },
            onSaved = { prefs.saveSelectorHints() }
        ).also { pickSheet = it }
        sheet.show(json)
    }

    private fun showSavedPicks() {
        val host = web.url?.let { Uri.parse(it).host }
        val all = SelectorHints.all()
        if (all.isEmpty()) { toast("No picks yet — use 🎯 Pick element on a site"); return }
        val text = all.entries.joinToString("\n\n") { (h, m) ->
            h + "\n" + m.entries.joinToString("\n") { (r, v) -> "  ${r.label}: ${v.selector}${v.attr?.let { a -> " [$a]" } ?: ""}" }
        }
        AlertDialog.Builder(requireContext())
            .setTitle("Selectors you picked")
            .setMessage(text)
            .setPositiveButton("Close", null)
            .apply {
                if (host != null && SelectorHints.get(host).isNotEmpty()) setNeutralButton("Clear this site") { _, _ ->
                    SelectorHints.clear(host); prefs.saveSelectorHints(); toast("Cleared picks for $host")
                }
            }
            .show()
    }

    // ---- JS console ----

    private fun showConsole() {
        val ctx = requireContext()
        val dp = resources.displayMetrics.density
        val input = android.widget.EditText(ctx).apply {
            setText(prefs.lastConsoleCode)
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = 13f
            minLines = 3
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val wrap = android.widget.FrameLayout(ctx).apply {
            setPadding((20 * dp).toInt(), (8 * dp).toInt(), (20 * dp).toInt(), 0)
            addView(input)
        }
        AlertDialog.Builder(ctx)
            .setTitle("JS console — runs in this page")
            .setView(wrap)
            .setPositiveButton("Run") { _, _ -> runConsole(input.text.toString()) }
            .setNeutralButton("Snippets") { _, _ ->
                val keys = InspectorScripts.SNIPPETS.keys.toTypedArray()
                AlertDialog.Builder(ctx).setTitle("Snippets")
                    .setItems(keys) { _, i -> runConsole(InspectorScripts.SNIPPETS.getValue(keys[i])) }
                    .show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun runConsole(code: String) {
        if (code.isBlank()) return
        prefs.lastConsoleCode = code
        web.evaluateJavascript(InspectorScripts.console(gson.toJson(code))) { raw ->
            val out = try { gson.fromJson(raw, String::class.java) } catch (_: Exception) { raw } ?: "null"
            if (_binding == null) return@evaluateJavascript
            AlertDialog.Builder(requireContext())
                .setTitle("Result")
                .setMessage(out.take(20000))
                .setPositiveButton("Close", null)
                .setNeutralButton("Copy") { _, _ -> ShareUtils.copyToClipboard(requireContext(), out, "JS result") }
                .setNegativeButton("Again") { _, _ -> showConsole() }
                .show()
        }
    }

    // ---- user agent ----

    private fun uaLabel() = when (prefs.uaPreset) {
        "desktop" -> "Desktop"; "iphone" -> "iPhone"; "tv" -> "Android TV"; "custom" -> "Custom"; else -> "Mobile"
    }

    private fun chooseUserAgent() {
        val keys = arrayOf("mobile", "desktop", "iphone", "tv", "custom")
        val names = arrayOf("Mobile (this phone's Chrome)", "Desktop Chrome", "iPhone Safari", "Android TV", "Custom…")
        AlertDialog.Builder(requireContext())
            .setTitle("User agent")
            .setSingleChoiceItems(names, keys.indexOf(prefs.uaPreset).coerceAtLeast(0)) { dlg, i ->
                dlg.dismiss()
                if (keys[i] == "custom") {
                    val input = android.widget.EditText(requireContext()).apply { setText(prefs.customUa.ifBlank { currentUserAgent() }) }
                    AlertDialog.Builder(requireContext()).setTitle("Custom user agent").setView(input)
                        .setPositiveButton("Use") { _, _ -> prefs.customUa = input.text.toString().trim(); applyUserAgent("custom") }
                        .setNegativeButton("Cancel", null).show()
                } else applyUserAgent(keys[i])
            }
            .show()
    }

    private fun applyUserAgent(preset: String) {
        prefs.uaPreset = preset
        tabs.forEach { it.settings.userAgentString = currentUserAgent() }
        updateModes()
        val url = web.url
        if (url != null && url != "about:blank") web.reload()
        toast("User agent: ${uaLabel()}")
    }

    private fun renderRecents() {
        val recents = prefs.recentSites
        binding.tvRecentLabel.visibility = if (recents.isEmpty()) View.GONE else View.VISIBLE
        binding.recentChips.removeAllViews()
        recents.forEach { site ->
            binding.recentChips.addView(Chip(requireContext()).apply {
                text = site.removePrefix("https://").removePrefix("http://")
                setOnClickListener { open(site) }
            })
        }
    }

    /** Enter on a real keyboard or a TV remote's text field comes without an action id. */
    private fun isEnter(actionId: Int, event: android.view.KeyEvent?) = CodeFragment.isEnter(actionId, event)

    private fun loadUrl() {
        val input = binding.etUrl.text.toString().trim()
        if (input.isBlank()) return
        open(Urls.fromTyped(input))
    }

    fun open(url: String) {
        val b = _binding ?: return
        b.startPanel.visibility = View.GONE
        b.etUrl.setText(url)
        b.etUrl.clearFocus()
        (requireContext().getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(b.etUrl.windowToken, 0)
        web.loadUrl(url)
    }

    // ---- tabs (popups open here so the opener page keeps its state) ----

    private fun openInNewTab(opener: WebView, resultMsg: android.os.Message): Boolean {
        if (_binding == null) return false
        val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
        makeRoomForTab(opener)
        val tab = addTab(null, opener)
        popups += tab
        transport.webView = tab
        resultMsg.sendToTarget()
        switchTo(tabs.lastIndex)
        toast("Opened in a new tab — press back to return")
        return true
    }

    private fun switchTo(index: Int) {
        val b = _binding ?: return
        if (index !in tabs.indices) return
        val previous = shown
        // The picker lives in the page of the old tab: switch it off there first
        if (picking && previous != null && previous !== tabs[index]) {
            if (previous in tabs) previous.evaluateJavascript(InspectorScripts.PICK_STOP, null)
            setPicking(false, runJs = false)
        }
        currentTab = index
        val now = web
        shown = now
        tabs.forEach { it.visibility = if (it === now) View.VISIBLE else View.INVISIBLE }
        if (previous !== now) {
            // Pages that wait for you to "come back" from an ad listen for focus / visibility
            now.evaluateJavascript(RETURN_EVENTS, null)
        }
        val home = (now.url == null || now.url == "about:blank") && !isPopup(now)
        b.startPanel.visibility = if (home) View.VISIBLE else View.GONE
        if (home) renderRecents()
        b.etUrl.setText(if (home) "" else now.url ?: "")
        b.btnBack.isEnabled = canGoBackAnywhere()
        updateTabButton()
    }

    private fun closeTab(tab: WebView) {
        val b = _binding ?: return
        val index = tabs.indexOf(tab)
        if (index <= 0) return // tab 0 is the main browser
        val wasCurrent = index == currentTab
        val active = web
        if (wasCurrent) exitFullscreen()
        val opener = tabOpener.remove(tab)
        // Tabs opened from the closed one now return to its opener instead of a destroyed WebView.
        tabOpener.entries.forEach { e -> if (e.value === tab) e.setValue(opener ?: tabs[0]) }
        tabs.removeAt(index)
        tabClients.remove(tab)
        b.webContainer.removeView(tab)
        tab.stopLoading()
        tab.destroy()
        if (!wasCurrent) {
            // A background tab closed (tab limit, or a popup calling window.close()): stay where you are.
            currentTab = tabs.indexOf(active).coerceAtLeast(0)
            updateTabButton()
            return
        }
        val target = opener?.let { tabs.indexOf(it) }?.takeIf { it >= 0 } ?: (index - 1).coerceAtLeast(0)
        currentTab = -1
        switchTo(target)
    }

    private fun showTabs() {
        val labels = tabs.mapIndexed { i, t ->
            val url = t.url
            val title = t.title?.takeIf { it.isNotBlank() }
                ?: if (url.isNullOrBlank() || url == "about:blank") "New tab" else url
            (if (i == currentTab) "● " else "") + "${i + 1}. " + title.take(60)
        }.toTypedArray()
        val builder = AlertDialog.Builder(requireContext())
            .setTitle("Tabs (${tabs.size}/$MAX_TABS)")
            .setItems(labels) { _, i -> switchTo(i) }
            .setPositiveButton("Close", null)
            .setNeutralButton("＋ New tab") { _, _ -> openNewTab() }
        if (tabs.size > 1) {
            builder.setNegativeButton("Close popups") { _, _ ->
                tabs.drop(1).toList().forEach { closeTab(it) }
            }
        }
        builder.show()
    }

    private fun updateTabButton() {
        val b = _binding ?: return
        b.btnTabs.text = tabs.size.coerceAtLeast(1).toString()
    }

    /** A window that a page opened. Many are blank first and are filled by a script; the start page would hide that. */
    private fun isPopup(tab: WebView) = tab in popups
    private val popups = java.util.Collections.newSetFromMap(java.util.WeakHashMap<WebView, Boolean>())

    private fun canGoBackAnywhere() = web.canGoBack() || currentTab > 0

    // ---- fullscreen video ----

    private fun enterFullscreen(view: View?, callback: WebChromeClient.CustomViewCallback?) {
        if (view == null) return
        if (customView != null) { callback?.onCustomViewHidden(); return }
        val activity = activity ?: return
        customView = view
        customViewCallback = callback
        originalOrientation = activity.requestedOrientation
        (activity.window.decorView as FrameLayout).addView(
            view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowInsetsControllerCompat(activity.window, activity.window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    private fun exitFullscreen() {
        val activity = activity
        val view = customView
        val callback = customViewCallback
        customView = null
        customViewCallback = null
        if (activity != null) {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (view != null) {
                (activity.window.decorView as FrameLayout).removeView(view)
                WindowInsetsControllerCompat(activity.window, activity.window.decorView).show(WindowInsetsCompat.Type.systemBars())
                WindowCompat.setDecorFitsSystemWindows(activity.window, false)
                activity.requestedOrientation = originalOrientation
            }
        }
        try { callback?.onCustomViewHidden() } catch (_: Throwable) { }
    }

    /** Returns true when the back press was consumed by the browser. */
    fun handleBack(): Boolean {
        if (_binding == null) return false
        if (customView != null) { exitFullscreen(); return true }
        if (picking) { setPicking(false); return true }
        if (web.canGoBack()) { web.goBack(); return true }
        if (currentTab > 0) { closeTab(web); return true }
        return false
    }

    /** Called from page callbacks that can arrive after the screen is gone, so no requireContext(). */
    private fun toast(msg: String) {
        Toast.makeText(context ?: return, msg, if (msg.length > 60) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
        tabs.forEach { it.onPause() }
    }

    override fun onDestroyView() {
        exitFullscreen()
        pendingUpload?.onReceiveValue(null)
        pendingUpload = null
        tabs.forEach { it.stopLoading(); it.destroy() }
        tabs.clear(); tabClients.clear(); tabOpener.clear()
        shown = null
        workerClient = null
        restoreCacheMode = null
        loadingPage = false
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val M_DEEP = 1
        private const val M_DOM = 2
        private const val M_ADS = 3
        private const val M_PAUSE = 5
        private const val M_RECENT = 6
        private const val M_SNAPSHOT = 7
        private const val M_COPY_URL = 8
        private const val M_COOKIES = 9
        private const val M_CLEAR_LOGS = 10
        private const val M_CLEAR_DATA = 11
        private const val M_FULL_BODIES = 12
        private const val M_PLAY_MEDIA = 13
        private const val M_FIND = 14
        private const val M_FORWARD = 15
        private const val M_SCRIPTS = 16
        private const val M_GRAB_SCRIPTS = 17
        private const val M_PICK = 18
        private const val M_CONSOLE = 19
        private const val M_CHECKLIST = 20
        private const val M_UA = 21
        private const val M_PICKS = 22
        private const val M_SCROLLFIX = 23
        private const val M_FORCE_SCROLL = 24
        private const val M_HOME = 30
        private const val M_NEW_TAB = 31
        private const val M_DESKTOP = 32
        private const val M_SHARE = 33
        private const val M_EXTERNAL = 34
        private const val M_CLEAR_RECENTS = 35
        private const val M_CLOSE_TAB = 36
        private const val STATE_WEB = "web_state"
        private const val STATE_URL = "web_url"
        private const val STATE_TABS = "web_tabs"
        private const val STATE_CURRENT = "web_current"
        private const val MAX_STATE_BYTES = 200_000
        private const val M_RECENT_BASE = 100
        private const val MAX_TABS = 6
        private const val MAX_SCRIPT_FETCH = 40
        private const val MAX_SCRIPT_BYTES = 2_500_000
        private const val MAX_INLINE_SCRIPTS = 20
        private const val MAX_INLINE_CHARS = 1_500_000
        private const val MAX_INLINE_TOTAL_CHARS = 4_000_000

        private const val RETURN_EVENTS = "(function(){try{window.dispatchEvent(new Event('focus'));" +
            "document.dispatchEvent(new Event('visibilitychange'));window.dispatchEvent(new Event('pageshow'));}catch(e){}})()"

        const val MOBILE_UA = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        const val IPHONE_UA = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_1 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Mobile/15E148 Safari/604.1"
        const val TV_UA = "Mozilla/5.0 (Linux; Android 12; BRAVIA 4K VH2 Build/STT1.211025.001.Z4) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }
}
