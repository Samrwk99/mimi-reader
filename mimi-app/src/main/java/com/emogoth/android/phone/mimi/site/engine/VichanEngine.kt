package com.emogoth.android.phone.mimi.site.engine

import com.emogoth.android.phone.mimi.fourchan.PostingProtocol
import com.emogoth.android.phone.mimi.site.TextRules
import com.google.gson.JsonObject
import com.mimireader.chanlib.models.ChanBoard
import com.mimireader.chanlib.models.ChanPost
import io.reactivex.schedulers.Schedulers
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URLDecoder
import retrofit2.HttpException

/**
 * vichan and everything built from it: lainchan, infinity (8kun) and heavily changed ones such as
 * soyjak.st. Posting fills in the form on the site's own page rather than a fixed list of fields,
 * so a site that adds fields of its own still works.
 */
class VichanEngine(config: SiteConfig, http: SiteHttp) : SiteEngine(config, http) {
    override val rules: TextRules get() = TextRules.VICHAN

    @Volatile
    private var learned = false

    // The form last shown to the user, with the hidden fields that belong to it.
    @Volatile
    private var form: PostForm? = null

    override fun boards(): List<ChanBoard> = findBoards().filter { it.name !in COLLECTIONS[config.id].orEmpty() }

    private fun findBoards(): List<ChanBoard> {
        if (config.id == EIGHT_KUN) {
            return http.json(http.url("boards-top20.json")).let { json ->
                val list = json.asList().ifEmpty { json.asObjectOrNull()?.list("boards").orEmpty() }
                list.mapNotNull { it.asObjectOrNull() }.mapNotNull {
                    val uri = it.text("uri") ?: return@mapNotNull null
                    board(uri, it.text("title"), it.flag("sfw"))
                }
            }
        }
        // Its pages build their menu with a script.
        if (config.id == KISSU) return KISSU_BOARDS.map { (name, title) -> board(name, title, false) }
        // Small sites only list their boards in the bar at the top of each page.
        val home = readable { boardLinks(http, http.page("${http.address}/".toHttpUrl())) }
        val first = config.boards.firstOrNull()
        if (home.isEmpty() && first != null) return boardLinks(http.page(http.url(first, "index.html")))
        return home.ifEmpty(::boardsFromBareLinks)
    }

    /** Some front pages only link to a few boards, as "new" instead of "/new/". Those have the full list. */
    private fun boardsFromBareLinks(): List<ChanBoard> {
        val names = readable { bareLinks(http.page("${http.address}/".toHttpUrl())) }
        return names.asSequence().map { name -> readable { boardLinks(http.page(http.url(name, "index.html"))) } }
                .firstOrNull { it.isNotEmpty() }.orEmpty()
    }

    /** Empty when the page is missing or can't be reached. A browser check still counts as an error. */
    private fun <T> readable(read: () -> List<T>): List<T> = try {
        read()
    } catch (e: BrowserCheckException) {
        throw e
    } catch (e: IOException) {
        emptyList()
    } catch (e: HttpException) {
        emptyList()
    }

    override fun catalog(board: String): List<ChanPost> {
        val pages = try {
            http.json(http.url(board, "catalog.json"))
        } catch (e: HttpException) {
            if (e.code() != 404) throw e
            return pageInstead(e) { VichanPages.catalog(http.page(http.url(board, "catalog.html"))) }
        }
        learnFileAddresses(board)
        val threads = pages.asList().mapNotNull { it.asObjectOrNull() }.flatMap { it.objects("threads") }
        val posts = threads.mapNotNull { post(board, it) }
        if (threads.any(::leavesOutFile)) {
            val thumbs = orEmpty { VichanPages.thumbnails(http.page(http.url(board, "catalog.html"))) }
            val incomplete = threads.filter(::leavesOutFile).map { it.long("no") }.toSet()
            posts.filter { it.no in incomplete }.forEach { post -> thumbs[post.no]?.let { SiteFiles.attach(post, listOf(it)) } }
        }
        return posts
    }

    /** A file was described without the name the site saved it under. */
    private fun leavesOutFile(json: JsonObject) = json.text("ext") != null && json.text("tim") == null &&
            json.text("ext")?.endsWith("deleted") == false && !json.flag("filedeleted")

