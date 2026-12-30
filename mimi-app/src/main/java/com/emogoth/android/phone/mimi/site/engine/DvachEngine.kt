package com.emogoth.android.phone.mimi.site.engine

import com.emogoth.android.phone.mimi.fourchan.PostingProtocol
import com.emogoth.android.phone.mimi.site.TextRules
import com.google.gson.JsonObject
import com.mimireader.chanlib.models.ChanBoard
import com.mimireader.chanlib.models.ChanPost
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import retrofit2.HttpException

/** 2ch.su, the Russian board also called Dvach. */
class DvachEngine(config: SiteConfig, http: SiteHttp) : SiteEngine(config, http) {
    override val rules: TextRules get() = TextRules.DVACH

    override fun boards(): List<ChanBoard> =
            http.json(http.url("api", "mobile", "v2", "boards")).asList().mapNotNull { it.asObjectOrNull() }
                    .mapNotNull { json -> json.text("id")?.let { board(it, json.text("name"), false) } }

    override fun catalog(board: String): List<ChanPost> =
            http.json(http.url(board, "catalog.json")).asObjectOrNull()?.objects("threads").orEmpty().mapNotNull(::post)

    override fun thread(board: String, threadId: Long): List<ChanPost> =
            http.json(http.url(board, "res", "$threadId.json")).asObjectOrNull()?.objects("threads")?.firstOrNull()
                    ?.objects("posts").orEmpty().mapNotNull(::post)

    override fun threadUrl(board: String, threadId: Long): String = http.url(board, "res", "$threadId.html").toString()

    private fun post(json: JsonObject): ChanPost? {
        val number = json.long("num")
        if (number <= 0) return null
        val post = ChanPost()
        post.no = number
        post.resto = json.int("parent")
        post.time = json.long("timestamp")
        post.name = plain(json.text("name")).ifEmpty { "Аноним" }
        val trip = json.text("trip").orEmpty()
        when {
            "%adm%" in trip -> post.capcode = "Admin"
            "%mod%" in trip -> post.capcode = "Mod"
            trip.isNotEmpty() -> post.trip = plain(trip)
        }
        post.email = json.text("email")?.removePrefix("mailto:")
        post.sub = json.text("subject")
        post.com = json.text("comment")
        post.isSticky = json.flag("sticky")
        post.isClosed = json.flag("closed")
        post.replies = (json.int("posts_count") - 1).coerceAtLeast(0)
        post.images = json.int("files_count")
        val icon = json.text("icon")?.let { org.jsoup.Jsoup.parse(it).selectFirst("img[src]") }
        post.countryName = icon?.attr("title")?.ifEmpty { null }
        SiteFiles.attach(post, json.objects("files").mapNotNull(::file), icon?.attr("src")?.let(http::resolve))
        return post
    }

    private fun file(json: JsonObject): SiteFile? {
        val path = json.text("path") ?: return null
        val name = plain(json.text("fullname") ?: json.text("displayname"))
        val ext = SiteFiles.extension(name, path, null)
        return SiteFile(http.resolve(path), json.text("thumbnail")?.let(http::resolve).orEmpty(), name.removeSuffix(ext), ext,
                // The site counts in kilobytes.
                (json.long("size") * 1024).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                json.int("width"), json.int("height"), json.int("tn_width"), json.int("tn_height"))
    }

    // ---- posting

    override fun maxFiles(board: String, threadId: Long): Int = MAX_FILES

    override fun captcha(board: String, threadId: Long): Captcha {
        val settings = http.json(http.url("api", "captcha", "settings", board)).asObjectOrNull()
        if (settings != null && settings.has("enabled") && !settings.flag("enabled")) return Captcha.None
        val type = settings?.objects("types")?.firstOrNull { it.text("id") == TYPE }
                ?: return Captcha.Page(formUrl(board, threadId))
        val url = http.url("api", "captcha", TYPE, "id").newBuilder().addQueryParameter("board", board)
        if (threadId > 0) url.addQueryParameter("thread", threadId.toString())
        val json = try {
            http.json(url.build()).asObjectOrNull()
        } catch (e: HttpException) {
            // The site now has a captcha of its own making that only its own page can show.
            if (e.code() != 404) throw e
            return Captcha.Page(formUrl(board, threadId))
        }
        when (json?.int("result")) {
            // Not needed for this user right now.
            2, 3 -> return Captcha.None
            1 -> Unit
            else -> throw refused(board, json?.obj("error")?.text("message") ?: "The site sent no captcha. Please wait a little and try again.")
        }
        val id = json.text("id") ?: return Captcha.Page(formUrl(board, threadId))
        val image = http.bytes(http.url("api", "captcha", TYPE, "show").newBuilder().addQueryParameter("id", id).build())
        val seconds = type.long("expires").takeIf { it > 0 } ?: 300
        return Captcha.Text(id, image, null, System.currentTimeMillis() + seconds * 1000)
    }

    override fun post(draft: Draft, answer: CaptchaAnswer?): PostingProtocol.Receipt {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("task", "post")
                .addFormDataPart("board", draft.board)
                .addFormDataPart("thread", draft.threadId.toString())
                .addFormDataPart("name", draft.name)
                .addFormDataPart("email", draft.email)
                .addFormDataPart("subject", draft.subject)
                .addFormDataPart("comment", draft.comment)
        if (answer != null) {
            body.addFormDataPart("captcha_type", TYPE)
            body.addFormDataPart("${TYPE}_id", answer.id)
            body.addFormDataPart("${TYPE}_value", answer.values.firstOrNull().orEmpty().trim())
        }
        draft.files.forEach { body.addFormDataPart("file[]", it.name, it.asRequestBody(mimeType(it.name).toMediaTypeOrNull())) }
        val reply = http.send(http.url("user", "posting").newBuilder().addQueryParameter("nc", "1").build(), body.build(),
                formUrl(draft.board, draft.threadId))
        val json = reply.json.asObjectOrNull() ?: throw unclear(draft.board, reply)
        json.obj("error")?.let { throw refused(draft.board, it.text("message") ?: "The site refused the post (${it.text("code")})") }
        val number = json.long("num").takeIf { it > 0 } ?: json.long("thread")
        if (json.int("result") != 1 || number <= 0) throw PostUnconfirmedException()
        return PostingProtocol.Receipt(if (draft.threadId > 0) draft.threadId else number, number)
    }

    /** Only its moderators can. */
    override val canDelete: Boolean get() = false

    override fun passwords(full: String): List<String> = emptyList()

    override fun delete(board: String, threadId: Long, postId: Long, password: String, answer: CaptchaAnswer?): Unit =
            throw PostRefusedException("This site doesn't let users delete their posts.")

    private companion object {
        const val TYPE = "2chcaptcha"
        const val MAX_FILES = 4
    }
}
