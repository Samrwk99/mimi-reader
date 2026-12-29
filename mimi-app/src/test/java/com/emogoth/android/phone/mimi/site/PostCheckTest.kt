package com.emogoth.android.phone.mimi.site

import com.emogoth.android.phone.mimi.fourchan.PostingProtocol
import com.emogoth.android.phone.mimi.site.engine.CaptchaWantedException
import com.emogoth.android.phone.mimi.site.engine.PostRefusedException
import com.emogoth.android.phone.mimi.site.engine.PostUnconfirmedException
import com.mimireader.chanlib.models.ChanPost
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class PostCheckTest {
    private val long = "I have been using this one for years, never had a problem"

    private fun post(number: Long, text: String?, file: SentFile? = null) = ChanPost().apply {
        no = number
        com = text
        time = System.currentTimeMillis() / 1000
        if (file != null) {
            filename = file.title; ext = file.ending; fsize = file.size.toInt(); md5 = file.md5; tim = "1"
        }
    }

    private fun sent(text: String, vararg files: SentFile) = PostAttempt("g", 10, "", text, files.toList(), 100)
    private fun find(attempt: PostAttempt, vararg posts: ChanPost, mine: List<Long> = emptyList()) = PostCheck.find(attempt, posts.toList(), mine)

    @Test
    fun aLongTextIsRecognisedThroughTheSitesOwnMarkup() {
        val text = ">>55\n>quoted <this>\n$long [spoiler]really[/spoiler]"
        val shown = "<a href=\"#p55\" class=\"quotelink\">&gt;&gt;55</a><br><span class=\"quote\">&gt;quoted &lt;this&gt;</span><br>I have been using this one for ye<wbr>ars, never had a problem <s>really</s>"
        val found = find(sent(text), post(101, "something else"), post(103, shown), post(104, "me too"))!!
        assertEquals(103, found.post.no)
        assertTrue(found.certain)
    }

    @Test
    fun onlyNewPostsOfOthersCount() {
        assertNull("was there before", find(sent(long), post(99, long)))
        assertNull("the user's earlier one", find(sent(long), post(103, long), mine = listOf(103)))
        assertNull(find(sent(long), post(103, "nothing like it at all, really")))
        val attempt = sent("lol")
        attempt.notMine += 104
        assertNull(find(attempt, post(104, "lol")))
    }

    @Test
    fun aTextOthersCouldWriteIsOnlyMaybeTheUsers() {
        assertFalse(find(sent("lol"), post(103, "lol"))!!.certain)
        assertFalse(find(sent(">>55\nbased"), post(103, "&gt;&gt;55<br>based"))!!.certain)
        assertFalse("a swapped word", find(sent("$long smh"), post(103, "$long baka"))!!.certain)
        assertFalse("sent with a picture, there without", find(sent(long, SentFile("a.png", 5, "x")), post(103, long))!!.certain)
    }

    @Test
    fun aFileSettlesIt() {
        val file = SentFile("my cat.jpg", 5000, "abc==")
        assertTrue(find(sent("lol", file), post(103, "lol", file))!!.certain)
        assertTrue("no text at all", find(sent("", file), post(103, null, file))!!.certain)
        assertTrue("the site changed the file", find(sent("lol", file), post(103, "lol", SentFile("my cat.jpg", 4000, "def==")))!!.certain)
        assertFalse("only the name", find(sent("", file), post(103, null, SentFile("my cat.jpg", 4000, "def==")))!!.certain)
        assertNull(find(sent("", file), post(103, null, SentFile("dog.png", 1, "z"))))
    }

    @Test
    fun looksAgainUntilItShowsUp() {
        var asked = 0
        val waited = ArrayList<Long>()
        val check = PostCheck({ if (++asked < 3) emptyList() else listOf(post(103, long)) }, { emptyList() }, { waited += it })
        val receipt = check.settle(sent(long))
        assertEquals(10L to 103L, receipt.thread to receipt.post)
        assertEquals(listOf(2000L, 4000L, 8000L), waited)
    }

    @Test
    fun saysWhatIsKnownWhenItDoesNot() {
        fun settle(load: () -> List<ChanPost>) = PostCheck({ load() }, { emptyList() }, {}).settle(sent("lol"))
        assertThrows(NotPostedException::class.java) { settle { listOf(post(103, "hi")) } }
        assertThrows(PostUncheckedException::class.java) { settle { throw RuntimeException(SocketTimeoutException()) } }
        assertEquals(103L, assertThrows(PostLookalikeException::class.java) { settle { listOf(post(103, "lol")) } }.receipt.post)
        // The thread is gone, so the post can't be in it.
        assertThrows(NotPostedException::class.java) { settle { throw HttpException(Response.error<Any>(404, "".toResponseBody())) } }
        assertThrows(PostUncheckedException::class.java) { settle { throw HttpException(Response.error<Any>(503, "".toResponseBody())) } }
    }

    @Test
    fun knowsWhichFailuresAreClear() {
        for (clear in listOf(PostRefusedException("You are banned"), CaptchaWantedException("captcha"), UnknownHostException(),
                java.net.ConnectException(), IllegalArgumentException("CAPTCHA expired"))) assertFalse("$clear", PostCheck.mayHaveArrived(clear))
        for (unclear in listOf(SocketTimeoutException(), IOException("stream was reset"), PostUnconfirmedException())) assertTrue("$unclear", PostCheck.mayHaveArrived(unclear))
        assertTrue(PostCheck.soundsRepeated(PostRefusedException("Error: You must wait longer before posting a duplicate reply.")))
        assertFalse(PostCheck.soundsRepeated(PostRefusedException("You are banned")))
    }

    @Test
    fun aBusy4chanServerIsUnclearAndARefusalIsNot() {
        fun parse(code: Int, body: String) = PostingProtocol.parseResponse(
                if (code == 200) Response.success(body.toResponseBody()) else Response.error(code, body.toResponseBody()))
        assertThrows(PostUnconfirmedException::class.java) { parse(504, "<html>Gateway timeout</html>") }
        assertThrows(PostUnconfirmedException::class.java) { parse(200, "<html></html>") }
        assertThrows(PostRefusedException::class.java) { parse(200, "<span id=\"errmsg\">Error: Duplicate file exists.</span>") }
        assertThrows(PostRefusedException::class.java) { parse(403, "no") }
    }
}
