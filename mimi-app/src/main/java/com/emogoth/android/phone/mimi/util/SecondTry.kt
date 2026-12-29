package com.emogoth.android.phone.mimi.util

import okhttp3.ConnectionPool
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * Phones change networks and drop connections without telling the app, and a request on a dead one
 * just hangs. Browsers notice and quietly ask again. So does this: the first try gets little time to
 * start answering, and the second goes over a new connection with the usual limits. Only for
 * reading, because a post that seems lost may still have arrived.
 */
class SecondTry @JvmOverloads constructor(private val connections: ConnectionPool,
                private val connectMillis: Int = 5_000, private val answerMillis: Int = 8_000) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        if (chain.request().method != "GET") return chain.proceed(chain.request())
        try {
            return read(chain
                    .withConnectTimeout(minOf(connectMillis, chain.connectTimeoutMillis()), TimeUnit.MILLISECONDS)
                    .withReadTimeout(minOf(answerMillis, chain.readTimeoutMillis()), TimeUnit.MILLISECONDS))
        } catch (e: IOException) {
            // Stopped on purpose or out of time, or there is no network at all.
            val stopped = chain.call().isCanceled() || e is InterruptedIOException && e !is SocketTimeoutException
            if (stopped || e is UnknownHostException) throw e
        }
        connections.evictAll()
        return read(chain)
    }

    /** Pages are small enough to wait for, so an answer that breaks off halfway is also tried again. */
    private fun read(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        try {
            response.body?.source()?.request(MAX_PAGE)
        } catch (e: IOException) {
            response.close()
            throw e
        }
        return response
    }

    private companion object {
        const val MAX_PAGE = 16L * 1024 * 1024
    }
}
