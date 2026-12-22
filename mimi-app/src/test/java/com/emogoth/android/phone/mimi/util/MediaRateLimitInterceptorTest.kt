package com.emogoth.android.phone.mimi.util

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaRateLimitInterceptorTest {
    @Test
    fun retriesAfterTooManyRequests() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(429))
        server.enqueue(MockResponse().setBody("image"))
        server.start()
        val client = OkHttpClient.Builder().addInterceptor(MediaRateLimitInterceptor()).build()

        val started = System.nanoTime()
        client.newCall(Request.Builder().url(server.url("/1.webm")).build()).execute().use {
            assertEquals(200, it.code)
            assertEquals("image", it.body?.string())
        }

        assertEquals(2, server.requestCount)
        assertEquals(true, System.nanoTime() - started >= 900_000_000L)
        server.shutdown()
    }

    @Test
    fun doesNotRetryPermanentErrors() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(404))
        server.start()
        val client = OkHttpClient.Builder().addInterceptor(MediaRateLimitInterceptor()).build()

        client.newCall(Request.Builder().url(server.url("/gone.webm")).build()).execute().use {
            assertEquals(404, it.code)
        }

        assertEquals(1, server.requestCount)
        server.shutdown()
    }

    @Test
    fun pausesOnlyTheBusyHostAndSpacesOutTheRequestsThatResume() {
        val limiter = MediaRateLimitInterceptor()
        limiter.pauseHost("i.4cdn.org", 10_000L, 2_000L)

        assertEquals(0L, limiter.reserveDelayMillis("t.4cdn.org", 10_000L))
        assertEquals(2_000L, limiter.reserveDelayMillis("i.4cdn.org", 10_000L))
        assertEquals(2_100L, limiter.reserveDelayMillis("i.4cdn.org", 10_000L))
        assertEquals(0L, limiter.reserveDelayMillis("i.4cdn.org", 13_000L))
    }

    @Test
    fun honoursRetryAfterWithinALimit() {
        val limiter = MediaRateLimitInterceptor()

        assertEquals(1_000L, limiter.backoffMillis(0, null))
        assertEquals(4_000L, limiter.backoffMillis(2, "not a number"))
        assertEquals(5_000L, limiter.backoffMillis(0, "5"))
        assertEquals(15_000L, limiter.backoffMillis(0, "3600"))
    }
}
