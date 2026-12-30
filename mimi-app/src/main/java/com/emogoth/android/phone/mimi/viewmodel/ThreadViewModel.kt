package com.emogoth.android.phone.mimi.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import com.emogoth.android.phone.mimi.db.HistoryTableConnection
import com.emogoth.android.phone.mimi.db.models.History
import com.emogoth.android.phone.mimi.util.MimiPrefs
import com.mimireader.chanlib.models.ChanThread
import io.reactivex.Flowable
import io.reactivex.Single
import io.reactivex.functions.BiFunction
import io.reactivex.processors.PublishProcessor
import java.util.*

class ThreadViewModel(val boardName: String, val threadId: Long) : ViewModel() {
    private val TAG = "ThreadViewModel"
    private val dataSource = ChanDataSource()

    private val thread: ChanThread = ChanThread(boardName, threadId, Collections.emptyList())
    private var unread = 0
    private var lastReadPosition = -1
    private var bookmarked = false

    /** False until the saved history row has been read, so [lastReadPos] isn't meaningful yet. */
    @Volatile
    var historyLoaded = false
        private set
    val userPosts = dataSource.userPosts

    // A thread on its way from the site to storage. The screen doesn't wait for it to be saved.
    private val arrived = PublishProcessor.create<ChanThread>().toSerialized()

    fun watchThread(): Flowable<ChanThread> {
        return Flowable.combineLatest(
                Flowable.merge(dataSource.watchThread(boardName, threadId), arrived.onBackpressureLatest()),
                HistoryTableConnection.observeThread(boardName, threadId)
                        .startWith(History()),
                BiFunction<ChanThread, History, ChanThread> { updatedThread, history ->
                    // The empty History() above only lets posts through early; it isn't saved state.
                    if (history.threadId == threadId) {
                        lastReadPosition = history.lastReadPosition
                        bookmarked = history.watched
                        historyLoaded = true
                    }
                    if (this.thread.posts.size < updatedThread.posts.size) {
                        this.thread.posts.clear()
                        this.thread.posts.addAll(updatedThread.posts)
                    }
                    unread = (this.thread.posts.size - lastReadPosition).coerceAtLeast(0)

                    updatedThread
                })
    }

    fun fetchThread(force: Boolean = true): Single<ChanThread> {
        val size = if (force) 0 else thread.posts.size
        return dataSource.fetchThread(boardName, threadId, size, opened = true) { arrived.onNext(dataSource.prepare(it)) }
                .flatMap { chanThread ->
                    // Only screens load threads through here, so this is when it was last opened.
                    HistoryTableConnection.setLastAccess(boardName, threadId)
                            .onErrorReturnItem(false)
                            .map { chanThread }
                }
    }

    fun setLastReadPosition(pos: Int, visibleItems: Int): Single<Boolean> {
        // The list starts at the top, and that must not replace a place that hasn't been read yet.
        if (!historyLoaded) return Single.just(false)
        if (pos > this.lastReadPosition && pos > 0) {
            this.lastReadPosition = pos
            this.unread = thread.posts.size - pos - visibleItems
            return dataSource.updateHistoryLastRead(boardName, threadId, pos, unread)
        }

        return Single.just(false)
    }

    /** The user deleted this post on the site. */
    fun removePost(postId: Long) {
        thread.posts.removeAll { it.no == postId }
    }

    fun setBookmarked(bookmarked: Boolean): Single<Boolean> {
        this.bookmarked = bookmarked
        return dataSource.updateHistoryBookmark(boardName, threadId, bookmarked)
    }

    fun unread(): Int {
        return this.unread
    }

    fun bookmarked(): Boolean {
        return this.bookmarked
    }

    fun lastReadPos(): Int {
        return this.lastReadPosition
    }

    override fun onCleared() {
        super.onCleared()
        thread.posts.clear()
        thread.threadId = 0
        thread.boardName = ""
    }
}