    /** For sites without the data feed. When the page is missing too, the first error stands. */
    private fun pageInstead(error: HttpException, read: () -> List<ChanPost>): List<ChanPost> = try {
        read().ifEmpty { throw error }
    } catch (e: HttpException) {
        throw error
    }

    private fun <T> orEmpty(read: () -> Map<Long, T>): Map<Long, T> = try {
        read()
    } catch (e: IOException) {
        emptyMap()
    } catch (e: HttpException) {
        emptyMap()
    }

    override fun thread(board: String, threadId: Long): List<ChanPost> {
        val folder = config.threadFolder
        val json = try {
            http.json(http.url(board, folder, "$threadId.json"))
        } catch (e: HttpException) {
            // Before the board page was read, the folder is only a guess.
            readBoardPage(board)
            if (e.code() != 404) throw e
            if (config.threadFolder == folder) {
                return pageInstead(e) { VichanPages.thread(http.page(threadUrl(board, threadId).toHttpUrl()), threadId) }
            }
            http.json(http.url(board, config.threadFolder, "$threadId.json"))
        }
        learnFileAddresses(board)
        val entries = json.asObjectOrNull()?.objects("posts").orEmpty()
        val posts = entries.mapNotNull { post(board, it) }
        if (entries.any(::leavesOutFile)) {
            val files = orEmpty { VichanPages.files(http.page(threadUrl(board, threadId).toHttpUrl()), threadId) }
            val incomplete = entries.filter(::leavesOutFile).map { it.long("no") }.toSet()
            posts.filter { it.no in incomplete }
                    .forEach { post -> files[post.no]?.takeIf { it.isNotEmpty() }?.let { SiteFiles.attach(post, it) } }
        }
        return posts
    }

    override fun threadUrl(board: String, threadId: Long): String =
            http.url(board, config.threadFolder, "$threadId.html").toString()

    private fun post(board: String, json: JsonObject): ChanPost? {
        val number = json.long("no")
        if (number <= 0) return null
        val post = ChanPost()
        post.no = number
        post.resto = json.int("resto")
        post.time = json.long("time")
        post.name = (json.text("name") ?: "Anonymous") + flagText(json.text("country"))
        post.trip = json.text("trip")
        post.id = json.text("id")
        post.capcode = json.text("capcode")
        post.countryName = json.text("country_name")
        post.email = json.text("email")
        post.sub = json.text("sub")
        post.com = listOfNotNull(json.text("com"), embedLink(json.text("embed"))).joinToString("<br>").ifEmpty { null }
        post.isSticky = json.flag("sticky")
        post.isClosed = json.flag("locked")
        post.replies = json.int("replies")
        // Newer versions list every file under "files" and leave the post itself without one.
        val files = (listOf(json) + json.objects("extra_files") + json.objects("additional_files") + json.objects("files"))
                .mapNotNull { file(board, it) }.distinctBy { it.url }
        // Some sites count only pictures in replies, and leave the first post's out.
        post.images = json.int("images") + json.int("omitted_images")
        SiteFiles.attach(post, files)
        return post
    }

    private fun file(board: String, json: JsonObject): SiteFile? {
        val name = json.text("tim") ?: return null
        val ext = (json.text("ext") ?: return null).let { if (it.startsWith(".")) it else ".$it" }
        if (json.flag("filedeleted") || ext == ".deleted" || name == "deleted") return null
        val store = json.flag("fpath")
        fun address(host: String, thumb: Boolean, ending: String): String {
            val url = host.ifEmpty { http.address }.toHttpUrl().newBuilder()
            when {
                store -> url.addPathSegment("file_store").apply { if (thumb) addPathSegment("thumb") }
                // Files kept by date come as "/177/63/1", below a folder for each size.
                name.startsWith("/") -> url.addPathSegment(if (thumb) "thumb" else "src")
                // Files brought in from elsewhere keep a whole path as their name.
                name.contains('/') -> Unit
                else -> url.addPathSegment(board).addPathSegment(if (thumb) "thumb" else "src")
            }
            val path = if (thumb && !store && !name.startsWith("/")) name.replace(OWN_FOLDER, "/thumb/") else name.trimStart('/')
            return url.addPathSegments(path + ending).build().toString()
        }
        val kind = ext.lowercase()
        val video = kind in VIDEO
        val image = kind in IMAGE
        val odd = config.oddThumbExts[kind]
        val filePath = json.text("file_path")?.takeIf { it.startsWith("/") }
        val thumbPath = json.text("thumb_path")?.takeIf { it.startsWith("/") }
        val thumb = when {
            thumbPath != null -> http.resolve(thumbPath)
            json.int("tn_w") <= 0 && json.int("tn_h") <= 0 && !video && !image -> ""
            odd != null -> address(config.thumbHost, true, odd)
            video -> address(config.thumbHost, true, ".jpg")
            image || kind == ".pdf" && config.usualThumbExt.isNotEmpty() ->
                address(config.thumbHost, true, config.usualThumbExt.ifEmpty { ext })
            // Music and the like only get the site's own icon.
            else -> ""
        }
        return SiteFile(filePath?.let(http::resolve) ?: address(config.fileHost, false, ext), thumb,
                plain(json.text("filename")).removeSuffix(ext), ext, json.int("fsize"), json.int("w"), json.int("h"),
                json.int("tn_w"), json.int("tn_h"), json.flag("spoiler"))
    }

