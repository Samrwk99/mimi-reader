package com.emogoth.android.phone.mimi.db

import android.text.TextUtils
import android.util.Log
import com.emogoth.android.phone.mimi.db.models.History
import com.emogoth.android.phone.mimi.db.models.SavedThread
import com.emogoth.android.phone.mimi.site.Sites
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
        return SiteStorage.forBoard(boardName)?.history()?.getHistoryByThread(boardName, threadId)
                ?: Flowable.just(History())
    }

    @JvmStatic
    fun fetchHistory(): Single<List<History>> {
        return observeHistory().first(emptyList()) ?: Single.just(emptyList())
    }

    /** Every thread from every site, in no particular order. */
    @JvmStatic
    fun observeHistory(): Flowable<List<History>> = SiteStorage.watchAll({ it }) { it.history().getAll() }

    /**
     * The [SavedThread.key] of every thread with unread posts. The history itself can be thousands of
     * threads long and changes after every pause in scrolling, so it is never read for this.
     */
    fun watchUnread(): Flowable<Set<Long>> = SiteStorage.watchAll({ it }) { it.history().watchUnread() }
            .map { threads -> threads.mapTo(HashSet<Long>()) { it.key } as Set<Long> }
            .distinctUntilChanged()

    /** The [SavedThread.key] of every bookmark. */
    @JvmStatic
    fun fetchBookmarkKeys(): Single<Set<Long>> = DatabaseUtils.singleOnIo {
        val keys = HashSet<Long>()
        SiteStorage.onEach { database -> database.history().getThreads(true).mapTo(keys) { it.key } }
        keys
    }

    @JvmStatic
    fun fetchHistory(watched: Boolean): Single<List<History>> = observeHistory(watched).first(emptyList())

    @JvmStatic
    fun observeHistory(watched: Boolean): Flowable<List<History>> {
        return SiteStorage.watchAll(inOrder(watched)) {
            if (watched) it.history().getBookmarks() else it.history().getHistory()
        }
    }

    @JvmStatic
    fun observeHistory(watched: Boolean, count: Int): Flowable<List<History>> {
        return SiteStorage.watchAll({ inOrder(watched)(it).take(count) }) {
            if (watched) it.history().getBookmarks(count) else it.history().getHistory(count)
        }
    }

    /** The order each storage already uses: bookmarks as arranged by hand, history newest first. */
    private fun inOrder(watched: Boolean): (List<History>) -> List<History> = { list ->
        if (watched) list.sortedBy { it.orderId } else list.sortedByDescending { it.lastAccess }
    }

    @JvmStatic
    fun fetchActiveBookmarks(count: Int): Single<List<History>> = watchActiveBookmarks(count).first(emptyList())

    @JvmStatic
    fun watchActiveBookmarks(count: Int): Flowable<List<History>> {
        val arrange = { list: List<History> -> inOrder(true)(list).let { if (count > 0) it.take(count) else it } }
        return SiteStorage.watchAll(arrange) {
            if (count > 0) it.history().getActiveBookmarks(count) else it.history().getActiveBookmarks()
        }
    }

