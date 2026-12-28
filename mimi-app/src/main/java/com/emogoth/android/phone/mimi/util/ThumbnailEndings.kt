package com.emogoth.android.phone.mimi.util

import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response
import java.util.concurrent.ConcurrentHashMap

/**
 * vichan sites don't say which ending a thumbnail has, and some change it per board or per kind of
 * picture. When one is missing under the expected ending, the other usual endings are tried, and
 * what worked is used first from then on. 4chan never keeps thumbnails in such a folder.
 */
class ThumbnailEndings : Interceptor {
    // By folder and expected ending. The value is the ending to ask for.
    private val known = ConcurrentHashMap<String, String>()

    // Searches that found nothing, per site. Pictures can also just be gone.
    private val misses = ConcurrentHashMap<String, Int>()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url
        val file = url.pathSegments.last()
        val ending = file.substringAfterLast('.', "").lowercase()
        if (request.method != "GET" || ending !in ENDINGS || !isThumbnail(url)) return chain.proceed(request)

        val folder = url.host + url.encodedPath.substringBeforeLast('/')
        val key = "$folder.$ending"
        val expected = known[key] ?: ending
        fun ask(other: String) = chain.proceed(if (other == ending) request else request.newBuilder()
                .url(url.newBuilder().setPathSegment(url.pathSize - 1, file.substringBeforeLast('.') + "." + other).build()).build())

        val first = ask(expected)
        if (!isMissing(first)) {
            known.putIfAbsent(key, expected)
            return first
        }
        if ((misses[url.host] ?: 0) >= MAX_MISSES) return first
        first.close()
        for (other in ENDINGS) {
            if (other == expected) continue
            val response = ask(other)
            if (!isMissing(response)) {
                // One odd picture doesn't change what already worked for the rest.
                known.putIfAbsent(key, other)
                return response
            }
            response.close()
        }
        misses.merge(url.host, 1, Int::plus)
        return ask(expected)
    }

    private fun isThumbnail(url: HttpUrl): Boolean {
        val at = url.pathSegments.lastIndexOf("thumb")
        // jschan sites say exactly which thumbnail they have.
        return at >= 0 && at < url.pathSize - 1 && url.pathSegments.first() != "file"
    }

    /** Some sites answer with a page instead of an error. */
    private fun isMissing(response: Response): Boolean = response.code == 404 ||
            response.isSuccessful && response.header("Content-Type")?.startsWith("text/html") == true

    companion object {
        private val ENDINGS = listOf("jpg", "png", "webp", "gif", "jpeg")
        private const val MAX_MISSES = 10
    }
}
