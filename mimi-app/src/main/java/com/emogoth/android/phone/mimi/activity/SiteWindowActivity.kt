package com.emogoth.android.phone.mimi.activity

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Menu
import android.view.MenuItem
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import com.emogoth.android.phone.mimi.R
import com.emogoth.android.phone.mimi.site.BoardName
import com.emogoth.android.phone.mimi.site.SiteChecks
import com.emogoth.android.phone.mimi.site.engine.Draft
import com.emogoth.android.phone.mimi.util.HiddenPage
import com.emogoth.android.phone.mimi.util.MimiUtil
import com.emogoth.android.phone.mimi.util.SiteForm
import com.emogoth.android.phone.mimi.util.SystemBarInsets
import com.emogoth.android.phone.mimi.view.MimiWebView

/**
 * A page of a site, in the app. Used to pass the site's browser check, and as a way to post
 * when the app can't show what the site asks for. The page gets no access to the app: the only
 * thing that comes back is the cookies the site itself set.
 */
class SiteWindowActivity : AppCompatActivity() {
    private var webView: WebView? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var sawCloudflare = false
    private var tried = false
    private val siteId by lazy { intent.getStringExtra(EXTRA_SITE).orEmpty() }
    private val isCheck by lazy { intent.getBooleanExtra(EXTRA_IS_CHECK, false) }
    private val form by lazy { intent.getBundleExtra(EXTRA_FORM)?.let { SiteForm.fromBundle(it, siteId) } }
    private val handler = Handler(Looper.getMainLooper())
    private val lookForPost = Runnable { finishIfPosted() }

