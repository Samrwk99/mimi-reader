package com.emogoth.android.phone.mimi.util

import com.emogoth.android.phone.mimi.app.MimiApplication
import com.emogoth.android.phone.mimi.site.SiteChecks
import com.emogoth.android.phone.mimi.site.Sites
import com.emogoth.android.phone.mimi.site.engine.SiteHttp
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.Call
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import okio.Source
import okio.Timeout
import okio.buffer
import java.io.IOException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Cloudflare and others remember which browser passed their check, and on some sites turn the app's
 * own connections away even after the user has passed it. Those sites are read and posted to through
 * the app's browser instead. When the check hasn't been passed there either, the refusal goes on
 * as usual and the user is asked.
 */
class BrowserRoute(private val inBackground: () -> Boolean = { MimiApplication.instance.background },
                   private val open: (String) -> BrowserPage? = { HiddenPage.open(it) }) : Interceptor {
    private class Slot {
        var page: BrowserPage? = null
        var refusedAt = 0L
        var refusedAfter = -1
        val users = AtomicInteger()

        @Volatile
        var usedAt = 0L
    }

    private val slots = ConcurrentHashMap<String, Slot>()
    private val needed: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
    private val numbers = AtomicLong()
    private val cleaner: ScheduledExecutorService by lazy {
        Executors.newSingleThreadScheduledExecutor { Thread(it, "BrowserRoute").apply { isDaemon = true } }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val origin = originOf(request.url)
        if (Sites.webAddressFor(request.url.host) == null) return chain.proceed(request)
        if (origin in needed) {
            load(request, origin, chain.call())?.let { return it }
            needed.remove(origin)
        }
        val refused = chain.proceed(request)
        // A post is only repeated when it surely wasn't read.
        val again = if (request.method == "GET") turnsAway(refused) else isCheck(refused) && request.body?.isOneShot() != true
        if (!again) return refused
        val answer = try {
            load(request, origin, chain.call())
        } catch (e: IOException) {
            // A post may have arrived, and then the refusal would be wrong.
            if (request.method != "GET" || chain.call().isCanceled()) {
                refused.close()
                throw e
            }
            null
        } ?: return refused
        refused.close()
        needed.add(origin)
        return answer
    }

    /** Null when the browser would have to pass a check first, in which case nothing was sent. */
    private fun load(request: Request, origin: String, call: Call): Response? {
        val slot = slots.getOrPut(origin) { Slot() }
        val page = use(slot, origin) ?: return null
        val body = try {
            PageBody(page, numbers.incrementAndGet(), call) { free(slot) }
        } catch (e: RuntimeException) {
            free(slot)
            throw e
        }
        try {
            val head = body.start(request, origin)
            val headers = Headers.Builder()
            head.getAsJsonArray("h").forEach {
                val name = it.asJsonArray[0].asString
                // The browser has unpacked it already.
                if (name.lowercase() !in UNPACKED) headers.addUnsafeNonAscii(name, it.asJsonArray[1].asString)
            }
            val kept = headers.build()
            val landed = head.get("u")?.asString?.toHttpUrlOrNull() ?: request.url
            val finalRequest = if (landed == request.url) request else request.newBuilder().url(landed).build()
            val response = Response.Builder().request(finalRequest).protocol(Protocol.HTTP_1_1)
                    .code(head.get("s").asInt).message("").headers(kept)
                    .sentRequestAtMillis(body.startedAt).receivedResponseAtMillis(System.currentTimeMillis())
                    .body(body.buffer().asResponseBody(kept["content-type"]?.toMediaTypeOrNull(), -1))
                    .build()
            if (if (request.method == "GET") turnsAway(response) else isCheck(response)) {
                response.close()
                refuse(slot)
                return null
            }
            return response
        } catch (e: Exception) {
            body.close()
            throw if (e is IOException) e else IOException("The browser gave no usable answer", e)
        }
    }

    private fun use(slot: Slot, origin: String): BrowserPage? = synchronized(slot) {
        val passes = SiteChecks.passes
        // A thread full of pictures would otherwise ask again for each of them.
        if (slot.refusedAfter == passes && System.nanoTime() - slot.refusedAt < REFUSED_NANOS) return null
        var page = slot.page?.takeIf { it.isOpen }
        if (page == null) {
            page = open(origin)
            slot.page = page
            if (page == null) {
                slot.refusedAt = System.nanoTime()
                slot.refusedAfter = passes
                return null
            }
        }
        slot.users.incrementAndGet()
        slot.usedAt = System.nanoTime()
        page
    }

    private fun refuse(slot: Slot) = synchronized(slot) {
        slot.refusedAt = System.nanoTime()
        slot.refusedAfter = SiteChecks.passes
        slot.page?.close()
        slot.page = null
    }

    private fun free(slot: Slot) {
        slot.usedAt = System.nanoTime()
        if (slot.users.decrementAndGet() == 0) closeLater(slot)
    }

    /**
     * A page nobody has used for a while only takes up memory. Opening it again is slow though, so it
     * stays longer while the app is on screen, long enough to read a thread and open another.
     */
    private fun closeLater(slot: Slot) {
        val usedAt = slot.usedAt
        cleaner.schedule({
            synchronized(slot) {
                // Later uses have their own check.
                if (slot.users.get() > 0 || slot.usedAt != usedAt) return@synchronized
                if (!inBackground() && System.nanoTime() - usedAt < TimeUnit.SECONDS.toNanos(IDLE_ON_SCREEN_SECONDS)) {
                    closeLater(slot)
                } else {
                    slot.page?.close()
                    slot.page = null
                }
            }
        }, IDLE_SECONDS, TimeUnit.SECONDS)
    }

    /** One request made by a script on the page, whose answer is collected in pieces. */
    private class PageBody(private val page: BrowserPage, private val number: Long, private val call: Call,
                           private val onEnd: () -> Unit) : Source {
        val startedAt = System.currentTimeMillis()
        private val ready = Buffer()
        private var finished = false
        private var ended = false
        private var head: JsonObject? = null

        fun start(request: Request, origin: String): JsonObject {
            val options = JsonObject()
            options.addProperty("method", request.method)
            options.addProperty("credentials", "include")
            if (request.cacheControl.noCache || request.cacheControl.noStore) options.addProperty("cache", "no-cache")
            val referer = request.header("Referer")
            if (referer != null && referer.startsWith("$origin/")) options.addProperty("referrer", referer)
            val headers = JsonObject()
            request.headers.forEach { (name, value) -> if (name.lowercase() !in BROWSERS_OWN) headers.addProperty(name, value) }
            val body = request.body
            if (body != null) {
                body.contentType()?.let { headers.addProperty("Content-Type", it.toString()) }
                val data = Buffer().also { body.writeTo(it) }
                while (!data.exhausted()) {
                    val piece = data.readByteString(minOf(data.size, PIECE)).base64()
                    page.run("(function(){var m=window.__mimi||(window.__mimi={});(m.b$number=m.b$number||[]).push('$piece');return 1})()")
                }
            }
            options.add("headers", headers)
            page.run(START.replace("NUMBER", number.toString()).replace("HAS_BODY", (body != null).toString())
                    .replace("ADDRESS", Gson().toJson(request.url.toString())).replace("OPTIONS", options.toString()))
            while (head == null) collect()
            return head!!
        }

        override fun read(sink: Buffer, byteCount: Long): Long {
            while (ready.size == 0L) {
                if (finished) return -1
                collect()
            }
            return ready.read(sink, byteCount)
        }

        private var quietSince = System.nanoTime()
        private var pause = 10L

        private fun collect() {
            if (call.isCanceled()) throw IOException("Canceled")
            val answer = JsonParser.parseString(JsonParser.parseString(page.run(TAKE.replace("NUMBER", number.toString()))).asString).asJsonObject
            answer.get("e")?.takeUnless { it.isJsonNull }?.let {
                finished = true
                throw IOException(it.asString)
            }
            val hadHead = head != null
            head = head ?: answer.get("h")?.takeUnless { it.isJsonNull }?.asJsonObject
            val pieces = answer.getAsJsonArray("c")
            pieces.forEach { ready.write(it.asString.decodeBase64() ?: throw IOException("The browser gave no usable answer")) }
            finished = answer.get("d").asBoolean
            if (finished || pieces.size() > 0 || !hadHead && head != null) {
                quietSince = System.nanoTime()
                pause = 10
                return
            }
            if (System.nanoTime() - quietSince > QUIET_NANOS) throw IOException("timeout")
            try {
                Thread.sleep(pause)
            } catch (e: InterruptedException) {
                throw java.io.InterruptedIOException("Stopped")
            }
            pause = minOf(pause * 2, 80)
        }

        override fun timeout(): Timeout = Timeout.NONE

        override fun close() {
            if (ended) return
            ended = true
            try {
                if (!finished && page.isOpen) page.run(STOP.replace("NUMBER", number.toString()))
            } catch (e: IOException) {
                // The page is gone, and the request with it.
            } finally {
                onEnd()
            }
        }
    }

    private companion object {
        const val IDLE_SECONDS = 90L
        const val IDLE_ON_SCREEN_SECONDS = 360L
        const val REFUSED_NANOS = 30 * 1_000_000_000L
        const val QUIET_NANOS = 90 * 1_000_000_000L
        const val PIECE = 384L * 1024
        const val PEEK = 64L * 1024
        val UNPACKED = setOf("content-encoding", "content-length", "transfer-encoding")

        /** A page isn't allowed to set these, and the browser fills them in by itself. */
        val BROWSERS_OWN = setOf("user-agent", "cookie", "referer", "origin", "host", "connection", "content-length",
                "accept-encoding", "cache-control", "pragma")

        val START = """(function(){
            var m = window.__mimi || (window.__mimi = {}), stop = new AbortController(), o = OPTIONS;
            var r = m.rNUMBER = {q: [], h: null, d: false, e: null, w: null, s: stop};
            o.signal = stop.signal;
            if (HAS_BODY) {
                o.body = new Blob((m.bNUMBER || []).map(function(p) {
                    var s = atob(p), a = new Uint8Array(s.length);
                    for (var i = 0; i < s.length; i++) a[i] = s.charCodeAt(i);
                    return a;
                }));
                delete m.bNUMBER;
            }
            fetch(ADDRESS, o).then(async function(x) {
                r.h = {s: x.status, u: x.url, h: Array.from(x.headers.entries())};
                var from = x.body && x.body.getReader();
                while (from) {
                    var p = await from.read();
                    if (p.done) break;
                    for (var i = 0; i < p.value.length; i += 98304) {
                        var part = p.value.subarray(i, i + 98304), s = '';
                        for (var j = 0; j < part.length; j += 8192) s += String.fromCharCode.apply(null, part.subarray(j, j + 8192));
                        r.q.push(btoa(s));
                        while (r.q.length > 16) await new Promise(function(go) { r.w = go; });
                    }
                }
                r.d = true;
            }).catch(function(e) { r.e = String(e && e.message || e); });
            return 1;
        })()"""

        const val TAKE = "(function(){var m=window.__mimi||{},r=m.rNUMBER;if(!r)return JSON.stringify({e:'The page was closed'});" +
                "var a={h:r.h,c:r.q.splice(0,8)};a.d=r.d&&!r.q.length;a.e=r.e;if(r.w){var go=r.w;r.w=null;go()}" +
                "if(a.d||a.e)delete m.rNUMBER;return JSON.stringify(a)})()"

        const val STOP = "(function(){var m=window.__mimi||{},r=m.rNUMBER;if(r){delete m.rNUMBER;r.s.abort();if(r.w)r.w()}return 1})()"

        /** Says it outright, so whatever was sent hasn't reached the site. */
        fun isCheck(response: Response) = response.header("cf-mitigated").equals("challenge", ignoreCase = true) ||
                SiteHttp.wantsCheck(response)

        /** A check, or Cloudflare's page for connections it doesn't want at all. */
        fun turnsAway(response: Response): Boolean {
            if (isCheck(response)) return true
            if (response.header("Content-Type")?.startsWith("text/html", ignoreCase = true) != true) return false
            val page = response.peekBody(PEEK).string()
            return SiteHttp.looksLikeCheck(response.code, page) ||
                    response.code in listOf(403, 429, 503) && response.header("cf-ray") != null && "/cdn-cgi/" in page
        }

        fun originOf(url: HttpUrl): String =
                "${url.scheme}://${url.host}" + if (url.port == HttpUrl.defaultPort(url.scheme)) "" else ":${url.port}"
    }
}
