package com.exzone.pilot.mobile

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebViewDatabase
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.io.ByteArrayInputStream

/** Native connection management around the server's same-origin, scoped mobile workspace. */
class MainActivity : Activity() {
    private lateinit var store: ConnectionStore
    private lateinit var root: LinearLayout
    private lateinit var content: FrameLayout
    private var current: SavedConnection? = null
    private var webView: WebView? = null
    private var browserPanel: LinearLayout? = null
    private var status: TextView? = null
    private var progress: ProgressBar? = null
    private var retry: Button? = null
    private var showingConnections = true
    private var changing = false
    private var generation = 0L
    private val dialogs = mutableMapOf<Dialog, () -> Unit>()
    private var backCallback: OnBackInvokedCallback? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = ConnectionStore(this)
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        @Suppress("DEPRECATION")
        root.setOnApplyWindowInsetsListener { view, insets ->
            view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            insets
        }
        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 33) {
            backCallback = OnBackInvokedCallback { goBack() }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback!!)
        }
        showConnections()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun text(value: String, size: Float = 16f) = TextView(this).apply {
        text = value; textSize = size; setPadding(0, dp(6), 0, dp(6))
    }
    private fun button(label: Int, action: () -> Unit) = Button(this).apply {
        text = getString(label); isAllCaps = false; minHeight = dp(48); setOnClickListener { if (!changing) action() }
    }
    private fun showConnections() {
        cancelDialogs()
        showingConnections = true
        browserPanel?.visibility = View.GONE
        content.findViewWithTag<View>("connections")?.let(content::removeView)
        val body = column().apply { setPadding(dp(24), dp(20), dp(24), dp(32)) }
        val mark = ImageView(this).apply {
            setImageResource(com.exzone.pilot.mobile.R.drawable.brand_icon)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        body.addView(mark, LinearLayout.LayoutParams(dp(64), dp(64)))
        body.addView(text(getString(R.string.app_name), 28f).apply { setTypeface(null, Typeface.BOLD) })
        body.addView(text(getString(R.string.connection_intro), 20f))
        body.addView(text(getString(R.string.connection_help)))
        if (webView != null) body.addView(button(R.string.return_workspace) { showBrowser() })
        val profiles = store.all()
        if (profiles.isNotEmpty()) body.addView(text(getString(R.string.saved_connections), 18f).apply { setTypeface(null, Typeface.BOLD) })
        profiles.forEach { profile ->
            body.addView(text(profile.name, 18f).apply { setTypeface(null, Typeface.BOLD) })
            body.addView(text(profile.address.origin, 14f))
            val row = LinearLayout(this)
            row.addView(button(if (profile.id == current?.id) R.string.return_workspace else R.string.connect) { requestConnection(profile) }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(button(R.string.forget) {
                confirm(R.string.forget, R.string.forget_notice) {
                    if (current?.address == profile.address || store.ownership.canReuse(profile.address)) {
                        clearSession { store.remove(profile.id); showConnections() }
                    } else { store.remove(profile.id); showConnections() }
                }
            })
            body.addView(row)
        }
        val name = EditText(this).apply {
            hint = getString(R.string.connection_name); contentDescription = hint
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            isSingleLine = true; minHeight = dp(52)
        }
        val address = EditText(this).apply {
            hint = getString(R.string.connection_placeholder)
            contentDescription = getString(R.string.connection_address)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true; minHeight = dp(52)
        }
        body.addView(text(getString(R.string.connection_name))); body.addView(name)
        body.addView(text(getString(R.string.connection_address))); body.addView(address)
        body.addView(button(R.string.save_connect) {
            val parsed = ConnectionAddress.parse(address.text.toString())
            when {
                name.text.toString().isBlank() -> { name.error = getString(R.string.invalid_name); name.requestFocus() }
                parsed == null -> { address.error = getString(R.string.invalid_address); address.requestFocus() }
                else -> requestConnection(store.save(name.text.toString(), parsed))
            }
        })
        body.addView(text(getString(R.string.clear_notice), 13f))
        body.addView(text(getString(R.string.preview_build, BuildConfig.VERSION_NAME, BuildConfig.BUILD_REVISION.take(8)), 12f))
        content.addView(ScrollView(this).apply { tag = "connections"; isFillViewport = true; addView(body) }, FrameLayout.LayoutParams(-1, -1))
    }

    private fun requestConnection(profile: SavedConnection) {
        if (current?.address == profile.address && webView != null) { showBrowser(); return }
        if (current != null) confirm(R.string.connect, R.string.clear_notice) { connect(profile) } else connect(profile)
    }

    private fun connect(profile: SavedConnection) {
        if (webView == null && store.ownership.canReuse(profile.address)) {
            disposeBrowser(); current = profile; createBrowser(profile); showBrowser()
            return
        }
        clearSession {
            if (store.ownership.claimEmptyJar(profile.address)) { current = profile; createBrowser(profile); showBrowser() }
            else { showConnections(); Toast.makeText(this, R.string.storage_failed, Toast.LENGTH_LONG).show() }
        }
    }

    private fun showBrowser() {
        if (browserPanel == null) return
        showingConnections = false
        content.findViewWithTag<View>("connections")?.visibility = View.GONE
        browserPanel?.visibility = View.VISIBLE
    }

    private fun clearSession(after: () -> Unit) {
        if (changing) return
        if (!store.ownership.invalidateBeforeClearing()) {
            Toast.makeText(this, R.string.storage_failed, Toast.LENGTH_LONG).show()
            return
        }
        changing = true
        val epoch = ++generation
        cancelDialogs()
        disposeBrowser()
        current = null
        content.removeAllViews()
        content.addView(text(getString(R.string.clearing)).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(-1, -1))
        WebStorage.getInstance().deleteAllData()
        WebViewDatabase.getInstance(this).clearHttpAuthUsernamePassword()
        CookieManager.getInstance().removeAllCookies {
            CookieManager.getInstance().flush()
            if (isFinishing || isDestroyed || epoch != generation) return@removeAllCookies
            changing = false
            content.removeAllViews()
            after()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createBrowser(profile: SavedConnection) {
        val epoch = generation
        val panel = column()
        browserPanel = panel
        val toolbar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), 0, dp(8), 0) }
        toolbar.addView(button(R.string.back) { goBack() }.apply {
            text = "‹"; textSize = 28f; contentDescription = getString(R.string.back); minWidth = 0
        }, LinearLayout.LayoutParams(dp(48), dp(52)))
        val heading = column()
        heading.addView(text(profile.name, 16f).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, 0, 0, 0) })
        heading.addView(text(profile.address.origin, 11f).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, 0, 0, 0) })
        toolbar.addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
        val more = button(R.string.more_actions) {}.apply { text = "⋮"; textSize = 24f; minWidth = 0; contentDescription = getString(R.string.more_actions) }
        more.setOnClickListener {
            if (!changing) PopupMenu(this, more).apply {
                menu.add(0, 1, 0, R.string.connections)
                menu.add(0, 2, 1, R.string.reload)
                menu.add(0, 3, 2, R.string.disconnect)
                setOnMenuItemClickListener { item ->
                    when (item.itemId) {
                        1 -> { cancelDialogs(); showConnections() }
                        2 -> confirm(R.string.reload, R.string.reload_notice) { retryPage() }
                        3 -> confirm(R.string.disconnect, R.string.disconnect_notice) { clearSession { showConnections() } }
                    }; true
                }
                show()
            }
        }
        toolbar.addView(more, LinearLayout.LayoutParams(dp(48), dp(52)))
        panel.addView(toolbar)
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true }
        panel.addView(progress, LinearLayout.LayoutParams(-1, dp(3)))
        status = text(getString(R.string.opening), 13f).apply { setPadding(dp(16), dp(6), dp(16), dp(6)); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        panel.addView(status)
        retry = button(R.string.retry) { retryPage() }.apply { visibility = View.GONE }
        panel.addView(retry)
        val view = WebView(this)
        webView = view
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            mediaPlaybackRequiresUserGesture = true
            safeBrowsingEnabled = true
            builtInZoomControls = true
            displayZoomControls = false
            userAgentString += " EXPilotMobile/${BuildConfig.VERSION_NAME}"
        }
        view.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, false)
        fun active() = webView === view && generation == epoch && !isDestroyed
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean {
                if (!active()) return true
                val url = request.url.toString()
                if (profile.address.allows(url)) return false
                if (request.isForMainFrame && request.hasGesture() && ConnectionAddress.isExternalHttps(url)) openExternal(url)
                else Toast.makeText(this@MainActivity, R.string.blocked_link, Toast.LENGTH_SHORT).show()
                return true
            }
            override fun shouldInterceptRequest(v: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (profile.address.allows(request.url.toString())) return null
                return WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))
            }
            override fun onPageStarted(v: WebView, url: String, favicon: android.graphics.Bitmap?) {
                if (!active()) return
                cancelDialogs()
                if (!profile.address.allows(url)) { v.stopLoading(); failed(R.string.blocked_link); return }
                progress?.visibility = View.VISIBLE
                status?.apply { text = getString(R.string.opening); visibility = View.VISIBLE }
                retry?.visibility = View.GONE
            }
            override fun onPageFinished(v: WebView, url: String) {
                if (!active() || !profile.address.allows(url) || retry?.visibility == View.VISIBLE) return
                progress?.visibility = View.GONE; status?.visibility = View.GONE
                CookieManager.getInstance().flush()
            }
            override fun onReceivedError(v: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (active() && request.isForMainFrame) failed(R.string.connection_failed)
            }
            override fun onReceivedHttpError(v: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (active() && request.isForMainFrame) failed(R.string.connection_failed)
            }
            override fun onReceivedSslError(v: WebView, handler: SslErrorHandler, error: SslError) {
                handler.cancel()
                if (active()) failed(R.string.tls_failed)
            }
            override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (active()) { cancelDialogs(); panel.removeView(v); v.destroy(); webView = null; failed(R.string.process_failed) }
                return true
            }
        }
        view.webChromeClient = object : WebChromeClient() {
            override fun onJsAlert(v: WebView, url: String, message: String, result: JsResult): Boolean {
                if (!active() || !profile.address.allows(url)) result.cancel() else javascriptDialog(v, message, result, false)
                return true
            }
            override fun onJsConfirm(v: WebView, url: String, message: String, result: JsResult): Boolean {
                if (!active() || !profile.address.allows(url)) result.cancel() else javascriptDialog(v, message, result, true)
                return true
            }
            override fun onPermissionRequest(request: PermissionRequest) { request.deny() }
        }
        view.setDownloadListener { url, _, _, _, _ -> if (active() && profile.address.allows(url)) openExternal(url) }
        panel.addView(view, LinearLayout.LayoutParams(-1, 0, 1f))
        content.addView(panel, FrameLayout.LayoutParams(-1, -1))
        val webViewMajor = WebView.getCurrentWebViewPackage()?.versionName?.substringBefore('.')?.toIntOrNull()
        if (webViewMajor != null && webViewMajor < 111) { failed(R.string.webview_update); return }
        view.loadUrl(profile.address.entryUrl)
    }

    private fun failed(message: Int) {
        progress?.visibility = View.GONE
        status?.apply { text = getString(message); visibility = View.VISIBLE }
        retry?.visibility = View.VISIBLE
    }

    private fun retryPage() {
        val profile = current ?: return
        cancelDialogs()
        val major = WebView.getCurrentWebViewPackage()?.versionName?.substringBefore('.')?.toIntOrNull()
        if (major != null && major < 111) { failed(R.string.webview_update); return }
        if (webView != null) webView?.loadUrl(profile.address.entryUrl)
        else { disposeBrowser(); createBrowser(profile); showBrowser() }
    }

    private fun javascriptDialog(view: WebView, message: String, result: JsResult, decision: Boolean) {
        var resolved = false
        lateinit var dialog: AlertDialog
        fun resolve(accepted: Boolean) {
            if (resolved) return
            resolved = true
            dialogs.remove(dialog)
            if (accepted && webView === view) result.confirm() else result.cancel()
        }
        val builder = AlertDialog.Builder(this).setTitle(R.string.app_name).setMessage(message)
            .setPositiveButton(R.string.confirm) { _, _ -> resolve(true) }
            .setOnCancelListener { resolve(false) }
        if (decision) builder.setNegativeButton(R.string.cancel) { _, _ -> resolve(false) }
        dialog = builder.create()
        dialog.setOnDismissListener { resolve(false) }
        dialogs[dialog] = { resolve(false) }
        dialog.show()
    }

    private fun openExternal(value: String) {
        if (!ConnectionAddress.isExternalHttps(value)) return
        val dialog = AlertDialog.Builder(this).setTitle(R.string.external_link)
            .setMessage(getString(R.string.external_notice) + "\n\n" + value)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.open_browser) { _, _ ->
                try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(value)).addCategory(Intent.CATEGORY_BROWSABLE)) }
                catch (_: android.content.ActivityNotFoundException) { Toast.makeText(this, R.string.blocked_link, Toast.LENGTH_SHORT).show() }
            }.create()
        dialog.setOnDismissListener { dialogs.remove(dialog) }
        dialogs[dialog] = {}
        dialog.show()
    }

    private fun confirm(title: Int, message: Int, action: () -> Unit) {
        val dialog = AlertDialog.Builder(this).setTitle(title).setMessage(message)
            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.confirm) { _, _ -> action() }.create()
        dialog.setOnDismissListener { dialogs.remove(dialog) }
        dialogs[dialog] = {}
        dialog.show()
    }

    private fun cancelDialogs() {
        dialogs.toMap().forEach { (dialog, cancel) -> cancel(); dialog.dismiss() }
        dialogs.clear()
    }

    private fun disposeBrowser() {
        webView?.let { view -> view.stopLoading(); (view.parent as? ViewGroup)?.removeView(view); view.removeAllViews(); view.destroy() }
        browserPanel?.let(content::removeView)
        webView = null; browserPanel = null; status = null; progress = null; retry = null
    }

    private fun goBack() {
        if (changing) return
        cancelDialogs()
        if (!showingConnections && webView?.canGoBack() == true) webView?.goBack()
        else if (!showingConnections) showConnections()
        else if (webView != null) showBrowser()
        else finish()
    }

    @Deprecated("Pre-Android 13 fallback")
    override fun onBackPressed() = goBack()

    override fun onPause() { cancelDialogs(); webView?.onPause(); CookieManager.getInstance().flush(); super.onPause() }
    override fun onResume() { super.onResume(); webView?.onResume() }
    override fun onDestroy() {
        ++generation
        if (Build.VERSION.SDK_INT >= 33) backCallback?.let(onBackInvokedDispatcher::unregisterOnBackInvokedCallback)
        cancelDialogs(); disposeBrowser(); super.onDestroy()
    }
}
