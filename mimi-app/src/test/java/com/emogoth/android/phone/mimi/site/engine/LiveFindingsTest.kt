package com.emogoth.android.phone.mimi.site.engine

import com.emogoth.android.phone.mimi.util.HttpsRedirects
import com.google.gson.JsonParser
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64

/** Things the real sites turned out to do when the app was tried on them in December 2026. */
class LiveFindingsTest {
    @get:Rule
    val site = FakeSite()

    @get:Rule
    val folder = TemporaryFolder()

    private val vichan get() = VichanEngine(site.config(EngineType.VICHAN), site.http())

    private fun files(vararg names: String) = names.mapIndexed { index, name ->
        File(folder.root, name).apply { writeBytes(ByteArray(index + 1) { (index + 65).toByte() }) }
    }

    private fun draft(files: List<File>, threadId: Long = 10, spoiler: Boolean = false) =
            Draft("b", threadId, "", "", "", "hi", "password123", files, spoiler)

    private fun form(inputs: String, script: String = "") = """<form name="post" action="/post.php" method="post"><textarea name="body"></textarea>
        $inputs<script>$script</script><input type="hidden" name="nojs" value="1"><input type="submit" name="post" value="New Reply"></form>"""

    private fun sentNames(body: String) = Regex("name=\"([^\"]+)\"; filename=\"([^\"]+)\"").findAll(body).map { it.groupValues[1] to it.groupValues[2] }.toList()

    // ---- connecting

    @Test
    fun redirectsStayOnSafeAddresses() {
        assertEquals("https://8kun.top/index.html", HttpsRedirects.safeTarget("http://8kun.top/index.html"))
        assertEquals("https://a.test/x?u=http://b.test", HttpsRedirects.safeTarget("http://a.test:80/x?u=http://b.test"))
        for (same in listOf("https://a.test/", "/index.html", "http://a.test:8080/x")) assertEquals(same, HttpsRedirects.safeTarget(same))
    }

    @Test
    fun cloudflaresOrdinaryScriptIsNotACheck() {
        val page = "<html><title>KOHLCHAN</title><iframe src=\"/x\"></iframe><script>a.src='/cdn-cgi/challenge-platform/scripts/jsd/main.js'</script></html>"
        assertFalse(SiteHttp.looksLikeCheck(200, page))
        assertTrue(SiteHttp.looksLikeCheck(200, "<html><script src=\"/cdn-cgi/challenge-platform/h/b/orchestrate/chl_page/v1\"></script></html>"))
        assertTrue(SiteHttp.looksLikeCheck(200, "<html><title>Making sure you&#39;re not a bot!</title></html>"))
        // A front page can use the words for something else, like the name of the captcha for posts.
        val front = "<html><title>A site</title><script src=\"/js/mcchallenge.js\"></script>" + "<a href=\"/b/\">b</a>".repeat(12) + "</html>"
        assertFalse(SiteHttp.looksLikeCheck(200, front))
        assertTrue(SiteHttp.looksLikeCheck(200, "<html><title>McChallenge</title></html>"))
        assertFalse(SiteHttp.looksLikeCheck(200, "<html><title>McChallenge</title></html>", passed = true))
        assertTrue(SiteHttp.looksLikeCheck(200, "<html><script>window._cf_chl_opt = {}</script></html>", passed = true))
    }

    // ---- boards

    @Test
    fun boardsInsideAFrameAreFound() {
        site.html("/", """<frameset><frame src="news.html"><frame src="sidebar.html"></frameset>""")
        site.html("/news.html", "<a href=\"/faq/\">FAQ</a>")
        site.html("/sidebar.html", """<a href="/yn/">Yume Nikki</a><a href="/an/">an/ - Anime</a>""")
        assertEquals(listOf("yn" to "Yume Nikki", "an" to "Anime"), vichan.boards().map { it.name to it.title })
    }

    @Test
    fun aSiteThatOpensOnABoardOffersThatBoard() {
        site.answer("/") { okhttp3.mockwebserver.MockResponse().setResponseCode(302).setHeader("Location", "/a/") }
        site.html("/a/", "<p>no list here</p>")
        site.json("/a/catalog.json", """[{"page":0,"threads":[{"no":1}]}]""")
        val found = SiteDetector(site.client).detect(site.address)
        assertEquals(EngineType.VICHAN to listOf("a"), found.config.engine to found.config.boards)
    }

