package com.emogoth.android.phone.mimi.site.engine

import com.emogoth.android.phone.mimi.fourchan.PostingProtocol
import com.emogoth.android.phone.mimi.site.DeletedPosts
import com.emogoth.android.phone.mimi.site.FourChanSite
import com.emogoth.android.phone.mimi.site.NotDeletableException
import com.emogoth.android.phone.mimi.site.PostDeletion
import com.emogoth.android.phone.mimi.site.RemovedSite
import com.emogoth.android.phone.mimi.site.Site
import com.google.gson.JsonParser
import com.mimireader.chanlib.models.ChanPost
import com.mimireader.chanlib.models.ChanThread
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.net.SocketTimeoutException

class DeletingTest {
    @get:Rule
    val site = FakeSite()

    private val password = "0123456789-abcdefghij-0123456789"

    /** The fields of a form that isn't sent in parts. */
    private fun fields(path: String): Map<String, String> {
        val url = "http://x/?${site.sent(path).second}".toHttpUrl()
        return url.queryParameterNames.associateWith { url.queryParameterValues(it).joinToString(",") }
    }

    private fun standIn() = site.client.newBuilder().addInterceptor { chain ->
        val own = site.address.toHttpUrl()
        val url = chain.request().url
        chain.proceed(chain.request().newBuilder().header("X-Host", url.host)
                .url(url.newBuilder().scheme("http").host(own.host).port(own.port).build()).build())
    }.build()

    // The way vichan shows a thread: one form around all posts, with a box for each.
    private fun thread(action: String) = """<html><form name="post" action="/post.php"><input name="password" maxlength="18"></form>
        <form name="postcontrols" action="$action" method="post"><input type="hidden" name="board" value="b" />
        <input type="hidden" name="file_single" /><input type="checkbox" class="delete" name="delete_10" /><input type="checkbox" class="delete" name="delete_11" />
        <input type="checkbox" name="file" /><input type="password" name="password" maxlength="18" />
        <input type="submit" name="delete" value="Delete" /><input type="submit" name="report" value="Report" /></form></html>"""

    private fun vichan() = VichanEngine(site.config(EngineType.VICHAN), site.http())

    @Test
    fun vichanGetsOnlyTheOnePost() {
        site.html("/b/res/10.html", thread("/other.php"))
        site.json("/other.php", """{"success":true}""")
        val engine = vichan()
        engine.delete("b", 10, 11, engine.passwords(password).first(), null)
        assertEquals("never another post, a report, or just the file", mapOf("board" to "b", "delete_11" to "on",
                "password" to password.take(18), "delete" to "Delete", "json_response" to "1"), fields("/other.php"))
        assertEquals("${site.address}/b/res/10.html", site.sent("/other.php").first.getHeader("Referer"))
    }

    @Test
    fun vichanStillDeletesWhenItsPageCantBeRead() {
        site.json("/post.php", """{"success":true}""")
        vichan().delete("b", 10, 11, "p", null)
        assertEquals("on", fields("/post.php")["delete_11"])
    }

    @Test
    fun vichansAnswersAreToldApart() {
        site.html("/b/res/10.html", thread("/post.php"))
        fun <T : Throwable> says(type: Class<T>, answer: () -> Unit): T {
            answer()
            return assertThrows(type) { vichan().delete("b", 10, 11, "p", null) }
        }
        says(WrongPasswordException::class.java) { site.json("/post.php", """{"error":"Wrong password\u2026"}""") }
        says(WrongPasswordException::class.java) { site.json("/post.php", """{"error":"Неверный пароль"}""") }
        says(WrongPasswordException::class.java) { site.html("/post.php", "<header><h1>Error</h1></header><h2>Wrong password. Your password might have changed since you made that post.</h2>") }
        val early = says(PostRefusedException::class.java) { site.json("/post.php", """{"error":"You'll have to wait another 5 seconds before deleting that."}""") }
        assertFalse(early is WrongPasswordException)
        says(PostRefusedException::class.java) { site.json("/post.php", """{"error":"Post deletion is not allowed!"}""") }
        // Back on the board, which has a heading of its own that is no error.
        says(DeletionUnclearException::class.java) { site.html("/post.php", "<h1>/b/</h1><h2>Welcome</h2>" + thread("/post.php")) }
        says(DeletionUnclearException::class.java) { site.html("/post.php", "<html>Bad gateway</html>", 502) }
    }

    @Test
    fun eightKunHasAnAddressOfItsOwn() {
        site.html("/b/res/10.html", thread("/delete_post.php"))
        site.json("/delete_post.php", """{"success":true}""")
        val engine = VichanEngine(SiteConfig("8kun.top", EngineType.VICHAN, "https://8kun.top"), SiteHttp(standIn(), "8kun.top", "https://8kun.top"))
        engine.delete("b", 10, 11, "p", null)
        assertEquals("sys.8kun.top", site.sent("/delete_post.php").first.getHeader("X-Host"))
        assertEquals("on", fields("/delete_post.php")["delete_11"])
    }

