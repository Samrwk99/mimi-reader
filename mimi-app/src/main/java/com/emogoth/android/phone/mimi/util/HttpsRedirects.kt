package com.emogoth.android.phone.mimi.util

import okhttp3.Interceptor
import okhttp3.Response

/**
 * Some sites, such as 8kun, send a safe address on to the plain "http" version of a page. Android
 * refuses to open those, so the redirect is followed on the safe address instead.
 */
class HttpsRedirects : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        val target = response.header("Location")
        if (!chain.request().isHttps || target == null) return response
        val safe = safeTarget(target)
        return if (safe == target) response else response.newBuilder().header("Location", safe).build()
    }

    companion object {
        private const val PLAIN = "http://"

        /** An address with a port of its own is left alone, because the safe one would be elsewhere. */
        internal fun safeTarget(target: String): String {
            if (!target.startsWith(PLAIN, ignoreCase = true)) return target
            val rest = target.substring(PLAIN.length)
            val host = rest.takeWhile { it != '/' && it != '?' && it != '#' }
            return when {
                host.endsWith(":80") -> "https://" + host.removeSuffix(":80") + rest.substring(host.length)
                ':' in host -> target
                else -> "https://$rest"
            }
        }
    }
}