    @Test
    fun jschanThatOnlyListsOtherSitesUsesItsFrontPage() {
        site.json("/boards.json", """{"boards":[{"uri":"homu","path":"https://other.test/homu","siteName":"Other","sequence_value":3}],"maxPage":1}""")
        site.html("/index.html", """<nav><a href="/faq/">FAQ</a></nav><a href="/social/index.html">/social/ - Socialism</a>""")
        assertEquals(listOf("social"), JschanEngine(site.config(EngineType.JSCHAN), site.http()).boards().map { it.name })
    }

    // ---- reading

    @Test
    fun readsTheNewerListOfFiles() {
        site.json("/b/res/10.json", """{"posts":[{"no":10,"resto":0,"time":1,"files":[
            {"id":"1-0","tim":"1-0","ext":".jpeg","filename":"a","file_path":"/b/src/1-0.jpeg","thumb_path":"/b/thumb/1-0.webp"},
            {"id":"1-1","tim":"1-1","ext":".mp3","filename":"b","file_path":"/b/src/1-1.mp3","thumb_path":"/static/file.png"}]}]}""")
        val files = SiteFiles.of(vichan.thread("b", 10).single())
        assertEquals(listOf("/b/src/1-0.jpeg", "/b/src/1-1.mp3"), files.map { it.url.removePrefix(site.address) })
        assertEquals(listOf("/b/thumb/1-0.webp", "/static/file.png"), files.map { it.thumb.removePrefix(site.address) })
    }

    @Test
    fun oneOddThumbnailDoesNotChangeTheRest() {
        fun pair(name: String, thumb: String) = "<a href=\"/b/src/$name\"><img src=\"/b/thumb/$thumb\"></a>"
        val page = org.jsoup.Jsoup.parse(pair("1.png", "1.jpg") + pair("2.png", "2.png") + pair("3.gif", "3.gif") + pair("4.jpeg", "4.jpeg"), "https://s.test/b/")
        val config = SiteConfig("s.test", EngineType.VICHAN, "https://s.test")
        assertEquals("", VichanEngine.learnFrom(page, config).thumbExt)
        val all = org.jsoup.Jsoup.parse(pair("1.jpg", "1.png") + pair("2.gif", "2.png") + pair("3.png", "3.png"), "https://s.test/b/")
        assertEquals(".png", VichanEngine.learnFrom(all, config).thumbExt)
    }

