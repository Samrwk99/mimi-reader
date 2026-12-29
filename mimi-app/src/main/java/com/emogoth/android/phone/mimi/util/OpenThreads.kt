package com.emogoth.android.phone.mimi.util

import android.os.SystemClock
import android.util.Log
import com.emogoth.android.phone.mimi.app.MimiApplication
import com.emogoth.android.phone.mimi.db.HistoryTableConnection
import com.emogoth.android.phone.mimi.site.BoardName
import io.reactivex.Single

/**
 * Knows which threads are open. While "Save History" is off, a thread is only remembered for as
 * long as it is open or bookmarked. Everything here must be called on the main thread.
 */
object OpenThreads {
    private const val LOG_TAG = "OpenThreads"
    private const val JUST_OPENED_MILLIS = 3_000L

    private var tabs: Set<Long> = emptySet()

    // A list, because one thread can be on two screens.
    private val screens = ArrayList<Long>()

    private var justOpened = 0L
    private var justOpenedAt = 0L

    @JvmStatic
    fun keys(): Set<Long> = tabs + screens

    /** The user tapped this thread. It can start loading while its tab is still sliding into view. */
    fun justOpened(boardName: String, threadId: Long) {
        justOpened = BoardName.threadKey(boardName, threadId)
        justOpenedAt = SystemClock.elapsedRealtime()
    }

    /** True once, for the thread that was tapped last. */
    @JvmStatic
    fun takeJustOpened(boardName: String, threadId: Long): Boolean {
        val isIt = justOpened == BoardName.threadKey(boardName, threadId) &&
                SystemClock.elapsedRealtime() - justOpenedAt < JUST_OPENED_MILLIS
        if (isIt) justOpened = 0L
        return isIt
    }

    /** Threads are given and kept as [BoardName.threadKey]. */
    fun setTabs(threadKeys: Collection<Long>) {
        val closedSome = !threadKeys.containsAll(tabs)
        tabs = threadKeys.toSet()
        if (closedSome) {
            forgetClosed()
        }
    }

    @JvmStatic
    fun opened(boardName: String, threadId: Long) {
        screens.add(BoardName.threadKey(boardName, threadId))
    }

    /** [finished] is false when Android is only recreating the screen, for example to rotate it. */
    @JvmStatic
    fun closed(boardName: String, threadId: Long, finished: Boolean) {
        screens.remove(BoardName.threadKey(boardName, threadId))
        if (finished) {
            forgetIfClosed(boardName, threadId)
        }
    }

    @JvmStatic
    fun forgetIfClosed(boardName: String, threadId: Long) {
        val key = BoardName.threadKey(boardName, threadId)
        if (key !in keys()) {
            forget { HistoryTableConnection.forgetThread(key) }
        }
    }

    @JvmStatic
    fun forgetClosed() {
        val open = keys()
        forget { HistoryTableConnection.forgetClosedThreads(open) }
    }

    private fun forget(operation: () -> Single<Boolean>) {
        if (MimiUtil.historyEnabled(MimiApplication.instance)) {
            return
        }
        val forgetting = operation().subscribe({}, { Log.e(LOG_TAG, "Error forgetting closed threads", it) })
    }
}
