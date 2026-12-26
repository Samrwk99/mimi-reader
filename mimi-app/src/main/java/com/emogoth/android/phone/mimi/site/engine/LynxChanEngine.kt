package com.emogoth.android.phone.mimi.site.engine

import com.emogoth.android.phone.mimi.fourchan.PostingProtocol
import com.emogoth.android.phone.mimi.site.TextRules
import com.google.gson.JsonObject
import com.mimireader.chanlib.models.ChanBoard
import com.mimireader.chanlib.models.ChanPost
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import retrofit2.HttpException
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** LynxChan, including Endchan's old version, Kohlchan and 8chan.moe. */
class LynxChanEngine(config: SiteConfig, http: SiteHttp) : SiteEngine(config, http) {
    override val rules: TextRules get() = TextRules.LYNXCHAN

    override fun boards(): List<ChanBoard> {
        val listed = try {
            boardList("/boards.js?json=1")
        } catch (e: BrowserCheckException) {
            // Older versions only have this list as a page, which looks the same as a check.
            boardList("/index.json").ifEmpty { throw e }
        } catch (e: HttpException) {
            emptyList()
        }
        return listed.ifEmpty { boardList("/index.json") }
    }

    private fun boardList(path: String): List<ChanBoard> {
        val json = http.json(http.resolve(path).toHttpUrl()).asObjectOrNull() ?: return emptyList()
        val data = json.obj("data") ?: json
        return (data.objects("boards") + data.objects("topBoards")).mapNotNull {
            val uri = it.text("boardUri") ?: return@mapNotNull null
            board(uri, it.text("boardName"), it.list("specialSettings").any { setting -> setting.asTextOrNull() == "sfw" })
        }.distinctBy { it.name }
    }

    override fun catalog(board: String): List<ChanPost> =
            http.json(http.url(board, "catalog.json")).let { json ->
                json.asList().ifEmpty { json.asObjectOrNull()?.list("threads").orEmpty() }
            }.mapNotNull { it.asObjectOrNull() }.mapNotNull { post(it, 0) }

    override fun thread(board: String, threadId: Long): List<ChanPost> {
        val json = http.json(http.url(board, "res", "$threadId.json")).asObjectOrNull() ?: return emptyList()
        val first = post(json, 0) ?: return emptyList()
        return listOf(first) + json.objects("posts").mapNotNull { post(it, first.no) }
    }

    override fun threadUrl(board: String, threadId: Long): String = http.url(board, "res", "$threadId.html").toString()

    private fun post(json: JsonObject, threadId: Long): ChanPost? {
        val number = json.long(if (threadId == 0L) "threadId" else "postId")
        if (number <= 0) return null
        val post = ChanPost()
        post.no = number
        post.resto = threadId.toInt()
        post.time = isoSeconds(json.text("creation"))
        post.name = json.text("name") ?: "Anonymous"
        post.id = json.text("id")
        post.capcode = json.text("signedRole")
        post.countryName = json.text("flagName")
        post.email = json.text("email")
        post.sub = json.text("subject")
        post.com = listOfNotNull(json.text("markdown") ?: json.text("message"),
                json.text("banMessage")?.let { "<span class=\"redText\">$it</span>" }).joinToString("<br>").ifEmpty { null }
        post.isSticky = json.flag("pinned")
        post.isClosed = json.flag("locked") || json.flag("archived")
        post.replies = json.int("postCount")
        post.images = json.int("fileCount")
        val files = json.objects("files").mapNotNull(::file).ifEmpty { listOfNotNull(catalogFile(json)) }
        SiteFiles.attach(post, files, json.text("flag")?.let(http::resolve))
        return post
    }

    private fun file(json: JsonObject): SiteFile? {
        val path = json.text("path") ?: return null
        val original = plain(json.text("originalName"))
        val ext = SiteFiles.extension(original, path, json.text("mime"))
        val width = json.int("width")
        val height = json.int("height")
        val scale = if (width > 0 && height > 0) minOf(1f, THUMB_SIZE / maxOf(width, height)) else 0f
        return SiteFile(http.resolve(path), json.text("thumb")?.let(http::resolve).orEmpty(),
                original.removeSuffix(ext), ext, json.int("size"), width, height,
                (width * scale).toInt(), (height * scale).toInt(), json.flag("spoiler"))
    }

    /** The catalog only has a thumbnail. The full file is known once the thread is opened. */
    private fun catalogFile(json: JsonObject): SiteFile? {
        val thumb = json.text("thumb") ?: return null
        val url = http.resolve(thumb)
        return SiteFile(url, url, "", SiteFiles.extension(null, null, json.text("mime") ?: "image/jpeg"),
                thumbWidth = THUMB_SIZE.toInt(), thumbHeight = THUMB_SIZE.toInt())
    }

    // ---- posting

    // The board whose page was read last, with the files it takes per post.
    @Volatile
    private var most: Pair<String, Int>? = null

    override fun maxFiles(board: String, threadId: Long): Int? = most?.takeIf { it.first == board }?.second

    private fun rememberMost(board: String, json: JsonObject?) {
        most = json?.int("maxFileCount")?.takeIf { it > 0 }?.let { board to it }
    }

