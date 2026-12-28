package com.duru.player

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.ByteArrayInputStream

class MainActivity : ComponentActivity() {
    private lateinit var root: FrameLayout
    private lateinit var web: WebView
    private lateinit var errorView: View
    private lateinit var retryButton: Button

    private val isTv by lazy { packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) }

    private var searchDialog: AlertDialog? = null
    private var fullscreenView: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null

    private val adFilter by lazy {
        assets.open("adfilter.js").bufferedReader().use { it.readText() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        root = FrameLayout(this).apply { setBackgroundColor(getColor(R.color.background)) }
        web = createWebView()
        errorView = createErrorView()
        root.addView(web, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(errorView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setContentView(root)

        // Keep the page clear of the system bars and keyboard, except in fullscreen video.
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime()
            )
            if (fullscreenView == null) {
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            } else {
                view.setPadding(0, 0, 0, 0)
            }
            WindowInsetsCompat.CONSUMED
        }

        onBackPressedDispatcher.addCallback(this) {
            when {
                fullscreenView != null -> exitFullscreen()
                // The TV interface handles Back itself, including its own exit prompt.
                isTv && errorView.isVisible -> finish()
                isTv -> pressInPage("back")
                web.canGoBack() -> web.goBack()
                else -> finish()
            }
        }

        if (savedInstanceState == null || web.restoreState(savedInstanceState) == null) {
            web.loadUrl(pageFrom(intent) ?: if (isTv) UrlRules.TV_HOME else UrlRules.HOME)
        }
        web.requestFocus()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        pageFrom(intent)?.let {
            exitFullscreen()
            web.loadUrl(it)
        }
    }

    override fun onResume() {
        super.onResume()
        web.onResume()
    }

    override fun onPause() {
        web.onPause()
        CookieManager.getInstance().flush()
        super.onPause()
    }

    override fun onStop() {
        web.evaluateJavascript("document.querySelectorAll('video').forEach(v => v.pause())", null)
        super.onStop()
    }

    /** Remote control buttons. Arrows and OK reach the page through WebView on their own. */
    @SuppressLint("RestrictedApi") // Lint false positive: this is a public Activity method.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!isTv) return super.dispatchKeyEvent(event)
        val name = when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> "toggle"
            KeyEvent.KEYCODE_MEDIA_PLAY -> "play"
            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> "pause"
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> "forward"
            KeyEvent.KEYCODE_MEDIA_REWIND -> "rewind"
            KeyEvent.KEYCODE_SEARCH -> "search"
            else -> return super.dispatchKeyEvent(event)
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (name == "search") showSearch() else pressInPage(name)
        }
        return true
    }

    /** Holding Back always leaves the app, even if the page has stopped responding. */
    override fun onKeyLongPress(keyCode: Int, event: KeyEvent): Boolean {
        if (isTv && keyCode == KeyEvent.KEYCODE_BACK) {
            finish()
            return true
        }
        return super.onKeyLongPress(keyCode, event)
    }

    /** Called by adfilter.js. Any frame can reach these, so they only do harmless things. */
    private inner class PageBridge {
        @JavascriptInterface
        fun exit() = runOnUiThread { if (isTv) finish() }

        @JavascriptInterface
        fun search() = runOnUiThread { if (isTv) showSearch() }

        @JavascriptInterface
        fun keyboard() = runOnUiThread { showKeyboard(web) }
    }

    private fun showKeyboard(view: View) {
        view.requestFocus()
        getSystemService(InputMethodManager::class.java).showSoftInput(view, 0)
    }

    /** TV search field that uses the Android keyboard (Turkish letters, voice typing). */
    private fun showSearch() {
        if (searchDialog?.isShowing == true || isFinishing) return
        val field = EditText(this).apply {
            setHint(R.string.search_hint)
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
        }
        val submit = {
            val query = field.text.toString()
            if (query.isNotBlank()) web.loadUrl(UrlRules.tvSearchFor(query))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.search)
            .setView(field)
            .setPositiveButton(R.string.search) { _, _ -> submit() }
            .setOnDismissListener { web.requestFocus() }
            .create()
        field.setOnEditorActionListener { _, _, event ->
            // A hardware Enter arrives as key down and key up; act once.
            if (event == null || event.action == KeyEvent.ACTION_DOWN) {
                submit()
                dialog.dismiss()
            }
            true
        }
        field.setOnClickListener { showKeyboard(field) }
        dialog.window?.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        )
        searchDialog = dialog
        dialog.show()
        // Some TV keyboards ignore the window flag, so ask again once the field is on screen.
        field.requestFocus()
        field.postDelayed({ if (dialog.isShowing) showKeyboard(field) }, 200)
    }

    private fun pressInPage(name: String) =
        web.evaluateJavascript("window.__duruKey && __duruKey('$name')", null)

    private fun showError(show: Boolean) {
        if (errorView.isVisible == show) return
        errorView.isVisible = show
        if (show) retryButton.requestFocus() else web.requestFocus()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    override fun onDestroy() {
        searchDialog?.dismiss()
        root.removeView(web)
        web.destroy()
        super.onDestroy()
    }

    private fun pageFrom(intent: Intent): String? {
        val text = when (intent.action) {
            Intent.ACTION_VIEW -> intent.dataString
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            else -> null
        }
        return if (isTv) UrlRules.tvPageFor(text) else UrlRules.pageFor(text)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView() = WebView(this).apply {
        setBackgroundColor(getColor(R.color.background))
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        if (isTv) {
            settings.userAgentString = UrlRules.TV_USER_AGENT
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.mediaPlaybackRequiresUserGesture = false
        }

        addJavascriptInterface(PageBridge(), "DuruApp")
        val atDocumentStart = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        if (atDocumentStart) {
            WebViewCompat.addDocumentStartJavaScript(
                this, adFilter, setOf("https://youtube.com", "https://*.youtube.com")
            )
        }
        webViewClient = PageClient(injectManually = !atDocumentStart)
        webChromeClient = FullscreenClient()
    }

    private fun createErrorView(): View {
        val gap = (16 * resources.displayMetrics.density).toInt()
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isVisible = false
            isClickable = true
            setBackgroundColor(getColor(R.color.background))
            addView(TextView(context).apply {
                setText(R.string.load_error)
                setTextColor(getColor(R.color.on_background))
                textSize = 16f
                gravity = Gravity.CENTER
                setPadding(gap, gap, gap, gap)
            })
            retryButton = Button(context).apply {
                setText(R.string.retry)
                setOnClickListener { web.reload() }
            }
            addView(retryButton, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
    }

    private fun openOutside(uri: Uri) {
        // Only plain web links leave the app; intent:// and similar are ignored.
        if (uri.scheme != "https" && uri.scheme != "http") return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: ActivityNotFoundException) {
            // No browser installed.
        }
    }

    private inner class PageClient(private val injectManually: Boolean) : WebViewClient() {
        private var failed = false

        override fun shouldInterceptRequest(
            view: WebView, request: WebResourceRequest
        ): WebResourceResponse? =
            if (UrlRules.isAd(request.url.host, request.url.path)) {
                WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
            } else {
                null
            }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (!request.isForMainFrame) return false
            if (UrlRules.opensInApp(request.url.scheme, request.url.host)) return false
            openOutside(request.url)
            return true
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            failed = false
            val host = Uri.parse(url).host.orEmpty()
            if (injectManually && (host == "youtube.com" || host.endsWith(".youtube.com"))) {
                view.evaluateJavascript(adFilter, null)
            }
        }

        override fun onReceivedError(
            view: WebView, request: WebResourceRequest, error: WebResourceError
        ) {
            if (request.isForMainFrame) {
                failed = true
                showError(true)
            }
        }

        override fun onPageFinished(view: WebView, url: String) {
            showError(failed)
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            // Android killed the page (usually low memory): start over instead of crashing.
            exitFullscreen()
            recreate()
            return true
        }
    }

    private inner class FullscreenClient : WebChromeClient() {
        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            if (fullscreenView != null) {
                callback.onCustomViewHidden()
                return
            }
            fullscreenView = view
            fullscreenCallback = callback
            view.setBackgroundColor(Color.BLACK)
            root.addView(view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            web.isVisible = false
            setFullscreen(true)
        }

        override fun onHideCustomView() = exitFullscreen()
    }

    private fun exitFullscreen() {
        val view = fullscreenView ?: return
        val callback = fullscreenCallback
        fullscreenView = null
        fullscreenCallback = null
        root.removeView(view)
        web.isVisible = true
        setFullscreen(false)
        callback?.onCustomViewHidden()
    }

    private fun setFullscreen(on: Boolean) {
        val bars = WindowCompat.getInsetsController(window, root)
        if (on) {
            bars.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars.hide(WindowInsetsCompat.Type.systemBars())
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            bars.show(WindowInsetsCompat.Type.systemBars())
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        ViewCompat.requestApplyInsets(root)
    }
}
