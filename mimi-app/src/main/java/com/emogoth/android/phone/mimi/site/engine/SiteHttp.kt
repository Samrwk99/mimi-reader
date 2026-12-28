package com.emogoth.android.phone.mimi.site.engine

import com.emogoth.android.phone.mimi.util.InvalidApiResponseException
import com.google.gson.JsonElement
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import okhttp3.CacheControl
import okhttp3.Cookie
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import retrofit2.HttpException
import java.io.IOException
import java.nio.charset.Charset
import java.util.Locale
import java.util.concurrent.TimeUnit

/** "https://example.org", with the port only when it is an unusual one. */
internal fun origin(url: HttpUrl): String = url.newBuilder().encodedPath("/").query(null).fragment(null).build().toString().trimEnd('/')

/** The site answered with a page that checks the browser. The user has to pass it at [url]. */
class BrowserCheckException(val siteId: String, val url: String) : IOException("$siteId wants to check your browser first") {
    /** False once the check has been noted, so an old error can't bring it back. */
    @Volatile
    internal var counts = true
}

/** What a site said to a post. [json] is null when it answered with a web page. [url] is where that page is. */
class Reply(val code: Int, val text: String, val json: JsonElement?, val url: HttpUrl)

/** Requests to one site. Every call blocks, so none may run on the main thread. */
class SiteHttp(private val client: OkHttpClient, private val siteId: String, val address: String) {

    // Some sites close a waiting connection without telling. Reading again does no harm.
    private val reader = client.newBuilder().retryOnConnectionFailure(true).build()

    // Uploads take longer than the short limits that suit reading.
    private val sender = client.newBuilder()
            .callTimeout(SEND_TIMEOUT_MINUTES, TimeUnit.MINUTES)
            .readTimeout(SEND_TIMEOUT_MINUTES, TimeUnit.MINUTES)
            .writeTimeout(SEND_TIMEOUT_MINUTES, TimeUnit.MINUTES)
            .build()

    /** Builds an address on the site. Names such as "λ" are encoded. */
    fun url(vararg segments: String): HttpUrl =
            address.toHttpUrl().newBuilder().apply { segments.forEach { addPathSegment(it) } }.build()

    fun resolve(link: String): String = "$address/".toHttpUrl().resolve(link)?.toString() ?: link

    fun json(url: HttpUrl): JsonElement {
        reader.newCall(get(url).header("Accept", "application/json, */*;q=0.5").build()).execute().use { response ->
            val body = response.body?.string().orEmpty()
            requireAnswer(response, body, url, wantsData = true)
            return parseOrNull(body) ?: throw InvalidApiResponseException("Not valid data: $url")
        }
    }

    fun page(url: HttpUrl, charset: Charset = Charsets.UTF_8): Document {
        reader.newCall(get(url).build()).execute().use { response ->
            val body = response.body?.bytes()?.toString(charset).orEmpty()
            requireAnswer(response, body, url, wantsData = false)
            return Jsoup.parse(body, response.request.url.toString())
        }
    }

    fun bytes(url: HttpUrl): ByteArray {
        reader.newCall(get(url).build()).execute().use { response ->
            val body = response.body?.bytes() ?: ByteArray(0)
            val type = response.header("Content-Type").orEmpty()
            if (!response.isSuccessful || type.startsWith("text/html")) {
                requireAnswer(response, body.toString(Charsets.UTF_8), url, wantsData = true)
            }
            return body
        }
    }

    /** Sends one post. Never repeated here, because the first try may have gone through. */
    fun send(url: HttpUrl, body: RequestBody, referer: String, headers: Map<String, String> = emptyMap(),
             charset: Charset = Charsets.UTF_8, moved: Boolean = false): Reply {
        val request = Request.Builder().url(url).post(body)
                .header("Referer", referer)
                .header("Origin", address)
        headers.forEach { (name, value) -> request.header(name, value) }
        val elsewhere = sender.newCall(request.build()).execute().use { response ->
            val end = response.request.url
            val text = response.body?.bytes()?.toString(charset).orEmpty()
            if (wantsCheck(response) || looksLikeCheck(response.code, text)) throw BrowserCheckException(siteId, referer)
            // A site that has moved to another address only said so, and hasn't read the post yet.
            if (moved || response.request.method == "POST" || end.host == url.host || end.encodedPath != url.encodedPath) {
                return Reply(response.code, text, parseOrNull(text), end)
            }
            end
        }
        return send(elsewhere, body, referer, headers, charset, moved = true)
    }

    fun cookie(name: String): String? =
            client.cookieJar.loadForRequest(address.toHttpUrl()).firstOrNull { it.name == name }?.value?.ifEmpty { null }

    fun setCookie(name: String, value: String, url: HttpUrl) {
        // For this address only, the way the site itself sets them. Otherwise there would be two of it.
        client.cookieJar.saveFromResponse(url,
                listOf(Cookie.Builder().name(name).value(value).hostOnlyDomain(url.host).path("/").build()))
    }

    fun removeCookie(name: String) {
        val url = address.toHttpUrl()
        client.cookieJar.saveFromResponse(url,
                listOf(Cookie.Builder().name(name).value("").hostOnlyDomain(url.host).path("/").expiresAt(1).build()))
    }

    // Asks the site whether a saved copy is still right, instead of trusting it for a while. Reply
    // forms and captchas only work once, and a refresh should always show the newest posts.
    private fun get(url: HttpUrl) = Request.Builder().url(url).header("Referer", "$address/")
            .cacheControl(CacheControl.Builder().noCache().build())

    private fun requireAnswer(response: Response, body: String, url: HttpUrl, wantsData: Boolean) {
        val html = body.trimStart().startsWith("<")
        if (wantsCheck(response) || looksLikeCheck(response.code, body)
                || html && response.code == 403
                || html && response.isSuccessful && wantsData) {
            throw BrowserCheckException(siteId, url.toString())
        }
        if (!response.isSuccessful) {
            throw HttpException(retrofit2.Response.error<Any>(response.code, "".toResponseBody(null)))
        }
    }

    companion object {
        private const val SEND_TIMEOUT_MINUTES = 3L
        private val CHECK_SIGNS = listOf("cf-challenge", "challenge-platform", "just a moment", "checking your browser",
                "verify you are human", "powblock", "mcchallenge", "ddos-guard", "enable javascript and cookies", "making sure you&#39;re not a bot", "making sure you're not a bot")
        // Cloudflare adds this to ordinary pages too, so it says nothing about a check.
        private const val HARMLESS_SCRIPT = "challenge-platform/scripts/jsd"

        /** 8chan says it outright, so there is no need to go by what is on the page. */
        private fun wantsCheck(response: Response) = response.header("X-PoWBlock-Status").equals("required", ignoreCase = true)

        /** Recognises the pages Cloudflare and similar services put in front of a site. */
        internal fun looksLikeCheck(code: Int, body: String): Boolean {
            val start = body.trimStart()
            if (!start.startsWith("<") || code !in listOf(200, 401, 403, 429, 503)) return false
            val text = start.take(20_000).lowercase(Locale.ROOT).replace(HARMLESS_SCRIPT, "")
            // A real board page can mention any of these in a post, so a 200 needs a page with no posts.
            if (code == 200 && ("<form" in text && "post" in text)) return false
            return CHECK_SIGNS.any { it in text }
        }

        internal fun parseOrNull(body: String): JsonElement? {
            val start = body.trimStart().firstOrNull()
            if (start != '{' && start != '[') return null
            return try {
                JsonParser.parseString(body)
            } catch (e: JsonParseException) {
                null
            }
        }
    }
}
