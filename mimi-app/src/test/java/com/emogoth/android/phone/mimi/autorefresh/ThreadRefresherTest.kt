package com.emogoth.android.phone.mimi.autorefresh

import com.mimireader.chanlib.models.ChanPost
import com.mimireader.chanlib.models.ChanThread
import com.mimireader.chanlib.models.ErrorChanThread
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.net.SocketTimeoutException

class ThreadRefresherTest {
    @Test
    fun countsRepliesInTheNewPostsOnly() {
        val posts = listOf(
                post(1, "first"),
                post(2, "<a href=\"#p1\" class=\"quotelink\">&gt;&gt;1</a>"),
                post(3, "<a href=\"#p1\" class=\"quotelink\">&gt;&gt;1</a><br>hello"),
                post(4, "<a href=\"#p12\" class=\"quotelink\">&gt;&gt;12</a>"),
                post(5, null)
        )

        assertEquals(1, ThreadRefresher.countReplies(posts, 2, setOf(1L)))
        assertEquals(2, ThreadRefresher.countReplies(posts, 0, setOf(1L)))
        assertEquals(0, ThreadRefresher.countReplies(posts, 2, emptySet()))
    }

    @Test
    fun onlyThreadsThatAreReallyOverAreGone() {
        val live = ChanThread("g", 1, listOf(post(1, "first")))
        val closed = ChanThread("g", 1, listOf(post(1, "first").apply { isClosed = true }))

        assertFalse(ThreadRefresher.isGone(live))
        assertTrue(ThreadRefresher.isGone(closed))
        assertFalse(ThreadRefresher.isGone(ErrorChanThread(live, SocketTimeoutException())))
        assertFalse(ThreadRefresher.isGone(ErrorChanThread(live, http(429))))
        assertFalse(ThreadRefresher.isGone(ErrorChanThread(live, http(503))))
        assertTrue(ThreadRefresher.isGone(ErrorChanThread(live, http(404))))
    }

    private fun http(code: Int) = HttpException(Response.error<Any>(code, "".toResponseBody(null)))

    private fun post(id: Long, text: String?) = ChanPost().apply { no = id; com = text }
}