    private fun embedLink(embed: String?): String? {
        if (embed == null) return null
        val parsed = org.jsoup.Jsoup.parse(embed, http.address)
        val link = parsed.selectFirst("a[href]")?.absUrl("href") ?: parsed.selectFirst("iframe[src]")?.absUrl("src")
        val video = YOUTUBE_ID.find(embed)?.groupValues?.get(1)
        return when {
            video != null -> "https://www.youtube.com/watch?v=$video"
            !link.isNullOrEmpty() -> link
            else -> embed.takeIf { it.startsWith("http") }
        }
    }

    /**
     * The data feed never says where files are kept or which ending thumbnails have, and sites
     * differ and change both. The board's own page shows it, so look once each time the app runs.
     * What was learned last time is nearly always still right, so then nobody has to wait for it.
     */
    private fun learnFileAddresses(board: String) {
        if (learned) return
        if (config.fileHost.isEmpty()) readBoardPage(board) else Schedulers.io().scheduleDirect { readBoardPage(board) }
    }

    @Synchronized
    private fun readBoardPage(board: String) {
        if (learned) return
        learned = true
        try {
            val page = http.page(http.url(board, "index.html"))
            remember { learnFrom(page, it) }
        } catch (e: BrowserCheckException) {
            // Asking again with every thread wouldn't change the answer.
        } catch (e: IOException) {
            // The connection dropped. What is already known applies until the next try.
            learned = false
        } catch (e: RuntimeException) {
            // The page was missing or unreadable.
        }
    }

    // ---- posting

    private class PostForm(val board: String, val threadId: Long, val url: String, val action: String,
                           val fields: Map<String, String>, val fileFields: List<String>, val textField: String?,
                           val hasSpoiler: Boolean, val maxPassword: Int)

    override fun captcha(board: String, threadId: Long): Captcha {
        if (wantsOwnPage || config.id in OWN_PAGE_ONLY) return Captcha.Page(formUrl(board, threadId), ownFormOnly = true)
        val url = if (threadId > 0) threadUrl(board, threadId) else http.url(board, "index.html").toString()
        val page = http.page(url.toHttpUrl())
        val element = page.selectFirst("form[name=post]") ?: page.selectFirst("form[action*=post.php]")
                ?: return Captcha.Page(formUrl(board, threadId))
        form = readForm(board, threadId, url, element)

        widget(element, url)?.let { return it }
        if (element.selectFirst("[name=$SCRIPTED_ANSWER]") != null) return scriptedCaptcha(board, threadId, url, page, element)
        CAPTCHA_SCRIPT.find(element.html())?.destructured?.let { (provider, letters) -> return picture(provider, letters) }
        element.selectFirst("input[name=simple_spam]")?.let { input ->
            val question = input.closest("tr")?.selectFirst("th")?.text()
            return Captcha.Text("simple_spam", null, question, Long.MAX_VALUE)
        }
        // One site only wants its captcha from visitors on its hidden address, and says so next to it.
        val known = element.selectFirst("input[name~=(?i)captcha]")
                ?.takeUnless { it.closest("tr")?.text()?.contains("tor only", ignoreCase = true) == true }
        return if (known != null || captchaDemanded(board)) Captcha.Page(formUrl(board, threadId)) else Captcha.None
    }

