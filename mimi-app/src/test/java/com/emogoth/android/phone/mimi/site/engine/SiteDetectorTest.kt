package com.emogoth.android.phone.mimi.site.engine

import com.google.gson.JsonParser
import com.mimireader.chanlib.models.ChanPost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SiteDetectorTest {
    @get:Rule
    val site = FakeSite()

    private fun detect(path: String = "") = SiteDetector(site.client).detect(site.address + path)

    @Test
    fun recognisesEachEngineByItsAnswers() {
        site.html("/", "<div class=\"boardlist\"><a href=\"/wiz/index.html\">wiz</a></div>")
        assertThrows(UnknownEngineException::class.java) { detect() }

        site.json("/wiz/catalog.json", """[{"page":0,"threads":[{"no":1}]}]""")
        detect().let {
            assertEquals(EngineType.VICHAN, it.config.engine)
            assertEquals(listOf("wiz"), it.boards.map { board -> board.name })
        }
        site.json("/api/mobile/v2/boards", """[{"id":"b","name":"n"}]""")
        assertEquals(EngineType.DVACH, detect().config.engine)
        site.json("/index.json", """{"topBoards":[{"boardUri":"b","boardName":"n"}]}""")
        assertEquals(EngineType.LYNXCHAN, detect().config.engine)
        site.json("/boards.json", """{"boards":[{"_id":"b","sequence_value":1,"settings":{"name":"n"}}],"maxPage":1}""")
        assertEquals(EngineType.JSCHAN, detect().config.engine)
    }

    @Test
    fun aBoardInTheAddressIsEnoughWithoutAnyList() {
        site.json("/hidden/catalog.json", """[{"threadId":5}]""")
        val found = detect("/hidden/res/5.html")
        assertEquals(EngineType.LYNXCHAN, found.config.engine)
        assertEquals(listOf("hidden"), found.config.boards)
        assertTrue(found.boards.isEmpty())
    }

    @Test
    fun onlyKeepsAnUnlistedBoardThatOpens() {
        site.html("/", "<div class=\"boardlist\"><a href=\"/wiz/index.html\">wiz</a></div>")
        site.json("/wiz/catalog.json", """[{"page":0,"threads":[{"no":1}]}]""")
        site.json("/hidden/catalog.json", """[{"page":0,"threads":[{"no":2}]}]""")
        assertEquals(listOf("hidden"), detect("/hidden/").config.boards)
        assertTrue(detect("/news/").config.boards.isEmpty())
        assertTrue(detect("/wiz/").config.boards.isEmpty())
        assertTrue(detect("/wiz/").config.listsBoards)
    }

    @Test
    fun aCheckOnTheFrontPageIsForTheUserToPass() {
        site.html("/", "<html><title>Just a moment...</title></html>", 403)
        assertThrows(BrowserCheckException::class.java) { detect() }
    }

    @Test
    fun addressesAreTidied() {
        assertEquals("https://8kun.top/b", SiteDetector.parse("8kun.top/b").toString())
        assertEquals("https://example.org/", SiteDetector.parse(" http://example.org ").toString())
        assertNull(SiteDetector.parse("not a site"))
        assertNull(SiteDetector.parse("word"))
        assertNull(SiteDetector.parse(""))
        assertEquals("2chan.net", SiteDetector.siteId(SiteDetector.parse("https://may.2chan.net/b/")!!))
    }

    @Test
    fun settingsSurviveSavingAndBadEntriesAreSkipped() {
        val config = SiteConfig("8kun.top", EngineType.VICHAN, "https://8kun.top", listOf("λ", "b"), "", "https://nerv.8kun.top", ".png")
        assertEquals(config, SiteConfig.fromJson(JsonParser.parseString(config.toJson().toString()).asJsonObject))
        assertNull(SiteConfig.fromJson(JsonParser.parseString("{\"id\":\"x\",\"engine\":\"FUTURE\",\"address\":\"https://x\"}").asJsonObject))
    }

    @Test
    fun filesTravelWithThePostAndFourChanPostsHaveNone() {
        val post = ChanPost().apply { no = 1 }
        assertTrue(SiteFiles.of(post).isEmpty())
        post.semanticUrl = "a-normal-4chan-title"
        assertTrue(SiteFiles.of(post).isEmpty())
        assertNull(SiteFiles.flagUrl(post))
        assertEquals(1, SiteFiles.split(post).size)
        val file = SiteFile("https://x.test/a/%20b?c=1.jpg", "", "n\"ame", ".jpg", 5, 1, 2, 3, 4, true)
        SiteFiles.attach(post, listOf(file, file.copy(url = "https://x.test/2.png", ext = ".png")), "https://x.test/f.png")
        val copy = ChanPost(post)
        assertEquals(listOf(file, file.copy(url = "https://x.test/2.png", ext = ".png")), SiteFiles.of(copy))
        assertEquals("https://x.test/f.png", SiteFiles.flagUrl(copy))
        assertEquals(listOf(".jpg", ".png"), SiteFiles.split(copy).map { it.ext })
        assertEquals("_20b", post.tim)
        assertEquals(".mp4", SiteFiles.extension("clip", "/.media/9c", "video/mp4"))
        assertEquals(".bin", SiteFiles.extension(null, null, null))
    }
}
