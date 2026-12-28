package com.emogoth.android.phone.mimi.site.engine

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Everything a site can put between the send button and the post. */
class PostingTest {
    @get:Rule
    val site = FakeSite()

    private val longPassword = "0b9b7f62-6f3c-4c1e-9f0e-1f4c8a0f7d11"

    private fun draft(threadId: Long = 5) = Draft("b", threadId, "", "", "", "hi", longPassword)

    private fun hash(session: String, code: Int, bytes: Int): ByteArray =
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512")
                    .generateSecret(PBEKeySpec(session.toCharArray(), code.toString().toByteArray(), 16384, bytes * 8)).encoded

    // ---- the number on a pass

    @Test
    fun theNumberOnAPassIsFound() {
        // 344 letters is what the sites use. 8chan's hash is shorter than everyone else's.
        assertEquals(13, PassProof.find("a+/=".repeat(86), hash("a+/=".repeat(86), 13, 256)))
        assertEquals(0, PassProof.find("Qk".repeat(172), hash("Qk".repeat(172), 0, 64)))
        assertEquals(5, PassProof.find("short", hash("short", 5, 64)))
        assertNull(PassProof.find("x", ByteArray(64), 200))
        assertNull(PassProof.find("x", ByteArray(10)))
    }

    // ---- LynxChan

    private val id = "5".repeat(24)
    private val session = "Ab1+".repeat(86)

    private fun lynx() = LynxChanEngine(site.config(EngineType.LYNXCHAN), site.http())

    private fun cookie(path: String, body: String, vararg cookies: String) = site.answer(path) {
        MockResponse().setHeader("Content-Type", "application/json").setBody(body).also { answer ->
            cookies.forEach { answer.addHeader("Set-Cookie", "$it; path=/") }
        }
    }

    private fun thread(captcha: Boolean) = site.json("/b/res/5.json", """{"threadId":5,"captcha":$captcha,"maxFileCount":4,"posts":[]}""")

    private fun captchas() = site.answer("/captcha.js") {
        MockResponse().setHeader("Content-Type", "image/jpeg").setBody("picture").addHeader("Set-Cookie", "captchaid=${"c".repeat(112)}; path=/")
    }

    private fun passes(code: Int, bytes: Int = 256) {
        val hash = Base64.getEncoder().encodeToString(hash(session, code, bytes))
        cookie("/renewBypass.js", """{"status":"ok","data":null}""", "bypass=$id$session$hash")
        cookie("/validateBypass.js", """{"status":"ok","data":null}""", "bypass=$id$session")
    }

    private fun paths() = site.requests.map { "${it.method} ${it.requestUrl!!.encodedPath}" }

    @Test
    fun aSiteThatAlwaysWantsAPassGetsOneAndThenThePost() {
        thread(false)
        captchas()
        passes(7, 64)
        site.json("/blockBypass.js", """{"status":"ok","data":{"valid":false,"validated":null,"mode":2}}""")
        site.json("/replyThread.js", """{"status":"ok","data":99}""")
        val engine = lynx()
        val captcha = engine.captcha("b", 5) as Captcha.Text
        assertNotNull(captcha.question)
        assertEquals(4, engine.maxFiles("b", 5))
        assertEquals(99L, engine.post(draft(), CaptchaAnswer(captcha.id, listOf(" abcdef "))).post)
        assertEquals("abcdef", field(site.sent("/renewBypass.js").second, "captcha"))
        assertEquals("7", field(site.sent("/validateBypass.js").second, "code"))
        val (request, body) = site.sent("/replyThread.js")
        assertTrue(request.getHeader("Cookie")!!.contains("bypass=$id$session"))
        assertNull(field(body, "captcha"))
        assertEquals(8, field(body, "password")!!.length)
    }

    @Test
    fun aRefusalForLackOfAPassAsksAtOnce() {
        thread(false)
        captchas()
        passes(2)
        site.json("/blockBypass.js", """{"status":"ok","data":{"valid":false,"mode":1}}""")
        site.json("/replyThread.js", """{"status":"bypassable","data":null}""")
        val engine = lynx()
        assertEquals(Captcha.None, engine.captcha("b", 5))
        assertThrows(CaptchaWantedException::class.java) { engine.post(draft(), null) }
        val captcha = engine.captcha("b", 5) as Captcha.Text

        // A site that isn't satisfied with a new pass either has its own page left. Asking forever would help nobody.
        val stuck = assertThrows(PostRefusedException::class.java) { engine.post(draft(), CaptchaAnswer(captcha.id, listOf("abcdef"))) }
        assertFalse(stuck is CaptchaWantedException)
        assertEquals("${site.address}/blockBypass.js", stuck.page)

        site.json("/replyThread.js", """{"status":"ok","data":7}""")
        assertEquals(Captcha.None, engine.captcha("b", 5))
        assertEquals(7L, engine.post(draft(), null).post)
    }