    /**
     * Some sites keep their captcha hidden until they want it, which they say with a cookie. The key
     * for it is in the site's main script.
     */
    private fun scriptedCaptcha(board: String, threadId: Long, url: String, page: Element, form: Element): Captcha {
        val hidden = form.selectFirst("#captcha")?.attr("style")?.contains("none") == true
        if (hidden && http.cookie("captcha-required") != "1" && !captchaDemanded(board)) return Captcha.None
        val script = page.select("script[src*=main.js]").firstOrNull()?.absUrl("src").orEmpty()
        val key = if (script.isEmpty()) null else
            HCAPTCHA_KEY.find(http.bytes(script.toHttpUrl()).toString(Charsets.UTF_8))?.groupValues?.get(1)
        return if (key == null) Captcha.Page(formUrl(board, threadId)) else Captcha.Widget(Captcha.Provider.HCAPTCHA, key, url)
    }

    private fun picture(provider: String, letters: String): Captcha {
        val url = http.resolve(provider).toHttpUrl().newBuilder()
                .addQueryParameter("mode", "get").addQueryParameter("extra", letters).build()
        val json = http.json(url).asObjectOrNull() ?: throw IOException("The site sent no captcha")
        val image = INLINE_IMAGE.find(json.text("captchahtml").orEmpty())?.groupValues?.get(1)
        val cookie = json.text("cookie")
        if (image == null || cookie == null) throw IOException("The site sent no captcha")
        val seconds = json.long("expires_in").takeIf { it > 0 } ?: 120
        return Captcha.Text(cookie, okio.ByteString.run { image.decodeBase64() }?.toByteArray(), null,
                System.currentTimeMillis() + seconds * 1000)
    }

    private fun readForm(board: String, threadId: Long, url: String, element: Element): PostForm {
        val fields = LinkedHashMap<String, String>()
        for (input in element.select("input[name], textarea[name], select[name]")) {
            val type = input.attr("type").lowercase()
            if (type in listOf("file", "button", "image", "reset") || (type == "checkbox" || type == "radio") && !input.hasAttr("checked")) continue
            // Only the button that sends the form counts, never the one for deleting.
            if (type == "submit" && input.attr("name") != "post") continue
            fields[input.attr("name")] = when (input.normalName()) {
                "textarea" -> input.wholeText()
                "select" -> (input.selectFirst("option[selected]") ?: input.selectFirst("option"))?.`val`().orEmpty()
                else -> input.`val`()
            }
        }
        val files = element.select("input[type=file][name]").map { it.attr("name") }
        var action = element.absUrl("action").ifEmpty { http.resolve("/post.php") }
        if (config.id == EIGHT_KUN) {
            // What the site's own scripts change before they send the form.
            action = "$EIGHT_KUN_POSTING/post.php"
            fields.remove("nojs")
            fields["domain_name_post"] = EIGHT_KUN
        }
        return PostForm(board, threadId, url, action, fields,
                fileFields(files.filterNot { it.contains("url") }, element.html()),
                element.selectFirst("textarea[name=body]")?.attr("name"),
                element.selectFirst("input[name=spoiler]") != null,
                element.selectFirst("input[name=password]")?.attr("maxlength")?.toIntOrNull()?.takeIf { it > 0 } ?: MAX_PASSWORD)
    }

    /** What the site calls each file. Its own scripts name them "file", "file2", "file3" and so on. */
    private fun fileFields(inputs: List<String>, form: String): List<String> {
        val most = FILE_SELECTOR.find(form)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        return when {
            inputs.size > 1 || most < 1 -> inputs.distinct()
            inputs.isEmpty() -> inputs
            else -> (1..most.coerceAtMost(MAX_FILES)).map { if (it == 1) "file" else "file$it" }
        }
    }

    override fun maxFiles(board: String, threadId: Long): Int? =
            form?.takeIf { it.board == board && it.threadId == threadId }?.fileFields?.size

