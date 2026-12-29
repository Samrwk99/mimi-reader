package com.emogoth.android.phone.mimi.site.engine

import com.emogoth.android.phone.mimi.util.MediaContract
import com.emogoth.android.phone.mimi.util.NetworkError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

class VichanEngineTest {
    @get:Rule
    val site = FakeSite()

    private fun engine(config: SiteConfig = site.config(EngineType.VICHAN)) = VichanEngine(config, site.http())

    @Test
    fun readsACatalogThatMixesTypes() {
        site.json("/wiz/catalog.json", """[{"threads":[
            {"no":231509,"name":"Anonymage","time":1797734525,"replies":22,"images":0,"sticky":1,"locked":0,"cyclical":"0",
             "com":"hello","tn_h":275,"tn_w":300,"h":982,"w":1070,"fsize":47301,"filename":"e87hfjg_84","ext":".jpg",
             "tim":"1797734525431","md5":"x","resto":0},
            {"no":"228407","sub":"Why anime","time":1777890853,"replies":66,"locked":1,"resto":0,"country":"PT"}],"page":0},
            {"page":1,"threads":[{"no":5,"time":1,"resto":0}]}]""")
        val posts = engine().catalog("wiz")
        assertEquals(listOf(231509L, 228407L, 5L), posts.map { it.no })
        val first = posts[0]
        assertTrue(first.isSticky)
        assertFalse(first.isClosed)
        assertEquals(22, first.replies)
        assertEquals("1797734525431", first.tim)
        assertEquals("e87hfjg_84", first.filename)
        assertEquals("${site.address}/wiz/src/1797734525431.jpg", MediaContract.mediaUrl("unused", "wiz", first))
        assertEquals("${site.address}/wiz/thumb/1797734525431.jpg", MediaContract.thumbnailUrl("unused", "wiz", first))
        assertTrue(posts[1].isClosed)
        assertFalse(MediaContract.hasRemoteMedia(posts[1]))
        assertEquals("Anonymous \uD83C\uDDF5\uD83C\uDDF9", posts[1].name)
    }

    @Test
    fun readsSeveralFilesAndSkipsDeletedOnes() {
        site.json("/b/res/10.json", """{"posts":[
            {"no":10,"resto":0,"time":1,"tim":"a1","ext":".png","filename":"one","w":9,"h":9,"tn_w":3,"tn_h":3,"fsize":5,
             "extra_files":[{"tim":"a2","ext":".webm","filename":"two","w":1,"h":1,"tn_w":1,"tn_h":1,"fsize":6},
                            {"tim":"a3","ext":"deleted","filename":"three"},
                            {"tim":"store","ext":".gif","fpath":1,"filename":"four","tn_w":1,"tn_h":1}]},
            {"no":11,"resto":10,"time":2,"com":"x","embed":"<iframe src=\"https://www.youtube.com/embed/abcdefghijk\"></iframe>"},
            {"no":12,"resto":10,"time":2,"filedeleted":1,"tim":"gone","ext":".jpg","filename":"g"}]}""")
        val posts = engine(site.config(EngineType.VICHAN).copy(thumbExt = ".png", fileHost = "https://files.test", thumbHost = "https://thumbs.test"))
                .thread("b", 10)
        val files = SiteFiles.of(posts[0])
        assertEquals(listOf("https://files.test/b/src/a1.png", "https://files.test/b/src/a2.webm", "https://files.test/file_store/store.gif"), files.map { it.url })
        assertEquals(listOf("https://thumbs.test/b/thumb/a1.png", "https://thumbs.test/b/thumb/a2.jpg", "https://thumbs.test/file_store/thumb/store.png"), files.map { it.thumb })
        assertEquals(listOf("one", "two", "four"), SiteFiles.split(posts[0]).map { it.filename })
        assertEquals("x<br>https://www.youtube.com/watch?v=abcdefghijk", posts[1].com)
        assertFalse(MediaContract.hasRemoteMedia(posts[2]))
        assertEquals(10, posts[1].resto)
    }

