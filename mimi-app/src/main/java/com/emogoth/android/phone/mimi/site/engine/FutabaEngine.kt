package com.emogoth.android.phone.mimi.site.engine

import com.emogoth.android.phone.mimi.fourchan.PostingProtocol
import com.emogoth.android.phone.mimi.site.TextRules
import com.google.gson.JsonObject
import com.mimireader.chanlib.models.ChanBoard
import com.mimireader.chanlib.models.ChanPost
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.nio.charset.Charset

/**
 * 2chan.net, the Japanese board 4chan grew from. Its boards are spread over several servers, so a
 * board is named after both: "may.b" is https://may.2chan.net/b/. Replies come as data, but the
 * catalog and the first post only exist as web pages in an old Japanese encoding.
 */
class FutabaEngine(config: SiteConfig, http: SiteHttp) : SiteEngine(config, http) {
    override val rules: TextRules get() = TextRules.FUTABA

    override fun boards(): List<ChanBoard> = boardLinks(http.page(http.url("bbsmenu.html"), JAPANESE))

    override fun catalog(board: String): List<ChanPost> {
        val address = base(board)
        // Columns, rows and the length of the text under each picture.
        http.setCookie("cxyl", "14x20x60x0x0", address)
        val page = http.page(address.newBuilder().addPathSegment("futaba.php").addQueryParameter("mode", "cat")
                .addQueryParameter("guid", "on").build(), JAPANESE)
        return readCatalog(page)
    }

    override fun thread(board: String, threadId: Long): List<ChanPost> {
        val page = http.page(threadUrl(board, threadId).toHttpUrl(), JAPANESE)
        val first = readFirstPost(page, threadId) ?: return emptyList()
        val replies = http.json(base(board).newBuilder().addPathSegment("futaba.php").addQueryParameter("mode", "json")
                .addQueryParameter("res", threadId.toString()).build()).asObjectOrNull()
        val posts = replies?.obj("res")?.entrySet().orEmpty()
                .mapNotNull { (number, value) -> value.asObjectOrNull()?.let { reply(board, number.toLongOrNull() ?: 0, threadId, it) } }
                .sortedBy { it.no }
        first.replies = posts.size
        first.images = posts.count { it.tim != null }
        return listOf(first) + posts
    }

    override fun boardUrl(board: String): String = base(board).newBuilder().addPathSegment("futaba.htm").build().toString()

    override fun threadUrl(board: String, threadId: Long): String =
            base(board).newBuilder().addPathSegment("res").addPathSegment("$threadId.htm").build().toString()

    /** "https://may.2chan.net/b" for "may.b". */
    private fun base(board: String): HttpUrl {
        val server = board.substringBefore('.')
        val site = config.address.toHttpUrl()
        val host = if (site.host.startsWith("www.")) "$server.${site.host.removePrefix("www.")}" else site.host
        return site.newBuilder().host(host).addPathSegment(board.substringAfter('.')).build()
    }

    private fun reply(board: String, number: Long, threadId: Long, json: JsonObject): ChanPost? {
        if (number <= 0) return null
        val post = ChanPost()
        post.no = number
        post.resto = threadId.toInt()
        // The date can end with an ID or an address on boards that show them.
        val date = json.text("now")
        post.time = futabaSeconds(date?.take(DATE_LENGTH))
        post.name = plain(json.text("name")).ifEmpty { "としあき" }
        post.id = json.text("id")?.substringAfter("ID:")
        post.email = json.text("email")
        post.sub = json.text("sub")?.takeUnless { it == NO_SUBJECT }
        post.com = json.text("com")
        val source = json.text("src")
        val ext = json.text("ext")
        if (source != null && ext != null) {
            val site = base(board)
            SiteFiles.attach(post, listOf(SiteFile(site.resolve(source).toString(),
                    json.text("thumb")?.let { site.resolve(it).toString() }.orEmpty(), json.text("tim").orEmpty(), ext,
                    json.int("fsize"), 0, 0, json.int("w"), json.int("h"))))
        } else {
            SiteFiles.attach(post, emptyList())
        }
        return post
    }

    // ---- posting

    private class Form(val board: String, val threadId: Long, val url: String, val fields: Map<String, String>)

    @Volatile
    private var form: Form? = null

    override fun maxFiles(board: String, threadId: Long): Int = 1