    override fun post(draft: Draft, answer: CaptchaAnswer?): PostingProtocol.Receipt {
        val form = this.form?.takeIf { it.board == draft.board && it.threadId == draft.threadId }
                ?: throw refused(draft.board, "The reply form is out of date. Please try again.")
        // Its hidden fields only work once.
        this.form = null

        val fields = LinkedHashMap(form.fields)
        if (fields["post"].isNullOrEmpty()) fields["post"] = if (draft.threadId > 0) "New Reply" else "New Topic"
        fields["board"] = draft.board
        if (draft.threadId > 0) fields["thread"] = draft.threadId.toString() else fields.remove("thread")
        fields["name"] = draft.name
        fields["email"] = draft.email
        fields["subject"] = draft.subject
        fields[form.textField ?: "body"] = draft.comment
        fields["password"] = draft.password.take(form.maxPassword)
        fields["json_response"] = "1"
        if (draft.spoiler && form.hasSpoiler) fields["spoiler"] = "on"
        if (answer != null) addAnswer(fields, answer)

        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
        fields.forEach { (name, value) -> body.addFormDataPart(name, value) }
        draft.files.forEachIndexed { index, file ->
            val field = form.fileFields.getOrNull(index) ?: throw PostRefusedException(tooManyFiles(form.fileFields.size))
            body.addFormDataPart(field, file.name, file.asRequestBody(mimeType(file.name).toMediaTypeOrNull()))
        }
        val reply = http.send(form.action.toHttpUrl(), body.build(), form.url)
        return receipt(draft, reply)
    }

    private fun addAnswer(fields: MutableMap<String, String>, answer: CaptchaAnswer) {
        val value = answer.values.firstOrNull().orEmpty()
        val provider = Captcha.Provider.values().firstOrNull { it.name == answer.id }
        when {
            provider != null -> {
                fields[provider.field] = value
                if (SCRIPTED_ANSWER in fields) {
                    fields[SCRIPTED_ANSWER] = value
                    fields["captcha-form-id"] = List(8) { ('a'..'z').random() }.joinToString("")
                }
            }
            answer.id == "simple_spam" -> fields["simple_spam"] = value
            else -> {
                fields["captcha_cookie"] = answer.id
                fields["captcha_text"] = value
            }
        }
    }

    private fun receipt(draft: Draft, reply: Reply): PostingProtocol.Receipt {
        val json = reply.json.asObjectOrNull()
        if (config.id == EIGHT_KUN && (EIGHT_KUN_CHECK.containsMatchIn(reply.text)
                        || json?.text("error")?.contains("captcha", ignoreCase = true) == true)) {
            throw eightKunCheck()
        }
        if (json == null) {
            val message = org.jsoup.Jsoup.parse(reply.text).select("h1 ~ h2, h2").firstOrNull()?.text()
            throw if (message.isNullOrBlank()) unclear(draft.board, reply) else refused(draft.board, message)
        }
        json.text("error")?.let {
            val page = LINK_IN_MESSAGE.find(it)?.groupValues?.get(1)?.let(http::resolve)
            throw refused(draft.board, it, page)
        }
        if (json.flag("captcha")) throw refused(draft.board, "This board needs a captcha. Please send again.")
        val numbers = THREAD_AND_POST.find(json.text("redirect").orEmpty())?.groupValues
        val thread = draft.threadId.takeIf { it > 0 } ?: numbers?.get(1)?.toLongOrNull() ?: 0
        val post = json.long("id").takeIf { it > 0 } ?: numbers?.get(2)?.toLongOrNull() ?: 0
        if (post <= 0) throw PostUnconfirmedException()
        return PostingProtocol.Receipt(thread, post)
    }

    // ---- deleting

    // The first is what the form allows, the second what the database keeps when a form allows more.
    override fun passwords(full: String): List<String> = listOf(full.take(MAX_PASSWORD), full.take(MAX_SAVED_PASSWORD), full).distinct()

