package com.emogoth.android.phone.mimi.db

import android.text.TextUtils
import android.util.Log
import com.emogoth.android.phone.mimi.db.ArchivedPostTableConnection.removeAllThreads
import com.emogoth.android.phone.mimi.db.ArchivedPostTableConnection.removeThreads
import com.emogoth.android.phone.mimi.db.MimiDatabase.Companion.getInstance
import com.emogoth.android.phone.mimi.db.models.History
import com.mimireader.chanlib.models.ChanPost
import io.reactivex.Flowable
import io.reactivex.Single
import io.reactivex.functions.BiFunction
import io.reactivex.functions.Function
import java.util.*
import java.util.concurrent.TimeUnit

object HistoryTableConnection {
    val LOG_TAG: String = HistoryTableConnection::class.java.simpleName
    const val HISTORY = 1
    const val BOOKMARKS = 2

    @JvmStatic
    fun fetchPost(boardName: String, threadId: Long): Single<History> {
        return observeThread(boardName, threadId).first(History())
    }

    @JvmStatic
    fun observeThread(boardName: String, threadId: Long): Flowable<History> {
        return getInstance()?.history()?.getHistoryByThread(boardName, threadId)
                ?: Flowable.just(History())
    }

    @JvmStatic
    fun fetchHistory(): Single<List<History>> {
        return observeHistory().first(emptyList()) ?: Single.just(emptyList())
    }

    @JvmStatic
    fun observeHistory(): Flowable<List<History>> {
        return getInstance()?.history()?.getAll() ?: Flowable.just(emptyList())
    }

    @JvmStatic
    fun fetchHistory(watched: Boolean): Single<List<History>> {
        return if (watched) {
            getInstance()?.history()?.getBookmarks()?.first(emptyList()) ?: Single.just(emptyList())
        } else {
            getInstance()?.history()?.getHistory()?.first(emptyList()) ?: Single.just(emptyList())
        }
    }

    @JvmStatic
    fun observeHistory(watched: Boolean): Flowable<List<History>> {
        return if (watched) {
            getInstance()?.history()?.getBookmarks() ?: Flowable.just(emptyList())
        } else {
            getInstance()?.history()?.getHistory() ?: Flowable.just(emptyList())
        }
    }

    @JvmStatic
    fun observeHistory(watched: Boolean, count: Int): Flowable<List<History>> {
        return if (watched) {
            getInstance()?.history()?.getBookmarks(count)
                    ?: Flowable.just(emptyList())
        } else {
            getInstance()?.history()?.getHistory(count)
                    ?: Flowable.just(emptyList())
        }
    }

    @JvmStatic
    fun fetchActiveBookmarks(count: Int): Single<List<History>> {
        return if (count > 0) {
            getInstance()?.history()?.getActiveBookmarks(count)?.first(emptyList())
                    ?: Single.just(emptyList())
        } else {
            getInstance()?.history()?.getActiveBookmarks()?.first(emptyList())
                    ?: Single.just(emptyList())
        }
    }

    @JvmStatic
    fun watchActiveBookmarks(count: Int): Flowable<List<History>> {
        return if (count > 0) {
            getInstance()?.history()?.getActiveBookmarks(count) ?: Flowable.just(emptyList())
        } else {
            getInstance()?.history()?.getActiveBookmarks() ?: Flowable.just(emptyList())
        }
    }

//    @JvmStatic
//    fun setThreadActive(boardName: String, threadId: Long, active: Boolean): Single<Boolean> {
//        return getInstance()?.history()?.threadActive(boardName, threadId, active)?.map { value: Int -> value > 0 }
//                ?: Single.just(false)
//    }

    @JvmStatic
    fun setHistoryRemovedStatus(boardName: String, threadId: Long, removed: Boolean): Single<Boolean> {
        return getInstance()?.history()?.threadRemoved(boardName, threadId, removed)?.map { value: Int -> value > 0 }
                ?: Single.just(false)
    }

