package com.emogoth.android.phone.mimi.site.engine

import android.graphics.BitmapFactory
import com.emogoth.android.phone.mimi.fourchan.PostingProtocol
import com.emogoth.android.phone.mimi.site.TextRules
import com.google.gson.JsonObject
import com.mimireader.chanlib.models.ChanBoard
import com.mimireader.chanlib.models.ChanPost
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import kotlin.math.sqrt

class JschanEngine(config: SiteConfig, http: SiteHttp) : SiteEngine(config, http) {
    override val rules: TextRules get() = TextRules.JSCHAN

    override fun boards(): List<ChanBoard> =
            http.json(http.url("boards.json")).asObjectOrNull()?.objects("boards").orEmpty()
                    // The list can include boards on other sites.
                    .filterNot { it.flag("webring") || it.has("path") && it.text("siteName") != null }
                    .mapNotNull {
                        val uri = it.text("uri") ?: it.text("_id") ?: return@mapNotNull null
                        val settings = it.obj("settings")
                        board(uri, settings?.text("name"), settings?.flag("sfw") == true)
                    }

    override fun catalog(board: String): List<ChanPost> =
            http.json(http.url(board, "catalog.json")).asList().mapNotNull { it.asObjectOrNull() }
                    .mapNotNull { post(board, it, 0) }

    override fun thread(board: String, threadId: Long): List<ChanPost> {
        val json = http.json(http.url(board, "thread", "$threadId.json")).asObjectOrNull() ?: return emptyList()
        val first = post(board, json, 0) ?: return emptyList()
        return listOf(first) + json.objects("replies").mapNotNull { post(board, it, first.no) }
    }

    override fun threadUrl(board: String, threadId: Long): String = http.url(board, "thread", "$threadId.html").toString()

    override fun boardUrl(board: String): String = http.url(board, "index.html").toString()

    private fun post(board: String, json: JsonObject, threadId: Long): ChanPost? {
        val number = json.long("postId")
        if (number <= 0) return null
        val country = json.obj("country")
        val customFlag = country?.takeIf { it.flag("custom") }?.text("src")
        val post = ChanPost()
        post.no = number
        post.resto = threadId.toInt()
        post.time = isoSeconds(json.text("date"))
        post.name = (json.text("name") ?: "Anonymous") + if (customFlag == null) flagText(country?.text("code")) else ""
        post.trip = json.text("tripcode")
        post.id = json.text("userId")
        post.capcode = json.text("capcode")
        post.countryName = country?.text("name")
        post.email = json.text("email")
        post.sub = json.text("subject")
        post.com = listOfNotNull(json.text("message"),
                json.text("banmessage")?.let { "<span class=\"title\">$it</span>" }).joinToString("\n").ifEmpty { null }
        post.isSticky = json.flag("sticky")
        post.isClosed = json.flag("locked")
        post.replies = json.int("replyposts")
        post.images = json.int("replyfiles")
        val spoiler = json.flag("spoiler")
        SiteFiles.attach(post, json.objects("files").mapNotNull { file(it, spoiler) },
                customFlag?.let { http.url("flag", board, it).toString() })
        return post
    }

    private fun file(json: JsonObject, spoiler: Boolean): SiteFile? {
        val ext = json.text("extension") ?: SiteFiles.extension(json.text("originalFilename"), json.text("filename"), json.text("mimetype"))
        val hash = json.text("hash")
        val name = json.text("filename") ?: "${hash ?: return null}$ext"
        val sizes = json.obj("geometry")
        val thumb = if (json.flag("hasThumb") && hash != null) {
            http.url("file", "thumb", hash + (json.text("thumbextension") ?: ".jpg")).toString()
        } else ""
        return SiteFile(http.url("file", name).toString(), thumb,
                plain(json.text("originalFilename")).removeSuffix(ext), ext, json.int("size"),
                sizes?.int("width") ?: 0, sizes?.int("height") ?: 0, sizes?.int("thumbwidth") ?: 0, sizes?.int("thumbheight") ?: 0,
                spoiler || json.flag("spoiler"))
    }

    // ---- posting

    override fun captcha(board: String, threadId: Long): Captcha {
        val mode = http.json(http.url(board, "settings.json")).asObjectOrNull()?.int("captchaMode") ?: 0
        val needed = captchaDemanded(board) || mode >= 2 || mode == 1 && threadId <= 0
        if (!needed) return Captcha.None
        val image = http.bytes(http.url("captcha"))
        val expires = System.currentTimeMillis() + CAPTCHA_MILLIS
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(image, 0, image.size, bounds)
        // Text captchas are wide. A square one is a grid of small pictures to choose from.
        if (bounds.outWidth <= 0) return Captcha.Page(formUrl(board, threadId))
        if (bounds.outWidth >= bounds.outHeight * 3 / 2) return Captcha.Text("", image, null, expires)
        val page = http.page(http.url("captcha.html"))
        val tiles = page.select("input[type=checkbox][name=captcha]").size
        val size = sqrt(tiles.toDouble()).toInt()
        if (size < 2 || size * size != tiles) return Captcha.Page(formUrl(board, threadId))
        val question = page.body().text().trim().ifEmpty { null }
        return Captcha.Grid("", image, size, question, expires)
    }

    override fun post(draft: Draft, answer: CaptchaAnswer?): PostingProtocol.Receipt {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("message", draft.comment)
                .addFormDataPart("postpassword", draft.password)
        if (draft.threadId > 0) body.addFormDataPart("thread", draft.threadId.toString())
        if (draft.name.isNotEmpty()) body.addFormDataPart("name", draft.name)
        if (draft.email.isNotEmpty()) body.addFormDataPart("email", draft.email)
        if (draft.subject.isNotEmpty()) body.addFormDataPart("subject", draft.subject)
        answer?.values?.forEach { body.addFormDataPart("captcha", it) }
        draft.file?.let {
            if (draft.spoiler) body.addFormDataPart("spoiler_all", "true")
            body.addFormDataPart("file", it.name, it.asRequestBody(mimeType(it.name).toMediaTypeOrNull()))
        }
        // The header asks for data instead of a page.
        val reply = http.send(http.url("forms", "board", draft.board, "post"), body.build(),
                formUrl(draft.board, draft.threadId), mapOf("x-using-xhr" to "true"))
        return receipt(draft, reply)
    }

    private fun receipt(draft: Draft, reply: Reply): PostingProtocol.Receipt {
        val json = reply.json.asObjectOrNull()
        val number = json?.long("postId") ?: 0
        if (json != null && number > 0 && reply.code < 400) {
            return PostingProtocol.Receipt(if (draft.threadId > 0) draft.threadId else number, number)
        }
        val words = json?.let {
            (listOfNotNull(it.text("message"), it.text("error"), it.text("title")).take(1) +
                    it.list("messages").mapNotNull { line -> line.asTextOrNull() } +
                    it.list("errors").mapNotNull { line -> line.asTextOrNull() }).joinToString(" ")
        } ?: org.jsoup.Jsoup.parse(reply.text).text().take(300)
        if (reply.code < 400 && words.isBlank()) throw PostUnconfirmedException()
        if (words.contains("bypass", ignoreCase = true)) {
            throw refused(draft.board, "The site wants an extra check before you can post.", http.resolve("/bypass.html"))
        }
        throw refused(draft.board, words.ifBlank { "The site answered with error ${reply.code}" })
    }

    private companion object {
        const val CAPTCHA_MILLIS = 5 * 60 * 1000L
    }
}
