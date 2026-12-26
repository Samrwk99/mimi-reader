package com.emogoth.android.phone.mimi.site

import com.emogoth.android.phone.mimi.site.engine.EngineType
import com.emogoth.android.phone.mimi.site.engine.FakeSite
import com.emogoth.android.phone.mimi.site.engine.SiteConfig
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import retrofit2.HttpException

class AddedSiteTest {
    @get:Rule
    val fake = FakeSite()

    private fun link(site: AddedSite, address: String): String? =
            site.findThread(address.toHttpUrl())?.let { "${it.boardName} ${it.threadId}" }

    @Test
    fun findsThreadsInAddresses() {
        val vichan = AddedSite(SiteConfig("8kun.top", EngineType.VICHAN, "https://8kun.top", fileHost = "https://media.8kun.top"))
        assertEquals("b@8kun.top 123", link(vichan, "https://8kun.top/b/res/123.html#456"))
        assertEquals("b@8kun.top 123", link(vichan, "https://www.8kun.top/b/res/123+50.html"))
        assertEquals("λ@8kun.top 9", link(vichan, "https://8kun.top/λ/thread/9-some-title.html"))
        assertNull(link(vichan, "https://media.8kun.top/b/res/123.html"))
        assertNull(link(vichan, "https://8kun.top/b/src/123.jpg"))
        assertNull(link(vichan, "https://8kun.top/b/index.html"))
        assertNull(link(vichan, "https://8kun.top/b/res/none.html"))

        val futaba = AddedSite(SiteConfig("2chan.net", EngineType.FUTABA, "https://www.2chan.net"))
        assertEquals("may.b@2chan.net 55", link(futaba, "https://may.2chan.net/b/res/55.htm"))
        assertNull(link(futaba, "https://www.2chan.net/b/res/55.htm"))
    }

    @Test
    fun aFailedBoardListIsAnErrorOnceTheSiteHasPublishedOne() {
        fake.html("/", """<div class="boardlist"><a href="/b/index.html" title="Random">b</a></div>""")
        fake.json("/hidden/catalog.json", """[{"page":0,"threads":[{"no":1,"resto":0,"time":1}]}]""")
        val saved = ArrayList<SiteConfig>()
        val site = AddedSite(fake.config(EngineType.VICHAN)) { saved += it }
        val client = OkHttpClient()
        fun names() = site.connector(client).fetchBoards().blockingGet().map { BoardName.path(it.name) }

        assertEquals(listOf("b"), names())
        assertTrue(site.config.listsBoards)
        site.addBoard(client, "hidden")
        assertThrows(HttpException::class.java) { site.addBoard(client, "typo") }
        assertEquals(listOf("hidden"), saved.last().boards)
        assertEquals(listOf("b", "hidden"), names())

        // Saving only the typed board here would hide all the others.
        fake.html("/", "busy", 503)
        assertThrows(RuntimeException::class.java) { names() }

        // A site that never had a list still shows what the user typed.
        val unlisted = AddedSite(fake.config(EngineType.VICHAN).copy(boards = listOf("hidden")))
        assertEquals(listOf("hidden"), unlisted.connector(client).fetchBoards().blockingGet().map { BoardName.path(it.name) })
    }
}
