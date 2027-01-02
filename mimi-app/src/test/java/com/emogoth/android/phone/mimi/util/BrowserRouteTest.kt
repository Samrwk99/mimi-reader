package com.emogoth.android.phone.mimi.util

import com.emogoth.android.phone.mimi.site.SiteChecks
import com.emogoth.android.phone.mimi.site.Sites
import com.google.gson.Gson
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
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

    @Test
    fun otherChecksThatOnlyTrustTheBrowserGoTheSameWay() {
        val page = "<!DOCTYPE html><html><head><title>POWBlock Check</title></head><body><script>go()</script></body></html>"
        val html = MockResponse().setHeader("Content-Type", "text/html").setBody(page)
        val anubis = MockResponse().setHeader("Content-Type", "text/html; charset=utf-8")
                .setBody("<!doctype html><html><head><title>Making sure you&#39;re not a bot!</title></head></html>")
        for (check in listOf(html.clone().setHeader("X-PoWBlock-Status", "required"), html, anubis)) {
            var opened = 0
            var passed = true
            val client = OkHttpClient.Builder().addInterceptor(BrowserRoute({ true }) {
                opened++
                if (passed) FakePage("all the posts") else null
            }).build()
            fun send(body: okhttp3.RequestBody?) = client.newCall(Request.Builder().url(added("/b/1.json")).method(if (body == null) "GET" else "POST", body).build())
                    .execute().use { it.body!!.string() }
            Sites.tryOut(ADDED)
            // What the site itself says isn't a check.
            server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody("<html><title>404</title>Not found</html>"))
            assertEquals("<html><title>404</title>Not found</html>", send(null))
            assertEquals(0, opened)
            server.enqueue(check)
            assertEquals("all the posts", send(null))
            assertEquals(1, opened)

            // The pass ran out: the check comes through, so that the user can be asked.
            passed = false
            val other = OkHttpClient.Builder().addInterceptor(BrowserRoute({ true }) { null }).build()
            server.enqueue(check)
            val seen = other.newCall(Request.Builder().url(added("/b/1.json")).build()).execute().use { it.body!!.string() }
            assertEquals(check.getBody()!!.readUtf8(), seen)
        }
    }

    @Test
    fun aPostIsOnlySentAgainWhenTheSiteSurelyDidNotReadIt() {
        Sites.tryOut(ADDED)
        val client = OkHttpClient.Builder().addInterceptor(BrowserRoute({ true }) { FakePage("posted") }).build()
        fun post() = client.newCall(Request.Builder().url(added("/newThread.js")).post("x".toRequestBody()).build()).execute().use { it.body!!.string() }
        val page = "<html><title>POWBlock Check</title></html>"
        server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody(page))
        assertEquals(page, post())
        server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setHeader("X-PoWBlock-Status", "required").setBody(page))
        assertEquals("posted", post())
    }

    /** The same server, under a name the other test doesn't use. */
    private fun added(path: String) = server.url(path).newBuilder().host(ADDED).build()

    private companion object {
        const val ADDED = "127.0.0.1"
    }
}