    override fun captcha(board: String, threadId: Long): Captcha {
        val needed = captchaDemanded(board) || if (threadId > 0) {
            val json = http.json(http.url(board, "res", "$threadId.json")).asObjectOrNull()
            rememberMost(board, json)
            json?.flag("captcha") == true
        } else {
            val json = http.json(http.url(board, "1.json")).asObjectOrNull()
            rememberMost(board, json)
            json != null && (json.int("captchaMode") > 0 || json.flag("globalCaptcha") || json.flag("captcha"))
        }
        if (!needed) return Captcha.None
        // The site ties the picture to a cookie, so the answer alone is enough to send back.
        val address = http.resolve("/captcha.js").toHttpUrl().newBuilder()
        if (old) address.addQueryParameter("forceNew", "1").addQueryParameter("boardUri", board)
        val image = http.bytes(address.addQueryParameter("d", System.currentTimeMillis().toString()).build())
        return Captcha.Text("", image, null, System.currentTimeMillis() + CAPTCHA_MILLIS)
    }

    /** Endchan still runs a version from before posts were sent as forms. */
    private val old = config.id.startsWith("endchan.")

    private fun postOld(draft: Draft, answer: CaptchaAnswer?): PostingProtocol.Receipt {
        val page = formUrl(draft.board, draft.threadId)
        fun send(action: String, body: OldLynxChanPost) = http.send(http.resolve("/.api/$action").toHttpUrl(), body, page)
        val captchaId = answer?.let { http.cookie("captchaid") }
        if (answer != null) {
            val solved = send("solveCaptcha", OldLynxChanPost(captchaId, http.cookie("bypass"), JsonObject().apply {
                addProperty("captchaId", captchaId)
                addProperty("boardUri", draft.board)
                addProperty("answer", answer.values.firstOrNull().orEmpty().trim())
            }))
            // Nothing was posted yet, so a wrong answer is safe to try again.
            if (solved.json.asObjectOrNull()?.text("status") != "ok") {
                throw refused(draft.board, "The captcha answer wasn't accepted. Please try again.")
            }
        }
        val parameters = JsonObject().apply {
            addProperty("boardUri", draft.board)
            if (draft.threadId > 0) addProperty("threadId", draft.threadId.toString())
            captchaId?.let { addProperty("captcha", it) }
            if (draft.name.isNotEmpty()) addProperty("name", draft.name)
            addProperty("email", draft.email)
            addProperty("subject", draft.subject)
            addProperty("message", draft.comment)
            addProperty("password", draft.password.take(OLD_MAX_PASSWORD))
            addProperty("spoiler", draft.spoiler)
        }
        return receipt(draft, send(if (draft.threadId > 0) "replyThread" else "newThread",
                OldLynxChanPost(captchaId, http.cookie("bypass"), parameters, draft.files, draft.spoiler)))
    }

    override fun post(draft: Draft, answer: CaptchaAnswer?): PostingProtocol.Receipt {
        if (old) return postOld(draft, answer)
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("boardUri", draft.board)
                .addFormDataPart("message", draft.comment)
                .addFormDataPart("password", draft.password.take(MAX_PASSWORD))
        if (draft.threadId > 0) body.addFormDataPart("threadId", draft.threadId.toString())
        if (draft.name.isNotEmpty()) body.addFormDataPart("name", draft.name)
        if (draft.email.isNotEmpty()) body.addFormDataPart("email", draft.email)
        if (draft.subject.isNotEmpty()) body.addFormDataPart("subject", draft.subject)
        if (draft.spoiler) body.addFormDataPart("spoiler", "true")
        answer?.values?.firstOrNull()?.let { body.addFormDataPart("captcha", it.trim()) }
        draft.files.forEach {
            val type = mimeType(it.name)
            body.addFormDataPart("fileSha256", sha256(it))
            body.addFormDataPart("fileMime", type)
            body.addFormDataPart("fileSpoiler", if (draft.spoiler) "true" else "")
            body.addFormDataPart("fileName", it.name)
            body.addFormDataPart("files", it.name, it.asRequestBody(type.toMediaTypeOrNull()))
        }
        val path = if (draft.threadId > 0) "/replyThread.js?json=1" else "/newThread.js?json=1"
        val reply = http.send(http.resolve(path).toHttpUrl(), body.build(), formUrl(draft.board, draft.threadId))
        return receipt(draft, reply)
    }

    private fun receipt(draft: Draft, reply: Reply): PostingProtocol.Receipt {
        val json = reply.json.asObjectOrNull()
        if (json == null) {
            if (reply.code == 200) throw PostUnconfirmedException()
            throw refused(draft.board, "The site answered with error ${reply.code}")
        }
        val data = json.get("data")
        when (json.text("status")) {
            "ok" -> {
                val number = data.asTextOrNull()?.toLongOrNull() ?: throw PostUnconfirmedException()
                return PostingProtocol.Receipt(if (draft.threadId > 0) draft.threadId else number, number)
            }
            "bypassable" -> throw refused(draft.board, "The site wants an extra check before you can post.",
                    http.resolve("/blockBypass.js"))
            "banned" -> throw refused(draft.board, "You are banned. " + data.asObjectOrNull()?.text("reason").orEmpty())
            "hashBan" -> throw refused(draft.board, "The site doesn't allow this file")
            "maintenance" -> throw refused(draft.board, "The site is down for maintenance")
            else -> throw refused(draft.board, data.asTextOrNull() ?: json.text("error"))
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val THUMB_SIZE = 220f
        const val OLD_MAX_PASSWORD = 8
        const val CAPTCHA_MILLIS = 5 * 60 * 1000L
        // The site cuts longer ones off by itself, which would make deleting fail later.
        const val MAX_PASSWORD = 8
    }
}