    @Test
    fun learnsWhereFilesAreFromTheBoardPage() {
        site.json("/b/catalog.json", """[{"page":0,"threads":[{"no":1,"tim":"17","ext":".jpg","tn_w":1,"tn_h":1,"resto":0}]}]""")
        site.html("/b/index.html", """<div class="file"><a href="https://8kun.test/file_store/aa.jpeg"><img class="post-image" src="https://nerv.8kun.test/file_store/thumb/aa.jpeg"></a></div>
            <a href="/b/src/99.jpg"><img src="//nerv.8kun.test/b/thumb/99.png"></a>""")
        var saved: SiteConfig? = null
        val engine = engine().also { it.onConfigChanged = { learned -> it.config = learned(it.config); saved = it.config } }
        val file = SiteFiles.of(engine.catalog("b")[0]).single()
        // Applies to the very first load, not just the next one.
        assertEquals("http://nerv.8kun.test/b/thumb/17.png", file.thumb)
        assertEquals("http://nerv.8kun.test", saved?.thumbHost)
        engine.catalog("b")
        assertEquals("looks once", 1, site.requests.count { it.path == "/b/index.html" })
    }

    @Test
    fun learnsWhatThreadAddressesLookLike() {
        site.html("/soy/index.html", """<a href="/soy/index.html">x</a><a href="/soy/thread/5.html">[Reply]</a>""")
        site.json("/soy/thread/5.json", """{"posts":[{"no":5,"resto":0,"time":1}]}""")
        val engine = engine().also { it.onConfigChanged = { learned -> it.config = learned(it.config) } }
        assertEquals("${site.address}/soy/res/5.html", engine.threadUrl("soy", 5))
        assertEquals(listOf(5L), engine.thread("soy", 5).map { it.no })
        assertEquals("${site.address}/soy/thread/5.html", engine.threadUrl("soy", 5))
        assertEquals("thread", SiteConfig.fromJson(engine.config.toJson())?.threadFolder)
        // A thread that is really gone stays an ordinary missing thread.
        val error = assertThrows(retrofit2.HttpException::class.java) { engine.thread("soy", 6) }
        assertEquals(NetworkError.Kind.NOT_FOUND, NetworkError.from(error).kind)
    }

    @Test
    fun findsBoardsInTheBarAtTheTop() {
        site.html("/", """<div class="boardlist">[ <a href="/wiz/index.html" title="General">wiz</a> / <a href="/%CE%BB/">λ</a> /
            <a href="/faq/">FAQ</a> <a href="https://other.test/x/">x</a> <a href="/wiz/catalog.html">Catalog</a> ]</div><a href="/deep/">deep</a>""")
        val boards = engine().boards()
        assertEquals(listOf("wiz" to "General", "λ" to "/λ/"), boards.map { it.name to it.title })
    }

    @Test
    fun aMissingThreadIsNotFoundAndACheckPageIsNoticed() {
        val gone = assertThrows(Exception::class.java) { engine().thread("b", 404) }
        assertEquals(NetworkError.Kind.NOT_FOUND, NetworkError.from(gone).kind)

        site.html("/b/catalog.json", "<!DOCTYPE html><title>POWBlock</title>")
        val check = assertThrows(BrowserCheckException::class.java) { engine().catalog("b") }
        assertEquals("${site.address}/b/catalog.json", check.url)
        site.html("/b/catalog.json", "<html><title>Just a moment...</title></html>", 403)
        assertThrows(BrowserCheckException::class.java) { engine().catalog("b") }
        site.html("/b/catalog.json", "<html>Bad gateway</html>", 502)
        val down = assertThrows(Exception::class.java) { engine().catalog("b") }
        assertEquals(NetworkError.Kind.SERVER, NetworkError.from(down).kind)
    }

    private fun form(extra: String) = """<form name="post" action="/post.php" method="post" enctype="multipart/form-data">
        <input type="hidden" name="hash" value="abc"><input type="text" name="zz_trap" value="keep me">
        <textarea name="odd" style="display:none">spam trap</textarea>
        <input type="hidden" name="thread" value="10"><input type="hidden" name="board" value="b">
        <input name="name"><input name="email"><input name="subject"><textarea name="body"></textarea>
        <input type="file" name="file1"><input type="file" name="file2"><input type="text" name="file_url1">
        <input type="checkbox" name="spoiler"><input type="checkbox" name="no-bump">$extra
        <input type="submit" name="post" value="New Reply"><input type="submit" name="delete" value="Delete"></form>"""

    private fun draft(threadId: Long = 10, file: File? = null) =
            Draft("b", threadId, "me", "sage", "topic", "hello λ", "secret", listOfNotNull(file), spoiler = file != null)

