package com.emogoth.android.phone.mimi.site.engine

import com.emogoth.android.phone.mimi.util.MediaContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.nio.charset.Charset

/** The samples follow what the real sites sent in December 2026. */
class OtherEnginesTest {
    @get:Rule
    val site = FakeSite()

    private fun draft(board: String, threadId: Long) = Draft(board, threadId, "", "", "", "hi", "password123")

    // ---- LynxChan

    private val lynx get() = LynxChanEngine(site.config(EngineType.LYNXCHAN), site.http())

    @Test
    fun lynxchanReadsCatalogAndThread() {
        site.json("/b/catalog.json", """[{"threadId":82458,"postCount":2,"fileCount":0,"page":1,"subject":"s","markdown":"m","message":"m",
            "locked":false,"pinned":true,"cyclic":false,"creation":"2026-12-21T15:12:00.000Z","thumb":"/.media/t_7b-imagejpeg"}]""")
        val thread = lynx.catalog("b").single()
        assertEquals(82458L, thread.no)
        assertEquals(1797865920L, thread.time)
        assertTrue(thread.isSticky)
        assertEquals("${site.address}/.media/t_7b-imagejpeg", MediaContract.thumbnailUrl("", "b", thread))

        site.json("/b/res/82458.json", """{"signedRole":null,"id":null,"name":"Anonymous","threadId":82458,"creation":"2026-12-21T15:12:00.000Z",
            "locked":true,"flag":"/.static/flags/de.png","flagName":"Germany","markdown":"first",
            "files":[{"originalName":"steam.jpg","path":"/.media/7b-imagejpeg.jpg","thumb":"/.media/t_7b-imagejpeg","mime":"image/jpeg","size":26303,"width":480,"height":300},
                     {"originalName":"clip","path":"/.media/9c","thumb":"/genericThumb.png","mime":"video/mp4","size":5}],
            "posts":[{"name":"Anonymous","markdown":"vouch","creation":"2026-12-21T15:13:00.000Z","files":[],"postId":82460,"signedRole":"Admin"}]}""")
        val posts = lynx.thread("b", 82458)
        assertEquals(listOf(82458L, 82460L), posts.map { it.no })
        assertEquals(82458, posts[1].resto)
        assertEquals("Admin", posts[1].capcode)
        assertTrue(posts[0].isClosed)
        assertEquals("steam", posts[0].filename)
        assertEquals(listOf(".jpg", ".mp4"), SiteFiles.of(posts[0]).map { it.ext })
        assertEquals("${site.address}/.static/flags/de.png", SiteFiles.flagUrl(posts[0]))
        assertNull(SiteFiles.flagUrl(posts[1]))
    }

    @Test
    fun lynxchanBoardsFallBackToTheFrontPageList() {
        site.html("/boards.js", "<html><form>boards</form></html>")
        site.json("/index.json", """{"topBoards":[{"boardUri":"b","boardName":"Random"},{"boardUri":"kc","boardName":""}]}""")
        assertEquals(listOf("b" to "Random", "kc" to "/kc/"), lynx.boards().map { it.name to it.title })
        site.json("/boards.js", """{"status":"ok","data":{"pageCount":1,"boards":[{"boardUri":"int","boardName":"I","specialSettings":["sfw"]}]}}""")
        assertEquals(listOf("int" to 1), lynx.boards().map { it.name to it.wsBoard })
    }

