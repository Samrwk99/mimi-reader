package com.emogoth.android.phone.mimi.site.engine

import com.emogoth.android.phone.mimi.util.InvalidApiResponseException
import com.emogoth.android.phone.mimi.site.SiteChecks
import com.google.gson.JsonElement
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import okhttp3.CacheControl
import okhttp3.ConnectionPool
import okhttp3.Cookie
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.internal.http2.StreamResetException
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import retrofit2.HttpException
import java.io.IOException
import java.net.ConnectException
import java.net.UnknownHostException
import java.nio.charset.Charset
import java.util.Locale
import java.util.concurrent.TimeUnit

/** "https://example.org", with the port only when it is an unusual one. */
internal fun origin(url: HttpUrl): String = url.newBuilder().encodedPath("/").query(null).fragment(null).build().toString().trimEnd('/')

/**
 * The site answered with a page that checks the browser. The user has to pass it at [url]. [answer]
 * is what the app got, for when that doesn't help.
 */
class BrowserCheckException(val siteId: String, val url: String, val answer: String = "") : IOException("$siteId wants to check your browser first") {
    /** False once the check has been noted, so an old error can't bring it back. */
    @Volatile
    internal var counts = true
}

/** The connection ended before the site answered, so it may or may not have read what was sent. */
class ConnectionBrokenException(cause: IOException) : IOException(
        "The connection broke off before the site answered (${cause.message ?: cause.javaClass.simpleName}). " +
                "Check the thread before trying again; your text is still here.", cause)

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

    // HTTP/2 shares one connection between everything, and some servers break off a post on it. These
    // sites always get a connection of their own, and others once it has happened.
    @Volatile
    private var ownConnection = siteId in BREAKS_OFF_POSTS

    private fun OkHttpClient.onOwnConnection() = newBuilder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
            .build()

    private val ownSender by lazy { sender.onOwnConnection() }

    private fun read(request: Request): Response = try {
        reader.newCall(request).execute()
    } catch (e: StreamResetException) {
        reader.onOwnConnection().newCall(request).execute()
    }

    /** Builds an address on the site. Names such as "λ" are encoded. */
    fun url(vararg segments: String): HttpUrl =
            address.toHttpUrl().newBuilder().apply { segments.forEach { addPathSegment(it) } }.build()

    fun resolve(link: String): String = "$address/".toHttpUrl().resolve(link)?.toString() ?: link

    fun json(url: HttpUrl): JsonElement {
        read(get(url).header("Accept", "application/json, */*;q=0.5").build()).use { response ->
            val body = response.body?.string().orEmpty()
            requireAnswer(response, body, url, wantsData = true)
            return parseOrNull(body) ?: throw InvalidApiResponseException("Not valid data: $url")
        }
    }

    fun page(url: HttpUrl, charset: Charset = Charsets.UTF_8): Document {
        read(get(url).build()).use { response ->
            val body = response.body?.bytes()?.toString(charset).orEmpty()
            requireAnswer(response, body, url, wantsData = false)
            return Jsoup.parse(body, response.request.url.toString())
        }
    }

    fun bytes(url: HttpUrl): ByteArray {
        read(get(url).build()).use { response ->
            val body = response.body?.bytes() ?: ByteArray(0)
            val type = response.header("Content-Type").orEmpty()
            if (!response.isSuccessful || type.startsWith("text/html")) {
                requireAnswer(response, body.toString(Charsets.UTF_8), url, wantsData = true)
            }
            return body
        }
    }

    /**
     * Sends one post, only once, because the first try may have gone through. The steps before a post
     * are [repeatable].
     */
    fun send(url: HttpUrl, body: RequestBody, referer: String, headers: Map<String, String> = emptyMap(),
             charset: Charset = Charsets.UTF_8, moved: Boolean = false, repeatable: Boolean = false): Reply {
        val request = Request.Builder().url(url).post(body)
                .header("Referer", referer)
                .header("Origin", address)
        headers.forEach { (name, value) -> request.header(name, value) }
        val elsewhere = deliver(request.build(), repeatable).use { response ->
            val end = response.request.url
            val text = response.body?.bytes()?.toString(charset).orEmpty()
            if (wantsCheck(response) || looksLikeCheck(response.code, text, SiteChecks.wasPassed(siteId))) throw BrowserCheckException(siteId, referer, describe(response.code, text))
            // A site that has moved to another address only said so, and hasn't read the post yet.
            if (moved || response.request.method == "POST" || end.host == url.host || end.encodedPath != url.encodedPath) {
                return Reply(response.code, text, parseOrNull(text), end)
            }
            end
        }
        return send(elsewhere, body, referer, headers, charset, moved = true, repeatable = repeatable)
    }

    private fun deliver(request: Request, repeatable: Boolean): Response = try {
        (if (ownConnection) ownSender else sender).newCall(request).execute()
    } catch (e: StreamResetException) {
        val first = !ownConnection
        ownConnection = true
        if (repeatable && first) ownSender.newCall(request).execute() else throw ConnectionBrokenException(e)
    } catch (e: UnknownHostException) {
        throw e
    } catch (e: ConnectException) {
        throw e
    } catch (e: IOException) {
        throw ConnectionBrokenException(e)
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
        val passed = SiteChecks.wasPassed(siteId)
        // One of the site's own pages in place of data only means that the data isn't there.
        val pageInstead = html && response.isSuccessful && wantsData
        if (wantsCheck(response) || looksLikeCheck(response.code, body, passed)
                || html && response.code == 403
                || pageInstead && !passed && !isOrdinary(body)) {
            throw BrowserCheckException(siteId, url.toString(), describe(response.code, body))
        }
        if (pageInstead) throw HttpException(retrofit2.Response.error<Any>(404, "".toResponseBody(null)))
        if (!response.isSuccessful) {
            throw HttpException(retrofit2.Response.error<Any>(response.code, "".toResponseBody(null)))
        }
    }

    companion object {
        private const val SEND_TIMEOUT_MINUTES = 3L
        private val BREAKS_OFF_POSTS = setOf("8chan.st", "8chan.moe", "8chan.se", "8chan.cc")
        private val CHECK_SIGNS = listOf("cf-challenge", "challenge-platform", "just a moment", "checking your browser",
                "verify you are human", "powblock", "proof of work required", "mcchallenge", "ddos-guard", "enable javascript and cookies", "making sure you&#39;re not a bot", "making sure you're not a bot")
        // Cloudflare adds this to ordinary pages too, so it says nothing about a check.
        private val HARMLESS_SCRIPT = Regex("challenge-platform/(h/\\w+/)?scripts/")

        /** A page that leads somewhere. Checks have a few links at most, to whoever made them. */
        private fun isOrdinary(body: String) = LINK.findAll(body).take(ORDINARY_LINKS).count() == ORDINARY_LINKS

        private val LINK = Regex("<a\\s", RegexOption.IGNORE_CASE)
        private const val ORDINARY_LINKS = 8

        /** For the user to pass on, for example "403, Just a moment...". */
        private fun describe(code: Int, body: String): String {
            val title = TITLE.find(body)?.groupValues?.get(1)?.trim().orEmpty()
            return if (title.isEmpty()) "$code" else "$code, ${title.take(80)}"
        }

        private val TITLE = Regex("<title[^>]*>([^<]*)", RegexOption.IGNORE_CASE)

        /** 8chan says it outright, so there is no need to go by what is on the page. */
        internal fun wantsCheck(response: Response) = response.header("X-PoWBlock-Status").equals("required", ignoreCase = true)

        /** Recognises the pages Cloudflare and similar services put in front of a site. */
        internal fun looksLikeCheck(code: Int, body: String, passed: Boolean = false): Boolean {
            val start = body.trimStart()
            if (!start.startsWith("<") || code !in listOf(200, 401, 403, 429, 503)) return false
            val text = start.take(20_000).lowercase(Locale.ROOT).replace(HARMLESS_SCRIPT, "")
            if ("_cf_chl_opt" in text) return true
            // A real page can mention any of these too, in a post or because it uses the same service
            // for something else. And once the user has seen the site, there is no check left to see.
            if (code == 200 && (passed || "<form" in text && "post" in text || isOrdinary(body))) return false
            return CHECK_SIGNS.any { it in text }
        }

        private val NOT_FOUND = Regex("\\b404\\b|not found|(?:doesn.t|does not) exist|no longer (?:available|exists)", RegexOption.IGNORE_CASE)

        /** Whether a page that came instead of a file means that the file is gone, and isn't a check to pass first. */
        internal fun saysNotFound(url: HttpUrl, page: String): Boolean =
                !looksLikeCheck(200, page) && (url.encodedPath == "/" || isOrdinary(page) || NOT_FOUND.containsMatchIn(page))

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
