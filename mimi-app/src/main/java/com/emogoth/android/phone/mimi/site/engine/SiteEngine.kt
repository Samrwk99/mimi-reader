package com.emogoth.android.phone.mimi.site.engine

import com.emogoth.android.phone.mimi.fourchan.PostingProtocol
import com.emogoth.android.phone.mimi.site.TextRules
import com.mimireader.chanlib.models.ChanBoard
import com.mimireader.chanlib.models.ChanPost
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.io.File
import java.io.IOException

/** A post on its way to a site. [threadId] is 0 for a new thread. */
class Draft(
        val board: String,
        val threadId: Long,
        val name: String,
        val email: String,
        val subject: String,
        val comment: String,
        val password: String,
        val files: List<File> = emptyList(),
        val spoiler: Boolean = false,
        val flag: String = "")

/** What a site asks for before it accepts a post. The user always answers it. */
sealed class Captcha {
    object None : Captcha()

    /** A picture, a question, or both, answered with text. */
    class Text(val id: String, val image: ByteArray?, val question: String?, val expiresAt: Long) : Captcha()

    /** A picture made of [size] by [size] tiles, answered by picking tiles. */
    class Grid(val id: String, val image: ByteArray, val size: Int, val question: String?, val expiresAt: Long) : Captcha()

    /** A provider's own widget, which gives back a token once it is solved. */
    class Widget(val provider: Provider, val siteKey: String, val pageUrl: String) : Captcha()

    /** Anything the app can't show itself: the post has to be sent from the site's own page. */
    class Page(val url: String, val ownFormOnly: Boolean = false) : Captcha()

    enum class Provider(val field: String) {
        HCAPTCHA("h-captcha-response"), RECAPTCHA("g-recaptcha-response"), TURNSTILE("cf-turnstile-response")
    }
}

/** [values] has one entry for text and tokens, and one for each picked tile of a grid. */
class CaptchaAnswer(val id: String, val values: List<String>)

/** The site said no. [page] is where the user can sort it out, when the site has such a page. */
open class PostRefusedException(message: String, val page: String? = null) : IOException(message)

/** The site has the post, but it was made with another password. */
class WrongPasswordException(message: String) : PostRefusedException(message)

/** The site answered, but not in a way that shows whether the post is gone. */
class DeletionUnclearException : IOException("The site didn’t say whether the post was deleted.")

/** Nothing was posted, because the site wants a captcha first, or another one. */
class CaptchaWantedException(message: String) : PostRefusedException(message)

/** As in "Integrity payload missing. Is JavaScript enabled?" */
internal val WANTS_OWN_PAGE = Regex("integrity (?:payload|token|check)|enable javascript|javascript (?:is )?(?:enabled|disabled|required)", RegexOption.IGNORE_CASE)

/**
 * Nothing was posted, because the user has to do it on the site's own page. [ownFormOnly] when the
 * site checks that a person used its form, which nothing sent by the app itself can pass.
 */
class SitePageNeededException(val ownFormOnly: Boolean) : PostRefusedException("The site only takes this post from its own page.")

/** The site answered, but not in a way that shows whether the post went through. [said] is what it did say. */
class PostUnconfirmedException(val said: String = "") : IOException(
        "The site did not confirm the post. Check the thread before trying again; your text is still here." +
                if (said.isEmpty()) "" else "\nThe site said: $said")

/**
 * Reads and posts to every site that runs on one engine. Boards are the site's own names, without
 * the site added. Everything here blocks, so none of it may run on the main thread.
 */
abstract class SiteEngine(@Volatile var config: SiteConfig, protected val http: SiteHttp) {
    abstract val rules: TextRules

    abstract fun boards(): List<ChanBoard>

    /** First posts only, in the site's own order. */
    abstract fun catalog(board: String): List<ChanPost>

    abstract fun thread(board: String, threadId: Long): List<ChanPost>

    abstract fun threadUrl(board: String, threadId: Long): String

    open fun boardUrl(board: String): String = http.url(board, "").toString()

    open fun postUrl(board: String, threadId: Long, postId: Long): String = "${threadUrl(board, threadId)}#$postId"

    /** The page with the reply form, or the new thread form when [threadId] is 0. */
    fun formUrl(board: String, threadId: Long): String = if (threadId > 0) threadUrl(board, threadId) else boardUrl(board)

    abstract fun captcha(board: String, threadId: Long): Captcha

    /** How many files one post can have, asked right after [captcha]. Null when the site didn't say. */
    open fun maxFiles(board: String, threadId: Long): Int? = null

    protected fun tooManyFiles(most: Int): String = when (most) {
        0 -> "This board doesn't accept files."
        1 -> "This board only takes one file per post."
        else -> "This board only takes $most files per post."
    }

    /** What to tell the user before asking for a captcha, or null when [count] files are fine. */
    fun fileProblem(board: String, threadId: Long, count: Int): String? =
            maxFiles(board, threadId)?.takeIf { count > it }?.let(::tooManyFiles)

    abstract fun post(draft: Draft, answer: CaptchaAnswer?): PostingProtocol.Receipt

    // ---- deleting

    /** False when the site has no way for users to delete their posts. */
    open val canDelete: Boolean get() = true