    override fun delete(board: String, threadId: Long, postId: Long, password: String, answer: CaptchaAnswer?) {
        val url = threadUrl(board, threadId)
        // Its address differs between sites. When the page can't be read, the usual one is as good a guess as any.
        val form = try {
            http.page(url.toHttpUrl()).selectFirst("form[name=postcontrols]")
        } catch (e: BrowserCheckException) {
            throw e
        } catch (e: IOException) {
            null
        } catch (e: HttpException) {
            null
        }
        val action = if (config.id == EIGHT_KUN) "$EIGHT_KUN_POSTING/delete_post.php"
                else form?.absUrl("action").orEmpty().ifEmpty { http.resolve("/post.php") }
        val fields = FormBody.Builder()
                .add("board", form?.selectFirst("input[type=hidden][name=board]")?.`val`().orEmpty().ifEmpty { board })
                .add("delete_$postId", "on")
                .add("password", password)
                .add("delete", "Delete")
                .add("json_response", "1")
                .build()
        val reply = http.send(action.toHttpUrl(), fields, url, repeatable = true)
        val json = reply.json.asObjectOrNull()
        if (json != null) {
            if (json.flag("success")) return
            if (config.id == EIGHT_KUN && EIGHT_KUN_CHECK.containsMatchIn(reply.text)) throw eightKunCheck()
            throw notDeleted(board, json.text("error"))
        }
        val page = org.jsoup.Jsoup.parse(reply.text)
        // Without data as an answer, sites go back to the board. That is no error, but no promise either.
        if (page.selectFirst("form[name=postcontrols], form[name=post]") != null) throw DeletionUnclearException()
        val message = page.selectFirst("h1 ~ h2, h2")?.text()
        throw if (!message.isNullOrBlank()) notDeleted(board, message)
                else if (reply.code < 400 || reply.code >= 500) DeletionUnclearException() else unclear(board, reply)
    }

    private fun eightKunCheck() = PostRefusedException(
            "8kun asks everyone for a captcha once a day. Open its page, solve it, then send again.",
            "$EIGHT_KUN_POSTING/captcha-post.php")

