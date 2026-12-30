package com.emogoth.android.phone.mimi.site.engine

import android.graphics.BitmapFactory
import com.emogoth.android.phone.mimi.fourchan.PostingProtocol
import com.emogoth.android.phone.mimi.site.TextRules
import com.google.gson.JsonObject
import com.mimireader.chanlib.models.ChanBoard
import com.mimireader.chanlib.models.ChanPost
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.FormBody
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import retrofit2.HttpException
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
                    // Only other sites were listed, so take the boards the front page links to.
                    .ifEmpty { VichanEngine.boardLinks(http.page(http.url("index.html"))) }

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
        val thumbExt = json.text("thumbextension") ?: ".jpg"
        val thumb = when {
            !json.flag("hasThumb") || hash == null -> ""
            // Some sites turn moving pictures into short videos. Lists can only show pictures.
            thumbExt == ".webm" || thumbExt == ".mp4" -> if (ext.lowercase() in MOVING) http.url("file", name).toString() else ""
            else -> http.url("file", "thumb", hash + thumbExt).toString()
        }
        return SiteFile(http.url("file", name).toString(), thumb,
                plain(json.text("originalFilename")).removeSuffix(ext), ext, json.int("size"),
                sizes?.int("width") ?: 0, sizes?.int("height") ?: 0, sizes?.int("thumbwidth") ?: 0, sizes?.int("thumbheight") ?: 0,
                spoiler || json.flag("spoiler"))
    }

    // ---- posting

    // The board whose settings were read last, with the files it takes per post.
    @Volatile
    private var most: Pair<String, Int>? = null

    override fun maxFiles(board: String, threadId: Long): Int? = most?.takeIf { it.first == board }?.second

    override fun captcha(board: String, threadId: Long): Captcha {
        val settings = http.json(http.url(board, "settings.json")).asObjectOrNull()
        most = settings?.takeIf { it.has("maxFiles") }?.let { board to it.int("maxFiles") }
        val mode = settings?.int("captchaMode") ?: 0
        val needed = captchaDemanded(board) || mode >= 2 || mode == 1 && threadId <= 0
        return if (needed) picture(board, threadId) else Captcha.None
    }

    private fun picture(board: String, threadId: Long): Captcha {
        val image = try {
            http.bytes(http.url("captcha"))
        } catch (e: HttpException) {
            if (e.code() != 404) throw e
            // The site leaves its captchas to another company, whose form is on its own page.
            val url = formUrl(board, threadId)
            return widget(http.page(url.toHttpUrl()), url) ?: Captcha.Page(url)
        }
        val expires = System.currentTimeMillis() + CAPTCHA_MILLIS
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(image, 0, image.size, bounds)
        // Text captchas are wide. A square one is a grid of small pictures to choose from.
        if (bounds.outWidth <= 0) return Captcha.Page(formUrl(board, threadId))
        if (bounds.outWidth >= bounds.outHeight * 3 / 2) return Captcha.Text("", image, null, expires)
        // Depending on the version, the tiles are on a page of their own or in the reply form.
        for (address in listOf(http.url("captcha.html").toString(), formUrl(board, threadId))) {
            val page = http.page(address.toHttpUrl())
            val form = page.selectFirst("form[action$=/post]:has(input[type=checkbox][name=captcha])")
            val tiles = (form ?: page).select("input[type=checkbox][name=captcha]")
            val size = sqrt(tiles.size.toDouble()).toInt()
            if (size < 2 || size * size != tiles.size) continue
            val question = if (form == null) page.body().text() else tiles.first()?.closest(".row, section")
                    ?.select("span, p, div")?.map { it.ownText().trim() }?.firstOrNull { it.length > MIN_QUESTION }.orEmpty()
            return Captcha.Grid("", image, size, question.trim().ifEmpty { null }, expires)
        }
        return Captcha.Page(formUrl(board, threadId))
    }

    override fun post(draft: Draft, answer: CaptchaAnswer?): PostingProtocol.Receipt {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("message", draft.comment)
                .addFormDataPart("postpassword", draft.password.take(MAX_PASSWORD))
        if (draft.threadId > 0) body.addFormDataPart("thread", draft.threadId.toString())
        if (draft.name.isNotEmpty()) body.addFormDataPart("name", draft.name)
        if (draft.email.isNotEmpty()) body.addFormDataPart("email", draft.email)
        if (draft.subject.isNotEmpty()) body.addFormDataPart("subject", draft.subject)
        answer?.values?.forEach { body.addFormDataPart("captcha", it) }
        if (draft.spoiler && draft.files.isNotEmpty()) body.addFormDataPart("spoiler_all", "true")
        draft.files.forEach {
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
        val words = words(reply)
        if (reply.code < 400 && words.isBlank()) throw PostUnconfirmedException()
        if (json == null && reply.code >= 500) throw unclear(draft.board, reply)
        if (words.contains("bypass", ignoreCase = true)) {
            throw refused(draft.board, "The site wants an extra check before you can post.", http.resolve("/bypass.html"))
        }
        throw refused(draft.board, words.ifBlank { "The site answered with error ${reply.code}" })
    }

    private fun words(reply: Reply): String = reply.json.asObjectOrNull()?.let {
        (listOfNotNull(it.text("message"), it.text("error"), it.text("title")).take(1) +
                it.list("messages").mapNotNull { line -> line.asTextOrNull() } +
                it.list("errors").mapNotNull { line -> line.asTextOrNull() }).joinToString(" ")
    } ?: org.jsoup.Jsoup.parse(reply.text).text().take(300)

    // ---- deleting

    // The site's own page allows more than the app sends.
    override fun passwords(full: String): List<String> = listOf(full.take(MAX_PASSWORD), full).distinct()

    /** Wanted for every deletion, also on boards that don't want one for posts. */
    override fun deleteCaptcha(board: String, threadId: Long): Captcha {
        val settings = http.json(http.url(board, "settings.json")).asObjectOrNull()
        // Better said now than after a captcha.
        if (settings != null && settings.has("userPostDelete") && !settings.flag("userPostDelete")) {
            throw PostRefusedException("This board doesn't let users delete their posts.")
        }
        return picture(board, threadId)
    }

    override fun delete(board: String, threadId: Long, postId: Long, password: String, answer: CaptchaAnswer?) {
        val body = FormBody.Builder().add("checkedposts", postId.toString()).add("delete", "1").add("postpassword", password)
        answer?.values?.forEach { body.add("captcha", it) }
        val reply = http.send(http.url("forms", "board", board, "actions"), body.build(), threadUrl(board, threadId),
                mapOf("x-using-xhr" to "true"))
        val json = reply.json.asObjectOrNull()
        if (json != null && reply.code < 400) return
        if (json == null && (reply.code < 400 || reply.code >= 500)) throw DeletionUnclearException()
        throw notDeleted(board, words(reply).ifBlank { "The site answered with error ${reply.code}" })
    }

    private companion object {
        val MOVING = setOf(".gif", ".apng", ".webp", ".png")
        // Longer than a heading such as "Captcha".
        const val MIN_QUESTION = 12
        const val CAPTCHA_MILLIS = 5 * 60 * 1000L
        // The lowest limit a site can set.
        const val MAX_PASSWORD = 20
    }
}
