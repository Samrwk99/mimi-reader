package com.emogoth.android.phone.mimi.util

import android.util.Log
import com.emogoth.android.phone.mimi.app.MimiApplication
import com.emogoth.android.phone.mimi.db.HistoryTableConnection
import io.reactivex.Single

/**
 * Knows which threads are open. While "Save History" is off, a thread is only remembered for as
 * long as it is open or bookmarked. Everything here must be called on the main thread.
 */
object OpenThreads {
    private const val LOG_TAG = "OpenThreads"

    private var tabs: Set<Long> = emptySet()

    // A list, because one thread can be on two screens.
    private val screens = ArrayList<Long>()

    @JvmStatic
    fun ids(): Set<Long> = tabs + screens

    fun setTabs(threadIds: Collection<Long>) {
        val closedSome = !threadIds.containsAll(tabs)
        tabs = threadIds.toSet()
        if (closedSome) {
            forgetClosed()
        }
    }

    @JvmStatic
    fun opened(threadId: Long) {
        screens.add(threadId)
    }

    /** [finished] is false when Android is only recreating the screen, for example to rotate it. */
    @JvmStatic
    fun closed(threadId: Long, finished: Boolean) {
        screens.remove(threadId)
        if (finished) {
            forgetIfClosed(threadId)
        }
    }

    @JvmStatic
    fun forgetIfClosed(threadId: Long) {
        if (threadId !in ids()) {
            forget { HistoryTableConnection.forgetThread(threadId) }
        }
    }

    @JvmStatic
    fun forgetClosed() {
        val open = ids()
        forget { HistoryTableConnection.forgetClosedThreads(open) }
    }

    private fun forget(operation: () -> Single<Boolean>) {
        if (MimiUtil.historyEnabled(MimiApplication.instance)) {
            return
        }
        val forgetting = operation().subscribe({}, { Log.e(LOG_TAG, "Error forgetting closed threads", it) })
    }
}