    companion object {
        const val EIGHT_KUN = "8kun.top"
        const val EIGHT_KUN_FILES = "https://nerv.8kun.top"
        // Checks that a person used the form on its page.
        private val OWN_PAGE_ONLY = setOf("soyjak.st", "soyjak.party")
        const val KISSU = "original.kissu.moe"
        private val KISSU_BOARDS = mapOf("qa" to "Questions & Answers", "jp" to "2D/Random", "maho" to "Computer Tech",
                "poll" to "Polling & Honesty", "b" to "Site Meta", "f" to "Files/Flash", "ec" to "Ecchi")
        private const val EIGHT_KUN_POSTING = "https://sys.8kun.top"
        private val EIGHT_KUN_CHECK = Regex("^\\s*\\{\"(?:captcha|k_n_m_n|hcaptcha|popcaptcha)\"\\s*:\\s*true")

        // Pages that look like boards but show threads from all of them, which can't be opened there.
        private val COLLECTIONS = mapOf("leftypol.org" to setOf("sfw", "alt"), "leftychan.net" to setOf("sfw", "alt"),
                "syn-ch.org" to setOf("0"), "witchan.org" to setOf("pan", "lot"),
                "azu.nfshost.com" to setOf("archive"),
                "sushigirl.cafe" to setOf("kaitensushi", "chat"))

        private val VIDEO = setOf(".webm", ".mp4", ".mov", ".ogv", ".m4v")
        private val IMAGE = setOf(".jpg", ".jpeg", ".png", ".gif", ".webp", ".bmp", ".avif", ".jfif")
        private val COMMON = setOf(".jpg", ".jpeg", ".png")
        private val OWN_FOLDER = Regex("/src/(?=[^/]+$)")
        private val YOUTUBE_ID = Regex("(?:youtube(?:-nocookie)?\\.com/(?:embed/|watch\\?v=|v/)|youtu\\.be/|ytimg\\.com/vi/|youtube\\.com/vi/)([A-Za-z0-9_-]{11})")
        private const val MAX_FILES = 20
        private val FILE_SELECTOR = Regex("init_file_selector\\(\\s*(\\d+)")
        private val CAPTCHA_SCRIPT = Regex("load_captcha\\(\\s*[\"']([^\"']+)[\"']\\s*,\\s*[\"']([^\"']*)[\"']")
        private const val SCRIPTED_ANSWER = "captcha-response"
        // What every known form of this software allows.
        private const val MAX_PASSWORD = 18
        private const val MAX_SAVED_PASSWORD = 20
        private val HCAPTCHA_KEY = Regex("hcaptcha\\.render\\([^)]{0,200}?sitekey:\\s*[\"']([0-9a-fA-F-]+)[\"']")
        private val INLINE_IMAGE = Regex("data:image/[a-z+]+;base64,([A-Za-z0-9+/=\\s]+)")
        private val THREAD_AND_POST = Regex("/(?:res|thread)/(\\d+)[^#]*(?:#q?(\\d+))?")
        private val THREAD_LINK = Regex("^(?:https?://[^/]+)?/[^/]+/(res|threads?)/\\d+[^/]*\\.html")
        private val LINK_IN_MESSAGE = Regex("href=[\"']([^\"']+)[\"']")
        private val BOARD_LINK = Regex("^/([^/?#]+)/(?:index\\.html|catalog\\.html)?$")
        private val BARE_BOARD = Regex("^/([A-Za-z0-9]{1,16})$")
        private val BARE_LINK = Regex("^/?([A-Za-z0-9]{1,16})$")
        private const val MAX_BARE_LINKS = 4
        private val NOT_BOARDS = setOf("mod.php", "static", "stylesheets", "inc", "user", "users", "banners", "js",
                "faq", "rules", "overboard", "ukko", "search", "all", "about", "news", "recent", "account", "login", "register", "wiki")

        /** Also looks at the pages inside [home], because some front pages keep their menu in one. */
        internal fun boardLinks(http: SiteHttp, home: Document): List<ChanBoard> {
            val own = boardLinks(home)
            if (own.isNotEmpty()) return own
            return home.select("frame[src], iframe[src]").asSequence()
                    .mapNotNull { it.absUrl("src").toHttpUrlOrNull() }
                    .filter { origin(it) == http.address }.distinct().take(3)
                    .map { frame ->
                        try {
                            boardLinks(http.page(frame))
                        } catch (e: IOException) {
                            emptyList()
                        } catch (e: HttpException) {
                            emptyList()
                        }
                    }.maxByOrNull { it.size }.orEmpty()
        }

        internal fun boardLinks(page: Document): List<ChanBoard> {
            val bars = page.select(".boardlist a[href], .boardlist-container a[href], nav a[href], #boardlist a[href]")
            // A menu can also hold nothing but help pages and the like.
            return boardsIn(bars, page)
                    .ifEmpty { boardsIn(page.select(".boardlist a[href]"), page, BARE_BOARD) }
                    .ifEmpty { boardsIn(page.select("a[href]"), page) }
        }

        /** A link's own words, without the board's name in front or a count of posts behind them. */
        private fun linkText(link: Element, name: String): String {
            val words = link.clone().apply { select(".badge").remove() }.text().trim('/', ' ')
            return words.removePrefix("$name/").trimStart(' ', '-', '\u2013', '\u2014').ifEmpty { words }
                    // Only a mention of the board somewhere on the page.
                    .takeUnless { it.startsWith(">>") || it.startsWith("Return ") }.orEmpty()
        }

        /** What may be boards on a front page that links to them without a slash at the end. */
        internal fun bareLinks(home: Document): List<String> = home.select("a[href]")
                .mapNotNull { BARE_LINK.find(it.attr("href"))?.groupValues?.get(1) }
                .filter { it.lowercase() !in NOT_BOARDS }.distinct().take(MAX_BARE_LINKS)

        private fun boardsIn(links: List<Element>, page: Document, pattern: Regex = BOARD_LINK): List<ChanBoard> {
            val site = page.location().toHttpUrlOrNull() ?: return emptyList()
            val boards = LinkedHashMap<String, ChanBoard>()
            for (link in links) {
                val target = link.absUrl("href").toHttpUrlOrNull() ?: continue
                if (target.host.removePrefix("www.") != site.host.removePrefix("www.")) continue
                val name = pattern.find(target.encodedPath)?.groupValues?.get(1)?.let { URLDecoder.decode(it, "UTF-8") } ?: continue
                if (name.lowercase() in NOT_BOARDS || name.contains('@') || name.length > 32) continue
                val title = link.attr("title").ifBlank { linkText(link, name) }
                if (name !in boards) {
                    boards[name] = ChanBoard().also {
                        it.name = name
                        it.title = title.ifBlank { "/$name/" }.let { text -> if (text == name) "/$name/" else text }
                        it.wsBoard = 0
                    }
                }
            }
            return boards.values.toList()
        }

        /** Works out file addresses from pictures on a board page: thumbnails link to the full file. */
        internal fun learnFrom(page: Document, config: SiteConfig): SiteConfig {
            val folder = page.select("a[href]").firstNotNullOfOrNull { THREAD_LINK.find(it.attr("href"))?.groupValues?.get(1) }
            return learnHosts(page, if (folder == null) config else config.copy(threadFolder = folder))
        }

        private fun learnHosts(page: Document, config: SiteConfig): SiteConfig {
            var fileHost: String? = null
            var thumbHost: String? = null
            val endings = ArrayList<Pair<String, String>>()
            for (image in page.select("a[href] > img[src*=/thumb/], a[href] > div > img[src*=/thumb/]")) {
                val thumb = image.absUrl("src")
                val file = image.closest("a")?.absUrl("href").orEmpty()
                if ("/src/" !in file && "/file_store/" !in file) continue
                val thumbUrl = thumb.toHttpUrlOrNull() ?: continue
                val fileUrl = file.toHttpUrlOrNull() ?: continue
                // Videos may open in the site's player, which gets the file's address.
                val name = (fileUrl.queryParameter("v") ?: fileUrl.pathSegments.last()).substringAfterLast('/')
                if (thumbUrl.pathSegments.last().substringBeforeLast('.') != name.substringBeforeLast('.')) continue
                thumbHost = origin(thumbUrl)
                fileHost = origin(fileUrl)
                val ext = "." + name.substringAfterLast('.')
                endings += ext to "." + thumbUrl.pathSegments.last().substringAfterLast('.')
            }
            if (fileHost == null || thumbHost == null) return config
            // The page links to full files on the site itself, but only the thumbnail host has them.
            if (config.id == EIGHT_KUN) fileHost = thumbHost
            // The usual kinds of pictures decide. Others often have an ending of their own.
            val pictures = endings.filter { it.first.lowercase() in COMMON }.ifEmpty { endings.filter { it.first.lowercase() in IMAGE } }
            // One odd thumbnail doesn't make a rule: at least half must have the other ending.
            val changed = pictures.filter { (own, shown) -> !own.equals(shown, ignoreCase = true) }
                    .groupingBy { it.second }.eachCount().maxByOrNull { it.value }?.key
                    ?.takeIf { other -> pictures.filter { !it.first.equals(other, ignoreCase = true) }.let { it.count { pair -> pair.second == other } * 2 >= it.size } }
            // Moving pictures often stay what they are, so they say nothing about the others.
            val keepOwn = pictures.any { (own, shown) -> own.equals(shown, ignoreCase = true) &&
                    !own.equals(".gif", ignoreCase = true) && !own.equals(config.usualThumbExt, ignoreCase = true) }
            val usual = changed ?: if (keepOwn) "" else config.usualThumbExt
            val odd = LinkedHashMap(config.oddThumbExts)
            for ((own, pairs) in endings.groupBy { it.first.lowercase() }) {
                val counts = pairs.groupingBy { it.second.lowercase() }.eachCount()
                val expected = counts[if (own in VIDEO) ".jpg" else usual.ifEmpty { own }.lowercase()] ?: 0
                val (shown, times) = counts.maxByOrNull { it.value }?.toPair() ?: continue
                when {
                    expected >= times -> odd.remove(own)
                    times > 1 || own !in COMMON -> odd[own] = shown
                }
            }
            return config.copy(
                    fileHost = if (fileHost == config.address) "" else fileHost,
                    thumbHost = if (thumbHost == config.address) "" else thumbHost,
                    thumbExt = (listOf(usual) + odd.map { "${it.key}=${it.value}" }).joinToString(";"))
        }
    }
}

internal fun mimeType(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
    "jpg", "jpeg", "jfif" -> "image/jpeg"
    "png" -> "image/png"
    "gif" -> "image/gif"
    "webp" -> "image/webp"
    "avif" -> "image/avif"
    "bmp" -> "image/bmp"
    "webm" -> "video/webm"
    "mp4" -> "video/mp4"
    "mp3" -> "audio/mpeg"
    "ogg" -> "audio/ogg"
    "flac" -> "audio/flac"
    "pdf" -> "application/pdf"
    else -> "application/octet-stream"
}