    @Test
    fun kindsOfPicturesMayHaveTheirOwnThumbnails() {
        fun page(vararg files: Pair<String, String>) = org.jsoup.Jsoup.parse(files.joinToString("") { (name, thumb) ->
            "<a href=\"/b/src/$name\"><img src=\"/b/thumb/$thumb\"></a>" }, "https://s.test/b/")
        val config = SiteConfig("s.test", EngineType.VICHAN, "https://s.test")
        // Everything becomes webp, but moving pictures stay what they are.
        val mixed = VichanEngine.learnFrom(page("1.jpg" to "1.webp", "2.png" to "2.webp", "3.gif" to "3.gif"), config)
        assertEquals(".webp", mixed.usualThumbExt)
        assertEquals(mapOf(".gif" to ".gif"), mixed.oddThumbExts)
        // A page without some of them doesn't undo what is known.
        assertEquals(mixed, VichanEngine.learnFrom(page("4.gif" to "4.gif"), mixed))
        assertEquals(mixed, VichanEngine.learnFrom(page("5.jpg" to "5.webp"), mixed))
        assertEquals(mixed, SiteConfig.fromJson(mixed.toJson()))
        // Pictures keep their ending, except webp.
        val kept = VichanEngine.learnFrom(page("1.jpg" to "1.jpg", "2.jpg" to "2.jpg", "3.png" to "3.png", "4.webp" to "4.jpg"), config)
        assertEquals("", kept.usualThumbExt)
        assertEquals(mapOf(".webp" to ".jpg"), kept.oddThumbExts)

        // Videos normally have jpg thumbnails, and may open in a player.
        val videos = VichanEngine.learnFrom(page("1.jpg" to "1.webp", "2.mp4" to "2.webp"), config)
        assertEquals(mapOf(".mp4" to ".webp"), videos.oddThumbExts)
        val player = org.jsoup.Jsoup.parse("<a href=\"/player.php?v=/b/src/1.webm&t=x\"><img src=\"/b/thumb/1.jpg\"></a>", "https://s.test/b/")
        assertEquals("", VichanEngine.learnFrom(player, config).thumbExt)

        site.json("/b/res/10.json", """{"posts":[{"no":10,"resto":0,"time":1,"tim":"1","ext":".gif","filename":"a","tn_w":10,"tn_h":10,
            "extra_files":[{"tim":"2","ext":".jpg","filename":"b","tn_w":10,"tn_h":10},{"tim":"3","ext":".mp3","filename":"c","tn_w":10,"tn_h":10},
            {"tim":"external/b/src/4","ext":".png","filename":"d","tn_w":10,"tn_h":10},
            {"tim":"/177/6/5","ext":".jpg","filename":"e","tn_w":10,"tn_h":10}]}]}""")
        val engine = VichanEngine(site.config(EngineType.VICHAN).copy(thumbExt = mixed.thumbExt), site.http())
        val files = SiteFiles.of(engine.thread("b", 10).single())
        assertEquals(listOf("/b/thumb/1.gif", "/b/thumb/2.webp", "", "/external/b/thumb/4.webp", "/thumb/177/6/5.webp"), files.map { it.thumb.removePrefix(site.address) })
        assertEquals(listOf("/external/b/src/4.png", "/src/177/6/5.jpg"), files.takeLast(2).map { it.url.removePrefix(site.address) })
    }

    @Test
    fun findsBoardsBehindABareFrontPage() {
        site.html("/", "<html><title>A site</title><a href=\"about\">about</a><a href=\"new\">new</a></html>")
        site.html("/new/index.html", "<div class=\"boardlist\"><a href=\"/new/\">New</a><a href=\"/lounge/\">/lounge/ \u2014 Lounge<span class=\"badge\">0</span></a></div>")
        site.json("/new/catalog.json", """[{"threads":[{"no":1,"resto":0,"time":1}],"page":0}]""")
        val found = SiteDetector(site.client).detect(site.address)
        assertEquals(EngineType.VICHAN, found.config.engine)
        assertEquals(listOf("New", "Lounge"), found.boards.map { it.title })
        assertTrue(found.config.listsBoards)
    }

    @Test
    fun boardListsMayLeaveOutTheSlash() {
        val page = org.jsoup.Jsoup.parse("<div class=\"boardlist\"><a href=\"/new\">new</a><a href=\"/mod.php\">key</a><a href=\"/\">Home</a></div>" +
                "<a href=\"/new/catalog.html\">Catalog</a>", "https://s.test/new/index.html")
        assertEquals(listOf("new"), VichanEngine.boardLinks(page).map { it.name })
        assertEquals("/new/", VichanEngine.boardLinks(page).single().title)
    }

    @Test
    fun aCaptchaForTheHiddenAddressIsNotAskedForHere() {
        fun form(note: String) = "<form name=\"post\" action=\"/post.php\"><table><tr><th>Captcha $note</th><td><input name=\"captcha\"></td></tr></table><textarea name=\"body\"></textarea></form>"
        site.html("/b/index.html", form("Tor Only"))
        assertEquals(Captcha.None, vichan.captcha("b", 0))
        site.html("/b/index.html", form(""))
        assertTrue(vichan.captcha("b", 0) is Captcha.Page)
    }