    private val filePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        fileCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data))
        fileCallback = null
    }

    private val goBackInPage = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            webView?.goBack()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(MimiUtil.getInstance().themeResourceId)
        super.onCreate(savedInstanceState)
        val light = MimiUtil.getInstance().theme == MimiUtil.THEME_LIGHT
        SystemBarInsets.enable(this, light)
        setContentView(R.layout.activity_site_window)
        SystemBarInsets.apply(this, light)

        val toolbar = findViewById<Toolbar>(R.id.mimi_toolbar)
        setSupportActionBar(toolbar)
        title = siteId
        toolbar.setNavigationIcon(R.drawable.ic_nav_arrow_back)
        toolbar.setNavigationOnClickListener { finish() }
        findViewById<TextView>(R.id.site_window_message)
                .setText(when {
                    isCheck -> R.string.site_check_instructions
                    form != null -> R.string.site_form_instructions
                    else -> R.string.site_page_instructions
                })

        onBackPressedDispatcher.addCallback(this, goBackInPage)
        tried = savedInstanceState?.getBoolean(EXTRA_TRIED) ?: false
        if (tried) setResult(Activity.RESULT_CANCELED, Intent().putExtra(EXTRA_TRIED, true))
        val address = intent.getStringExtra(EXTRA_URL)
        if (address == null || !isWebAddress(Uri.parse(address))) {
            finish()
            return
        }
        try {
            webView = createWebView().also {
                findViewById<FrameLayout>(R.id.site_window_page).addView(it)
                if (savedInstanceState == null || it.restoreState(savedInstanceState) == null) it.loadUrl(address)
            }
        } catch (e: RuntimeException) {
            // The phone's WebView can be missing or in the middle of an update.
            findViewById<TextView>(R.id.site_window_message).setText(R.string.site_window_unavailable)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(): WebView {
        val view = MimiWebView(this)
        view.settings.apply {
            // Browser checks are scripts, so they can't work without it.
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = true
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            // A saved copy of the page would look like a passed check, while the site still waits for it.
            if (isCheck) cacheMode = WebSettings.LOAD_NO_CACHE
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
        view.webViewClient = object : WebViewClient() {
            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (request.isForMainFrame && HiddenPage.isCheck(response.responseHeaders)) sawCloudflare = true
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? = form?.answer(request)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = !isWebAddress(request.url)

            override fun onPageFinished(view: WebView, url: String?) {
                goBackInPage.isEnabled = view.canGoBack()
                if (isCheck) finishIfPassed(view)
                val form = form
                if (form != null && url != null && form.belongsOn(Uri.parse(url))) {
                    view.evaluateJavascript(form.script(this@SiteWindowActivity), null)
                }
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                goBackInPage.isEnabled = view.canGoBack()
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                // Without this the whole app would close with the page.
                finish()
                return true
            }
        }
        view.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                return try {
                    filePicker.launch(params.createIntent())
                    true
                } catch (e: ActivityNotFoundException) {
                    fileCallback = null
                    false
                }
            }
        }
        return view
    }

    /**
     * The page behind a check is usually data, not a web page, so seeing it means the check is over.
     * A page full of links is the site itself. Cloudflare marks its own pages, so after one of those
     * any other page will do.
     */
    private fun finishIfPassed(view: WebView) {
        view.evaluateJavascript(PAGE_KIND) { answer ->
            val kind = answer.orEmpty().trim('"')
            val passed = kind == "data" || kind == "site" || kind == "page" && sawCloudflare
            if (passed && !isFinishing) done()
        }
    }

    /** The page notes when the site says the post went through. */
    private fun finishIfPosted() {
        val view = webView ?: return
        view.evaluateJavascript(SiteForm.STATE) { answer ->
            if (isFinishing || isDestroyed) return@evaluateJavascript
            val state = SiteForm.state(answer)
            if (state.noFiles) findViewById<TextView>(R.id.site_window_message).setText(R.string.site_form_no_files)
            if (state.tried != null && state.tried != tried) {
                tried = state.tried
                // However the page is closed, the reply form has to know that this may have been posted.
                setResult(Activity.RESULT_CANCELED, Intent().putExtra(EXTRA_TRIED, tried))
            }
            val posted = state.posted ?: return@evaluateJavascript
            CookieManager.getInstance().flush()
            SiteChecks.passed(siteId)
            setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_THREAD, posted.thread).putExtra(EXTRA_POST, posted.post))
            finish()
        }
        handler.postDelayed(lookForPost, LOOK_MILLIS)
    }

    private fun done() {
        CookieManager.getInstance().flush()
        SiteChecks.passed(siteId)
        setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_TRIED, tried))
        finish()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(Menu.NONE, MENU_DONE, Menu.NONE, R.string.done).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        menu.add(Menu.NONE, MENU_RELOAD, Menu.NONE, R.string.refresh).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            MENU_DONE -> done()
            MENU_RELOAD -> webView?.reload()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView?.saveState(outState)
        outState.putBoolean(EXTRA_TRIED, tried)
    }

    override fun onResume() {
        super.onResume()
        webView?.onResume()
        if (form != null) handler.postDelayed(lookForPost, LOOK_MILLIS)
    }

    override fun onPause() {
        handler.removeCallbacks(lookForPost)
        webView?.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        fileCallback?.onReceiveValue(null)
        fileCallback = null
        webView?.let {
            (it.parent as? FrameLayout)?.removeView(it)
            it.destroy()
        }
        webView = null
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_SITE = "site_window_site"
        private const val EXTRA_URL = "site_window_url"
        private const val EXTRA_IS_CHECK = "site_window_is_check"
        private const val EXTRA_FORM = "site_window_form"
        private const val LOOK_MILLIS = 700L

        /** With the result, when the form was sent from the site's page. */
        const val EXTRA_THREAD = "site_window_thread"
        const val EXTRA_POST = "site_window_post"

        /** With the result, when the form was sent but the site didn't say what became of it. */
        const val EXTRA_TRIED = "site_window_tried"
        private const val PAGE_KIND = "!document.contentType ? '' : document.contentType.indexOf('html') < 0 ? 'data' : " +
                "window._cf_chl_opt || /just a moment/i.test(document.title) || !document.body ? 'check' : " +
                "document.links.length >= 8 ? 'site' : 'page'"
        private const val MENU_DONE = 1
        private const val MENU_RELOAD = 2

        private fun isWebAddress(uri: Uri): Boolean = uri.scheme.equals("https", true) || uri.scheme.equals("http", true)

        /** Opens the browser check a board's site is waiting for. False when it isn't waiting. */
        @JvmStatic
        fun openCheck(context: Context, boardName: String?): Boolean {
            val page = SiteChecks.pageFor(boardName) ?: return false
            context.startActivity(intent(context, BoardName.siteId(boardName)!!, page, true))
            return true
        }

        /** [isCheck] is for a browser check, where the window closes by itself once it is passed. */
        @JvmStatic
        fun intent(context: Context, siteId: String, url: String, isCheck: Boolean): Intent =
                Intent(context, SiteWindowActivity::class.java)
                        .putExtra(EXTRA_SITE, siteId)
                        .putExtra(EXTRA_URL, url)
                        .putExtra(EXTRA_IS_CHECK, isCheck)

        /** The site's own reply form, with [draft] filled in. */
        @JvmStatic
        fun formIntent(context: Context, siteId: String, url: String, draft: Draft): Intent =
                intent(context, siteId, url, false).putExtra(EXTRA_FORM, SiteForm.toBundle(draft))
    }
}
