package com.emogoth.android.phone.mimi.autorefresh

import android.util.Log
import com.emogoth.android.phone.mimi.db.HistoryTableConnection
import com.emogoth.android.phone.mimi.db.RefreshQueueTableConnection
import com.emogoth.android.phone.mimi.db.UserPostTableConnection
import com.emogoth.android.phone.mimi.db.models.QueueItem
import com.emogoth.android.phone.mimi.site.SiteChecks
import com.emogoth.android.phone.mimi.util.NetworkError
import com.emogoth.android.phone.mimi.viewmodel.ChanDataSource
import com.mimireader.chanlib.models.ArchivedChanThread
import com.mimireader.chanlib.models.ChanPost
import com.mimireader.chanlib.models.ChanThread
import com.mimireader.chanlib.models.ErrorChanThread
import io.reactivex.Single

/** Checks one queued thread for new posts. Shared by the in-app timer and the background job. */
class ThreadRefresher {
    data class Result(val newPosts: Int = 0, val newReplies: Int = 0)

    private val dataSource = ChanDataSource()

    /** Never fails: a thread that couldn't be checked is simply tried again on its next turn. */
    fun refresh(item: QueueItem): Single<Result> {
        if (SiteChecks.isPaused(item.boardName)) {
            // Asking again before the user passes the check would only make the site more wary.
            return RefreshQueueTableConnection.addItem(item.boardName, item.historyId, item.oldThreadSize,
                    item.replyCount, System.currentTimeMillis(), item.queueId)
                    .map { Result() }
                    .onErrorReturnItem(Result())
        }
        // Fetching also saves the thread when it has grown, so there is no second save here.
        return dataSource.fetchThread(item.boardName, item.threadId, item.threadSize)
                .flatMap { thread -> save(item, thread) }
                .onErrorReturn {
                    Log.e(LOG_TAG, "Could not refresh /${item.boardName}/${item.threadId}", it)
                    Result()
                }
    }

    private fun save(item: QueueItem, thread: ChanThread): Single<Result> {
        val now = System.currentTimeMillis()
        val newPosts = if (thread is ErrorChanThread) 0 else (thread.posts.size - item.oldThreadSize).coerceAtLeast(0)

        val markRemoved = if (isGone(thread)) {
            HistoryTableConnection.setHistoryRemovedStatus(item.boardName, item.threadId, true).onErrorReturnItem(false)
        } else {
            Single.just(true)
        }

        if (newPosts == 0) {
            return markRemoved
                    .flatMap { RefreshQueueTableConnection.addItem(item.boardName, item.historyId, item.oldThreadSize, item.replyCount, now, item.queueId) }
                    .map { Result() }
        }

        return markRemoved
                .flatMap { UserPostTableConnection.fetchPosts(item.boardName, item.threadId) }
                .flatMap { userPosts ->
                    val newReplies = countReplies(
                            thread.posts, item.oldThreadSize, userPosts.map { it.postId }.toSet())
                    // Replies add up until the thread is read, the same way unread posts do.
                    val unreadReplies = (if (item.unread > 0) item.replyCount else 0) + newReplies

                    HistoryTableConnection
                            .setRefreshed(item.boardName, item.threadId, thread.posts.size, item.unread + newPosts)
                            .flatMap { RefreshQueueTableConnection.addItem(item.boardName, item.historyId, thread.posts.size, unreadReplies, now, item.queueId) }
                            .map { Result(newPosts, newReplies) }
                }
    }

    companion object {
        private const val LOG_TAG = "ThreadRefresher"
        private val REPLY_LINK = Regex("&gt;&gt;(\\d+)")

        /** Only a thread that is really over is gone. A timeout or a busy server is not. */
        @JvmStatic
        fun isGone(thread: ChanThread): Boolean {
            return when (thread) {
                is ArchivedChanThread -> true
                is ErrorChanThread -> isGone(thread.error)
                else -> thread.posts.isNotEmpty() && thread.posts[0].isClosed
            }
        }

        @JvmStatic
        fun isGone(error: Throwable?): Boolean =
                error != null && NetworkError.from(error).kind == NetworkError.Kind.NOT_FOUND

        /** Counts posts from [firstNewPost] onwards that reply to any of [userPostIds]. */
        internal fun countReplies(posts: List<ChanPost>, firstNewPost: Int, userPostIds: Set<Long>): Int {
            if (userPostIds.isEmpty()) {
                return 0
            }
            return posts.drop(firstNewPost).count { post ->
                REPLY_LINK.findAll(post.com?.toString().orEmpty())
                        .any { it.groupValues[1].toLongOrNull() in userPostIds }
            }
        }
    }
}
