package com.emogoth.android.phone.mimi.site.engine

import com.emogoth.android.phone.mimi.fourchan.PostingProtocol
import com.emogoth.android.phone.mimi.site.TextRules
import com.google.gson.JsonObject
import com.mimireader.chanlib.models.ChanBoard
import com.mimireader.chanlib.models.ChanPost
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URLDecoder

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

    override fun boards(): List<ChanBoard> {
        if (config.id == EIGHT_KUN) {
            return http.json(http.url("boards-top20.json")).let { json ->
                val list = json.asList().ifEmpty { json.asObjectOrNull()?.list("boards").orEmpty() }
                list.mapNotNull { it.asObjectOrNull() }.mapNotNull {
                    val uri = it.text("uri") ?: return@mapNotNull null
                    board(uri, it.text("title"), it.flag("sfw"))
                }
            }
        }
        // Small sites only list their boards in the bar at the top of each page.
        val home = try {
            boardLinks(http.page("${http.address}/".toHttpUrl()))
        } catch (e: BrowserCheckException) {
            throw e
        } catch (e: IOException) {
            emptyList()
        } catch (e: retrofit2.HttpException) {
            emptyList()
        }
        val first = config.boards.firstOrNull()
        return if (home.isEmpty() && first != null) boardLinks(http.page(http.url(first, "index.html"))) else home
    }

    override fun catalog(board: String): List<ChanPost> {
        val pages = http.json(http.url(board, "catalog.json"))
        learnFileAddresses(board)
        return pages.asList().mapNotNull { it.asObjectOrNull() }
                .flatMap { it.objects("threads") }
                .mapNotNull { post(board, it) }
    }

    override fun thread(board: String, threadId: Long): List<ChanPost> {
        val folder = config.threadFolder
        val json = try {
            http.json(http.url(board, folder, "$threadId.json"))
        } catch (e: retrofit2.HttpException) {
            // Before the board page was read, the folder is only a guess.
            learnFileAddresses(board)
            if (e.code() != 404 || config.threadFolder == folder) throw e
            http.json(http.url(board, config.threadFolder, "$threadId.json"))
        }
        learnFileAddresses(board)
        return json.asObjectOrNull()?.objects("posts").orEmpty().mapNotNull { post(board, it) }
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
        val files = (listOf(json) + json.objects("extra_files") + json.objects("additional_files"))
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
                // Files brought in from elsewhere keep a whole path as their name.
                name.contains('/') -> Unit
                else -> url.addPathSegment(board).addPathSegment(if (thumb) "thumb" else "src")
            }
            return url.addPathSegments(name + ending).build().toString()
        }
        val video = ext.lowercase() in VIDEO
        val image = ext.lowercase() in IMAGE
        val thumb = when {
            json.int("tn_w") <= 0 && json.int("tn_h") <= 0 && !video && !image -> ""
            video -> address(config.thumbHost, true, ".jpg")
            else -> address(config.thumbHost, true, config.thumbExt.ifEmpty { ext })
        }
        return SiteFile(address(config.fileHost, false, ext), thumb,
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
     */
    private fun learnFileAddresses(board: String) {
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
                           val fields: Map<String, String>, val fileField: String?, val textField: String?,
                           val hasSpoiler: Boolean)

    override fun captcha(board: String, threadId: Long): Captcha {
        val url = if (threadId > 0) threadUrl(board, threadId) else http.url(board, "index.html").toString()
        val page = http.page(url.toHttpUrl())
        val element = page.selectFirst("form[name=post]") ?: page.selectFirst("form[action*=post.php]")
                ?: return Captcha.Page(formUrl(board, threadId))
        form = readForm(board, threadId, url, element)

        widget(element, url)?.let { return it }
        CAPTCHA_SCRIPT.find(element.html())?.destructured?.let { (provider, letters) -> return picture(provider, letters) }
        if (config.id == EIGHT_KUN && captchaDemanded(board)) {
            return picture("/8chan-captcha/entrypoint.php", "abcdefghijklmnopqrstuvwxyz")
        }
        element.selectFirst("input[name=simple_spam]")?.let { input ->
            val question = input.closest("tr")?.selectFirst("th")?.text()
            return Captcha.Text("simple_spam", null, question, Long.MAX_VALUE)
        }
        val known = element.selectFirst("input[name~=(?i)captcha]")
        return if (known != null || captchaDemanded(board)) Captcha.Page(formUrl(board, threadId)) else Captcha.None
    }

    private fun widget(form: Element, url: String): Captcha? {
        for ((selector, provider) in WIDGETS) {
            val key = form.selectFirst(selector)?.attr("data-sitekey")
            if (!key.isNullOrEmpty()) return Captcha.Widget(provider, key, url)
        }
        return null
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
        return PostForm(board, threadId, url, element.absUrl("action").ifEmpty { http.resolve("/post.php") }, fields,
                files.firstOrNull { !it.contains("url") },
                element.selectFirst("textarea[name=body]")?.attr("name"),
                element.selectFirst("input[name=spoiler]") != null)
    }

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
        fields["password"] = draft.password
        fields["json_response"] = "1"
        if (draft.spoiler && form.hasSpoiler) fields["spoiler"] = "on"
        if (answer != null) addAnswer(fields, answer)

        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
        fields.forEach { (name, value) -> body.addFormDataPart(name, value) }
        draft.file?.let {
            val field = form.fileField ?: throw refused(draft.board, "This board doesn't accept files")
            body.addFormDataPart(field, it.name, it.asRequestBody(mimeType(it.name).toMediaTypeOrNull()))
        }
        val reply = http.send(form.action.toHttpUrl(), body.build(), form.url)
        return receipt(draft, reply)
    }

    private fun addAnswer(fields: MutableMap<String, String>, answer: CaptchaAnswer) {
        val value = answer.values.firstOrNull().orEmpty()
        val provider = Captcha.Provider.values().firstOrNull { it.name == answer.id }
        when {
            provider != null -> fields[provider.field] = value
            answer.id == "simple_spam" -> fields["simple_spam"] = value
            else -> {
                fields["captcha_cookie"] = answer.id
                fields["captcha_text"] = value
            }
        }
    }

    private fun receipt(draft: Draft, reply: Reply): PostingProtocol.Receipt {
        val json = reply.json.asObjectOrNull()
        if (json == null) {
            val message = org.jsoup.Jsoup.parse(reply.text).select("h1 ~ h2, h2").firstOrNull()?.text()
            throw if (reply.code != 200 || !message.isNullOrBlank()) refused(draft.board, message) else PostUnconfirmedException()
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

    companion object {
        const val EIGHT_KUN = "8kun.top"

        private val VIDEO = setOf(".webm", ".mp4", ".mov", ".ogv", ".m4v")
        private val IMAGE = setOf(".jpg", ".jpeg", ".png", ".gif", ".webp", ".bmp", ".avif", ".jfif")
        private val YOUTUBE_ID = Regex("(?:youtube(?:-nocookie)?\\.com/(?:embed/|watch\\?v=|v/)|youtu\\.be/|ytimg\\.com/vi/|youtube\\.com/vi/)([A-Za-z0-9_-]{11})")
        private val CAPTCHA_SCRIPT = Regex("load_captcha\\(\\s*[\"']([^\"']+)[\"']\\s*,\\s*[\"']([^\"']*)[\"']")
        private val INLINE_IMAGE = Regex("data:image/[a-z+]+;base64,([A-Za-z0-9+/=\\s]+)")
        private val THREAD_AND_POST = Regex("/(?:res|thread)/(\\d+)[^#]*(?:#q?(\\d+))?")
        private val THREAD_LINK = Regex("^(?:https?://[^/]+)?/[^/]+/(res|threads?)/\\d+[^/]*\\.html")
        private val LINK_IN_MESSAGE = Regex("href=[\"']([^\"']+)[\"']")
        private val BOARD_LINK = Regex("^/([^/?#]+)/(?:index\\.html|catalog\\.html)?$")
        private val WIDGETS = listOf(".h-captcha[data-sitekey]" to Captcha.Provider.HCAPTCHA,
                ".cf-turnstile[data-sitekey]" to Captcha.Provider.TURNSTILE,
                ".g-recaptcha[data-sitekey]" to Captcha.Provider.RECAPTCHA)
        private val NOT_BOARDS = setOf("mod.php", "static", "stylesheets", "inc", "user", "users", "banners", "js",
                "faq", "rules", "search", "all", "about", "news", "recent", "account", "login", "register", "wiki")

        internal fun boardLinks(page: Document): List<ChanBoard> {
            val bars = page.select(".boardlist a[href], .boardlist-container a[href], nav a[href], #boardlist a[href]")
            val links = bars.ifEmpty { page.select("a[href]") }
            val site = page.location().toHttpUrlOrNull() ?: return emptyList()
            val boards = LinkedHashMap<String, ChanBoard>()
            for (link in links) {
                val target = link.absUrl("href").toHttpUrlOrNull() ?: continue
                if (target.host.removePrefix("www.") != site.host.removePrefix("www.")) continue
                val name = BOARD_LINK.find(target.encodedPath)?.groupValues?.get(1)?.let { URLDecoder.decode(it, "UTF-8") } ?: continue
                if (name.lowercase() in NOT_BOARDS || name.contains('@') || name.length > 32) continue
                val title = link.attr("title").ifBlank { link.text().trim('/', ' ') }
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
                val name = fileUrl.pathSegments.last()
                if (thumbUrl.pathSegments.last().substringBeforeLast('.') != name.substringBeforeLast('.')) continue
                thumbHost = origin(thumbUrl)
                fileHost = origin(fileUrl)
                val ext = "." + name.substringAfterLast('.')
                if (ext.lowercase() in IMAGE) endings += ext to "." + thumbUrl.pathSegments.last().substringAfterLast('.')
            }
            if (fileHost == null || thumbHost == null) return config
            val changed = endings.firstOrNull { (own, shown) -> !own.equals(shown, ignoreCase = true) }?.second
            return config.copy(
                    fileHost = if (fileHost == config.address) "" else fileHost,
                    thumbHost = if (thumbHost == config.address) "" else thumbHost,
                    // With no pictures to compare, keep what was known.
                    thumbExt = if (endings.isEmpty()) config.thumbExt else changed.orEmpty())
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
