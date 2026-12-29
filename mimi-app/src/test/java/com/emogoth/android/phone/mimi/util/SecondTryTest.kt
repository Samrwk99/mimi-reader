package com.emogoth.android.phone.mimi.util

import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit

class SecondTryTest {
    private val server = MockWebServer()
    private val pool = ConnectionPool()
    private val client = OkHttpClient.Builder().connectionPool(pool).retryOnConnectionFailure(false)
            .readTimeout(5, TimeUnit.SECONDS).addInterceptor(SecondTry(pool, 500, 500)).build()

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.shutdown()

    private fun get() = client.newCall(Request.Builder().url(server.url("/thread.json")).build()).execute().use { it.body!!.string() }

    @Test
    fun aRequestThatGetsNoAnswerIsAskedAgainOnANewConnection() {
        server.enqueue(MockResponse().setBody("first"))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        server.enqueue(MockResponse().setBody("second"))
        assertEquals("first", get())
        val began = System.nanoTime()
        assertEquals("second", get())
        assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - began) < 4)
        assertEquals(listOf(0, 1, 0), List(3) { server.takeRequest().sequenceNumber })
    }

    @Test
    fun anAnswerThatBreaksOffIsAskedAgain() {
        server.enqueue(MockResponse().setBody("x".repeat(200_000)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        server.enqueue(MockResponse().setBody("whole"))
        assertEquals("whole", get())
    }

    @Test
    fun aSlowSiteStillGetsTheUsualTime() {
        repeat(2) { server.enqueue(MockResponse().setBody("slow").setHeadersDelay(1500, TimeUnit.MILLISECONDS)) }
        assertEquals("slow", get())
    }

    @Test
    fun itGivesUpAfterTheSecondTryAndNeverRepeatsAPost() {
        repeat(3) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)) }
        assertThrows(IOException::class.java) { get() }
        assertEquals(2, server.requestCount)
        val post = Request.Builder().url(server.url("/post")).post("text".toRequestBody()).build()
        assertThrows(IOException::class.java) { client.newCall(post).execute() }
        assertEquals(3, server.requestCount)
    }

    @Test
    fun theOtherKindOfAddressComesSecond() {
        val found = listOf("2606:4700::1", "2606:4700::2", "2606:4700::3", "104.16.0.1").map { InetAddress.getByName(it) }
        val dns = AlternatingDns(object : Dns {
            override fun lookup(hostname: String) = found
        })
        assertEquals(listOf(0, 3, 1, 2).map { found[it] }, dns.lookup("a.4cdn.org"))
    }
}
