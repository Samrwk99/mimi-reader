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

        /** How long after a pause requests are still spaced out. */
        const val RECOVERY_MILLIS = 2_000L
        private const val CANCEL_CHECK_MILLIS = 100L
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private const val HTTP_UNAVAILABLE = 503
    }

    private class Pause(val until: Long) {
        // Thumbnails take turns separately, so a thread full of them can't hold up an opened file.
        var nextThumbnail = until
        var nextFile = until
    }

    private val pauses = HashMap<String, Pause>()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val host = request.url.host
        val thumbnail = request.url.encodedPath.endsWith("s.jpg")
        var attempt = 0
        while (true) {
            waitForTurn(host, thumbnail, chain.call())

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

    /**
     * Returns 0 when the request may go now, or how long to wait before asking again. Waiting
     * reserves nothing, so thumbnails that were scrolled past don't make the pause any longer.
     */
    @Synchronized
    internal fun delayMillis(host: String, thumbnail: Boolean, nowMillis: Long): Long {
        val pause = pauses[host] ?: return 0L
        if (nowMillis >= pause.until + RECOVERY_MILLIS) {
            pauses.remove(host)
            return 0L
        }
        val turn = if (thumbnail) pause.nextThumbnail else pause.nextFile
        if (nowMillis < turn) {
            return turn - nowMillis
        }
        if (thumbnail) {
            pause.nextThumbnail = nowMillis + RESUME_SPACING_MILLIS
        } else {
            pause.nextFile = nowMillis + RESUME_SPACING_MILLIS
        }
        return 0L
    }

    @Synchronized
    internal fun pauseHost(host: String, nowMillis: Long, delayMillis: Long) {
        val until = nowMillis + delayMillis
        val current = pauses[host]
        if (current == null || until > current.until) {
            pauses[host] = Pause(until)
        }
    }

    internal fun backoffMillis(attempt: Int, retryAfterSeconds: String?): Long {
        val requested = retryAfterSeconds?.trim()?.toLongOrNull()
                ?.coerceIn(0L, MAX_DELAY_MILLIS / 1_000L)
                ?.times(1_000L)
                ?: 0L
        return maxOf(requested, BASE_DELAY_MILLIS shl attempt).coerceAtMost(MAX_DELAY_MILLIS)
    }

    private fun nowMillis(): Long = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())

    private fun waitForTurn(host: String, thumbnail: Boolean, call: Call) {
        while (true) {
            // Give the slot up quickly when the image was scrolled away or the gallery closed.
            if (call.isCanceled()) {
                throw IOException("Canceled")
            }
            val remaining = delayMillis(host, thumbnail, nowMillis())
            if (remaining <= 0L) {
                return
            }
            try {
                Thread.sleep(minOf(remaining, CANCEL_CHECK_MILLIS))
            } catch (error: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException("Interrupted while waiting for a busy media host")
            }
        }
    }
}