    @Test
    fun aPassFromTheSitesPageIsCompletedInTheApp() {
        thread(false)
        passes(3)
        val hash = Base64.getEncoder().encodeToString(hash(session, 3, 256))
        site.http().setCookie("bypass", "$id$session$hash", site.client.let { okhttp3.HttpUrl.Builder().scheme("http").host("localhost").build() })
        site.json("/blockBypass.js", """{"status":"ok","data":{"valid":true,"validated":false,"mode":2}}""")
        assertEquals(Captcha.None, lynx().captcha("b", 5))
        assertEquals("3", field(site.sent("/validateBypass.js").second, "code"))
    }

    @Test
    fun aBoardWithItsOwnCaptchaAsksForThatAfterThePass() {
        thread(true)
        captchas()
        passes(1)
        site.json("/blockBypass.js", """{"status":"ok","data":{"valid":false,"mode":2}}""")
        val engine = lynx()
        val pass = engine.captcha("b", 5) as Captcha.Text
        assertThrows(CaptchaWantedException::class.java) { engine.post(draft(), CaptchaAnswer(pass.id, listOf("abcdef"))) }
        assertFalse("POST /replyThread.js" in paths())

        site.json("/blockBypass.js", """{"status":"ok","data":{"valid":true,"validated":true,"mode":2}}""")
        site.json("/solveCaptcha.js", """{"status":"ok","data":null}""")
        site.json("/replyThread.js", """{"status":"ok","data":8}""")
        val second = engine.captcha("b", 5) as Captcha.Text
        assertNull(second.question)
        assertEquals(8L, engine.post(draft(), CaptchaAnswer(second.id, listOf("qwerty"))).post)
        assertEquals("qwerty", field(site.sent("/solveCaptcha.js").second, "answer"))
        assertEquals("c".repeat(112), field(site.sent("/replyThread.js").second, "captcha"))
    }

    @Test
    fun aWrongAnswerIsNoticedBeforeAnythingIsSent() {
        thread(true)
        captchas()
        site.json("/solveCaptcha.js", """{"status":"error","data":"Expired or incorrect captcha."}""", 500)
        val engine = lynx()
        val captcha = engine.captcha("b", 5) as Captcha.Text
        val error = assertThrows(CaptchaWantedException::class.java) { engine.post(draft(), CaptchaAnswer(captcha.id, listOf("wrong1"))) }
        assertEquals("Expired or incorrect captcha.", error.message)
        assertFalse("POST /replyThread.js" in paths())

        // The used one is forgotten first, or the site would send the same one again.
        engine.captcha("b", 5)
        val sent = site.sent("/captcha.js").first.getHeader("Cookie").orEmpty()
        assertFalse(sent, sent.contains("captchaid=c"))
    }

    @Test
    fun kohlchansExtraCheckOpensItsPage() {
        thread(false)
        captchas()
        site.json("/blockBypass.js", """{"status":"ok","data":{"valid":false,"mode":2}}""")
        site.json("/renewBypass.js", """{"status":"hashcash","data":null}""")
        val engine = lynx()
        val captcha = engine.captcha("b", 5) as Captcha.Text
        val error = assertThrows(PostRefusedException::class.java) { engine.post(draft(), CaptchaAnswer(captcha.id, listOf("abcdef"))) }
        assertEquals("${site.address}/addon.js/hashcash?action=get", error.page)
    }

    @Test
    fun termsAndChecksInTheWayOpenTheRightPage() {
        site.answer("/replyThread.js") { MockResponse().setResponseCode(302).setHeader("Location", "/.static/pages/disclaimer.html") }
        site.html("/.static/pages/disclaimer.html", "<title>Disclaimer</title>")
        val terms = assertThrows(PostRefusedException::class.java) { lynx().post(draft(), null) }
        assertEquals("${site.address}/.static/pages/disclaimer.html", terms.page)

        // 8chan's check looks like a harmless page, but says what it is.
        site.answer("/replyThread.js") {
            MockResponse().setHeader("X-PoWBlock-Status", "required").setBody("<html><form method=post>Wait</form></html>")
        }
        assertThrows(BrowserCheckException::class.java) { lynx().post(draft(), null) }

        // It answers posts differently, and the page to pass it on has to be one that shows when it's over.
        site.answer("/replyThread.js") { MockResponse().setResponseCode(403).setBody("<!DOCTYPE html><title>403 Proof of Work required</title>") }
        val check = assertThrows(BrowserCheckException::class.java) { lynx().post(draft(), null) }
        assertEquals("${site.address}/b/res/5.json", check.url)

        site.html("/replyThread.js", "<title>Something odd</title>")
        val odd = assertThrows(PostUnconfirmedException::class.java) { lynx().post(draft(), null) }
        assertTrue(odd.message!!, odd.message!!.contains("Something odd"))
    }