    @JvmStatic
    fun setBookmark(boardName: String, threadId: Long, watched: Boolean): Single<Boolean> {
        return getInstance()?.history()?.watched(boardName, threadId, watched)?.map { value: Int -> value > 0 }
                ?: Single.just(false)
    }

    /** Saves the new size and unread count together, so screens watching history update once. */
    @JvmStatic
    fun setRefreshed(boardName: String, threadId: Long, size: Int, unread: Int): Single<Boolean> {
        return getInstance()?.history()?.refreshed(boardName, threadId, size, unread)?.map { value: Int -> value > 0 }
                ?: Single.just(false)
    }

    @JvmStatic
    fun setLastAccess(boardName: String, threadId: Long): Single<Boolean> {
        return getInstance()?.history()?.lastAccessed(boardName, threadId, System.currentTimeMillis())
                ?.map { value: Int -> value > 0 }
                ?: Single.just(false)
    }

    /** Gives bookmarks that were wrongly marked as removed another chance to refresh. */
    @JvmStatic
    fun retryRemovedBookmarks(): Single<Int> {
        return getInstance()?.history()?.retryRemovedBookmarks() ?: Single.just(0)
    }

    /**
     * Drops the saved posts of old threads. Bookmarks always keep theirs, and so does the thread
     * being loaded.
     */
    @JvmStatic
    fun keepLatest(numberOfThreadsToKeep: Int, currentThreadId: Long): Single<Boolean> {
        return DatabaseUtils.singleOnIo {
            val historyDao = getInstance()?.history() ?: return@singleOnIo false
            removePosts(historyDao.getOldThreadIds(numberOfThreadsToKeep, currentThreadId))
            true
        }
    }

    /** Drops everything except bookmarks and the threads that are open. */
    @JvmStatic
    fun forgetClosedThreads(openThreadIds: Set<Long>): Single<Boolean> = forget { it !in openThreadIds }

    /** Drops a thread and its saved posts, unless it is bookmarked. */
    fun forgetThread(threadId: Long): Single<Boolean> = forget { it == threadId }

    private fun forget(select: (Long) -> Boolean): Single<Boolean> {
        return DatabaseUtils.singleOnIo {
            val historyDao = getInstance()?.history() ?: return@singleOnIo false
            val threadIds = historyDao.getThreadIds(false).filter(select)
            threadIds.chunked(500).forEach { historyDao.removeUnwatched(it) }
            removePosts(threadIds)
            true
        }
    }

    fun isSaved(boardName: String, threadId: Long): Single<Boolean> {
        return DatabaseUtils.singleOnIo { getInstance()?.history()?.isSaved(boardName, threadId) ?: false }
    }

    private fun removePosts(threadIds: List<Long>) {
        val database = getInstance() ?: return
        // SQLite limits how many values one query can take.
        for (ids in threadIds.chunked(500)) {
            database.posts().deleteThreads(ids)
            database.archivedPosts().removeThreads(ids)
        }
    }

    @JvmStatic
    fun putHistory(boardName: String, threadId: Long, firstPost: ChanPost, postCount: Int): Single<Boolean> {
        return DatabaseUtils.singleOnIo {
            if (firstPost.no <= 0 || firstPost.no != threadId) {
                return@singleOnIo false
            }
            Log.d(LOG_TAG, "putHistory: name=" + boardName + ", thread=" + firstPost.no + ", current watched=" + firstPost.isWatched)
            val history = History()
            history.boardName = boardName
            history.threadId = threadId
            history.userName = firstPost.name ?: ""
            history.tim = firstPost.tim ?: ""
            history.threadSize = postCount
            history.lastReadPosition = 0
            history.watched = false
            history.orderId = 0
            history.unreadCount = 0
            val text: String = if (!TextUtils.isEmpty(firstPost.subject)) {
                firstPost.subject.toString()
            } else if (!TextUtils.isEmpty(firstPost.com)) {
                firstPost.com.toString()
            } else {
                ""
            }
            history.text = text
            history.lastAccess = System.currentTimeMillis()
            val historyDao = getInstance()?.history() ?: return@singleOnIo false
            historyDao.insert(history) > 0
        }
    }

