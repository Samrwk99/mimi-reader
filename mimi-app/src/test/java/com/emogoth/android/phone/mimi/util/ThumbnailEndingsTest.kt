package com.emogoth.android.phone.mimi.util

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class ThumbnailEndingsTest {
    private val asked = ArrayList<String>()
    private val files = HashSet<String>()
    private var missing = { MockResponse().setResponseCode(404) }
    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request.path!!
                return if (request.path in files) MockResponse().setBody(request.path!!) else missing()
            }
        }
        start()
    }
    private val client = OkHttpClient.Builder().addInterceptor(ThumbnailEndings()).build()

    private fun get(path: String): Pair<Int, String> {
        asked.clear()
        return client.newCall(Request.Builder().url(server.url(path)).build()).execute().use { it.code to it.body!!.string() }
    }

    @After
    fun stop() = server.shutdown()

    @Test
    fun findsAThumbnailUnderAnotherEndingAndRemembersIt() {
        files += listOf("/b/thumb/1.jpg", "/b/thumb/2.jpg", "/b/thumb/3.png")
        assertEquals(200 to "/b/thumb/1.jpg", get("/b/thumb/1.gif"))
        assertEquals(200 to "/b/thumb/2.jpg", get("/b/thumb/2.gif"))
        assertEquals(listOf("/b/thumb/2.jpg"), asked)
        // An odd one is still found, and changes nothing for the rest.
        assertEquals(200 to "/b/thumb/3.png", get("/b/thumb/3.gif"))
        get("/b/thumb/2.gif")
        assertEquals(listOf("/b/thumb/2.jpg"), asked)
    }

    @Test
    fun aPageInPlaceOfAPictureCountsAsMissing() {
        missing = { MockResponse().setHeader("Content-Type", "text/html").setBody("<html>") }
        files += "/b/thumb/1.jpg"
        assertEquals(200 to "/b/thumb/1.jpg", get("/b/thumb/1.webp"))
    }

    @Test
    fun givesUpOnASiteWithoutThumbnails() {
        repeat(10) { assertEquals(404, get("/b/thumb/$it.png").first) }
        get("/b/thumb/11.png")
        assertEquals(1, asked.size)
    }

    @Test
    fun leavesEverythingElseAlone() {
        for (path in listOf("/g/1s.jpg", "/file/thumb/1.jpg", "/b/src/1.jpg", "/b/thumb/1.pdf")) {
            assertEquals(404, get(path).first)
            assertEquals(listOf(path), asked)
        }
    }
}
