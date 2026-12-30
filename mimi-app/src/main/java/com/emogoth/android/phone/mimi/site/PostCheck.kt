package com.emogoth.android.phone.mimi.site

import android.util.Base64
import com.emogoth.android.phone.mimi.db.CatalogTableConnection
import com.emogoth.android.phone.mimi.db.PostTableConnection
import com.emogoth.android.phone.mimi.db.UserPostTableConnection
import com.emogoth.android.phone.mimi.fourchan.PostingProtocol
import com.emogoth.android.phone.mimi.site.engine.PostRefusedException
import com.emogoth.android.phone.mimi.site.engine.SiteFiles
import com.emogoth.android.phone.mimi.util.HttpClientFactory
import com.mimireader.chanlib.ChanConnector
import com.mimireader.chanlib.models.ChanPost
import org.jsoup.Jsoup
import retrofit2.HttpException
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** A file as it was sent. */
class SentFile(val name: String, val size: Long, val md5: String?) {
    val ending: String get() = "." + name.substringAfterLast('.', "").lowercase()
    val title: String get() = name.substringBeforeLast('.')

    companion object {
        fun of(file: File): SentFile {
            val digest = MessageDigest.getInstance("MD5")
            val read = runCatching {
                file.inputStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    generateSequence { input.read(buffer).takeIf { it >= 0 } }.forEach { digest.update(buffer, 0, it) }
                }
            }
            return SentFile(file.name, file.length(), if (read.isSuccess) Base64.encodeToString(digest.digest(), Base64.NO_WRAP) else null)
        }
    }
}

/**
 * One post that was sent, with what is needed to recognise it on the site. Only posts with a higher
 * number than [after], the newest one known when the form was opened, can be it.
 */
class PostAttempt(val boardName: String, val threadId: Long, val subject: String, val comment: String,
                  val files: List<SentFile>, val after: Long, val startedAt: Long = System.currentTimeMillis()) {
    /** What the user said wasn't theirs. */
    val notMine: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    fun says(otherSubject: String, otherComment: String) = subject.trim() == otherSubject.trim() && comment.trim() == otherComment.trim()
}

/** [certain] is false when somebody else could have written it too. */
class FoundPost(val post: ChanPost, val certain: Boolean)

/** The site was asked, and the post isn't there. */
class NotPostedException(said: String) : IOException(
        "The site didn’t confirm the post, so the app looked for it. It isn’t there, and you can send it again." +
                if (said.isEmpty()) "" else "\nThe site said: $said")

/** The site gave no clear answer, and looking for the post didn't settle it. Only the user may know. */
class PostUncheckedException(cause: Throwable) : IOException(
        "The site didn’t say whether it was posted, and the app couldn’t find out either. " +
                "If you tap send again, the app looks for it first, so nothing is posted twice.", cause)

/** Something is there that may or may not be the user's post. */
class PostLookalikeException(val attempt: PostAttempt, val found: ChanPost) : IOException("There is a post like yours already.") {
    val receipt = PostCheck.receipt(attempt, found)
}

/** An earlier version of the text did go through. */
class EarlierPostException(attempt: PostAttempt, found: ChanPost) : IOException("Your earlier post went through.") {
    val receipt = PostCheck.receipt(attempt, found)
}

/**
 * A site can take a post and its answer still get lost, on a bad connection or when the site is too
 * busy to answer in time. Sending again would then post it twice, so the app looks in the thread.
 */
