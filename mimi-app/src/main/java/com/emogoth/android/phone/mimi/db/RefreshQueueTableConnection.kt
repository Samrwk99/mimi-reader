package com.emogoth.android.phone.mimi.db

import com.emogoth.android.phone.mimi.db.models.QueueItem
import com.emogoth.android.phone.mimi.db.models.RefreshQueue
import io.reactivex.Maybe
import io.reactivex.Single
import io.reactivex.schedulers.Schedulers

object RefreshQueueTableConnection {
    @JvmStatic
    fun fetchAllItems(): Single<List<QueueItem>> {
        return DatabaseUtils.singleOnIo {
            val items = ArrayList<QueueItem>()
            SiteStorage.onEach { items += it.refreshQueue().getAllQueueItems().blockingGet() }
            items
        }
    }

    @JvmStatic
    fun fetchItem(boardName: String, threadId: Long): Single<QueueItem> {
        return SiteStorage.forBoard(boardName)?.refreshQueue()?.getQueueItem(boardName, threadId)
                ?: Single.just(QueueItem())
    }

    /** The thread that has waited longest, whichever site it is on. */
    @JvmStatic
    fun nextItem(): Maybe<QueueItem> {
        return Maybe.defer {
            val waiting = ArrayList<QueueItem>()
            SiteStorage.onEach { database -> database.refreshQueue().nextItem().blockingGet()?.let { waiting += it } }
            waiting.minByOrNull { it.lastRefresh }?.let { Maybe.just(it) } ?: Maybe.empty()
        }.subscribeOn(Schedulers.io())
    }

    @JvmStatic
    fun addItem(boardName: String, historyId: Int, threadSize: Int, replyCount: Int, lastRefresh: Long, queueId: Int? = null): Single<Boolean> {
        return DatabaseUtils.singleOnIo {
            val refreshQueueDao = SiteStorage.forBoard(boardName)?.refreshQueue() ?: return@singleOnIo false
            val item = RefreshQueue(queueId, historyId, threadSize, replyCount, lastRefresh)
            refreshQueueDao.upsert(item)
            true
        }
    }

    @JvmStatic
    fun removeItem(boardName: String, threadId: Long): Single<Int> {
        return SiteStorage.forBoard(boardName)?.refreshQueue()?.removeItem(boardName, threadId)
                ?: Single.just(-1)
    }

    /** Leaves exactly the live bookmarks in the queue, adding any that were missing. */
    @JvmStatic
    fun keepOnlyBookmarks(): Single<Boolean> {
        return DatabaseUtils.singleOnIo {
            SiteStorage.onEach { it.refreshQueue().keepOnlyBookmarks() }
            true
        }
    }

    @JvmStatic
    fun removeCompleted(): Single<Int> {
        return DatabaseUtils.singleOnIo {
            var removed = 0
            SiteStorage.onEach { removed += it.refreshQueue().removeComplete().blockingGet() }
            removed
        }
    }
}
