package com.emogoth.android.phone.mimi.activity

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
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
import com.emogoth.android.phone.mimi.util.MimiUtil
import com.emogoth.android.phone.mimi.util.SystemBarInsets
import com.emogoth.android.phone.mimi.view.MimiWebView

/**
 * A page of an added site, in the app. Used to pass the site's browser check, and as a way to post
 * when the app can't show what the site asks for. The page gets no access to the app: the only
 * thing that comes back is the cookies the site itself set.
 */
class SiteWindowActivity : AppCompatActivity() {
    private var webView: WebView? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private val siteId by lazy { intent.getStringExtra(EXTRA_SITE).orEmpty() }
    private val isCheck by lazy { intent.getBooleanExtra(EXTRA_IS_CHECK, false) }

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
                .setText(if (isCheck) R.string.site_check_instructions else R.string.site_page_instructions)

        onBackPressedDispatcher.addCallback(this, goBackInPage)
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
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = !isWebAddress(request.url)

            override fun onPageFinished(view: WebView, url: String?) {
                goBackInPage.isEnabled = view.canGoBack()
                if (isCheck) finishIfPassed(view)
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

    /** The page behind a check is data, not a web page, so seeing it means the check is over. */
    private fun finishIfPassed(view: WebView) {
        view.evaluateJavascript("document.contentType") { type ->
            val passed = type != null && !type.contains("html") && type != "null"
            if (passed && !isFinishing) done()
        }
    }

    private fun done() {
        CookieManager.getInstance().flush()
        SiteChecks.passed(siteId)
        setResult(Activity.RESULT_OK)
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
    }

    override fun onResume() {
        super.onResume()
        webView?.onResume()
    }

    override fun onPause() {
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
    }
}