    @Test
    fun lynxChanSaysOkToAWrongPasswordToo() {
        val engine = LynxChanEngine(site.config(EngineType.LYNXCHAN), site.http())
        site.json("/contentActions.js", """{"status":"ok","data":{"removedThreads":0,"removedPosts":1}}""")
        engine.delete("b", 10, 11, engine.passwords(password).single(), null)
        val body = site.sent("/contentActions.js").second
        assertEquals(listOf("delete", password.take(8), "true"), listOf("action", "password", "b-10-11").map { field(body, it) })
        assertNull("not the whole thread", field(body, "b-10"))

        engine.delete("b", 10, 10, "p", null)
        assertEquals("true", field(site.sent("/contentActions.js").second, "b-10"))

        site.json("/contentActions.js", """{"status":"ok","data":{"removedThreads":0,"removedPosts":0}}""")
        assertThrows(WrongPasswordException::class.java) { engine.delete("b", 10, 11, "p", null) }
        site.json("/contentActions.js", """{"status":"error","data":"Flood detected, wait 5 more seconds"}""")
        assertFalse(assertThrows(PostRefusedException::class.java) { engine.delete("b", 10, 11, "p", null) } is WrongPasswordException)
    }

    @Test
    fun endchanGetsItsOlderKindOfRequest() {
        val engine = LynxChanEngine(SiteConfig("endchan.net", EngineType.LYNXCHAN, "https://endchan.net"), SiteHttp(standIn(), "endchan.net", "https://endchan.net"))
        site.json("/.api/deleteContent", """{"status":"ok","data":{"removedThreads":0,"removedPosts":1}}""")
        engine.delete("b", 10, 11, "p", null)
        val sent = JsonParser.parseString(site.sent("/.api/deleteContent").second).asJsonObject.getAsJsonObject("parameters")
        val posting = sent.getAsJsonArray("postings").single().asJsonObject
        assertEquals(listOf("b", "10", "11"), listOf("board", "thread", "post").map { posting[it].asString })
        assertEquals("p", sent["password"].asString)
        engine.delete("b", 10, 10, "p", null)
        assertFalse(site.sent("/.api/deleteContent").second.contains("\"post\""))
    }

    @Test
    fun jschanWantsACaptchaOnlyWhereItAllowsDeleting() {
        val engine = JschanEngine(site.config(EngineType.JSCHAN), site.http())
        site.json("/b/settings.json", """{"captchaMode":0,"userPostDelete":false}""")
        assertThrows(PostRefusedException::class.java) { engine.deleteCaptcha("b", 10) }
        assertTrue("asked too early", site.requests.none { it.path == "/captcha" })

        site.json("/forms/board/b/actions", """{"title":"Success","messages":["Deleted 1 post"]}""")
        engine.delete("b", 10, 11, engine.passwords(password).first(), CaptchaAnswer("", listOf("1", "4")))
        assertEquals(mapOf("checkedposts" to "11", "delete" to "1", "postpassword" to password.take(20), "captcha" to "1,4"),
                fields("/forms/board/b/actions"))
        site.json("/forms/board/b/actions", """{"title":"Forbidden","error":"Password did not match any selected posts"}""", 403)
        assertThrows(WrongPasswordException::class.java) { engine.delete("b", 10, 11, "p", null) }
        site.json("/forms/board/b/actions", """{"title":"Forbidden","message":"Incorrect captcha answer"}""", 403)
        assertThrows(CaptchaWantedException::class.java) { engine.delete("b", 10, 11, "p", null) }
    }

    @Test
    fun futabaAnswersInItsOwnWay() {
        val engine = FutabaEngine(site.config(EngineType.FUTABA), site.http())
        site.html("/b/futaba.php", "ok")
        engine.delete("b", 10, 11, engine.passwords(password).first(), null)
        assertEquals(mapOf("responsemode" to "ajax", "pwd" to password.take(8), "onlyimgdel" to "", "11" to "delete", "mode" to "usrdel"), fields("/b/futaba.php"))
        site.answer("/b/futaba.php") {
            MockResponse().setBody(okio.Buffer().write("該当記事が見つからないかパスワードが間違っています".toByteArray(FutabaEngine.JAPANESE)))
        }
        assertThrows(WrongPasswordException::class.java) { engine.delete("b", 10, 11, "p", null) }
    }

    @Test
    fun fourChansPagesAreToldApart() {
        PostingProtocol.checkDeleted(200, "<html><head><title>Updating index...</title></head><body></body></html>")
        fun error(text: String) = "<html><body><span id=\"errmsg\" style=\"color: red;\">$text</span></body></html>"
        assertThrows(WrongPasswordException::class.java) { PostingProtocol.checkDeleted(200, error("Error: Password incorrect.")) }
        assertFalse(assertThrows(PostRefusedException::class.java) {
            PostingProtocol.checkDeleted(200, error("Error: You must wait longer before deleting this post."))
        } is WrongPasswordException)
        assertThrows(PostRefusedException::class.java) { PostingProtocol.checkDeleted(200, "<title>4chan - Banned</title>") }
        assertThrows(PostRefusedException::class.java) { PostingProtocol.checkDeleted(403, "<title>Just a moment...</title>") }
        assertThrows(DeletionUnclearException::class.java) { PostingProtocol.checkDeleted(200, "<title>4chan</title>") }
        assertThrows(DeletionUnclearException::class.java) { PostingProtocol.checkDeleted(502, "") }
    }