    @Test
    fun aSiteMayOnlyTakePostsFromItsOwnPage() {
        site.html("/b/index.html", "<form name=\"post\" action=\"/post.php\"><textarea name=\"body\"></textarea></form>")
        val engine = vichan
        assertEquals(Captcha.None, engine.captcha("b", 0))
        site.json("/post.php", """{"error":"Integrity payload missing. Is JavaScript enabled?"}""")
        val error = try { engine.post(Draft("b", 0, "", "", "", "hi", "password123"), null); null } catch (e: PostRefusedException) { e }
        assertTrue("$error", error is SitePageNeededException)
        assertTrue((error as SitePageNeededException).ownFormOnly)
        // From then on it isn't tried without the page.
        assertTrue((engine.captcha("b", 0) as Captcha.Page).ownFormOnly)
        for (other in listOf("Flood detected", "Your file failed the size test", "No JavaScript talk here")) {
            assertEquals(false, WANTS_OWN_PAGE.containsMatchIn(other))
        }
        val soyjak = VichanEngine(SiteConfig("soyjak.st", EngineType.VICHAN, "https://soyjak.st"), site.http())
        assertTrue((soyjak.captcha("tech", 5) as Captcha.Page).url.endsWith("/tech/res/5.html"))
    }

    @Test
    fun aSiteWithoutThreadsIsStillRecognised() {
        assertEquals(EngineType.VICHAN, SiteDetector.engineOf(com.google.gson.JsonParser.parseString("[{\"page\":0}]")))
    }

    @Test
    fun jschanMayUseAnotherCompanysCaptcha() {
        site.json("/b/settings.json", """{"captchaMode":1,"maxFiles":3}""")
        site.html("/b/index.html", "<form action=\"/forms/board/b/post\"><div class=\"h-captcha\" data-sitekey=\"key\"></div></form>")
        val engine = JschanEngine(site.config(EngineType.JSCHAN), site.http())
        val captcha = engine.captcha("b", 0) as Captcha.Widget
        assertEquals(Captcha.Provider.HCAPTCHA, captcha.provider)
        assertEquals("key", captcha.siteKey)
        assertEquals(Captcha.None, engine.captcha("b", 5))
    }

    private val threadPage = """<form name="postcontrols"><div id="thread_10"><p class="fileinfo">File: <a href="/b/src/1.png">1.png</a>
        <span>(2 MB, 2000x1600, <span class="postfilename">one.png</span>)</span></p><a href="/b/src/1.png"><img src="/b/thumb/1.png"></a>
        <div class="post op"><p class="intro"><span class="subject">Topic</span> <span class="name">Anon</span> <time datetime="2026-11-15T06:50:29Z"></time></p>
        <div class="body">first<br>line</div></div>
        <div class="post reply" id="reply_11"><p class="intro"><span class="name">Me</span></p><p class="fileinfo"><a href="/cc/player.php?v=/b/src/2.mp4&amp;t=clip.mp4&amp;loop=1">2.mp4</a></p>
        <a href="/cc/player.php?v=/b/src/2.mp4&amp;t=clip.mp4&amp;loop=1"><img src="/b/thumb/2.jpg"></a><div class="body">second</div></div></div></form>"""

    @Test
    fun readsPagesWhenThereIsNoDataFeed() {
        site.html("/b/catalog.html", """<ul class="threads"><li><a href="/b/res/10.html"><div class="thread"><img src="/b/thumb/1.png">
            <div class="replies"><strong>595 replies&nbsp;</strong><p class="intro"><span class="subject">Topic</span></p>first</div></div></a></li></ul>""")
        val first = vichan.catalog("b").single()
        assertEquals(listOf<Any?>(10L, "Topic", 595), listOf<Any?>(first.no, first.sub, first.replies))
        assertEquals("${site.address}/b/thumb/1.png", SiteFiles.of(first).single().thumb)

        site.html("/b/res/10.html", threadPage)
        val posts = vichan.thread("b", 10)
        assertEquals(listOf(10L to 0, 11L to 10), posts.map { it.no to it.resto })
        assertEquals("Topic" to "second", posts[0].sub to posts[1].com)
        assertEquals(1794725429L, posts[0].time)
        val file = SiteFiles.of(posts[0]).single()
        assertEquals(listOf<Any>("${site.address}/b/src/1.png", "one", 2000, 1600), listOf<Any>(file.url, file.name, file.width, file.height))
        // The player's page isn't the video.
        assertEquals("${site.address}/b/src/2.mp4" to ".mp4", SiteFiles.of(posts[1]).single().let { it.url to it.ext })

        // And it is enough to recognise the site by.
        site.html("/", """<div class="boardlist"><a href="/b/index.html">b</a></div>""")
        site.html("/b/index.html", threadPage)
        assertEquals(EngineType.VICHAN, SiteDetector(site.client).detect(site.address).config.engine)
    }