    @Test
    fun lynxchanPostsAndExplainsRefusals() {
        site.json("/b/res/5.json", """{"threadId":5,"captcha":true,"posts":[]}""")
        site.bytes("/captcha.js", "image/jpeg", byteArrayOf(9, 9))
        val engine = lynx
        val captcha = engine.captcha("b", 5) as Captcha.Text
        assertEquals(2, captcha.image?.size)
        site.json("/replyThread.js", """{"status":"ok","data":123456}""")
        val receipt = engine.post(draft("b", 5), CaptchaAnswer(captcha.id, listOf(" abc ")))
        assertEquals(5L to 123456L, receipt.thread to receipt.post)
        val body = site.sent("/replyThread.js").second
        assertEquals("abc", field(body, "captcha"))
        assertEquals("5", field(body, "threadId"))

        site.json("/replyThread.js", """{"status":"bypassable","data":null}""")
        val bypass = assertThrows(PostRefusedException::class.java) { engine.post(draft("b", 5), null) }
        assertEquals("${site.address}/blockBypass.js", bypass.page)

        // A board can ask for a captcha without announcing it. The next try shows one.
        site.json("/q/res/5.json", """{"threadId":5,"posts":[]}""")
        assertEquals(Captcha.None, engine.captcha("q", 5))
        site.json("/replyThread.js", """{"status":"error","data":"Incorrect captcha."}""")
        assertThrows(PostRefusedException::class.java) { engine.post(draft("q", 5), null) }
        assertTrue(engine.captcha("q", 5) is Captcha.Text)
        site.html("/replyThread.js", "<p>?</p>")
        assertThrows(PostUnconfirmedException::class.java) { engine.post(draft("q", 5), null) }
    }

    // ---- jschan

    private val jschan get() = JschanEngine(site.config(EngineType.JSCHAN), site.http())

    @Test
    fun jschanReadsBoardsAndThreads() {
        site.json("/boards.json", """{"boards":[{"_id":"i","webring":false,"settings":{"name":"Internet","sfw":true}},
            {"_id":"x","webring":true,"uri":"x","settings":{"name":"Elsewhere"}}],"page":1,"maxPage":1}""")
        assertEquals(listOf("i" to 1), jschan.boards().map { it.name to it.wsBoard })

        site.json("/i/thread/315989.json", """{"date":"2026-12-19T17:11:47.412Z","name":"Anónimo","country":{"code":"PT","name":"Portugal"},
            "board":"i","tripcode":null,"capcode":null,"subject":null,"message":"a\nb","thread":null,"spoiler":false,"sticky":0,"locked":0,"replyposts":1,"postId":315989,
            "files":[{"filename":"444.jpg","spoiler":null,"hash":"444","originalFilename":"510.jpg","mimetype":"image/jpeg","size":170657,"extension":".jpg",
              "thumbextension":".webp","geometry":{"width":1284,"height":1490,"thumbwidth":215,"thumbheight":250},"hasThumb":true}],
            "replies":[{"date":"2026-12-19T18:00:00.000Z","name":"A","message":"r","postId":316000,"files":[],"country":{"custom":true,"src":"cat.png","name":"Cat"}}]}""")
        val posts = jschan.thread("i", 315989)
        assertEquals("Anónimo \uD83C\uDDF5\uD83C\uDDF9", posts[0].name)
        val file = SiteFiles.of(posts[0]).single()
        assertEquals("${site.address}/file/444.jpg" to "${site.address}/file/thumb/444.webp", file.url to file.thumb)
        assertEquals("510" to 1284, file.name to file.width)
        assertEquals("${site.address}/flag/i/cat.png", SiteFiles.flagUrl(posts[1]))
        assertEquals("${site.address}/i/thread/315989.html#316000", jschan.postUrl("i", 315989, 316000))
    }

    @Test
    fun jschanPostsAndSendsBypassesToTheSite() {
        site.json("/i/settings.json", """{"captchaMode":1}""")
        assertEquals(Captcha.None, jschan.captcha("i", 5))
        site.json("/forms/board/i/post", """{"url":"/i/thread/5.html#9","postId":9,"board":"i","thread":5}""")
        assertEquals(9L, jschan.post(draft("i", 5), null).post)
        assertEquals("true", site.sent("/forms/board/i/post").first.getHeader("x-using-xhr"))
        site.json("/forms/board/i/post", """{"title":"Forbidden","message":"Please complete a block bypass to continue"}""", 403)
        assertEquals("${site.address}/bypass.html", assertThrows(PostRefusedException::class.java) { jschan.post(draft("i", 5), null) }.page)
        site.json("/forms/board/i/post", """{"title":"Bad request","messages":["Message is too short","No file"]}""", 400)
        assertEquals("Bad request Message is too short No file", assertThrows(PostRefusedException::class.java) { jschan.post(draft("i", 5), null) }.message)
    }

