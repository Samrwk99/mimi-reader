package com.emogoth.android.phone.mimi.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OtherSiteFilesTest {
    @Test
    fun everyFileOfAPostHasItsOwnNumber() {
        assertEquals(754409489L, FileIds.of(754409489L, 0))
        val third = FileIds.of(754409489L, 2)
        assertNotEquals(FileIds.of(754409489L, 1), third)
        assertEquals(754409489L, FileIds.postId(third))
        assertEquals(-1L, FileIds.postId(-1L))
    }

    @Test
    fun fourChanFilesKeepTheirNamesAndSizes() {
        assertEquals("1.png", MediaContract.cacheName("g", "https://i.4cdn.org/g/1.png", "1.png"))
        assertEquals(500L, MediaContract.expectedSize("g", 500))
        val first = MediaContract.cacheName("b@x.test", "https://x.test/b/src/1.png", "1.png")
        assertNotEquals(first, MediaContract.cacheName("b@y.test", "https://y.test/b/src/1.png", "1.png"))
        assertNotEquals(first, MediaContract.cacheName("b@x.test", "https://x.test/tech/src/1.png", "1.png"))
        assertTrue(first.endsWith("_1.png"))
        // Rounded by some sites, so it can't be used to check a download.
        assertEquals(0L, MediaContract.expectedSize("b@x.test", 500))
    }

    @Test
    fun choosesAPageForEveryKindOfFile() {
        assertTrue(Utils.isPlayableExtension(".webm"))
        assertTrue(Utils.isPlayableExtension(".mp3"))
        assertTrue(Utils.isPictureExtension(".jpg"))
        assertTrue(Utils.isPictureExtension("jfif"))
        assertFalse(Utils.isPictureExtension(".zip"))
        assertFalse(Utils.isPlayableExtension(".zip"))
    }

    @Test
    fun spacesOutRequestsPerSite() {
        val limiter = SiteRequestLimiter(500)
        assertEquals(0L, limiter.delayMillis("a", 1000))
        assertEquals(500L, limiter.delayMillis("a", 1000))
        assertEquals(0L, limiter.delayMillis("b", 1000))
        assertEquals(900L, limiter.delayMillis("a", 1100))
        assertEquals(0L, limiter.delayMillis("a", 9000))
    }
}