class PostCheck(private val load: (PostAttempt) -> List<ChanPost> = ::loadPosts,
                private val mine: (PostAttempt) -> Collection<Long> = ::knownPosts,
                private val pause: (Long) -> Unit = Thread::sleep) {

    /**
     * Looks for the post a few times, because sites need a moment to show a new one. Returns where it
     * is, or throws what the user has to know, with what the site [said] instead of an answer. Blocks.
     */
    fun settle(attempt: PostAttempt, said: String = ""): PostingProtocol.Receipt {
        var looked = false
        var lookalike: ChanPost? = null
        var problem: Throwable? = null
        for (seconds in if (attempt.threadId > 0) REPLY_PAUSES else THREAD_PAUSES) {
            pause(seconds * 1000L)
            try {
                val found = look(attempt)
                looked = true
                if (found?.certain == true) return receipt(attempt, found.post)
                lookalike = found?.post ?: lookalike
            } catch (e: InterruptedIOException) {
                if (Thread.currentThread().isInterrupted) throw e
                problem = e
            } catch (e: IOException) {
                problem = e
            } catch (e: HttpException) {
                problem = e
            }
        }
        lookalike?.let { throw PostLookalikeException(attempt, it) }
        throw if (looked) NotPostedException(said) else PostUncheckedException(problem ?: IOException())
    }

    /** Looks once. Null when the post isn't there, and an exception when that can't be told. */
    fun look(attempt: PostAttempt): FoundPost? {
        val posts = try {
            load(attempt)
        } catch (e: HttpException) {
            // Nobody can post in a thread that is gone.
            if (e.code() == 404 && attempt.threadId > 0) emptyList() else throw e
        } catch (e: RuntimeException) {
            throw e.cause as? IOException ?: IOException(e)
        }
        return find(attempt, posts, mine(attempt))
    }

    companion object {
        private val REPLY_PAUSES = listOf(2L, 4L, 8L)
        // Boards take longer to show a new thread than threads a new reply.
        private val THREAD_PAUSES = listOf(4L, 8L, 12L)
        // Enough letters that nobody else happens to write the same at the same time.
        private const val TELLING = 12
        private const val ALIKE = 0.8
        private const val CLOCKS_APART_SECONDS = 600
        private const val FORCE_NETWORK = ChanConnector.CACHE_FORCE_NETWORK
        private val TAGS = Regex("\\[/?[a-zA-Z]{1,12}(?:=[^\\]]{0,40})?]")
        private val QUOTES = Regex(">>+(?:/\\w+/)?\\d+")
        private val SAYS_REPEATED = Regex("duplicat|already|wait|flood|too fast|too quick|unoriginal|same", RegexOption.IGNORE_CASE)

        private val unclear = ConcurrentHashMap<String, PostAttempt>()

        /** A post to this thread that was sent, and of which nobody knows whether it arrived. */
        @JvmStatic
        fun unclear(boardName: String, threadId: Long): PostAttempt? = unclear["$boardName/$threadId"]

        fun remember(attempt: PostAttempt) {
            unclear["${attempt.boardName}/${attempt.threadId}"] = attempt
        }

        @JvmStatic
        fun forget(boardName: String, threadId: Long) {
            unclear.remove("$boardName/$threadId")
        }

        @JvmStatic
        fun receipt(attempt: PostAttempt, found: ChanPost) =
                PostingProtocol.Receipt(if (attempt.threadId > 0) attempt.threadId else found.no, found.no)

        /** False when the site surely never read the post, or read it and said no. */
        fun mayHaveArrived(error: Throwable): Boolean = when (error) {
            is PostRefusedException, is UnknownHostException, is ConnectException -> false
            is IOException -> SiteChecks.find(error) == null
            else -> false
        }

        /** Whether this refusal is what a site says when it has the same post already. */
        fun soundsRepeated(error: Throwable): Boolean = error is PostRefusedException && SAYS_REPEATED.containsMatchIn(error.message.orEmpty())

        /** The newest number the app knows, or 0. Blocks. */
        fun newestKnown(boardName: String, threadId: Long): Long =
                if (threadId > 0) PostTableConnection.fetchThread(boardName, threadId).blockingGet().maxOfOrNull { it.postId } ?: 0
                else CatalogTableConnection.fetchPosts(boardName).map(CatalogTableConnection.convertDbPostsToChanPosts()).blockingGet().maxOfOrNull { it.no } ?: 0

        private fun loadPosts(attempt: PostAttempt): List<ChanPost> =
                if (attempt.threadId > 0) loadThread(attempt.boardName, attempt.threadId)
                else Sites.of(attempt.boardName).connector(HttpClientFactory.getInstance().client).fetchCatalog(attempt.boardName).blockingGet().posts

        /** The thread as the site has it now. Blocks. */
        internal fun loadThread(boardName: String, threadId: Long): List<ChanPost> =
                Sites.of(boardName).connector(HttpClientFactory.getInstance().client)
                        .fetchThread(boardName, threadId, FORCE_NETWORK).blockingGet().posts

        private fun knownPosts(attempt: PostAttempt): Collection<Long> =
                if (attempt.threadId <= 0) emptyList()
                else UserPostTableConnection.postIdList(UserPostTableConnection.fetchPosts(attempt.boardName, attempt.threadId).blockingGet())

        internal fun find(attempt: PostAttempt, posts: List<ChanPost>, mine: Collection<Long>): FoundPost? {
            val text = plain(attempt.comment.replace(TAGS, " "))
            val letters = plain(attempt.comment.replace(TAGS, " ").replace(QUOTES, " ")).length
            val found = posts.filter { post ->
                val newEnough = if (attempt.after > 0) post.no > attempt.after
                        else post.time >= attempt.startedAt / 1000 - CLOCKS_APART_SECONDS
                newEnough && post.no != attempt.threadId && post.no !in mine && post.no !in attempt.notMine
            }.mapNotNull { post -> compare(attempt, text, letters, post)?.let { FoundPost(post, it) } }
            return found.lastOrNull { it.certain } ?: found.lastOrNull()
        }

        /** Null when it is another post, and otherwise whether it is surely this one. */
        private fun compare(attempt: PostAttempt, text: String, letters: Int, post: ChanPost): Boolean? {
            val theirs = plain(Jsoup.parse(post.com.orEmpty()).text())
            val file = attempt.files.maxOfOrNull { sent -> SiteFiles.split(post).maxOfOrNull { likeness(sent, it) } ?: 0 } ?: 0
            // Someone else's reply without the picture isn't this one, whatever it says.
            val sameKind = attempt.files.isEmpty() == post.ext.isNullOrEmpty()
            return when {
                text.isEmpty() -> if (attempt.files.isEmpty() || theirs.isNotEmpty() || file == 0) null else file == SAME_FILE
                text == theirs -> file > 0 || letters >= TELLING && sameKind
                // Sites swap words, shorten links and add things such as a dice roll.
                letters >= TELLING && theirs.length >= TELLING && isAlike(text, theirs) -> file > 0
                else -> if (file == SAME_FILE) false else null
            }
        }

        private const val SAME_NAME = 1
        private const val SAME_FILE = 2

        private fun likeness(sent: SentFile, post: ChanPost): Int = when {
            sent.md5 != null && sent.md5 == post.md5 -> SAME_FILE
            sent.size > 0 && sent.size == post.fsize.toLong() && sent.ending == post.ext?.lowercase() -> SAME_FILE
            sent.title.length >= 4 && sent.title.equals(Jsoup.parse(post.filename.orEmpty()).text(), ignoreCase = true) -> SAME_NAME
            else -> 0
        }

        private fun plain(text: String) = text.filter { it.isLetterOrDigit() || it.isSurrogate() }.lowercase()

        private fun isAlike(one: String, other: String): Boolean {
            if (one.startsWith(other) || other.startsWith(one)) return true
            val pairs = one.zipWithNext().groupingBy { it }.eachCount().toMutableMap()
            val shared = other.zipWithNext().count { pair -> (pairs[pair] ?: 0).also { if (it > 0) pairs[pair] = it - 1 } > 0 }
            return 2.0 * shared / (one.length + other.length - 2) >= ALIKE
        }
    }
}
