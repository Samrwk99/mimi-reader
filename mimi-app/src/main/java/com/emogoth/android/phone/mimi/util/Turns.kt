package com.emogoth.android.phone.mimi.util

import okhttp3.Call
import java.io.IOException
import java.io.InterruptedIOException

/**
 * Lets one request go at a time with some time in between, first come first served. A request that
 * is cancelled while waiting takes no turn, so leaving a page doesn't hold up the next one.
 */
class Turns(private val spacingMillis: Long) {
    private val waiting = ArrayDeque<Any>()
    private var nextAt = Long.MIN_VALUE

    @Throws(IOException::class)
    fun await(call: Call) {
        val ticket = Any()
        join(ticket)
        try {
            while (true) {
                if (call.isCanceled()) throw IOException("Canceled")
                val wait = take(ticket, System.nanoTime() / 1_000_000)
                if (wait <= 0) return
                Thread.sleep(minOf(wait, CHECK_MILLIS))
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Interrupted while waiting for a turn")
        } finally {
            leave(ticket)
        }
    }

    @Synchronized
    internal fun join(ticket: Any) {
        waiting.addLast(ticket)
    }

    @Synchronized
    internal fun leave(ticket: Any) {
        waiting.remove(ticket)
    }

    /** Returns 0 when the request may go now, or about how long to wait before asking again. */
    @Synchronized
    internal fun take(ticket: Any, nowMillis: Long): Long {
        if (nowMillis < nextAt) return nextAt - nowMillis
        if (waiting.first() !== ticket) return CHECK_MILLIS
        waiting.removeFirst()
        nextAt = nowMillis + spacingMillis
        return 0
    }

    private companion object {
        const val CHECK_MILLIS = 50L
    }
}