    @Test
    fun repliesThroughTheSitesOwnForm() {
        site.html("/b/res/10.html", form(""))
        site.json("/post.php", """{"redirect":"\/b\/res\/10.html#25","noko":true,"id":"25"}""")
        val file = File.createTempFile("pic", ".png").apply { writeBytes(byteArrayOf(1, 2, 3)); deleteOnExit() }
        val engine = engine()
        assertEquals(Captcha.None, engine.captcha("b", 10))
        val receipt = engine.post(draft(file = file), null)
        assertEquals(10L to 25L, receipt.thread to receipt.post)

        val (request, body) = site.sent("/post.php")
        assertEquals("${site.address}/b/res/10.html", request.getHeader("Referer"))
        assertEquals("abc", field(body, "hash"))
        assertEquals("spam trap", field(body, "odd"))
        assertEquals("keep me", field(body, "zz_trap"))
        assertEquals("hello λ", field(body, "body"))
        assertEquals("1", field(body, "json_response"))
        assertEquals("New Reply", field(body, "post"))
        assertEquals("on", field(body, "spoiler"))
        assertTrue("name=\"file1\"; filename=\"${file.name}\"" in body)
        assertNull(field(body, "no-bump"))
        assertFalse("name=\"delete\"" in body)

        // The hidden fields only work once, so a second try needs a fresh form.
        assertThrows(PostRefusedException::class.java) { engine.post(draft(), null) }
        assertEquals(1, site.requests.count { it.path == "/post.php" })
    }

    @Test
    fun startsAThreadAndReportsWhatTheSiteSaid() {
        site.html("/b/index.html", form("").replace("<input type=\"hidden\" name=\"thread\" value=\"10\">", ""))
        site.json("/post.php", """{"redirect":"/b/res/77.html"}""")
        val engine = engine()
        engine.captcha("b", 0)
        // No post number at all: never claim it worked.
        assertThrows(PostUnconfirmedException::class.java) { engine.post(draft(0), null) }
        assertNull(field(site.sent("/post.php").second, "thread"))

        site.json("/post.php", """{"redirect":"/b/res/77.html#77","id":77}""")
        engine.captcha("b", 0)
        assertEquals(77L, engine.post(draft(0), null).thread)

        site.json("/post.php", """{"error":"Flood detected; <b>wait</b>"}""")
        engine.captcha("b", 0)
        assertEquals("Flood detected; wait", assertThrows(PostRefusedException::class.java) { engine.post(draft(0), null) }.message)

        site.html("/post.php", "<header><h1>Error</h1></header><h2>Your request looks automated</h2>", 400)
        engine.captcha("b", 0)
        assertEquals("Your request looks automated", assertThrows(PostRefusedException::class.java) { engine.post(draft(0), null) }.message)
    }

    @Test
    fun showsTheCaptchaTheFormAsksFor() {
        site.html("/b/res/10.html", form("<script>load_captcha(\"/captcha.php\", \"abcdef\")</script>"))
        site.json("/captcha.php", """{"cookie":"c00k","captchahtml":"<img src='data:image/png;base64,AQID'>","expires_in":60}""")
        site.json("/post.php", """{"redirect":"/b/res/10.html#25","id":25}""")
        val engine = engine()
        val captcha = engine.captcha("b", 10) as Captcha.Text
        assertTrue(byteArrayOf(1, 2, 3).contentEquals(captcha.image))
        assertEquals("/captcha.php?mode=get&extra=abcdef", site.requests.last().path)
        engine.post(draft(), CaptchaAnswer(captcha.id, listOf("xyz")))
        val body = site.sent("/post.php").second
        assertEquals("c00k", field(body, "captcha_cookie"))
        assertEquals("xyz", field(body, "captcha_text"))

        site.html("/b/res/10.html", form("<div class=\"h-captcha\" data-sitekey=\"KEY\"></div>"))
        val widget = engine.captcha("b", 10) as Captcha.Widget
        assertEquals(Captcha.Provider.HCAPTCHA to "KEY", widget.provider to widget.siteKey)
        engine.post(draft(), CaptchaAnswer(widget.provider.name, listOf("token")))
        assertEquals("token", field(site.sent("/post.php").second, "h-captcha-response"))

        site.html("/b/res/10.html", "<p>Posting is closed</p>")
        assertTrue(engine.captcha("b", 10) is Captcha.Page)
    }
}