//    @JvmStatic
//    fun setThreadActive(boardName: String, threadId: Long, active: Boolean): Single<Boolean> {
//        return getInstance()?.history()?.threadActive(boardName, threadId, active)?.map { value: Int -> value > 0 }
//                ?: Single.just(false)
//    }

    @JvmStatic
    fun setHistoryRemovedStatus(boardName: String, threadId: Long, removed: Boolean): Single<Boolean> {
        return SiteStorage.forBoard(boardName)?.history()?.threadRemoved(boardName, threadId, removed)?.map { value: Int -> value > 0 }
                ?: Single.just(false)
    }

    @JvmStatic
    fun setBookmark(boardName: String, threadId: Long, watched: Boolean): Single<Boolean> {
        return SiteStorage.forBoard(boardName)?.history()?.watched(boardName, threadId, watched)?.map { value: Int -> value > 0 }
                ?: Single.just(false)
    }

    /** Saves the new size and unread count together, so screens watching history update once. */
    @JvmStatic
    fun setRefreshed(boardName: String, threadId: Long, size: Int, unread: Int): Single<Boolean> {
        return SiteStorage.forBoard(boardName)?.history()?.refreshed(boardName, threadId, size, unread)?.map { value: Int -> value > 0 }
                ?: Single.just(false)
    }

    @JvmStatic
    fun setLastAccess(boardName: String, threadId: Long): Single<Boolean> {
        return SiteStorage.forBoard(boardName)?.history()?.lastAccessed(boardName, threadId, System.currentTimeMillis())
                ?.map { value: Int -> value > 0 }
                ?: Single.just(false)
    }

    /** Gives bookmarks that were wrongly marked as removed another chance to refresh. */
    @JvmStatic
    fun retryRemovedBookmarks(): Single<Int> {
        return DatabaseUtils.singleOnIo {
            var changed = 0
            SiteStorage.onEach { changed += it.history().retryRemovedBookmarks().blockingGet() }
            changed
        }
    }

    /**
     * Drops the saved posts of old threads on the same site. Bookmarks always keep theirs, and so
     * does the thread being loaded.
     */
    @JvmStatic
    fun keepLatest(numberOfThreadsToKeep: Int, boardName: String, currentThreadId: Long): Single<Boolean> {
        return DatabaseUtils.singleOnIo {
            val database = SiteStorage.forBoard(boardName) ?: return@singleOnIo false
            removePosts(database, database.history().getOldThreads(numberOfThreadsToKeep, currentThreadId))
            true
        }
    }

    /** Drops everything except bookmarks and the threads that are open, given by [SavedThread.key]. */
    @JvmStatic
    fun forgetClosedThreads(openThreads: Set<Long>): Single<Boolean> = forget { it.key !in openThreads }

    /** Drops a thread and its saved posts, unless it is bookmarked. */
    fun forgetThread(threadKey: Long): Single<Boolean> = forget { it.key == threadKey }

    private fun forget(select: (SavedThread) -> Boolean): Single<Boolean> {
        return DatabaseUtils.singleOnIo {
            SiteStorage.onEach { database ->
                val threads = database.history().getThreads(false).filter(select)
                if (threads.isNotEmpty()) {
                    database.history().removeUnwatched(threads)
                    removePosts(database, threads)
                }
            }
            true
        }
    }

    /** Drops saved posts whose thread is no longer in history. */
    @JvmStatic
    fun removeStalePosts(): Single<Boolean> {
        return DatabaseUtils.singleOnIo {
            SiteStorage.onEach { database ->
                val kept = (database.history().getThreads(true) + database.history().getThreads(false)).toSet()
                removePosts(database, database.posts().getThreads().filter { it !in kept })
            }
            true
        }
    }

    fun isSaved(boardName: String, threadId: Long): Single<Boolean> {
        return DatabaseUtils.singleOnIo { SiteStorage.forBoard(boardName)?.history()?.isSaved(boardName, threadId) ?: false }
    }

    private fun removePosts(database: MimiDatabase, threads: List<SavedThread>) {
        if (threads.isEmpty()) return
        database.posts().deleteThreads(threads)
        database.archivedPosts().removeThreads(threads)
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
            history.tim = Sites.of(boardName).savedThumbnail(firstPost)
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
            val historyDao = SiteStorage.forBoard(boardName)?.history() ?: return@singleOnIo false
            historyDao.insert(history) > 0
        }
    }

    @JvmStatic
    fun removeHistory(boardName: String, threadId: Long): Single<Boolean> {
        return DatabaseUtils.singleOnIo {
            val historyDao = SiteStorage.forBoard(boardName)?.history() ?: return@singleOnIo false
            historyDao.removeThread(boardName, threadId)
            true
        }
    }

    /** Clears either the bookmarks or the history, never both. */
    @JvmStatic
    fun removeAllHistory(watched: Boolean): Single<Boolean> {
        return DatabaseUtils.singleOnIo {
            SiteStorage.onEach { database ->
                val threads = database.history().getThreads(watched)
                database.history().clear(watched)
                removePosts(database, threads)
            }
            true
        }
                .onErrorReturn { throwable: Throwable ->
                    Log.e(LOG_TAG, "Error deleting all history", throwable)
                    false
                }
    }

    @JvmStatic
    fun updateHistoryOrder(historyList: List<History>): Single<Boolean> {
        if (historyList.none { it.id != null }) {
            Log.e(LOG_TAG, "Cannot update history order: history list is blank")
            return Single.just(false)
        }
        return DatabaseUtils.singleOnIo {
            // Positions count across the whole list, so sites can be mixed in any order.
            historyList.withIndex().groupBy { SiteStorage.forBoard(it.value.boardName) }.forEach { (database, rows) ->
                database?.history()?.saveOrder(rows.mapNotNull { (position, row) -> row.id?.to(position) }.toMap())
            }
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
        } else DatabaseUtils.singleOnIo { (SiteStorage.forBoard(history.boardName)?.history()?.update(history) ?: 0) > 0 }
    }

    @JvmStatic
    fun setOrder(boardName: String, threadId: Long, order: Int): Single<Boolean> {
        return SiteStorage.forBoard(boardName)?.history()?.order(boardName, threadId, order)?.map { value: Int -> value > 0 }
                ?: Single.just(false)
    }

    @JvmStatic
    fun pruneHistory(days: Int): Single<Boolean> {
        val oldestHistoryTime = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(days.toLong())
        return DatabaseUtils.singleOnIo {
            SiteStorage.onEach { it.history().prune(oldestHistoryTime, false) }
            true
        }
    }

    /** Saves both values together, so screens watching history update once. */
    @JvmStatic
    fun setLastRead(boardName: String, threadId: Long, pos: Int, unread: Int): Single<Boolean> {
        return SiteStorage.forBoard(boardName)?.history()?.lastRead(boardName, threadId, pos, unread)?.map { value: Int -> value > 0 }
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