    @Test
    fun filesLeftOutOfTheDataAreTakenFromThePageAndOthersKept() {
        site.json("/b/res/10.json", """{"posts":[{"no":10,"resto":0,"time":1,"ext":".png","filename":"one"},
            {"no":11,"resto":10,"time":2,"tim":"77","ext":".jpg","filename":"kept","tn_w":1},
            {"no":12,"resto":10,"time":2,"tim":"","ext":"deleted","filename":"gone"}]}""")
        site.html("/b/res/10.html", threadPage)
        val posts = vichan.thread("b", 10)
        assertEquals("${site.address}/b/src/1.png", SiteFiles.of(posts[0]).single().url)
        assertEquals("${site.address}/b/src/77.jpg", SiteFiles.of(posts[1]).single().url)
        assertTrue(SiteFiles.of(posts[2]).isEmpty())
    }

    @Test
    fun movingPicturesWithAVideoForThumbnailShowThemselves() {
        site.json("/b/thread/5.json", """{"postId":5,"date":"2026-12-19T17:11:47.412Z","replies":[],"files":[
            {"filename":"a.gif","hash":"a","extension":".gif","thumbextension":".webm","hasThumb":true},
            {"filename":"b.mp4","hash":"b","extension":".mp4","thumbextension":".webm","hasThumb":true}]}""")
        val files = SiteFiles.of(JschanEngine(site.config(EngineType.JSCHAN), site.http()).thread("b", 5).single())
        assertEquals(listOf("${site.address}/file/a.gif", ""), files.map { it.thumb })
    }

    // ---- several files

    @Test
    fun vichanSendsFilesTheWayItsOwnPageDoes() {
        site.json("/post.php", """{"redirect":"/b/res/10.html#25","id":25}""")
        // One input and a script that allows more.
        site.html("/b/res/10.html", form("<input type=\"file\" name=\"file_multiple[]\" multiple>", "init_file_selector(3);"))
        val engine = vichan
        engine.captcha("b", 10)
        assertEquals(3, engine.maxFiles("b", 10))
        assertNull(engine.fileProblem("b", 10, 3))
        assertEquals("This board only takes 3 files per post.", engine.fileProblem("b", 10, 4))
        engine.post(draft(files("a.png", "b.webm", "c.jpg")), null)
        assertEquals(listOf("file" to "a.png", "file2" to "b.webm", "file3" to "c.jpg"), sentNames(site.sent("/post.php").second))

        // An input for each file.
        site.html("/b/res/10.html", form("<input type=\"file\" name=\"file1\"><input type=\"file\" name=\"file2\"><input name=\"file_url1\" type=\"text\">", "init_file_selector(3);"))
        engine.captcha("b", 10)
        engine.post(draft(files("a.png", "b.webm")), null)
        assertEquals(listOf("file1" to "a.png", "file2" to "b.webm"), sentNames(site.sent("/post.php").second))

        // Just one.
        site.html("/b/res/10.html", form("<input type=\"file\" name=\"file\">"))
        engine.captcha("b", 10)
        assertEquals("This board only takes one file per post.", engine.fileProblem("b", 10, 2))
        val sent = site.requests.count { it.path == "/post.php" }
        assertThrows(PostRefusedException::class.java) { engine.post(draft(files("a.png", "b.png")), null) }
        assertEquals(sent, site.requests.count { it.path == "/post.php" })
    }

