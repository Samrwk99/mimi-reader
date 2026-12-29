package com.emogoth.android.phone.mimi.util

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JsResult
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.emogoth.android.phone.mimi.app.MimiApplication
import com.emogoth.android.phone.mimi.fourchan.PostingProtocol
import com.emogoth.android.phone.mimi.site.engine.PostRefusedException
import com.emogoth.android.phone.mimi.site.engine.PostUnconfirmedException
import com.emogoth.android.phone.mimi.site.engine.SitePageNeededException
import com.emogoth.android.phone.mimi.site.engine.WANTS_OWN_PAGE
import com.emogoth.android.phone.mimi.view.MimiWebView
import java.io.IOException
import java.util.concurrent.CountDownLatch

/**
 * Sends a post with the site's own form, on a page that lies behind the app's own [screen]. The
 * site's scripts run there as they always do. As soon as the site asks for something only the user
 * can answer, it stops before anything is sent.
 */
class QuietPost(private val form: SiteForm, private val url: String, private val screen: ViewGroup? = null) {
    private val main = Handler(Looper.getMainLooper())
    private val finished = CountDownLatch(1)
    private var view: WebView? = null
    private var sent = false
    private var started = 0L
    private var notice: String? = null
    private var noticeLooks = 0

    @Volatile
    private var receipt: PostingProtocol.Receipt? = null

    @Volatile
    private var problem: IOException? = null

    /** Waits for the site's answer, so it is never called on the main thread. */
    fun send(): PostingProtocol.Receipt {
        main.post {
            try {
                load()
            } catch (e: RuntimeException) {
                // The phone's WebView can be missing or in the middle of an update.
                end(SitePageNeededException(ownFormOnly = false))
            }
        }
        try {
            finished.await()
        } catch (e: InterruptedException) {
            main.post { end(PostUnconfirmedException()) }
            throw java.io.InterruptedIOException("Stopped")
        }
        return receipt ?: throw problem ?: PostUnconfirmedException()
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun load() {
        val page = MimiWebView(MimiApplication.instance)
        view = page
        started = System.currentTimeMillis()
        page.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            useWideViewPort = true
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(page, true)
        page.isFocusable = false
        page.isFocusableInTouchMode = false
        page.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        page.setOnTouchListener { _, _ -> true }
        if (screen != null && screen.isAttachedToWindow) {
            // Pages that aren't part of a window don't draw, and scripts that wait for that never finish.
            page.alpha = BARELY_THERE
            screen.addView(page, 0, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        } else {
            // Without a size, everything on the page would count as not shown.
            page.measure(View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY))
            page.layout(0, 0, WIDTH, HEIGHT)
        }
        page.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? = form.answer(request)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = !form.belongsOn(request.url)

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (request.isForMainFrame && HiddenPage.isCheck(response.responseHeaders)) end(stopped())
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) end(if (sent) PostUnconfirmedException() else IOException(error.description?.toString()))
            }

            override fun onPageFinished(view: WebView, url: String?) {
                if (url != null && form.belongsOn(Uri.parse(url))) view.evaluateJavascript(form.script(view.context), null)
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                end(stopped())
                return true
            }
        }
        page.webChromeClient = object : WebChromeClient() {
            // Sites tell what went wrong this way, and a page that isn't shown can't open windows.
            override fun onJsAlert(view: WebView, url: String?, message: String?, result: JsResult): Boolean = note(message, result)

            override fun onJsConfirm(view: WebView, url: String?, message: String?, result: JsResult): Boolean = note(message, result)
        }
        page.loadUrl(url)
        main.postDelayed(::look, LOOK_MILLIS)
    }

    private fun note(message: String?, result: JsResult): Boolean {
        result.cancel()
        notice = message?.take(MAX_NOTICE)
        return true
    }

    private fun stopped() = if (sent) PostUnconfirmedException() else SitePageNeededException(ownFormOnly = false)

    private fun look() {
        val page = view ?: return
        page.evaluateJavascript(SiteForm.STATE) { answer ->
            if (view != null) react(page, SiteForm.state(answer))
        }
        main.postDelayed(::look, LOOK_MILLIS)
    }

    private fun react(page: WebView, state: SiteForm.State) {
        val waited = System.currentTimeMillis() - started
        when {
            state.posted != null -> end(null, PostingProtocol.Receipt(state.posted.thread, state.posted.post))
            !sent && state.ready == "send" -> {
                sent = true
                started = System.currentTimeMillis()
                notice = null
                page.evaluateJavascript("window.mimiSend()", null)
            }
            !sent && (state.ready == "user" || waited > READY_MILLIS) -> end(SitePageNeededException(ownFormOnly = false))
            !sent -> Unit
            state.refused != null -> end(refusal(state.refused))
            state.unclear != null -> end(PostUnconfirmedException(state.unclear))
            // The page may still say more than what it popped up.
            notice != null && ++noticeLooks > NOTICE_LOOKS -> end(refusal(notice.orEmpty()))
            waited > ANSWER_MILLIS -> end(PostUnconfirmedException())
        }
    }

    private fun refusal(message: String): IOException = when {
        WANTS_OWN_PAGE.containsMatchIn(message) -> SitePageNeededException(ownFormOnly = true)
        WANTS_CHECK.containsMatchIn(message) -> SitePageNeededException(ownFormOnly = false)
        else -> PostRefusedException(message.ifBlank { "The site refused the post" })
    }

    private fun end(error: IOException?, result: PostingProtocol.Receipt? = null) {
        // It was sent and turned down, which it would be again.
        if (sent && error is SitePageNeededException) turnedDown[form.siteId] = error.ownFormOnly
        val page = view
        view = null
        if (finished.count > 0) {
            problem = error
            receipt = result
            finished.countDown()
        }
        if (page != null) {
            CookieManager.getInstance().flush()
            // Not from inside one of the page's own calls.
            main.post {
                page.stopLoading()
                (page.parent as? ViewGroup)?.removeView(page)
                page.destroy()
            }
        }
    }

    companion object {
        private const val BARELY_THERE = 0.01f
        private const val WIDTH = 1080
        private const val HEIGHT = 1920
        private const val LOOK_MILLIS = 400L
        private const val READY_MILLIS = 30_000L
        // Enough for a large file on a slow connection.
        private const val ANSWER_MILLIS = 180_000L
        private const val NOTICE_LOOKS = 4
        private const val MAX_NOTICE = 300
        private val WANTS_CHECK = Regex("captcha|verification|like a bot|are you human", RegexOption.IGNORE_CASE)

        private val turnedDown = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

        /** Since the app started, this site only took posts that the user sent from the page. */
        @JvmStatic
        fun wasTurnedDown(siteId: String): Boolean = turnedDown.containsKey(siteId)

        /** This site also checks that a person used its form. */
        @JvmStatic
        fun takesOwnFormOnly(siteId: String): Boolean = turnedDown[siteId] == true
    }
}