    @JvmStatic
    fun removeHistory(boardName: String, threadId: Long): Single<Boolean> {
        return DatabaseUtils.singleOnIo {
            val historyDao = getInstance()?.history() ?: return@singleOnIo false
            historyDao.removeThread(boardName, threadId)
            true
        }
    }

    /** Clears either the bookmarks or the history, never both. */
    @JvmStatic
    fun removeAllHistory(watched: Boolean): Single<Boolean> {
        return DatabaseUtils.singleOnIo {
            val historyDao = getInstance()?.history() ?: return@singleOnIo false
            val threadIds = historyDao.getThreadIds(watched)
            historyDao.clear(watched)
            removePosts(threadIds)
            true
        }
                .onErrorReturn { throwable: Throwable ->
                    Log.e(LOG_TAG, "Error deleting all history", throwable)
                    false
                }
    }

    @JvmStatic
    fun updateHistoryOrder(historyList: List<History>): Single<Boolean> {
        val ids = historyList.mapNotNull { it.id }
        if (ids.isEmpty()) {
            Log.e(LOG_TAG, "Cannot update history order: history list is blank")
            return Single.just(false)
        }
        return DatabaseUtils.singleOnIo {
            val historyDao = getInstance()?.history() ?: return@singleOnIo false
            historyDao.saveOrder(ids)
            true
        }.onErrorReturn { throwable: Throwable ->
            Log.e(LOG_TAG, "Error updating history order: size=" + historyList.size, throwable)
            false
        }
    }

    @JvmStatic
    fun updateHistory(history: History): Single<Boolean> {
        return if (history.threadId == 0L) {
            Single.just(false)
        } else DatabaseUtils.singleOnIo { (getInstance()?.history()?.update(history) ?: 0) > 0 }
    }

    @JvmStatic
    fun setOrder(boardName: String, threadId: Long, order: Int): Single<Boolean> {
        return getInstance()?.history()?.order(boardName, threadId, order)?.map { value: Int -> value > 0 }
                ?: Single.just(false)
    }

    @JvmStatic
    fun pruneHistory(days: Int): Single<Boolean> {
        val oldestHistoryTime = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(days.toLong())
        return DatabaseUtils.singleOnIo {
            val historyDao = getInstance()?.history() ?: return@singleOnIo false
            historyDao.prune(oldestHistoryTime, false)
            true
        }
    }

    /** Saves both values together, so screens watching history update once. */
    @JvmStatic
    fun setLastRead(boardName: String, threadId: Long, pos: Int, unread: Int): Single<Boolean> {
        return getInstance()?.history()?.lastRead(boardName, threadId, pos, unread)?.map { value: Int -> value > 0 }
                ?.onErrorReturn { throwable: Throwable? ->
                    Log.e(LOG_TAG, "Failed to set the last read position to $pos", throwable)
                    false
                } ?: Single.just(false)
    }

//    @JvmStatic
//    fun nextRefresh(bookmarksOnly: Boolean): Single<History> {
//        return if (bookmarksOnly) {
//            getInstance()?.history()?.oldestActiveBookmark() ?: Single.just(History())
//        } else {
//            getInstance()?.history()?.oldestActiveHistory() ?: Single.just(History())
//        }
////        return getInstance()?.history()?.oldestActiveHistory() ?: Single.just(History())
//    }

    @JvmStatic
    private fun validateHistoryDeleted(): Function<List<History>, Single<Boolean>> {
        return Function { histories: List<History> -> Single.just(histories.isEmpty()) }
    }
}
