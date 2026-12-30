package com.emogoth.android.phone.mimi.site

import com.emogoth.android.phone.mimi.site.engine.Captcha
import com.emogoth.android.phone.mimi.site.engine.CaptchaAnswer
import com.emogoth.android.phone.mimi.site.engine.EngineType
import com.emogoth.android.phone.mimi.site.engine.SiteConfig
import com.emogoth.android.phone.mimi.site.engine.SiteDetector
import com.emogoth.android.phone.mimi.site.engine.SiteEngine
import com.emogoth.android.phone.mimi.site.engine.SiteFiles
import com.emogoth.android.phone.mimi.site.engine.SiteHttp
import com.emogoth.android.phone.mimi.util.HttpClientFactory
import com.emogoth.android.phone.mimi.util.InvalidApiResponseException
import com.mimireader.chanlib.ChanConnector
import com.mimireader.chanlib.models.ArchivedChanThread
import com.mimireader.chanlib.models.ChanArchive
import com.mimireader.chanlib.models.ChanBoard
import com.mimireader.chanlib.models.ChanCatalog
import com.mimireader.chanlib.models.ChanPost
import com.mimireader.chanlib.models.ChanThread
import com.mimireader.chanlib.util.CommentParser
import io.reactivex.Single
import io.reactivex.schedulers.Schedulers
import java.io.IOException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import retrofit2.HttpException
import retrofit2.Response

/** A site the user added, read through one of the engines. */
class AddedSite(config: SiteConfig, private val onConfigChanged: (SiteConfig) -> Unit = {}) : Site() {
    @Volatile
    var config: SiteConfig = config
        private set

    override val id: String = config.id
    override val name: String = config.id

    private var engine: Pair<OkHttpClient, SiteEngine>? = null

    /** The same engine each time, because it remembers what it learned and the form being filled in. */
    @Synchronized
    fun engine(client: OkHttpClient): SiteEngine {
        engine?.let { (used, existing) -> if (used === client) return existing }
        val created = SiteDetector.create(config, SiteHttp(client, id, config.address))
        created.onConfigChanged = { change(it) }
        engine = client to created
        return created
    }

    /** Changes what is remembered about the site, both here and in the engine that is in use. */
    @Synchronized
    fun change(edit: (SiteConfig) -> SiteConfig) {
        val changed = edit(config)
        if (changed == config) return
        config = changed
        engine?.second?.config = changed
        addresses.config = changed
        onConfigChanged(changed)
    }

    /**
     * Adds a board the site doesn't list, once the site has shown that it exists. Blocks, and fails
     * with the site's own error when the board can't be opened.
     */
    fun addBoard(client: OkHttpClient, board: String) {
        engine(client).catalog(board)
        change { if (board in it.boards) it else it.copy(boards = it.boards + board) }
    }

    // Building addresses needs no connection.
    private val addresses: SiteEngine by lazy {
        SiteDetector.create(config, SiteHttp(OkHttpClient(), id, config.address))
    }

    override fun connector(client: OkHttpClient): ChanConnector = SiteConnector(this, engine(client))

    override fun commentParser(): CommentParser.Builder = SiteCommentParser.Builder(addresses.rules, "${config.address}/")

    override fun mediaUrl(boardName: String, post: ChanPost): String = SiteFiles.of(post).firstOrNull()?.url.orEmpty()

    override fun thumbnailUrl(boardName: String, post: ChanPost): String = SiteFiles.of(post).firstOrNull()?.thumb.orEmpty()

    /** History keeps the whole address, because it can't be worked out from a file name. */
    override fun savedThumbnail(post: ChanPost): String = SiteFiles.of(post).firstOrNull()?.thumb.orEmpty()

    override fun savedThumbnailUrl(boardName: String, savedName: String): String =
            if (savedName.startsWith("http")) savedName else ""

    /** Empty, so the app's own placeholder is shown. */
    override fun spoilerUrl(boardName: String, post: ChanPost): String = ""

    override fun flagUrl(post: ChanPost): String? = SiteFiles.flagUrl(post)

    override fun threadUrl(boardName: String, threadId: Long): String =
            addresses.threadUrl(BoardName.path(boardName), threadId)

    override fun postUrl(boardName: String, threadId: Long, postId: Long): String =
            if (postId == threadId) threadUrl(boardName, threadId)
            else addresses.postUrl(BoardName.path(boardName), threadId, postId)

    /** Every site reports differently, so this opens the post on the site itself. */
    override fun reportUrl(boardName: String, threadId: Long, postId: Long): String = postUrl(boardName, threadId, postId)

    override fun boardUrl(boardName: String): String = formUrl(boardName, 0)

    /** The page with the site's own reply form. */
    fun formUrl(boardName: String, threadId: Long): String = addresses.formUrl(BoardName.path(boardName), threadId)

    override val canDelete: Boolean get() = addresses.canDelete

    override fun passwords(full: String): List<String> = addresses.passwords(full)