    // ---- Dvach

    private val dvach get() = DvachEngine(site.config(EngineType.DVACH), site.http())

    @Test
    fun dvachReadsAndPosts() {
        site.json("/api/mobile/v2/boards", """[{"id":"b","name":"Бред","category":"Разное"}]""")
        assertEquals("Бред", dvach.boards().single().title)
        site.json("/b/res/7.json", """{"threads":[{"posts":[{"num":7,"parent":0,"timestamp":1768695184,"name":"Аноним&nbsp;","trip":"!!%adm%!!","subject":"s","comment":"c","closed":1,"sticky":5,
            "files":[{"displayname":"images (12).jpeg","fullname":"images (12).jpeg","name":"17.jpg","path":"/b/src/7/17.jpg","size":31,"thumbnail":"/b/thumb/7/17s.jpg","tn_height":250,"tn_width":216,"type":1,"width":516,"height":595}]},
            {"num":8,"parent":7,"timestamp":1768695185,"name":"","comment":"r","files":null}]}]}""")
        val posts = dvach.thread("b", 7)
        assertEquals(listOf(0, 7), posts.map { it.resto })
        assertEquals("Admin", posts[0].capcode)
        assertEquals(31 * 1024, posts[0].fsize)
        assertEquals("${site.address}/b/src/7/17.jpg", MediaContract.mediaUrl("", "b", posts[0]))

        site.json("/api/captcha/settings/b", """{"enabled":1,"result":1,"types":[{"expires":300,"id":"2chcaptcha"}]}""")
        site.json("/api/captcha/2chcaptcha/id", """{"id":"q1","result":1,"type":"2chcaptcha"}""")
        site.bytes("/api/captcha/2chcaptcha/show", "image/png", byteArrayOf(1))
        val engine = dvach
        val captcha = engine.captcha("b", 7) as Captcha.Text
        site.json("/user/posting", """{"result":1,"num":99}""")
        assertEquals(99L, engine.post(draft("b", 7), CaptchaAnswer(captcha.id, listOf("123"))).post)
        val body = site.sent("/user/posting").second
        assertEquals("q1" to "123", field(body, "2chcaptcha_id") to field(body, "2chcaptcha_value"))
        site.json("/user/posting", """{"result":0,"error":{"code":-5,"message":"Капча невалидна"}}""")
        assertEquals("Капча невалидна", assertThrows(PostRefusedException::class.java) { engine.post(draft("b", 7), null) }.message)
        site.json("/api/captcha/settings/b", """{"enabled":0,"result":1}""")
        assertEquals(Captcha.None, engine.captcha("b", 7))
    }

    // ---- Futaba

    private val futaba get() = FutabaEngine(site.config(EngineType.FUTABA), site.http())
    private val japanese = Charset.forName("windows-31j")

