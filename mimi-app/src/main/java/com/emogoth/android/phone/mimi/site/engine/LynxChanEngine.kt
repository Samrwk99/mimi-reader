package com.emogoth.android.phone.mimi.site.engine

import com.emogoth.android.phone.mimi.fourchan.PostingProtocol
import com.emogoth.android.phone.mimi.site.TextRules
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.mimireader.chanlib.models.ChanBoard
import com.mimireader.chanlib.models.ChanPost
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okio.ByteString.Companion.decodeBase64
import retrofit2.HttpException
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale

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
            }.mapNotNull { it.asObjectOrNull() }.let(::inOrder).mapNotNull { post(it, 0) }

    /** Pinned threads, then the ones with the newest replies, whatever order the site's copy is in. */
    private fun inOrder(threads: List<JsonObject>): List<JsonObject> {
        if (threads.any { it.text("lastBump") == null }) return threads
        return threads.sortedWith(compareByDescending<JsonObject> { it.flag("pinned") }.thenByDescending { it.text("lastBump") })
    }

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
        val needed = boardWantsCaptcha(board, threadId)
        if (passNeeded()) return picture(board, PASS, "This site checks new visitors before their first post.")
        return if (needed) picture(board, "", null) else Captcha.None
    }

    /** As a page to check the browser on, this one also shows when the check is over. */
    private fun dataUrl(board: String, threadId: Long) =
            if (threadId > 0) http.url(board, "res", "$threadId.json") else http.url(board, "1.json")

    private fun boardWantsCaptcha(board: String, threadId: Long): Boolean {
        val json = http.json(dataUrl(board, threadId)).asObjectOrNull()
        rememberMost(board, json)
        return captchaDemanded(board) || json != null && (json.flag("captcha")
                || threadId <= 0 && (json.int("captchaMode") > 0 || json.flag("globalCaptcha")))
    }

    private fun picture(board: String, id: String, question: String?): Captcha {
        val address = http.resolve("/captcha.js").toHttpUrl().newBuilder()
        if (old) {
            address.addQueryParameter("forceNew", "1").addQueryParameter("boardUri", board)
        } else {
            // While the site remembers the last one it sends that again, even when it was already used.
            http.removeCookie("captchaid")
        }
        // The site ties the picture to a cookie, so only the answer has to be kept.
        val image = http.bytes(address.addQueryParameter("d", System.currentTimeMillis().toString()).build())
        return Captcha.Text(id, image, question, System.currentTimeMillis() + captchaMillis())
    }

    private fun captchaMillis(): Long {
        val end = http.cookie("captchaexpiration")?.toHttpDate() ?: return CAPTCHA_MILLIS
        // Only believed when it makes sense, because the phone's clock may be wrong.
        return (end - System.currentTimeMillis()).takeIf { it in 20_000..CAPTCHA_MILLIS } ?: CAPTCHA_MILLIS
    }

    private fun String.toHttpDate(): Long? = try {
        SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).parse(this)?.time
    } catch (e: ParseException) {
        null
    }

    // ---- the pass some of these sites want before a first post

    // The site turned down a post for lack of a pass, although it hadn't said that it wants one.
    @Volatile
    private var passWanted = false

    private fun passNeeded(): Boolean {
        if (old) return false
        val pass = try {
            http.json(http.resolve("/blockBypass.js?json=1").toHttpUrl()).asObjectOrNull()?.obj("data")
        } catch (e: BrowserCheckException) {
            // Older versions answer with a page.
            null
        } catch (e: HttpException) {
            null
        }
        val valid = pass?.flag("valid") == true
        // Got on the site's own page, but left before the page was done with it.
        if (valid && pass.has("validated") && !pass.flag("validated") && finishPass()) {
            passWanted = false
            return false
        }
        if (passWanted) return true
        return pass?.int("mode") == PASS_ALWAYS && !(valid && (!pass.has("validated") || pass.flag("validated")))
    }

    /** Trades the user's captcha answer for a pass. */
    private fun earnPass(draft: Draft, answer: CaptchaAnswer) {
        val reply = form(draft, "renewBypass", "captcha" to answer.values.firstOrNull().orEmpty().trim())
        val json = reply.json.asObjectOrNull() ?: throw unclearHere(draft, reply)
        when (json.text("status")) {
            "ok" -> if (!finishPass()) throw CaptchaWantedException("That took too long, or the site didn't accept it. Please try once more.")
            "hashcash" -> {
                passWanted = false
                throw PostRefusedException("The site has one more check, which only its own page can do.",
                        http.resolve("/addon.js/hashcash?action=get"))
            }
            else -> throw CaptchaWantedException(plain(json.get("data").asTextOrNull()).ifEmpty { "The site didn't accept that answer." })
        }
        passWanted = false
    }

    /** True when the pass is ready to use. See [PassProof] for what may still have to be done. */
    private fun finishPass(): Boolean {
        val pass = http.cookie("bypass") ?: return false
        if (pass.length <= PASS_HASH) return true
        val hash = pass.substring(PASS_HASH).decodeBase64()?.toByteArray() ?: return false
        val code = PassProof.find(pass.substring(PASS_SESSION, PASS_HASH), hash) ?: return false
        return form(null, "validateBypass", "code" to code.toString()).json.asObjectOrNull()?.text("status") == "ok"
    }

    private fun form(draft: Draft?, action: String, vararg fields: Pair<String, String>): Reply {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
        fields.forEach { (name, value) -> body.addFormDataPart(name, value) }
        return try {
            send(draft, action, body.build(), repeatable = true)
        } catch (e: ConnectionBrokenException) {
            throw PostRefusedException("The connection broke off while the captcha was being checked " +
                    "(${e.cause?.message ?: "no reason given"}). Please try again.")
        }
    }

    private fun send(draft: Draft?, action: String, body: RequestBody, repeatable: Boolean = false): Reply {
        val page = if (draft == null) "${config.address}/" else formUrl(draft.board, draft.threadId)
        try {
            return http.send(http.resolve("/$action.js?json=1").toHttpUrl(), body, page, repeatable = repeatable)
        } catch (e: BrowserCheckException) {
            // Kohlchan only checks people who post, so its other pages would show nothing to pass.
            throw if (config.id == KOHLCHAN) PostRefusedException(CHECK_FIRST, http.resolve(KOHLCHAN_CHECK))
                else if (draft != null) BrowserCheckException(config.id, dataUrl(draft.board, draft.threadId).toString(), e.answer) else e
        }
    }

    private fun unclearHere(draft: Draft, reply: Reply): IOException =
            if (config.id == KOHLCHAN && reply.code == 403) PostRefusedException(CHECK_FIRST, http.resolve(KOHLCHAN_CHECK))
            else unclear(draft.board, reply)

    /** What to send as the captcha. The site's own page also has the answer checked before the post. */
    private fun solved(draft: Draft, answer: CaptchaAnswer): String {
        val text = answer.values.firstOrNull().orEmpty().trim()
        val id = http.cookie("captchaid") ?: return text
        val json = form(draft, "solveCaptcha", "captchaId" to id, "answer" to text).json.asObjectOrNull() ?: return text
        if (json.text("status") == "ok") return id
        throw CaptchaWantedException(plain(json.get("data").asTextOrNull()).ifEmpty { "The site didn't accept that answer." })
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
                throw CaptchaWantedException("The captcha answer wasn't accepted. Please try again.")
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
        val newPass = answer?.id == PASS
        if (answer != null && newPass) {
            earnPass(draft, answer)
            if (boardWantsCaptcha(draft.board, draft.threadId)) {
                throw CaptchaWantedException("That worked. This board also wants a captcha for each post.")
            }
        }
        val captcha = answer?.takeUnless { newPass }?.let { solved(draft, it) }
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("boardUri", draft.board)
                .addFormDataPart("message", draft.comment)
                .addFormDataPart("password", draft.password.take(MAX_PASSWORD))
        if (draft.threadId > 0) body.addFormDataPart("threadId", draft.threadId.toString())
        if (draft.name.isNotEmpty()) body.addFormDataPart("name", draft.name)
        if (draft.email.isNotEmpty()) body.addFormDataPart("email", draft.email)
        if (draft.subject.isNotEmpty()) body.addFormDataPart("subject", draft.subject)
        if (draft.spoiler) body.addFormDataPart("spoiler", "true")
        captcha?.let { body.addFormDataPart("captcha", it) }
        draft.files.forEach {
            val type = mimeType(it.name)
            body.addFormDataPart("fileSha256", sha256(it))
            body.addFormDataPart("fileMime", type)
            body.addFormDataPart("fileSpoiler", if (draft.spoiler) "true" else "")
            body.addFormDataPart("fileName", it.name)
            body.addFormDataPart("files", it.name, it.asRequestBody(type.toMediaTypeOrNull()))
        }
        val reply = send(draft, if (draft.threadId > 0) "replyThread" else "newThread", body.build())
        if (!newPass && reply.json.asObjectOrNull()?.text("status") == "bypassable") {
            passWanted = true
            throw CaptchaWantedException("The site wants an extra check before you can post.")
        }
        return receipt(draft, reply)
    }

    private fun receipt(draft: Draft, reply: Reply): PostingProtocol.Receipt {
        val json = reply.json.asObjectOrNull() ?: throw unclearHere(draft, reply)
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

    // ---- deleting

    override fun passwords(full: String): List<String> = listOf(full.take(MAX_PASSWORD))

    override fun delete(board: String, threadId: Long, postId: Long, password: String, answer: CaptchaAnswer?) {
        val reply = if (old) {
            val posting = JsonObject().apply {
                addProperty("board", board)
                addProperty("thread", threadId.toString())
                if (postId != threadId) addProperty("post", postId.toString())
            }
            val parameters = JsonObject().apply {
                addProperty("password", password)
                add("postings", JsonArray().apply { add(posting) })
            }
            http.send(http.resolve("/.api/deleteContent").toHttpUrl(), OldLynxChanPost(null, http.cookie("bypass"), parameters),
                    threadUrl(board, threadId), repeatable = true)
        } else {
            val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                    .addFormDataPart("action", "delete")
                    .addFormDataPart("confirmation", "true")
                    .addFormDataPart("password", password)
                    .addFormDataPart(if (postId == threadId) "$board-$threadId" else "$board-$threadId-$postId", "true")
                    .build()
            send(null, "contentActions", body, repeatable = true)
        }
        val json = reply.json.asObjectOrNull()
                ?: throw if (reply.code == 200 || reply.code >= 500) DeletionUnclearException() else unclear(board, reply)
        val data = json.get("data")
        when (json.text("status")) {
            "ok" -> {
                val counts = data.asObjectOrNull() ?: throw DeletionUnclearException()
                // It says "ok" to a wrong password as well, having deleted nothing.
                if (counts.int("removedThreads") + counts.int("removedPosts") <= 0) {
                    throw WrongPasswordException("The site didn't find a post with this number and password.")
                }
            }
            "banned" -> throw refused(board, "You are banned. " + data.asObjectOrNull()?.text("reason").orEmpty())
            "maintenance" -> throw refused(board, "The site is down for maintenance")
            else -> throw notDeleted(board, data.asTextOrNull() ?: json.text("error"))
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
        const val PASS = "pass"
        const val PASS_ALWAYS = 2
        // A pass is made of an id, a session, and a hash until it has been completed.
        const val PASS_SESSION = 24
        const val PASS_HASH = 24 + 344
        const val KOHLCHAN = "kohlchan.net"
        const val KOHLCHAN_CHECK = "/unlocked.html"
        const val CHECK_FIRST = "The site wants to check your browser before you can post."
        const val THUMB_SIZE = 220f
        const val OLD_MAX_PASSWORD = 8
        const val CAPTCHA_MILLIS = 5 * 60 * 1000L
        // The site cuts longer ones off by itself, which would make deleting fail later.
        const val MAX_PASSWORD = 8
    }
}