    @Test
    fun aBrokenConnectionIsNeverAnsweredWithASecondPost() {
        site.answer("/replyThread.js") { MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) }
        assertThrows(ConnectionBrokenException::class.java) { lynx().post(draft(), null) }
        assertEquals(1, paths().count { it == "POST /replyThread.js" })

        // Before the post itself it is certain that nothing was posted.
        thread(true)
        captchas()
        site.answer("/solveCaptcha.js") { MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) }
        val engine = lynx()
        val captcha = engine.captcha("b", 5) as Captcha.Text
        assertThrows(PostRefusedException::class.java) { engine.post(draft(), CaptchaAnswer(captcha.id, listOf("abcdef"))) }
        assertEquals(1, paths().count { it == "POST /replyThread.js" })
    }

    @Test
    fun catalogsAreInBumpOrder() {
        fun thread(id: Int, bump: String, pinned: Boolean = false) =
                """{"threadId":$id,"lastBump":"2026-12-$bump.000Z","pinned":$pinned,"creation":"2026-12-01T00:00:00.000Z"}"""
        site.json("/b/catalog.json", listOf(thread(4, "01T10:00:00"), thread(9, "03T09:59:59"), thread(2, "03T10:00:00"),
                thread(1, "01T00:00:00", true)).joinToString(",", "[", "]"))
        assertEquals(listOf(1L, 2L, 9L, 4L), lynx().catalog("b").map { it.no })
        // Without the times there is only the site's own order.
        site.json("/b/catalog.json", """[{"threadId":4},{"threadId":9},{"threadId":2,"lastBump":"2026"}]""")
        assertEquals(listOf(4L, 9L, 2L), lynx().catalog("b").map { it.no })
    }

    // ---- passwords

    @Test
    fun passwordsFitWhatEachSiteAllows() {
        fun sent(limit: String): String {
            site.html("/b/res/5.html", """<form name="post" action="/post.php"><textarea name="body"></textarea>
                <input type="text" name="password" $limit><input type="submit" name="post" value="New Reply"></form>""")
            site.json("/post.php", """{"redirect":"/b/res/5.html#6","id":6}""")
            val engine = VichanEngine(site.config(EngineType.VICHAN), site.http())
            engine.captcha("b", 5)
            engine.post(draft(), null)
            return field(site.sent("/post.php").second, "password")!!
        }
        assertEquals(longPassword.take(18), sent("maxlength=\"18\""))
        assertEquals(longPassword.take(12), sent("maxlength=\"12\""))
        assertEquals(longPassword.take(18), sent(""))

        site.json("/forms/board/b/post", """{"postId":6}""")
        JschanEngine(site.config(EngineType.JSCHAN), site.http()).post(draft(), null)
        assertEquals(longPassword.take(20), field(site.sent("/forms/board/b/post").second, "postpassword"))
    }

    // ---- captchas that only show up when they are wanted

    @Test
    fun aHiddenCaptchaIsShownOnceTheSiteWantsIt() {
        site.html("/b/res/5.html", """<script src="/main.js?v=1"></script><form name="post" action="/post.php"><textarea name="body"></textarea>
            <table><tr id="captcha" style="display: none;"><td><textarea name="captcha-response"></textarea><textarea name="captcha-form-id"></textarea></td></tr></table>
            <input type="submit" name="post" value="New Reply"></form>""")
        site.bytes("/main.js", "text/javascript", """x=hcaptcha.render(container,{sitekey:"2dae1350-7926-40b2-b59e-24a02272c072",callback:y})""".toByteArray())
        val engine = VichanEngine(site.config(EngineType.VICHAN), site.http())
        assertEquals(Captcha.None, engine.captcha("b", 5))
        cookie("/post.php", """{"error":"You look like a bot."}""", "captcha-required=1")
        assertThrows(PostRefusedException::class.java) { engine.post(draft(), null) }
        val widget = engine.captcha("b", 5) as Captcha.Widget
        assertEquals("2dae1350-7926-40b2-b59e-24a02272c072", widget.siteKey)
        site.json("/post.php", """{"redirect":"/b/res/5.html#6","id":6}""")
        engine.post(draft(), CaptchaAnswer(widget.provider.name, listOf("token")))
        val body = site.sent("/post.php").second
        assertEquals("token", field(body, "captcha-response"))
        assertEquals("token", field(body, "h-captcha-response"))
        assertEquals(8, field(body, "captcha-form-id")!!.length)
    }
}
