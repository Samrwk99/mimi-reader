package com.emogoth.android.phone.mimi.util

import com.emogoth.android.phone.mimi.site.SiteChecks
import com.emogoth.android.phone.mimi.site.Sites
import com.google.gson.Gson
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.Base64

class BrowserRouteTest {
    @get:Rule
    val server = MockWebServer()

    /** Answers every request with [text], in two pieces. */
    private class FakePage(private val text: String) : BrowserPage {
        override var isOpen = true
        private var turn = 0

        override fun run(script: String): String {
            if ("splice" !in script) return "1"
            fun piece(part: String) = Base64.getEncoder().encodeToString(part.toByteArray())
            val answer = if (turn++ % 2 == 0) {
                """{"h":{"s":200,"u":null,"h":[["Content-Type","text/plain"],["content-encoding","gzip"]]},"c":["${piece(text.take(3))}"],"d":false,"e":null}"""
                        .replace("\"u\":null,", "")
            } else {
                """{"h":null,"c":["${piece(text.drop(3))}"],"d":true,"e":null}"""
            }
            return Gson().toJson(answer)
        }

        override fun close() {
            isOpen = false
        }
    }

    private fun check() = MockResponse().setResponseCode(403).setHeader("cf-mitigated", "challenge").setBody("wait")

    @Test
    fun aSiteThatOnlyTrustsTheBrowserIsReadThroughIt() {
        var opened = 0
        var passed = false
        val client = OkHttpClient.Builder().addInterceptor(BrowserRoute({ true }) {
            opened++
            if (passed) FakePage("all the posts") else null
        }).build()
        fun get() = client.newCall(Request.Builder().url(server.url("/b/catalog.json")).build()).execute().use { it.code to it.body!!.string() }

        // Anything that isn't an added site never goes this way.
        server.enqueue(check())
        assertEquals(403 to "wait", get())
        assertEquals(0, opened)

        // Without a passed check the user has to be asked, and the browser isn't tried again for every picture.
        Sites.tryOut(server.hostName)
        repeat(3) {
            server.enqueue(check())
            assertEquals(403 to "wait", get())
        }
        assertEquals(1, opened)

        passed = true
        SiteChecks.passed(server.hostName)
        server.enqueue(check())
        assertEquals(200 to "all the posts", get())
        // From now on the site isn't bothered with connections that it turns away.
        val before = server.requestCount
        assertEquals(200 to "all the posts", get())
        assertEquals(before, server.requestCount)
        assertEquals(2, opened)
    }
}
