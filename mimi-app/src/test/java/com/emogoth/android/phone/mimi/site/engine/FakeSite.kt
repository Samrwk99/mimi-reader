package com.emogoth.android.phone.mimi.site.engine

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.rules.ExternalResource

/** A site that answers from a list of pages. Anything not listed is missing, as on a real one. */
class FakeSite : ExternalResource() {
    private val server = MockWebServer()
    private val answers = HashMap<String, () -> MockResponse>()
    val requests = ArrayList<RecordedRequest>()

    val address: String get() = server.url("/").toString().trimEnd('/')

    private val cookies = HashMap<String, Cookie>()
    val client: OkHttpClient = OkHttpClient.Builder().cookieJar(object : CookieJar {
        override fun loadForRequest(url: HttpUrl) = cookies.values.filter { it.matches(url) }
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = cookies.forEach { this@FakeSite.cookies[it.name] = it }
    }).build()

    fun json(path: String, body: String, code: Int = 200) = answer(path) {
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
    }

    fun html(path: String, body: String, code: Int = 200) = answer(path) {
        MockResponse().setResponseCode(code).setHeader("Content-Type", "text/html").setBody(body)
    }

    fun bytes(path: String, type: String, body: ByteArray) = answer(path) {
        MockResponse().setHeader("Content-Type", type).setBody(Buffer().write(body))
    }

    fun answer(path: String, response: () -> MockResponse) {
        answers[path] = response
    }

    fun http() = SiteHttp(client, "localhost", address)

    fun config(engine: EngineType) = SiteConfig("localhost", engine, address)

    /** The last request sent to a path, with its body as text. */
    fun sent(path: String): Pair<RecordedRequest, String> {
        val request = requests.last { it.requestUrl!!.encodedPath == path }
        return request to request.body.clone().readString(Charsets.UTF_8)
    }

    override fun before() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                synchronized(requests) { requests.add(request) }
                val path = request.path.orEmpty()
                return (answers[path] ?: answers[path.substringBefore('?')])?.invoke()
                        ?: MockResponse().setResponseCode(404).setBody("<html>missing</html>")
            }
        }
        server.start()
    }

    override fun after() = server.shutdown()
}

/** The value of one field in a multipart form. */
fun field(body: String, name: String): String? =
        Regex("name=\"${Regex.escape(name)}\"\\r\\n(?:[^\\r\\n]+\\r\\n)*\\r\\n([\\s\\S]*?)\\r\\n--").find(body)?.groupValues?.get(1)
