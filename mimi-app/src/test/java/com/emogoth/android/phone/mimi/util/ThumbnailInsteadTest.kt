package com.emogoth.android.phone.mimi.util

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ThumbnailInsteadTest {
    private val links = "<a href='/x'>x</a>".repeat(9)

    private fun answer(url: String, code: Int, type: String, body: String) = Response.Builder()
            .request(Request.Builder().url(url).build()).protocol(Protocol.HTTP_1_1).code(code).message("x")
            .header("Content-Type", type).body(body.toResponseBody(type.toMediaType())).build()

    private fun gone(response: Response, asked: String = response.request.url.toString()) = MediaPageException.of(response, asked)?.gone

    @Test
    fun everyKindOfSiteHasThumbnailsToShow() {
        for ((thumb, file) in listOf(
                "https://i.4cdn.org/g/1700000000000s.jpg" to "https://i.4cdn.org/g/1700000000000.webm", // 4chan
                "https://nerv.8kun.top/file_store/thumb/aa67eb.png" to "https://nerv.8kun.top/file_store/aa67eb.png", // vichan
                "https://leftypol.org/leftypol/thumb/1761866746193.webp" to "https://leftypol.org/leftypol/src/1761866746193.pdf",
                "https://chan.test/audio/thumb/17.png" to "https://chan.test/audio/src/17.png",
                "https://kohlchan.net/.media/t_d1abec2f.png" to "https://kohlchan.net/.media/d1abec2f.mp4", // LynxChan
                "https://endchan.net/.media/t_9a10cad9-imagewebp" to "https://endchan.net/.media/9a10cad9-imagewebp.webp",
                "https://trashchan.xyz/file/thumb/515e2abf.png" to "https://trashchan.xyz/file/515e2abf.png", // jschan
                "https://may.2chan.net/b/thumb/1700000000000s.jpg" to "https://may.2chan.net/b/src/1700000000000.png", // Futaba
                "https://2ch.org/b/thumb/339452169/17984834597680749898s.jpg" to "https://2ch.org/b/src/339452169/17984834597680749898.jpg" // Dvach
        )) assertTrue(thumb, ThumbnailInstead.isUseful(thumb, file))
    }

    @Test
    fun stockPicturesAndNoThumbnailDontCount() {
        val file = "https://chan.test/b/src/17.mp3"
        for (thumb in listOf(null, "", file, "https://endchan.net/genericThumb.png", "https://endchan.net/audioGenericThumb.png",
                "https://endchan.net/spoiler.png", "https://chan.test/static/file.png", "https://chan.test/.static/images/x.png",
                "https://chan.test/b/custom.spoiler", "https://chan.test/file/spoiler.png", "https://chan.test/static/deleted.png")) {
            assertFalse("$thumb", ThumbnailInstead.isUseful(thumb, file))
        }
    }

    @Test
    fun theNameSaysThatItIsAThumbnailAndWhatKind() {
        assertEquals("my cat (thumbnail).jpg", ThumbnailInstead.nameFor("my cat.webm", File("x_thumbnail.jpg")))
        assertEquals("a.b (thumbnail).webp", ThumbnailInstead.nameFor("a.b.png", File("x.webp")))
        assertEquals("noending (thumbnail).png", ThumbnailInstead.nameFor("noending", File("x.png")))
        fun kind(vararg bytes: Int) = ThumbnailInstead.endingOf(bytes.map { it.toByte() }.toByteArray())
        assertEquals("jpg", kind(0xff, 0xd8, 0xff, 0xe0))
        assertEquals("png", kind(0x89, 0x50, 0x4e, 0x47, 0x0d))
        assertEquals("webp", ThumbnailInstead.endingOf("RIFF1234WEBPVP8 ".toByteArray()))
        assertNull(ThumbnailInstead.endingOf("<html><head>".toByteArray()))
        assertNull(kind())
    }

    @Test
    fun recognisesTheWaysSitesSayThatAFileIsGone() {
        val file = "https://chan.test/b/src/17.png"
        assertEquals("sent to the front page", true, gone(answer("https://chan.test/", 200, "text/html; charset=UTF-8", "<html>hi"), file))
        assertEquals("a page that says so", true, gone(answer(file, 200, "text/html", "<title>404 Not Found</title>")))
        assertEquals("one of the site's own pages", true, gone(answer(file, 200, "text/html", "<html>$links")))
        assertEquals("a picture that says so", true, gone(answer("https://chan.test/static/404.png", 200, "image/png", "x"), file))
        assertEquals("said as data", true, gone(answer(file, 200, "application/json", "{\"error\":\"File not found\"}")))
        assertEquals("a file store", true, gone(answer(file, 403, "application/xml", "<Error><Code>AccessDenied</Code></Error>")))
        assertTrue(MediaDownloadHttpException(404, file).isFileGone())
        assertTrue(MediaDownloadHttpException(410, file).isFileGone())
    }

    @Test
    fun troubleThatMayPassIsNotAMissingFile() {
        val file = "https://chan.test/b/src/17.png"
        assertNull("the file", gone(answer(file, 200, "image/png", "x")))
        assertNull("moved to another host", gone(answer("https://cdn.test/17.png", 200, "image/png", "x"), file))
        assertNull(gone(answer(file, 200, "application/octet-stream", "x")))
        assertNull("really a page", gone(answer("https://chan.test/b/src/17.html", 200, "text/html", "404")))
        assertEquals("a browser check", false, gone(answer(file, 200, "text/html", "<html><title>Just a moment...</title>")))
        assertEquals("nobody knows", false, gone(answer(file, 200, "text/html", "<html>Hello")))
        assertNull(gone(answer(file, 403, "text/html", "<html>no")))
        for (code in listOf(403, 429, 500, 503)) assertFalse(MediaDownloadHttpException(code, file).isFileGone())
        assertFalse(MediaPageException(false, file).mayPass())
    }
}