    @Test
    fun onlyOfferedWhereItIsPossible() {
        assertTrue(FourChanSite().canDelete)
        assertFalse(RemovedSite("x").canDelete)
        for (type in EngineType.values()) {
            assertEquals("$type", type != EngineType.DVACH, SiteDetector.create(site.config(type), site.http()).canDelete)
        }
    }

    // ---- the steps in between

    /** A site that takes note of the passwords it gets. Everything else about it is empty. */
    private class Pretend(private val asks: Captcha = Captcha.None, private val answers: (String) -> Unit,
                          private val empty: Site = RemovedSite("pretend.test")) : Site() {
        val tried = ArrayList<String>()
        override val id = empty.id
        override val name = empty.name
        override fun connector(client: okhttp3.OkHttpClient) = empty.connector(client)
        override fun commentParser() = empty.commentParser()
        override fun mediaUrl(boardName: String, post: ChanPost) = ""
        override fun thumbnailUrl(boardName: String, post: ChanPost) = ""
        override fun savedThumbnailUrl(boardName: String, savedName: String) = ""
        override fun spoilerUrl(boardName: String, post: ChanPost) = ""
        override fun flagUrl(post: ChanPost): String? = null
        override fun threadUrl(boardName: String, threadId: Long) = ""
        override fun boardUrl(boardName: String) = ""
        override fun postUrl(boardName: String, threadId: Long, postId: Long) = ""
        override fun reportUrl(boardName: String, threadId: Long, postId: Long) = ""
        override fun passwords(full: String) = listOf("short", "long")
        override fun deleteCaptcha(boardName: String, threadId: Long) = asks
        override fun delete(boardName: String, threadId: Long, postId: Long, password: String, answer: CaptchaAnswer?) {
            tried += password
            answers(password)
        }
    }

    private fun posts(vararg numbers: Long) = numbers.map { ChanPost().apply { no = it } }
    private fun deletion(site: Site, postId: Long = 11, load: () -> List<ChanPost> = { posts(10, 11, 12) }) =
            PostDeletion(site, "b", 10, postId, "x", load = load, pause = {})

    @Test
    fun triesTheOtherFormOfThePassword() {
        val site = Pretend(answers = { if (it == "short") throw WrongPasswordException("no") })
        val deletion = deletion(site)
        deletion.captcha()
        assertTrue(deletion.run(null))
        assertEquals(listOf("short", "long"), site.tried)
        val never = Pretend(answers = { throw WrongPasswordException("Wrong password") })
        assertTrue(assertThrows(NotDeletableException::class.java) { deletion(never).run(null) }.message!!.contains("Wrong password"))
        assertTrue("it was gone already", deletion(never) { posts(10, 12) }.run(null))
    }

    @Test
    fun oneCaptchaIsForOnePassword() {
        val site = Pretend(Captcha.Text("", null, "?", 0), { if (it == "short") throw WrongPasswordException("no") })
        val deletion = deletion(site)
        deletion.captcha()
        assertFalse("another captcha first", deletion.run(CaptchaAnswer("", listOf("a"))))
        assertEquals(listOf("short"), site.tried)
        assertTrue(deletion.run(CaptchaAnswer("", listOf("b"))))
    }

    @Test
    fun aLostAnswerIsSettledByLookingAtTheThread() {
        val lost = Pretend(answers = { throw SocketTimeoutException() })
        assertTrue(deletion(lost) { posts(10, 12) }.run(null))
        assertThrows(SocketTimeoutException::class.java) { deletion(lost).run(null) }
        assertThrows("maybe a copy from before the post", SocketTimeoutException::class.java) { deletion(lost) { posts(10) }.run(null) }
        assertThrows("nothing could be seen", SocketTimeoutException::class.java) { deletion(lost) { throw SocketTimeoutException() }.run(null) }
        val refused = Pretend(answers = { throw PostRefusedException("wait longer") })
        assertThrows(PostRefusedException::class.java) { deletion(refused).run(null) }
        assertEquals("a refusal isn't repeated", 1, refused.tried.size)
    }

    @Test
    fun anOlderCopyDoesntBringItBack() {
        DeletedPosts.add("b@gone.test", 11)
        fun left(board: String, vararg numbers: Long) = DeletedPosts.leaveOut(ChanThread(board, 10, ArrayList(posts(*numbers)))).posts.map { it.no }
        assertEquals(listOf(10L, 12L), left("b@gone.test", 10, 11, 12))
        assertEquals("another board", listOf(10L, 11L), left("c@gone.test", 10, 11))
        DeletedPosts.add("b@gone.test", 10)
        assertEquals("the thread can still be read", listOf(10L), left("b@gone.test", 10))
    }
}
