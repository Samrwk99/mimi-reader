package com.emogoth.android.phone.mimi.adapter

import com.mimireader.chanlib.models.ChanPost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ThreadChangesTest {
    @Test
    fun findsEveryMatchAtItsPositionInTheOriginalText() {
        assertEquals(listOf(0..2, 8..10), ThreadListAdapter.findMatches("Cat and cat", "cat"))
        // This letter becomes two when converted to lower case, which used to shift the result.
        assertEquals(listOf(2..4), ThreadListAdapter.findMatches("\u0130 cat", "cat"))
        assertEquals(emptyList<IntRange>(), ThreadListAdapter.findMatches(null, "cat"))
    }

    @Test
    fun redrawsOnlyPostsThatGainedAReply() {
        val old = listOf(post(1), post(2), post(3))
        val new = listOf(post(1), post(2).apply { addReplyFrom(post(4)) }, post(3), post(4))

        assertEquals(listOf(1), ThreadListAdapter.changedPosts(old, new))
    }

    @Test
    fun redrawsEverythingWhenAPostWasDeleted() {
        assertNull(ThreadListAdapter.changedPosts(listOf(post(1), post(2)), listOf(post(1), post(3), post(4))))
        assertNull(ThreadListAdapter.changedPosts(listOf(post(1), post(2)), listOf(post(1))))
    }

    @Test
    fun redrawsTheFirstPostOnceTheThreadHasLoaded() {
        assertEquals(listOf(0), ThreadListAdapter.changedPosts(listOf(post(1)), listOf(post(1), post(2))))
    }

    private fun post(id: Long) = ChanPost().apply { no = id }
}