    /**
     * What a post's password may look like on the site, likeliest first. Sites only keep the start of
     * a long one, and how much depends on the software and on the form the post was sent with.
     */
    abstract fun passwords(full: String): List<String>

    /** Most sites delete without one. */
    open fun deleteCaptcha(board: String, threadId: Long): Captcha = Captcha.None

    /** Returns once the site says that the post is gone. The first post takes the whole thread with it. */
    abstract fun delete(board: String, threadId: Long, postId: Long, password: String, answer: CaptchaAnswer?)

    protected fun notDeleted(board: String, message: String?): PostRefusedException {
        val text = plain(message)
        return if (PASSWORD.containsMatchIn(text)) WrongPasswordException(text.take(MAX_MESSAGE))
                else refused(board, text.ifEmpty { "The site refused to delete the post" })
    }

    /** Called when something worth remembering about the site was learned from its pages. */
    var onConfigChanged: (((SiteConfig) -> SiteConfig) -> Unit)? = null

    /** Only touches what was learned, because the user may have added a board in the meantime. */
    protected fun remember(learned: (SiteConfig) -> SiteConfig) {
        onConfigChanged?.invoke(learned) ?: synchronized(this) { config = learned(config) }
    }

    // Boards where a post was refused for lack of a captcha that the site hadn't announced.
    private val demanded = HashSet<String>()

    /** A captcha from another company, shown in [form] on the page at [url]. */
    protected fun widget(form: Element, url: String): Captcha? {
        for ((selector, provider) in WIDGETS) {
            val key = form.selectFirst(selector)?.attr("data-sitekey")
            if (!key.isNullOrEmpty()) return Captcha.Widget(provider, key, url)
        }
        return null
    }

    /** Some sites only take posts that their page's own scripts had a part in, and say so when they get another. */
    @Volatile
    protected var wantsOwnPage = false

    protected fun captchaDemanded(board: String): Boolean = synchronized(demanded) { board in demanded }

    /** Turns a site's message into an error, and remembers when it was about a missing captcha. */
    protected fun refused(board: String, message: String?, page: String? = null): PostRefusedException {
        val text = plain(message).ifEmpty { "The site refused the post" }
        if (WANTS_OWN_PAGE.containsMatchIn(text)) {
            wantsOwnPage = true
            return SitePageNeededException(ownFormOnly = true)
        }
        if (text.contains("captcha", ignoreCase = true) || text.contains("verification", ignoreCase = true)) {
            synchronized(demanded) { demanded.add(board) }
        }
        return if (page == null && text.contains("captcha", ignoreCase = true)) {
            CaptchaWantedException(text.take(MAX_MESSAGE))
        } else {
            PostRefusedException(text.take(MAX_MESSAGE), page)
        }
    }

    /** For an answer to a post that is a web page, where the site normally sends data. */
    protected fun unclear(board: String, reply: Reply): IOException {
        // Some sites want their terms accepted first, and send everything to that page until then.
        if (TERMS.containsMatchIn(reply.url.encodedPath)) {
            return PostRefusedException("The site wants you to accept its terms before you can post.", reply.url.toString())
        }
        val page = Jsoup.parse(reply.text)
        val said = page.title().ifBlank { page.text() }.trim().take(MAX_QUOTE)
        // A busy server can still have taken the post.
        if (reply.code == 200 || reply.code >= 500) return PostUnconfirmedException(said.ifEmpty { if (reply.code == 200) "" else "Error ${reply.code}" })
        return refused(board, "The site answered with error ${reply.code}" + if (said.isEmpty()) "" else ": $said")
    }

    protected fun plain(html: String?): String = if (html.isNullOrBlank()) "" else Jsoup.parse(html).text().trim()

    protected fun board(name: String, title: String?, safeForWork: Boolean): ChanBoard = ChanBoard().also {
        it.name = name
        // The board list leaves out boards without a title.
        it.title = title?.trim().takeUnless { text -> text.isNullOrEmpty() } ?: "/$name/"
        it.wsBoard = if (safeForWork) 1 else 0
    }

    /** Country codes as a flag character. Engines draw these from one big image the app can't use. */
    protected fun flagText(code: String?): String {
        val letters = code?.uppercase(java.util.Locale.ROOT) ?: return ""
        if (letters.length != 2 || letters.any { it !in 'A'..'Z' }) return ""
        return letters.map { String(Character.toChars(0x1F1E6 + (it - 'A'))) }.joinToString("", " ")
    }

    private companion object {
        val WIDGETS = listOf(".h-captcha[data-sitekey]" to Captcha.Provider.HCAPTCHA,
                ".cf-turnstile[data-sitekey]" to Captcha.Provider.TURNSTILE,
                ".g-recaptcha[data-sitekey]" to Captcha.Provider.RECAPTCHA)
        const val MAX_MESSAGE = 1000
        const val MAX_QUOTE = 150
        // Sites answer in their own language.
        val PASSWORD = Regex("password|пароль|contraseña|mot de passe|passwor[dt]|hasło|senha|パスワード|削除キー", RegexOption.IGNORE_CASE)
        val TERMS = Regex("disclaimer|terms|/tos", RegexOption.IGNORE_CASE)
    }
}
