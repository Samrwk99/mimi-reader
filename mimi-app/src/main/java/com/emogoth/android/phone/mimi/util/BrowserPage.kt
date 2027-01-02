package com.emogoth.android.phone.mimi.util

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.emogoth.android.phone.mimi.app.MimiApplication
import com.emogoth.android.phone.mimi.site.engine.SiteHttp
import com.emogoth.android.phone.mimi.view.MimiWebView
import com.google.gson.JsonParser
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** An open page of a site that scripts can run on. */
interface BrowserPage {
    val isOpen: Boolean

    /** Waits for the result, as JSON. Never called on the main thread. */
    fun run(script: String): String

    fun close()
}

/**
 * A page of a site in the app's own browser that is never shown. It counts as the same visitor as
 * the page where the user passed the site's check, but doesn't try to pass one itself.
 */
class HiddenPage private constructor(private val origin: String) : BrowserPage {
    private enum class State { LOADING, READY, REFUSED }

    private val main = Handler(Looper.getMainLooper())
    private val decided = CountDownLatch(1)
    private var view: WebView? = null

    // The smallest page every site can answer with something, or else the front page.
    private val pages = arrayListOf("$origin/robots.txt", "$origin/")
    private val givenUp = HashSet<String>()
    private var current = ""

    @Volatile
    private var state = State.LOADING

    override val isOpen get() = state == State.READY

    @SuppressLint("SetJavaScriptEnabled")
    private fun load() {
        val page = MimiWebView(MimiApplication.instance)
        view = page
        page.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            blockNetworkImage = true
        }
        page.webViewClient = object : WebViewClient() {
            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (!request.isForMainFrame) return
                if (isCheck(response.responseHeaders) || response.statusCode in TURNED_AWAY) tryNext()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) tryNext()
            }

            override fun onPageFinished(view: WebView, url: String?) {
                // Finishing also gets reported for a page that was already given up on.
                if (url == null || url in givenUp || url.startsWith("about:")) return
                view.evaluateJavascript(WHERE) {
                    val (at, page) = whereAndWhat(it)
                    if (at == origin && !SiteHttp.looksLikeCheck(200, page)) decide(State.READY) else tryNext()
                }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                close()
                return true
            }
        }
        loadNext(page)
    }

    private fun loadNext(page: WebView) {
        current = pages.removeAt(0)
        page.loadUrl(current)
    }

    private fun tryNext() {
        val page = view
        if (page == null || state != State.LOADING) return
        givenUp.add(current)
        if (pages.isEmpty()) decide(State.REFUSED) else loadNext(page)
    }

    private fun decide(result: State) {
        if (state != State.LOADING) return
        state = result
        decided.countDown()
        // Left alone, a check could go on in here where nobody sees it.
        if (result == State.REFUSED) close()
    }

    override fun run(script: String): String {
        val result = AtomicReference<String?>()
        val done = CountDownLatch(1)
        main.post {
            val page = view
            if (page == null) done.countDown() else page.evaluateJavascript(script) {
                result.set(it)
                done.countDown()
            }
        }
        waitFor(done, SCRIPT_SECONDS)
        return result.get() ?: throw IOException("The browser page is gone")
    }

    override fun close() {
        state = State.REFUSED
        decided.countDown()
        main.post {
            val page = view ?: return@post
            view = null
            page.stopLoading()
            page.destroy()
        }
    }

    companion object {
        private const val LOAD_SECONDS = 25L
        private const val SCRIPT_SECONDS = 15L
        private val TURNED_AWAY = listOf(403, 429, 503)

        // Many checks look like any other page to the browser, so the page itself has to tell.
        private const val WHERE = "[location.origin + (window._cf_chl_opt ? ' check' : ''), " +
                "/html/.test(document.contentType) ? document.documentElement.outerHTML.slice(0, 65536) : '']"

        private fun whereAndWhat(answer: String?): Pair<String, String> = try {
            val parts = JsonParser.parseString(answer.orEmpty()).asJsonArray
            parts[0].asString to parts[1].asString
        } catch (e: RuntimeException) {
            "" to ""
        }

        fun isCheck(headers: Map<String, String>?): Boolean =
                headers?.any { it.key.equals("cf-mitigated", true) && it.value.equals("challenge", true) } == true

        /** Null when the site wants its check passed, or can't be reached. */
        fun open(origin: String): BrowserPage? {
            val page = HiddenPage(origin)
            page.main.post {
                try {
                    page.load()
                } catch (e: RuntimeException) {
                    // The phone's WebView can be missing or in the middle of an update.
                    page.decide(State.REFUSED)
                }
            }
            try {
                waitFor(page.decided, LOAD_SECONDS)
            } catch (e: IOException) {
                page.close()
                throw e
            }
            if (page.isOpen) return page
            page.close()
            return null
        }

        private fun waitFor(latch: CountDownLatch, seconds: Long) {
            try {
                latch.await(seconds, TimeUnit.SECONDS)
            } catch (e: InterruptedException) {
                throw java.io.InterruptedIOException("Stopped")
            }
        }
    }
}