    @Test
    fun futabaReadsItsPagesAndReplies() {
        site.bytes("/b/futaba.php?mode=cat&guid=on", "text/html", """<table border=1 id='cattable'><tr>
            <td><a href='res/1455026676.htm' target='_blank'><img src='/b/cat/1798023122989s.jpg' border=0 width=50 height=33></a><br><small>天才科学者</small><br><font size=2>12</font></td>
            <td><a href='res/1455039542.htm' target='_blank'><small>文字だけ</small></a><br><font size=2>0</font></td></tr></table>""".toByteArray(japanese))
        val catalog = futaba.catalog("may.b")
        assertEquals(listOf(1455026676L, 1455039542L), catalog.map { it.no })
        assertEquals("天才科学者" to 12, catalog[0].com to catalog[0].replies)
        assertEquals(1798023122L, catalog[0].time)
        assertNull(catalog[1].tim)

        site.bytes("/b/res/1455026676.htm", "text/html", """<div class="thre" data-res="1455026676">画像ファイル名：<a href="/b/src/1798023122989.webp" target="_blank">1798023122989.webp</a>-(172038 B)<br>
            <a href="/b/src/1798023122989.webp"><img src="/b/thumb/1798023122989s.jpg" width=250 height=132></a><span class="csb">無念</span>Name<span class="cnm">としあき</span>
            <span class="cnw">26/12/23(水)19:52:02</span><span class="cno">No.1455026676</span><blockquote>天才<br><font color="#789922">&gt;引用</font></blockquote>
            <table><tr><td class=rtd><span class="cnw">26/12/23(水)19:55:09</span><blockquote>reply</blockquote></td></tr></table></div>""".toByteArray(japanese))
        site.json("/b/futaba.php?mode=json&res=1455026676", """{"old":0,"res":{"1455027400":{"now":"26/12/23(水)19:56:00","name":"としあき","sub":"無念","com":"later","ext":"","src":"","tim":""},
            "1455027352":{"now":"26/12/23(水)19:55:09 ID:abc","name":"としあき","email":"","sub":"無念","com":"悪人多し","ext":".jpg","w":250,"h":132,"tim":"1798023309134","fsize":181631,"src":"/b/src/1798023309134.jpg","thumb":"/b/thumb/1798023309134s.jpg"}},"sd":{}}""")
        val posts = futaba.thread("may.b", 1455026676)
        assertEquals(listOf(1455026676L, 1455027352L, 1455027400L), posts.map { it.no })
        assertEquals(1798023122L, posts[0].time)
        assertEquals(172038 to ".webp", posts[0].fsize to posts[0].ext)
        assertNull(posts[0].sub)
        assertEquals("${site.address}/b/src/1798023309134.jpg", MediaContract.mediaUrl("", "may.b", posts[1]))
        assertEquals(1798023309L, posts[1].time)
        assertNull(posts[2].tim)
    }

    @Test
    fun futabaBoardsAreNamedAfterTheirServer() {
        val menu = org.jsoup.Jsoup.parse("<a href='https://may.2chan.net/b/futaba.htm'>二次元裏</a><a href='//zip.2chan.net/1/futaba.htm'>野球</a><a href='https://dec.2chan.net/up/up.htm'>あぷ</a>", "https://www.2chan.net/")
        assertEquals(listOf("may.b" to "二次元裏", "zip.1" to "野球"), FutabaEngine.boardLinks(menu).map { it.name to it.title })
        val real = FutabaEngine(SiteConfig("2chan.net", EngineType.FUTABA, "https://www.2chan.net"), site.http())
        assertEquals("https://may.2chan.net/b/res/5.htm", real.threadUrl("may.b", 5))
        assertEquals("https://dec.2chan.net/dec/futaba.htm", real.boardUrl("dec.dec"))
    }

    @Test
    fun futabaPostsInItsOwnEncoding() {
        site.html("/b/res/5.htm", "<form id=\"fm\" action=\"/b/futaba.php?guid=on\" enctype=\"multipart/form-data\"><input type=hidden name=hash value=h1><input type=hidden name=MAX_FILE_SIZE value=9></form>")
        val engine = futaba
        assertEquals(Captcha.None, engine.captcha("may.b", 5))
        site.json("/b/futaba.php", """{"status":"ok","jumpto":6,"thisno":6}""")
        val receipt = engine.post(Draft("may.b", 5, "", "", "", "日本 \uD83D\uDE00", "password123"), null)
        assertEquals(5L to 6L, receipt.thread to receipt.post)
        val raw = site.requests.last().body.clone().readByteArray().toString(japanese)
        assertEquals("日本 &#128512;", field(raw, "com"))
        assertEquals("h1" to "5", field(raw, "hash") to field(raw, "resto"))

        engine.captcha("may.b", 5)
        site.bytes("/b/futaba.php", "text/html", "<html>連続投稿はもうしばらく時間を置いてからお願い致します</html>".toByteArray(japanese))
        assertTrue(assertThrows(PostRefusedException::class.java) { engine.post(draft("may.b", 5), null) }.message!!.startsWith("連続投稿"))
        engine.captcha("may.b", 5)
        site.bytes("/b/futaba.php", "text/html", "ok".toByteArray())
        assertThrows(PostUnconfirmedException::class.java) { engine.post(draft("may.b", 5), null) }
    }
}
