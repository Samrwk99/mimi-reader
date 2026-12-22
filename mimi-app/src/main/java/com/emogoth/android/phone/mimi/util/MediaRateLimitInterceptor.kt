package com.emogoth.android.phone.mimi.util

import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit

/**
 * Backs off when a media host answers "too many requests" and then tries again, instead of failing
 * the file and immediately asking the same busy host for the next one.
 *
 * One instance is shared by every media client, so thumbnails, the gallery and batch downloads all
 * respect the same per-host pause.
 */
class MediaRateLimitInterceptor : Interceptor {
    companion object {
        const val MAX_RETRIES = 3
        const val BASE_DELAY_MILLIS = 1_000L
        const val MAX_DELAY_MILLIS = 15_000L

        /** Requests held back by a pause resume this far apart, not in one new burst. */
        const val RESUME_SPACING_MILLIS = 100L
        private const val CANCEL_CHECK_MILLIS = 100L
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private const val HTTP_UNAVAILABLE = 503
    }

    private val blockedUntil = HashMap<String, Long>()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val host = request.url.host
        var attempt = 0
        while (true) {
            waitFor(reserveDelayMillis(host, nowMillis()), chain.call())

            val response = chain.proceed(request)
            if (response.code != HTTP_TOO_MANY_REQUESTS && response.code != HTTP_UNAVAILABLE) {
                return response
            }

            pauseHost(host, nowMillis(), backoffMillis(attempt, response.header("Retry-After")))
            if (attempt >= MAX_RETRIES) {
                return response
            }
            response.close()
            attempt++
        }
    }

    /** How long a request must wait now. While a host is paused, each caller gets a later slot. */
    @Synchronized
    internal fun reserveDelayMillis(host: String, nowMillis: Long): Long {
        val until = blockedUntil[host] ?: return 0L
        if (nowMillis >= until) {
            blockedUntil.remove(host)
            return 0L
        }
        blockedUntil[host] = until + RESUME_SPACING_MILLIS
        return until - nowMillis
    }

    @Synchronized
    internal fun pauseHost(host: String, nowMillis: Long, delayMillis: Long) {
        blockedUntil[host] = maxOf(blockedUntil[host] ?: 0L, nowMillis + delayMillis)
    }

    internal fun backoffMillis(attempt: Int, retryAfterSeconds: String?): Long {
        val requested = retryAfterSeconds?.trim()?.toLongOrNull()
                ?.coerceIn(0L, MAX_DELAY_MILLIS / 1_000L)
                ?.times(1_000L)
                ?: 0L
        return maxOf(requested, BASE_DELAY_MILLIS shl attempt).coerceAtMost(MAX_DELAY_MILLIS)
    }

    private fun nowMillis(): Long = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())

    private fun waitFor(delayMillis: Long, call: Call) {
        var remaining = delayMillis
        while (remaining > 0L) {
            // Give the slot up quickly when the image was scrolled away or the gallery closed.
            if (call.isCanceled()) {
                throw IOException("Canceled")
            }
            val step = minOf(remaining, CANCEL_CHECK_MILLIS)
            try {
                Thread.sleep(step)
            } catch (error: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException("Interrupted while waiting for a busy media host")
            }
            remaining -= step
        }
    }
}