    override fun captcha(board: String, threadId: Long): Captcha {
        val url = formUrl(board, threadId)
        val element = http.page(url.toHttpUrl(), JAPANESE).selectFirst("form#fm, form[action*=futaba.php][enctype]")
                ?: return Captcha.Page(url)
        val fields = LinkedHashMap<String, String>()
        element.select("input[type=hidden][name]").forEach { fields[it.attr("name")] = it.`val`() }
        form = Form(board, threadId, url, fields)
        return Captcha.None
    }

    override fun post(draft: Draft, answer: CaptchaAnswer?): PostingProtocol.Receipt {
        val form = this.form?.takeIf { it.board == draft.board && it.threadId == draft.threadId }
                ?: throw refused(draft.board, "The reply form is out of date. Please try again.")
        this.form = null
        val fields = LinkedHashMap(form.fields)
        fields["mode"] = "regist"
        fields["resto"] = draft.threadId.takeIf { it > 0 }?.toString().orEmpty()
        if (draft.threadId <= 0) fields.remove("resto")
        fields["name"] = draft.name
        fields["email"] = draft.email
        fields["sub"] = draft.subject
        fields["com"] = draft.comment
        fields["pwd"] = draft.password.take(MAX_PASSWORD)
        fields["responsemode"] = "ajax"
        fields["js"] = "on"

        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
        fields.forEach { (name, value) ->
            // The site reads every field in its own encoding, whatever the request says.
            body.addPart(Headers.headersOf("Content-Disposition", "form-data; name=\"$name\""),
                    encode(value).toRequestBody(null))
        }
        draft.files.firstOrNull()?.let { body.addFormDataPart("upfile", it.name, it.asRequestBody(mimeType(it.name).toMediaTypeOrNull())) }
        val url = base(draft.board).newBuilder().addPathSegment("futaba.php").addQueryParameter("guid", "on").build()
        return receipt(draft, http.send(url, body.build(), form.url, charset = JAPANESE))
    }

    /** Characters the old encoding lacks are sent as number codes, the way a browser does it. */
    private fun encode(value: String): ByteArray {
        val encoder = JAPANESE.newEncoder()
        val text = StringBuilder()
        var index = 0
        while (index < value.length) {
            val code = value.codePointAt(index)
            val length = Character.charCount(code)
            val part = value.substring(index, index + length)
            if (encoder.canEncode(part)) text.append(part) else text.append("&#").append(code).append(';')
            index += length
        }
        return text.toString().toByteArray(JAPANESE)
    }

    private fun receipt(draft: Draft, reply: Reply): PostingProtocol.Receipt {
        val json = reply.json.asObjectOrNull()
        if (json != null) {
            val number = json.long("thisno")
            if (json.text("status") == "ok" && number > 0) {
                return PostingProtocol.Receipt(draft.threadId.takeIf { it > 0 } ?: number, number)
            }
            throw refused(draft.board, json.text("reason") ?: json.text("status"))
        }
        val text = plain(reply.text)
        if (reply.code >= 500) throw unclear(draft.board, reply)
        if (reply.code != 200) throw refused(draft.board, text.take(300).ifEmpty { "The site answered with error ${reply.code}" })
        // "ok" alone is how older boards confirm, without saying which number the post got.
        if (text.isEmpty() || text == "ok" || text.contains("書きこみました")) throw PostUnconfirmedException()
        throw refused(draft.board, text.take(300))
    }

    // ---- deleting

    // The form on the site's own page takes a few more characters than it says.
    override fun passwords(full: String): List<String> = listOf(full.take(MAX_PASSWORD), full.take(MAX_FORM_PASSWORD)).distinct()

    override fun delete(board: String, threadId: Long, postId: Long, password: String, answer: CaptchaAnswer?) {
        val url = base(board).newBuilder().addPathSegment("futaba.php").addQueryParameter("guid", "on").build()
        val body = FormBody.Builder().add("responsemode", "ajax").add("pwd", password).add("onlyimgdel", "")
                .add(postId.toString(), "delete").add("mode", "usrdel").build()
        val reply = http.send(url, body, threadUrl(board, threadId), charset = JAPANESE, repeatable = true)
        val text = plain(reply.text)
        if (text == "ok") return
        if (text.isEmpty() || reply.code >= 500) throw DeletionUnclearException()
        throw notDeleted(board, text.take(300))
    }