    override fun deleteCaptcha(boardName: String, threadId: Long): Captcha =
            engine(HttpClientFactory.getInstance().client).deleteCaptcha(BoardName.path(boardName), threadId)

    override fun delete(boardName: String, threadId: Long, postId: Long, password: String, answer: CaptchaAnswer?) =
            engine(HttpClientFactory.getInstance().client).delete(BoardName.path(boardName), threadId, postId, password, answer)

    override val hasSpoilers: Boolean
        get() = config.engine != EngineType.FUTABA && config.engine != EngineType.DVACH

    /** The thread an address of this site leads to, or null when it leads anywhere else. */
    fun findThread(url: HttpUrl): ThreadLink? {
        val own = baseDomain(config.address.toHttpUrl().host)
        val host = baseDomain(url.host)
        val path = url.pathSegments
        if (path.size != 3 || path[1] !in THREAD_FOLDERS || path[0].isEmpty()) return null
        val board = when {
            config.engine == EngineType.FUTABA && host.endsWith(".$own") -> "${host.removeSuffix(".$own")}.${path[0]}"
            config.engine == EngineType.FUTABA || host != own -> return null
            else -> path[0]
        }
        // Some sites add a title or the number of shown posts, as in "123-title.html" or "123+50.html".
        val thread = path[2].takeWhile { it.isDigit() }.toLongOrNull() ?: return null
        return if (thread > 0) ThreadLink(BoardName.of(board, id), thread) else null
    }

    /** Whether an address belongs to this site, including the hosts it keeps files on. */
    fun owns(host: String): Boolean {
        return listOf(config.address, config.fileHost, config.thumbHost).any {
            it.isNotEmpty() && baseDomain(it.toHttpUrl().host).let { own -> host == own || host.endsWith(".$own") }
        }
    }

    private fun baseDomain(host: String): String = host.removePrefix("www.")

    private companion object {
        val THREAD_FOLDERS = setOf("res", "thread", "threads", "last")
    }
}

/** [boardName] already names the site, as described in [BoardName]. */
class ThreadLink(val boardName: String, val threadId: Long)

private class SiteConnector(private val site: AddedSite, private val engine: SiteEngine) : ChanConnector() {
    private fun <T> onIo(work: () -> T): Single<T> = Single.fromCallable {
        try {
            work()
        } catch (e: IOException) {
            // Remembered here too, so checks for new posts don't keep asking a site that is waiting.
            SiteChecks.find(e)
            throw e
        }
    }.subscribeOn(Schedulers.io())

    private fun fullName(board: String) = BoardName.of(board, site.id)

    override fun fetchBoards(): Single<List<ChanBoard>> = onIo {
        val typed = site.config.boards
        val listed = if (typed.isEmpty() || site.config.listsBoards) engine.boards() else try {
            // A site without a list still has the boards the user typed.
            engine.boards()
        } catch (e: IOException) {
            emptyList()
        } catch (e: HttpException) {
            emptyList()
        }
        if (listed.isNotEmpty()) site.change { it.copy(listsBoards = true) }
        val extra = typed.filter { name -> listed.none { it.name == name } }.map { name ->
            ChanBoard().also {
                it.name = name
                it.title = "/$name/"
            }
        }
        (listed + extra).onEach { it.name = fullName(it.name) }
    }

    override fun fetchCatalog(boardName: String): Single<ChanCatalog> = onIo {
        val posts = engine.catalog(BoardName.path(boardName))
        SiteChecks.passed(site.id)
        ChanCatalog().also {
            it.boardName = boardName
            it.addPosts(posts)
        }
    }

    override fun fetchThread(boardName: String, threadId: Long, cacheControl: String): Single<ChanThread> = onIo {
        val posts = engine.thread(BoardName.path(boardName), threadId)
        if (posts.isEmpty()) throw InvalidApiResponseException("Thread $threadId has no posts")
        SiteChecks.passed(site.id)
        ChanThread(boardName, threadId, posts)
    }

    override fun fetchArchives(): Single<List<ChanArchive>> = Single.just(emptyList())

    override fun fetchArchivedThread(board: String, threadId: Long, name: String, domain: String, url: String): Single<ArchivedChanThread> =
            unsupported()

    // Posting here needs steps 4chan doesn't have. See SiteEngine.post.
    override fun post(boardName: String, params: Map<String, Any>): Single<Response<ResponseBody>> = unsupported()

    override fun login(token: String, pin: String): Single<Response<ResponseBody>> = unsupported()

    private fun <T> unsupported(): Single<T> = Single.error(UnsupportedOperationException("Not available on ${site.id}"))

    override fun getThumbUrl(boardName: String, id: String): String = ""

    override val imageBaseUrl: String get() = site.config.address

    override fun getImageCountText(imageCount: Int): String = if (imageCount == 1) "1 image" else "$imageCount images"

    override fun getRepliesCountText(repliesCount: Int): String = if (repliesCount == 1) "1 reply" else "$repliesCount replies"
}
