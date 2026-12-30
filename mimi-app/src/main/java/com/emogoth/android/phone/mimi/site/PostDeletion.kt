package com.emogoth.android.phone.mimi.site

import com.emogoth.android.phone.mimi.site.engine.Captcha
import com.emogoth.android.phone.mimi.site.engine.CaptchaAnswer
import com.emogoth.android.phone.mimi.site.engine.DeletionUnclearException
import com.emogoth.android.phone.mimi.site.engine.PostRefusedException
import com.emogoth.android.phone.mimi.site.engine.WrongPasswordException
import com.mimireader.chanlib.models.ChanPost
import com.mimireader.chanlib.models.ChanThread
import retrofit2.HttpException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Posts deleted since the app started. A site may go on handing out an older copy of the thread for a while. */
object DeletedPosts {
    private val deleted: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun add(boardName: String, postId: Long) {
        deleted += "$boardName/$postId"
    }

    fun leaveOut(thread: ChanThread): ChanThread {
        // The first post is the thread itself, which stays readable for as long as it is open.
        if (deleted.isNotEmpty()) thread.posts.removeAll { it.no != thread.threadId && "${thread.boardName}/${it.no}" in deleted }
        return thread
    }
}

/** None of the user's passwords fit, so the post was made elsewhere or before the app kept its password. */
class NotDeletableException(said: String) : IOException("This post wasn’t made with this app’s password, so the site won’t delete it." +
        if (said.isEmpty()) "" else "\nThe site said: $said")

/**
 * One post the user wants gone. Kept until it is, because sites that want a captcha want another one
 * for each password that is tried. Everything here blocks.
 */
class PostDeletion(private val site: Site, private val boardName: String, private val threadId: Long, private val postId: Long,
                   password: String, private val postedAt: Long = 0,
                   private val load: () -> List<ChanPost> = { PostCheck.loadThread(boardName, threadId) },
                   private val pause: (Long) -> Unit = Thread::sleep) {
    private val passwords = ArrayDeque(site.passwords(password))
    private var asksEachTime = false

    /** What to show the user first. */
    fun captcha(): Captcha = site.deleteCaptcha(boardName, threadId).also { asksEachTime = it != Captcha.None }

    /** Returns when the post is gone, or false when the site wants another captcha to go on. */
    fun run(answer: CaptchaAnswer?): Boolean {
        while (true) {
            val password = passwords.firstOrNull() ?: throw NotDeletableException("")
            try {
                site.delete(boardName, threadId, postId, password, answer)
                return true
            } catch (e: WrongPasswordException) {
                if (passwords.size == 1) {
                    // Some sites say the same about a post that is gone already.
                    if (isGone(1)) return true
                    throw NotDeletableException(e.message.orEmpty())
                }
                passwords.removeFirst()
                if (asksEachTime) return false
            } catch (e: PostRefusedException) {
                throw e
            } catch (e: IOException) {
                // The answer got lost or said nothing. Only the thread can tell.
                if (SiteChecks.find(e) == null && isGone(LOOKS)) return true
                throw e
            }
        }
    }

    private fun isGone(looks: Int): Boolean {
        repeat(looks) { turn ->
            if (turn > 0) pause(BETWEEN_LOOKS_MILLIS)
            try {
                val posts = load()
                if (posts.any { it.no == postId }) return@repeat
                // A copy from before the post was made doesn't have it either.
                val old = postedAt > 0 && System.currentTimeMillis() / 1000 - postedAt > OLD_SECONDS
                if (posts.isNotEmpty() && (old || posts.any { it.no > postId })) return true
            } catch (e: HttpException) {
                if (e.code() == 404 && postId == threadId) return true
            } catch (e: IOException) {
                // Then nobody knows, and the user gets to see the first error.
            } catch (e: RuntimeException) {
                // Rx wraps the ones from the connection in these.
            }
        }
        return false
    }

    private companion object {
        const val LOOKS = 3
        const val BETWEEN_LOOKS_MILLIS = 3_000L
        const val OLD_SECONDS = 300
    }
}