    @Test
    fun lynxchanAndJschanAndDvachRepeatTheirFields() {
        site.json("/b/res/10.json", """{"threadId":10,"maxFileCount":4,"posts":[]}""")
        site.json("/replyThread.js", """{"status":"ok","data":11}""")
        val lynx = LynxChanEngine(site.config(EngineType.LYNXCHAN), site.http())
        lynx.captcha("b", 10)
        assertEquals(4, lynx.maxFiles("b", 10))
        lynx.post(draft(files("a.png", "b.mp4"), spoiler = true), null)
        val body = site.sent("/replyThread.js").second
        assertEquals(listOf("files" to "a.png", "files" to "b.mp4"), sentNames(body))
        for (name in listOf("fileSha256", "fileMime", "fileSpoiler", "fileName")) assertEquals(name, 2, Regex("name=\"$name\"").findAll(body).count())

        site.json("/b/settings.json", """{"captchaMode":0,"maxFiles":5}""")
        site.json("/forms/board/b/post", """{"postId":12}""")
        val jschan = JschanEngine(site.config(EngineType.JSCHAN), site.http())
        jschan.captcha("b", 10)
        assertEquals(5, jschan.maxFiles("b", 10))
        jschan.post(draft(files("a.png", "b.mp4"), spoiler = true), null)
        val sent = site.sent("/forms/board/b/post").second
        assertEquals(listOf("file" to "a.png", "file" to "b.mp4"), sentNames(sent))
        assertEquals(1, Regex("name=\"spoiler_all\"").findAll(sent).count())

        site.json("/user/posting", """{"result":1,"num":13}""")
        val dvach = DvachEngine(site.config(EngineType.DVACH), site.http())
        dvach.post(draft(files("a.png", "b.mp4")), null)
        assertEquals(listOf("file[]" to "a.png", "file[]" to "b.mp4"), sentNames(site.sent("/user/posting").second))
        assertEquals("This board only takes 4 files per post.", dvach.fileProblem("b", 10, 5))
    }

    // ---- posting to particular sites

    @Test
    fun dvachsNewCaptchaIsLeftToItsOwnPage() {
        site.json("/api/captcha/settings/b", """{"enabled":1,"result":1,"types":[{"expires":300,"id":"2chcaptcha"}]}""")
        assertTrue(DvachEngine(site.config(EngineType.DVACH), site.http()).captcha("b", 10) is Captcha.Page)
    }

    /** Lets an engine talk to the fake site while it believes it is talking to the real ones. */
    private fun standIn() = site.client.newBuilder().addInterceptor { chain ->
        val own = site.address.toHttpUrl()
        val url = chain.request().url
        chain.proceed(chain.request().newBuilder().header("X-Host", url.host)
                .url(url.newBuilder().scheme("http").host(own.host).port(own.port).build()).build())
    }.build()

    @Test
    fun eightKunPostsThroughItsOwnHostAndExplainsItsDailyCaptcha() {
        val config = SiteConfig("8kun.top", EngineType.VICHAN, "https://8kun.top", fileHost = VichanEngine.EIGHT_KUN_FILES, thumbHost = VichanEngine.EIGHT_KUN_FILES)
        val engine = VichanEngine(config, SiteHttp(standIn(), "8kun.top", config.address))
        site.html("/b/res/10.html", form("<input type=\"file\" name=\"file\">", "init_file_selector(5);"))
        site.json("/post.php", """{"redirect":"/b/res/10.html#25","id":"25","noko":true}""")
        assertEquals(Captcha.None, engine.captcha("b", 10))
        assertEquals(5, engine.maxFiles("b", 10))
        assertEquals(25L, engine.post(draft(files("a.png", "b.png")), null).post)
        val (request, body) = site.sent("/post.php")
        assertEquals("sys.8kun.top", request.getHeader("X-Host"))
        assertEquals("https://8kun.top", request.getHeader("Origin"))
        assertEquals("8kun.top", field(body, "domain_name_post"))
        assertNull(field(body, "nojs"))
        assertEquals(listOf("file" to "a.png", "file2" to "b.png"), sentNames(body))

        for (answer in listOf("{\"popcaptcha\":true|<p>x</p>}", "{\"captcha\":true|1", "{\"error\":\"You must solve a CAPTCHA\"}")) {
            site.json("/post.php", answer)
            engine.captcha("b", 10)
            val error = assertThrows(PostRefusedException::class.java) { engine.post(draft(emptyList()), null) }
            assertEquals("https://sys.8kun.top/captcha-post.php", error.page)
        }
        // Solving it there is enough. The next try goes straight through again.
        assertEquals(Captcha.None, engine.captcha("b", 10))
    }

