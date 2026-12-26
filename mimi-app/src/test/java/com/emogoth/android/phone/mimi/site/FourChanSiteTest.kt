package com.emogoth.android.phone.mimi.site

import com.mimireader.chanlib.models.ArchivedChanPost
import com.mimireader.chanlib.models.ChanPost
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

/** The addresses 4chan had before sites existed, written out in full so they can't drift. */
class FourChanSiteTest {
    private val site = Sites.FOURCHAN

    @After
    fun forgetAddedSites() = Sites.setAdded(emptyList())

    @Test
    fun aBoardWithoutASiteIsAlwaysFourChan() {
        assertSame(site, Sites.of("g"))
        assertSame(site, Sites.of(null))
        assertSame(site, Sites.of(""))
        assertEquals("g", BoardName.of("g", Sites.FOURCHAN_ID))
        assertEquals("g", BoardName.path("g"))
        assertNull(BoardName.siteId("g"))
    }

    @Test
    fun aBoardOnAnotherSiteNamesThatSite() {
        val name = BoardName.of("b", "8kun.top")
        assertEquals("b@8kun.top", name)
        assertEquals("b", BoardName.path(name))
        assertEquals("8kun.top", BoardName.siteId(name))
        // Never quietly ask 4chan for another site's board.
        assertEquals("8kun.top", Sites.of(name).id)
        assertThrows(SiteRemovedException::class.java) { Sites.of(name).connector(okhttp3.OkHttpClient()) }
    }

    @Test
    fun mediaAddresses() {
        val post = post("1786436977617243", ".PNG")
        assertEquals("https://i.4cdn.org/g/1786436977617243.png", site.mediaUrl("g", post))
        assertEquals("https://t.4cdn.org/g/1786436977617243s.jpg", site.thumbnailUrl("g", post))
        assertEquals("https://t.4cdn.org/g/1786436977617243s.jpg", site.savedThumbnailUrl("g", "1786436977617243"))
        assertEquals("", site.savedThumbnailUrl("f", "1786436977617243"))
        val archived = ArchivedChanPost(post, "https://archive.test/a.png", "https://archive.test/as.jpg")
        assertEquals("https://archive.test/a.png", site.mediaUrl("g", archived))
        assertEquals("https://archive.test/as.jpg", site.thumbnailUrl("g", archived))
    }

    @Test
    fun spoilersAndFlags() {
        val post = post("1", ".png")
        assertEquals("https://s.4cdn.org/image/spoiler.png", site.spoilerUrl("a", post))
        post.customSpoiler = 3
        assertEquals("https://s.4cdn.org/image/spoiler-a3.png", site.spoilerUrl("a", post))
        assertNull(site.flagUrl(post))
        post.trollCountry = "KP"
        assertEquals("https://s.4cdn.org/image/country/troll/kp.gif", site.flagUrl(post))
        post.country = "GB"
        assertEquals("https://s.4cdn.org/image/country/gb.gif", site.flagUrl(post))
    }

    @Test
    fun links() {
        assertEquals("https://boards.4chan.org/g/thread/123", site.threadUrl("g", 123))
        assertEquals("https://boards.4chan.org/g/thread/123", site.postUrl("g", 123, 123))
        assertEquals("https://boards.4chan.org/g/thread/123#q456", site.postUrl("g", 123, 456))
        assertEquals("https://sys.4chan.org/g/imgboard.php?mode=report&no=456", site.reportUrl("g", 123, 456))
    }

    private fun post(tim: String, ext: String) = ChanPost().also {
        it.no = 1
        it.tim = tim
        it.ext = ext
    }
}