    companion object {
        /** Windows' version of Shift_JIS, which has the extra characters people really use. */
        internal val JAPANESE: Charset = try {
            Charset.forName("windows-31j")
        } catch (e: IllegalArgumentException) {
            Charset.forName("Shift_JIS")
        }
        private const val DATE_LENGTH = 20
        private const val MAX_PASSWORD = 8
        private const val MAX_FORM_PASSWORD = 12
        private const val NO_SUBJECT = "無念"
        private val BOARD_ADDRESS = Regex("^/([^/]+)/futaba\\.htm$")
        private val THREAD_LINK = Regex("res/(\\d+)\\.htm")
        private val FILE_SIZE = Regex("\\((\\d+)\\s*B\\)")

        internal fun boardLinks(menu: Document): List<ChanBoard> {
            val boards = LinkedHashMap<String, ChanBoard>()
            for (link in menu.select("a[href]")) {
                val url = link.absUrl("href").toHttpUrlOrNull() ?: continue
                val directory = BOARD_ADDRESS.find(url.encodedPath)?.groupValues?.get(1) ?: continue
                val server = url.host.removeSuffix(".2chan.net")
                if (server == url.host || server.contains('.')) continue
                val name = "$server.$directory"
                if (name !in boards) boards[name] = ChanBoard().also {
                    it.name = name
                    it.title = link.text().trim().ifEmpty { "/$name/" }
                    it.wsBoard = 0
                }
            }
            return boards.values.toList()
        }

        internal fun readCatalog(page: Document): List<ChanPost> {
            return page.select("#cattable td, table[border] td").mapNotNull { cell ->
                val link = cell.selectFirst("a[href*=res/]") ?: return@mapNotNull null
                val number = THREAD_LINK.find(link.attr("href"))?.groupValues?.get(1)?.toLongOrNull() ?: return@mapNotNull null
                val post = ChanPost()
                post.no = number
                post.resto = 0
                post.name = "としあき"
                post.com = cell.selectFirst("small")?.html()
                post.replies = cell.selectFirst("font")?.text()?.trim()?.toIntOrNull() ?: 0
                val image = cell.selectFirst("img[src]")
                val thumb = image?.absUrl("src")
                if (thumb.isNullOrEmpty()) {
                    SiteFiles.attach(post, emptyList())
                } else {
                    // Files are named after the time they were sent, in milliseconds.
                    val sent = thumb.substringAfterLast('/').takeWhile { it.isDigit() }.toLongOrNull() ?: 0
                    if (sent > 1_000_000_000_000) post.time = sent / 1000
                    SiteFiles.attach(post, listOf(SiteFile(thumb, thumb, "", ".jpg",
                            thumbWidth = image.attr("width").toIntOrNull() ?: 0, thumbHeight = image.attr("height").toIntOrNull() ?: 0)))
                }
                post
            }.distinctBy { it.no }
        }

        internal fun readFirstPost(page: Document, threadId: Long): ChanPost? {
            val thread: Element = page.selectFirst(".thre") ?: return null
            // Replies are in tables inside the same block.
            val first = thread.clone().also { copy -> copy.select("table").remove() }
            val post = ChanPost()
            post.no = threadId
            post.resto = 0
            post.time = futabaSeconds(first.selectFirst(".cnw")?.text()?.take(DATE_LENGTH))
            post.name = first.selectFirst(".cnm")?.text()?.trim()?.ifEmpty { null } ?: "としあき"
            post.id = first.selectFirst(".cnw")?.text()?.substringAfter("ID:", "")?.ifEmpty { null }
            post.sub = first.selectFirst(".csb")?.text()?.trim()?.takeUnless { it.isEmpty() || it == NO_SUBJECT }
            post.com = first.selectFirst("blockquote")?.html()
            val link = first.selectFirst("a[href*=/src/]")
            if (link == null) {
                SiteFiles.attach(post, emptyList())
                return post
            }
            val url = link.absUrl("href")
            val ext = SiteFiles.extension(null, url, null)
            val image = first.selectFirst("img[src*=/thumb/], img[src*=/cat/]")
            SiteFiles.attach(post, listOf(SiteFile(url, image?.absUrl("src").orEmpty(),
                    url.substringAfterLast('/').removeSuffix(ext), ext,
                    FILE_SIZE.find(first.text())?.groupValues?.get(1)?.toIntOrNull() ?: 0, 0, 0,
                    image?.attr("width")?.toIntOrNull() ?: 0, image?.attr("height")?.toIntOrNull() ?: 0)))
            return post
        }
    }
}