    @Test
    fun eightKunKeepsFullFilesWhereItsThumbnailsAre() {
        val page = org.jsoup.Jsoup.parse("<a href=\"/file_store/aa.jpg\"><img src=\"https://nerv.8kun.top/file_store/thumb/aa.jpg\"></a>", "https://8kun.top/b/")
        assertEquals("https://nerv.8kun.top", VichanEngine.learnFrom(page, SiteConfig("8kun.top", EngineType.VICHAN, "https://8kun.top")).fileHost)
    }

    @Test
    fun endchanGetsItsOlderKindOfPost() {
        val config = SiteConfig("endchan.net", EngineType.LYNXCHAN, "https://endchan.net")
        val engine = LynxChanEngine(config, SiteHttp(standIn(), config.id, config.address))
        site.json("/b/res/10.json", """{"threadId":10,"captcha":true,"posts":[]}""")
        site.bytes("/captcha.js", "image/jpeg", byteArrayOf(9))
        engine.captcha("b", 10)
        site.json("/.api/solveCaptcha", """{"status":"ok","data":null}""")
        site.json("/.api/replyThread", """{"status":"ok","data":77}""")
        // Longer than one round of the encoder, and not a multiple of three.
        val big = File(folder.root, "big \"λ\".mp4").apply { writeBytes(ByteArray(50_000) { (it * 7).toByte() }) }
        val receipt = engine.post(draft(files("a.png") + big, spoiler = true), CaptchaAnswer("", listOf(" abc ")))
        assertEquals(10L to 77L, receipt.thread to receipt.post)

        val solved = JsonParser.parseString(site.sent("/.api/solveCaptcha").second).asJsonObject.getAsJsonObject("parameters")
        assertEquals("abc" to "b", solved["answer"].asString to solved["boardUri"].asString)
        val (request, text) = site.sent("/.api/replyThread")
        assertTrue(request.getHeader("Content-Type").orEmpty().startsWith("application/json"))
        val sent = JsonParser.parseString(text).asJsonObject.getAsJsonObject("parameters")
        assertEquals(listOf("10", "hi", "password"), listOf("threadId", "message", "password").map { sent[it].asString })
        val uploads = sent.getAsJsonArray("files").map { it.asJsonObject }
        assertEquals(listOf("a.png", big.name), uploads.map { it["name"].asString })
        val content = uploads[1]["content"].asString
        assertTrue(content.startsWith("data:video/mp4;base64,"))
        assertTrue(big.readBytes().contentEquals(Base64.getDecoder().decode(content.substringAfter(','))))

        // A wrong answer must not cost the post.
        site.json("/.api/solveCaptcha", """{"status":"error","data":"Incorrect captcha."}""")
        val before = site.requests.count { it.path == "/.api/replyThread" }
        assertThrows(PostRefusedException::class.java) { engine.post(draft(emptyList()), CaptchaAnswer("", listOf("x"))) }
        assertEquals(before, site.requests.count { it.path == "/.api/replyThread" })
    }

    @Test
    fun aPageOfTheSiteInPlaceOfDataIsNoCheck() {
        // Some sites send visitors to their front page for anything that isn't there.
        val front = "<html><title>A site</title><div class=\"boardlist\">" + ('a'..'l').joinToString("") { "<a href=\"/$it/\">$it</a>" } + "</div></html>"
        site.html("/b/catalog.json", front)
        site.html("/b/catalog.html", "<html>" + front)
        val http = SiteHttp(site.client, "fresh.test", site.address)
        val missing = assertThrows(retrofit2.HttpException::class.java) { http.json(http.url("b", "catalog.json")) }
        assertEquals(404, missing.code())
        // A bare page may be a check that the app doesn't know, and says what it was.
        site.html("/b/catalog.json", "<html><title>Hold on</title></html>")
        val check = assertThrows(BrowserCheckException::class.java) { http.json(http.url("b", "catalog.json")) }
        assertEquals("200, Hold on", check.answer)
        // Once the user has been there, asking again wouldn't change anything.
        com.emogoth.android.phone.mimi.site.SiteChecks.passed("fresh.test")
        assertThrows(retrofit2.HttpException::class.java) { http.json(http.url("b", "catalog.json")) }
    }
}
