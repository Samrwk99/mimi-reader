package com.emogoth.android.phone.mimi.async

import com.mimireader.chanlib.models.ChanPost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PreparedPostsTest {
    private fun post(number: Long, text: String) = ChanPost().apply { no = number; com = text }

    @Test
    fun aPostIsOnlyDoneAgainWhenSomethingAboutItChanged() {
        val prepared = PreparedPosts()
        prepared.start(listOf("red", listOf(5L)))
        val done = post(1, "&gt;&gt;5").apply { comment = StringBuilder(">>5"); repliesTo = arrayListOf("5") }
        prepared.keep(done)

        val again = post(1, "&gt;&gt;5")
        assertTrue(prepared.fill(again))
        assertSame(done.comment, again.comment)
        assertEquals(listOf("5"), again.repliesTo)

        assertFalse("another post", prepared.fill(post(2, "&gt;&gt;5")))
        assertFalse("a moderator's note was added", prepared.fill(post(1, "&gt;&gt;5 (banned)")))
        prepared.start(listOf("red", listOf(5L)))
        assertTrue(prepared.fill(post(1, "&gt;&gt;5")))
        prepared.start(listOf("red", listOf(5L, 6L)))
        assertFalse("the user has replied, which marks other posts", prepared.fill(post(1, "&gt;&gt;5")))
    }
}
