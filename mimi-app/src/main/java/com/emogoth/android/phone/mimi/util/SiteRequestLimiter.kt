package com.emogoth.android.phone.mimi.util

import com.emogoth.android.phone.mimi.site.Sites
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException

/**
 * Leaves a little time between requests to the same added site, so opening the app with many
 * bookmarks never looks like an attack. Each site has its own turn, and none waits for another.
 */
class SiteRequestLimiter(private val spacingMillis: Long = 500L) : Interceptor {
    private val nextTurn = HashMap<String, Long>()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        // Only reading is spaced out. A post goes straight away.
        val site = if (request.method == "GET") Sites.forHost(request.url.host) else null
        if (site != null) {
            var wait = delayMillis(site.id, System.nanoTime() / 1_000_000)
            while (wait > 0) {
                if (chain.call().isCanceled()) throw IOException("Canceled")
                val step = minOf(wait, CANCEL_CHECK_MILLIS)
                try {
                    Thread.sleep(step)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException("Interrupted while waiting for a turn")
                }
                wait -= step
            }
        }
        return chain.proceed(request)
    }

    /** Reserves the next turn and returns how long it is until then. */
    @Synchronized
    internal fun delayMillis(siteId: String, nowMillis: Long): Long {
        val turn = maxOf(nowMillis, nextTurn[siteId] ?: nowMillis)
        nextTurn[siteId] = turn + spacingMillis
        return turn - nowMillis
    }

    private companion object {
        const val CANCEL_CHECK_MILLIS = 100L
    }
}
