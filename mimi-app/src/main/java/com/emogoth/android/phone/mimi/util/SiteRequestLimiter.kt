package com.emogoth.android.phone.mimi.util

import com.emogoth.android.phone.mimi.site.Sites
import okhttp3.Interceptor
import okhttp3.Response
import java.util.concurrent.ConcurrentHashMap

/**
 * Leaves a little time between requests to the same added site, so opening the app with many
 * bookmarks never looks like an attack. Each site has its own turn, and none waits for another.
 */
class SiteRequestLimiter(private val spacingMillis: Long = 500L) : Interceptor {
    private val turns = ConcurrentHashMap<String, Turns>()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        // Only reading is spaced out. A post goes straight away.
        val site = if (request.method == "GET") Sites.forHost(request.url.host) else null
        if (site != null) turns.getOrPut(site.id) { Turns(spacingMillis) }.await(chain.call())
        return chain.proceed(request)
    }
}
