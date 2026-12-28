package com.emogoth.android.phone.mimi.util

import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebSettings
import com.emogoth.android.phone.mimi.app.MimiApplication
import com.emogoth.android.phone.mimi.site.Sites
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Lets requests to added sites share cookies with the app's browser window. Once the user passes a
 * site's check there, boards, pictures and posting all count as the same visitor. 4chan and every
 * other address keep using [usual].
 */
class WebCookies(private val usual: CookieJar) : CookieJar {
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (Sites.webAddressFor(url.host) == null) return usual.loadForRequest(url)
        val stored = manager()?.getCookie(url.toString()) ?: return emptyList()
        return stored.split(';').mapNotNull { Cookie.parse(url, it.trim()) }
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (Sites.webAddressFor(url.host) == null) {
            usual.saveFromResponse(url, cookies)
            return
        }
        val manager = manager() ?: return
        // Cloudflare's own cookies say how it judged this connection, which isn't the browser's.
        cookies.filterNot { CLOUDFLARE.containsMatchIn(it.name) }.forEach { manager.setCookie(url.toString(), it.toString()) }
    }

    private companion object {
        val CLOUDFLARE = Regex("^_{0,2}cf")
    }

    private fun manager(): CookieManager? = try {
        CookieManager.getInstance()
    } catch (e: RuntimeException) {
        // The phone's WebView can be missing or in the middle of an update.
        Log.w("WebCookies", "No browser cookies", e)
        null
    }
}

/**
 * Asks added sites with the same browser name as the app's own window, because a passed check only
 * counts for the browser that passed it.
 */
class WebIdentity : Interceptor {
    private val userAgent: String? by lazy {
        try {
            WebSettings.getDefaultUserAgent(MimiApplication.instance)
        } catch (e: RuntimeException) {
            null
        }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val address = Sites.webAddressFor(chain.request().url.host) ?: return chain.proceed(chain.request())
        val request = chain.request().newBuilder()
        userAgent?.let { request.header("User-Agent", it) }
        if (chain.request().header("Referer") == null) request.header("Referer", "$address/")
        return chain.proceed(request.build())
    }
}
