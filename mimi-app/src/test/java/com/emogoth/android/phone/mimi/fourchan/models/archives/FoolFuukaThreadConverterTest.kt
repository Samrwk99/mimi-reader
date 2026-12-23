package com.emogoth.android.phone.mimi.fourchan.models.archives

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import org.junit.Assert.assertEquals
import org.junit.Test

class FoolFuukaThreadConverterTest {
    private fun post(num: Int, comment: String, media: String = "null") = """{"num":"$num","thread_num":"100","timestamp":1,
        "locked":"0","sticky":"0","name":"Anonymous","title":null,"comment_processed":${Gson().toJson(comment)},"media":$media}"""

    private fun media(original: String, remote: String) = """{"media_filename":"$original","media_orig":"$remote",
        "media_link":"https://archive.test/$remote","thumb_link":"https://archive.test/thumb.jpg",
        "preview_h":"1","preview_w":"1","media_w":"1","media_h":"1","media_size":"5"}"""

    private fun convert(op: String, reply: String) = Gson().fromJson<Map<String, FoolFuukaPosts>>(
            """{"100":{"op":$op,"posts":{"101":$reply}}}""",
            object : TypeToken<Map<String, FoolFuukaPosts>>() {}.type
    ).let { FoolFuukaThreadConverter(it).toArchivedThread("g", 100, "Archive", "archive.test").posts }

    @Test
    fun filesKeepTheirUniqueServerName() {
        val posts = convert(
                post(100, "", media("image.png", "1712345678901234.png")),
                post(101, "", media("image.png", "1712345678905678.png")))

        assertEquals(listOf("1712345678901234", "1712345678905678"), posts.map { it.tim })
        assertEquals("image", posts[0].filename)
        assertEquals(".png", posts[0].ext)
    }

    @Test
    fun everyQuoteLinkIsKept() {
        val link = { id: Int -> "<a href=\"https://archive.test/g/thread/100/#$id\" class=\"backlink\" data-function=\"highlight\" data-backlink=\"true\" data-board=\"g\" data-post=\"$id\">&gt;&gt;$id</a>" }
        val posts = convert(post(100, "x"), post(101, link(100) + "<br />\n" + link(99) + "<br />\n" + link(98)))

        assertEquals(3, Regex("class=\"quotelink\">").findAll(posts[1].com.toString()).count())
    }
}
